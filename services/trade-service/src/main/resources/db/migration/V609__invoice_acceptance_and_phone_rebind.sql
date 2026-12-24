-- MIGRATION_KIND: backfill（发票受理语义扩列 + 存量承诺时限回填 + 换绑审计字典）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- NUMBERING: 原 V604 与 device_lifecycle/merchant_governance 两份撞号，2026-12-24 收口改 V609（V604 留给 device_lifecycle_task_due_recall）
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查第二轮拍板：企业抬头强制税号、受理时限、超期告警、退款待红冲、手机号换绑）
-- LOCK_RISK: low（invoice_request 为小表；加可空列/放宽 status 长度/重建部分唯一索引需短暂 ACCESS EXCLUSIVE；回填仅 PENDING/ISSUED 行）
-- ROLLBACK: 可逆——删除本次新增列并恢复 status VARCHAR(16) 与 uk_invoice_order_active 旧谓词（须先处理 DELIVERED/RED_FLUSH_PENDING 存量行），移除 PHONE_REBIND 字典行
-- TABLES: invoice_request（+6 列、status 放宽至 32、部分唯一索引谓词扩展）, sys_dict_data（+1 行）
-- NOTES: 税控对接未做——ISSUED 仅表示运营受理开具，不代表票面已交付；DELIVERED 为运营确认票面已交付
--        （邮件/税控通道接入后由通道回执驱动，接口约定见 docs/INVOICE_AND_PHONE_REBIND.md）。
--        promised_deliver_at = 受理后 5 个工作日（Asia/Shanghai，节假日未接入工作日历，按周一至周五计）；
--        存量 PENDING/ISSUED 按 created_at + 7 自然日回填承诺时限，超期由 OpsExceptionScannerService
--        建 INVOICE_DELIVERY_OVERDUE 异常卡。RED_FLUSH_PENDING = 已开具后订单退款、待红冲。
--        title_type ∈ PERSONAL/ENTERPRISE，存量行按 tax_no 是否为空回填；企业抬头强制税号在服务层校验。

ALTER TABLE invoice_request
    ADD COLUMN IF NOT EXISTS title_type VARCHAR(16),
    ADD COLUMN IF NOT EXISTS promised_deliver_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS delivered_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS red_flush_pending_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS red_flush_refund_cents INT,
    ADD COLUMN IF NOT EXISTS refunded_cents_snapshot INT NOT NULL DEFAULT 0;

ALTER TABLE invoice_request
    ALTER COLUMN status TYPE VARCHAR(32);

UPDATE invoice_request
SET title_type = CASE WHEN tax_no IS NOT NULL AND btrim(tax_no) <> '' THEN 'ENTERPRISE' ELSE 'PERSONAL' END
WHERE title_type IS NULL;

UPDATE invoice_request
SET promised_deliver_at = created_at + INTERVAL '7 days'
WHERE promised_deliver_at IS NULL AND status IN ('PENDING', 'ISSUED');

-- 存量申请以迁移时订单累计退款为基线：部分退款后按未退金额开的票不误标红冲，
-- 此后新增退款（refunded_cents 超过快照）才触发待红冲。
UPDATE invoice_request i
SET refunded_cents_snapshot = COALESCE(o.refunded_cents, 0)
FROM cabinet_order o
WHERE o.order_id = i.order_id AND i.refunded_cents_snapshot = 0;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_invoice_request_title_type') THEN
        ALTER TABLE invoice_request
            ADD CONSTRAINT ck_invoice_request_title_type
            CHECK (title_type IS NULL OR title_type IN ('PERSONAL', 'ENTERPRISE'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_invoice_request_status') THEN
        ALTER TABLE invoice_request
            ADD CONSTRAINT ck_invoice_request_status
            CHECK (status IN ('PENDING', 'ISSUED', 'DELIVERED', 'REJECTED', 'RED_FLUSH_PENDING'));
    END IF;
END $$;

-- 已交付/待红冲仍占住订单唯一开票名额，防重复开票；驳回后可重新申请（与旧口径一致）。
DROP INDEX IF EXISTS uk_invoice_order_active;
CREATE UNIQUE INDEX uk_invoice_order_active
    ON invoice_request (order_id)
    WHERE status IN ('PENDING', 'ISSUED', 'DELIVERED', 'RED_FLUSH_PENDING');

CREATE INDEX IF NOT EXISTS idx_invoice_promised
    ON invoice_request (promised_deliver_at)
    WHERE status IN ('PENDING', 'ISSUED');

COMMENT ON COLUMN invoice_request.title_type IS '抬头类型 PERSONAL 个人 / ENTERPRISE 企业（企业强制税号）';
COMMENT ON COLUMN invoice_request.promised_deliver_at IS '承诺交付时限（受理后 5 个工作日）；超期未交付建运营异常卡';
COMMENT ON COLUMN invoice_request.delivered_at IS '票面实际交付时间（运营确认或未来税控/邮件通道回执）';
COMMENT ON COLUMN invoice_request.red_flush_pending_at IS '已开具后订单退款、标记待红冲的时间';
COMMENT ON COLUMN invoice_request.red_flush_refund_cents IS '待红冲对应的订单累计退款金额快照（分）';
COMMENT ON COLUMN invoice_request.refunded_cents_snapshot IS '受理时订单累计退款快照（分）；此后退款超过快照才待红冲，防部分退款净额票误标'; 
COMMENT ON COLUMN invoice_request.status IS 'PENDING 已受理待开具 / ISSUED 开具已受理交付中 / DELIVERED 已交付 / REJECTED 已驳回 / RED_FLUSH_PENDING 待红冲';

INSERT INTO sys_dict_data (dict_type, dict_value, dict_label, sort_order, status, remark)
SELECT 'verify_channel', 'PHONE_REBIND', '手机号换绑', 5, 'ACTIVE', '换绑双验证码/微信授权校验通过后落 phone_verify_log'
WHERE EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type = 'verify_channel')
  AND NOT EXISTS (
    SELECT 1 FROM sys_dict_data d
    WHERE d.dict_type = 'verify_channel' AND d.dict_value = 'PHONE_REBIND'
);
