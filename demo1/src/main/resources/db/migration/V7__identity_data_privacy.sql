-- Expand fields for authenticated ciphertext; no plaintext or historical decision is deleted.
-- Existing rows remain version 0 until the application encrypts them under a locked row.
ALTER TABLE users
  MODIFY real_name VARCHAR(1024) NULL,
  MODIFY verification_evidence VARCHAR(2048) NULL,
  ADD COLUMN identity_data_version TINYINT NOT NULL DEFAULT 0,
  ADD COLUMN identity_redacted_at DATETIME(6) NULL,
  ADD COLUMN disabled_at DATETIME(6) NULL,
  ADD CONSTRAINT chk_users_identity_data_version CHECK(identity_data_version IN (0,1)),
  ADD INDEX idx_users_identity_legacy(identity_data_version,id),
  ADD INDEX idx_users_identity_disabled(enabled,disabled_at,id),
  ADD INDEX idx_users_identity_submission(verification_status,verification_submitted_at,id);
UPDATE users SET identity_data_version=1 WHERE real_name IS NULL AND verification_evidence IS NULL;

ALTER TABLE identity_verification_audit
  MODIFY evidence_reference VARCHAR(2048) NULL,
  ADD COLUMN identity_data_version TINYINT NOT NULL DEFAULT 0,
  ADD COLUMN evidence_redacted_at DATETIME(6) NULL,
  ADD CONSTRAINT chk_identity_audit_data_version CHECK(identity_data_version IN (0,1)),
  ADD INDEX idx_identity_audit_legacy(identity_data_version,id),
  ADD INDEX idx_identity_audit_reviewed(reviewed_at,id);

CREATE TABLE identity_privacy_events (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  actor_id BIGINT NOT NULL,
  action VARCHAR(30) NOT NULL,
  occurred_at DATETIME(6) NOT NULL,
  CONSTRAINT fk_identity_privacy_user FOREIGN KEY(user_id) REFERENCES users(id),
  CONSTRAINT fk_identity_privacy_actor FOREIGN KEY(actor_id) REFERENCES users(id),
  CONSTRAINT chk_identity_privacy_action CHECK(action IN ('REVIEW_DETAIL','HISTORY_READ','SELF_WITHDRAW')),
  INDEX idx_identity_privacy_user(user_id,id),
  INDEX idx_identity_privacy_time(occurred_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
