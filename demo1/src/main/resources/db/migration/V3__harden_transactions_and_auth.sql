-- V2 preflight must pass before this non-destructive, versioned migration.
UPDATE users SET role='user' WHERE role IS NULL OR role NOT IN ('user','admin');
UPDATE users SET verified=0, verified_at=NULL;
UPDATE goods SET status='待审核' WHERE status IS NULL;
UPDATE goods g JOIN orders o ON o.goods_id=g.id AND o.status='待付款'
SET g.status='已预订' WHERE g.status='已售';
UPDATE orders SET escrow_status=CASE
  WHEN status='已完成' THEN '已放款' WHEN status='已退款' THEN '已退回'
  WHEN status IN ('待付款','已取消') THEN '未付款' ELSE '平台托管' END
WHERE escrow_status IS NULL;
ALTER TABLE users
  MODIFY username VARCHAR(100) NOT NULL,
  MODIFY stuid VARCHAR(50) NOT NULL,
  MODIFY password VARCHAR(255) NOT NULL,
  MODIFY role VARCHAR(20) NOT NULL DEFAULT 'user',
  MODIFY verified TINYINT(1) NOT NULL DEFAULT 0,
  ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN verification_status VARCHAR(20) NOT NULL DEFAULT 'NONE',
  ADD COLUMN verification_submitted_at DATETIME(6) NULL,
  ADD COLUMN verification_reviewed_by BIGINT NULL,
  ADD COLUMN verification_evidence VARCHAR(200) NULL,
  ADD CONSTRAINT fk_user_verification_reviewer FOREIGN KEY(verification_reviewed_by) REFERENCES users(id) ON DELETE RESTRICT,
  ADD CONSTRAINT chk_user_verification_state CHECK(verification_status IN ('NONE','PENDING','APPROVED','REJECTED')),
  ADD INDEX idx_users_verification(verification_status,id);
UPDATE users SET verification_status='PENDING', verification_submitted_at=NOW(6) WHERE real_name IS NOT NULL AND LENGTH(TRIM(real_name))>0;
UPDATE users SET must_change_password=TRUE WHERE stuid IN ('admin','test');
CREATE TABLE auth_sessions (
  jti VARCHAR(36) NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  expires_at DATETIME(6) NOT NULL,
  INDEX idx_auth_session_user(user_id), INDEX idx_auth_session_expiry(expires_at),
  CONSTRAINT fk_auth_session_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
ALTER TABLE goods
  MODIFY title VARCHAR(255) NOT NULL, MODIFY category VARCHAR(100) NOT NULL,
  MODIFY price DECIMAL(38,2) NOT NULL, MODIFY description VARCHAR(1000) NOT NULL,
  MODIFY user_id BIGINT NOT NULL, MODIFY status VARCHAR(20) NOT NULL DEFAULT '待审核',
  MODIFY created_at DATETIME(6) NOT NULL,
  ADD CONSTRAINT fk_goods_user FOREIGN KEY(user_id) REFERENCES users(id),
  ADD CONSTRAINT chk_goods_price CHECK(price>=0),
  ADD CONSTRAINT chk_goods_status CHECK(status IN ('待审核','在售','已下架','已预订','已售','未通过')),
  ADD INDEX idx_goods_status_category_id(status,category,id),
  ADD INDEX idx_goods_title(title), ADD INDEX idx_goods_course(course_code),
  ADD FULLTEXT INDEX ft_goods_text(title,description) WITH PARSER ngram;
ALTER TABLE goods_images
  MODIFY goods_id BIGINT NOT NULL, MODIFY image_url VARCHAR(500) NOT NULL,
  ADD CONSTRAINT fk_goods_image_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
  ADD INDEX idx_goods_image_url(image_url(191));
ALTER TABLE orders
  MODIFY goods_id BIGINT NOT NULL, MODIFY goods_title VARCHAR(255) NOT NULL,
  MODIFY goods_price DECIMAL(38,2) NOT NULL,
  MODIFY buyer_id BIGINT NOT NULL, MODIFY seller_id BIGINT NOT NULL,
  MODIFY receiver VARCHAR(512) NULL, MODIFY phone VARCHAR(256) NULL, MODIFY address VARCHAR(2048) NULL,
  MODIFY status VARCHAR(20) NOT NULL, MODIFY escrow_status VARCHAR(20) NOT NULL,
  MODIFY created_at DATETIME(6) NOT NULL,
  ADD COLUMN active_goods_id BIGINT GENERATED ALWAYS AS
    (CASE WHEN status NOT IN ('已退款','已取消') THEN goods_id ELSE NULL END) STORED,
  ADD UNIQUE INDEX uk_order_active_goods(active_goods_id),
  ADD INDEX idx_orders_goods(goods_id), ADD INDEX idx_orders_expiry(status,created_at,id),
  ADD INDEX idx_orders_buyer_date(buyer_id,created_at,id),
  ADD INDEX idx_orders_seller_date(seller_id,created_at,id),
  ADD CONSTRAINT fk_order_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
  ADD CONSTRAINT fk_order_buyer FOREIGN KEY(buyer_id) REFERENCES users(id),
  ADD CONSTRAINT fk_order_seller FOREIGN KEY(seller_id) REFERENCES users(id),
  ADD CONSTRAINT chk_order_parties CHECK(buyer_id<>seller_id),
  ADD CONSTRAINT chk_order_price CHECK(goods_price>=0),
  ADD CONSTRAINT chk_order_status CHECK(status IN ('待付款','待发货','已发货','已完成','退款中','已退款','已取消','仲裁中'));
ALTER TABLE messages
  MODIFY goods_id BIGINT NOT NULL, MODIFY from_user_id BIGINT NOT NULL, MODIFY to_user_id BIGINT NOT NULL,
  MODIFY content VARCHAR(1000) NOT NULL, MODIFY created_at DATETIME(6) NOT NULL,
  ADD CONSTRAINT fk_message_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
  ADD CONSTRAINT fk_message_from FOREIGN KEY(from_user_id) REFERENCES users(id),
  ADD CONSTRAINT fk_message_to FOREIGN KEY(to_user_id) REFERENCES users(id),
  ADD INDEX idx_message_conversation_from(from_user_id, goods_id, to_user_id,id),
  ADD INDEX idx_message_conversation_to(to_user_id, goods_id, from_user_id,id),
  ADD CONSTRAINT chk_message_parties CHECK(from_user_id<>to_user_id);
ALTER TABLE reviews
  MODIFY order_id BIGINT NOT NULL, MODIFY goods_id BIGINT NOT NULL,
  MODIFY reviewer_id BIGINT NOT NULL, MODIFY reviewee_id BIGINT NOT NULL,
  MODIFY role VARCHAR(20) NOT NULL, MODIFY score INT NOT NULL,
  MODIFY created_at DATETIME(6) NOT NULL,
  ADD UNIQUE INDEX uk_review_order_reviewer(order_id,reviewer_id),
  ADD INDEX idx_review_reviewer_date(reviewer_id,created_at,id),
  ADD INDEX idx_review_reviewee_date(reviewee_id,created_at,id),
  ADD CONSTRAINT fk_review_order FOREIGN KEY(order_id) REFERENCES orders(id),
  ADD CONSTRAINT fk_review_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
  ADD CONSTRAINT fk_review_reviewer FOREIGN KEY(reviewer_id) REFERENCES users(id),
  ADD CONSTRAINT fk_review_reviewee FOREIGN KEY(reviewee_id) REFERENCES users(id),
  ADD CONSTRAINT chk_review_score CHECK(score BETWEEN 1 AND 5),
  ADD CONSTRAINT chk_review_parties CHECK(reviewer_id<>reviewee_id);
ALTER TABLE disputes
  MODIFY order_id BIGINT NOT NULL, MODIFY goods_id BIGINT NOT NULL,
  MODIFY initiator_id BIGINT NOT NULL, MODIFY respondent_id BIGINT NOT NULL,
  MODIFY reason VARCHAR(100) NOT NULL, MODIFY status VARCHAR(20) NOT NULL,
  MODIFY created_at DATETIME(6) NOT NULL,
  ADD COLUMN pending_order_id BIGINT GENERATED ALWAYS AS
    (CASE WHEN status='待处理' THEN order_id ELSE NULL END) STORED,
  ADD UNIQUE INDEX uk_dispute_pending_order(pending_order_id),
  ADD INDEX idx_dispute_initiator(initiator_id,created_at,id),
  ADD INDEX idx_dispute_respondent(respondent_id,created_at,id),
  ADD CONSTRAINT fk_dispute_order FOREIGN KEY(order_id) REFERENCES orders(id),
  ADD CONSTRAINT fk_dispute_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
  ADD CONSTRAINT fk_dispute_initiator FOREIGN KEY(initiator_id) REFERENCES users(id),
  ADD CONSTRAINT fk_dispute_respondent FOREIGN KEY(respondent_id) REFERENCES users(id),
  ADD CONSTRAINT fk_dispute_handler FOREIGN KEY(handler_id) REFERENCES users(id),
  ADD CONSTRAINT chk_dispute_parties CHECK(initiator_id<>respondent_id),
  ADD CONSTRAINT chk_dispute_status CHECK(status IN ('待处理','已处理'));
ALTER TABLE wanted
  MODIFY user_id BIGINT NOT NULL, MODIFY title VARCHAR(255) NOT NULL,
  MODIFY status VARCHAR(20) NOT NULL, MODIFY created_at DATETIME(6) NOT NULL,
  ADD CONSTRAINT fk_wanted_user FOREIGN KEY(user_id) REFERENCES users(id),
  ADD INDEX idx_wanted_status_category(status,category,id);
ALTER TABLE goods_audit_logs
  ADD CONSTRAINT fk_goods_audit_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
  ADD CONSTRAINT fk_goods_audit_admin FOREIGN KEY(admin_id) REFERENCES users(id);
CREATE TABLE order_state_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL, actor_id BIGINT NULL,
    previous_status VARCHAR(20) NULL, target_status VARCHAR(20) NOT NULL,
    escrow_status VARCHAR(20) NOT NULL, amount DECIMAL(38,2) NOT NULL,
    event_type VARCHAR(30) NOT NULL, reason VARCHAR(200) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    INDEX idx_order_event_order(order_id,id),
    CONSTRAINT fk_order_event_order FOREIGN KEY(order_id) REFERENCES orders(id),
    CONSTRAINT fk_order_event_actor FOREIGN KEY(actor_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
-- Existing records are unverifiable snapshots, never back-fill fabricated payment events.
INSERT INTO order_state_events(order_id,actor_id,previous_status,target_status,escrow_status,amount,event_type,reason,occurred_at)
SELECT id,NULL,NULL,status,escrow_status,goods_price,'LEGACY_SNAPSHOT','迁移历史状态，不能作为真实支付凭证',NOW(6) FROM orders;
CREATE TABLE goods_index_outbox (
    goods_id BIGINT NOT NULL PRIMARY KEY,
    version BIGINT NOT NULL DEFAULT 1,
    attempts INT NOT NULL DEFAULT 0,
    available_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_index_outbox_goods FOREIGN KEY(goods_id) REFERENCES goods(id),
    INDEX idx_outbox_due(available_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
INSERT INTO goods_index_outbox(goods_id,available_at)
SELECT id,NOW(6) FROM goods;
CREATE TABLE dispute_evidence (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    dispute_id BIGINT NOT NULL, author_id BIGINT NOT NULL,
    kind VARCHAR(30) NOT NULL, content VARCHAR(2000) NOT NULL,
    message_id BIGINT NULL, image_name VARCHAR(80) NULL, sha256 CHAR(64) NOT NULL,
    submitted_at DATETIME(6) NOT NULL,
    INDEX idx_dispute_evidence(dispute_id,id),
    CONSTRAINT fk_evidence_dispute FOREIGN KEY(dispute_id) REFERENCES disputes(id),
    CONSTRAINT fk_evidence_author FOREIGN KEY(author_id) REFERENCES users(id),
    CONSTRAINT fk_evidence_message FOREIGN KEY(message_id) REFERENCES messages(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
