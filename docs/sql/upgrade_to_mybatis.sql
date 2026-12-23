-- 已有旧库（JPA 版）升级到 MyBatis 版时执行一次。
-- 全新数据库不需要执行：启动时 schema.sql 会直接创建全部 10 张表。

ALTER TABLE users ADD COLUMN enabled TINYINT(1) NOT NULL DEFAULT 1 AFTER avatar;
ALTER TABLE goods ADD COLUMN reject_reason VARCHAR(255) NULL AFTER course_code;

-- 新表 categories / goods_audit_logs 由后端启动时执行的 schema.sql 自动创建。
-- 默认分类（电子产品 / 图书教材 / 生活用品 / 运动户外 / 二手家具 / 美妆护肤）
-- 由 DataInitializer 在 categories 表为空时写入。
