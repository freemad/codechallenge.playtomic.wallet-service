# Wallet service: packages, members and data model

Use this guide to trace a request or look up a declaration. The catalog covers production Java in `wallet/src/main/java`, including private helpers, overloads, nested records, enum constants and anonymous route handlers. `common` supplies infrastructure and `simulator` is a separate fixture service; their internals are not wallet packages. For concrete HTTP examples see the [API reference](wallet-reference.md); for operator actions see the [runbook](run-wallet.md).

## Follow a top-up

1. `WalletControllerV1.topUp` checks the demo card and idempotency header. `WalletMutationService` derives a wallet-scoped operation ID. A matching replay returns the recorded state or resumes **local** settlement; different inputs with the same key conflict.
2. `WalletOperationService.reserve` inserts the operation. For top-ups, it fences the wallet and checks that all unsettled credits fit exactly in Decimal128. Only the reservation winner calls the payment provider. A timeout after dispatch means **unknown**, not declined.
3. `recordReceipt` commits the provider receipt and `receipt_recorded` state together. `apply` then credits the wallet, increments its sequence, inserts a posting, finalizes the operation and inserts its balance event in a separate local transaction. If settlement fails, the receipt remains recoverable.
4. `WalletOutboxRelay` sends the event to Kafka before acknowledging it in Mongo. If acknowledgment fails after broker acceptance, delivery may repeat with the same event ID. `WalletReconciliationJob` may repeat an evidence lookup or local settlement, never the charge POST.

## Collection dictionary

Mongo `_id` is unique in every collection. References below are application-level links, not database foreign keys. Java `BigDecimal` money stored by the wallet is BSON Decimal128. The operation amount is positive; the posting delta carries the sign. Compare amounts numerically, not by decimal scale.

| Collection | Identity, relationships and interpretation |
|---|---|
| `wallets` | `_id` is an opaque string even if it looks like an ObjectId. `balance` and `currency` describe live funds. `ledgerSequence` advances with each posting. `auditedLedgerSequence`, `calculatedBalance`, `calculationTimestamp` and `cutoffAt` describe the historical comparison, not the live balance. `admissionVersion` is incremented directly to serialize top-up admission without creating a posting. |
| `wallet_operations` | `_id` is the SHA-256 hex digest of the length-prefixed wallet/key input. `walletId`, `type`, `amount`, `currency` and effective `provider` establish replay equivalence. `providerReference` identifies evidence at the provider. `status` and `updatedAt` drive recovery; `resultingBalance` is the recorded post-balance. Query indexes: `(walletId,type,status)` and `(type,status,updatedAt,_id)`, neither unique. |
| `wallet_payment_receipts` | `_id` **is** `providerPaymentId`; `operationId` identifies the reservation and `recordedAt` dates acceptance by the wallet. Duplicate `_id` cannot authorize a second credit. |
| `wallet_ledger` | Append-only posting. `_id` is `walletId:sequence`; `(walletId,sequence)` is also unique. `currency` and signed `delta` describe a single committed change. Rejected spends have no posting. |
| `wallet_outbox` | `_id` is the operation ID and becomes `eventId`. `walletId` is the Kafka key. `eventType` is a numeric storage code; `schemaVersion` versions the event. `amount`, `currency`, `resultingBalance` and `occurredAt` are business data. `availableAt`, `leaseToken`, `publishedAt` govern delivery. Claim index: `(publishedAt,availableAt,_id)`. |
| `wallet_job_leases` | `_id` names the job. `token` identifies this owner and `expiresAt` bounds ownership; release checks the token. |
| `wallet_audit_schedule` | `_id` identifies the wallet. `currency`, `openingBalance` and `openingSequence` are the approved baseline. `verifiedBalance` and `verifiedSequence` form the latest verified pair. `nextCutoff`, `availableAt`, `token` and `blocked` control claiming. Snapshot expiry can add raw `blockedReason`. Due index: `(blocked,nextCutoff)`. |
| `wallet_balance_audit` | Raw BSON evidence. Both shapes carry `_id`, `walletId`, `cutoffAt`, `result`. A `balance_discrepancy` adds expected `currency`, observed `persistedCurrency`, `calculationTimestamp`, `ledgerSequence`, `persistedBalance`, `calculatedBalance` and `continuous` (posting sequence/currency checks). `snapshot_too_old` adds `detectedAt` instead: no historical comparison was possible. Neither incident repairs the wallet. |
| `wallet_audit_alert_outbox` | Raw BSON. `_id` links to the evidence; `eventType` distinguishes discrepancy from snapshot expiry (absent on legacy discrepancy rows). `availableAt`, `token` and `publishedAt` control delivery. Claim index: `(publishedAt,availableAt)`. Only schema version, event type and event ID leave in the alert payload. |
| `stripe_charges` (simulator-owned) | `_id` is the reference UUID string. `amount` is Decimal128, `currency` scopes it, `status` is `1` accepted or `2` declined, and `receiptId` identifies an accepted charge. A missing record is not a decline. See [provider document](../simulator/src/main/java/com/playtomic/tests/simulator/entities/StripeChargeDocument.java). |

## Reading the member catalog

Each type links to its declaration. Field signatures are Java names, not necessarily JSON or BSON names. PayPal `currency`/`units` map to `currency_code`/`purchase_units`; Redsys uses `Ds_MerchantParameters`, `Ds_SignatureVersion`, `Ds_Signature` and uppercase `DS_MERCHANT_*` authorization fields. Redsys amount text denotes minor units; PayPal amount text denotes major units. Wallet operation type/status and balance-event type use explicit storage codes, never Java ordinals.

A `Mono` can emit one value, complete empty, or fail. Empty on a conditional Mongo write means its guard missed; empty on lookup means absent. A present row that cannot map is not an absent wallet. A successful `Outcome` may carry an operation in review or rejected state: success of the call is not success of the payment.

The catalog lists **explicit declarations**. Record components also generate same-name accessors and a canonical constructor. Lombok generates accessors, constructors and value methods according to each type’s annotations; generated code, inherited framework CRUD and `Object` methods are not repeated for each type. Generic writes on wallet entity services are explicitly rejected in favor of wallet commands.

## Package index

- [configs](#pkg-configs) — Binds worker and provider settings, configures Mongo durability and decides which demo handlers exist.
- [constants](#pkg-constants) — Defines shared wallet protocol constants and worker initialization policy.
- [contracts](#pkg-contracts) — Defines the model-facing persistence and local transaction boundaries.
- [controllers](#pkg-controllers) — Maps wallet use cases and their outcomes to HTTP; it does not mutate Mongo directly.
- [dtos](#pkg-dtos) — Defines wallet HTTP, balance-event and provider transport shapes.
- [entities](#pkg-entities) — Maps wallet-owned Mongo documents; see the collection dictionary above for keys and raw BSON fields.
- [enums](#pkg-enums) — Separates domain states, storage codes, event labels and wallet errors.
- [exceptions](#pkg-exceptions) — Carries classified wallet failures across the application boundary.
- [http.stripe](#pkg-http-stripe) — Compatibility facade for charge and provider refund, not wallet purchase reversal.
- [jobs](#pkg-jobs) — Recovers uncertain operations and schedules cutoff audits and incident delivery.
- [mappers](#pkg-mappers) — Converts between entity, model and transport representations; mapping alone performs no I/O.
- [messaging](#pkg-messaging) — Publishes committed balance events and fences their acknowledgment.
- [models](#pkg-models) — Holds application data and outcome semantics, independent of HTTP and BSON.
- [observability](#pkg-observability) — Records structured wallet events and bounded operation metrics.
- [repositories](#pkg-repositories) — Owns indexes, conditional writes, claims and reactive Mongo transactions.
- [root](#pkg-root) — Starts the service and wires shared infrastructure.
- [services](#pkg-services) — Coordinates lookup, reservation, external dispatch and local settlement.
- [services.adapter](#pkg-services-adapter) — Interprets provider-specific decisions; PayPal and Redsys fixtures are not fallback top-up providers.
- [services.client](#pkg-services-client) — Owns outbound provider HTTP calls, deadlines and wire parsing.
- [services.entity](#pkg-services-entity) — Maps persistence results to models and exposes wallet-specific guarded writes.

<a id="pkg-configs"></a>
## `configs`

Binds worker and provider settings, configures Mongo durability and decides which demo handlers exist.

### [WalletAuditProps](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletAuditProps.java#L9)

Defines lease, deadline, batch and alert topic settings for the cutoff audit.

**Fields**

- `String topic` — Kafka destination for this publisher’s events.
- `String incidentTopic` — Kafka destination for a snapshot-expiry incident.
- `Duration interval` — Delay between scheduled runs.
- `Duration lease` — Duration of exclusive claim before work becomes eligible again.
- `Duration timeout` — Deadline for the named work, run, send, HTTP response or connection respectively.
- `int batchSize` — Upper bound on items selected or attempted per batch.

**Methods and constructors**

- `WalletAuditProps(String topic, String incidentTopic, Duration interval, Duration lease, Duration timeout, int batchSize)` — Binds the settings for wallet audit.

### [WalletMongoConfiguration](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletMongoConfiguration.java#L18)

Sets database durability, numeric conversions and transaction boundaries.

**Methods and constructors**

- `MongoClientSettingsBuilderCustomizer walletMongoDurability()` — Configures primary reads and majority read/write concerns.
- `ReactiveMongoTransactionManager walletMongoTransactionManager(ReactiveMongoDatabaseFactory factory)` — Builds the reactive transaction manager with wallet-specific transaction options.
- `TransactionalOperator walletTransactions(ReactiveMongoTransactionManager manager)` — Wraps the manager in a reactive transactional operator.
- `MongoCustomConversions walletMongoConversions()` — Registers explicit numeric enum converters rather than persisting enum ordinals.

### [WalletOutboxProps](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletOutboxProps.java#L10)

Controls batch publication, claim leases and send deadlines for wallet events.

**Fields**

- `String PREFIX` — Defines prefix for this component: `"wallet.outbox"`.
- `Duration interval` — Delay between scheduled runs.
- `String topic` — Kafka destination for this publisher’s events.
- `Duration claimLease` — Duration of exclusive claim before work becomes eligible again.
- `Duration sendTimeout` — Deadline for the named work, run, send, HTTP response or connection respectively.
- `int batchSize` — Upper bound on items selected or attempted per batch.

**Methods and constructors**

- `WalletOutboxProps(Duration interval, String topic, Duration claimLease, Duration sendTimeout, int batchSize)` — Binds the settings for wallet outbox.

### [WalletPaymentConfiguration](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletPaymentConfiguration.java#L23)

Wires provider clients, dispatch policy and circuit breaker.

**Fields**

- `String PAYMENT_CIRCUIT_BREAKER` — Defines payment circuit breaker for this component: `"wallet-payment"`.

**Methods and constructors**

- `WebClient stripeWebClient(NonRetryingWebClientFactory factory, WalletPaymentProviderProps settings)` — Creates a dedicated WebClient with the named provider’s connect timeout.
- `WebClient paypalWebClient(NonRetryingWebClientFactory factory, WalletPaymentProviderProps settings)` — Creates a dedicated WebClient with the named provider’s connect timeout.
- `WebClient redsysWebClient(NonRetryingWebClientFactory factory, WalletPaymentProviderProps settings)` — Creates a dedicated WebClient with the named provider’s connect timeout.
- `WalletTopUpProviders walletTopUpProviders(WalletPaymentProviderProps settings, StripeAdapter stripe, Environment environment)` — Builds the dispatch registry subject to the configured Stripe endpoint and local-demo policy.
- `ReactiveCircuitBreaker walletPaymentCircuitBreaker(CommonProps common)` — Builds the payment circuit breaker from shared resilience settings.

### [WalletPaymentProviderProps](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletPaymentProviderProps.java#L15)

Binds endpoint and timeout settings by payment provider identifier.

**Fields**

- `String STRIPE` — Defines stripe for this component: `"stripe"`.
- `String PAYPAL` — Defines paypal for this component: `"paypal"`.
- `String REDSYS` — Defines redsys for this component: `"redsys"`.
- `Map<String, Provider> paymentProviders` — Provider registry or settings keyed by provider identifier.

**Methods and constructors**

- `WalletPaymentProviderProps(Map<String, Provider> paymentProviders)` — Binds the settings for wallet payment provider.
- `Provider provider(String name)` — Returns configuration for the named provider, rejecting an unconfigured name.
- `boolean isHttpUri(URI uri)` — Requires HTTP or HTTPS and a host.
- `void validateEndpoint(URI uri, String property)` — Rejects invalid fixture URLs and endpoints containing credentials, query or fragment.

### [WalletPaymentProviderProps.Provider](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletPaymentProviderProps.java#L45)

Defines the endpoints, timeouts and local top-up policy for one provider.

**Fields**

- `URI chargesUri` — Configured provider endpoint; the refund URI is a template containing the payment ID placeholder.
- `String refundsUri` — Configured provider endpoint; the refund URI is a template containing the payment ID placeholder.
- `URI ordersUri` — Configured provider endpoint; the refund URI is a template containing the payment ID placeholder.
- `URI authorizationUri` — Configured provider endpoint; the refund URI is a template containing the payment ID placeholder.
- `Duration connectTimeout` — Deadline for the named work, run, send, HTTP response or connection respectively.
- `Duration requestTimeout` — Deadline for the named work, run, send, HTTP response or connection respectively.
- `boolean topUpEnabled` — Whether this provider is configured for top-up dispatch.
- `URI localTopUpAllowedChargeUri` — Explicitly approved local destination for demo charges.

**Methods and constructors**

- `Provider(URI chargesUri, String refundsUri, URI ordersUri, URI authorizationUri, Duration connectTimeout, Duration requestTimeout, boolean topUpEnabled, URI localTopUpAllowedChargeUri)` — Binds the settings for one payment provider.

### [WalletReconciliationProps](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletReconciliationProps.java#L10)

Controls how often and how long reconciliation processes stale operations.

**Fields**

- `String PREFIX` — Defines prefix for this component: `"wallet.reconciliation"`.
- `Duration interval` — Delay between scheduled runs.
- `Duration lease` — Duration of exclusive claim before work becomes eligible again.
- `Duration runTimeout` — Deadline for the named work, run, send, HTTP response or connection respectively.
- `Duration stalePendingAge` — Minimum age before a pending payment is moved to review.
- `Duration receiptDelay` — Minimum age before reconciliation retries local receipt settlement.
- `int batchSize` — Upper bound on items selected or attempted per batch.

**Methods and constructors**

- `WalletReconciliationProps(Duration interval, Duration lease, Duration runTimeout, Duration stalePendingAge, Duration receiptDelay, int batchSize)` — Binds the settings for wallet reconciliation.

### [WalletTopUpHttpConfiguration](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletTopUpHttpConfiguration.java#L17)

Keeps unauthenticated local-demo handlers out of the routing table by default.

**Methods and constructors**

- `WebFluxRegistrations walletTopUpHttpRegistrations(WalletTopUpHttpProps props, Environment environment)` — Omits annotated demo handlers from the route table when disabled; delegates other mappings to WebFlux.

### [WalletTopUpHttpConfiguration.LocalTopUpRoute](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletTopUpHttpConfiguration.java#L20)

Marks handlers registered only when local top-up HTTP access is enabled.

### [WalletTopUpHttpConfiguration.anonymous](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletTopUpHttpConfiguration.java#L31)

Binds worker and provider settings, configures Mongo durability and decides which demo handlers exist.

**Methods and constructors**

- `RequestMappingHandlerMapping getRequestMappingHandlerMapping()` — Creates the handler mapping that omits disabled local top-up routes.

### [WalletTopUpHttpConfiguration.anonymous.anonymous](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletTopUpHttpConfiguration.java#L35)

Binds worker and provider settings, configures Mongo durability and decides which demo handlers exist.

**Methods and constructors**

- `RequestMappingInfo getMappingForMethod(Method method, Class<?> handlerType)` — Omits annotated demo handlers from the route table when disabled; delegates other mappings to WebFlux.

### [WalletTopUpHttpProps](../wallet/src/main/java/com/playtomic/tests/wallet/configs/WalletTopUpHttpProps.java#L8)

Controls exposure of the demo HTTP routes and the permitted synthetic card.

**Fields**

- `String DEMO_PROFILE` — Defines demo profile for this component: `"local-top-up"`.
- `String LOOPBACK_ADDRESS` — Defines loopback address for this component: `"127.0.0.1"`.
- `String APPROVED_SYNTHETIC_CARD_NUMBER` — Defines approved synthetic card number for this component: `"4242424242424242"`.
- `boolean enabled` — Whether demo-only HTTP handlers are registered.
- `String syntheticCardNumber` — Only card number permitted by the demo HTTP policy.

**Methods and constructors**

- `WalletTopUpHttpProps(boolean enabled, String syntheticCardNumber)` — Binds the settings for wallet top up http.
- `boolean acceptsCardNumber(String cardNumber)` — Checks the submitted number against the synthetic card allowed for the local demo.
- `boolean isEnabled()` — Returns the configured demo route switch.
- `void requireApprovedExposure(Environment environment)` — Rejects demo exposure outside the approved profile and loopback binding.

<a id="pkg-constants"></a>
## `constants`

Defines shared wallet protocol constants and worker initialization policy.

### [StripeParam](../wallet/src/main/java/com/playtomic/tests/wallet/constants/StripeParam.java#L7)

Wire names used by the Stripe client.

**Fields**

- `String PAYMENT_ID_PLACEHOLDER` — Defines payment id placeholder for this component: `"{payment_id}"`.
- `String CREDIT_CARD_FIELD` — Defines credit card field for this component: `"credit_card"`.
- `String AMOUNT_FIELD` — Defines amount field for this component: `"amount"`.

### [WalletEventParam](../wallet/src/main/java/com/playtomic/tests/wallet/constants/WalletEventParam.java#L7)

Schema version assigned to new wallet balance events.

**Fields**

- `int SCHEMA_VERSION_V1` — Defines schema version v1 for this component: `1`.

### [WalletWorkerParam](../wallet/src/main/java/com/playtomic/tests/wallet/constants/WalletWorkerParam.java#L8)

Shared index initialization policy for background workers.

**Fields**

- `Duration INDEX_SUCCESS_TTL` — Defines index success ttl for this component: `Duration.ofMillis(Long.MAX_VALUE)`.

**Methods and constructors**

- `WalletWorkerParam()` — Prevents instantiation of this constants/helper class.
- `Mono<T> cacheSuccessfulIndex(Mono<T> source)` — Shares successful index initialization without permanently caching a failed attempt.

<a id="pkg-contracts"></a>
## `contracts`

Defines the model-facing persistence and local transaction boundaries.

### [IWalletEntityService](../wallet/src/main/java/com/playtomic/tests/wallet/contracts/IWalletEntityService.java#L14)

Reuses shared reads and mapping; service writes require dedicated commands.

**Methods and constructors**

- `IEntityToModelMapper<E, M, String> getMapper()` — Returns the mapper between wallet entities and application models.
- `Function<E, Mono<M>> getMonoModelConverter()` — Returns the deferred converter from a persistence entity to its model.
- `Function<M, Mono<E>> getMonoEntityConverter()` — Returns the deferred converter from a model to its persistence entity.
- `Mono<M> save(M model)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<M> save(Mono<M> model)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<M> update(M model)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Flux<M> saveAll(Collection<M> models)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Flux<M> saveAll(Flux<M> models)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<Void> delete(M model)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<Void> deleteAll(Collection<M> models)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<Void> deleteAll(Flux<M> models)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<Void> deleteAll()` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<Void> deleteById(String id)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `Mono<Void> deleteAllById(Collection<String> ids)` — Rejects generic writes; callers must use a wallet-specific mutation that enforces its invariants.
- `UnsupportedOperationException unsupportedWrite()` — Constructs the error raised instead of allowing generic CRUD to bypass wallet commands.

### [IWalletTransactions](../wallet/src/main/java/com/playtomic/tests/wallet/contracts/IWalletTransactions.java#L6)

Transaction support for local wallet writes; never wrap remote payment calls.

**Methods and constructors**

- `Mono<T> execute(Mono<T> work)` — Executes the supplied reactive work in a wallet transaction.
- `boolean isDuplicateKey(Throwable error)` — Reports whether the failure represents a duplicate persistence key.

<a id="pkg-controllers"></a>
## `controllers`

Maps wallet use cases and their outcomes to HTTP; it does not mutate Mongo directly.

### [WalletControllerV1](../wallet/src/main/java/com/playtomic/tests/wallet/controllers/WalletControllerV1.java#L36)

Exposes wallet lookup and the opt-in local top-up handlers.

**Fields**

- `WalletLookupService walletService` — Looks up wallet models without exposing Mongo entities.
- `WalletResponseMapperV1 walletResponseMapper` — Maps application results into the endpoint’s versioned response DTO.
- `WalletMutationService mutations` — Executes idempotent wallet mutation commands.
- `WalletTopUpResponseMapperV1 topUpMapper` — Maps application results into the endpoint’s versioned response DTO.
- `WalletTopUpProviders paymentProviders` — Provider registry or settings keyed by provider identifier.
- `WalletTopUpHttpProps topUpHttpProps` — Checks demo exposure and approved synthetic-card settings.
- `String PAYMENT_PROVIDERS_SEGMENT` — Defines payment providers segment for this component: `"payment-providers"`.
- `String WALLET_PATH` — Defines wallet path for this component: `"/{id:(?!(?:log|" + PAYMENT_PROVIDERS_SEGMENT + ")\\z)[\\s\\S]+}"`.

**Methods and constructors**

- `Mono<ResponseEntity<ResponseDtoV1>> log()` — Returns a timestamp in the response envelope for a smoke check.
- `Mono<ResponseEntity<ResponseDtoV1>> getWallet(String id, ServerWebExchange exchange)` — Looks up the wallet by identifier and returns its result or mapped error in the HTTP envelope.
- `ResponseEntity<ResponseDtoV1> getPaymentProviders()` — Lists configured top-up providers without probing availability or charging a card.
- `Mono<ResponseEntity<ResponseDtoV1>> topUp(String id, String key, WalletTopUpRequestDtoV1 request, ServerWebExchange exchange)` — Handles a local-demo card top-up; requires the configured synthetic card and exactly one nonblank idempotency key.
- `ResponseEntity<ResponseDtoV1> invalidTopUp(String message, String correlationId)` — Wraps an invalid request as a wallet failure and maps it through normal top-up response handling.
- `ResponseEntity<ResponseDtoV1> toTopUpResponse(Outcome<WalletOperationModel, Error> outcome, String correlationId)` — Maps the operation or error to a no-store response with the status appropriate to its state.
- `HttpStatus topUpStatus(Outcome<WalletOperationModel, Error> outcome)` — Distinguishes success (200), unresolved work (202), decline (422), provider unavailable (503), and input, not-found, conflict or server errors.
- `HttpStatus lookupStatus(Outcome<WalletModel, Error> outcome)` — Maps success to 200, invalid ID to 400, missing wallet to 404, and unexpected errors to 500.

### [WalletHttpResponses](../wallet/src/main/java/com/playtomic/tests/wallet/controllers/WalletHttpResponses.java#L16)

Builds envelopes, status codes and cache headers.

**Methods and constructors**

- `ResponseEntity<ResponseDtoV1> toResponse(Outcome<S, Error> outcome, String correlationId, Function<S, D> mapper, HttpStatus status, CacheControl cacheControl)` — Maps success/error through the envelope and hides internal error messages on HTTP 500.
- `ResponseEntity<ResponseDtoV1> toResponse(IDto result, CacheControl cacheControl)` — Wraps a result DTO in an HTTP 200 envelope.
- `ResponseEntity<ResponseDtoV1> toResponse(ResponseDtoV1 response, HttpStatus status, CacheControl cacheControl)` — Builds the response with the chosen status and cache policy.

<a id="pkg-dtos"></a>
## `dtos`

Defines wallet HTTP, balance-event and provider transport shapes.

### [FixtureWire](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L7)

Wire values for the PayPal and unsigned Redsys fixtures; never wallet operations.

### [FixtureWire.Amount](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L9)

PayPal monetary amount in major units.

**Fields**

- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `String value` — PayPal amount expressed as decimal text in major units.

### [FixtureWire.Unit](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L11)

One purchase unit requested from the fixture.

**Fields**

- `Amount amount` — Monetary magnitude; its currency and representation belong to this contract.

### [FixtureWire.Create](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L13)

Order creation request.

**Fields**

- `String intent` — PayPal instruction identifying the intended capture flow.
- `List<Unit> units` — PayPal purchase units in the creation request (`purchase_units`).

### [FixtureWire.Created](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L15)

Order identity and approval state returned at creation.

**Fields**

- `String id` — Identity of the provider order.
- `String status` — Current state in this type’s own protocol; do not substitute an HTTP status code.

### [FixtureWire.Capture](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L17)

Capture response projected from the one supported purchase unit.

**Fields**

- `boolean unprocessable` — Whether the fixture returned an unprocessable capture.
- `String name` — Provider error name.
- `String issue` — Provider’s detailed reason for a rejected capture.
- `String orderId` — Provider order identifier, not a wallet operation key.
- `String status` — Current state in this type’s own protocol; do not substitute an HTTP status code.
- `String captureId` — Provider-issued identity of an accepted payment, distinct from the wallet operation ID.
- `String captureStatus` — Provider state of the capture, distinct from the order’s status.
- `Amount amount` — Monetary magnitude; its currency and representation belong to this contract.

### [FixtureWire.Envelope](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L20)

Unsigned Redsys transport envelope.

**Fields**

- `String parameters` — Encoded Redsys merchant parameters (`Ds_MerchantParameters`).
- `String version` — Fixture signature version.
- `String signature` — Fixture signature marker, not a production cryptographic signature.

### [FixtureWire.Authorization](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/FixtureWire.java#L23)

Redsys authorization request, before encoding.

**Fields**

- `String order` — Provider order identifier, not a wallet operation key.
- `String amount` — Redsys authorization amount encoded as a minor-unit string.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `String type` — Redsys transaction type.

### [StripeDtos](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/StripeDtos.java#L20)

Groups request and receipt types for the Stripe simulator protocol.

### [StripeDtos.StripeDto](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/StripeDtos.java#L23)

Provides the version shared by Stripe transport objects.

**Methods and constructors**

- `String getVersion()` — Returns the version of the transport representation.

### [StripeDtos.ChargeRequestDto](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/StripeDtos.java#L33)

Carries the card and amount sent to the charge endpoint.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String creditCardNumber` — Card input sent to the charge provider, not a field in the wallet operation journal.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.

**Methods and constructors**

- `String getType()` — Returns the transport type discriminator.

### [StripeDtos.ChargeReceiptDto](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/StripeDtos.java#L55)

Carries the receipt identifier returned by the charge endpoint.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Identity of the accepted provider payment.

**Methods and constructors**

- `ChargeReceiptDto(String id)` — Creates a wire receipt for the supplied payment identifier.
- `String getType()` — Returns the transport type discriminator.

### [StripeDtos.RefundRequestDto](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/StripeDtos.java#L79)

Identifies the payment to refund through the provider.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String paymentId` — Identifies the original provider payment for a refund.

**Methods and constructors**

- `String getType()` — Returns the transport type discriminator.

### [WalletBalanceEventDtoV1](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/WalletBalanceEventDtoV1.java#L14)

Version-one payload describing a wallet balance event.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String type` — Transport discriminator `"wallet-balance-event"`.
- `String version` — Version of this transport representation: `"1"`.
- `String eventId` — Stable identity consumers can use to deduplicate delivery.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `String eventType` — Identifies the kind of notification, independently of its schema version.
- `int schemaVersion` — Version of the event payload contract, not the operation state.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `BigDecimal resultingBalance` — Balance captured at successful settlement, not the current balance on replay.
- `Instant occurredAt` — Time of the underlying balance change, not Kafka delivery time.

### [WalletPaymentProvidersResponseDtoV1](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/WalletPaymentProvidersResponseDtoV1.java#L11)

Lists providers configured for wallet top-ups, not their live readiness.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `List<String> providers` — Available top-up adapter identifiers or their dispatch strategies, not live health results.

**Methods and constructors**

- `String getType()` — Returns the transport type discriminator.
- `String getVersion()` — Returns the version of the transport representation.

### [WalletResponseDtoV1](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/WalletResponseDtoV1.java#L13)

Version-one wallet lookup result containing identity, balance and currency.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String type` — Transport discriminator `"wallet-response"`.
- `String version` — Version of this transport representation: `"1"`.
- `String id` — Identity of the wallet.
- `BigDecimal balance` — Wallet funds in major currency units.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.

### [WalletTopUpRequestDtoV1](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/WalletTopUpRequestDtoV1.java#L15)

Carries a card top-up request for the loopback demo endpoint.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String type` — Transport discriminator `"wallet-top-up-request"`.
- `String version` — Version of this transport representation: `"1"`.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `String provider` — Selected top-up adapter identifier; legacy top-ups without one resolve to Stripe in the operation model.
- `String creditCardNumber` — Card input sent to the charge provider, not a field in the wallet operation journal.

### [WalletTopUpResponseDtoV1](../wallet/src/main/java/com/playtomic/tests/wallet/dtos/WalletTopUpResponseDtoV1.java#L12)

Reports the recorded state of a top-up and its resulting balance when credited.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String type` — Transport discriminator `"wallet-top-up-response"`.
- `String version` — Version of this transport representation: `"1"`.
- `String operationId` — Identifies the wallet command, not the provider charge.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `String provider` — Selected top-up adapter identifier; legacy top-ups without one resolve to Stripe in the operation model.
- `String status` — Current state in this type’s own protocol; do not substitute an HTTP status code.
- `BigDecimal resultingBalance` — Balance captured at successful settlement, not the current balance on replay.

<a id="pkg-entities"></a>
## `entities`

Maps wallet-owned Mongo documents; see the collection dictionary above for keys and raw BSON fields.

### [WalletAuditScheduleEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletAuditScheduleEntity.java#L22)

Tracks a wallet's next audit cutoff, opening checkpoint and worker claim.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Wallet ID; one audit schedule per wallet.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `BigDecimal openingBalance` — Approved start of the audit calculation, used before the first verified checkpoint.
- `long openingSequence` — Approved start of the audit calculation, used before the first verified checkpoint.
- `BigDecimal verifiedBalance` — Last successfully verified balance/sequence pair; both are absent before the first successful audit.
- `Long verifiedSequence` — Last successfully verified balance/sequence pair; both are absent before the first successful audit.
- `Instant nextCutoff` — Historical boundary being checked, distinct from the worker’s execution time.
- `String token` — Identifies the current claim; a replaced worker must not complete work under an old token.
- `boolean blocked` — Prevents claiming another audit until the incident is resolved.
- `Instant availableAt` — Earliest next claim time; moved into the future while leased.
- `boolean newRecord` — Transient Spring Data insertion bookkeeping; never stored in BSON.

### [WalletEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletEntity.java#L21)

Stores the live wallet balance and the sequence and balance of its audit checkpoint.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Opaque wallet key stored as BSON `_id`.
- `BigDecimal balance` — Wallet funds in major currency units.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `Long ledgerSequence` — Position of the most recent posting applied to the live balance.
- `Long auditedLedgerSequence` — Last sequence included in the wallet’s historical checkpoint.
- `BigDecimal calculatedBalance` — Balance reconstructed from the approved baseline and postings at cutoff.
- `java.time.Instant calculationTimestamp` — When the historical comparison was performed.
- `java.time.Instant cutoffAt` — Historical boundary being checked, distinct from the worker’s execution time.
- `boolean newRecord` — Transient Spring Data insertion bookkeeping; never stored in BSON.

### [WalletJobLeaseEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletJobLeaseEntity.java#L19)

Stores the token and expiration that fence worker access to a job.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Job name used as Mongo `_id`.
- `String token` — Identifies the current claim; a replaced worker must not complete work under an old token.
- `Instant expiresAt` — Time after which another worker can acquire this job lease.
- `boolean newRecord` — Transient Spring Data insertion bookkeeping; never stored in BSON.

### [WalletOperationEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletOperationEntity.java#L24)

Stores the durable request identity, status and result of a wallet mutation.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Deterministic wallet/key digest stored as `_id`.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `WalletOperationMongoType type` — Classifies the recorded command as spend or top-up.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `WalletOperationMongoStatus status` — Current state in this type’s own protocol; do not substitute an HTTP status code.
- `BigDecimal resultingBalance` — Balance captured at successful settlement, not the current balance on replay.
- `Instant updatedAt` — Time of last operation transition or deferral; used to select stale work.
- `String provider` — Selected top-up adapter identifier; legacy top-ups without one resolve to Stripe in the operation model.
- `String providerReference` — Wallet-generated top-up reference used to ask Stripe for evidence without charging again.
- `boolean newRecord` — Transient Spring Data insertion bookkeeping; never stored in BSON.

### [WalletOutboxEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletOutboxEntity.java#L22)

Stores a wallet event and the lease and acknowledgment state for its publication.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Finalized operation ID; also the event ID.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `int eventType` — Identifies the kind of notification, independently of its schema version.
- `int schemaVersion` — Version of the event payload contract, not the operation state.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `BigDecimal resultingBalance` — Balance captured at successful settlement, not the current balance on replay.
- `Instant occurredAt` — Time of the underlying balance change, not Kafka delivery time.
- `Instant availableAt` — Earliest next claim time; moved into the future while leased.
- `String leaseToken` — Identifies the current claim; a replaced worker must not complete work under an old token.
- `Instant publishedAt` — Time publication was acknowledged in Mongo; absent while awaiting acknowledgment.
- `boolean newRecord` — Transient Spring Data insertion bookkeeping; never stored in BSON.

### [WalletPaymentReceiptEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletPaymentReceiptEntity.java#L19)

Stores a provider receipt keyed by provider payment identifier.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String providerPaymentId` — Provider-issued identity of an accepted payment, distinct from the wallet operation ID.
- `String operationId` — Identifies the wallet command, not the provider charge.
- `Instant recordedAt` — When the wallet recorded the provider receipt.
- `boolean newRecord` — Transient Spring Data insertion bookkeeping; never stored in BSON.

**Methods and constructors**

- `String getId()` — Uses the provider payment identifier as the receipt document key.

### [WalletPostingEntity](../wallet/src/main/java/com/playtomic/tests/wallet/entities/WalletPostingEntity.java#L11)

Insert-only; the primary key makes each wallet/sequence unique even before index initialization.

**Fields**

- `String id` — Composite wallet ID and sequence separated by a colon.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `long sequence` — Wallet-local posting position, used to detect ledger gaps.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `BigDecimal delta` — Signed change in major units: positive credit or negative debit.

<a id="pkg-enums"></a>
## `enums`

Separates domain states, storage codes, event labels and wallet errors.

### [WalletCompletion](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletCompletion.java#L12)

Represents successful completion of work without a data payload.

**Fields**

- `WalletCompletion WALLET_COMPLETION_UNSPECIFIED` — Defines the code or mapping for this case: `CommonParam.ENUM_UNSPECIFIED_VALUE, CommonParam.ENUM_UNSPECIFIED_NAME`.
- `WalletCompletion WALLET_COMPLETION_COMPLETED` — Defines the code or mapping for this case: `(short)1, "completed"`.
- `WalletCompletion WALLET_COMPLETION_ERROR` — Defines the code or mapping for this case: `CommonParam.ENUM_ERROR_VALUE, CommonParam.ENUM_ERROR_NAME`.
- `short value` — Code or value represented by this member.
- `String name` — External name paired with the enum code.

**Methods and constructors**

- `WalletCompletion validate(WalletCompletion candidate)` — Returns the candidate only if it is an operational value rather than null or a sentinel.
- `WalletCompletion ofValue(short value)` — Resolves the numeric representation to an enum member, rejecting unknown values.
- `WalletCompletion ofName(String name)` — Resolves the external name to an enum member, rejecting unknown names.

### [WalletErrorCode](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletErrorCode.java#L10)

Identifies wallet-specific failures using the shared error-code allocation.

**Fields**

- `WalletErrorCode INVALID_WALLET_ID` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 1, "Wallet ID is required", "Missing or blank wallet ID"`.
- `WalletErrorCode WALLET_NOT_FOUND` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 2, "Wallet not found", "No wallet with the requested ID"`.
- `WalletErrorCode INVALID_REQUEST` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 3, "Invalid wallet operation", "Invalid mutation input"`.
- `WalletErrorCode CURRENCY_MISMATCH` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 4, "Operation currency must match the wallet", "Currency mismatch"`.
- `WalletErrorCode IDEMPOTENCY_CONFLICT` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 5, "Idempotency key already identifies a different operation", "Conflicting replay"`.
- `WalletErrorCode BALANCE_UPDATE_NOT_MATCHED` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 6, "Wallet update did not match its snapshot", "The guarded balance update matched no wallet"`.
- `WalletErrorCode RESERVATION_ALREADY_EXISTS` — Defines the code or mapping for this case: `WALLET_ERROR_CODE_PREFIX + 7, "Operation reservation already exists", "Another insert already reserved this operation ID"`.
- `int code` — Machine-readable failure code used for mapping or classification.
- `String message` — Short error message associated with the code.
- `String description` — Longer explanation of this failure category.

### [WalletEventType](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletEventType.java#L8)

Identifies the kind of wallet event stored or published.

**Fields**

- `WalletEventType WALLET_DEBITED` — Defines the code or mapping for this case: `2, "WalletDebited"`.
- `WalletEventType WALLET_CREDITED` — Defines the code or mapping for this case: `1, "WalletCredited"`.
- `int value` — Code or value represented by this member.
- `String wireValue` — Stable event label emitted to consumers instead of the enum’s Java name.

**Methods and constructors**

- `WalletEventType ofValue(int value)` — Resolves the numeric representation to an enum member, rejecting unknown values.
- `WalletEventType fromWireValue(String wireValue)` — Resolves the event identifier used on the wire.

### [WalletOperationMongoStatus](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletOperationMongoStatus.java#L9)

Operational statuses persisted using their stable numeric codes.

**Fields**

- `WalletOperationMongoStatus UNSPECIFIED` — Defines the code or mapping for this case: `CommonParam.ENUM_UNSPECIFIED_VALUE, CommonParam.ENUM_UNSPECIFIED_NAME`.
- `WalletOperationMongoStatus PENDING` — Defines the code or mapping for this case: `1, "pending"`.
- `WalletOperationMongoStatus REVIEW_REQUIRED` — Defines the code or mapping for this case: `2, "review_required"`.
- `WalletOperationMongoStatus RECEIPT_RECORDED` — Defines the code or mapping for this case: `3, "receipt_recorded"`.
- `WalletOperationMongoStatus SUCCEEDED` — Defines the code or mapping for this case: `4, "succeeded"`.
- `WalletOperationMongoStatus INSUFFICIENT_FUNDS` — Defines the code or mapping for this case: `5, "insufficient_funds"`.
- `WalletOperationMongoStatus PAYMENT_REJECTED` — Defines the code or mapping for this case: `6, "payment_rejected"`.
- `WalletOperationMongoStatus PROVIDER_UNAVAILABLE` — Defines the code or mapping for this case: `7, "provider_unavailable"`.
- `WalletOperationMongoStatus WALLET_UNAVAILABLE` — Defines the code or mapping for this case: `8, "wallet_unavailable"`.
- `WalletOperationMongoStatus ERROR` — Defines the code or mapping for this case: `CommonParam.ENUM_ERROR_VALUE, CommonParam.ENUM_ERROR_NAME`.
- `int value` — Code or value represented by this member.
- `String name` — Stable audit label, independent of the Java constant name.

**Methods and constructors**

- `WalletOperationMongoStatus validate(WalletOperationMongoStatus candidate)` — Returns the candidate only if it is an operational value rather than null or a sentinel.
- `WalletOperationMongoStatus ofName(String name)` — Resolves the external name to an enum member, rejecting unknown names.
- `WalletOperationMongoStatus ofValue(int value)` — Resolves the numeric representation to an enum member, rejecting unknown values.

### [WalletOperationMongoType](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletOperationMongoType.java#L9)

Operation types persisted using their stable numeric codes.

**Fields**

- `WalletOperationMongoType UNSPECIFIED` — Defines the code or mapping for this case: `CommonParam.ENUM_UNSPECIFIED_VALUE, CommonParam.ENUM_UNSPECIFIED_NAME`.
- `WalletOperationMongoType TOP_UP` — Defines the code or mapping for this case: `1, "top_up"`.
- `WalletOperationMongoType SPEND` — Defines the code or mapping for this case: `2, "spend"`.
- `WalletOperationMongoType ERROR` — Defines the code or mapping for this case: `CommonParam.ENUM_ERROR_VALUE, CommonParam.ENUM_ERROR_NAME`.
- `int value` — Code or value represented by this member.
- `String name` — Stable audit label, independent of the Java constant name.

**Methods and constructors**

- `WalletOperationMongoType validate(WalletOperationMongoType candidate)` — Returns the candidate only if it is an operational value rather than null or a sentinel.
- `WalletOperationMongoType ofName(String name)` — Resolves the external name to an enum member, rejecting unknown names.
- `WalletOperationMongoType ofValue(int value)` — Resolves the numeric representation to an enum member, rejecting unknown values.

### [WalletOperationStatus](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletOperationStatus.java#L12)

Tracks a wallet mutation from reservation to its recorded outcome.

**Fields**

- `WalletOperationStatus WALLET_OPERATION_STATUS_UNSPECIFIED` — Defines the code or mapping for this case: `CommonParam.ENUM_UNSPECIFIED_VALUE, CommonParam.ENUM_UNSPECIFIED_NAME`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_PENDING` — Defines the code or mapping for this case: `(short)1, "pending"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_REVIEW_REQUIRED` — Defines the code or mapping for this case: `(short)2, "review_required"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_RECEIPT_RECORDED` — Defines the code or mapping for this case: `(short)3, "receipt_recorded"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_SUCCEEDED` — Defines the code or mapping for this case: `(short)4, "succeeded"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_INSUFFICIENT_FUNDS` — Defines the code or mapping for this case: `(short)5, "insufficient_funds"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_PAYMENT_REJECTED` — Defines the code or mapping for this case: `(short)6, "payment_rejected"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_PROVIDER_UNAVAILABLE` — Defines the code or mapping for this case: `(short)7, "provider_unavailable"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_WALLET_UNAVAILABLE` — Defines the code or mapping for this case: `(short)8, "wallet_unavailable"`.
- `WalletOperationStatus WALLET_OPERATION_STATUS_ERROR` — Defines the code or mapping for this case: `CommonParam.ENUM_ERROR_VALUE, CommonParam.ENUM_ERROR_NAME`.
- `short value` — Code or value represented by this member.
- `String name` — External name paired with the enum code.

**Methods and constructors**

- `WalletOperationStatus validate(WalletOperationStatus candidate)` — Returns the candidate only if it is an operational value rather than null or a sentinel.
- `WalletOperationStatus ofValue(short value)` — Resolves the numeric representation to an enum member, rejecting unknown values.
- `WalletOperationStatus ofName(String name)` — Resolves the external name to an enum member, rejecting unknown names.

### [WalletOperationType](../wallet/src/main/java/com/playtomic/tests/wallet/enums/WalletOperationType.java#L13)

Distinguishes a wallet credit from a spend operation.

**Fields**

- `WalletOperationType WALLET_OPERATION_TYPE_UNSPECIFIED` — Defines the code or mapping for this case: `CommonParam.ENUM_UNSPECIFIED_VALUE, CommonParam.ENUM_UNSPECIFIED_NAME`.
- `WalletOperationType WALLET_OPERATION_TYPE_TOP_UP` — Defines the code or mapping for this case: `(short)1, "top_up"`.
- `WalletOperationType WALLET_OPERATION_TYPE_SPEND` — Defines the code or mapping for this case: `(short)2, "spend"`.
- `WalletOperationType WALLET_OPERATION_TYPE_ERROR` — Defines the code or mapping for this case: `CommonParam.ENUM_ERROR_VALUE, CommonParam.ENUM_ERROR_NAME`.
- `short value` — Code or value represented by this member.
- `String name` — External name paired with the enum code.

**Methods and constructors**

- `String metricLabel()` — Returns the bounded metrics label for an operational wallet mutation type.
- `WalletOperationType validate(WalletOperationType candidate)` — Returns the candidate only if it is an operational value rather than null or a sentinel.
- `WalletOperationType ofValue(short value)` — Resolves the numeric representation to an enum member, rejecting unknown values.
- `WalletOperationType ofName(String name)` — Resolves the external name to an enum member, rejecting unknown values.

<a id="pkg-exceptions"></a>
## `exceptions`

Carries classified wallet failures across the application boundary.

### [WalletMutationException](../wallet/src/main/java/com/playtomic/tests/wallet/exceptions/WalletMutationException.java#L10)

Identifies the reason a wallet mutation cannot proceed.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `Reason reason` — Classifies the mutation failure for conversion to a wallet error.

**Methods and constructors**

- `WalletMutationException(Reason reason, String message)` — Creates an exception reporting the reason the mutation failed.

### [WalletMutationException.Reason](../wallet/src/main/java/com/playtomic/tests/wallet/exceptions/WalletMutationException.java#L24)

Distinguishes failure conditions during wallet mutation.

**Fields**

- `Reason INVALID_REQUEST` — Defines the code or mapping for this case: `WalletErrorCode.INVALID_REQUEST`.
- `Reason CURRENCY_MISMATCH` — Defines the code or mapping for this case: `WalletErrorCode.CURRENCY_MISMATCH`.
- `Reason IDEMPOTENCY_CONFLICT` — Defines the code or mapping for this case: `WalletErrorCode.IDEMPOTENCY_CONFLICT`.
- `WalletErrorCode code` — Machine-readable failure code used for mapping or classification.

**Methods and constructors**

- `Reason(WalletErrorCode code)` — Associates the mutation reason with its wallet error code.

### [WalletNotFoundException](../wallet/src/main/java/com/playtomic/tests/wallet/exceptions/WalletNotFoundException.java#L9)

Signals that the requested wallet does not exist.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.

**Methods and constructors**

- `WalletNotFoundException()` — Creates an exception reporting a missing wallet.

<a id="pkg-http-stripe"></a>
## `http.stripe`

Compatibility facade for charge and provider refund, not wallet purchase reversal.

### [Payment](../wallet/src/main/java/com/playtomic/tests/wallet/http/stripe/Payment.java#L9)

Identifies a payment returned by the Stripe service.

**Fields**

- `String id` — Identity of the accepted provider payment.

**Methods and constructors**

- `Payment(String id)` — Identifies the accepted provider payment.

### [StripeAmountTooSmallException](../wallet/src/main/java/com/playtomic/tests/wallet/http/stripe/StripeAmountTooSmallException.java#L8)

Signals a confirmed amount rejection from the Stripe simulator.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.

**Methods and constructors**

- `StripeAmountTooSmallException()` — Creates an exception reporting a rejected charge amount.
- `StripeAmountTooSmallException(Throwable cause)` — Creates an exception reporting a rejected charge amount.

### [StripeService](../wallet/src/main/java/com/playtomic/tests/wallet/http/stripe/StripeService.java#L14)

Compatibility facade for the supplied Stripe service API.

**Fields**

- `StripeAdapter adapter` — Translates facade calls to the Stripe protocol.

**Methods and constructors**

- `Mono<Payment> charge(String creditCardNumber, BigDecimal amount)` — Charges the supplied card and returns the provider payment identifier.
- `Mono<Void> refund(String paymentId)` — Requests a refund for a provider payment, not a return of a wallet purchase.

### [StripeServiceException](../wallet/src/main/java/com/playtomic/tests/wallet/http/stripe/StripeServiceException.java#L9)

Reports a failure communicating with the Stripe service.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.

**Methods and constructors**

- `StripeServiceException(String message)` — Creates an exception reporting a Stripe service failure.
- `StripeServiceException(String message, Throwable cause)` — Creates an exception reporting a Stripe service failure.
- `StripeServiceException(CommonErrorCode code, String message, Throwable cause)` — Preserves the classified code, message and underlying cause.

<a id="pkg-jobs"></a>
## `jobs`

Recovers uncertain operations and schedules cutoff audits and incident delivery.

### [WalletBalanceAuditWorker](../wallet/src/main/java/com/playtomic/tests/wallet/jobs/WalletBalanceAuditWorker.java#L24)

Runs cutoff audits and publishes queued discrepancy alerts to Kafka.

**Fields**

- `WalletBalanceAuditService audit` — Runs a historical wallet audit for the next due period.
- `WalletAuditMongoOperations store` — Claims, queues and acknowledges protected audit work.
- `WalletAuditProps props` — Configuration supplying this component’s endpoints, limits or worker timing.
- `KafkaTemplate<String, String> kafka` — Sends serialized events to the configured Kafka topic.
- `JsonMapper json` — Serializes or decodes provider or event payloads at this boundary.
- `Mono<String> ready` — Deferred index initialization shared by worker subscriptions.

**Methods and constructors**

- `WalletBalanceAuditWorker(WalletBalanceAuditService audit, WalletAuditMongoOperations store, WalletAuditProps props, KafkaTemplate<String, String> kafka, JsonMapper json)` — Connects cutoff auditing and queued alert delivery to the configured worker.
- `Mono<Void> calculate()` — Processes a bounded batch of due balance audits; a database outage is not a balance discrepancy.
- `Mono<Void> publish()` — Publishes claimed discrepancy alerts to Kafka before acknowledging their delivery in MongoDB.
- `Mono<Void> batch(Supplier<Mono<Boolean>> work, WalletLogEvent failed)` — Runs bounded, sequential audit work with a per-item timeout and stops when no item is claimed.

### [WalletReconciliationJob](../wallet/src/main/java/com/playtomic/tests/wallet/jobs/WalletReconciliationJob.java#L33)

Claims a lease before reconciling stale operations without dispatching another charge.

**Fields**

- `String JOB` — Defines job for this component: `"payment-reconciliation"`.
- `WalletOperationService operations` — Reserves, transitions or settles recorded operations.
- `WalletOperationEntityService operationEntities` — Reads the operation journal and performs expected-state writes.
- `WalletJobLeaseEntityService leases` — Acquires and releases the reconciliation worker lease.
- `WalletReconciliationProps properties` — Configuration supplying this component’s endpoints, limits or worker timing.
- `Mono<String> indexReady` — Deferred index initialization shared by worker subscriptions.
- `StripeClient stripe` — Retrieves fixture charge evidence for review.

**Methods and constructors**

- `WalletReconciliationJob(WalletOperationService operations, WalletOperationEntityService operationEntities, WalletJobLeaseEntityService leases, WalletReconciliationProps properties, StripeClient stripe)` — Connects lease management and operation recovery to the configured reconciliation schedule.
- `Mono<Void> reconcile()` — Claims the job lease and processes a bounded batch of stale operations.
- `Mono<Void> reconcileBatch()` — Runs bounded passes for stale pending payments, recorded receipts and payments under review.
- `Mono<Void> review(WalletOperationModel operation)` — Looks up evidence by reference; verifies amount and currency before recording decline or receipt, otherwise defers review. Never recharges.

<a id="pkg-mappers"></a>
## `mappers`

Converts between entity, model and transport representations; mapping alone performs no I/O.

### [StripePaymentMapper](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/StripePaymentMapper.java#L14)

Maps stripe payment data between application and transport representations.

**Methods and constructors**

- `ChargeRequestDto toDto(CardChargeModel model)` — Maps the supplied value to its transport representation.
- `RefundRequestDto toDto(PaymentRefundModel model)` — Maps the supplied value to its transport representation.
- `PaymentReceiptModel toModel(ChargeReceiptDto dto)` — Maps the supplied representation to its application model.

### [WalletEntityMapper](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletEntityMapper.java#L12)

Maps wallet records between MongoDB and application representations.

**Methods and constructors**

- `WalletModel toModel(WalletEntity entity)` — Maps the supplied representation to its application model.
- `WalletEntity toEntity(WalletModel model)` — Maps the application model to its persistence representation.

### [WalletJobLeaseEntityMapper](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletJobLeaseEntityMapper.java#L12)

Maps wallet job lease records between MongoDB and application representations.

**Methods and constructors**

- `WalletJobLeaseModel toModel(WalletJobLeaseEntity entity)` — Maps the supplied representation to its application model.
- `WalletJobLeaseEntity toEntity(WalletJobLeaseModel model)` — Maps the application model to its persistence representation.

### [WalletOperationEntityMapper](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletOperationEntityMapper.java#L18)

Maps wallet operation records between MongoDB and application representations.

**Methods and constructors**

- `WalletOperationModel toModel(WalletOperationEntity entity)` — Maps the supplied representation to its application model.
- `WalletOperationEntity toEntity(WalletOperationModel model)` — Maps the application model to its persistence representation.
- `WalletOperationType toModelType(WalletOperationMongoType type)` — Converts a persisted operation type to its application enum.
- `WalletOperationMongoType toEntityType(WalletOperationType type)` — Converts an application operation type to its persistence enum.
- `WalletOperationStatus toModelStatus(WalletOperationMongoStatus status)` — Converts a persisted operation status to its application enum.
- `WalletOperationMongoStatus toEntityStatus(WalletOperationStatus status)` — Converts an application operation status to its persistence enum.

### [WalletOutboxEntityMapper](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletOutboxEntityMapper.java#L13)

Maps wallet outbox records between MongoDB and application representations.

**Methods and constructors**

- `WalletOutboxModel toModel(WalletOutboxEntity entity)` — Maps the supplied representation to its application model.
- `WalletOutboxEntity toEntity(WalletOutboxModel model)` — Maps the application model to its persistence representation.
- `WalletEventType toEventType(int value)` — Resolves the stored event value to the corresponding event type.
- `int toEventTypeValue(WalletEventType eventType)` — Returns the storage representation of the wallet event type.

### [WalletPaymentReceiptEntityMapper](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletPaymentReceiptEntityMapper.java#L12)

Maps wallet payment receipt records between MongoDB and application representations.

**Methods and constructors**

- `WalletPaymentReceiptModel toModel(WalletPaymentReceiptEntity entity)` — Maps the supplied representation to its application model.
- `WalletPaymentReceiptEntity toEntity(WalletPaymentReceiptModel model)` — Maps the application model to its persistence representation.

### [WalletResponseMapperV1](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletResponseMapperV1.java#L11)

Maps wallet response data across the version-one transport boundary.

**Methods and constructors**

- `WalletResponseDtoV1 toDto(WalletModel model)` — Maps the supplied value to its transport representation.
- `WalletModel toModel(WalletResponseDtoV1 dto)` — Maps the supplied representation to its application model.

### [WalletTopUpResponseMapperV1](../wallet/src/main/java/com/playtomic/tests/wallet/mappers/WalletTopUpResponseMapperV1.java#L17)

Maps wallet top up response data across the version-one transport boundary.

**Methods and constructors**

- `WalletTopUpResponseDtoV1 toDto(WalletOperationModel model)` — Maps the supplied value to its transport representation.
- `String statusName(WalletOperationStatus status)` — Returns the external operation status name used by the top-up response.
- `BigDecimal creditedBalance(WalletOperationModel model)` — Returns the recorded resulting balance for a successful credit, otherwise null.

<a id="pkg-messaging"></a>
## `messaging`

Publishes committed balance events and fences their acknowledgment.

### [WalletOutboxRelay](../wallet/src/main/java/com/playtomic/tests/wallet/messaging/WalletOutboxRelay.java#L23)

Publishes claimed wallet events and acknowledges them after Kafka acceptance.

**Fields**

- `WalletOutboxEntityService outbox` — Persists or claims balance notifications separately from Kafka delivery.
- `KafkaTemplate<String, String> kafka` — Sends serialized events to the configured Kafka topic.
- `JsonMapper json` — Serializes or decodes provider or event payloads at this boundary.
- `WalletOutboxProps properties` — Configuration supplying this component’s endpoints, limits or worker timing.
- `Mono<String> indexReady` — Deferred index initialization shared by worker subscriptions.

**Methods and constructors**

- `WalletOutboxRelay(WalletOutboxEntityService outbox, KafkaTemplate<String, String> kafka, JsonMapper json, WalletOutboxProps properties)` — Connects the wallet event outbox to its configured Kafka publisher.
- `Mono<Void> publish()` — Publishes claimed wallet events to Kafka before acknowledging their delivery in MongoDB.
- `Mono<Boolean> send(WalletOutboxModel event)` — Publishes the balance payload keyed by wallet ID; acknowledgment of the outbox row is separate.

<a id="pkg-models"></a>
## `models`

Holds application data and outcome semantics, independent of HTTP and BSON.

### [CardChargeModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/CardChargeModel.java#L11)

Carries the card number and amount required for a provider charge.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String creditCardNumber` — Card input sent to the charge provider, not a field in the wallet operation journal.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.

**Methods and constructors**

- `CardChargeModel(String creditCardNumber, BigDecimal amount)` — Pairs the supplied card number with the amount to charge.

### [PaymentReceiptModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/PaymentReceiptModel.java#L9)

Identifies a charge accepted by the payment provider.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Identity of the accepted provider payment.

**Methods and constructors**

- `PaymentReceiptModel(String id)` — Identifies the receipt returned for an accepted charge.

### [PaymentRefundModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/PaymentRefundModel.java#L9)

Identifies the provider payment to refund; this is not a wallet purchase return.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String paymentId` — Identifies the original provider payment for a refund.

**Methods and constructors**

- `PaymentRefundModel(String paymentId)` — Identifies the original payment to refund.

### [ProviderPaymentResult](../wallet/src/main/java/com/playtomic/tests/wallet/models/ProviderPaymentResult.java#L10)

A confirmed fixture result. Unconfirmed responses are errors, not declines.

**Fields**

- `Optional<String> receiptId` — Provider-issued identity of an accepted payment, distinct from the wallet operation ID.

**Methods and constructors**

- `ProviderPaymentResult approved(String receiptId)` — Creates an approved result with a nonblank provider receipt identifier.
- `ProviderPaymentResult declined()` — Creates a confirmed decline without a receipt identifier.
- `boolean isApproved()` — Reports whether the provider result contains a receipt identifier.

### [WalletJobLeaseModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/WalletJobLeaseModel.java#L12)

Identifies a worker lease and the token controlling its release.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Job name shared by competing workers.
- `String token` — Identifies the current claim; a replaced worker must not complete work under an old token.
- `Instant expiresAt` — Time after which another worker can acquire this job lease.

### [WalletModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/WalletModel.java#L12)

Represents a wallet and its balance outside the persistence layer.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Opaque wallet identity used by lookup and mutations.
- `BigDecimal balance` — Wallet funds in major currency units.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.

**Methods and constructors**

- `WalletModel(String id, BigDecimal balance, String currency)` — Creates a wallet model with the given identity, balance and currency.

### [WalletOperationModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/WalletOperationModel.java#L20)

Represents the request identity, state and result used to replay a wallet mutation.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Deterministic wallet/key digest used on replay.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `WalletOperationType type` — Classifies the recorded command as spend or top-up.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `WalletOperationStatus status` — Current state in this type’s own protocol; do not substitute an HTTP status code.
- `BigDecimal resultingBalance` — Balance captured at successful settlement, not the current balance on replay.
- `Instant updatedAt` — Time of last operation transition or deferral; used to select stale work.
- `String provider` — Selected top-up adapter identifier; legacy top-ups without one resolve to Stripe in the operation model.
- `String providerReference` — Wallet-generated top-up reference used to ask Stripe for evidence without charging again.

**Methods and constructors**

- `String getProvider()` — Returns the provider identifier, defaulting legacy top-ups without a provider to Stripe.
- `boolean matches(WalletOperationModel request)` — Compares wallet, operation type, numeric amount, currency and effective provider for idempotent replay.

### [WalletOutboxModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/WalletOutboxModel.java#L14)

Represents a balance event awaiting publication or acknowledgment.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String id` — Finalized operation ID; also the event ID.
- `String walletId` — Identifies the owning wallet; also the partition key when publishing a balance event.
- `WalletEventType eventType` — Identifies the kind of notification, independently of its schema version.
- `int schemaVersion` — Version of the event payload contract, not the operation state.
- `BigDecimal amount` — Monetary magnitude; its currency and representation belong to this contract.
- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `BigDecimal resultingBalance` — Balance captured at successful settlement, not the current balance on replay.
- `Instant occurredAt` — Time of the underlying balance change, not Kafka delivery time.
- `Instant availableAt` — Earliest next claim time; moved into the future while leased.
- `String leaseToken` — Identifies the current claim; a replaced worker must not complete work under an old token.
- `Instant publishedAt` — Time publication was acknowledged in Mongo; absent while awaiting acknowledgment.

### [WalletOutcome](../wallet/src/main/java/com/playtomic/tests/wallet/models/WalletOutcome.java#L15)

Bridges reactive completion, optional results and the shared outcome representation.

**Methods and constructors**

- `Mono<Outcome<Optional<T>, Error>> optional(Mono<T> result)` — Wraps a value or empty completion as a successful optional outcome.
- `Mono<Outcome<WalletCompletion, Error>> completed(Mono<Void> work)` — Converts successful completion without data to an explicit wallet completion outcome.
- `Mono<T> value(Outcome<T, Error> outcome)` — Extracts the successful value or emits the recorded failure as an error signal.
- `Mono<T> optionalValue(Outcome<Optional<T>, Error> outcome)` — Extracts an optional outcome, completing empty when the successful result has no value.
- `Mono<T> required(Mono<T> result, String message)` — Converts an unexpected empty completion into an application failure.

### [WalletPaymentReceiptModel](../wallet/src/main/java/com/playtomic/tests/wallet/models/WalletPaymentReceiptModel.java#L11)

Associates a provider receipt with its wallet operation.

**Fields**

- `long serialVersionUID` — Java serialization compatibility identifier; not a business or wire field.
- `String providerPaymentId` — Provider-issued identity of an accepted payment, distinct from the wallet operation ID.
- `String operationId` — Identifies the wallet command, not the provider charge.
- `Instant recordedAt` — When the wallet recorded the provider receipt.

<a id="pkg-observability"></a>
## `observability`

Records structured wallet events and bounded operation metrics.

### [WalletLogEvent](../wallet/src/main/java/com/playtomic/tests/wallet/observability/WalletLogEvent.java#L13)

Wallet diagnostic vocabulary. IDs are derived, never raw wallet or provider identifiers.

**Fields**

- `WalletLogEvent RESERVED` — Defines log severity and event name: `INFO, "operation.reserved"`.
- `WalletLogEvent REPLAY` — Defines log severity and event name: `DEBUG, "operation.replay"`.
- `WalletLogEvent CONFLICT` — Defines log severity and event name: `DEBUG, "operation.conflict"`.
- `WalletLogEvent MUTATION_REJECTED` — Defines log severity and event name: `DEBUG, "mutation.rejected"`.
- `WalletLogEvent MUTATION_FAILED` — Defines log severity and event name: `ERROR, "mutation.failed"`.
- `WalletLogEvent DISPATCH` — Defines log severity and event name: `INFO, "payment.dispatch"`.
- `WalletLogEvent RECEIVED` — Defines log severity and event name: `INFO, "payment.receipt_returned"`.
- `WalletLogEvent DECLINED` — Defines log severity and event name: `INFO, "payment.declined"`.
- `WalletLogEvent BREAKER_OPEN` — Defines log severity and event name: `WARN, "payment.not_permitted"`.
- `WalletLogEvent UNCONFIRMED` — Defines log severity and event name: `WARN, "payment.unconfirmed"`.
- `WalletLogEvent CANCELLED` — Defines log severity and event name: `WARN, "payment.cancelled"`.
- `WalletLogEvent RECEIPT_COMMITTED` — Defines log severity and event name: `INFO, "receipt.committed"`.
- `WalletLogEvent DUPLICATE_RECEIPT` — Defines log severity and event name: `WARN, "receipt.duplicate"`.
- `WalletLogEvent FINALIZED` — Defines log severity and event name: `INFO, "operation.finalized"`.
- `WalletLogEvent TRANSACTION_RETRY` — Defines log severity and event name: `DEBUG, "transaction.retry"`.
- `WalletLogEvent REVIEW` — Defines log severity and event name: `WARN, "reconciliation.review"`.
- `WalletLogEvent RECOVERY_FAILED` — Defines log severity and event name: `WARN, "reconciliation.apply_failed"`.
- `WalletLogEvent AUDIT_DISCREPANCY` — Defines log severity and event name: `ERROR, "audit.balance_discrepancy"`.
- `WalletLogEvent AUDIT_FAILED` — Defines log severity and event name: `ERROR, "audit.run_failed"`.
- `WalletLogEvent AUDIT_SNAPSHOT_EXPIRED` — Defines log severity and event name: `ERROR, "audit.snapshot_expired"`.
- `WalletLogEvent AUDIT_ALERT_FAILED` — Defines log severity and event name: `ERROR, "audit.alert_delivery_incomplete"`.
- `WalletLogEvent RECONCILIATION_FAILED` — Defines log severity and event name: `ERROR, "reconciliation.run_failed"`.
- `WalletLogEvent BROKER_ACCEPTED` — Defines log severity and event name: `DEBUG, "outbox.broker_accepted"`.
- `WalletLogEvent ACKNOWLEDGED` — Defines log severity and event name: `INFO, "outbox.acknowledged"`.
- `WalletLogEvent LOST_LEASE` — Defines log severity and event name: `WARN, "outbox.lost_lease"`.
- `WalletLogEvent DELIVERY_INCOMPLETE` — Defines log severity and event name: `WARN, "outbox.delivery_incomplete"`.
- `WalletLogEvent RELAY_FAILED` — Defines log severity and event name: `ERROR, "outbox.run_failed"`.
- `Pattern OPERATION_ID` — Defines operation id for this component: `Pattern.compile("[0-9a-f]{64}")`.
- `Level level` — Severity used when emitting this structured event.
- `String event` — Stable structured log event name.
- `StructuredEvents EVENTS` — Defines events for this component: `new StructuredEvents("wallet")`.

**Methods and constructors**

- `LoggingEventBuilder fields()` — Starts a structured log entry with the service, event and severity fields.
- `LoggingEventBuilder operation(String derivedId)` — Adds the derived operation identifier to the structured event fields.

### [WalletMutationMetrics](../wallet/src/main/java/com/playtomic/tests/wallet/observability/WalletMutationMetrics.java#L17)

Instruments wallet mutations and provider charges separately.

**Fields**

- `String TOP_UP_OPERATION` — Defines top up operation for this component: `"wallet.topup"`.
- `String SPEND_OPERATION` — Defines spend operation for this component: `"wallet.spend"`.
- `String CHARGE_OPERATION` — Defines charge operation for this component: `"wallet.payment.charge"`.
- `String OPERATION_RESULTS_COUNTER` — Defines operation results counter for this component: `"wallet.operation.results"`.
- `String OPERATION_TAG` — Defines operation tag for this component: `"operation"`.
- `String STATUS_TAG` — Defines status tag for this component: `"status"`.
- `MeterRegistry registry` — Micrometer registry receiving the counters and timers.
- `ReactiveOperationMetrics topUps` — Measures the named operation separately from the other mutation and provider timings.
- `ReactiveOperationMetrics spending` — Measures the named operation separately from the other mutation and provider timings.
- `ReactiveOperationMetrics charges` — Measures the named operation separately from the other mutation and provider timings.

**Methods and constructors**

- `WalletMutationMetrics(MeterRegistry registry, CommonProps common)` — Initializes separate measurements for spend, top-up and provider charge.
- `Mono<WalletOperationModel> mutation(WalletOperationType type, Mono<WalletOperationModel> source)` — Measures a wallet mutation using its bounded operation-type label.
- `Mono<PaymentReceiptModel> charge(Mono<PaymentReceiptModel> source)` — Measures the provider charge separately from the enclosing wallet mutation.

<a id="pkg-repositories"></a>
## `repositories`

Owns indexes, conditional writes, claims and reactive Mongo transactions.

### [IWalletBalanceMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/IWalletBalanceMongoOperations.java#L10)

Defines currency-guarded balance changes and sequenced ledger posting.

**Methods and constructors**

- `Mono<WalletEntity> incrementBalance(String id, String currency, BigDecimal delta, Optional<BigDecimal> minimumBalance)` — Applies the signed delta to a matching currency, subject to the optional minimum balance, and records the sequenced posting.

### [IWalletJobLeaseMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/IWalletJobLeaseMongoOperations.java#L8)

Defines atomic acquisition of a time-limited wallet worker lease.

**Methods and constructors**

- `Mono<String> acquire(String job, Instant now, Instant expiresAt, String token)` — Attempts to obtain the job lease and returns the token when acquired.

### [IWalletOperationMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/IWalletOperationMongoOperations.java#L10)

Defines conditional transitions that prevent concurrent callers from finalizing an operation twice.

**Methods and constructors**

- `Mono<String> ensureCapacityIndex()` — Ensures the index for a wallet's unsettled top-ups before entering a mutation transaction.
- `Mono<String> ensureReconciliationIndex()` — Ensures the index used to find operations eligible for reconciliation.
- `Mono<WalletOperationEntity> transitionTopUp(String id, WalletOperationMongoStatus next, WalletOperationMongoStatus[] expected)` — Moves a top-up to the next state only when its current state is expected.
- `Mono<WalletOperationEntity> finalizeOperation(String id, WalletOperationMongoStatus expected, WalletOperationMongoStatus next, BigDecimal balance)` — Records the final status and balance only if the expected state still matches.

### [IWalletOutboxMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/IWalletOutboxMongoOperations.java#L9)

Defines atomic claims and index setup for wallet event publication.

**Methods and constructors**

- `Mono<String> ensurePublishIndex()` — Ensures the index used to locate wallet events eligible for publication.
- `Mono<WalletOutboxEntity> claim(Instant now, Instant availableAt, String token)` — Leases one eligible unpublished wallet event for delivery.

### [WalletAuditMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletAuditMongoOperations.java#L33)

Claims audit work and persists checkpoints, discrepancy evidence and alert delivery state.

**Fields**

- `String ALERTS` — Defines alerts for this component: `"wallet_audit_alert_outbox"`.
- `String SNAPSHOT_TOO_OLD` — Defines snapshot too old for this component: `"SnapshotTooOld"`.
- `String EXPIRED_REASON` — Defines expired reason for this component: `"snapshot_too_old"`.
- `ReactiveMongoOperations mongo` — Reactive MongoDB access for conditional reads and writes.

**Methods and constructors**

- `Mono<String> indexes()` — Ensures the indexes used to claim cutoff audits and discrepancy alerts.
- `Mono<WalletAuditScheduleEntity> claim(Instant now, Duration lease)` — Leases one due, unblocked audit period.
- `Mono<WalletEntity> atCutoff(WalletAuditScheduleEntity claim)` — Reads the last logical tick before cutoff. Empty only when Mongo confirms history expired.
- `Flux<WalletPostingEntity> postings(String walletId, long after, long through)` — Streams postings in the interval (after, through] for this wallet.
- `Mono<Boolean> fence(WalletAuditScheduleEntity claim, boolean matched, long sequence, BigDecimal balance, Instant now)` — First write of the result transaction. A stale or replaced claim cannot produce any side effect.
- `Mono<Boolean> blockExpiredSnapshot(WalletAuditScheduleEntity claim, Instant now)` — Called inside the result transaction. Only the claim winner can queue an incident.
- `Mono<Void> checkpoint(WalletAuditScheduleEntity claim, long sequence, BigDecimal balance, Instant now)` — Records the audited balance and sequence without replacing the wallet's live balance.
- `Mono<Void> discrepancy(WalletAuditScheduleEntity claim, WalletEntity snapshot, BigDecimal calculated, boolean continuous, Instant now)` — Persists discrepancy evidence and queues its alert rather than repairing the live balance.
- `Mono<AlertClaim> claimAlert(Instant now, Duration lease)` — Leases an unpublished discrepancy alert for delivery.
- `Mono<Boolean> acknowledge(AlertClaim claim)` — Returns false when a replacement owner or earlier acknowledgment invalidated the claim.
- `boolean snapshotExpired(Throwable error)` — Recognizes SnapshotTooOld in a Mongo exception cause chain, not arbitrary database failures.
- `Mono<Boolean> applyFence(WalletAuditScheduleEntity claim, Update update, Instant now)` — Updates only the claimed schedule for the same cutoff, matching token and unexpired lease.
- `Mono<Void> enqueue(Document evidence, AlertKind kind, Instant now)` — Inserts evidence and an alert row with the same event ID.
- `Update claimUpdate(Instant now, Duration lease)` — Generates a fresh ownership token and sets the next eligible time to the lease deadline.

### [WalletAuditMongoOperations.AlertKind](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletAuditMongoOperations.java#L127)

Distinguishes a discrepancy from inability to obtain a historical snapshot.

**Fields**

- `AlertKind DISCREPANCY` — Defines the code or mapping for this case: `"WalletBalanceDiscrepancy"`.
- `AlertKind SNAPSHOT_EXPIRED` — Defines the code or mapping for this case: `"AuditSnapshotExpired"`.
- `String eventType` — Identifies the kind of notification, independently of its schema version.

**Methods and constructors**

- `AlertKind(String eventType)` — Associates the alert kind with its external event name.
- `AlertKind fromRow(Document row)` — Decodes the alert kind; an absent legacy discriminator means discrepancy, an unknown one fails.

### [WalletAuditMongoOperations.AlertClaim](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletAuditMongoOperations.java#L145)

Identity, ownership fence and routing information for an audit notification.

**Fields**

- `String id` — Event ID shared by alert row and protected evidence.
- `String token` — Identifies the current claim; a replaced worker must not complete work under an old token.
- `AlertKind kind` — Selects the audit notification payload type and destination.

### [WalletBalanceMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletBalanceMongoOperations.java#L17)

Owns indexes, conditional writes, claims and reactive Mongo transactions.

**Fields**

- `String BALANCE` — Defines balance for this component: `"balance"`.
- `ReactiveMongoOperations mongo` — Reactive MongoDB access for conditional reads and writes.

**Methods and constructors**

- `WalletBalanceMongoOperations(ReactiveMongoOperations mongo)` — Uses the supplied reactive MongoDB client for balance and posting updates.
- `Mono<WalletEntity> incrementBalance(String id, String currency, BigDecimal delta, Optional<BigDecimal> minimumBalance)` — Applies the signed delta to a matching currency, subject to the optional minimum balance, and records the sequenced posting.

### [WalletJobLeaseMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletJobLeaseMongoOperations.java#L16)

Owns indexes, conditional writes, claims and reactive Mongo transactions.

**Fields**

- `String EXPIRES_AT` — Defines expires at for this component: `"expiresAt"`.
- `ReactiveMongoOperations mongo` — Reactive MongoDB access for conditional reads and writes.

**Methods and constructors**

- `Mono<String> acquire(String job, Instant now, Instant expiresAt, String token)` — Attempts to obtain the job lease and returns the token when acquired.

### [WalletJobLeaseRepository](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletJobLeaseRepository.java#L9)

Provides reactive persistence access for wallet job lease records.

**Methods and constructors**

- `Mono<Long> deleteByIdAndToken(String id, String token)` — Releases the named lease only when its ownership token matches.

### [WalletMongoTransactions](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletMongoTransactions.java#L19)

Runs local MongoDB work without translating errors needed for rollback or recovery.

**Fields**

- `int MAX_RETRIES` — Defines max retries for this component: `12`.
- `Duration MIN_BACKOFF` — Defines min backoff for this component: `Duration.ofMillis(10)`.
- `Duration MAX_BACKOFF` — Defines max backoff for this component: `Duration.ofMillis(250)`.
- `TransactionalOperator walletTransactions` — Runs local reactive work atomically; excludes remote payment effects.

**Methods and constructors**

- `Mono<T> execute(Mono<T> work)` — Executes the supplied reactive work in a wallet transaction.
- `boolean isDuplicateKey(Throwable error)` — Reports whether the failure represents a duplicate persistence key.
- `boolean isTransientTransactionError(Throwable error)` — Allows local retry for a transient transaction error but excludes unknown commit results.

### [WalletOperationMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletOperationMongoOperations.java#L23)

Owns indexes, conditional writes, claims and reactive Mongo transactions.

**Fields**

- `String TYPE` — Defines type for this component: `"type"`.
- `String STATUS` — Defines status for this component: `"status"`.
- `String WALLET_ID` — Defines wallet id for this component: `"walletId"`.
- `String UPDATED_AT` — Defines updated at for this component: `"updatedAt"`.
- `ReactiveMongoOperations mongo` — Reactive MongoDB access for conditional reads and writes.
- `Mono<String> capacityIndex` — Deferred index initialization shared by worker subscriptions.

**Methods and constructors**

- `WalletOperationMongoOperations(ReactiveMongoOperations mongo)` — Stores the Mongo dependency and prepares shared capacity-index initialization.
- `Mono<String> ensureCapacityIndex()` — Returns the cached initialization of the per-wallet unsettled-credit query index.
- `Mono<String> ensureReconciliationIndex()` — Ensures the index used to find operations eligible for reconciliation.
- `Mono<WalletOperationEntity> transitionTopUp(String id, WalletOperationMongoStatus next, WalletOperationMongoStatus[] expected)` — Moves a top-up to the next state only when its current state is expected.
- `Mono<WalletOperationEntity> finalizeOperation(String id, WalletOperationMongoStatus expected, WalletOperationMongoStatus next, BigDecimal balance)` — Records the final status and balance only if the expected state still matches.
- `Update changeStatus(WalletOperationMongoStatus next)` — Sets the new operation status and refreshes its update timestamp.
- `Mono<WalletOperationEntity> update(Criteria criteria, Update update)` — Applies the guarded Mongo update and returns the new document, or empty if the predicate misses.

### [WalletOperationRepository](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletOperationRepository.java#L17)

Provides reactive persistence access for wallet operation records.

**Methods and constructors**

- `Flux<WalletOperationEntity> findByWalletIdAndTypeAndStatusIn(String walletId, WalletOperationMongoType type, java.util.Collection<WalletOperationMongoStatus> statuses)` — Includes every top-up which could still settle, including legacy and uncertain operations.
- `Flux<WalletOperationEntity> findByTypeAndStatusAndUpdatedAtLessThanEqualOrderByUpdatedAtAscIdAsc(WalletOperationMongoType type, WalletOperationMongoStatus status, Instant cutoff, Pageable page)` — Reads a page of matching operations no newer than the cutoff, ordered by update time and then identifier.
- `Mono<Long> deferReceiptRecovery(String id, Instant expectedUpdatedAt, Instant updatedAt)` — Postpones recovery of a recorded receipt only if the observed operation has not changed.
- `Mono<Long> updateTimestampIfUnchanged(String id, WalletOperationMongoType type, WalletOperationMongoStatus status, Instant expectedUpdatedAt, Instant updatedAt)` — Moves the timestamp only when the operation type, status and previous timestamp still match.

### [WalletOutboxMongoOperations](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletOutboxMongoOperations.java#L19)

Owns indexes, conditional writes, claims and reactive Mongo transactions.

**Fields**

- `String PUBLISHED_AT` — Defines published at for this component: `"publishedAt"`.
- `String AVAILABLE_AT` — Defines available at for this component: `"availableAt"`.
- `ReactiveMongoOperations mongo` — Reactive MongoDB access for conditional reads and writes.

**Methods and constructors**

- `Mono<String> ensurePublishIndex()` — Ensures the index used to locate wallet events eligible for publication.
- `Mono<WalletOutboxEntity> claim(Instant now, Instant availableAt, String token)` — Leases one eligible unpublished wallet event for delivery.

### [WalletOutboxRepository](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletOutboxRepository.java#L13)

Provides reactive persistence access for wallet outbox records.

**Methods and constructors**

- `Mono<Long> acknowledge(String id, String token, Instant publishedAt)` — Marks the claimed wallet event published only when the lease token matches.

### [WalletPaymentReceiptRepository](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletPaymentReceiptRepository.java#L8)

Provides reactive persistence access for wallet payment receipt records.

### [WalletRepository](../wallet/src/main/java/com/playtomic/tests/wallet/repositories/WalletRepository.java#L11)

Provides reactive persistence access for wallet records.

**Methods and constructors**

- `Mono<Long> fenceAdmission(String id, String currency)` — Takes a transaction-local write fence on the existing wallet, without creating a posting.

<a id="pkg-root"></a>
## `root`

Starts the service and wires shared infrastructure.

### [WalletApplication](../wallet/src/main/java/com/playtomic/tests/wallet/WalletApplication.java#L16)

Spring Boot entry point for the wallet service.

**Methods and constructors**

- `void main(String[] args)` — Starts the Spring Boot application with the supplied command-line arguments.
- `StructuredEvents walletEvents()` — Exposes the wallet structured-event registry as a Spring bean.

<a id="pkg-services"></a>
## `services`

Coordinates lookup, reservation, external dispatch and local settlement.

### [WalletLookupService](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletLookupService.java#L14)

Looks up wallets and prepares the service outcome for the caller.

**Fields**

- `WalletEntityService entityService` — Provides model-level wallet reads and guarded wallet persistence.
- `WalletOutcomeHandler outcomeHandler` — Converts application results and failures to the wallet Outcome contract.

**Methods and constructors**

- `Mono<Outcome<WalletModel, Error>> findById(String id)` — Looks up the model for the supplied identifier.

### [WalletMutationService](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletMutationService.java#L39)

Coordinates idempotent wallet mutations and separates provider dispatch from transactional balance changes.

**Fields**

- `String OPERATION_ID_DIGEST` — Defines operation id digest for this component: `"SHA-256"`.
- `String WALLET_ID_LENGTH_SEPARATOR` — Defines wallet id length separator for this component: `":"`.
- `WalletLookupService lookupService` — Looks up wallet models without exposing Mongo entities.
- `WalletOperationService operationService` — Reserves, transitions or settles recorded operations.
- `ReactiveCircuitBreaker walletPaymentCircuitBreaker` — Gates provider dispatch; an open breaker is not a provider decline.
- `WalletMutationMetrics metrics` — Records mutation and provider timings separately.
- `WalletOutcomeHandler outcomeHandler` — Converts application results and failures to the wallet Outcome contract.
- `WalletTopUpProviders paymentProviders` — Provider registry or settings keyed by provider identifier.

**Methods and constructors**

- `Mono<Outcome<WalletOperationModel, Error>> topUp(String walletId, String key, BigDecimal amount, String currency, String creditCardNumber)` — Requests an idempotent top-up through Stripe; only the reservation winner dispatches a charge.
- `Mono<Outcome<WalletOperationModel, Error>> topUp(String walletId, String key, BigDecimal amount, String currency, String provider, String creditCardNumber)` — Requests an idempotent top-up through the selected provider; only the reservation winner dispatches a charge.
- `Mono<Outcome<WalletOperationModel, Error>> spend(String walletId, String key, BigDecimal amount, String currency)` — Debits an affordable amount once per operation key; replay returns the recorded outcome.
- `Mono<WalletOperationModel> execute(WalletOperationModel request, Function<WalletOperationModel, Mono<WalletOperationModel>> onReserved)` — Looks up an existing command or reserves a new one; only the reservation winner may dispatch.
- `Mono<WalletOperationModel> replay(WalletOperationModel existing, WalletOperationModel request)` — Rejects conflicting reuse; resumes eligible local settlement or returns the recorded state without charging again.
- `Mono<WalletOperationModel> charge(WalletOperationModel operation, String card)` — Dispatches once behind the breaker, records a confirmed receipt, and distinguishes decline, breaker refusal and unknown outcome.
- `Mono<WalletOperationModel> apply(String id)` — Requests local settlement and treats disappearance of a reserved operation as an invariant failure.
- `Mono<WalletOperationModel> missingOperation()` — Emits an invariant error when a previously reserved operation is missing.
- `WalletOperationModel request(String walletId, String key, BigDecimal amount, String currency, WalletOperationType type, String provider)` — Validates wallet/key/currency and positive amount; constructs a pending operation with a separate reference for top-ups.
- `String operationId(String walletId, String key)` — Hashes UTF-8 wallet-length prefix, separator, wallet and key to make replay identity stable and wallet-scoped.
- `WalletMutationException invalid(String message)` — Creates a mutation exception classified as invalid input.

### [WalletOperationService](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletOperationService.java#L44)

Internal wallet operation commands shared by mutations and reconciliation. Transaction failures stay on the reactive error channel for rollback and retry; `WalletMutationService` translates them at the business boundary.

**Fields**

- `WalletOperationEntityService operationEntityService` — Reads the operation journal and performs expected-state writes.
- `WalletEntityService entityService` — Provides model-level wallet reads and guarded wallet persistence.
- `WalletPaymentReceiptEntityService receiptEntityService` — Inserts receipts keyed by the provider payment ID.
- `WalletOutboxEntityService outboxEntityService` — Persists or claims balance notifications separately from Kafka delivery.
- `IWalletTransactions walletTransactions` — Runs local reactive work atomically; excludes remote payment effects.

**Methods and constructors**

- `Mono<Outcome<Optional<WalletOperationModel>, Error>> find(String id)` — Looks up the recorded operation, representing absence as an empty optional result.
- `Mono<Outcome<Optional<WalletOperationModel>, Error>> reserve(WalletOperationModel request)` — An empty optional means an operation already owns this wallet/key pair.
- `Mono<Outcome<Optional<WalletOperationModel>, Error>> markPaymentOutcome(String id, WalletOperationStatus outcome)` — Records the provider outcome for an operation in its expected payment state.
- `Mono<Outcome<Optional<WalletOperationModel>, Error>> recordReceipt(String id, String providerPaymentId)` — Records provider acceptance and its receipt transactionally before local crediting.
- `Mono<Outcome<Optional<WalletOperationModel>, Error>> apply(String id)` — Only local work is retried. A recorded receipt stays recoverable if this transaction fails.
- `Mono<WalletOperationModel> markPaymentStatus(String id, WalletOperationStatus outcome)` — Allows only review, rejection or provider-unavailable transitions from pending; rereads on a guard miss.
- `Mono<Void> checkCapacity(String walletId, BigDecimal balance)` — One hold needs only an exact endpoint. For multiple holds, bound every subset sum at the finest participating decimal place, independently of receipt arrival order.
- `Mono<WalletOperationModel> applyToWallet(WalletOperationModel operation, WalletModel wallet, boolean debit)` — Rejects unaffordable spends or applies a signed delta, finalizes the operation and enqueues the balance event in the same transaction.
- `Mono<WalletOperationModel> finish(WalletOperationModel operation, WalletOperationStatus status, BigDecimal balance)` — Conditionally finalizes status and resulting balance; a missed expected state fails settlement.

### [WalletOperationService.Transition](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletOperationService.java#L53)

Pairs the resulting operation with whether this invocation changed it.

**Fields**

- `WalletOperationModel operation` — Recorded operation returned by the transition.
- `boolean changed` — Whether the transaction actually performed a transition; replays should not log another change.

**Methods and constructors**

- `WalletOperationModel report(WalletLogEvent event)` — Logs only a newly committed transition, then returns the operation for both writes and replays.

### [WalletOperationService.Envelope](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletOperationService.java#L141)

Local accumulator for the exact-credit capacity check.

**Fields**

- `BigDecimal total` — Candidate balance plus all unsettled credit amounts at the participating scale.
- `int count` — Number of unsettled credits included in the capacity calculation.

### [WalletOutcomeHandler](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletOutcomeHandler.java#L16)

Prepares business results without changing wallet operation state.

**Methods and constructors**

- `Mono<Outcome<WalletModel, Error>> lookup(Mono<WalletModel> result)` — Produces a wallet lookup outcome, treating an empty result as a missing wallet.
- `Mono<Outcome<WalletOperationModel, Error>> mutation(Mono<WalletOperationModel> result)` — Converts a mutation result or failure into the outcome returned to wallet callers.
- `Mono<Outcome<T, Error>> prepare(Mono<T> result)` — Wraps a value as success, normalizes recoverable exceptions and propagates failures that must escape.

### [WalletTopUpProviders](../wallet/src/main/java/com/playtomic/tests/wallet/services/WalletTopUpProviders.java#L11)

Providers enabled for fresh wallet top-ups, not a live health probe.

**Fields**

- `Map<String, IAdapter> providers` — Explicitly enabled top-up providers keyed by identifier.

**Methods and constructors**

- `WalletTopUpProviders(Map<String, IAdapter> providers)` — Registers the adapters available for top-up dispatch.
- `List<String> activeIds()` — Lists identifiers of configured top-up adapters, not live provider readiness.
- `boolean isActive(String id)` — Checks whether a top-up adapter is configured for the supplied identifier.
- `Mono<PaymentReceiptModel> charge(String id, CardChargeModel charge)` — Invokes the registered charge adapter for this provider.

<a id="pkg-services-adapter"></a>
## `services.adapter`

Interprets provider-specific decisions; PayPal and Redsys fixtures are not fallback top-up providers.

### [IAdapter](../wallet/src/main/java/com/playtomic/tests/wallet/services/adapter/IAdapter.java)

All three providers implement `Mono<PaymentReceiptModel> charge(CardChargeModel request)` and `Mono<PaymentRefundModel> refund(PaymentRefundModel request)`. Only Stripe is eligible for top-up dispatch. A refund references a collected provider payment, not a wallet purchase.

### [PayPalAdapter](../wallet/src/main/java/com/playtomic/tests/wallet/services/adapter/PayPalAdapter.java)

`charge` privately creates an approved EUR order, captures it, and returns the capture ID rather than the order ID. `refund` submits that capture ID and checks the full-refund confirmation.

### [RedsysAdapter](../wallet/src/main/java/com/playtomic/tests/wallet/services/adapter/RedsysAdapter.java)

`charge` privately authorizes an EUR amount, validates the unsigned fixture response, then captures the authorization. Only the resulting capture ID is a payment receipt. `refund` uses that ID, not the authorization code.

### [StripeAdapter](../wallet/src/main/java/com/playtomic/tests/wallet/services/adapter/StripeAdapter.java#L16)

Translates wallet payment models into Stripe client calls and maps charge receipts back.

**Fields**

- `StripeClient client` — Outbound HTTP dependency for the provider protocol.
- `StripePaymentMapper mapper` — Converts this service’s storage or transport values to and from application models.

**Methods and constructors**

- `Mono<PaymentReceiptModel> charge(CardChargeModel model)` — Converts the charge model to the Stripe request and maps an accepted receipt back to the wallet.
- `Mono<PaymentRefundModel> refund(PaymentRefundModel model)` — Requests a refund for a provider payment, not a return of a wallet purchase.

<a id="pkg-services-client"></a>
## `services.client`

Owns outbound provider HTTP calls, deadlines and wire parsing.

### [PayPalClient](../wallet/src/main/java/com/playtomic/tests/wallet/services/client/PayPalClient.java#L20)

Creates and captures orders through the configured PayPal endpoints.

**Fields**

- `ProviderHttpClient http` — Outbound HTTP dependency for the provider protocol.
- `WalletPaymentProviderProps.Provider settings` — Configuration supplying this component’s endpoints, limits or worker timing.

**Methods and constructors**

- `PayPalClient(WebClient client, WalletPaymentProviderProps props)` — Builds the provider HTTP helper using this provider’s settings and deadline.
- `Mono<Created> create(Create request)` — Submits an order to the configured PayPal orders endpoint.
- `Mono<Capture> capture(String orderId)` — Requests capture of the identified PayPal order.
- `Mono<Capture> captureValidated(String orderId)` — Rejects invalid order path segments before sending the capture and projecting its response.
- `String text(JsonNode object, String field)` — Reads a string-valued JSON property, returning an empty string for other node types.

### [ProviderHttpClient](../wallet/src/main/java/com/playtomic/tests/wallet/services/client/ProviderHttpClient.java#L19)

Shared JSON POST transport for fixture clients.

**Fields**

- `WebClient client` — Outbound HTTP dependency for the provider protocol.
- `Duration requestTimeout` — Deadline for the named work, run, send, HTTP response or connection respectively.

**Methods and constructors**

- `Mono<ResponseEntity<JsonNode>> post(URI uri, Object body, HttpStatus expected, HttpStatus alternate)` — Defers JSON POST creation and enforces the configured request deadline.

### [RedsysClient](../wallet/src/main/java/com/playtomic/tests/wallet/services/client/RedsysClient.java#L17)

Submits authorization envelopes to the configured Redsys endpoint.

**Fields**

- `ProviderHttpClient http` — Outbound HTTP dependency for the provider protocol.
- `WalletPaymentProviderProps.Provider settings` — Configuration supplying this component’s endpoints, limits or worker timing.

**Methods and constructors**

- `RedsysClient(WebClient client, WalletPaymentProviderProps props)` — Builds the provider HTTP helper using this provider’s settings and deadline.
- `Mono<Envelope> authorize(Envelope envelope)` — Posts the authorization envelope to the configured Redsys endpoint.
- `String text(JsonNode body, String field)` — Reads a string-valued JSON property, returning an empty string for other node types.

### [StripeClient](../wallet/src/main/java/com/playtomic/tests/wallet/services/client/StripeClient.java#L24)

Calls the configured charge and refund endpoints and interprets Stripe responses.

**Fields**

- `WalletPaymentProviderProps.Provider settings` — Configuration supplying this component’s endpoints, limits or worker timing.
- `WebClient webClient` — Outbound HTTP dependency for the provider protocol.

**Methods and constructors**

- `StripeClient(WalletPaymentProviderProps props, WebClient webClient)` — Uses the supplied HTTP client and configured provider endpoints for Stripe requests.
- `Mono<ChargeReceiptDto> charge(ChargeRequestDto request)` — Submits the charge; a confirmed HTTP 422 rejection is distinct from an uncertain transport failure.
- `Mono<Void> refund(RefundRequestDto request)` — Requests a refund for a provider payment, not a return of a wallet purchase.
- `boolean supportsFixtureEvidence()` — Tests whether the configured charge URL is eligible for the local fixture evidence protocol.
- `Mono<StripeChargeEvidence> lookup(UUID reference)` — Queries the recorded charge without repeating the payment.
- `Mono<T> withRequestTimeout(Mono<T> request)` — Bounds the request and maps uncertain transport failures to a Stripe service error.
- `boolean isUnconfirmedTransportFailure(Throwable error)` — Classifies timeout, WebClient and codec failures without swallowing failures that must propagate.

<a id="pkg-services-entity"></a>
## `services.entity`

Maps persistence results to models and exposes wallet-specific guarded writes.

### [WalletBalanceAuditService](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletBalanceAuditService.java#L19)

Compares a historical wallet snapshot with the ledger through the same sequence.

**Fields**

- `WalletAuditMongoOperations repository` — Typed persistence dependency for this service’s records.
- `IWalletTransactions transactions` — Runs local reactive work atomically; excludes remote payment effects.

**Methods and constructors**

- `Mono<Boolean> auditNext(Duration lease)` — Claims the next due wallet period and audits it if a claim is available.
- `Mono<Boolean> audit(WalletAuditScheduleEntity claim)` — Compares the claimed cutoff snapshot with its ledger and records a checkpoint or discrepancy.

### [WalletBalanceAuditService.Total](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletBalanceAuditService.java#L50)

Folds ordered ledger postings into a reconstructed balance.

**Fields**

- `String currency` — Currency in which this amount or balance is denominated; amounts in different currencies are not interchangeable.
- `BigDecimal balance` — Wallet funds in major currency units.
- `long sequence` — Wallet-local posting position, used to detect ledger gaps.
- `boolean continuous` — Whether every posting seen so far has the next sequence and expected currency.

**Methods and constructors**

- `Total(WalletAuditScheduleEntity schedule)` — Starts at the verified pair, otherwise the opening pair; rejects a partially populated verified checkpoint.
- `Total add(WalletPostingEntity posting)` — Checks continuity and currency, adds the signed posting, and advances the accumulator sequence.

### [WalletEntityService](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletEntityService.java#L21)

Provides model-level access to wallet records.

**Fields**

- `WalletRepository repository` — Typed persistence dependency for this service’s records.
- `WalletEntityMapper mapper` — Converts this service’s storage or transport values to and from application models.
- `IWalletBalanceMongoOperations balanceOperations` — Implements this repository’s atomic MongoDB operations.

**Methods and constructors**

- `Mono<WalletModel> fenceAdmission(String id, String currency)` — Takes the admission fence and reads the wallet in the caller's transaction.
- `Mono<WalletModel> incrementBalance(WalletModel snapshot, BigDecimal delta, Optional<BigDecimal> minimumBalance)` — A guard miss is empty; a present document must map or fail the transaction.

### [WalletJobLeaseEntityService](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletJobLeaseEntityService.java#L19)

Provides model-level access to wallet job lease records.

**Fields**

- `WalletJobLeaseRepository repository` — Typed persistence dependency for this service’s records.
- `WalletJobLeaseEntityMapper mapper` — Converts this service’s storage or transport values to and from application models.
- `IWalletJobLeaseMongoOperations mongoOperations` — Implements this repository’s atomic MongoDB operations.

**Methods and constructors**

- `Mono<String> acquire(String job, Duration duration)` — Attempts to obtain the job lease and returns the token when acquired.
- `Mono<Void> release(String job, String token)` — Releases the job lease only for the supplied owner token.

### [WalletOperationEntityService](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletOperationEntityService.java#L33)

Provides model-level access to wallet operation records.

**Fields**

- `Pattern OPERATION_ID_DUPLICATE` — Defines operation id duplicate for this component: `Pattern.compile("^E11000 duplicate key error collection: \\S+\\.wallet_operations index: _id_ dup key:")`.
- `WalletOperationRepository repository` — Typed persistence dependency for this service’s records.
- `WalletOperationEntityMapper mapper` — Converts this service’s storage or transport values to and from application models.
- `IWalletOperationMongoOperations mongoOperations` — Implements this repository’s atomic MongoDB operations.

**Methods and constructors**

- `Mono<String> ensureCapacityIndex()` — Makes the per-wallet capacity index ready outside the mutation transaction.
- `Mono<WalletOperationModel> findById(String id)` — Looks up the model for the supplied identifier.
- `Flux<BigDecimal> unsettledCredits(String walletId)` — Exposes unsettled credit amounts.
- `Mono<WalletOperationModel> insertIfAbsent(WalletOperationModel request)` — Attempts to reserve a new operation without overwriting another caller's reservation.
- `boolean isReservationCollision(Throwable failure)` — Recognizes only a duplicate on the operation collection’s identity index as an existing reservation.
- `Mono<WalletOperationModel> transitionTopUp(String id, WalletOperationStatus next, WalletOperationStatus[] expected)` — Moves a top-up to the next state only when its current state is expected.
- `Mono<WalletOperationModel> finalizeOperation(String id, WalletOperationStatus expected, WalletOperationStatus next, BigDecimal balance)` — Records the final status and balance only if the expected state still matches.
- `Mono<String> ensureReconciliationIndex()` — Ensures the index used to find operations eligible for reconciliation.
- `Flux<WalletOperationModel> reconciliationBatch(WalletOperationStatus status, Instant cutoff, int limit)` — Selects a bounded batch of operations in the requested status at or before the cutoff.
- `Mono<Void> deferReceiptRecovery(WalletOperationModel operation)` — Postpones recovery of a recorded receipt only if the observed operation has not changed.
- `Mono<Void> deferReview(WalletOperationModel operation)` — Moves the next review time only if the observed operation is still unchanged.
- `Mono<WalletOperationModel> mapOperation(WalletOperationEntity entity)` — Maps a present journal entity to its model; empty conversion is an error, not a missing operation.

### [WalletOutboxEntityService](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletOutboxEntityService.java#L21)

Provides model-level access to wallet outbox records.

**Fields**

- `WalletOutboxRepository repository` — Typed persistence dependency for this service’s records.
- `WalletOutboxEntityMapper mapper` — Converts this service’s storage or transport values to and from application models.
- `IWalletOutboxMongoOperations mongoOperations` — Implements this repository’s atomic MongoDB operations.

**Methods and constructors**

- `Mono<Void> enqueue(WalletOutboxModel event)` — Persists a wallet event for later publication.
- `Mono<String> ensurePublishIndex()` — Ensures the index used to locate wallet events eligible for publication.
- `Mono<WalletOutboxModel> claim(Duration lease)` — Leases one eligible unpublished wallet event for delivery.
- `Mono<Boolean> acknowledge(WalletOutboxModel event)` — Marks the claimed wallet event published only when the lease token matches.

### [WalletPaymentReceiptEntityService](../wallet/src/main/java/com/playtomic/tests/wallet/services/entity/WalletPaymentReceiptEntityService.java#L16)

Provides model-level access to wallet payment receipt records.

**Fields**

- `WalletPaymentReceiptRepository repository` — Typed persistence dependency for this service’s records.
- `WalletPaymentReceiptEntityMapper mapper` — Converts this service’s storage or transport values to and from application models.

**Methods and constructors**

- `Mono<Void> insert(WalletPaymentReceiptModel receipt)` — Inserts a provider receipt rather than overwriting an existing receipt.
