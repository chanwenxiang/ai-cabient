-- 争议 UAT 夹具种子（2026-12-06）
--
-- 背景：CI 的 `Three-end dispute UAT`（clients/admin-vue/tests/three-end-dispute-ui-uat.mjs）与
-- `Imp dispute copy UAT`（clients/consumer-mp/tests/imp-dispute-copy-uat.mjs）长期「步骤绿、0 断言」：
--   · admin 套件读 `.tmp/open-dispute.json`（.gitignore，CI 不存在）→ exit 2；
--   · consumer 套件从 `/api/v2/disputes/mine` 发现式取终态工单，CI 空库没有 → 全 SKIP。
-- 原先唯一造种路径 `scripts/create-open-dispute.ps1` 走模拟器 + EMQX + MQTT 关门链路，
-- CI 没有 EMQX/模拟器；云端识别引擎退役后也没有等价的 REST 造单路径。
--
-- 本夹具直接落库，绕过整条 MQTT 链路，提供三类可复现种子：
--   1) OPEN 争议（运营 D-A03/D-A04：列表可点详情 → 免单结案）        session 9000000000000000001
--   2) RESOLVED 纯扣款（消费者/商户「已结案 · 扣款」文案，无退款渠道） session 9000000000000000002
--   3) RESOLVED 部分退款（消费者「退款渠道」行，refunded>0）           session 9000000000000000003
-- 终端工单都属于消费者 10001（13800138000），设备归属 MCH-DEFAULT ⇒ 商户 13800138001 也可见。
--
-- 幂等：
--   · 结构行一律 `ON CONFLICT DO NOTHING`；明细行用 `WHERE NOT EXISTS`（无唯一键）。
--   · OPEN 夹具工单重放时复位为 OPEN（D-A04 会把它消耗掉，重跑本文件即可恢复）。
-- 环境保护：只在 `seed_env=uat` 时生效（CI e2e-h5 job 显式设 `SEED_ENV: uat`）。
--   · 生产 application-prod.yml 固定 none ⇒ 跳过；
--   · 单测/集成测试/本地默认 local ⇒ 跳过，避免夹具行影响现有 IT/E2E 的计数与列表断言。
-- 本地想用夹具：以 `SEED_ENV=uat` 启动后端，或直接重放本文件：
--   docker exec -i ai-cabinet-postgres-1 psql -U aicabinet -d aicabinet \
--     < services/trade-service/src/main/resources/db/seed/R__seed_dispute_uat_fixture.sql
--   （psql 直接重放时把 `${seed_env}` 手动替换为 uat，或先 `SET` 不可行 —— 用 sed 生成临时文件。）

-- 1) 夹具柜机（归属默认商户，供运营/商户两端设备作用域命中）
INSERT INTO device_info (device_id, device_name, device_type, online_status, merchant_id)
SELECT 'CAB-UAT-DISPUTE', 'UAT争议夹具柜机', 'AI_CABINET_V1', 'OFFLINE', 'MCH-DEFAULT'
WHERE '${seed_env}' = 'uat'
ON CONFLICT (device_id) DO NOTHING;

-- 2) 会话：一个 DISPUTED（挂 OPEN 工单），两个 COMPLETED（挂终态工单）
INSERT INTO shopping_session (session_id, user_id, device_id, state, device_name, created_at, updated_at)
SELECT v.session_id, 10001, 'CAB-UAT-DISPUTE', v.state, 'UAT争议夹具柜机',
       NOW() - INTERVAL '10 days', NOW()
FROM (VALUES
    ('9000000000000000001', 'DISPUTED'),
    ('9000000000000000002', 'COMPLETED'),
    ('9000000000000000003', 'COMPLETED')
) AS v(session_id, state)
WHERE '${seed_env}' = 'uat'
ON CONFLICT (session_id) DO NOTHING;

-- 3) 订单：纯扣款单（350 分）与部分退款单（扣 500 / 退 200）
INSERT INTO cabinet_order (
    order_id, session_id, user_id, device_id, device_name, merchant_id, merchant_name,
    total_amount_cents, paid_amount_cents, status, pay_channel, refunded_cents,
    gross_amount_cents, inventory_deducted, created_at, updated_at
)
-- 🔴 inventory_deducted 必须 TRUE：V271 的 assert_cabinet_order_inventory_link() 对
--   PAID / PARTIAL_REFUNDED 且存在明细行的订单强制要求 inventory_deducted=true，
--   且只豁免 created_at < 2026-09-10（本夹具是 NOW()-10 天，不在豁免区间）。
--   缺这一列曾致 CI e2e-h5 的 Flyway 迁移直接失败（提交时 CONSTRAINT TRIGGER 校验）。
SELECT v.order_id, v.session_id, 10001, 'CAB-UAT-DISPUTE', 'UAT争议夹具柜机',
       'MCH-DEFAULT', '默认直营商户',
       v.total_cents, v.total_cents, v.status, 'BALANCE', v.refunded_cents,
       v.total_cents, TRUE, NOW() - INTERVAL '10 days', NOW()
FROM (VALUES
    ('9000000000000000201', '9000000000000000002', 350, 0,   'COMPLETED'),
    ('9000000000000000202', '9000000000000000003', 500, 200, 'PARTIAL_REFUNDED')
) AS v(order_id, session_id, total_cents, refunded_cents, status)
WHERE '${seed_env}' = 'uat'
ON CONFLICT (order_id) DO NOTHING;

-- 明细行没有业务唯一键，重复执行必须显式判不存在
INSERT INTO cabinet_order_line (order_id, sku_id, sku_name, quantity, unit_price_cents, line_amount_cents)
SELECT '9000000000000000201', 'SKU-DEMO-001', '演示商品-可乐', 1, 350, 350
WHERE '${seed_env}' = 'uat'
  AND NOT EXISTS (
      SELECT 1 FROM cabinet_order_line WHERE order_id = '9000000000000000201'
  );

INSERT INTO cabinet_order_line (order_id, sku_id, sku_name, quantity, unit_price_cents, line_amount_cents)
SELECT '9000000000000000202', 'SKU-DEMO-001', '演示商品-可乐', 2, 250, 500
WHERE '${seed_env}' = 'uat'
  AND NOT EXISTS (
      SELECT 1 FROM cabinet_order_line WHERE order_id = '9000000000000000202'
  );

-- 会话 → 订单回填（先插会话再插订单，故此处补 order_id；V219 有 FK）
UPDATE shopping_session
SET order_id = '9000000000000000201'
WHERE '${seed_env}' = 'uat'
  AND session_id = '9000000000000000002'
  AND order_id IS NULL;

UPDATE shopping_session
SET order_id = '9000000000000000202'
WHERE '${seed_env}' = 'uat'
  AND session_id = '9000000000000000003'
  AND order_id IS NULL;

-- 4) 资金流水（billedAmountCents / refundedAmountCents 的唯一真源）
INSERT INTO payment_operation (
    operation_id, order_id, operation_type, amount_cents, channel, status,
    idempotency_key, user_id, created_at
)
SELECT v.operation_id, v.order_id, v.operation_type, v.amount_cents, 'BALANCE', 'COMPLETED',
       v.idempotency_key, 10001, NOW() - INTERVAL '10 days'
FROM (VALUES
    ('UAT-DISPUTE-OP-CHG-1', '9000000000000000201', 'CHARGE', 350, 'UAT-DISPUTE-IDEM-CHG-1'),
    ('UAT-DISPUTE-OP-CHG-2', '9000000000000000202', 'CHARGE', 500, 'UAT-DISPUTE-IDEM-CHG-2'),
    ('UAT-DISPUTE-OP-RFD-2', '9000000000000000202', 'REFUND', 200, 'UAT-DISPUTE-IDEM-RFD-2')
) AS v(operation_id, order_id, operation_type, amount_cents, idempotency_key)
WHERE '${seed_env}' = 'uat'
ON CONFLICT (operation_id) DO NOTHING;

-- 5) 争议工单
--   OPEN：排到 OPEN 列表最前（created_at 近），保证第一页就能看到
INSERT INTO dispute_ticket (
    ticket_id, session_id, reason, status, created_at, resolved_at,
    category, priority, review_code, sla_due_at, items
)
SELECT '9000000000000000101', '9000000000000000001',
       '识别结果需人工确认，已转人工审核，本次暂未扣款',
       'OPEN', NOW() - INTERVAL '10 minutes', NULL,
       'RECOGNITION', 'NORMAL', 'NEED_REVIEW', NOW() + INTERVAL '24 hours',
       '[{"skuId":"SKU-DEMO-001","quantity":1,"confidence":0.42}]'::jsonb
WHERE '${seed_env}' = 'uat'
ON CONFLICT (ticket_id) DO UPDATE
SET status = 'OPEN',
    resolved_at = NULL,
    closed_at = NULL,
    assignee = NULL,
    resolution_items = NULL,
    operator_note = NULL,
    sla_due_at = NOW() + INTERVAL '24 hours';

--   纯扣款结案：billed=350 / refunded=0（消费者不渲染「退款渠道」行）
INSERT INTO dispute_ticket (
    ticket_id, session_id, reason, status, created_at, resolved_at,
    category, priority, review_code, items, resolution_items
)
SELECT '9000000000000000102', '9000000000000000002',
       '识别结果需人工确认，已按识别结果扣款',
       'RESOLVED', NOW() - INTERVAL '9 days', NOW() - INTERVAL '8 days',
       'RECOGNITION', 'NORMAL', 'NEED_REVIEW',
       '[{"skuId":"SKU-DEMO-001","quantity":1,"confidence":0.42}]'::jsonb,
       '[{"skuId":"SKU-DEMO-001","quantity":1,"confidence":1.0}]'::jsonb
WHERE '${seed_env}' = 'uat'
ON CONFLICT (ticket_id) DO NOTHING;

--   部分退款结案：billed=500 / refunded=200（消费者渲染「退款渠道」，商户摘要「已退」）
INSERT INTO dispute_ticket (
    ticket_id, session_id, reason, status, created_at, resolved_at,
    category, priority, review_code, items, resolution_items
)
SELECT '9000000000000000103', '9000000000000000003',
       '识别结果需人工确认，已为顾客办理部分退款',
       'RESOLVED', NOW() - INTERVAL '9 days', NOW() - INTERVAL '8 days',
       'RECOGNITION', 'NORMAL', 'NEED_REVIEW',
       '[{"skuId":"SKU-DEMO-001","quantity":2,"confidence":0.42}]'::jsonb,
       '[{"skuId":"SKU-DEMO-001","quantity":1,"confidence":1.0}]'::jsonb
WHERE '${seed_env}' = 'uat'
ON CONFLICT (ticket_id) DO NOTHING;