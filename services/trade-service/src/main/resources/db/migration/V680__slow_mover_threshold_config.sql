-- MIGRATION_KIND: backfill（system_config 新增滞销判定阈值三行种子，缺行插入不覆盖现值）
-- MIGRATION_REVIEWED: yes（2026-12-31 P1 第1批：滞销判定口径「观察窗口天数 / 覆盖天数阈值 /
--   窗口内销量阈值」做成可配置并写明默认值；后台滞销/风险货柜视图与商户滞销待办共用同一组键）
-- LOCK_RISK: low（system_config 小表三行 INSERT ON CONFLICT DO NOTHING）
-- ROLLING_COMPAT: compatible（纯新增配置键；旧副本不读新键，缺行时新旧副本均回落代码默认值
--   14 天 / 30 天 / 0 件，口径与迁移前一致）
-- ROLLBACK: 可逆——DELETE FROM system_config WHERE config_key IN
--   ('slow_mover.window_days','slow_mover.cover_days_threshold','slow_mover.max_sold_qty')
--   （删除后读取侧回落代码默认 14/30/0）
-- TABLES: system_config
-- COMPETITOR_REF: CB-110（滞销判定可配置阈值 + 风险货柜识别；同业以「滞销品顺路调柜」形态出现，
--   阈值口径为我方设计判断，已在台账写明）
-- NOTES:
--   · 号段：2026-12-31 落码时 dev 最大号 V676，并行 lane 占 V677，本批 V678/V679/V680。
--   · 判定口径（默认值）：在架且库存 > 0 的「柜 × SKU」，
--       coverDays = 库存 / (窗口内销量 / 窗口天数)（窗口内零销量视为无穷大），
--       命中条件：窗口内销量 <= max_sold_qty（默认 0，即窗口内零销量）或 coverDays > cover_days_threshold（默认 30 天）；
--     观察窗口 window_days 默认 14 天（含今日）。阈值键留空/非法/越界时读取侧回落默认值。
--   · 既有商户键 merchant.slow_mover.cover_days_threshold 保留不动（商户待办原口径）；
--     后台视图新键 slow_mover.cover_days_threshold 缺行时回落商户键现值，再回落 30。

INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
  ('slow_mover.window_days', '14',
   '滞销观察窗口天数（默认14，含今日；1-90，越界回落默认）', NOW()),
  ('slow_mover.cover_days_threshold', '30',
   '滞销覆盖天数阈值（默认30天；0=关闭覆盖天数腿，仍按销量阈值判定）', NOW()),
  ('slow_mover.max_sold_qty', '0',
   '滞销窗口内销量阈值（默认0：窗口内零销量即判滞销；-1=关闭销量腿，0-10000）', NOW())
ON CONFLICT (config_key) DO NOTHING;
