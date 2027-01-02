-- ============================================================================
-- P0 验收受损数据恢复脚本（2026-12-31 验收 / 复审 P1-9·P1-10·P1-11 / 第三轮 I / 第四轮 H·I）
--
-- **本文件是唯一恢复 SQL 入口**；手册 docs/P0_ACCEPTANCE_RECOVERY_2026-12-31.md 只引用不复制。
--
-- 目录（两段互相独立，可**单独执行**；每段自带 CREATE TEMP，顺序固定为
--       「CREATE TEMP → INSERT 期望（模板已注释，替换成预检真值）→ DO 恢复」）：
--   [A]  受损月结单（P0-1，merchant_settlement_bill）：10 列 primitive 逐列真值回填
--   [A-4] 月结单回滚（脚本化 CAS + 审计；需显式 set_config('p0.rollback_ack', bill_no, true)
--          + 已存在恢复审计 + DO 内复算真值，三道守卫缺一即中止）
--   [B]  异常订单（P0-2，cabinet_order）：状态分支 + HISTORICAL_BASE 标记行 +
--        争议/余额/分账/流水事务内复核
--
-- 执行顺序（同一事务内；DBA/运维审批后手工执行，本批代码不自动执行）：
--   BEGIN;
--   <只跑 [A]：执行 [A-1] 的 CREATE → [A-2] 的 INSERT（填 §2.3 预检真值）→ [A-3] 的 DO>
--   <只跑 [B]：执行 [B-1] 的 CREATE → [B-2] 的 INSERT（填 §3.2 预检真值）→ [B-3] 的 DO>
--   COMMIT;
--   （也可以把要跑的那一段整段贴进 psql；[A] 与 [B] 互不依赖：只跑 [A] 时不要跑 [B] 的 DO，
--     反之亦然——每段只校验自己的期望表，不检查另一段。）
--
-- 回滚（[A-4]，只在确实要撤回已恢复的账单时跑；需显式确认，防整段误贴）：
--   BEGIN;
--     SELECT set_config('p0.rollback_ack', '<bill_no>', true);
--     <[A-1] CREATE → [A-2] INSERT 期望（同一份）→ [A-4] DO>
--   COMMIT;
--
-- ⚠️ 停写与并发锁要求：
--   1) 在**停写窗口**执行（停掉写流量/定时任务），避免恢复期间订单/分账/争议被并发改写；
--   2) 脚本对目标行 `SELECT ... FOR UPDATE` 串行化，并 `set_config('lock_timeout','5s',true)`：
--      5 秒内拿不到行锁即中止（不挂死、不长时间堵业务）；
--   3) 同一事务内执行；任何 RAISE EXCEPTION 都会整笔回滚（数据与审计都不落）。
--
-- 幂等重跑门槛（每次重跑都按同一份期望值 INSERT 后重跑 DO 块）：
--   - 首次：目标行是「受损零值」→ CAS 回填 10 列 + 审计 1 条；
--   - 重跑（上次审计失败/回滚残留）：目标行已是真值 → 只补审计，不改数据；
--   - 重跑（已成功）：数据与审计都在 → 幂等 no-op（不重复写、不报错）；
--   - 其它任何状态（半残值/未知状态）→ 中止，不覆盖。
--   `p0_recovery_expect` 必须**恰 1 行**（钉住单一目标）；多行/0 行一律中止。
-- ============================================================================

-- ============================================================================
-- [A] 受损月结单恢复（P0-1）
-- ============================================================================

-- [A-1] 期望表（CREATE 必须在 INSERT 之前；ON COMMIT DROP ⇒ 与恢复同一事务）
CREATE TEMP TABLE IF NOT EXISTS p0_recovery_expect (
    bill_no                            TEXT PRIMARY KEY,
    merchant_id                        TEXT   NOT NULL,
    period_month                       DATE   NOT NULL,
    operator_id                        BIGINT NOT NULL,
    order_count                        INT    NOT NULL,
    gross_cents                        BIGINT NOT NULL,
    platform_cents                     BIGINT NOT NULL,
    merchant_cents                     BIGINT NOT NULL,
    settled_cents                      BIGINT NOT NULL,
    pending_cents                      BIGINT NOT NULL,
    failed_count                       INT    NOT NULL,
    promotion_discount_cents           BIGINT NOT NULL,
    platform_promotion_discount_cents  BIGINT NOT NULL,
    merchant_promotion_discount_cents  BIGINT NOT NULL
) ON COMMIT DROP;

-- [A-2] 期望值（恰 1 行；把 §2.3 只读预检得到的 10 列真值填进来，operator_id 换成执行人账号）
-- INSERT INTO p0_recovery_expect
--     (bill_no, merchant_id, period_month, operator_id, order_count, gross_cents, platform_cents,
--      merchant_cents, settled_cents, pending_cents, failed_count,
--      promotion_discount_cents, platform_promotion_discount_cents, merchant_promotion_discount_cents)
-- VALUES
--     ('SB202611-203734920585', '203734920585', '2026-11-01', <operator_id>,
--      2, 1300, 10, 550, <settled>, <pending>, <failed>, <promo>, <promo_platform>, <promo_merchant>);

-- [A-3] 恢复（DO）
DO $$
DECLARE
    e                       p0_recovery_expect%ROWTYPE;
    v_bill                  merchant_settlement_bill%ROWTYPE;
    r_order_count           INT;
    r_gross                 BIGINT;
    r_platform              BIGINT;
    r_merchant              BIGINT;
    r_settled               BIGINT;
    r_pending               BIGINT;
    r_failed                INT;
    r_promo                 BIGINT;
    r_promo_platform        BIGINT;
    r_promo_merchant        BIGINT;
    v_from                  TIMESTAMPTZ;
    v_to                    TIMESTAMPTZ;
    v_damaged               BOOLEAN;
    v_restored              BOOLEAN;
    v_rows                  INT;
    v_audit                 INT;
    v_expect_cnt            INT;
    v_adj_cnt               INT;
    v_detail                TEXT;
BEGIN
    PERFORM set_config('lock_timeout', '5s', true);

    SELECT COUNT(*) INTO v_expect_cnt FROM p0_recovery_expect;
    IF v_expect_cnt <> 1 THEN
        RAISE EXCEPTION 'P0-1 恢复中止：p0_recovery_expect 必须恰 1 行（钉住单一目标），实际 % 行',
            v_expect_cnt;
    END IF;
    SELECT * INTO e FROM p0_recovery_expect;

    -- 行锁：同账单并发恢复串行化（第二个会话看到的是已恢复状态 ⇒ 走幂等分支）
    SELECT * INTO v_bill FROM merchant_settlement_bill
     WHERE bill_no = e.bill_no FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'P0-1 恢复中止：账单 % 不存在', e.bill_no;
    END IF;
    IF v_bill.merchant_id IS DISTINCT FROM e.merchant_id
       OR v_bill.period_month IS DISTINCT FROM e.period_month THEN
        RAISE EXCEPTION 'P0-1 恢复中止：账单 % 的商户/账期与期望不符（% / %）',
            e.bill_no, v_bill.merchant_id, v_bill.period_month;
    END IF;
    IF v_bill.status <> 'CONFIRMED' THEN
        RAISE EXCEPTION 'P0-1 恢复中止：账单 % 状态为 %（只处理受损的 CONFIRMED 单）',
            e.bill_no, v_bill.status;
    END IF;
    IF v_bill.confirmed_at IS NULL THEN
        RAISE EXCEPTION 'P0-1 恢复中止：账单 % 为 CONFIRMED 但 confirmed_at 为空（状态可疑，转人工）',
            e.bill_no;
    END IF;
    -- 调整单必须为 0：有调整单说明该账单已进入调整/审批链，恢复前必须人工核对
    SELECT COUNT(*) INTO v_adj_cnt FROM merchant_settlement_bill_adjustment
     WHERE bill_no = e.bill_no;
    IF v_adj_cnt <> 0 THEN
        RAISE EXCEPTION 'P0-1 恢复中止：账单 % 存在 % 条调整单（要求 0；先人工核对调整链再恢复）',
            e.bill_no, v_adj_cnt;
    END IF;

    -- ① DO 内**复算真值**（不信任外部预检；预检后数据变化必须在这里被看见）
    v_from := (e.period_month::timestamp AT TIME ZONE 'Asia/Shanghai');
    v_to   := ((e.period_month + INTERVAL '1 month')::timestamp AT TIME ZONE 'Asia/Shanghai');

    SELECT COUNT(*),
           COALESCE(SUM(s.gross_cents), 0),
           COALESCE(SUM(s.platform_cents), 0),
           COALESCE(SUM(s.merchant_cents), 0),
           COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status, '')) IN ('SUCCESS', 'SETTLED', 'LEDGER_ONLY')
                             THEN s.merchant_cents ELSE 0 END), 0),
           COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status, '')) IN
                                  ('PENDING', 'ACCRUED', 'WECHAT_SUBMITTED', 'SUBMITTED')
                             THEN s.merchant_cents ELSE 0 END), 0),
           COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status, '')) IN ('WECHAT_FAILED', 'FAILED')
                             THEN 1 ELSE 0 END), 0)
      INTO r_order_count, r_gross, r_platform, r_merchant, r_settled, r_pending, r_failed
      FROM order_revenue_split s
      JOIN cabinet_order o ON o.order_id = s.order_id
     WHERE s.merchant_id = e.merchant_id
       AND o.created_at >= v_from AND o.created_at < v_to
       AND UPPER(COALESCE(s.status, '')) NOT IN ('VOIDED', 'REVERSED');

    SELECT COALESCE(SUM(COALESCE(o.activity_discount_cents, 0) + COALESCE(o.coupon_discount_cents, 0)), 0),
           COALESCE(SUM(
               CASE WHEN UPPER(COALESCE(pa.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                    THEN COALESCE(o.activity_discount_cents, 0) ELSE 0 END
             + CASE WHEN UPPER(COALESCE(cd.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                    THEN COALESCE(o.coupon_discount_cents, 0) ELSE 0 END), 0)
      INTO r_promo, r_promo_platform
      FROM cabinet_order o
      LEFT JOIN promotion_activity pa ON pa.activity_id = o.promotion_id
      LEFT JOIN user_coupon uc ON uc.coupon_id = o.coupon_id
      LEFT JOIN coupon_definition cd ON cd.coupon_def_id = uc.coupon_def_id
     WHERE o.created_at >= v_from AND o.created_at < v_to
       AND o.merchant_id = e.merchant_id
       AND EXISTS (SELECT 1 FROM order_revenue_split s
                    WHERE s.order_id = o.order_id
                      AND UPPER(COALESCE(s.status, '')) NOT IN ('VOIDED', 'REVERSED'));
    r_promo_merchant := r_promo - r_promo_platform;

    -- ② 期望值（外部预检）必须与复算真值 10 列逐列一致；任一列不一致 ⇒ 中止（预检过期）
    IF r_order_count      IS DISTINCT FROM e.order_count
       OR r_gross          IS DISTINCT FROM e.gross_cents
       OR r_platform       IS DISTINCT FROM e.platform_cents
       OR r_merchant       IS DISTINCT FROM e.merchant_cents
       OR r_settled        IS DISTINCT FROM e.settled_cents
       OR r_pending        IS DISTINCT FROM e.pending_cents
       OR r_failed         IS DISTINCT FROM e.failed_count
       OR r_promo          IS DISTINCT FROM e.promotion_discount_cents
       OR r_promo_platform IS DISTINCT FROM e.platform_promotion_discount_cents
       OR r_promo_merchant IS DISTINCT FROM e.merchant_promotion_discount_cents THEN
        RAISE EXCEPTION
            'P0-1 恢复中止：账单 % 的期望值与 DO 内复算真值不一致（预检过期或数据已变化）。'
            ' 期望 order_count=% gross=% platform=% merchant=% settled=% pending=% failed=%'
            ' promo=% promo_platform=% promo_merchant=% ；'
            ' 复算 order_count=% gross=% platform=% merchant=% settled=% pending=% failed=%'
            ' promo=% promo_platform=% promo_merchant=%',
            e.bill_no,
            e.order_count, e.gross_cents, e.platform_cents, e.merchant_cents,
            e.settled_cents, e.pending_cents, e.failed_count,
            e.promotion_discount_cents, e.platform_promotion_discount_cents,
            e.merchant_promotion_discount_cents,
            r_order_count, r_gross, r_platform, r_merchant,
            r_settled, r_pending, r_failed,
            r_promo, r_promo_platform, r_promo_merchant;
    END IF;

    -- ③ 状态分支：受损零值 → 回填；已是真值 → 只补审计（幂等）；其它 → 中止
    v_damaged := v_bill.order_count = 0 AND v_bill.gross_cents = 0 AND v_bill.platform_cents = 0
                 AND v_bill.merchant_cents = 0 AND v_bill.settled_cents = 0
                 AND v_bill.pending_cents = 0 AND v_bill.failed_count = 0
                 AND v_bill.promotion_discount_cents = 0
                 AND v_bill.platform_promotion_discount_cents = 0
                 AND v_bill.merchant_promotion_discount_cents = 0;
    v_restored := v_bill.order_count = e.order_count AND v_bill.gross_cents = e.gross_cents
                 AND v_bill.platform_cents = e.platform_cents AND v_bill.merchant_cents = e.merchant_cents
                 AND v_bill.settled_cents = e.settled_cents AND v_bill.pending_cents = e.pending_cents
                 AND v_bill.failed_count = e.failed_count
                 AND v_bill.promotion_discount_cents = e.promotion_discount_cents
                 AND v_bill.platform_promotion_discount_cents = e.platform_promotion_discount_cents
                 AND v_bill.merchant_promotion_discount_cents = e.merchant_promotion_discount_cents;

    IF v_damaged THEN
        -- CAS 仅命中受损零值行（10 列全 0）；0 行或多行都中止
        UPDATE merchant_settlement_bill
           SET order_count = r_order_count,
               gross_cents = r_gross,
               platform_cents = r_platform,
               merchant_cents = r_merchant,
               settled_cents = r_settled,
               pending_cents = r_pending,
               failed_count = r_failed,
               promotion_discount_cents = r_promo,
               platform_promotion_discount_cents = r_promo_platform,
               merchant_promotion_discount_cents = r_promo_merchant
         WHERE bill_no = e.bill_no
           AND status = 'CONFIRMED'
           AND order_count = 0 AND gross_cents = 0 AND platform_cents = 0 AND merchant_cents = 0
           AND settled_cents = 0 AND pending_cents = 0 AND failed_count = 0
           AND promotion_discount_cents = 0 AND platform_promotion_discount_cents = 0
           AND merchant_promotion_discount_cents = 0;
        GET DIAGNOSTICS v_rows = ROW_COUNT;
        IF v_rows <> 1 THEN
            RAISE EXCEPTION 'P0-1 恢复中止：账单 % 回填命中 % 行（期望 1），整笔回滚',
                e.bill_no, v_rows;
        END IF;
    ELSIF v_restored THEN
        -- 已是真值：幂等重放（上次审计缺失/回滚残留）——只补审计，不再改数据
        NULL;
    ELSE
        RAISE EXCEPTION
            'P0-1 恢复中止：账单 % 既不是受损零值、也不是期望真值（拒绝覆盖未知状态）：'
            ' 当前 order_count=% gross=% platform=% merchant=% settled=% pending=% failed=%'
            ' promo=% promo_platform=% promo_merchant=%',
            e.bill_no, v_bill.order_count, v_bill.gross_cents, v_bill.platform_cents,
            v_bill.merchant_cents, v_bill.settled_cents, v_bill.pending_cents, v_bill.failed_count,
            v_bill.promotion_discount_cents, v_bill.platform_promotion_discount_cents,
            v_bill.merchant_promotion_discount_cents;
    END IF;

    -- ④ 审计：幂等键 = action + target_type + target_id + operator_id + detail（全字段一致才算已记）
    v_detail := 'P0-1 受损月结单恢复：DO 内复算真值并与期望 10 列逐列一致后回填 '
             || '(order_count=' || r_order_count || ',gross=' || r_gross
             || ',platform=' || r_platform || ',merchant=' || r_merchant
             || ',settled=' || r_settled || ',pending=' || r_pending
             || ',failed=' || r_failed || ',promo=' || r_promo
             || ',promo_platform=' || r_promo_platform || ',promo_merchant=' || r_promo_merchant
             || ')；脚本 scripts/sql/p0_acceptance_recovery_20261231.sql';
    INSERT INTO admin_audit_log (operator_id, action, target_type, target_id, detail)
    SELECT e.operator_id, 'RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE',
           'MERCHANT_SETTLEMENT_BILL', e.bill_no, v_detail
     WHERE NOT EXISTS (
         SELECT 1 FROM admin_audit_log
          WHERE action = 'RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE'
            AND target_type = 'MERCHANT_SETTLEMENT_BILL'
            AND target_id = e.bill_no
            AND operator_id = e.operator_id
            AND detail = v_detail);
    GET DIAGNOSTICS v_audit = ROW_COUNT;
    IF v_audit <> 1 THEN
        -- 0 行：要么同键审计已存在（幂等重放），要么写失败 —— 必须再确认一次
        IF NOT EXISTS (
            SELECT 1 FROM admin_audit_log
             WHERE action = 'RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE'
               AND target_type = 'MERCHANT_SETTLEMENT_BILL'
               AND target_id = e.bill_no
               AND operator_id = e.operator_id
               AND detail = v_detail) THEN
            RAISE EXCEPTION 'P0-1 恢复中止：账单 % 审计写入 % 行（期望 1），且同键审计不存在',
                e.bill_no, v_audit;
        END IF;
    END IF;
END $$;

-- [A-4] 回滚（脚本化 CAS + 审计；只在**已执行 [A-3] 且确实要撤回**时跑；同一事务、同一份期望表）
--
-- 守卫（2027-01-02 复审 H）：
--   ① **显式确认**：本段默认**不会**执行——必须手工先跑一行
--      SELECT set_config('p0.rollback_ack', '<bill_no>', true);
--      否则本 DO 直接 RAISE EXCEPTION（整段误贴「恢复+回滚」会整笔中止，不会静默恢复后又撤回）。
--   ② **绑定恢复审计**：admin_audit_log 里必须存在本账单的 RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE
--      （同 target_type/target_id/operator_id）——对「从未受损、本就正确的 CONFIRMED 单」跑本段
--      会因没有恢复审计而拒绝，**不清零、不写审计**。
--   ③ **DO 内复算真值**：与 [A-3] 同一段复算 SQL，要求「当前 10 列 == 复算真值 == 期望值」，
--      不复算直接信任当前列会把恢复后又被改过/被别的链路动过的账单清零。
DO $$
DECLARE
    e                       p0_recovery_expect%ROWTYPE;
    v_bill                  merchant_settlement_bill%ROWTYPE;
    v_ack                   TEXT;
    v_restore_audit         INT;
    v_expect_cnt            INT;
    v_rows                  INT;
    v_audit                 INT;
    v_detail                TEXT;
    r_order_count           INT;
    r_gross                 BIGINT;
    r_platform              BIGINT;
    r_merchant              BIGINT;
    r_settled               BIGINT;
    r_pending               BIGINT;
    r_failed                INT;
    r_promo                 BIGINT;
    r_promo_platform        BIGINT;
    r_promo_merchant        BIGINT;
    v_from                  TIMESTAMPTZ;
    v_to                    TIMESTAMPTZ;
BEGIN
    PERFORM set_config('lock_timeout', '5s', true);

    SELECT COUNT(*) INTO v_expect_cnt FROM p0_recovery_expect;
    IF v_expect_cnt <> 1 THEN
        RAISE EXCEPTION 'P0-1 回滚中止：p0_recovery_expect 必须恰 1 行，实际 % 行', v_expect_cnt;
    END IF;
    SELECT * INTO e FROM p0_recovery_expect;

    -- ① 显式确认守卫（防「恢复段 + 回滚段整段误贴」导致恢复后立刻被撤回）
    v_ack := COALESCE(current_setting('p0.rollback_ack', true), '');
    IF v_ack IS DISTINCT FROM e.bill_no THEN
        RAISE EXCEPTION
            'P0-1 回滚中止：未收到显式确认（要求会话先执行 '
            'SELECT set_config(''p0.rollback_ack'', ''%'', true)；当前 p0.rollback_ack=%）',
            e.bill_no, v_ack;
    END IF;

    -- ② 绑定恢复审计：没有 RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE 就不允许回滚
    --    （对「从未受损、本就正确的 CONFIRMED 单」跑本段 ⇒ 在这里被拒，不清零、不写审计）
    SELECT COUNT(*) INTO v_restore_audit FROM admin_audit_log
     WHERE action = 'RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE'
       AND target_type = 'MERCHANT_SETTLEMENT_BILL'
       AND target_id = e.bill_no
       AND operator_id = e.operator_id;
    IF v_restore_audit = 0 THEN
        RAISE EXCEPTION
            'P0-1 回滚中止：账单 % 没有 RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE 恢复审计'
            '（operator_id=%）——从未恢复过的账单不得回滚清零',
            e.bill_no, e.operator_id;
    END IF;

    SELECT * INTO v_bill FROM merchant_settlement_bill
     WHERE bill_no = e.bill_no FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'P0-1 回滚中止：账单 % 不存在', e.bill_no;
    END IF;
    IF v_bill.status <> 'CONFIRMED' OR v_bill.confirmed_at IS NULL THEN
        RAISE EXCEPTION 'P0-1 回滚中止：账单 % 状态/confirmed_at 异常（status=% confirmed_at=%）',
            e.bill_no, v_bill.status, v_bill.confirmed_at;
    END IF;
    IF v_bill.merchant_id IS DISTINCT FROM e.merchant_id
       OR v_bill.period_month IS DISTINCT FROM e.period_month THEN
        RAISE EXCEPTION 'P0-1 回滚中止：账单 % 的商户/账期与期望不符（% / %）',
            e.bill_no, v_bill.merchant_id, v_bill.period_month;
    END IF;

    -- ③ DO 内复算真值（与 [A-3] 同一段 SQL；不信任当前列，也不信任外部预检）
    v_from := (e.period_month::timestamp AT TIME ZONE 'Asia/Shanghai');
    v_to   := ((e.period_month + INTERVAL '1 month')::timestamp AT TIME ZONE 'Asia/Shanghai');
    SELECT COUNT(*),
           COALESCE(SUM(s.gross_cents), 0),
           COALESCE(SUM(s.platform_cents), 0),
           COALESCE(SUM(s.merchant_cents), 0),
           COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status, '')) IN ('SUCCESS', 'SETTLED', 'LEDGER_ONLY')
                             THEN s.merchant_cents ELSE 0 END), 0),
           COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status, '')) IN
                                  ('PENDING', 'ACCRUED', 'WECHAT_SUBMITTED', 'SUBMITTED')
                             THEN s.merchant_cents ELSE 0 END), 0),
           COALESCE(SUM(CASE WHEN UPPER(COALESCE(s.status, '')) IN ('WECHAT_FAILED', 'FAILED')
                             THEN 1 ELSE 0 END), 0)
      INTO r_order_count, r_gross, r_platform, r_merchant, r_settled, r_pending, r_failed
      FROM order_revenue_split s
      JOIN cabinet_order o ON o.order_id = s.order_id
     WHERE s.merchant_id = e.merchant_id
       AND o.created_at >= v_from AND o.created_at < v_to
       AND UPPER(COALESCE(s.status, '')) NOT IN ('VOIDED', 'REVERSED');

    SELECT COALESCE(SUM(COALESCE(o.activity_discount_cents, 0) + COALESCE(o.coupon_discount_cents, 0)), 0),
           COALESCE(SUM(
               CASE WHEN UPPER(COALESCE(pa.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                    THEN COALESCE(o.activity_discount_cents, 0) ELSE 0 END
             + CASE WHEN UPPER(COALESCE(cd.cost_bearer, 'MERCHANT')) = 'PLATFORM'
                    THEN COALESCE(o.coupon_discount_cents, 0) ELSE 0 END), 0)
      INTO r_promo, r_promo_platform
      FROM cabinet_order o
      LEFT JOIN promotion_activity pa ON pa.activity_id = o.promotion_id
      LEFT JOIN user_coupon uc ON uc.coupon_id = o.coupon_id
      LEFT JOIN coupon_definition cd ON cd.coupon_def_id = uc.coupon_def_id
     WHERE o.created_at >= v_from AND o.created_at < v_to
       AND o.merchant_id = e.merchant_id
       AND EXISTS (SELECT 1 FROM order_revenue_split s
                    WHERE s.order_id = o.order_id
                      AND UPPER(COALESCE(s.status, '')) NOT IN ('VOIDED', 'REVERSED'));
    r_promo_merchant := r_promo - r_promo_platform;

    IF r_order_count      IS DISTINCT FROM e.order_count
       OR r_gross          IS DISTINCT FROM e.gross_cents
       OR r_platform       IS DISTINCT FROM e.platform_cents
       OR r_merchant       IS DISTINCT FROM e.merchant_cents
       OR r_settled        IS DISTINCT FROM e.settled_cents
       OR r_pending        IS DISTINCT FROM e.pending_cents
       OR r_failed         IS DISTINCT FROM e.failed_count
       OR r_promo          IS DISTINCT FROM e.promotion_discount_cents
       OR r_promo_platform IS DISTINCT FROM e.platform_promotion_discount_cents
       OR r_promo_merchant IS DISTINCT FROM e.merchant_promotion_discount_cents THEN
        RAISE EXCEPTION
            'P0-1 回滚中止：账单 % 的期望值与 DO 内复算真值不一致（数据已变化，拒绝回滚）',
            e.bill_no;
    END IF;

    -- ④ 只允许从「恢复后的真值」回滚（CAS：当前 10 列 == 复算真值 == 期望值）
    IF v_bill.order_count <> r_order_count OR v_bill.gross_cents <> r_gross
       OR v_bill.platform_cents <> r_platform OR v_bill.merchant_cents <> r_merchant
       OR v_bill.settled_cents <> r_settled OR v_bill.pending_cents <> r_pending
       OR v_bill.failed_count <> r_failed
       OR v_bill.promotion_discount_cents <> r_promo
       OR v_bill.platform_promotion_discount_cents <> r_promo_platform
       OR v_bill.merchant_promotion_discount_cents <> r_promo_merchant THEN
        RAISE EXCEPTION
            'P0-1 回滚中止：账单 % 当前 10 列不是恢复后的真值（拒绝回滚未知状态）',
            e.bill_no;
    END IF;

    UPDATE merchant_settlement_bill
       SET order_count = 0, gross_cents = 0, platform_cents = 0, merchant_cents = 0,
           settled_cents = 0, pending_cents = 0, failed_count = 0,
           promotion_discount_cents = 0, platform_promotion_discount_cents = 0,
           merchant_promotion_discount_cents = 0
     WHERE bill_no = e.bill_no
       AND status = 'CONFIRMED'
       AND order_count = r_order_count AND gross_cents = r_gross
       AND platform_cents = r_platform AND merchant_cents = r_merchant
       AND settled_cents = r_settled AND pending_cents = r_pending
       AND failed_count = r_failed
       AND promotion_discount_cents = r_promo
       AND platform_promotion_discount_cents = r_promo_platform
       AND merchant_promotion_discount_cents = r_promo_merchant;
    GET DIAGNOSTICS v_rows = ROW_COUNT;
    IF v_rows <> 1 THEN
        RAISE EXCEPTION 'P0-1 回滚中止：账单 % CAS 命中 % 行（期望 1），整笔回滚', e.bill_no, v_rows;
    END IF;

    v_detail := 'P0-1 受损月结单回滚：按 [A-4] 脚本化 CAS 把 10 列回退为零值'
             || '（原真值 order_count=' || r_order_count || ',gross=' || r_gross
             || ',platform=' || r_platform || ',merchant=' || r_merchant || '）'
             || '；脚本 scripts/sql/p0_acceptance_recovery_20261231.sql';
    INSERT INTO admin_audit_log (operator_id, action, target_type, target_id, detail)
    SELECT e.operator_id, 'RECOVERY_P0_1_ROLLBACK', 'MERCHANT_SETTLEMENT_BILL', e.bill_no, v_detail
     WHERE NOT EXISTS (
         SELECT 1 FROM admin_audit_log
          WHERE action = 'RECOVERY_P0_1_ROLLBACK'
            AND target_type = 'MERCHANT_SETTLEMENT_BILL'
            AND target_id = e.bill_no
            AND operator_id = e.operator_id
            AND detail = v_detail);
    GET DIAGNOSTICS v_audit = ROW_COUNT;
    IF v_audit <> 1 THEN
        IF NOT EXISTS (
            SELECT 1 FROM admin_audit_log
             WHERE action = 'RECOVERY_P0_1_ROLLBACK'
               AND target_type = 'MERCHANT_SETTLEMENT_BILL'
               AND target_id = e.bill_no
               AND operator_id = e.operator_id
               AND detail = v_detail) THEN
            RAISE EXCEPTION 'P0-1 回滚中止：账单 % 回滚审计写入 % 行（期望 1）', e.bill_no, v_audit;
        END IF;
    END IF;
END $$;

-- ============================================================================
-- [B] 异常订单恢复（P0-2）
--
-- 场景：历史已付单（paid_amount_cents=300，无 payment_operation 流水）被消费者撤回争议后
-- 被错置成 PENDING（待支付）；现按「撤回 RESOLVED + CONSUMER_WITHDRAWN:PAID」恢复 PAID，
-- 并**物化 HISTORICAL_BASE 标记行**（把「无流水的 300 已付基数」变成可核验的显式来源，
-- 之后 finalize/收口不再靠冻结实收自证；标记行不进任何金额口径）。
--
-- 复核（全部在事务内做，任一不符即 RAISE EXCEPTION 整笔回滚）：
--   1) 订单 total/paid/refunded 必须等于期望值；且 paid − refunded ≥ total（付足）；
--      refunded 必须为 0（已退款单不走本恢复）；
--   2) 争议单必须同 session、RESOLVED 且备注含**精确 token** CONSUMER_WITHDRAWN:PAID；
--   3) 订单不得已有真实流水（CHARGE/ADJUST_CHARGE/PREAUTH_CAPTURE/REFUND）——否则
--      HISTORICAL_BASE 会双算，拒绝恢复；
--   4) base_cents 必须 > 0 且 = paid − refunded（不得传 0 绕过物化）；
--   5) user_account.balance_cents 必须等于期望值（一字不动）；
--   6) order_revenue_split 非冲正行数/毛额/平台额/商户额/状态集 必须等于期望值；
--   7) 状态分支：PENDING → 恢复 PAID；已是 PAID → 只补标记/审计（幂等）；其它状态 → 中止；
--   8) 标记行已存在时必须**全字段一致**（operation_id/order_id/operation_type/amount_cents/
--      channel/status/idempotency_key/reason）。
-- ============================================================================

-- [B-1] 期望表（CREATE 必须在 INSERT 之前；与 [A] 独立，可单独执行）
CREATE TEMP TABLE IF NOT EXISTS p0_order_recovery_expect (
    order_id                      TEXT   PRIMARY KEY,
    operator_id                   BIGINT NOT NULL,
    dispute_ticket_id             TEXT   NOT NULL,
    total_amount_cents            INT    NOT NULL,
    paid_amount_cents             INT    NOT NULL,
    refunded_cents                INT    NOT NULL,
    base_cents                    INT    NOT NULL,
    expect_balance_cents          BIGINT NOT NULL,
    expect_split_count            INT    NOT NULL,
    expect_split_gross_cents      BIGINT NOT NULL,
    expect_split_platform_cents   BIGINT NOT NULL,
    expect_split_merchant_cents   BIGINT NOT NULL,
    expect_split_status           TEXT   NOT NULL
) ON COMMIT DROP;

-- [B-2] 期望值（恰 1 行；填 §3.2 只读预检值；expect_split_status 为逗号分隔的升序状态集，如 'ACCRUED'）
-- INSERT INTO p0_order_recovery_expect
--     (order_id, operator_id, dispute_ticket_id, total_amount_cents, paid_amount_cents,
--      refunded_cents, base_cents, expect_balance_cents, expect_split_count,
--      expect_split_gross_cents, expect_split_platform_cents, expect_split_merchant_cents,
--      expect_split_status)
-- VALUES
--     ('1796702067410215761351', <operator_id>, '1798696200623886532678', 300, 300, 0, 300,
--      1000, 1, 300, 30, 270, 'ACCRUED');

-- [B-3] 恢复（DO）
DO $$
DECLARE
    e              p0_order_recovery_expect%ROWTYPE;
    v_order        cabinet_order%ROWTYPE;
    v_ticket       dispute_ticket%ROWTYPE;
    v_balance      BIGINT;
    s_count        INT;
    s_gross        BIGINT;
    s_platform     BIGINT;
    s_merchant     BIGINT;
    s_status       TEXT;
    v_ledger       INT;
    v_ledger_types TEXT;
    v_base_cnt     INT;
    v_expect_cnt   INT;
    v_rows         INT;
    v_audit        INT;
    v_base_idem    TEXT;
    v_base         payment_operation%ROWTYPE;
    v_detail       TEXT;
    v_reason       TEXT;
BEGIN
    PERFORM set_config('lock_timeout', '5s', true);

    SELECT COUNT(*) INTO v_expect_cnt FROM p0_order_recovery_expect;
    IF v_expect_cnt <> 1 THEN
        RAISE EXCEPTION 'P0-2 恢复中止：p0_order_recovery_expect 必须恰 1 行（钉住单一目标），实际 % 行',
            v_expect_cnt;
    END IF;
    SELECT * INTO e FROM p0_order_recovery_expect;

    IF e.base_cents <= 0 THEN
        RAISE EXCEPTION 'P0-2 恢复中止：订单 % 的 base_cents=% 必须 > 0（传 0 会跳过 HISTORICAL_BASE 物化，属绕过）',
            e.order_id, e.base_cents;
    END IF;

    -- 行锁：同订单并发恢复串行化
    SELECT * INTO v_order FROM cabinet_order WHERE order_id = e.order_id FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'P0-2 恢复中止：订单 % 不存在', e.order_id;
    END IF;

    -- ① 金额复核 + 付足 + 未退款
    IF v_order.total_amount_cents <> e.total_amount_cents
       OR v_order.paid_amount_cents <> e.paid_amount_cents
       OR v_order.refunded_cents <> e.refunded_cents THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 金额与期望不符（当前 total=% paid=% refunded=% ；'
            '期望 total=% paid=% refunded=%）',
            e.order_id, v_order.total_amount_cents, v_order.paid_amount_cents,
            v_order.refunded_cents, e.total_amount_cents, e.paid_amount_cents, e.refunded_cents;
    END IF;
    IF v_order.refunded_cents <> 0 THEN
        RAISE EXCEPTION 'P0-2 恢复中止：订单 % 已退款 % 分（已退款单不走本恢复，转人工）',
            e.order_id, v_order.refunded_cents;
    END IF;
    IF v_order.paid_amount_cents - v_order.refunded_cents < v_order.total_amount_cents THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 未付足（paid=% − refunded=% < total=%），不得恢复为 PAID',
            e.order_id, v_order.paid_amount_cents, v_order.refunded_cents, v_order.total_amount_cents;
    END IF;
    -- base 真值必须等于实际已付净额（不得传一个和订单不符的基数）
    IF e.base_cents <> v_order.paid_amount_cents - v_order.refunded_cents THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 的 base_cents=% 与 paid−refunded=% 不一致',
            e.order_id, e.base_cents, v_order.paid_amount_cents - v_order.refunded_cents;
    END IF;

    -- ② 争议复核：同 session + RESOLVED + 备注精确 token CONSUMER_WITHDRAWN:PAID
    SELECT * INTO v_ticket FROM dispute_ticket WHERE ticket_id = e.dispute_ticket_id FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'P0-2 恢复中止：争议单 % 不存在', e.dispute_ticket_id;
    END IF;
    IF v_ticket.session_id IS DISTINCT FROM v_order.session_id THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：争议单 % 的 session=% 与订单 % 的 session=% 不一致（绑错单）',
            e.dispute_ticket_id, v_ticket.session_id, e.order_id, v_order.session_id;
    END IF;
    IF v_ticket.status <> 'RESOLVED'
       OR COALESCE(v_ticket.operator_note, '') !~ '(^| \| )CONSUMER_WITHDRAWN:PAID( \||$)' THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：争议单 % 不是 RESOLVED/CONSUMER_WITHDRAWN:PAID（status=% note=%）',
            e.dispute_ticket_id, v_ticket.status, v_ticket.operator_note;
    END IF;

-- ③ 既有流水：**查该订单全部 payment_operation 按 type/status 分类**（2027-01-02 复审 I）
--    · 除 HISTORICAL_BASE 之外的**任何** operation_type/status 一律算「已有资金流水或未收口痕迹」
--      ⇒ 中止：CHARGE/COMPLETED、CHARGE/CHARGE_PENDING（在途）、CHARGE/FINALIZED（渠道已扣本地无账）、
--      CHARGE/FINALIZED 痕迹、REFUND/COMPLETED、REFUND/REFUND_INITIATED、REFUND/REFUND_PROCESSING、
--      REFUND/REFUND_FAILED … 全都阻断（再写 HISTORICAL_BASE 会与渠道流水双算：独立毛额 600、
--      有效实收超应付、还可再退 300）。
--    · HISTORICAL_BASE 标记行：**任何幂等键至多 1 行**（异键第二行会把基数累加成 600），
--      且全字段必须与期望一致。
    SELECT COUNT(*),
           COALESCE(string_agg(DISTINCT UPPER(COALESCE(operation_type, '')) || '/'
                               || UPPER(COALESCE(status, '')), ',' ORDER BY UPPER(COALESCE(operation_type, ''))
                               || '/' || UPPER(COALESCE(status, ''))), '')
      INTO v_ledger, v_ledger_types
      FROM payment_operation
     WHERE order_id = e.order_id
       AND UPPER(COALESCE(operation_type, '')) <> 'HISTORICAL_BASE';
    IF v_ledger <> 0 THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 已有 % 条非 HISTORICAL_BASE 的 payment_operation 记录（%），'
            '再写 HISTORICAL_BASE 会双算，转人工',
            e.order_id, v_ledger, v_ledger_types;
    END IF;

    SELECT COUNT(*) INTO v_base_cnt FROM payment_operation
     WHERE order_id = e.order_id
       AND UPPER(COALESCE(operation_type, '')) = 'HISTORICAL_BASE';
    IF v_base_cnt > 1 THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 已有 % 条 HISTORICAL_BASE 标记行（任何幂等键至多 1 行；'
            '多行会把历史基数重复累加），转人工',
            e.order_id, v_base_cnt;
    END IF;
    v_reason := 'P0-2 恢复：历史无流水已付基数（人工核验补记；按撤回 RESOLVED/CONSUMER_WITHDRAWN:PAID）';
    v_base_idem := 'HISTORICAL_BASE:' || e.order_id;
    IF v_base_cnt = 1 THEN
        -- 已存在（不论幂等键）：必须与期望**全字段一致**（防同键异值/异键重复/被改过的历史残留）
        SELECT * INTO v_base FROM payment_operation
         WHERE order_id = e.order_id
           AND UPPER(COALESCE(operation_type, '')) = 'HISTORICAL_BASE';
        IF v_base.operation_id IS DISTINCT FROM ('HBASE-' || e.order_id)
           OR v_base.order_id IS DISTINCT FROM e.order_id
           OR v_base.operation_type IS DISTINCT FROM 'HISTORICAL_BASE'
           OR v_base.amount_cents IS DISTINCT FROM e.base_cents
           OR COALESCE(v_base.channel, '') <> 'HISTORICAL'
           OR v_base.status IS DISTINCT FROM 'COMPLETED'
           OR v_base.idempotency_key IS DISTINCT FROM v_base_idem
           OR COALESCE(v_base.reason, '') <> v_reason THEN
            RAISE EXCEPTION
                'P0-2 恢复中止：订单 % 已有 HISTORICAL_BASE 标记行但与期望不一致'
                '（op=% type=% amount=% channel=% status=% idem=% reason=%）',
                e.order_id, v_base.operation_id, v_base.operation_type, v_base.amount_cents,
                v_base.channel, v_base.status, v_base.idempotency_key, v_base.reason;
        END IF;
    END IF;

    -- ④ 余额复核：恢复前后必须一字不动
    SELECT balance_cents INTO v_balance FROM user_account WHERE user_id = v_order.user_id;
    IF v_balance IS NULL OR v_balance <> e.expect_balance_cents THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：用户 % 余额 % 与期望 % 不符（恢复不得动余额；先核对是否被扣/充）',
            v_order.user_id, v_balance, e.expect_balance_cents;
    END IF;

    -- ⑤ 分账复核：行数/毛额/平台额/商户额/状态集必须与期望一致（不新增、不冲正）
    SELECT COUNT(*), COALESCE(SUM(gross_cents), 0), COALESCE(SUM(platform_cents), 0),
           COALESCE(SUM(merchant_cents), 0),
           COALESCE(string_agg(DISTINCT UPPER(COALESCE(status, '')), ',' ORDER BY UPPER(COALESCE(status, ''))), '')
      INTO s_count, s_gross, s_platform, s_merchant, s_status
      FROM order_revenue_split
     WHERE order_id = e.order_id
       AND UPPER(COALESCE(status, '')) NOT IN ('VOIDED', 'REVERSED');
    IF s_count <> e.expect_split_count OR s_gross <> e.expect_split_gross_cents
       OR s_platform <> e.expect_split_platform_cents
       OR s_merchant <> e.expect_split_merchant_cents
       OR s_status <> UPPER(e.expect_split_status) THEN
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 分账与期望不符（当前 行数=% gross=% platform=% merchant=% status=% ；'
            '期望 行数=% gross=% platform=% merchant=% status=%）',
            e.order_id, s_count, s_gross, s_platform, s_merchant, s_status,
            e.expect_split_count, e.expect_split_gross_cents, e.expect_split_platform_cents,
            e.expect_split_merchant_cents, UPPER(e.expect_split_status);
    END IF;

    -- ⑥ 状态分支：PENDING（受损）→ 恢复 PAID；PAID（已恢复）→ 幂等；其它 → 中止
    IF v_order.status = 'PENDING' THEN
        UPDATE cabinet_order
           SET status = 'PAID',
               updated_at = NOW()
         WHERE order_id = e.order_id
           AND status = 'PENDING'
           AND total_amount_cents = e.total_amount_cents
           AND paid_amount_cents = e.paid_amount_cents
           AND refunded_cents = e.refunded_cents;
        GET DIAGNOSTICS v_rows = ROW_COUNT;
        IF v_rows <> 1 THEN
            RAISE EXCEPTION 'P0-2 恢复中止：订单 % 状态回填命中 % 行（期望 1），整笔回滚',
                e.order_id, v_rows;
        END IF;
    ELSIF v_order.status = 'PAID' THEN
        -- 已是 PAID：幂等重放（上次审计/标记行缺失时补），不改金额/状态
        NULL;
    ELSE
        RAISE EXCEPTION
            'P0-2 恢复中止：订单 % 状态为 %（只处理 PENDING 受损单或已恢复的 PAID 单）',
            e.order_id, v_order.status;
    END IF;

    -- ⑦ 物化 HISTORICAL_BASE 标记行（幂等键 HISTORICAL_BASE:<orderId>；不进任何金额口径）
    --    ③ 已保证：本订单 HISTORICAL_BASE 行 0 或 1 条，且 1 条时全字段与期望一致
    IF v_base_cnt = 0 THEN
        INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents,
                                       channel, status, idempotency_key, reason)
        VALUES ('HBASE-' || e.order_id, e.order_id, 'HISTORICAL_BASE', e.base_cents,
                'HISTORICAL', 'COMPLETED', v_base_idem, v_reason);
        GET DIAGNOSTICS v_rows = ROW_COUNT;
        IF v_rows <> 1 THEN
            RAISE EXCEPTION 'P0-2 恢复中止：订单 % 的 HISTORICAL_BASE 标记行写入 % 行（期望 1），整笔回滚',
                e.order_id, v_rows;
        END IF;
    END IF;

    -- ⑧ 审计：幂等键 = action + target_type + target_id + operator_id + detail
    v_detail := 'P0-2 异常单恢复：paid_amount_cents=' || e.paid_amount_cents
             || ' 已付事实、无 payment_operation 流水；按撤回 RESOLVED/CONSUMER_WITHDRAWN:PAID 恢复 PAID，'
             || '物化 HISTORICAL_BASE=' || e.base_cents || ' 标记行，未调 /pay、未改余额（'
             || e.expect_balance_cents || '）/分账；脚本 scripts/sql/p0_acceptance_recovery_20261231.sql';
    INSERT INTO admin_audit_log (operator_id, action, target_type, target_id, detail)
    SELECT e.operator_id, 'RECOVERY_P0_2_ORDER_PAID_FACT', 'ORDER', e.order_id, v_detail
     WHERE NOT EXISTS (
         SELECT 1 FROM admin_audit_log
          WHERE action = 'RECOVERY_P0_2_ORDER_PAID_FACT'
            AND target_type = 'ORDER'
            AND target_id = e.order_id
            AND operator_id = e.operator_id
            AND detail = v_detail);
    GET DIAGNOSTICS v_audit = ROW_COUNT;
    IF v_audit <> 1 THEN
        IF NOT EXISTS (
            SELECT 1 FROM admin_audit_log
             WHERE action = 'RECOVERY_P0_2_ORDER_PAID_FACT'
               AND target_type = 'ORDER'
               AND target_id = e.order_id
               AND operator_id = e.operator_id
               AND detail = v_detail) THEN
            RAISE EXCEPTION 'P0-2 恢复中止：订单 % 审计写入 % 行（期望 1），且同键审计不存在',
                e.order_id, v_audit;
        END IF;
    END IF;
END $$;
