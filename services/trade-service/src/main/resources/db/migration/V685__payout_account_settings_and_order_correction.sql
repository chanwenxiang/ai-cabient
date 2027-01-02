-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-31 P1 第二批：⑤ 商户提现设置 + ④ 订单纠错面。
--   新增商户端收款账户管理幂等列、订单纠错台账表与最小权限码；不改历史表数据语义）
-- LOCK_RISK: low（payout_account 新增可空列+部分唯一索引；新表空表；权限表少量条件 INSERT）
-- ROLLING_COMPAT: compatible（只新增可空列/新表/新权限码；旧副本不读新列，旧副本不会调用新端点）
-- ROLLBACK: 可逆——先回滚代码版本，再回退移除 merchant_order_correction 新表、
--   payout_account.client_request_no 上的唯一索引与该新增列，以及本脚本新增的三权限码与授权行
-- TABLES: payout_account（+client_request_no 列与部分唯一索引）；merchant_order_correction（新建）；
--   ops_permission / ops_role_permission（权限种子）
-- COMPETITOR_REF: CB-109, CB-110
-- NOTES:
--   · 号段：2026-12-31 落码时 dev 最大 V676；按合并顺序 V677 上下架（已合入 dev）→ V678-V683 第一批
--     → 本批取预留 V685（V681-V684 预留给第一批审查修复）；已核各 worktree、远端分支无 V685 占用。
--   · ⑤ 仅商户管理员可操作：merchant:wallet:payout-account 只授予商户管理员角色（merchant / merchant_admin），
--     服务端再双查 role_key 角色；在途提现引用的账户禁止修改与停用（在途三态 PENDING_REVIEW/APPROVED/PAYING）。
--   · ⑤ 菜单归属：merchant:wallet:payout-account 为 F 功能码挂在 merchant:wallet:view 下（F 码不登菜单）。
--   · ④ 权限：额外退款独立权限 ops:order-correction:refund 只预授超管角色（role_key='admin'）；
--     菜单码 ops:order-correction:list（C 类，path='/order-corrections'）挂在 ops:order:list 同级父菜单下，
--     授予已有 ops:order:list 的角色及 admin；页面 buttons 再按 ops:order-correction:refund /
--     ops:order:cancel / ops:risk:blacklist / ops:order:remind 细门控。
--   · 新表列名用 correction_state 而非 status：避免被 status-enum-parity 的旧口径误判为订单状态族。
--   · 幂等：ADD COLUMN IF NOT EXISTS / CREATE INDEX IF NOT EXISTS / WHERE NOT EXISTS + ON CONFLICT DO NOTHING。
--   · 验证（部署后只读探针）：
--     SELECT column_name FROM information_schema.columns
--      WHERE table_name = 'payout_account' AND column_name = 'client_request_no';
--     SELECT perm_code FROM ops_permission WHERE perm_code LIKE 'ops:order-correction:%'
--        OR perm_code = 'merchant:wallet:payout-account';

ALTER TABLE payout_account
    ADD COLUMN IF NOT EXISTS client_request_no VARCHAR(128);

COMMENT ON COLUMN payout_account.client_request_no IS
    '商户端新增收款账户幂等键（clientRequestNo）；仅用于同主体新增去重，不参与打款';

CREATE UNIQUE INDEX IF NOT EXISTS uk_payout_account_client_request
    ON payout_account (owner_type, owner_id, client_request_no)
    WHERE client_request_no IS NOT NULL;

CREATE TABLE IF NOT EXISTS merchant_order_correction (
    correction_id        BIGSERIAL PRIMARY KEY,
    correction_no        VARCHAR(64)  NOT NULL,
    client_request_no    VARCHAR(128) NOT NULL,
    correction_type      VARCHAR(32)  NOT NULL,
    correction_state     VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    order_id             VARCHAR(64)  NOT NULL,
    session_id           VARCHAR(64),
    merchant_id          VARCHAR(64),
    device_id            VARCHAR(64),
    amount_cents         BIGINT       NOT NULL DEFAULT 0,
    reason_code          VARCHAR(32),
    reason               VARCHAR(256) NOT NULL,
    refund_no            VARCHAR(128),
    result_message       VARCHAR(255),
    operator_id          BIGINT       NOT NULL,
    on_behalf_merchant_id VARCHAR(64),
    error_message        VARCHAR(255),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_merchant_order_correction_type CHECK (
        correction_type IN ('EXTRA_REFUND', 'ORDER_CLOSE', 'BLACKLIST', 'UNPAID_REMIND')
    ),
    CONSTRAINT chk_merchant_order_correction_state CHECK (
        correction_state IN ('PENDING', 'SUCCEEDED', 'FAILED')
    ),
    CONSTRAINT chk_merchant_order_correction_amount CHECK (amount_cents >= 0)
);

COMMENT ON TABLE merchant_order_correction IS
    '商户订单纠错台账（④）：额外退款/关单/拉黑/催缴 的幂等凭据 + 操作人/原因/金额追溯；不改历史结算单';
COMMENT ON COLUMN merchant_order_correction.amount_cents IS '纠错金额（分，整数）；非金额类纠错为 0';
COMMENT ON COLUMN merchant_order_correction.correction_state IS 'PENDING / SUCCEEDED / FAILED（非订单状态机）';
COMMENT ON COLUMN merchant_order_correction.result_message IS '执行结果说明（如催缴渠道返回原文：已发送 / 冷却跳过 / 未绑定微信），不掩盖未送达';

CREATE UNIQUE INDEX IF NOT EXISTS uk_merchant_order_correction_no
    ON merchant_order_correction (correction_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_merchant_order_correction_request_no
    ON merchant_order_correction (client_request_no);
CREATE INDEX IF NOT EXISTS idx_merchant_order_correction_order
    ON merchant_order_correction (order_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_merchant_order_correction_merchant
    ON merchant_order_correction (merchant_id, created_at DESC);

-- ⑤ 商户收款账户管理权限：只授予商户管理员（merchant / merchant_admin）
INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:wallet:view' LIMIT 1),
       'merchant:wallet:payout-account',
       '管理收款账户',
       'F',
       NULL,
       20,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:wallet:payout-account');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key IN ('merchant', 'merchant_admin')
  AND p.perm_code = 'merchant:wallet:payout-account'
ON CONFLICT DO NOTHING;

-- ④ 订单纠错面权限：列表码给现有订单查看角色，额外退款码只给超管（最小权限）
--    菜单挂在 ops:order:list 同级（parent_id=401 交易履约目录），避免 C 菜单嵌套在 C 菜单下不进侧栏
INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT parent_id FROM ops_permission WHERE perm_code = 'ops:order:list' LIMIT 1),
       'ops:order-correction:list',
       '订单纠错',
       'C',
       '/order-corrections',
       15,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:order-correction:list');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:order-correction:list' LIMIT 1),
       'ops:order-correction:refund',
       '订单额外退款',
       'F',
       NULL,
       10,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:order-correction:refund');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_gate
JOIN ops_role_permission rp ON rp.permission_id = p_gate.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:order-correction:list'
WHERE p_gate.perm_code = 'ops:order:list'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_code IN ('ops:order-correction:list', 'ops:order-correction:refund')
ON CONFLICT DO NOTHING;

SELECT setval(
    pg_get_serial_sequence('ops_permission', 'permission_id'),
    GREATEST((SELECT COALESCE(MAX(permission_id), 1) FROM ops_permission), 1)
);
