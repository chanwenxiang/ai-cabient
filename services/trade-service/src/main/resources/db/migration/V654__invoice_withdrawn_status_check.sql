-- MIGRATION_KIND: schema（invoice_request 状态 CHECK 约束名对齐，纯 DDL，无数据写入）
-- MIGRATION_REVIEWED: yes（V609/V618 建的约束名为 ck_invoice_request_status 且值域无 WITHDRAWN；
--   V643 只 DROP 了不存在的 chk_invoice_request_status 并新建同名约束，旧 ck_ 约束仍在，
--   消费者撤回开票写 WITHDRAWN 必撞旧 CHECK 失败。本迁移删旧 ck_ 约束，保留 V643 的
--   chk_ 约束为唯一状态域（含 WITHDRAWN））
-- LOCK_RISK: low（invoice_request 小表；DROP CONSTRAINT 取短暂 ACCESS EXCLUSIVE，不扫存量行）
-- ROLLING_COMPAT: compatible（只放宽状态域：旧副本不写 WITHDRAWN 不受影响；新副本撤回开票
--   在迁移执行前仍会被旧约束拒绝，部署顺序须迁移先于或同批于撤回入口放量）
-- ROLLBACK: 可逆——恢复 ck_invoice_request_status 旧值域前须先处置 WITHDRAWN 存量行，
--   否则旧 CHECK 无法建立
-- TABLES: invoice_request（DROP 1 个过时 CHECK 约束）
-- COMPETITOR_REF: CB-053（退款/状态闭环口径；本迁移仅修约束名错位，无新业务能力面）
-- NOTES:
--   · V643 的 chk_invoice_request_status 值域已含 PENDING/ISSUED/REJECTED/DELIVERED/
--     RED_FLUSH_PENDING/RED_FLUSHED/WITHDRAWN，与 InvoiceService 状态集一致，不重建。
--   · 若某环境从未执行 V609/V618 的 ck_ 约束（全新库按序执行仍会建），DROP IF EXISTS 幂等。

ALTER TABLE invoice_request DROP CONSTRAINT IF EXISTS ck_invoice_request_status;
