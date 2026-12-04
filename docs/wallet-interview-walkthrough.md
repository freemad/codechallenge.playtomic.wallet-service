# Wallet service: an interview walkthrough

Follow one **€5.25 card top-up on a €10.00 wallet**. At every step, ask: *If the process dies on the next line, what does the next request know for sure?* That question explains most of the design.

[Request path](#3-follow-the-top-up) · [Crash scenarios](#4-practice-the-crash-scenarios) · [Background jobs](#5-three-jobs-three-questions) · [Code reading order](#7-tell-the-development-story) · [Interview drill](#8-interview-drill)

## 1. Start with the problem, not the stack

Adding money involves two systems with different responsibilities. The payment provider decides whether the card was charged. MongoDB decides whether the wallet was credited. A Mongo transaction cannot roll back a card charge. If the provider charges €5.25 and the network drops its reply, the wallet sees a timeout. **A timeout means “I don’t know,” not “the charge failed.”**

A useful interview opening:

> We reserve the operation before calling the provider, persist evidence of payment before crediting, and apply the local credit atomically. If the provider outcome is uncertain, we don’t charge again just to find out.

## 2. Know what each part owns

| Module | Responsibility |
|---|---|
| `common` | A Java library for typed outcomes, business errors, response mapping, and reactive helpers. It is not deployed separately. |
| `wallet` | The Spring Boot service that owns balances, operations, receipts, ledger postings, and outgoing events. |
| `simulator` | A separate executable that behaves like a payment provider in local demos and tests. Its evidence-lookup behavior does not prove a real provider offers the same contract. |

Start with the simplest request: `GET /api/v1/wallets/{id}`. `WalletControllerV1` calls `WalletLookupService`, which reads through `WalletEntityService`. An **entity** describes Mongo storage, a **model** is what application logic works with, and a **DTO** describes the versioned HTTP response. MapStruct handles the conversions. These boundaries let storage and client-facing representations change independently.

The controller translates the result into HTTP: `200` for success, `400` for an invalid ID, `404` for a missing wallet. A lookup neither creates a wallet nor calls a provider. Lookup is available by default; the top-up and provider-discovery HTTP routes are only enabled for the loopback demo. A separately enabled [purchase and partial-return demo](purchase-return.svg) lets a shopper spend and a returns operator credit that purchase. Neither action contacts a card provider.

## 3. Follow the top-up

### A. Identify one intended action

The caller supplies an `Idempotency-Key`. Think of it as the name of a **customer action**, not an HTTP attempt. Retrying the same action uses the same key. A genuinely new €5.25 top-up gets a new key, even if everything else looks identical.

`WalletMutationService` derives a stable operation ID from the wallet ID and key, then looks for an existing operation **before checking availability for a fresh charge**. Yesterday’s successful top-up should remain replayable while Stripe is down today.

- **Same key, same intent:** return or resume the recorded operation. The comparison includes wallet, operation type, numeric amount, currency, and provider.
- **Same key, changed intent:** return `409 Conflict`. The key cannot be repurposed.
- **No operation:** try to reserve it.

If the top-up originally brought the wallet to €15.25, a completed replay returns **that operation’s €15.25 result**, even if the wallet is now at €30. A fresh wallet lookup returns €30. They answer different questions.

### B. Reserve before dispatch — Mongo transaction 1

Suppose two requests arrive together. Both can read “not found” before either writes. Checking first in Java cannot select a winner. **Inserting the same unique Mongo `_id` can.** One insert wins; only its caller may dispatch the charge. The loser lets its transaction roll back, reads the winning operation, and compares the intent.

This explains a subtle logging decision: losing that specific operation-ID insert is expected and should not emit `mutation.failed`. A duplicate outbox record during settlement, by contrast, is a real failure. A Mongo duplicate-key code alone does not tell you which case you have.

Fresh admission checks wallet existence, currency, and amount. The model uses `BigDecimal`; Mongo stores `Decimal128`, not floating-point `double`. The reservation also checks exact storage capacity against the balance **plus unsettled credits**, while coordinating concurrent admissions on that wallet. Otherwise two requests might each appear safe in isolation, both charge their cards, and leave a combined balance that cannot be stored exactly. Reject that risk *before* taking money.

### C. Charge outside Mongo

The new operation is `pending`. The winner calls `WalletTopUpProviders` → `StripeAdapter` → `StripeClient`. This is the **Strategy pattern**: the wallet orchestrates a charge; the adapter knows how to speak to its provider. Only Stripe is wired for wallet top-ups. Other simulator fixtures are not wallet provider integrations.

No Mongo transaction is held open during HTTP. Holding it longer would consume resources without making the remote charge atomic. The charge is not automatically retried: a dropped response might hide success.

| Observation | Interpretation and wallet response |
|---|---|
| Circuit breaker already open | No new dispatch. `provider_unavailable`, HTTP `503`. |
| Provider confirms a decline with `422` | `payment_rejected`, HTTP `422`. |
| Charge was dispatched but no conclusive response arrived | `review_required`, HTTP `202`. That does **not** mean money was credited. |
| Provider confirms acceptance | Save the receipt, then settle locally. |

**Known limitation (R6):** the adapter recognizes `422` as a definite decline, but treats other non-success responses conservatively. A provider validation error can therefore cause unnecessary review and count against the breaker. Improve this only for outcomes the provider contract guarantees created **no charge**. For example, a `409` reference conflict might mean a charge already exists.

### D. Record the receipt, then settle — Mongo transactions 2 and 3

| Transaction | What commits together | Why |
|---|---|---|
| Record payment evidence | Bind the unique provider payment ID to the operation and mark it `receipt_recorded`. | After this commit, even a restart cannot erase the wallet’s evidence that the customer paid. |
| Settle the wallet | Increase the balance to €15.25, advance the ledger sequence, add the `+€5.25` posting, finalize the operation with its result, and insert the outbox event. | A credit must not exist without its posting, a successful operation without its credit, or a committed credit without an event waiting to be sent. |

**Why two transactions?** Suppose the outbox insert fails. Settlement rolls back: the balance remains €10, no posting commits, and the operation is not marked successful. The *earlier* receipt survives. Once the obstruction is removed, the wallet can retry the local settlement **without calling Stripe again**. If the receipt had been written in the failed settlement transaction, it would have rolled back too.

## 4. Practice the crash scenarios

| Where the process stops | What is known | Safe next action |
|---|---|---|
| Before reservation commits | That attempt did not dispatch a charge. | A retry can compete to reserve. |
| After reservation, without a recorded receipt | The operation exists. The record alone cannot tell us whether dispatch occurred. | Do not charge again. Seek provider evidence or leave it in review. |
| After receipt commit, before settlement | Payment was accepted; local credit is incomplete. | Resume local settlement without a charge request. |
| After settlement commit, before the HTTP reply | The credit and the original result are durable. | Replay the saved result; do not credit again. |
| After Kafka acceptance, before Mongo acknowledgment | The event may already have reached a consumer. | Redelivery is possible; consumers deduplicate by `eventId`. |

**“Retry” is not one policy.** Retrying a labeled transient *local transaction*, replaying an HTTP request using the same key, redelivering a Kafka event, and repeating a card charge are four distinct actions. The wallet has safeguards for the first three. It avoids the fourth. An unknown Mongo commit result is not permission to rerun the transaction body blindly, either.

## 5. Three jobs, three questions

**Payment reconciliation — “Did the customer pay, and do we owe them credit?”** A worker can settle an existing receipt. For an uncertain operation it can look up provider evidence using the reference created before dispatch and verify reference, currency, and amount. Matching evidence can resolve the payment; missing or contradictory evidence is not permission to credit or recharge. Automated lookup depends on the provider contract.

**Outbox relay — “Did downstream systems hear about a committed change?”** Kafka does not participate in the Mongo transaction. The wallet writes an outgoing event alongside the credit; a worker later publishes it and acknowledges it in Mongo after Kafka accepts it. A crash between publish and acknowledgment can produce a duplicate. This is **at-least-once delivery**. Kafka being down need not undo a customer’s credit.

**Balance audit — “Does the balance agree with the ledger at the same point in history?”** Start at an approved opening balance or verified checkpoint. Add contiguous signed postings through the historical cutoff sequence and compare the result and currency with the wallet snapshot. A mismatch blocks the wallet’s **audit schedule**, not necessarily its use; the auditor does not repair money. An expired snapshot is a distinct incident, not proof of a wrong balance. Rolling checkpoints reduce repeated scans but no longer detect later changes to an already verified ledger prefix.

These jobs are opt-in. Where workers can overlap, a **lease** grants temporary ownership and a **fencing token** stops an old owner from finishing after another worker takes over. A lease says “you may work now”; a token lets Mongo reject “I finished” from someone whose turn has expired.

## 6. Defend the technology choices

| Interview question | Answer grounded in this service |
|---|---|
| Why Mongo transactions? | A single-document write is atomic, but balance, operation, posting, and outbox live in separate documents. Replica-set transactions let settlement commit them as one local fact. |
| Why WebFlux? | The request spends time waiting on Mongo and HTTP. `Mono` represents at most one asynchronous result; `Flux` represents a stream. Composing them avoids blocking a request thread. Reactive code does **not** prevent races or prove higher throughput. |
| Why keep both balance and ledger? | The balance makes lookup cheap. Postings explain *why* money moved and allow a separate audit calculation. Settlement updates both together. |
| Why guard an internal spend in the database? | Two callers can both read €10 and decide an €8 spend is affordable. The decisive sufficient-funds check must guard the write, not just an earlier Java `if`. A rejected spend creates no debit posting. |
| Is this “exactly once”? | State the boundary instead: one reservation winner may dispatch, a recorded payment can be settled without applying the credit twice, outgoing events may repeat, and a remote outcome can remain unknown. |

## 7. Tell the development story

Explain the design in this order: **lookup → safe local mutations → external payment coordination → recovery and messaging → auditing and operational hardening**. Each step answers a question the previous one could not: *What is the balance? Can two writes race? What if the card was charged but the wallet wasn’t credited? How do we recover or notify others? How do we verify the numbers later?*

Read these in order rather than starting with the entire class hierarchy:

1. [`WalletControllerV1`](../wallet/src/main/java/com/playtomic/tests/wallet/controllers/WalletControllerV1.java) — what a caller sends and receives.
2. [`WalletMutationService`](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletMutationService.java) — replay, conflict, and who may contact a provider.
3. [`WalletOperationService`](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletOperationService.java) — find the reservation, receipt, and settlement boundaries.
4. [`WalletApplicationIT`](../wallet/src/test/java/com/playtomic/tests/wallet/WalletApplicationIT.java) — read the concurrent same-key case and the failed-outbox/retained-receipt case. For each, ask: *which incorrect implementation would this test catch?*
5. [System design](SAD.md), [top-up replay diagram](top-up-replay.svg), and [provider payment diagram](provider-payment.svg) — revisit the pictures once each component has a purpose. Use the [run guide](run-wallet.md) to try the local demo.

Be candid about scope: this is a demo with tested payment failure handling, not a production payment platform. Production owner authorization, payment-data handling, and a verified real-provider recovery contract are not established by a passing simulator test.

## 8. Interview drill

**Question:** Stripe charged the card. Your service crashed before saving the receipt. The customer presses Pay again with the same key. What happens?

Pause and answer aloud before reading on. Cover three things: who may dispatch, what evidence exists, and what the service does when evidence is missing.

**Model answer:** “We find the existing reservation, so the retry does not dispatch another charge. Without a receipt we cannot yet credit the wallet. We look for matching provider evidence using the original reference. If it establishes acceptance, we record the receipt and settle locally. If it doesn’t, the operation stays in review. We prefer a visible unresolved payment to either charging twice or inventing a credit.”
