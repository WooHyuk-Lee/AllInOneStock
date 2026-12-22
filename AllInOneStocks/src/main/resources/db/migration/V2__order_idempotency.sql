-- Apply once after V0/V1, with application writers stopped and a verified backup.
-- Do not deduplicate historical holdings automatically; preflight and resolve explicitly.
-- SELECT user_id, stock_code, COUNT(*) FROM holdings GROUP BY user_id,stock_code HAVING COUNT(*)>1;
ALTER TABLE orders ADD COLUMN idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD CONSTRAINT uk_order_user_key UNIQUE (user_id, idempotency_key);
ALTER TABLE holdings ADD CONSTRAINT uk_holding_user_stock UNIQUE (user_id, stock_code);
ALTER TABLE accounts ADD CONSTRAINT ck_balance_nonnegative CHECK (balance >= 0);
ALTER TABLE holdings ADD CONSTRAINT ck_quantity_nonnegative CHECK (quantity >= 0);
