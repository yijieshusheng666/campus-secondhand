-- Historical V1 baseline only. Do not use this file as an upgrade script; Flyway db/migration is authoritative.
-- 校园二手交易平台数据库结构（MyBatis 版）
-- 仅供历史结构参考，当前使用 Flyway 进行版本迁移。
-- 共 10 张业务表：users / goods / goods_images / categories / orders / messages /
--                reviews / disputes / wanted / goods_audit_logs

CREATE TABLE IF NOT EXISTS users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    username VARCHAR(100) DEFAULT NULL,
    stuid VARCHAR(50) DEFAULT NULL,
    password VARCHAR(255) DEFAULT NULL,
    real_name VARCHAR(100) DEFAULT NULL,
    verified TINYINT(1) DEFAULT NULL,
    verified_at DATETIME(6) DEFAULT NULL,
    role VARCHAR(20) DEFAULT 'user',
    avatar VARCHAR(100) DEFAULT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 1,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_stuid (stuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS categories (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(50) NOT NULL,
    emoji VARCHAR(20) DEFAULT NULL,
    sort_order INT DEFAULT 0,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_categories_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS goods (
    id BIGINT NOT NULL AUTO_INCREMENT,
    title VARCHAR(255) DEFAULT NULL,
    category VARCHAR(100) DEFAULT NULL,
    price DECIMAL(38, 2) DEFAULT NULL,
    description VARCHAR(1000) DEFAULT NULL,
    user_id BIGINT DEFAULT NULL,
    status VARCHAR(20) DEFAULT '在售',
    course_code VARCHAR(100) DEFAULT NULL,
    reject_reason VARCHAR(255) DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_goods_user (user_id),
    KEY idx_goods_status (status),
    KEY idx_goods_category (category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS goods_images (
    id BIGINT NOT NULL AUTO_INCREMENT,
    goods_id BIGINT DEFAULT NULL,
    image_url VARCHAR(500) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_goods_images_goods (goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS orders (
    id BIGINT NOT NULL AUTO_INCREMENT,
    goods_id BIGINT DEFAULT NULL,
    goods_title VARCHAR(255) DEFAULT NULL,
    goods_price DECIMAL(38, 2) DEFAULT NULL,
    goods_image VARCHAR(500) DEFAULT NULL,
    buyer_id BIGINT DEFAULT NULL,
    buyer_name VARCHAR(100) DEFAULT NULL,
    seller_id BIGINT DEFAULT NULL,
    receiver VARCHAR(100) DEFAULT NULL,
    phone VARCHAR(50) DEFAULT NULL,
    address VARCHAR(255) DEFAULT NULL,
    status VARCHAR(20) DEFAULT NULL,
    escrow_status VARCHAR(20) DEFAULT NULL,
    paid_at DATETIME(6) DEFAULT NULL,
    settled_at DATETIME(6) DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_orders_buyer (buyer_id),
    KEY idx_orders_seller (seller_id),
    KEY idx_orders_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS messages (
    id BIGINT NOT NULL AUTO_INCREMENT,
    goods_id BIGINT DEFAULT NULL,
    goods_title VARCHAR(255) DEFAULT NULL,
    from_user_id BIGINT DEFAULT NULL,
    to_user_id BIGINT DEFAULT NULL,
    content VARCHAR(1000) DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_messages_goods (goods_id),
    KEY idx_messages_from (from_user_id),
    KEY idx_messages_to (to_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS reviews (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT DEFAULT NULL,
    goods_id BIGINT DEFAULT NULL,
    reviewer_id BIGINT DEFAULT NULL,
    reviewee_id BIGINT DEFAULT NULL,
    role VARCHAR(20) DEFAULT NULL,
    score INT DEFAULT NULL,
    content VARCHAR(500) DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_reviews_reviewee (reviewee_id),
    KEY idx_reviews_goods (goods_id),
    KEY idx_reviews_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS disputes (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT DEFAULT NULL,
    goods_id BIGINT DEFAULT NULL,
    goods_title VARCHAR(255) DEFAULT NULL,
    initiator_id BIGINT DEFAULT NULL,
    respondent_id BIGINT DEFAULT NULL,
    reason VARCHAR(100) DEFAULT NULL,
    detail VARCHAR(500) DEFAULT NULL,
    status VARCHAR(20) DEFAULT NULL,
    ruling VARCHAR(20) DEFAULT NULL,
    ruling_note VARCHAR(500) DEFAULT NULL,
    handler_id BIGINT DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    handled_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_disputes_order (order_id),
    KEY idx_disputes_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS wanted (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT DEFAULT NULL,
    user_name VARCHAR(100) DEFAULT NULL,
    title VARCHAR(255) DEFAULT NULL,
    category VARCHAR(100) DEFAULT NULL,
    max_price DECIMAL(38, 2) DEFAULT NULL,
    description VARCHAR(500) DEFAULT NULL,
    status VARCHAR(20) DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    closed_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_wanted_user (user_id),
    KEY idx_wanted_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS goods_audit_logs (
    id BIGINT NOT NULL AUTO_INCREMENT,
    goods_id BIGINT NOT NULL,
    admin_id BIGINT DEFAULT NULL,
    action VARCHAR(20) NOT NULL,
    reason VARCHAR(255) DEFAULT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_audit_goods (goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
