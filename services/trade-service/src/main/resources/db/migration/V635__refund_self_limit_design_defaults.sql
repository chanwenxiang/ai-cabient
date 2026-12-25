-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-25 自助退款限额维持 ¥50/每日3次：用户拍板太严放宽，
--   不再收紧至 ¥30/2 次；本迁移未发布，原收紧稿已改写为确认现行口径）
-- LOCK_RISK: low（system_config 小表两行锚定描述 UPDATE + 缺行 INSERT ON CONFLICT DO NOTHING）
-- ROLLING_COMPAT: compatible（不改任何现值：存量行仍 5000/3 或运营人工值；缺行环境补种
--   5000/3 与读取侧新回落默认一致，旧副本读 DB 种子行为不变）
-- ROLLBACK: 可逆——描述改回旧种子文案；缺行补种行可删，删后回落代码默认值 5000/3，行为不变
-- TABLES: system_config（refund.self.max_cents、refund.self.max_daily 两行）
-- COMPETITOR_REF: N/A（内部资金闸默认值确认，无新业务能力面）
-- NOTES:
--   · 来源：V188 首种 5000 分/3 次，V562 默认值补种逐字复制同值；读取侧
--     RefundPolicyService.assertConsumerSelfRefundAllowed 回落默认原为 3000 分/2 次，
--     与 DB 种子分叉。本批代码回落默认同步改 5000/3（维持现行生效口径），本迁移只做
--     描述纠偏 + 缺键补种，绝不 UPDATE config_value，运营人工改值零覆盖。
--   · 描述同步纠偏：旧描述「0=不限制」与 DC-6 上限型键语义矛盾（读侧 getPositiveLimit 对
--     0/负数回落默认，不存在不限制形态），一并改掉，避免运营台误配。锚定旧描述才改，
--     运营已改描述的行不动。
--   · 不改 V188/V562 已发布迁移（Flyway checksum + check-migration-immutable 门禁）；
--     新库顺序执行 V188→V562→V635 与存量库同终态 5000/3。

UPDATE system_config
   SET description = '消费者自助单笔退款上限（分，默认5000=¥50；上限型键，0/负数回落默认5000）',
       updated_at = NOW()
 WHERE config_key = 'refund.self.max_cents'
   AND description = '消费者自助单笔退款上限（分），0=不限制';

UPDATE system_config
   SET description = '消费者每日自助退款次数上限（默认3次；0/负数回落默认3）',
       updated_at = NOW()
 WHERE config_key = 'refund.self.max_daily'
   AND description = '消费者每日自助退款次数上限，0=不限制';

-- 缺行环境补种现行口径（不覆盖任何现值）。
INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
('refund.self.max_cents', '5000', '消费者自助单笔退款上限（分，默认5000=¥50；上限型键，0/负数回落默认5000）', NOW()),
('refund.self.max_daily', '3', '消费者每日自助退款次数上限（默认3次；0/负数回落默认3）', NOW())
ON CONFLICT (config_key) DO NOTHING;
