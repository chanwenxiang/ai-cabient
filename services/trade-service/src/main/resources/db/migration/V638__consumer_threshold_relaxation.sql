-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-25 用户拍板消费者阈值太严放宽：识别异常熔断
--   ¥100/10件→¥200/20件，未结争议拦开门 2笔→3笔；自助退款维持 ¥50/3次见 V635）
-- LOCK_RISK: low（system_config 小表三行锚定 UPDATE + 缺行 INSERT ON CONFLICT DO NOTHING）
-- ROLLING_COMPAT: compatible（放宽而非收紧：system_config 现值被仍在服务的旧副本即时读取，
--   迁移一落地 ¥100~200/11~20件识别单即由进争议改为直接结算、2 笔未结争议用户即恢复
--   开门，均为本批预期放宽方向，无在途请求被新增拒绝；代码回落默认同批同步新值）
-- ROLLBACK: 可逆——锚定现值 20000/20/3 改回 10000/10/2（仅当仍为本迁移写入值时）；
--   缺行补种行可删，删后回落代码新默认值 20000/20/3
-- TABLES: system_config（settlement.anomaly.max_amount_cents、settlement.anomaly.max_items、
--   dispute.open_block_threshold 三行）
-- COMPETITOR_REF: N/A（内部资金/开门闸默认值放宽，无新业务能力面）
-- NOTES:
--   · 锚定旧默认更新：仅现值恰为旧默认 10000/10/2 才改新默认，运营已改成其它值
--     （有意配置，含 dispute.open_block_threshold=0 关闭闸）不覆盖。现值恰为旧默认
--     但系运营有意设置时与种子不可区分——按用户放宽拍板按种子处理。
--   · 描述锚定旧种子文案纠偏（V632 文案「自动处置/自动停售」与实际语义不符）：
--     值已人工改动但描述仍为旧种子的行，只纠描述不动值。
--   · 读取侧回落默认同批同步：SettlementConfidenceService 20_000/20、
--     UserValidationService 争议阈值 3；缺行环境补种新默认，DO NOTHING 不覆盖现值。

UPDATE system_config
   SET config_value = '20000',
       description = '识别异常熔断单笔目录价合计上限（分，默认20000=¥200；超限进争议先不扣，0/负数回落默认）',
       updated_at = NOW()
 WHERE config_key = 'settlement.anomaly.max_amount_cents'
   AND trim(config_value) = '10000';

UPDATE system_config
   SET config_value = '20',
       description = '识别异常熔断单次总件数上限（默认20件；超限进争议先不扣，0/负数回落默认）',
       updated_at = NOW()
 WHERE config_key = 'settlement.anomaly.max_items'
   AND trim(config_value) = '10';

UPDATE system_config
   SET config_value = '3',
       description = '未结争议会话达到该笔数禁止开门（默认3；0=关闭该闸）',
       updated_at = NOW()
 WHERE config_key = 'dispute.open_block_threshold'
   AND trim(config_value) = '2';

-- 值已人工改动但描述仍为旧种子文案的行，只纠描述不动值。
UPDATE system_config
   SET description = '识别异常熔断单笔目录价合计上限（分，默认20000=¥200；超限进争议先不扣，0/负数回落默认）',
       updated_at = NOW()
 WHERE config_key = 'settlement.anomaly.max_amount_cents'
   AND description = '结算异常自动处置金额上限（分，默认10000）';

UPDATE system_config
   SET description = '识别异常熔断单次总件数上限（默认20件；超限进争议先不扣，0/负数回落默认）',
       updated_at = NOW()
 WHERE config_key = 'settlement.anomaly.max_items'
   AND description = '结算异常自动处置商品数上限（默认10）';

UPDATE system_config
   SET description = '未结争议会话达到该笔数禁止开门（默认3；0=关闭该闸）',
       updated_at = NOW()
 WHERE config_key = 'dispute.open_block_threshold'
   AND description = '争议未结达阈值自动停售（默认2）';

-- 缺行环境补种新默认（不覆盖任何现值）。
INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
('settlement.anomaly.max_amount_cents', '20000', '识别异常熔断单笔目录价合计上限（分，默认20000=¥200；超限进争议先不扣，0/负数回落默认）', NOW()),
('settlement.anomaly.max_items', '20', '识别异常熔断单次总件数上限（默认20件；超限进争议先不扣，0/负数回落默认）', NOW()),
('dispute.open_block_threshold', '3', '未结争议会话达到该笔数禁止开门（默认3；0=关闭该闸）', NOW())
ON CONFLICT (config_key) DO NOTHING;
