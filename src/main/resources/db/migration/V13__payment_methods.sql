-- noinspection SqlNoDataSourceInspection, SqlResolveInspection
-- language=PostgreSQL
SET search_path = expense_tracker, public;
SET LOCAL lock_timeout = '5s';

CREATE TABLE payment_methods
(
    id         UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    user_id    UUID        NOT NULL REFERENCES users (id),
    name       TEXT        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 40),
    kind       TEXT        NOT NULL CHECK (kind IN ('CASH', 'CARD', 'BANK_TRANSFER', 'WALLET', 'OTHER')),
    sort_order BIGINT      NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ NULL,
    version    BIGINT      NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX ux_payment_methods_user_name_active
    ON payment_methods (user_id, lower(name))
    WHERE deleted_at IS NULL;

ALTER TABLE transactions
    ADD COLUMN payment_method_id UUID NULL REFERENCES payment_methods (id);

CREATE INDEX ix_tx_payment_method
    ON transactions (payment_method_id)
    WHERE payment_method_id IS NOT NULL;
