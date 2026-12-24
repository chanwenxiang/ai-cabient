-- MIGRATION_KIND: backfill
-- 种类说明：feature + backfill（第四轮审查 C1/C3/C4 钱与配置路）（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24：危险配置存量值 fail-closed 回落 0；订单行新增临期折扣留痕列）
-- LOCK_RISK: low（cabinet_order_line 加带默认值的列，PG 11+ 仅改元数据；system_config 条件更新至多 3 行）
-- ROLLBACK: 可逆——DROP COLUMN near_expiry_discount_cents；配置回落不可逆（超限值本就是误填/脏数据，
--           回滚后由运营在守卫范围内重新配置，变更全程留痕）
-- COMPETITOR_REF: CB-009,CB-020
-- TABLES: cabinet_order_line (+1 column), system_config (<=3 rows conditional update)
-- NOTES:
--   · C4 临期价为绝对价：折扣额（原价-临期价）×数量落 cabinet_order_line.near_expiry_discount_cents
--     可追溯；临期价夹取 [1, 原价] 且不再叠会员/活动折扣（券可叠），见 MerchantSkuPricingService /
--     SettlementOrderSupport。存量行默认 0（历史折扣无从还原，不回溯伪造）。
--   · C1 危险配置存量守卫：recharge.bonus.percent >100 或 <0、pricing.clearance.discount_percent /
--     pricing.time_window.discount_percent >=100 或 <0 一律回落 0（关闭），不夹到上限——
--     误填 1000 夹成 100 仍是充 100 送 100，fail-closed 才安全。写侧今后超限直接 400 拒绝保存。
--     非整数脏值不在此处理（读取侧 getInt 回落默认、写侧校验拒绝），避免 SQL 强转报错阻断迁移。
--   · C3 商户月账单利润双减修正为纯查询口径修正（剩余行销售额不再减 refundedTotal，
--     商户承担券成本计入），无表结构变更，故本迁移不含账单表改动。

ALTER TABLE cabinet_order_line
    ADD COLUMN IF NOT EXISTS near_expiry_discount_cents INTEGER NOT NULL DEFAULT 0;

COMMENT ON COLUMN cabinet_order_line.near_expiry_discount_cents IS
    '临期折扣额（分）=（原价-夹取后临期价）×数量；临期价为绝对价不叠会员/活动，券可叠；非临期行=0';

-- C1 存量危险值回落 0（仅纯整数形态参与比较，防强转异常）
UPDATE system_config
   SET config_value = '0', updated_at = NOW()
 WHERE config_key = 'recharge.bonus.percent'
   AND config_value ~ '^-?[0-9]+$'
   AND (config_value::bigint > 100 OR config_value::bigint < 0);

UPDATE system_config
   SET config_value = '0', updated_at = NOW()
 WHERE config_key IN ('pricing.clearance.discount_percent', 'pricing.time_window.discount_percent')
   AND config_value ~ '^-?[0-9]+$'
   AND (config_value::bigint >= 100 OR config_value::bigint < 0);
