-- MIGRATION_KIND: schema（V660-V668 IF NOT EXISTS 掩盖面校验 + 非负 CHECK + 权限父节点修复）
-- MIGRATION_REVIEWED: yes（2026-12-30 中危 50/58/59：多迁移用 IF NOT EXISTS，
--   同名异定义会被静默掩盖；V661 约束判重未限定表；V665 权限种子父节点可为空；
--   V664 两列无非负 CHECK。已执行迁移不改 checksum，本迁移前向校验/修复，
--   定义不符时 RAISE 让部署 fail-closed，而不是带病上线）
-- LOCK_RISK: low（校验读 pg_catalog；ADD CHECK NOT VALID 不扫存量）
-- ROLLING_COMPAT: compatible（只加约束与修 parent_id，不改业务数据）
-- ROLLBACK: 可逆——DROP 两条非负 CHECK；parent_id 修复不回滚（孤儿权限本就错误）
-- TABLES: order_revenue_split、batch_refund、user_info、purchase_return、ops_permission
-- COMPETITOR_REF: not-applicable（既有表完整性校验，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V669（同批），本脚本取 V670；提交前再核。
--   · V660 部署前预检仍须人工执行（重复真实手机号扫描，见 V660 头注释）；
--     本迁移只校验索引定义，存量重复号会让 V660 本身先失败，不在此静默删改账号。
--   · V662 回填依赖 sku_catalog.sku_id 全局唯一：部署前只读扫描
--     SELECT sku_id, count(DISTINCT category) FROM sku_catalog GROUP BY sku_id
--     HAVING count(DISTINCT category) > 1；有结果时存量 category_snapshot
--     可能任选一行，须人工核对后再部署，本迁移不猜品类改写快照。
--   · V665 自动授权面（devices:detail 持有者得 repair view+request）为既有
--     设计，本迁移不扩大也不回收；是否收窄 request 待业务拍板。

-- ① V664 非负 CHECK（序号/待结算分不得为负）
ALTER TABLE order_revenue_split
  DROP CONSTRAINT IF EXISTS chk_split_adjustment_seq_non_negative;
ALTER TABLE order_revenue_split
  ADD CONSTRAINT chk_split_adjustment_seq_non_negative
  CHECK (adjustment_seq >= 0)
  NOT VALID;

ALTER TABLE order_revenue_split
  DROP CONSTRAINT IF EXISTS chk_split_wallet_pending_settle_non_negative;
ALTER TABLE order_revenue_split
  ADD CONSTRAINT chk_split_wallet_pending_settle_non_negative
  CHECK (wallet_pending_settle_cents >= 0)
  NOT VALID;

-- ② V661 约束必须存在于 batch_refund 本表（原判重未限定 conrelid，
--    其他表同名约束会让本表约束被跳过）；缺失则补建 NOT VALID。
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_batch_refund_reason_code'
          AND conrelid = 'batch_refund'::regclass
    ) THEN
        ALTER TABLE batch_refund ADD CONSTRAINT chk_batch_refund_reason_code
            CHECK (reason_code IS NULL OR reason_code IN
                   ('NOT_TAKEN', 'MISRECOGNITION', 'OVERCHARGE', 'KEPT_GOODS',
                    'DAMAGED', 'EXPIRED', 'SPOILED', 'FOREIGN_OBJECT', 'OTHER'))
            NOT VALID;
    END IF;
END $$;

-- ③ 同名异定义校验：唯一索引定义必须含预期列与谓词，否则 RAISE。
DO $$
DECLARE
    idx_def TEXT;
BEGIN
    SELECT indexdef INTO idx_def FROM pg_indexes
    WHERE indexname = 'uq_user_info_phone_number_real';
    IF idx_def IS NULL THEN
        RAISE EXCEPTION 'uq_user_info_phone_number_real missing (V660 not applied?)';
    END IF;
    IF idx_def NOT ILIKE '%UNIQUE%' OR idx_def NOT ILIKE '%phone_number%'
       OR idx_def NOT ILIKE '%is_deleted%' THEN
        RAISE EXCEPTION 'uq_user_info_phone_number_real definition mismatch: %', idx_def;
    END IF;

    SELECT indexdef INTO idx_def FROM pg_indexes
    WHERE indexname = 'uk_purchase_return_idempotency_key';
    IF idx_def IS NULL THEN
        RAISE EXCEPTION 'uk_purchase_return_idempotency_key missing (V668 not applied?)';
    END IF;
    IF idx_def NOT ILIKE '%UNIQUE%' OR idx_def NOT ILIKE '%idempotency_key%'
       OR idx_def NOT ILIKE '%IS NOT NULL%' THEN
        RAISE EXCEPTION 'uk_purchase_return_idempotency_key definition mismatch: %', idx_def;
    END IF;
END $$;

-- ④ IF NOT EXISTS 加列的列型校验（同名异型会被掩盖）。
DO $$
DECLARE
    bad TEXT;
BEGIN
    SELECT string_agg(table_name || '.' || column_name || '=' || data_type ||
                      COALESCE('(' || character_maximum_length || ')', ''), ', ')
      INTO bad
    FROM information_schema.columns
    WHERE (table_name, column_name, data_type) IN (
            ('repair_ticket', 'source', 'character varying'),
            ('device_fault_report', 'status', 'character varying'),
            ('batch_refund', 'reason_code', 'character varying'),
            ('purchase_return', 'idempotency_key', 'character varying'),
            ('purchase_return', 'payload_fingerprint', 'character varying')
          )
      AND character_maximum_length IS DISTINCT FROM 32
      AND NOT (table_name = 'purchase_return' AND character_maximum_length = 64);
    IF bad IS NOT NULL THEN
        RAISE EXCEPTION 'column type mismatch masked by IF NOT EXISTS: %', bad;
    END IF;
    IF (SELECT count(*) FROM information_schema.columns
        WHERE (table_name, column_name) IN (
            ('repair_ticket', 'source'),
            ('device_fault_report', 'status'),
            ('batch_refund', 'reason_code'),
            ('purchase_return', 'idempotency_key'),
            ('purchase_return', 'payload_fingerprint'),
            ('order_revenue_split', 'adjustment_seq'),
            ('order_revenue_split', 'wallet_pending_settle_cents')
          )) <> 7 THEN
        RAISE EXCEPTION 'expected columns missing (V661/V664/V665/V666/V668 not fully applied)';
    END IF;
END $$;

-- ⑤ V665 权限种子父节点：父不存在则 RAISE（不留孤儿权限），
--    已插入的孤儿行修复 parent_id 指向 merchant:devices:list。
DO $$
DECLARE
    parent_id_value ops_permission.permission_id%TYPE;
BEGIN
    SELECT permission_id INTO parent_id_value FROM ops_permission
    WHERE perm_code = 'merchant:devices:list';
    IF parent_id_value IS NULL THEN
        RAISE EXCEPTION 'merchant:devices:list permission missing, repair permissions would be orphaned';
    END IF;
    UPDATE ops_permission
    SET parent_id = parent_id_value
    WHERE perm_code IN ('merchant:repair:view', 'merchant:repair:request')
      AND parent_id IS NULL;
END $$;
