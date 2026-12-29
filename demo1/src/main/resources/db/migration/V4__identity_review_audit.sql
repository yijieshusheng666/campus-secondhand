ALTER TABLE users ADD COLUMN verification_reviewed_at DATETIME(6) NULL;
CREATE TABLE identity_verification_audit (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL, reviewer_id BIGINT NOT NULL,
  approved BOOLEAN NOT NULL, evidence_reference VARCHAR(200) NOT NULL, reviewed_at DATETIME(6) NOT NULL,
  INDEX idx_identity_verification_user(user_id,id),
  CONSTRAINT fk_identity_user FOREIGN KEY(user_id) REFERENCES users(id),
  CONSTRAINT fk_identity_reviewer FOREIGN KEY(reviewer_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
