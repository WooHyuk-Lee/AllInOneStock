CREATE TABLE stock_catalog_state (
  id TINYINT PRIMARY KEY,
  revision BIGINT NOT NULL DEFAULT 0,
  content_hash CHAR(64) CHARACTER SET ascii,
  applied_at DATETIME(6),
  attempted_at DATETIME(6),
  outcome VARCHAR(40) NOT NULL DEFAULT 'EMPTY',
  kospi_count INT NOT NULL DEFAULT 0,
  kosdaq_count INT NOT NULL DEFAULT 0
) ENGINE=InnoDB;
INSERT INTO stock_catalog_state (id) VALUES (1);

CREATE TABLE stock_catalog (
  code VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  isin CHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
  name VARCHAR(100) NOT NULL,
  search_name VARCHAR(120) NOT NULL,
  initials VARCHAR(120) NOT NULL,
  market VARCHAR(8) NOT NULL,
  product VARCHAR(16) NOT NULL,
  raw_group CHAR(2) NOT NULL,
  etp VARCHAR(1) NOT NULL,
  spac CHAR(1) NOT NULL,
  preferred CHAR(1) NOT NULL,
  active BOOLEAN NOT NULL,
  last_seen_revision BIGINT NOT NULL,
  INDEX ix_catalog_name (active,search_name,code),
  INDEX ix_catalog_initial (active,initials,code),
  INDEX ix_catalog_market (active,market,code)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
