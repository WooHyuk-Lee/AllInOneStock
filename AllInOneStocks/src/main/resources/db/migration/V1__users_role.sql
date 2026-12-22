-- Apply to a reviewed BACKUP/CLONE first. This script is repeatable on MySQL 8.
-- It intentionally does not grant ADMIN to any account.
SET @phase01b_role_exists = (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'role'
);
SET @phase01b_add_role = IF(@phase01b_role_exists = 0,
  'ALTER TABLE users ADD COLUMN role ENUM(''USER'',''ADMIN'') NULL',
  'SELECT 1');
PREPARE phase01b_statement FROM @phase01b_add_role;
EXECUTE phase01b_statement;
DEALLOCATE PREPARE phase01b_statement;

UPDATE users SET role = 'USER' WHERE role IS NULL;
ALTER TABLE users MODIFY COLUMN role ENUM('USER','ADMIN') NOT NULL DEFAULT 'USER';

-- Record approved role changes separately from user profile data.
CREATE TABLE IF NOT EXISTS user_role_audit (
  audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  target_user_id BIGINT NOT NULL,
  old_role ENUM('USER','ADMIN') NOT NULL,
  new_role ENUM('USER','ADMIN') NOT NULL,
  approved_by VARCHAR(255) NOT NULL,
  approval_reference VARCHAR(255) NOT NULL,
  changed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX idx_role_audit_target (target_user_id)
);
