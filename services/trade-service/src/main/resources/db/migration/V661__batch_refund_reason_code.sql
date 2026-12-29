-- MIGRATION_KIND: schema（batch_refund 新增 reason_code 列 + 值域 CHECK，无数据写入/回填）
-- MIGRATION_REVIEWED: yes（2026-12-29 批量退款 reasonCode 后端落库：前端已透传
--   reasonCode，但后端 DTO/表无列、靠 Jackson 忽略未知字段静默丢弃，破损/过期
--   强制不回库口径在批量通道未生效。本批 DTO 接参、枚举校验、批次落库、
--   逐单透传单笔运营退款，口径与单笔 RefundInventoryPolicy 一致）
-- LOCK_RISK: low（ADD COLUMN 可空无默认值 + CHECK，batch_refund 为操作记录表、
--   行数有限；CHECK 校验存量行时 reason_code 全为 NULL 直接通过）
-- ROLLING_COMPAT: compatible（先迁移后发新代码：旧副本不写该列、插入时为 NULL，
--   读批次忽略新列；新副本在迁移后写入。滚动窗口内旧副本建的批次 reason_code
--   为 NULL，执行时按存量口径（显式 restore_inventory/运营默认不回库），不误回库）
-- ROLLBACK: 可逆——DROP CONSTRAINT chk_batch_refund_reason_code 后
--   DROP COLUMN reason_code；回滚后批次原因代码丢失，退款真值仍在
--   cabinet_order/payment_operation/refund_flow，不丢资金账
-- TABLES: batch_refund（新增 1 列 reason_code + 1 个 CHECK）
-- COMPETITOR_REF: 不适用（既有批量退款通道的内部字段补齐，无新业务表/功能面）
-- NOTES:
--   · 号段：2026-12-29 落码时现有最大号 V660（手机号唯一），本脚本取 V661；
--     并行 lane（品类历史归属等）可能同时取号，提交前父代理再核最大号，
--     若 V661 被占则整体顺延并同步改本注释与代码注释中的 V661 字样。
--   · 值域与 com.aicabinet.common.constants.RefundReasonCode 枚举名一致；
--     NULL=存量批次/未传（不猜原因文案）。新增枚举值时须同步扩 CHECK。
--   · restore_inventory 落的是 reasonCode 映射后的有效回库结论
--     （DAMAGED/EXPIRED/SPOILED/FOREIGN_OBJECT 恒 false），本迁移不回填存量行。
--   · 不改 status 值域，不登记 check-status-enum-parity 迁移清单。

ALTER TABLE batch_refund ADD COLUMN IF NOT EXISTS reason_code VARCHAR(32);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conname = 'chk_batch_refund_reason_code') THEN
        ALTER TABLE batch_refund ADD CONSTRAINT chk_batch_refund_reason_code
            CHECK (reason_code IS NULL OR reason_code IN
                   ('NOT_TAKEN', 'MISRECOGNITION', 'OVERCHARGE', 'KEPT_GOODS',
                    'DAMAGED', 'EXPIRED', 'SPOILED', 'FOREIGN_OBJECT', 'OTHER'));
    END IF;
END $$;
