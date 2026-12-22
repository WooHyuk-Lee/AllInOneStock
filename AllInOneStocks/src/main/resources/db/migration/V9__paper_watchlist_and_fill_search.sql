CREATE TABLE paper_watchlist (
    user_id BIGINT NOT NULL,
    isin CHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    added_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id, isin),
    FOREIGN KEY (user_id) REFERENCES users(user_id),
    FOREIGN KEY (isin) REFERENCES stock_catalog(isin)
) ENGINE=InnoDB;

CREATE INDEX ix_paper_fill_time ON paper_fills (account_id, decided_at DESC, fill_id DESC);
CREATE INDEX ix_paper_fill_symbol_time ON paper_fills (account_id, symbol, decided_at DESC, fill_id DESC);
