-- MIGRATION_KIND: schema（客服动钱金额列扩宽 + 注销哈希形态注释）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 橙项B-3/B-4：cs_money_action.amount_cents
--   INTEGER 与 Java int 全链路，批量发券总额=面额×人数可超 Integer.MAX_VALUE
--   溢出为负数绕过动钱额度；改 BIGINT + Java long 全链路。account_deletion_record
--   标识哈希由无盐 SHA-256 改 HMAC-SHA256(pepper=JWT_SECRET)，列宽 VARCHAR(64)
--   不变、仅更新注释，存量无盐行由服务层双读兼容）
-- LOCK_RISK: low（cs_money_action 为 V625 新小表，INTEGER→BIGINT 元数据级扩宽，
--   既有 CHECK amount_cents>=0 与意图索引自动沿用；注释更新无锁风险）
-- ROLLBACK: 可逆——amount_cents 改回 INTEGER（前提：无超 int 行）+ 注释还原；
--   HMAC 行回滚到旧代码后冷却判定不命中，须待冷却期满或保留双读代码
-- TABLES: cs_money_action, account_deletion_record
-- COMPETITOR_REF: not-applicable（既有台账列类型扩宽与哈希形态加固，无新功能面）
-- NOTES: 编号 V631 = 现有最大 V630 + 1（2026-12-24 落码前复查目录避撞）。
--   金额一律整数分。部署顺序：先跑本迁移再启新版代码（旧代码 int 读 BIGINT 列
--   在值域内兼容；新代码 long 写 INTEGER 列在超限时报错，故迁移须先行）。

ALTER TABLE cs_money_action
    ALTER COLUMN amount_cents TYPE BIGINT;

COMMENT ON COLUMN cs_money_action.amount_cents IS '动钱金额（整数分，BIGINT：批量发券总额可超 int 上限，V631）';

COMMENT ON COLUMN account_deletion_record.identity_hash IS '标识哈希 hex：HMAC-SHA256(pepper=JWT_SECRET, account-deletion:v2:<type>:<标识>)；存量无盐 SHA-256 行冷却判定双读兼容（V631）';
