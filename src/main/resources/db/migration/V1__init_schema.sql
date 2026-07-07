-- =====================================================================
-- V1: Full schema. Flyway owns DDL; Hibernate runs in validate mode.
-- Money is NUMERIC(19,4) — never float/double (binary rounding errors).
-- =====================================================================

CREATE EXTENSION IF NOT EXISTS "pgcrypto";

-- ---------- Identity ----------
CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email           VARCHAR(255)  NOT NULL,
    password_hash   VARCHAR(100)  NOT NULL,          -- BCrypt, never plaintext
    full_name       VARCHAR(120)  NOT NULL,
    email_verified  BOOLEAN       NOT NULL DEFAULT FALSE,
    enabled         BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_users_email UNIQUE (email)
);

CREATE TABLE roles (
    id    SMALLSERIAL PRIMARY KEY,
    name  VARCHAR(30) NOT NULL UNIQUE                -- ROLE_USER, ROLE_ADMIN
);

INSERT INTO roles (name) VALUES ('ROLE_USER'), ('ROLE_ADMIN');

CREATE TABLE user_roles (
    user_id UUID     NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role_id SMALLINT NOT NULL REFERENCES roles (id),
    PRIMARY KEY (user_id, role_id)
);

-- Refresh tokens are stored HASHED: a DB leak must not leak usable tokens.
CREATE TABLE refresh_tokens (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash  VARCHAR(64) NOT NULL,                -- SHA-256 hex
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked     BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_refresh_token_hash UNIQUE (token_hash)
);

-- One table for email-verification and password-reset tokens.
CREATE TABLE verification_tokens (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    type        VARCHAR(20) NOT NULL,                -- EMAIL_VERIFICATION | PASSWORD_RESET
    expires_at  TIMESTAMPTZ NOT NULL,
    used        BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------- Money ----------
CREATE TABLE wallets (
    id          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID          NOT NULL REFERENCES users (id),
    currency    VARCHAR(3)    NOT NULL DEFAULT 'INR',
    balance     NUMERIC(19,4) NOT NULL DEFAULT 0,
    status      VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE',  -- ACTIVE | FROZEN | CLOSED
    version     BIGINT        NOT NULL DEFAULT 0,         -- optimistic lock (@Version)
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_wallet_user_currency UNIQUE (user_id, currency),
    CONSTRAINT chk_balance_non_negative CHECK (balance >= 0)  -- last line of defence
);

CREATE TABLE transactions (
    id                UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key   VARCHAR(80)   NOT NULL,
    type              VARCHAR(15)   NOT NULL,     -- TRANSFER | DEPOSIT | WITHDRAWAL
    status            VARCHAR(15)   NOT NULL,     -- PENDING | COMPLETED | FAILED | REVERSED
    source_wallet_id  UUID          REFERENCES wallets (id),
    target_wallet_id  UUID          REFERENCES wallets (id),
    amount            NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    currency          VARCHAR(3)    NOT NULL,
    description       VARCHAR(255),
    failure_reason    VARCHAR(255),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- Unique key is what makes retries safe: second insert with same key fails.
    CONSTRAINT uq_txn_idempotency UNIQUE (idempotency_key)
);

-- Double-entry ledger: every movement is two rows (DEBIT + CREDIT).
-- balance_after gives us balance history for free.
CREATE TABLE ledger_entries (
    id             BIGSERIAL     PRIMARY KEY,
    transaction_id UUID          NOT NULL REFERENCES transactions (id),
    wallet_id      UUID          NOT NULL REFERENCES wallets (id),
    direction      VARCHAR(6)    NOT NULL,        -- DEBIT | CREDIT
    amount         NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    balance_after  NUMERIC(19,4) NOT NULL,
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE beneficiaries (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    wallet_id   UUID         NOT NULL REFERENCES wallets (id),
    nickname    VARCHAR(60)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_beneficiary UNIQUE (user_id, wallet_id)
);

-- ---------- Payments (mock gateway) ----------
CREATE TABLE payment_orders (
    id               UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key  VARCHAR(80)   NOT NULL,
    wallet_id        UUID          NOT NULL REFERENCES wallets (id),
    amount           NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    currency         VARCHAR(3)    NOT NULL,
    status           VARCHAR(12)   NOT NULL,      -- CREATED|PROCESSING|SUCCESS|FAILED
    attempts         INT           NOT NULL DEFAULT 0,
    failure_reason   VARCHAR(255),
    processing_since TIMESTAMPTZ,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_payment_idempotency UNIQUE (idempotency_key)
);

-- ---------- Async side effects ----------
CREATE TABLE notifications (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     UUID         NOT NULL REFERENCES users (id),
    channel     VARCHAR(10)  NOT NULL,             -- EMAIL | SMS | PUSH
    subject     VARCHAR(150) NOT NULL,
    body        TEXT         NOT NULL,
    status      VARCHAR(10)  NOT NULL DEFAULT 'SENT',
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE audit_logs (
    id          BIGSERIAL    PRIMARY KEY,
    actor_id    UUID,
    action      VARCHAR(60)  NOT NULL,
    entity_type VARCHAR(40),
    entity_id   VARCHAR(60),
    detail      TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- =====================================================================
-- Indexes. Rule: index what you filter/join on; measure with EXPLAIN.
-- =====================================================================
CREATE INDEX idx_refresh_tokens_user       ON refresh_tokens (user_id) WHERE NOT revoked;
CREATE INDEX idx_verification_tokens_user  ON verification_tokens (user_id);
CREATE INDEX idx_wallets_user              ON wallets (user_id);
CREATE INDEX idx_txn_source_created        ON transactions (source_wallet_id, created_at DESC);
CREATE INDEX idx_txn_target_created        ON transactions (target_wallet_id, created_at DESC);
CREATE INDEX idx_ledger_wallet_created     ON ledger_entries (wallet_id, created_at DESC);
CREATE INDEX idx_payment_status            ON payment_orders (status, processing_since);
CREATE INDEX idx_notifications_user        ON notifications (user_id, created_at DESC);
CREATE INDEX idx_audit_entity              ON audit_logs (entity_type, entity_id);
