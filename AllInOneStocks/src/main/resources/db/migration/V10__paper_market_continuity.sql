-- No backfill: an existing claim does not establish a clean market history.
CREATE TABLE paper_restriction_events (
    environment VARCHAR(16) NOT NULL,
    symbol CHAR(6) NOT NULL,
    revision BIGINT NOT NULL CHECK (revision >= 1),
    restriction_mask INT NOT NULL CHECK (restriction_mask BETWEEN 0 AND 15),
    generation VARCHAR(64) NOT NULL,
    observed_at BIGINT NOT NULL,
    evidence_at BIGINT NOT NULL,
    digest CHAR(64) NOT NULL,
    PRIMARY KEY(environment,symbol,revision)
);

-- Seed only after an operator reviews the account-wide opening balance for this trading day.
-- The same DB/host ledger is required for every process using the dedicated credential.
CREATE TABLE paper_provider_budget (
    trade_day DATE NOT NULL,
    operation VARCHAR(20) NOT NULL,
    approved_limit INT NOT NULL CHECK (approved_limit >= 0),
    used_count INT NOT NULL,
    last_attempt BIGINT NOT NULL,
    CHECK (used_count BETWEEN 0 AND approved_limit),
    PRIMARY KEY(trade_day,operation)
);
