-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: low（DROP/ADD CHECK ... NOT VALID 只取短暂 ACCESS EXCLUSIVE 且不扫存量行；
--            押金唯一索引改部分索引需重建索引，表为设备级小表，窗口内完成）
-- ROLLBACK: 状态域收窄前须先处置新状态行（WITHDRAWN/DELETED/VOIDED/REVOKED/CANCELLED），
--           否则旧 CHECK 无法恢复；押金部分索引可换回全表唯一（须先删 VOIDED 历史行）
-- TABLES: announcement / user_feedback / invoice_request / balance_refund_request /
--         user_coupon / device_rental_deposit / merchant_settlement_bill
-- COMPETITOR_REF: CB-034（设备租赁押金闭环状态域）, CB-053（退款失败/状态闭环）, CB-045（券订单退款与券状态口径）, CB-020（对账结算账单状态）
-- NOTES: 批次2「信息/撤回」新状态扩域，与 SysDictBootstrap 字典族 + shared-dict 同步：
--        announcement +DELETED（软删可恢复）；user_feedback +WITHDRAWN（消费者撤回）；
--        invoice_request +WITHDRAWN 并补齐 V618 已上线但 CHECK 未跟上的
--        DELIVERED/RED_FLUSH_PENDING/RED_FLUSHED（旧域只有 PENDING/ISSUED/REJECTED，
--        NOT VALID 仍约束新行，交付/红冲写入此前靠约束未校验存量侥幸——一并对齐）；
--        balance_refund_request +WITHDRAWN；user_coupon +REVOKED（已发券撤销）；
--        device_rental_deposit +VOIDED 且唯一索引改部分索引（作废后可重新登记）；
--        merchant_settlement_bill +VOIDED。
--        inventory_adjustment(CANCELLED)/purchase_return(VOIDED)/merchant_fee_ledger(VOIDED)/
--        warehouse_monthly_close(VOIDED) 无状态 CHECK 约束（V464-V479 批次未覆盖），不加 DDL。

ALTER TABLE announcement DROP CONSTRAINT IF EXISTS chk_announcement_status;
ALTER TABLE announcement
  ADD CONSTRAINT chk_announcement_status
  CHECK (status IN ('ARCHIVED','DRAFT','PUBLISHED','DELETED'))
  NOT VALID;

ALTER TABLE user_feedback DROP CONSTRAINT IF EXISTS chk_user_feedback_status;
ALTER TABLE user_feedback
  ADD CONSTRAINT chk_user_feedback_status
  CHECK (status IN ('CLOSED','HANDLED','PENDING','WITHDRAWN'))
  NOT VALID;

ALTER TABLE invoice_request DROP CONSTRAINT IF EXISTS chk_invoice_request_status;
ALTER TABLE invoice_request
  ADD CONSTRAINT chk_invoice_request_status
  CHECK (status IN ('PENDING','ISSUED','REJECTED','DELIVERED',
                    'RED_FLUSH_PENDING','RED_FLUSHED','WITHDRAWN'))
  NOT VALID;

ALTER TABLE balance_refund_request DROP CONSTRAINT IF EXISTS chk_balance_refund_request_status;
ALTER TABLE balance_refund_request
  ADD CONSTRAINT chk_balance_refund_request_status
  CHECK (status IN ('FAILED','PENDING_REVIEW','REFUNDED','REJECTED','PROCESSING','PARTIAL','WITHDRAWN'))
  NOT VALID;

ALTER TABLE user_coupon DROP CONSTRAINT IF EXISTS ck_user_coupon_status;
ALTER TABLE user_coupon DROP CONSTRAINT IF EXISTS chk_user_coupon_status;
ALTER TABLE user_coupon
  ADD CONSTRAINT chk_user_coupon_status
  CHECK (status IN ('UNUSED','USED','EXPIRED','FROZEN','REVOKED'))
  NOT VALID;

ALTER TABLE device_rental_deposit DROP CONSTRAINT IF EXISTS chk_device_rental_deposit_status;
ALTER TABLE device_rental_deposit
  ADD CONSTRAINT chk_device_rental_deposit_status
  CHECK (status IN ('HELD','SETTLED','VOIDED'))
  NOT VALID;

-- 押金一柜一行改部分唯一：VOIDED 历史行不占名额，作废后可重新登记；
-- 非 VOIDED 仍一柜一行（并发重复登记由唯一冲突兜底，语义不变）。
-- V342 建的是表约束 UNIQUE(device_id)（同名索引由约束持有），必须先 DROP CONSTRAINT
-- 才能释放索引名；仅 DROP INDEX 会被 PG 拒绝（constraint ... requires it）。
ALTER TABLE device_rental_deposit DROP CONSTRAINT IF EXISTS uk_rental_deposit_device;
DROP INDEX IF EXISTS uk_rental_deposit_device;
CREATE UNIQUE INDEX IF NOT EXISTS uk_rental_deposit_device
  ON device_rental_deposit (device_id)
  WHERE status <> 'VOIDED';

ALTER TABLE merchant_settlement_bill DROP CONSTRAINT IF EXISTS chk_merchant_settlement_bill_status;
ALTER TABLE merchant_settlement_bill
  ADD CONSTRAINT chk_merchant_settlement_bill_status
  CHECK (status IN ('CONFIRMED','PENDING','VOIDED'))
  NOT VALID;
