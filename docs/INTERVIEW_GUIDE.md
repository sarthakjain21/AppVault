# Digital Wallet — Architecture & Interview Guide

This document explains every layer of the system, why each technology was chosen, the trade-offs behind every non-obvious decision, and the interview questions each part prepares you for. Read it next to the code — every claim here points at a real class.

---

## 1. High-Level Architecture

```
                        ┌──────────────────────────────────────────────┐
                        │                Spring Boot App               │
 Client ── HTTPS ──►    │  RateLimitFilter → JwtAuthenticationFilter   │
                        │        → Controller → Service → Repository   │
                        └──────┬──────────────┬──────────────┬─────────┘
                               │              │              │ after-commit
                               ▼              ▼              ▼
                         PostgreSQL         Redis          Kafka
                        (source of      (cache, locks,   (event fan-out)
                         truth for       rate limits,       │
                         money)          login attempts)    ▼
                                              ┌─────────────────────────────┐
                                              │ Consumer groups (parallel): │
                                              │  notification-service       │
                                              │  email-service              │
                                              │  audit-service              │
                                              │  analytics-service          │
                                              │  → failures go to *.DLT     │
                                              └─────────────────────────────┘

 Prometheus scrapes /actuator/prometheus → Grafana dashboards
```

**The one-sentence pitch:** synchronous path does only what must be atomic (move money in Postgres); everything that can be eventual (emails, audit, analytics) is pushed through Kafka; Redis absorbs read traffic and cross-instance coordination.

### Request flow for a transfer

1. `RateLimitFilter` — Redis fixed-window counter; 429 if over quota.
2. `JwtAuthenticationFilter` — verifies the signed access token; no DB hit.
3. `TransactionController` — validates the DTO, requires `Idempotency-Key`.
4. `TransferService.transfer()` — one DB transaction: idempotency check, lock both wallets `FOR UPDATE` in deterministic order, debit/credit, write transaction row + two ledger rows.
5. On commit, `DomainEventPublisher` sends `TransferCompletedEvent` to Kafka.
6. Four independent consumer groups process it: push/SMS notification, email, audit log, analytics. A failing consumer retries with exponential backoff, then the message lands in `wallet.transfer.completed.DLT`.

---

## 2. Layered Architecture (Phase 1 concepts)

```
Controller  →  Service  →  Repository  →  Database
   DTOs         domain        JPA           SQL
```

| Layer | Responsibility | Never does |
|---|---|---|
| Controller | HTTP concerns: routing, status codes, header extraction, `@Valid` | business rules, DB access |
| Service | business rules, transactions (`@Transactional`), orchestration | HTTP types, building responses |
| Repository | data access via Spring Data JPA | business logic |
| Entity | persistence mapping + small domain behaviour (`Wallet.debit()`) | leaking to API responses |

**Why DTOs instead of returning entities?** (a) security — entities carry `passwordHash`, `version`; (b) stability — the API contract survives schema refactors; (c) no lazy-loading serialization surprises. See `AuthDtos`, `WalletDtos`, `TransactionDtos` (Java records: immutable, concise, `@Valid`-friendly).

**Response wrapper** (`ApiResponse<T>`): every endpoint returns `{success, data, error{code,message}, timestamp}`. Clients switch on the stable machine code (`WALLET_002`), never on English text.

**Exception handling**: services throw `BusinessException(ErrorCode)`; the single `GlobalExceptionHandler` maps it to HTTP. It also translates infrastructure races: `DataIntegrityViolationException` (unique-key race) → 409, `OptimisticLockingFailureException` → 409 "please retry". Unknown exceptions log the stack trace but return a generic message — internals never leak to clients.

**Package-by-feature** (`auth/`, `wallet/`, `payment/`…) rather than package-by-layer (`controllers/`, `services/`…): everything about a feature sits together, and each package is a candidate microservice boundary later.

---

## 3. Authentication (Phase 2)

### Files
`SecurityConfig`, `JwtService`, `JwtAuthenticationFilter`, `AuthService`, `RefreshToken`, `VerificationToken`, `TokenHasher`, `LoginAttemptService`

### Design

- **Access token = JWT**, 15 min, HS256, self-contained (userId + roles). Request authentication costs zero DB/Redis lookups — that is the entire reason to use JWT over sessions.
- **Refresh token = opaque random 256-bit string**, 14 days, stored **hashed (SHA-256)** in Postgres. Because it's server-side state, it is revocable.
- **Rotation with reuse detection**: every `/refresh` revokes the old token and issues a new one. If a *revoked* token is presented again, someone replayed a stolen token → all sessions for that user are revoked (OAuth2 BCP recommendation). See `AuthService.refresh()`.
- **BCrypt cost 12** for passwords: adaptive, per-password salt, deliberately slow (~250 ms) so a leaked table can't be brute-forced. SHA-256 is used for refresh tokens instead because they're already high-entropy — no need for slow hashing.
- **Login attempt limiting** in Redis (5 fails / 15 min per email): works across app instances, auto-expires, no cleanup job.
- **Enumeration resistance**: login returns the same error for wrong-email and wrong-password; forgot-password always answers 200.
- Email verification & password reset use one `verification_tokens` table with a `type` column; reset revokes all refresh tokens.

### Interview Q&A

**JWT vs Session?** A session is a random ID pointing at server-side state — every request needs a store lookup, but revocation is instant (delete the row). A JWT carries its claims and signature — zero lookup, horizontally scalable for free, but *cannot be revoked* before expiry. This project takes the standard hybrid: short-lived JWT (blast radius = 15 min) + revocable server-side refresh token.

**Why a refresh token at all?** It decouples two conflicting requirements: access tokens should be short (limit stolen-token damage) but users shouldn't log in every 15 minutes. The refresh token is long-lived *and* revocable because it lives in the DB.

**How does a JWT expire?** The `exp` claim is inside the signed payload. Verification checks signature *and* expiry — no server clock-state needed. It cannot be extended; you issue a new token.

**How does token revocation work here?** Three mechanisms: (1) refresh tokens are rows — set `revoked = true`; (2) rotation-reuse detection kills the whole session family; (3) the access token is *not* revoked — we accept a ≤15-min window. If instant access-token revocation were required, you'd add a Redis denylist of JTIs checked per request — but note that partially reintroduces the session lookup JWT was meant to remove.

**Why HS256 not RS256?** One service signs and verifies — symmetric is simpler and faster. The moment other services need to verify tokens, switch to RS256 so only the auth service holds the private key.

---

## 4. PostgreSQL & Data Model (Phase 3)

### Why PostgreSQL?
Money movement demands ACID transactions, row-level locking, `CHECK` constraints, and strong consistency. A document store's eventual consistency is disqualifying for balances. Postgres specifically: best-in-class MVCC, transactional DDL, mature ecosystem.

### Schema decisions (see `V1__init_schema.sql`)

- **Flyway migrations, `ddl-auto: validate`**: schema is versioned, reviewable SQL; Hibernate never mutates production schema. `validate` catches entity/schema drift at boot.
- **`NUMERIC(19,4)` + `BigDecimal` for money, never float/double**: binary floating point cannot represent 0.1 exactly; accounting in doubles loses cents.
- **`CHECK (balance >= 0)`**: application code enforces this first, but the constraint is the last line of defence — even a buggy code path cannot commit a negative balance.
- **UUID primary keys** for user-facing entities: non-guessable (no `/wallets/42` enumeration), safe to generate app-side, mergeable across shards later. Trade-off: 16 bytes + random insert locality vs `BIGSERIAL`; acceptable at this scale, and ledger rows (append-heavy, internal) use `BIGSERIAL` instead.
- **Double-entry ledger** (`ledger_entries`): every transfer writes a DEBIT row and a CREDIT row with `balance_after`. Auditable, reconcilable (current balance must equal the ledger's last `balance_after`), and gives balance history for free.
- **Unique constraints as concurrency tools**: `transactions.idempotency_key` and `payment_orders.idempotency_key` — the DB is the final referee against duplicates, not application code.
- **Indexes**: composite `(wallet_id, created_at DESC)` on transactions/ledger match the "recent activity for wallet X" query exactly. Partial index on unrevoked refresh tokens. Rule stated in the migration: index what you filter/join on, verify with `EXPLAIN ANALYZE` — each index taxes every write.

### Isolation levels & deadlocks

- Runs at Postgres default **READ COMMITTED**. Correctness for transfers doesn't come from a higher isolation level but from explicit `SELECT ... FOR UPDATE` — cheaper and more targeted than SERIALIZABLE, which would force retry loops on every serialization failure.
- **Deadlock avoidance**: transfers lock two rows; two opposite transfers A→B and B→A could deadlock. Prevented by always locking in global deterministic order (by wallet UUID) — no circular wait possible (see `TransferService`).
- **Connection pool (HikariCP)**: `maximum-pool-size: 20`, `connection-timeout: 3s` — fail fast rather than queueing forever; `open-in-view: false` so requests don't hold connections during serialization.

### Interview Q&A

**Why not SERIALIZABLE everywhere?** It makes anomalies impossible but at the cost of aborts/retries under contention. We need serialization only on the two wallet rows involved — row locks give exactly that.

**How do you find a slow query?** `EXPLAIN (ANALYZE, BUFFERS)`; look for seq scans on large tables, mis-estimated rows, sorts spilling to disk. Add the index that matches the predicate + order, re-measure.

**Normalization here?** 3NF for mutable state (users, wallets); the ledger is deliberately append-only and denormalizes `balance_after` — a snapshot, not a violation.

---

## 5. Wallet & Transfers — the Core (Phases 4 & 8)

### The five guarantees of `TransferService.transfer()`

| Guarantee | Mechanism |
|---|---|
| Atomic | one `@Transactional` method — debit, credit, txn row, 2 ledger rows commit or roll back together |
| Balance never negative | check in `Wallet.debit()` under lock + DB `CHECK` constraint |
| No double debit | `SELECT ... FOR UPDATE` on both wallets — concurrent transfers on the same wallet serialize in the DB |
| No deadlock | locks acquired in deterministic UUID order |
| No duplicate transaction | unique `idempotency_key`; replays return the original result |

### Pessimistic vs optimistic — both used, deliberately

- **Transfers → pessimistic** (`WalletRepository.findByIdForUpdate`): a hot wallet (merchant) would make optimistic retries thrash; blocking on a row lock is cheaper than repeated retry cycles. Trade-off: locks held for the transaction's duration reduce throughput — kept short.
- **Payment top-ups → optimistic** (`@Version` on `Wallet`, retry loop in `PaymentProcessor.settleWithOptimisticRetry`): contention on a single user's top-ups is rare, so the no-lock happy path wins. Hibernate appends `WHERE version = ?` to the UPDATE; 0 rows updated → `OptimisticLockingFailureException` → reload and retry (max 3).

**"Two users transfer simultaneously — walk me through it."** Both requests reach `transfer()`. Both try to lock the same source wallet row; Postgres grants one, the second *blocks*. T1 debits 80 of 100, commits, releases. T2 unblocks, reads the *committed* balance 20, and its debit of 50 fails with `INSUFFICIENT_BALANCE`. No lost update, no double spend. Without `FOR UPDATE`, both would read 100 and both would succeed — the classic race.

**Why is the balance check in the entity (`Wallet.debit()`)?** Domain rules live with domain data (a slice of DDD): impossible to forget the check on some new code path, and trivially unit-testable.

**Failed transfers:** validation failures throw before any write, so the transaction rolls back completely — there is never a half-transfer. (A FAILED row for analytics would require a separate `REQUIRES_NEW` transaction — a known extension.)

---

## 6. Redis (Phase 5)

Four independent uses, one deliberately per pattern:

1. **Cache-aside** (`@Cacheable`/`@CacheEvict`, `RedisConfig`): wallet reads and user profiles. Writers evict; TTL (1 min wallets, 30 min users) bounds staleness if an evict is ever missed. Crucially: *money decisions never read the cache* — `TransferService` reads wallets `FOR UPDATE` from Postgres; the cache serves display reads only.
2. **Distributed lock** (`RedisLockService`): `SET key token NX PX ttl`; unlock is a Lua compare-and-delete so an expired holder can't delete someone else's lock. Guards payment-order processing across instances. Honest limitation for interviews: a single-node Redis lock can double-grant during failover; strict correctness → Redlock debate / ZooKeeper / or lean on DB constraints (which we do — the lock is an optimization, uniqueness is the guarantee).
3. **Rate limiting** (`RateLimitFilter`): fixed-window `INCR` + `EXPIRE`, per-IP, stricter on `/auth/*`. Shared across instances (an in-memory limiter multiplies the limit by instance count). **Fails open** on Redis outage — availability over strictness for this concern. Known weakness: boundary bursts (2× limit straddling a window edge); fixes: sliding window log (sorted sets) or token bucket in Lua.
4. **Login attempt counters** (`LoginAttemptService`): counter with TTL — state that expires by itself is exactly what Redis is for.

### Interview Q&A

**Cache-aside vs write-through vs write-back?** *Cache-aside*: app reads cache → miss → DB → populate; writes go to DB + evict. Simple, cache failure is non-fatal; cost: first-read miss, brief staleness. *Write-through*: writes go through the cache to the DB synchronously — reads always warm, writes slower. *Write-back*: write to cache, flush later — fastest writes, **can lose committed data** on crash; unacceptable for balances.

**Cache invalidation strategy?** Evict-on-write + short TTL as backstop, and design so the cache is never authoritative for money.

**Stampede on a hot key?** TTL expiry → hundreds of concurrent DB reads. Mitigations: jittered TTLs, single-flight locking, or serving stale while refreshing.

---

## 7. Kafka & Event-Driven Side Effects (Phases 6 & 9)

### Why Kafka here?

A transfer's side effects (push, SMS, email, audit, analytics) are not part of its atomicity. Inline, they would add hundreds of ms and — worse — couple money movement to an email provider's uptime. With Kafka: transfer commits in milliseconds; each side effect is an independent consumer group with its own pace, offsets, and failure handling. Adding a fraud-detection consumer tomorrow = new group, zero producer changes.

### Design decisions

- **Publish only AFTER commit** (`DomainEventPublisher`, `@TransactionalEventListener(AFTER_COMMIT)`): otherwise a rolled-back transfer could trigger a "money received" email. The remaining gap — commit succeeds, process dies before publishing — is solved by the **transactional outbox pattern** (write the event to an `outbox` table in the same transaction; a relay publishes it). Named and understood; omitted for scope.
- **Partition key = wallet id**: Kafka orders messages only *within* a partition; keying by wallet keeps one wallet's events in order while allowing 3-way parallelism.
- **Consumer groups**: `notification-service`, `email-service`, `audit-service`, `analytics-service` — each group gets **every** event (fan-out); instances *within* a group split partitions (scale-out). This is the mechanism to know cold.
- **Retries + DLQ** (`KafkaConfig`): exponential backoff (1s/2s/4s), then `DeadLetterPublishingRecoverer` moves the poison message to `<topic>.DLT` so it can't block the partition. DLT is inspected/replayed manually.
- **Delivery semantics**: producer `acks=all` + idempotence; consumers commit offsets after processing → **at-least-once** end-to-end. Duplicates are possible by design; consumers are idempotent-friendly (everything keyed by `transactionId`). "Exactly-once" in practice = at-least-once + idempotent consumers.

### Interview Q&A

**Partition vs consumer-group parallelism?** Partitions are the unit of parallelism *within* a group (max useful consumers per group = partition count). Different groups are independent fan-out subscribers.

**What if a consumer crashes?** Uncommitted offsets → another instance in the group is assigned the partition and reprocesses from the last commit. Hence at-least-once, hence idempotent consumers.

**Kafka vs RabbitMQ?** Kafka = replayable partitioned log, consumer-side offsets, multiple independent subscriber groups, high throughput. Rabbit = smart-broker queueing, per-message routing/acks, lower latency for task queues. Fan-out of an event stream to N services with replay → Kafka.

---

## 8. Mock Payment Gateway (Phase 7)

`PaymentGatewayService` (accept + dedupe) → `PaymentProcessor` (async worker) → `PaymentSettlementService` (transactional state changes).

```
CREATED ──► PROCESSING ──► SUCCESS (credit wallet + event)
                │  ▲
                │  └── transient error → retry ×3, exponential backoff
                ├────► FAILED (declined / retries exhausted)
                └────► FAILED (reconciliation job: stuck > 30 s)
```

- **Asynchronous by design**: `POST /topup` returns **202 Accepted** immediately; the client polls. This mirrors real PSP integrations (and in production the poll is replaced/augmented by a signed webhook).
- **Idempotency**: same `Idempotency-Key` → same order returned, never a second charge. Backed by a unique constraint, so even two racing first-requests can't both insert.
- **Each state change is its own transaction** (`PaymentSettlementService`): a crash between steps leaves a consistent, reconcilable state — never a half-applied one. Settlement itself is idempotent (`SUCCESS` check) and its wallet credit uses the derived key `payment-{orderId}`, so it can't double-credit either.
- **Timeout handling**: a `@Scheduled` reconciliation job fails orders stuck in `PROCESSING` — the answer to "what if the worker dies mid-payment?"
- **Deterministic PSP simulation** (`.13` declines, `.99` transient) makes retry behaviour demonstrable and testable without mocking randomness.

**Why states at all — why not credit synchronously?** Real charges take seconds and fail in ambiguous ways (timeout ≠ failure!). The state machine makes "we don't know yet" a first-class, queryable state instead of a hung HTTP request.

---

## 9. Notifications (Phase 9)

`TransferEventConsumers` persists in-app notifications (both parties), sends mock email/SMS (log-based, swappable interface), writes audit rows. Retries and DLQ come from the shared Kafka error handler — a notification bug can never affect money movement, only its own topic lag.

## 10. Observability & Docker (Phase 10)

- **Actuator + Micrometer → `/actuator/prometheus`**; Prometheus scrapes every 15 s; Grafana pre-provisioned with the datasource. Free metrics: HTTP latency percentiles, Hikari pool saturation (the classic pre-outage signal), JVM memory/GC, Kafka consumer metrics.
- **Docker Compose** runs Postgres, Redis, Kafka (KRaft — no ZooKeeper), the app, Prometheus, Grafana, with healthchecks ordering startup.
- **Multi-stage Dockerfile**: Maven build stage → slim JRE runtime (smaller image, no JDK/source in production, better layer caching).
- Config via **environment variables** (12-factor): same image runs locally and in compose.

---

## 11. System Design: Scaling the Story (Phase 11)

**100 users** — this exact compose file. Bottleneck: nothing.

**10k users** — 2–3 stateless app instances behind a load balancer (JWT means zero session affinity); Postgres read replica for history/reporting queries; Redis already absorbs hot reads. Bottleneck to watch: connection pool exhaustion → PgBouncer.

**1M users** — split by the package boundaries already in the code: auth, wallet/ledger, payments, notifications become services (auth switches JWT to RS256; others verify with the public key). Kafka partitions 3 → 50+, keep wallet-id keying. Postgres: partition `transactions`/`ledger_entries` by month (hot vs cold), archive cold partitions to object storage. Adopt the transactional outbox for publish reliability. Bottleneck: single-writer Postgres for wallet updates.

**100M users** — shard wallets across Postgres clusters by `wallet_id` hash. The hard problem appears: **cross-shard transfers can no longer use one ACID transaction.** Answer: saga — debit on shard A with a `PENDING` ledger hold, credit on shard B, confirm; compensate (release the hold) on failure. Idempotency keys and the double-entry ledger — already in this codebase — are exactly what makes sagas auditable and safe. Add: multi-region active-passive, CDC (Debezium) off the ledger for analytics, hot-wallet special-casing (sub-ledgers/sharded counters) for celebrity-merchant rows.

**The "why X" drill, one line each:**
- *Why REST?* Uniform, cacheable, tooling-rich; the fan-out that needs async uses events — right tool per interaction.
- *Why not microservices now?* A modular monolith deploys atomically and refactors cheaply; the package structure keeps the future seams. Distribution before necessity buys latency and operational cost with no benefit at this scale.
- *Why event-driven for side effects only?* Money needs strong consistency (sync, ACID); notifications tolerate eventual consistency (async). Consistency requirements, not fashion, chose the styles.
- *Why JWT?* Stateless verification = free horizontal scaling of every service that only needs identity.
- *Why optimistic locking (where used)?* No lock held on the happy path; correct under retry; ideal for low contention. Pessimistic where contention is expected.
- *Why Docker?* Identical env from laptop to prod; compose encodes the whole topology as code.

---

## 12. Honest Limitations (say these before the interviewer does)

1. **No transactional outbox** — a crash between DB commit and Kafka publish loses an event. Fix known: outbox table + relay (or Debezium CDC).
2. **Access tokens are irrevocable for ≤15 min** — accepted trade-off; a JTI denylist in Redis would close it at the cost of a per-request lookup.
3. **Single-node Redis lock** can double-grant on failover — it's an optimization here; DB unique constraints hold correctness.
4. **Fixed-window rate limiting** allows edge bursts — sliding window/token bucket are drop-in improvements.
5. **No cross-currency transfers, no reversals/chargebacks** — reversals would be compensating ledger entries (never UPDATE a ledger row), which the REVERSED status anticipates.
6. **Test coverage is thin** — the concurrency claims deserve a Testcontainers suite that hammers one wallet from 50 threads and asserts ledger-balance reconciliation.

Knowing *exactly why* each limitation is acceptable at this scale — and its named fix — is worth more in an interview than silently having none.
