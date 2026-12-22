-- Only the reviewed calendar identity and the outcome of each uncached 040 check.
CREATE TABLE paper_schedule_checks (
    check_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(36) NOT NULL UNIQUE,
    environment VARCHAR(16) NOT NULL,
    market VARCHAR(8) NOT NULL,
    trade_day DATE NOT NULL,
    review_id VARCHAR(64) NOT NULL,
    review_epoch BIGINT NOT NULL,
    reviewed_open BOOLEAN NOT NULL,
    started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    outcome VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (outcome IN ('PENDING','CONFLICT','AGREED')),
    observed_at TIMESTAMP(6) NULL,
    resolved_by BIGINT NULL,
    resolved_at TIMESTAMP(6) NULL,
    FOREIGN KEY (resolved_by) REFERENCES paper_schedule_checks(check_id)
);
CREATE INDEX ix_paper_schedule_scope ON paper_schedule_checks(environment,market,trade_day,resolved_by,outcome);
