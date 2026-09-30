# Virtual Card Issuance Platform

A production-style Java 21 + Spring Boot backend for virtual card issuance, top-ups, spending, transaction tracking, concurrency safety, idempotency, observability, and scheduled expiration.

## Requirements coverage

### Functional requirements

- Create a virtual card with cardholder name and initial balance
- Spend from a card
- Top up a card
- Retrieve current card details and balance
- Retrieve paginated transaction history for a card
- Block, unblock and close a card (`PATCH /api/v1/cards/{id}/status`). `CLOSED` is terminal.
- The opening balance is recorded as the first (`ISSUANCE`) history entry, so history always reconciles with the balance
- Card statuses: `ACTIVE`, `BLOCKED`, `CLOSED`
- Transaction statuses: `PENDING`, `SUCCESSFUL`, `DECLINED`

### Business constraints

- Card balance is protected by both application logic and a database `CHECK (balance >= 0)` constraint
- Spend uses a conditional atomic SQL update so concurrent requests cannot overdraw a card
- Top-up uses an atomic SQL increment so concurrent updates are not lost
- Spend and top-up require an `Idempotency-Key`
- A unique database constraint on `(card_id, idempotency_key)` prevents concurrent duplicate processing
- Reusing the same idempotency key with a different amount or operation returns `422 IDEMPOTENCY_KEY_REUSED`
- Only active, unexpired cards can be topped up or spent from
- The service is stateless and can run multiple instances behind a load balancer

### Technical requirements

- Java 21
- Spring Boot 3.3.5
- Lombok
- Spring Web
- Spring Data JPA with targeted native SQL for concurrency-critical mutations
- PostgreSQL
- Flyway migrations
- Bean Validation
- Gradle wrapper
- Docker and Docker Compose
- JUnit 5 / Spring Boot Test
- PostgreSQL Testcontainers
- Spring Boot Actuator, Micrometer and a Prometheus scrape endpoint (`/actuator/prometheus`)
- Correlation-ID aware logging (MDC pattern; add a JSON encoder when shipping logs to a central system)
- OpenAPI / Swagger UI via springdoc (`/swagger-ui.html`)

### Bonus requirements implemented

- Asynchronous processing using Spring application events for non-critical audit persistence
- Scheduled card expiration
- Sliding-window API rate limiting on every endpoint except health probes
- Testcontainers integration tests against PostgreSQL

## Architecture

The solution is intentionally a modular monolith. It keeps the financial consistency boundary in one relational database while separating card, transaction, audit, observability, and web concerns in code.

```text
Client
  |
  v
Correlation ID Filter
  |
Rate Limit Filter
  |
REST Controllers
  |
Application Services
  |-----------------------------|
  v                             v
Card Repository          Transaction Repository
  |-----------------------------|
                |
            PostgreSQL
                |
        transaction commit
                |
                v
        Spring Application Event
                |
          @Async AFTER_COMMIT
                |
                v
           Audit Listener
                |
          audit_events table

Scheduled CardExpirationScheduler
                |
                v
              cards
```

## Package structure

```text
com.nium.virtualcard
├── card
│   ├── api
│   ├── application
│   ├── domain
│   ├── infrastructure
│   └── scheduling
├── transaction
│   ├── api
│   ├── application
│   ├── domain
│   └── infrastructure
├── audit
│   ├── application
│   ├── domain
│   └── infrastructure
├── observability
└── common
    ├── api
    ├── config
    ├── exception
    └── web
```

## Design principles

**Layering.** Each feature module has the same layers and dependencies only point inward:

```text
api  ->  application  ->  domain
              |
        infrastructure  ->  domain
```

- `api`: HTTP DTOs, validation, status codes. The only layer that knows about HTTP.
- `application`: use cases (`CardService`, `TransactionService`, `TransactionHistoryService`). They take plain commands and return domain objects, never HTTP DTOs.
- `domain`: entities and business rules (`Card`, `CardStatus`, `DeclineReason`, `CardTransaction`). No Spring web or persistence-layer dependencies on outer layers.
- `infrastructure`: Spring Data repositories, including the few native statements that must be atomic.

**Module boundaries.** Dependencies between feature modules are one-directional and acyclic:

```text
audit  ->  transaction  ->  card
audit  ->  card
```

`card` knows nothing about `transaction` or `audit`. It publishes `CardIssuedEvent` and `CardStatusChangedEvent`; `transaction` reacts (`IssuanceRecorder`, synchronously inside the issuing database transaction, so card and opening entry commit atomically) and `audit` reacts asynchronously after commit. `transaction` publishes `FinancialTransactionEvent` and likewise does not know `audit`. This is the seam along which a module would be extracted into its own service.

These rules are enforced by `ArchitectureTest` (ArchUnit), so a change that breaks the layering or introduces a cycle fails the build instead of relying on review.

**SOLID in practice.**

- *Single responsibility*: writing money movements (`TransactionService`) is separate from reading history (`TransactionHistoryService`); audit, metrics, rate limiting and correlation IDs are each their own class. `TransactionService.execute` is a short pipeline of named steps (`validKey`, `replay`, `applyToBalance`, `succeed`, `decline`).
- *Open/closed*: new transaction types, new decline reasons and new event consumers are added without touching existing code paths (new enum values, new listeners).
- *Dependency inversion*: services depend on repository interfaces, `Clock`, `MeterRegistry` and `ApplicationEventPublisher`, which makes them unit-testable without a database; time is injected so tests are deterministic.
- *Tell, don't ask*: the decline rules live on `Card`; status transition rules live on `CardStatus`.

**Lombok** removes boilerplate only where it is safe: `@Getter` and `@NoArgsConstructor(PROTECTED)` on JPA entities, `@RequiredArgsConstructor` for constructor injection, `@Slf4j` for loggers. Entities intentionally have **no setters** (`@Setter`/`@Data` are not used): balance and status change only through guarded SQL, so a full-entity save can never overwrite a concurrent money movement. DTOs, commands, events and results are Java records.

**Other conventions.** Constructor injection everywhere; immutable records for DTOs, commands, events and results; money is always `BigDecimal` with scale 2; configuration lives in `application.yml` and is overridable with environment variables; every failure maps to a stable `ApiError` code.

## Failure modes

| Situation | Behaviour |
|---|---|
| Client retries after a timeout | Same `Idempotency-Key` returns the original outcome; money moves once |
| Two requests race with the same key | Unique constraint + `ON CONFLICT DO NOTHING`: one executes, the other replays its result |
| Concurrent spends exceed balance | Guarded `UPDATE ... WHERE balance >= amount` lets exactly the affordable ones through; the rest are recorded as declined |
| App crashes mid-request | The whole operation is one database transaction: either fully applied or fully rolled back, and a retry with the same key is safe |
| App crashes after commit, before the audit write | That audit record is lost (in-process events are best effort). Financial data is unaffected. A transactional outbox removes this gap |
| Audit queue is full | Bounded executor (4-8 threads, queue of 1000); queued audit writes are drained on graceful shutdown (`await-termination`) |
| Database is down | Requests fail with `500`; nothing is partially applied; health endpoint reports `DOWN` |
| Client floods the API | `429` with `Retry-After`; other clients are unaffected |

## Key design choices

### 1. Atomic balance mutations

Spending does not use a Java read-modify-write sequence. PostgreSQL performs the condition and update atomically:

```sql
UPDATE cards
SET balance = balance - :amount
WHERE id = :cardId
  AND status = 'ACTIVE'
  AND expires_at > :now
  AND balance >= :amount;
```

If the statement updates zero rows, the service checks whether the card is expired, inactive, or lacks funds and records a declined transaction. This removes the lost-update race that occurs when two application threads read the same balance before writing.

Top-ups use an atomic database increment with the same active/unexpired checks.

### 2. Database-backed idempotency

Each spend/top-up first reserves a transaction row with status `PENDING` using:

```sql
INSERT ... ON CONFLICT (card_id, idempotency_key) DO NOTHING
```

Only one concurrent request can own a given key. Other requests load and return the existing transaction result instead of applying money movement again.

A replay is accepted only when its transaction type and amount match the original request. A mismatched replay returns `422 IDEMPOTENCY_KEY_REUSED`.

### 3. Transaction lifecycle

```text
PENDING -> SUCCESSFUL
        -> DECLINED
```

Successful and declined attempts are retained so transaction history remains auditable. Balance mutation and transaction completion happen in the same database transaction.

`PENDING` exists because the idempotency reservation is written first, but reservation and completion share one database transaction, so other clients never observe a `PENDING` row today. The status is kept in the model for when authorization/capture flows or external processors make a genuinely asynchronous pending state necessary.

A declined attempt is stored under its idempotency key like any other outcome. Retrying the same key replays the same decline (for example `INSUFFICIENT_FUNDS`) even if the card has since been topped up; the client must use a new key to retry. This is deliberate: a key identifies one logical request and must always produce one answer.

The opening balance of a card is recorded as an `ISSUANCE` transaction (skipped when the initial balance is zero), so summing successful history entries always equals the current balance.

### 3a. Card status changes

`PATCH /api/v1/cards/{id}/status` moves a card between `ACTIVE`, `BLOCKED` and `CLOSED`. Transition rules live on `CardStatus` (`CLOSED` is terminal). The change is a compare-and-set native update of the `status` column only, never a full-entity save, so it cannot overwrite a concurrent balance change, and a racing change (for example the expiry job closing the card) is reported as `409 INVALID_STATUS_TRANSITION`.

The "why was this declined" rules (`expired`, `not active`, `insufficient funds`) are modeled on the `Card` domain object (`Card.spendDeclineReason` / `topUpDeclineReason`). SQL still enforces the same rules atomically; the domain methods explain a refusal after the fact.

### 4. Money representation

Money uses `BigDecimal` in Java and `NUMERIC(19,2)` in PostgreSQL. `double` and `float` are intentionally avoided.

### 5. Scheduled card expiration

Cards have an `expiresAt` timestamp. If the caller does not provide one at issuance, the platform defaults to three years after creation.

A scheduled job closes expired cards. Financial SQL also checks `expires_at > now`, so expiration is enforced immediately even if the scheduler has not run yet.

Because the original card status model only allows active, blocked, or closed, expiration transitions a card to `CLOSED` rather than inventing a new status.

### 6. Async non-critical auditing

After a financial database transaction commits, a Spring application event is delivered to an `@Async` + `@TransactionalEventListener(AFTER_COMMIT)` listener. The listener writes a compact audit record in its own transaction.

Financial balance changes remain synchronous. Audit processing is deliberately outside the critical money path.

For a distributed production architecture, this would evolve to a transactional outbox plus Kafka rather than an in-process event.

### 7. Rate limiting

Every endpoint except the health probes (`/actuator/health/**`) is protected by a per-client sliding-window-counter limiter: the previous minute's count is weighted by how much of it still overlaps the sliding window, which removes the 2x burst a plain fixed window allows at minute boundaries. The default is 120 requests per minute and is configurable with `RATE_LIMIT_RPM`.

The client is identified by the remote address. Behind a reverse proxy or load balancer set `RATE_LIMIT_TRUST_FORWARDED_FOR=true` so the first `X-Forwarded-For` hop is used instead; leave it off when clients can reach the service directly, since the header is otherwise spoofable. Tracked clients are capped at 50,000; beyond that, new clients share one overflow bucket so memory stays bounded under address-spraying.

Rejected requests return HTTP `429 Too Many Requests` with an accurate `Retry-After` header and increment `virtual_card_rate_limit_rejected_total`.

State is in memory, so limits are per instance. In a multi-instance deployment the limiter should move to an API gateway or a distributed store such as Redis so limits are shared.

### 8. Observability

Every HTTP request receives or propagates an `X-Correlation-Id`, which is also placed in the logging MDC. Client-supplied values are accepted only if they match `[A-Za-z0-9._-]{1,64}`; anything else is replaced with a generated UUID to prevent log injection.

Custom Micrometer metrics include:

- `virtual_card_cards_created_total`
- `virtual_card_status_changes_total`
- `virtual_card_transactions_total`
- `virtual_card_transaction_duration`
- `virtual_card_idempotent_replays_total`
- `virtual_card_expired_total`
- `virtual_card_rate_limit_rejected_total`

Actuator exposes `health`, `info`, `metrics` and `prometheus` (`/actuator/prometheus`) endpoints. Card issuance, status changes and every financial outcome are logged, and all of them are written to `audit_events` asynchronously.

## Database schema

Flyway migrations are under `src/main/resources/db/migration`.

Main tables:

```text
cards
- id
- cardholder_name
- balance
- status
- created_at
- expires_at

card_transactions
- id
- card_id
- type
- amount
- status
- idempotency_key
- balance_after
- failure_code
- created_at
- completed_at

audit_events
- id
- event_type
- card_id
- transaction_id
- details
- created_at
```

Important database guarantees:

- `cards.balance >= 0`
- transaction amount must be positive
- constrained status/type values
- unique `(card_id, idempotency_key)`
- indexed transaction history by `(card_id, created_at DESC)`
- indexed card expiration lookup

## API

### Create card

```http
POST /api/v1/cards
Content-Type: application/json
```

```json
{
  "cardholderName": "Abusalem M",
  "initialBalance": 1000.00
}
```

Optional custom expiration:

```json
{
  "cardholderName": "Abusalem M",
  "initialBalance": 1000.00,
  "expiresAt": "2028-09-29T12:00:00Z"
}
```

The returned `id` is a random 16-digit number with a Luhn check digit (e.g. `4539148803436467`), stored as `BIGINT`. A non-numeric `{cardId}` in any path returns `400`.

### Retrieve card

```http
GET /api/v1/cards/{cardId}
```

### Top up

```http
POST /api/v1/cards/{cardId}/top-ups
Idempotency-Key: topup-order-1001
Content-Type: application/json
```

```json
{
  "amount": 500.00
}
```

### Spend

```http
POST /api/v1/cards/{cardId}/spends
Idempotency-Key: merchant-payment-5001
Content-Type: application/json
```

```json
{
  "amount": 250.00
}
```

### Change card status

```http
PATCH /api/v1/cards/{cardId}/status
Content-Type: application/json
```

```json
{
  "status": "BLOCKED"
}
```

Allowed: `ACTIVE` <-> `BLOCKED`, and either to `CLOSED`. `CLOSED` is terminal. Anything else returns `409 INVALID_STATUS_TRANSITION`.

### Transaction history

```http
GET /api/v1/cards/{cardId}/transactions?page=0&size=20
```

Returns `{ content, page, size, totalElements, totalPages }`, newest first (ties broken by id). Page size defaults to 20 and is capped at 100. To retrieve every transaction in one call use `?all=true`, which returns a single page containing the full history, bounded at 10,000 entries so one huge card cannot exhaust memory; beyond that, walk the pages.

Swagger UI is available at `/swagger-ui.html`.

## Error model

Every failure uses the same body. `correlationId` matches the `X-Correlation-Id` response header and the server logs:

```json
{
  "code": "INSUFFICIENT_FUNDS",
  "message": "Card does not have sufficient balance",
  "timestamp": "2026-09-29T12:00:00Z",
  "path": "/api/v1/cards/.../spends",
  "correlationId": "5d0c7a1e-..."
}
```

All codes live in one enum, `ErrorCode`, together with the HTTP status they are sent with. Clients should branch on `code`; the status tells generic HTTP tooling the class of problem.

| Status | Codes | Meaning |
|---|---|---|
| 400 | `VALIDATION_ERROR`, `MALFORMED_REQUEST`, `INVALID_PARAMETER`, `INVALID_REQUEST`, `MISSING_IDEMPOTENCY_KEY`, `MISSING_HEADER` | The request itself is wrong |
| 404 | `CARD_NOT_FOUND` | Unknown card |
| 409 | `CARD_NOT_ACTIVE`, `CARD_EXPIRED`, `INVALID_STATUS_TRANSITION`, `DATA_CONFLICT` | Request is fine but conflicts with the card's current state |
| 422 | `INSUFFICIENT_FUNDS`, `IDEMPOTENCY_KEY_REUSED` | Well-formed, but rejected by a business rule |
| 429 | `RATE_LIMIT_EXCEEDED` | Client is over its limit (`Retry-After` header set) |
| 500 | `INTERNAL_ERROR` | A bug or outage; details are logged, never returned |

How errors are produced:

- Deliberate failures are custom exceptions deriving from `ApiException` (`CardNotFoundException`, `IdempotencyConflictException`, `InvalidStatusTransitionException`, `InvalidRequestException`). Each carries its `ErrorCode`, so one handler method maps all of them and adding a new one needs no handler change.
- A declined spend/top-up is not an exception (throwing would roll back the recorded decline). The decline reason (`INSUFFICIENT_FUNDS`, `CARD_NOT_ACTIVE`, `CARD_EXPIRED`) is mapped to the `ErrorCode` of the same name; `ErrorCodeTest` guarantees every reason has one.
- Generic exceptions such as `IllegalArgumentException` are deliberately not treated as client errors: if one escapes, it is a bug and becomes a `500`, instead of being blamed on the client.
- Amounts with more than two decimals are rejected (`INVALID_REQUEST`), never silently rounded.
- Spring MVC's own errors (for example `405 METHOD_NOT_ALLOWED`, `415 UNSUPPORTED_MEDIA_TYPE`, `404 NOT_FOUND` for unknown routes) keep their status but use the same body.
- Database constraint violations that slip through become `409 DATA_CONFLICT` without leaking constraint names.

## Running locally

Requirements:

- Java 21
- Docker / Docker Compose

The Gradle wrapper is included, so a separate Gradle installation is not required.

Start PostgreSQL:

```bash
docker compose up -d postgres
```

Run the service:

```bash
./gradlew bootRun
```

Windows:

```bat
gradlew.bat bootRun
```

The API starts on `http://localhost:8080`. Database defaults (`postgres` / `postgres` on `localhost:5432/virtual_cards`) match `docker-compose.yml`; override with `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`.

### Run everything with Docker

```bash
docker compose up --build
```

## Tests

Run:

```bash
./gradlew clean test
```

There are two layers of tests.

**Fast tests (no Docker needed, always run):**

- `ArchitectureTest`: layering and module-dependency rules (no cycles, `card` independent of other modules)
- `IssuanceRecorderTest`, `TransactionHistoryServiceTest`: the opening-balance listener and the read side
- `CardServiceTest`: issuance, default/explicit expiry, precision rules, status transition rules and racing status changes
- `TransactionServiceTest`: successful spend/top-up, every decline reason, idempotent replay (including replay of declines), key reuse with a different amount or type, key trimming and length rules, history paging
- `ApiEndpointsTest`: HTTP contract via MockMvc. Status codes, `ApiError` bodies, validation, missing `Idempotency-Key`, `Idempotent-Replayed` header, page-size capping, correlation-id handling, 404/405/500 handling
- `RateLimitFilterTest`: limit, per-client isolation, window reset, sliding-window behaviour across a boundary, trusted/untrusted `X-Forwarded-For`, health-probe exemption

**Testcontainers suite (real PostgreSQL 16, needs Docker):**

- card issuance and the `ISSUANCE` history entry
- top-up and spend persistence
- sequential idempotent replay and key reuse with a different request
- 100 concurrent spends against a finite balance
- concurrent top-ups without lost updates
- concurrent requests using the same idempotency key
- status changes racing with concurrent top-ups (balance is never clobbered)
- blocked-card and closed-card rules
- expired-card rejection and scheduled closure
- history ordering and paging
- asynchronous audit persistence for financial and card lifecycle events
- a full HTTP flow through the real filters, controllers and database

Coverage is measured with JaCoCo on every test run (`build/reports/jacoco/test/html/index.html`): about 98% of lines and 84% of branches with the full suite including Testcontainers. Only `VirtualCardApplication.main` is uncovered in any meaningful way.

The key concurrency scenario starts with a balance of `1000.00` and issues 100 simultaneous spends of `20.00`. Exactly 50 must succeed, 50 must be declined, and the final balance must be `0.00`.

The Testcontainers suite is marked `disabledWithoutDocker = true`, so **without Docker running it is silently skipped** and Gradle still reports success. Check the test report for skipped tests, and start Docker before relying on a green build for the concurrency guarantees.

## Scaling strategy

The application is stateless and does not rely on JVM locks for financial correctness. Multiple service instances can safely share PostgreSQL because the concurrency boundary is the database.

Near-term scaling improvements:

0. Known limit: every spend/top-up on one card serializes on that card's row lock, so a single very hot card is bounded by one transaction at a time (still fast, because the transaction is a few indexed statements). Throughput scales across cards, not within one card. If a single card ever needs more, options are batching/queueing operations per card or moving to an append-only ledger with periodic balance materialization.
1. Tune HikariCP based on database capacity and measured concurrency.
2. Keep balance mutation on the primary database while using read replicas for read-heavy history endpoints.
3. Partition/archive very large transaction and audit tables.
4. Move rate limiting to an API gateway or Redis-backed distributed limiter.
5. Add a transactional outbox and Kafka for reliable downstream events.
6. Add OpenTelemetry tracing, centralized logs, dashboards, SLOs, and alerts.
7. Run load tests with k6 or Gatling to validate throughput and p95/p99 latency.

## Evolution to microservices / event-driven architecture

A future architecture could separate:

```text
API Gateway
    |
Card API / Card Service
    |
Ledger Service ---- PostgreSQL
    |
Transactional Outbox
    |
Kafka
 |        |          |           |
Audit   Notification Fraud     Analytics
```

The current modular boundaries make those extractions possible without requiring distributed transactions today.

For a real financial platform, `cards.balance` should eventually become a projection/cached balance over an immutable double-entry ledger. That ledger would be the authoritative money source and would support reversals, refunds, authorizations, settlement, reconciliation, and external processor integration more safely.

## External-system evolution

External processors should be hidden behind application ports/adapters rather than called directly from controllers or entities. For example, a future card-network or issuer processor can be represented by a `CardProcessor` interface with provider-specific adapters. Timeouts, retries with backoff, circuit breakers, provider idempotency keys, and reconciliation jobs would be added around that boundary. Events destined for external systems should be emitted through a transactional outbox so a database commit and message publication cannot diverge.

## Trade-offs and pragmatic choices

- A modular monolith was chosen instead of multiple deployables because it preserves strong transactional consistency and keeps the exercise focused on correctness.
- Spring Data JPA is used for normal persistence, while native SQL is used only where atomic concurrency behavior matters.
- The local rate limiter is intentionally simple. A distributed limiter is a future scaling concern.
- Spring application events are enough to demonstrate asynchronous non-critical processing. Kafka would add operational complexity without improving the assignment's core financial correctness.
- Card expiration closes a card because the required domain lists only active, blocked, and closed states.
- Currency is not modeled because the requested entity has only an amount/balance. A production system would require currency-aware money types.

## What I would improve with more time

- Double-entry ledger and immutable ledger entries
- Authorization/capture/reversal/refund transaction types
- Multi-currency support
- Authentication, authorization, and cardholder ownership rules
- Transactional outbox + Kafka
- Redis/API-gateway distributed rate limiting
- OpenTelemetry tracing and production dashboards
- External card processor integration
- Reconciliation workflows
- Fraud/risk checks
- Retention policy for idempotency keys: keys are kept forever today; production would expire them (for example after 24-72 hours, as payment APIs do) and partition/archive old transactions
- Contract tests and load/performance tests
- Structured (JSON) logging and a dashboards/alerts bundle for the Prometheus metrics
- Audit events for reads and for denied requests (currently only state changes and financial outcomes are audited)

## Learning strategy for new libraries/tools

For unfamiliar tools, the approach is:

1. Start from the official documentation and a minimal working example.
2. Validate behavior with a small focused test before introducing it into the financial path.
3. Prefer established Spring idioms over custom framework abstractions.
4. Add integration tests for database- or infrastructure-dependent behavior.
5. Document assumptions and failure modes in the README so future maintainers understand why the dependency exists.

Testcontainers is used here specifically because concurrency and SQL semantics should be tested against PostgreSQL rather than inferred from an in-memory database.

## Submission notes

- Submit the source tree and Gradle wrapper.
- Exclude `build/`, `target/`, `.gradle/`, IDE and tooling metadata (`.idea/`, `.claude/`, `.remember/`), and other generated output. `.gitignore` already covers these.
- Include the real `.git` directory (commit history) in the archive.
