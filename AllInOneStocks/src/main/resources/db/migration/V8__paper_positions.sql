-- Quiesce writers and take a restorable backup before upgrading a populated database.
-- MySQL DDL commits independently. Failed preflight leaves the old ledger untouched.
CREATE TEMPORARY TABLE paper_v8_guard (ok INTEGER NOT NULL CHECK (ok = 1));

-- Verify every legacy fill against the preceding position, including integer cost allocation.
INSERT INTO paper_v8_guard
SELECT CASE WHEN COUNT(*) = 0 THEN 1 ELSE 0 END
FROM (
    SELECT f.*,
        COALESCE(SUM(CASE WHEN side='BUY' THEN quantity ELSE -quantity END) OVER earlier, 0) AS prior_qty,
        COALESCE(SUM(CASE WHEN side='BUY' THEN gross+fee ELSE -disposed_cost END) OVER earlier, 0) AS prior_cost
    FROM paper_fills f
    WINDOW earlier AS (PARTITION BY account_id ORDER BY fill_id ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING)
) ledger
WHERE symbol <> '005930' OR side NOT IN ('BUY','SELL') OR fee < 0
   OR gross <> CAST(price AS DECIMAL(45,0))*quantity
   OR (side='BUY' AND (disposed_cost<>0 OR realized_delta<>0))
   OR (side='SELL' AND (quantity>prior_qty OR gross<=fee OR
       disposed_cost <> ((prior_cost * quantity - MOD(prior_cost * quantity, NULLIF(prior_qty,0))) / NULLIF(prior_qty,0))
       OR realized_delta<>gross-fee-disposed_cost));

INSERT INTO paper_v8_guard
SELECT CASE WHEN COUNT(*)=0 THEN 1 ELSE 0 END
FROM paper_accounts a LEFT JOIN (
    SELECT account_id, SUM(CASE WHEN side='BUY' THEN -gross-fee ELSE gross-fee END) AS cash_delta,
        SUM(CASE WHEN side='BUY' THEN quantity ELSE -quantity END) AS qty,
        SUM(CASE WHEN side='BUY' THEN gross+fee ELSE -disposed_cost END) AS cost,
        SUM(realized_delta) AS pnl
    FROM paper_fills GROUP BY account_id
) f ON f.account_id=a.account_id
WHERE a.cash<>50000000+COALESCE(f.cash_delta,0) OR a.shares<>COALESCE(f.qty,0)
   OR a.cost_basis<>COALESCE(f.cost,0) OR a.realized<>COALESCE(f.pnl,0);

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

-- A retry may see committed DDL or a complete backfill. Never overwrite a mismatching row.
INSERT INTO paper_v8_guard
SELECT CASE WHEN COUNT(*)=0 THEN 1 ELSE 0 END
FROM paper_positions p LEFT JOIN paper_accounts a ON a.account_id=p.account_id
WHERE a.account_id IS NULL OR p.symbol<>'005930' OR p.shares<>a.shares
   OR p.cost_basis<>a.cost_basis OR p.realized<>a.realized;

INSERT INTO paper_positions(account_id,symbol,shares,cost_basis,realized)
SELECT a.account_id,'005930',a.shares,a.cost_basis,a.realized FROM paper_accounts a
WHERE EXISTS (SELECT 1 FROM paper_fills f WHERE f.account_id=a.account_id)
AND NOT EXISTS (SELECT 1 FROM paper_positions p WHERE p.account_id=a.account_id AND p.symbol='005930');

DROP TEMPORARY TABLE paper_v8_guard;
