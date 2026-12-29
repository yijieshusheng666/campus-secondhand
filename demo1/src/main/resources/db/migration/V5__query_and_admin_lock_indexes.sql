ALTER TABLE users ADD INDEX idx_users_role_enabled_id(role,enabled,id);
ALTER TABLE orders ADD INDEX idx_orders_goods_snapshot_image(goods_image(191));
ALTER TABLE disputes ADD INDEX idx_disputes_ruling_time(status,handled_at,ruling);
ALTER TABLE dispute_evidence ADD INDEX idx_evidence_image(image_name);
