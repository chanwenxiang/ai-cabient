-- MIGRATION_KIND: backfill（把 V680 种下的滞销覆盖天数新键 slow_mover.cover_days_threshold
--   对齐到既有商户键 merchant.slow_mover.cover_days_threshold 的现值，防影子键默认 30 覆盖旧键已配置值）
-- MIGRATION_REVIEWED: yes（2026-12-31 P1 第1批收口：V680 无条件 seed 新键=30，会把运营此前在
--   既有商户键上配过的阈值（V626 起同一口径）影子覆盖；新键与旧键语义同族，缺省 30 只是默认值，
--   不能盖掉旧键现值。读取侧 OpsStockRiskService 同步实现「新键缺行/非法 → 回落旧键现值 → 再回落 30」）
-- LOCK_RISK: low（system_config 单行条件 UPDATE，仅当新键仍为种子默认 '30' 且旧键为合法整数现值时执行）
-- ROLLING_COMPAT: compatible（只改一个配置值；旧副本不读新键；新副本读新键/回落旧键均得到同一现值，
--   新旧副本看到的滞销覆盖天数阈值一致；不新增/不删除任何键）
-- ROLLBACK: 可逆——将 slow_mover.cover_days_threshold 写回 '30' 即可回到 V680 种子默认
--   （若旧键现值本就是 30 则本迁移不产生变更）
-- TABLES: system_config
-- COMPETITOR_REF: CB-110（滞销判定可配置阈值；影子键对齐属配置口径修正，非新功能）
-- NOTES:
--   · 号段：V681 铺货覆盖价台账 / V682 商户导出码 / 本迁移顺延 V683。
--   · 仅当新键值仍是 V680 种子默认 '30'（运营未改过新键）且旧键现值是 0~3650 的整数时才对齐；
--     旧键已被运营改过其他值或脏数据时不猜，读取侧回落逻辑兜底。
--   · 既有商户键 merchant.slow_mover.cover_days_threshold 保留不动（商户待办原口径）。
--   · 若目标库尚未应用 V680（新装空库）：V680 先种 '30'、本迁移随后对齐旧键现值，结果一致。

UPDATE system_config AS n
   SET config_value = o.config_value,
       updated_at = NOW()
  FROM system_config AS o
 WHERE n.config_key = 'slow_mover.cover_days_threshold'
   AND o.config_key = 'merchant.slow_mover.cover_days_threshold'
   AND n.config_value = '30'
   AND o.config_value <> '30'
   AND o.config_value ~ '^[0-9]{1,4}$'
   AND o.config_value::int <= 3650;
