# Wallet balance audit

The wallet service appends an exact signed Decimal128 posting to `wallet_ledger` in the same local transaction as each successful credit or debit, its per-wallet sequence increment, operation finalization and balance event. Replays, denied spends, uncommitted changes, payment reservations and receipts are not postings. The ledger ID is the opaque wallet ID plus `:` plus its decimal sequence. Only the wallet writer should have insert access to the ledger; deny updates and deletes to runtime principals. There is no history endpoint or automatic balance repair.

## Enroll wallets prospectively

1. Back up the named database. Stop all old writers and recovery workers; do not mix writer versions. Roll out the ledger-writing version everywhere. Enrollment requires a verified opening balance, not an inference from legacy operation records. No wallet is automatically certified or provisioned.
2. While writers are paused, run `deployment/enroll-wallet-audit.js` with `mongosh` against the intended replica-set database for each approved wallet. Provide `AUDIT_WALLET_ID`, `AUDIT_CURRENCY` and exact decimal `AUDIT_OPENING` from the signed-off opening evidence. A mismatch, missing wallet or repeat enrollment fails. Keep the approval evidence separately. The script anchors the amount to the existing sequence (zero before the first posting); prior periods are not covered.
3. Resume writers. The first cut-off is the next 00:00 UTC. A separate deployment may run the same wallet image with `WALLET_AUDIT_ENABLED=true` and `SPRING_MAIN_WEB_APPLICATION_TYPE=none`; leave the flag off on request-serving pods if desired. Set `SPRING_KAFKA_BOOTSTRAP_SERVERS` and provision both topics listed under [Monitoring boundary](#monitoring-boundary). Disable unrelated workers in the audit deployment.

## What a checkpoint proves

The schedule is persisted per wallet. Each tick claims due work oldest first rather than depending on an invocation at midnight. At the last Mongo logical timestamp **before** the cut-off second, a primary snapshot read returns the persisted currency, balance and sequence. A transaction committing at or after the boundary belongs to the next period, regardless of when its provider call started. Keep replica-set clocks synchronized.

The worker starts from the schedule's `verifiedBalance` and adds only postings after `verifiedSequence`, up to and including the snapshot sequence. It checks sequence continuity, currency and exact balance against the historical snapshot, not the live wallet. New and legacy schedules without either verified field start from their approved enrollment balance and sequence. A partial pair is invalid. Later audits do not detect edits or deletions in an already verified ledger prefix: protect both the ledger and the schedule from unauthorized writes.

On agreement, the result transaction writes `calculatedBalance`, `auditedLedgerSequence`, `cutoffAt`, and `calculationTimestamp` on the wallet, records the verified pair on the schedule and advances the cutoff one UTC day. The live `balance` and enrollment fields are untouched. The transaction checks the claim token, expected cut-off and lease before making any change. An expired worker cannot commit after takeover. On disagreement it blocks that wallet's schedule without advancing its verified pair, writes protected evidence to `wallet_balance_audit`, and enqueues an opaque alert in `wallet_audit_alert_outbox`. Other wallets can continue. Investigate blocked wallets against trusted evidence; do not edit ledger rows or advance a checkpoint to silence an alert.

**Historical retention is a deployment requirement.** Configure MongoDB's `minSnapshotHistoryWindowInSeconds` on all eligible replica-set members to exceed the longest supported outage **plus** backlog processing time. Budget disk and test catch-up at the expected volume. A transient read failure logs `audit.run_failed` and leaves the cutoff due for retry. Only a historical read rejected with MongoDB's `SnapshotTooOld` error name blocks the schedule with `blockedReason: snapshot_too_old`. The lease holder records the unchanged cutoff in `wallet_balance_audit` and queues an incident in the same transaction. No balance comparison, checkpoint advance or wallet balance change occurs. Other wallets remain eligible.

**Responding to an expired snapshot:** use the event ID to find the protected audit record and its wallet and cutoff. Recover trusted point-in-time backup or archived cutoff evidence before resolving the blocked audit. Do not substitute today's balance, clear the block to force a retry, or skip the cutoff. Monitor oldest due cutoff, blocked schedules, snapshot history and unpublished alert age even when workers are down.

## Monitoring boundary

Provision two distinct Kafka topics and grant the audit producer write access and the monitoring consumer read access:

| Event | Default topic | Override | Meaning |
| --- | --- | --- | --- |
| `WalletBalanceDiscrepancy` | `wallet.audit.alerts.v1` | `WALLET_AUDIT_TOPIC` | The historical comparison completed and disagreed. |
| `AuditSnapshotExpired` | `wallet.audit.incidents.v1` | `WALLET_AUDIT_INCIDENT_TOPIC` | Mongo no longer has the snapshot. The balance is unverified, not necessarily wrong. |

Stop all older **audit workers** before starting upgraded workers: old relays cannot route incident rows. The new relay accepts existing discrepancy rows without an event type. Discrepancies log `audit.balance_discrepancy`; expired snapshots log `audit.snapshot_expired` after commit. Both Kafka payloads contain only `schemaVersion: 1`, `eventType` and `eventId`. The ID is also the Kafka key and protected evidence ID. Limit access to evidence; no money or wallet ID is sent to Kafka. Mongo acknowledges publication only after broker acceptance. Delivery is at least once: deduplicate by `eventId`. A broker outage leaves the incident durable. Kafka acceptance is not pager delivery: deployment owns the consumer, retention and escalation. `audit.alert_delivery_incomplete` reports a failed relay attempt.