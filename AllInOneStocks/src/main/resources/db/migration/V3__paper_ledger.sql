-- Existing accounts, orders and holdings remain the DEMO ledger.
-- One KRX position (005930) per independently funded PAPER account in this version.
CREATE TABLE paper_accounts (
    account_id VARCHAR(36) PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE,
    cash BIGINT NOT NULL CHECK (cash >= 0),
    shares INT NOT NULL CHECK (shares >= 0),
    cost_basis BIGINT NOT NULL CHECK (cost_basis >= 0),
    realized BIGINT NOT NULL,
    CHECK (shares > 0 OR cost_basis = 0),
    FOREIGN KEY (user_id) REFERENCES users(user_id)
);
CREATE TABLE paper_fills (
    fill_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    account_id VARCHAR(36) NOT NULL,
    request_key VARBINARY(64) NOT NULL,
    symbol VARCHAR(6) NOT NULL,
    side VARCHAR(4) NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    price BIGINT NOT NULL CHECK (price > 0),
    gross BIGINT NOT NULL,
    fee BIGINT NOT NULL,
    disposed_cost BIGINT NOT NULL,
    realized_delta BIGINT NOT NULL,
    price_source VARCHAR(24) NOT NULL,
    generation VARCHAR(64) NOT NULL,
    state_version BIGINT NOT NULL,
    source_time BIGINT NOT NULL,
    received_at BIGINT NOT NULL,
    decided_at BIGINT NOT NULL,
    UNIQUE (account_id, request_key),
    FOREIGN KEY (account_id) REFERENCES paper_accounts(account_id)
);
CREATE INDEX ix_paper_history ON paper_fills(account_id, fill_id);
