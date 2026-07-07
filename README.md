# Digital Wallet — Spring Boot Backend

A production-style digital wallet: JWT auth with refresh-token rotation, atomic wallet transfers with double-entry ledger, Redis caching/rate-limiting/distributed locks, Kafka event fan-out with DLQ, a mock payment gateway with idempotency and retries, and full observability via Prometheus + Grafana.

See **[docs/INTERVIEW_GUIDE.md](docs/INTERVIEW_GUIDE.md)** for architecture, every design decision, trade-offs, and interview Q&A.

## Stack

Java 21 · Spring Boot 3.3 · Spring Security (JWT) · Spring Data JPA · PostgreSQL 16 · Flyway · Redis 7 · Kafka (KRaft) · Docker Compose · Prometheus · Grafana

## Run everything

```bash
docker compose up --build
```

| Service    | URL                                       |
|------------|-------------------------------------------|
| API        | http://localhost:8080                      |
| Swagger UI | http://localhost:8080/swagger-ui.html      |
| Prometheus | http://localhost:9090                      |
| Grafana    | http://localhost:3000 (admin/admin)        |

To run the app from your IDE instead: `docker compose up postgres redis kafka` then start `DigitalWalletApplication`.

## Try the flow

```bash
# 1. Sign up (a default INR wallet is created automatically)
curl -X POST localhost:8080/api/v1/auth/signup -H 'Content-Type: application/json' \
  -d '{"email":"a@test.com","password":"password123","fullName":"Alice"}'

# 2. Verify email — the token is printed in the app logs (mock email)
curl -X POST localhost:8080/api/v1/auth/verify-email -H 'Content-Type: application/json' \
  -d '{"token":"<token-from-logs>"}'

# 3. Login → accessToken + refreshToken
curl -X POST localhost:8080/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"a@test.com","password":"password123"}'

# 4. Top up via mock gateway (async — poll the returned order id)
curl -X POST localhost:8080/api/v1/payments/topup \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H 'Content-Type: application/json' -d '{"walletId":"<id>","amount":500}'

# 5. Transfer (repeat the exact same request → same result, no double debit)
curl -X POST localhost:8080/api/v1/wallets/<sourceId>/transactions/transfer \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H 'Content-Type: application/json' \
  -d '{"targetWalletId":"<id>","amount":100,"description":"lunch"}'
```

Mock PSP behaviour: amounts ending `.13` are declined; `.99` fails transiently and succeeds on the last retry; anything else succeeds.

## Key endpoints

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/v1/auth/{signup,login,refresh,logout}` | Auth lifecycle |
| POST | `/api/v1/auth/{verify-email,forgot-password,reset-password}` | Account recovery |
| GET  | `/api/v1/users/me` | Current profile |
| GET  | `/api/v1/wallets` / `/{id}` / `/{id}/history` | Wallets + balance history |
| POST | `/api/v1/wallets/{id}/{freeze,unfreeze,close}` | Wallet lifecycle |
| POST | `/api/v1/wallets/{id}/transactions/transfer` | Atomic transfer (needs `Idempotency-Key`) |
| POST | `/api/v1/payments/topup` | Mock gateway top-up (needs `Idempotency-Key`) |
| GET  | `/api/v1/notifications` | Kafka-consumer-generated notifications |
| POST/GET/DELETE | `/api/v1/beneficiaries` | Saved payees |
