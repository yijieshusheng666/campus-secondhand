-- Preserve category names from legacy listings and requests rather than silently deleting them.
ALTER TABLE categories MODIFY name VARCHAR(100) NOT NULL;
UPDATE wanted SET category=NULL WHERE category IS NOT NULL AND (TRIM(category)='' OR category='不限');
INSERT INTO categories(name,emoji,sort_order,created_at)
SELECT old_category.name,'📦',1000,NOW(6)
FROM (SELECT category AS name FROM goods UNION SELECT category AS name FROM wanted WHERE category IS NOT NULL) old_category
LEFT JOIN categories c ON c.name=old_category.name
WHERE c.id IS NULL;
ALTER TABLE goods ADD CONSTRAINT fk_goods_category FOREIGN KEY(category) REFERENCES categories(name) ON UPDATE CASCADE ON DELETE RESTRICT;
ALTER TABLE wanted ADD CONSTRAINT fk_wanted_category FOREIGN KEY(category) REFERENCES categories(name) ON UPDATE CASCADE ON DELETE RESTRICT;

-- Historical refund origin is intentionally NULL (not possible to infer delivery truthfully).
ALTER TABLE orders
  ADD COLUMN refund_origin_status VARCHAR(20) NULL,
  ADD COLUMN dispute_origin_status VARCHAR(20) NULL,
  ADD COLUMN shipping_data_version SMALLINT NOT NULL DEFAULT 0,
  ADD INDEX idx_order_shipping_version(shipping_data_version,id);
