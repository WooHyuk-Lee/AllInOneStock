-- Earlier fills retain their original evidence and unclassified policy.
ALTER TABLE paper_fills ADD COLUMN execution_policy VARCHAR(24);
ALTER TABLE paper_fills ADD COLUMN feed_environment VARCHAR(16);
ALTER TABLE paper_fills ADD COLUMN available_quantity BIGINT;
ALTER TABLE paper_fills ADD COLUMN market_phase VARCHAR(16);
ALTER TABLE paper_fills ADD COLUMN vi_state VARCHAR(16);

-- One bootstrap per feed across application restarts. No quote or account data.
CREATE TABLE paper_quote_sessions (
    environment VARCHAR(16) NOT NULL,
    symbol VARCHAR(6) NOT NULL,
    claimed BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY(environment, symbol)
);
INSERT INTO paper_quote_sessions(environment,symbol) VALUES
    ('REAL','005930'),('VIRTUAL','005930'),('SYNTHETIC','005930');
