CREATE TABLE IF NOT EXISTS paper_positions (
    account_id VARCHAR(36) NOT NULL,
    symbol VARCHAR(6) NOT NULL,
    shares INT NOT NULL CHECK (shares >= 0),
    cost_basis BIGINT NOT NULL CHECK (cost_basis >= 0),
    realized BIGINT NOT NULL,
    PRIMARY KEY (account_id,symbol),
    FOREIGN KEY (account_id) REFERENCES paper_accounts(account_id),
    CHECK (shares > 0 OR cost_basis = 0)
);

CREATE TABLE stock_catalog(code VARCHAR(9) PRIMARY KEY, name VARCHAR(100),market VARCHAR(8),product VARCHAR(16),active BOOLEAN);
CREATE TABLE stock_catalog_state(id INT PRIMARY KEY,revision BIGINT);
INSERT INTO stock_catalog_state VALUES(1,1);
INSERT INTO stock_catalog VALUES('005930','Alpha','KOSPI','COMMON',true),('000660','Beta','KOSPI','COMMON',true);
