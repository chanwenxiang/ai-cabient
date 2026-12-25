-- MIGRATION_KIND: backfill（第六轮售后客服-后端：schema + 种子 + 存量回填）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 第六轮拍板：平台客服角色最小权限、动钱额度审批、
--        工单 P0-P3/SLA 分档、证据/回复/重复投诉/满意度；金额整数分）
-- LOCK_RISK: high（本批无生产数据，热表非并发 CREATE INDEX 在测试服停机窗口执行；ADD COLUMN 可空/带默认值不重写表；新建两张小表；种子 ON CONFLICT 幂等；
--        priority 回填仅 dispute_ticket 存量行，量级小）
-- ROLLBACK: 可逆——DROP cs_money_action/user_feedback_message 与本次新增列，
--        删除 customer_service 角色授权与 CS_MONEY_ACTION 审批定义；
--        priority 已回填 P0-P3，回滚需按 URGENT/HIGH/NORMAL/LOW 反向映射（代码兼容双写读）
-- TABLES: cs_money_action（新建）, user_feedback_message（新建）,
--         dispute_ticket（+handler_id/满意度 3 列，priority 回填 P0-P3）,
--         user_feedback（+sla_due_at/分流 2 列/满意度 3 列）,
--         ops_role/ops_permission/ops_role_permission（种子）, approval_definition/node（种子）,
--         system_config（种子 <=5 行）
-- COMPETITOR_REF: CB-019
--                 最小权限、额度审批与 SLA 分档，同行无系统化争议工单的结论不变）
-- NOTES:
--   · 角色键遵循既有小写蛇形命名（merchant_service/finance）：customer_service=平台客服，
--     仅争议查看/回复/处理、证据查看、反馈处理、订单退款、发券（新码 ops:coupon:issue，
--     不含券定义创建）；不含数据通道/系统配置/商户管理等运营权限。
--   · 动钱额度：单笔 >5000 分或单日累计 >50000 分或责任方 PLATFORM 须审批
--     （config cs.money.* 可调）；审批定义 CS_MONEY_ACTION 单节点 PERM
--     ops:dispute:money-approve，no_self_approval=true，批准人 != 申请人。
--   · SLA 统一分档 P0 4h/P1 24h/P2 48h/P3 72h（CustomerServicePolicy 单一真值源）；
--     旧 dispute.sla.hours 仅作未知优先级兜底。OPEN 存量单按新分档重算 sla_due_at。
--   · 编号：落码时最大 V624（并行路已占 V623/V624），本批取 V625；合并前复核撞号。

-- ── 1. 新表：客服动钱台账/待审批 ─────────────────────────────────────
CREATE TABLE IF NOT EXISTS cs_money_action (
    action_id            BIGSERIAL PRIMARY KEY,
    action_type          VARCHAR(32)  NOT NULL,
    biz_ref              VARCHAR(256) NOT NULL,
    ticket_id            VARCHAR(64),
    order_id             VARCHAR(64),
    operator_id          BIGINT       NOT NULL,
    amount_cents         INTEGER      NOT NULL,
    responsibility_party VARCHAR(16),
    status               VARCHAR(24)  NOT NULL DEFAULT 'RESERVED',
    approver_id          BIGINT,
    approval_remark      VARCHAR(512),
    decided_at           TIMESTAMPTZ,
    executed_at          TIMESTAMPTZ,
    detail               VARCHAR(512),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_cs_money_action_type CHECK (action_type IN
        ('WAIVE', 'REFUND', 'ADJUST', 'COUPON_ISSUE', 'COUPON_BATCH_ISSUE')),
    CONSTRAINT ck_cs_money_action_status CHECK (status IN
        ('RESERVED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'EXECUTED', 'RELEASED')),
    CONSTRAINT ck_cs_money_action_amount CHECK (amount_cents >= 0),
    CONSTRAINT ck_cs_money_action_no_self_approve
        CHECK (approver_id IS NULL OR approver_id <> operator_id)
);
COMMENT ON TABLE cs_money_action IS '客服动钱台账+待审批：免单/退款/改单/发券（批量按总额），超额度走 CS_MONEY_ACTION 审批，金额整数分';
CREATE INDEX IF NOT EXISTS idx_cs_money_action_operator_day
    ON cs_money_action (operator_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_cs_money_action_pending
    ON cs_money_action (status, created_at) WHERE status = 'PENDING_APPROVAL';
CREATE INDEX IF NOT EXISTS idx_cs_money_action_intent
    ON cs_money_action (operator_id, action_type, biz_ref, amount_cents)
    WHERE status IN ('PENDING_APPROVAL', 'APPROVED');

-- ── 2. 新表：反馈追加式消息 ──────────────────────────────────────────
CREATE TABLE IF NOT EXISTS user_feedback_message (
    message_id  BIGSERIAL PRIMARY KEY,
    feedback_id BIGINT       NOT NULL,
    author_type VARCHAR(16)  NOT NULL DEFAULT 'PLATFORM',
    author_id   BIGINT,
    body        VARCHAR(2048) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_user_feedback_message_author CHECK (author_type IN ('PLATFORM', 'USER', 'SYSTEM'))
);
COMMENT ON TABLE user_feedback_message IS '用户反馈追加式消息：运营回复逐条落行不再覆盖，user_feedback.reply 保留最新一条兼容展示';
CREATE INDEX IF NOT EXISTS idx_user_feedback_message_feedback
    ON user_feedback_message (feedback_id, created_at, message_id);

-- ── 3. 争议工单：处理人 ID + 满意度 ──────────────────────────────────
ALTER TABLE dispute_ticket
    ADD COLUMN IF NOT EXISTS handler_id BIGINT,
    ADD COLUMN IF NOT EXISTS satisfaction_rating INTEGER,
    ADD COLUMN IF NOT EXISTS satisfaction_comment VARCHAR(512),
    ADD COLUMN IF NOT EXISTS satisfaction_rated_at TIMESTAMPTZ;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_dispute_satisfaction_rating') THEN
        ALTER TABLE dispute_ticket ADD CONSTRAINT ck_dispute_satisfaction_rating
            CHECK (satisfaction_rating IS NULL OR satisfaction_rating BETWEEN 1 AND 5);
    END IF;
END $$;
COMMENT ON COLUMN dispute_ticket.handler_id IS '处理人用户ID（assignee 为展示名；满意度报表按此聚合）';
COMMENT ON COLUMN dispute_ticket.satisfaction_rating IS '消费者满意度 1-5，结案后一次，幂等首评为准';

-- priority 历史值回填 P0-P3（URGENT→P0/HIGH→P1/NORMAL→P2/LOW→P3）
UPDATE dispute_ticket SET priority = CASE UPPER(COALESCE(priority, 'NORMAL'))
    WHEN 'URGENT' THEN 'P0'
    WHEN 'CRITICAL' THEN 'P0'
    WHEN 'HIGH' THEN 'P1'
    WHEN 'LOW' THEN 'P3'
    WHEN 'P0' THEN 'P0'
    WHEN 'P1' THEN 'P1'
    WHEN 'P3' THEN 'P3'
    ELSE 'P2' END
WHERE priority IS NULL OR UPPER(priority) NOT IN ('P0', 'P1', 'P2', 'P3');

-- OPEN 存量单按新分档重算 SLA 截止（统一口径，替代旧统一 48h）
UPDATE dispute_ticket
   SET sla_due_at = created_at + (CASE priority
        WHEN 'P0' THEN INTERVAL '4 hours'
        WHEN 'P1' THEN INTERVAL '24 hours'
        WHEN 'P3' THEN INTERVAL '72 hours'
        ELSE INTERVAL '48 hours' END)
 WHERE status = 'OPEN' AND created_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_dispute_ticket_open_priority
    ON dispute_ticket (priority, created_at) WHERE status = 'OPEN';
CREATE INDEX IF NOT EXISTS idx_dispute_ticket_resolved_close
    ON dispute_ticket (resolved_at) WHERE status = 'RESOLVED';

-- ── 4. 用户反馈：SLA + 分流 + 满意度 ─────────────────────────────────
ALTER TABLE user_feedback
    ADD COLUMN IF NOT EXISTS sla_due_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS triage_category VARCHAR(32),
    ADD COLUMN IF NOT EXISTS route_to VARCHAR(32),
    ADD COLUMN IF NOT EXISTS satisfaction_rating INTEGER,
    ADD COLUMN IF NOT EXISTS satisfaction_comment VARCHAR(512),
    ADD COLUMN IF NOT EXISTS satisfaction_rated_at TIMESTAMPTZ;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_feedback_satisfaction_rating') THEN
        ALTER TABLE user_feedback ADD CONSTRAINT ck_feedback_satisfaction_rating
            CHECK (satisfaction_rating IS NULL OR satisfaction_rating BETWEEN 1 AND 5);
    END IF;
END $$;
COMMENT ON COLUMN user_feedback.sla_due_at IS '反馈 SLA 截止：投诉24h/故障48h/建议72h/表扬72h';
COMMENT ON COLUMN user_feedback.triage_category IS '分流分类 PAYMENT/DEVICE/PRODUCT/SERVICE/GENERAL';
COMMENT ON COLUMN user_feedback.route_to IS '分流队列 CUSTOMER_SERVICE/OPS_DEVICE/MERCHANT_OPS';
COMMENT ON COLUMN user_feedback.satisfaction_rating IS '处理满意度 1-5（与提交时 rating 分开），处理后一次幂等';

UPDATE user_feedback
   SET sla_due_at = created_at + (CASE UPPER(COALESCE(feedback_type, ''))
        WHEN 'COMPLAINT' THEN INTERVAL '24 hours'
        WHEN 'BUG' THEN INTERVAL '48 hours'
        ELSE INTERVAL '72 hours' END),
       triage_category = COALESCE(triage_category,
            CASE WHEN UPPER(COALESCE(feedback_type, '')) = 'BUG' THEN 'DEVICE' ELSE 'GENERAL' END),
       route_to = COALESCE(route_to,
            CASE WHEN UPPER(COALESCE(feedback_type, '')) = 'BUG' THEN 'OPS_DEVICE'
                 ELSE 'CUSTOMER_SERVICE' END)
 WHERE sla_due_at IS NULL AND created_at IS NOT NULL;

-- ── 5. 权限码种子 ────────────────────────────────────────────────────
INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
VALUES
    (0, 'ops:dispute:reply', '争议回复消费者', 'F', NULL, 61, 'ACTIVE'),
    (0, 'ops:dispute:evidence', '争议证据查看', 'F', NULL, 62, 'ACTIVE'),
    (0, 'ops:dispute:money-approve', '客服动钱审批', 'F', NULL, 63, 'ACTIVE'),
    (0, 'ops:dispute:satisfaction', '满意度报表', 'F', NULL, 64, 'ACTIVE'),
    (0, 'ops:coupon:issue', '发放优惠券', 'F', NULL, 65, 'ACTIVE')
ON CONFLICT (perm_code) DO NOTHING;

-- ── 6. 平台客服角色（最小权限集）─────────────────────────────────────
INSERT INTO ops_role (role_key, role_name, status, remark)
VALUES ('customer_service', '平台客服', 'ACTIVE',
        '争议查看/回复/处理、证据查看、反馈处理、订单退款、发券；不含数据通道/系统配置/商户管理')
ON CONFLICT (role_key) DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
  FROM ops_role r
  CROSS JOIN ops_permission p
 WHERE r.role_key = 'customer_service'
   AND p.perm_code IN (
       'ops:dispute',
       'ops:dispute:resolve',
       'ops:dispute:reply',
       'ops:dispute:evidence',
       'ops:feedback',
       'ops:feedback:reply',
       'ops:order:refund',
       'ops:coupon:issue'
   )
ON CONFLICT DO NOTHING;

-- 管理员/财务：动钱审批 + 满意度报表（管理员另有 ops:admin 全域放行，此处显式授权
-- 使审批节点 PERM 解析能找到处理人）
INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
  FROM ops_role r
  CROSS JOIN ops_permission p
 WHERE (r.role_key IN ('admin', 'finance') OR r.role_id = 1)
   AND p.perm_code IN (
       'ops:dispute:reply',
       'ops:dispute:evidence',
       'ops:dispute:money-approve',
       'ops:dispute:satisfaction',
       'ops:coupon:issue'
   )
ON CONFLICT DO NOTHING;

-- ── 7. 动钱审批定义（既有审批流，maker-checker）──────────────────────
INSERT INTO approval_definition (biz_type, def_name, enabled, no_self_approval, remark)
VALUES ('CS_MONEY_ACTION', '客服动钱审批', TRUE, TRUE,
        '单笔>¥50或单日累计>¥500或责任方PLATFORM须审批，批准人!=申请人')
ON CONFLICT (biz_type) DO UPDATE SET enabled = TRUE, no_self_approval = TRUE;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '运营管理员复核', 'PERM', 'ops:dispute:money-approve', 'ANY'
  FROM approval_definition d
 WHERE d.biz_type = 'CS_MONEY_ACTION'
   AND NOT EXISTS (SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1);

-- ── 8. 配置种子 ──────────────────────────────────────────────────────
INSERT INTO system_config (config_key, config_value, description, updated_at) VALUES
    ('cs.money.single_limit_cents', '5000', '客服动钱单笔免审批额度（分，默认¥50）', NOW()),
    ('cs.money.daily_limit_cents', '50000', '客服动钱单日累计免审批额度（分，默认¥500）', NOW()),
    ('cs.bad_cabinet.dispute_threshold_7d', '5', '坏柜嫌疑阈值：同柜7天争议单数', NOW()),
    ('cs.dispute.auto_close_days', '7', '争议RESOLVED超N天自动CLOSED（录像可删）', NOW())
ON CONFLICT (config_key) DO NOTHING;

UPDATE system_config
   SET description = '争议SLA旧统一小时数（已降为未知优先级兜底；现行口径P0 4h/P1 24h/P2 48h/P3 72h）'
 WHERE config_key = 'dispute.sla.hours';
