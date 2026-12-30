#!/usr/bin/env node
/**
 * check-system-config-fund-ceilings 的负向夹具（MA-292，2026-11-15；
 * 2026-12-24 同步 Map.ofEntries 47 条真实形态 + 新增条目负向断言）。
 *
 *   node scripts/check-system-config-fund-ceilings.test.mjs
 */
import assert from 'node:assert/strict';
import { fundCeilingProblems } from './check-system-config-fund-ceilings.mjs';

const TAG = '[check-system-config-fund-ceilings.test]';
let checks = 0;

function check(name, fn) {
  fn();
  checks += 1;
  console.log(`  ✓ ${name}`);
}

const REAL_SRC = `
    static final java.util.Set<String> FUND_GUARDED_KEYS = java.util.Set.of(
            REFUND_SELF_MAX_CENTS, RECHARGE_MAX_CENTS,
            CHECKOUT_PREAUTH_CENTS);

    static final java.util.Map<String, Long> FUND_KEY_CEILINGS = java.util.Map.ofEntries(
            java.util.Map.entry(MERCHANT_WITHDRAW_FEE_BPS, (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX),
            java.util.Map.entry(LINE_WITHDRAW_FEE_BPS, (long) CommissionParamBounds.WITHDRAW_FEE_BPS_MAX),
            java.util.Map.entry(BALANCE_REFUND_MAX_CENTS, (long) CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING),
            java.util.Map.entry(BALANCE_REFUND_MIN_CENTS, (long) CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING),
            java.util.Map.entry(CHECKOUT_PREAUTH_CENTS, (long) CommissionParamBounds.PREAUTH_CENTS_CEILING),
            java.util.Map.entry(PROFIT_SHARING_RECEIVER_MAX_PERCENT, 100L),
            java.util.Map.entry(PLATFORM_COMMISSION_RATE_BPS, 10_000L),
            java.util.Map.entry(RECHARGE_BONUS_PERCENT, 100L),
            java.util.Map.entry(PRICING_CLEARANCE_DISCOUNT_PERCENT, 99L),
            java.util.Map.entry(PRICING_TIME_WINDOW_DISCOUNT_PERCENT, 99L),
            java.util.Map.entry(PRICING_CLEARANCE_STOCK_AGE_DAYS, 3650L),
            java.util.Map.entry(PRICING_TIME_WINDOW_START_HOUR, 23L),
            java.util.Map.entry(PRICING_TIME_WINDOW_END_HOUR, 23L),
            java.util.Map.entry(REFUND_SELF_RISK_MAX_RATIO_PERCENT, 100L),
            java.util.Map.entry(FUND_CHANNEL_FEE_BPS, 1000L),
            java.util.Map.entry(SMS_DELIVERY_PROBE_FAIL_ALERT_PERCENT, 100L),
            java.util.Map.entry(PROMOTION_ALL_SCOPE_MAX_DISCOUNT_BPS, 9_999L),
            java.util.Map.entry(PROMOTION_DAILY_DISCOUNT_CAP_CENTS, 100_000_000L),
            java.util.Map.entry(SMS_GLOBAL_DAILY_LIMIT, 1_000_000L),
            java.util.Map.entry(SMS_IP_HOURLY_LIMIT, 10_000L),
            java.util.Map.entry(SMS_IP_DAILY_LIMIT, 100_000L),
            java.util.Map.entry(SMS_QUOTA_WARN_PERCENT, 100L),
            java.util.Map.entry(RECOGNITION_IMAGE_RETENTION_DAYS, 3650L),
            java.util.Map.entry(MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES, 1440L),
            java.util.Map.entry(MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES, 10080L),
            java.util.Map.entry(MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT, 10L),
            java.util.Map.entry(MERCHANT_SLOW_MOVER_COVER_DAYS, 3650L),
            java.util.Map.entry(CS_MONEY_SINGLE_LIMIT_CENTS, 1_000_000L),
            java.util.Map.entry(CS_MONEY_DAILY_LIMIT_CENTS, 10_000_000L),
            java.util.Map.entry(REFUND_SELF_MAX_HOURS, 8760L),
            java.util.Map.entry(REFUND_SELF_MAX_DAILY, 1000L),
            java.util.Map.entry(REFUND_SELF_RISK_WINDOW_DAYS, 3650L),
            java.util.Map.entry(REFUND_SELF_RISK_MAX_COUNT, 1000L),
            java.util.Map.entry(SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS, 10_000_000L),
            java.util.Map.entry(SETTLEMENT_ANOMALY_MAX_ITEMS, 1000L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_HOURS, 8760L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_MAX_PER_ROUND, 10_000L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_PER_USER_MAX, 1000L),
            java.util.Map.entry(DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS, 3650L),
            java.util.Map.entry(COMPENSATION_MISCHARGE_COUPON_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_EXPIRED_ITEM_MULTIPLIER, 100L),
            java.util.Map.entry(COMPENSATION_EXPIRED_ITEM_CAP_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_DISPUTE_OVERDUE_HOURS, 8760L),
            java.util.Map.entry(COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_APPROVAL_AUTO_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS, 3650L),
            java.util.Map.entry(CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS, 100_000L),
            java.util.Map.entry(INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_LOSS_DAILY_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS, 10_000_000L),
            java.util.Map.entry(INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, 1_000_000L),
            java.util.Map.entry(INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS, 1_000_000L),
            java.util.Map.entry(WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS, 10_000_000L),
            java.util.Map.entry(APPROVAL_SELF_APPROVE_MAX_CENTS, 10_000_000L));

    static final java.util.Map<String, Long> FUND_YUAN_KEYS = java.util.Map.of(
            PLATFORM_FUND_PLAN_BUFFER_YUAN, 10_000_000L,
            PLATFORM_FUND_RECON_TOLERANCE_YUAN, 1_000_000L);

    private static void validateFundKeyValue(String key, String value) {
        if (FUND_YUAN_KEYS.containsKey(key)) { return; }
        long parsed = 0;
    }
`;

check('真实形态零违规', () => {
  assert.deepEqual(fundCeilingProblems(REAL_SRC), []);
});

check('天花板换成 999999999L ⇒ 红（台账原缺陷形态）', () => {
  const bad = REAL_SRC.replace('CommissionParamBounds.PREAUTH_CENTS_CEILING)', '999999999L)');
  assert.ok(
    fundCeilingProblems(bad).some((p) => p.includes('CHECKOUT_PREAUTH_CENTS 天花板不再是')),
    fundCeilingProblems(bad).join('|')
  );
});

check('删元键条目 ⇒ 红', () => {
  const bad = REAL_SRC.replace(/^\s*PLATFORM_FUND_RECON_TOLERANCE_YUAN.*\n/m, '');
  // 删掉末条目后 Map.of 的 `);` 边界会被吞掉 ⇒ 判据至少要报「FUND_YUAN_KEYS 表缺失/缺键」之一
  const problems = fundCeilingProblems(bad);
  assert.ok(
    problems.some(
      (p) => p.includes('PLATFORM_FUND_RECON_TOLERANCE_YUAN') || p.includes('FUND_YUAN_KEYS')
    ),
    problems.join('|')
  );
});

check('删退款下限天花板条目 ⇒ 红', () => {
  const bad = REAL_SRC.replace(/^\s*java\.util\.Map\.entry\(BALANCE_REFUND_MIN_CENTS.*\n/m, '');
  assert.ok(fundCeilingProblems(bad).some((p) => p.includes('BALANCE_REFUND_MIN_CENTS')));
});

check('元键混进整数守卫族 ⇒ 红', () => {
  const bad = REAL_SRC.replace(
    '            CHECKOUT_PREAUTH_CENTS);',
    '            CHECKOUT_PREAUTH_CENTS, PLATFORM_FUND_PLAN_BUFFER_YUAN);'
  );
  assert.ok(fundCeilingProblems(bad).some((p) => p.includes('混进了 FUND_GUARDED_KEYS')));
});

check('删 FUND_YUAN_KEYS 分支 ⇒ 红', () => {
  const bad = REAL_SRC.replace('        if (FUND_YUAN_KEYS.containsKey(key)) { return; }', '');
  assert.ok(fundCeilingProblems(bad).some((p) => p.includes('不再走 FUND_YUAN_KEYS 分支')));
});

check('分账接收方上限被放到 10000L ⇒ 红（MA-389）', () => {
  const bad = REAL_SRC.replace(
    'PROFIT_SHARING_RECEIVER_MAX_PERCENT, 100L),',
    'PROFIT_SHARING_RECEIVER_MAX_PERCENT, 10000L),'
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) =>
      p.includes('PROFIT_SHARING_RECEIVER_MAX_PERCENT 天花板不再是')
    ),
    fundCeilingProblems(bad).join('|')
  );
});

check('平台分成比例天花板被放大 ⇒ 红（2026-12-07 新键）', () => {
  const bad = REAL_SRC.replace(
    'PLATFORM_COMMISSION_RATE_BPS, 10_000L),',
    'PLATFORM_COMMISSION_RATE_BPS, 100_000L),'
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) => p.includes('PLATFORM_COMMISSION_RATE_BPS 天花板不再是')),
    fundCeilingProblems(bad).join('|')
  );
});

check('锚点回退 Map.of( ⇒ 红（2026-12-24 锚点失效形态）', () => {
  const bad = REAL_SRC.replace('java.util.Map.ofEntries(', 'java.util.Map.of(');
  assert.ok(fundCeilingProblems(bad).some((p) => p.includes('找不到 FUND_KEY_CEILINGS 表')));
});

check('新增条目同值掩盖：充值赠送上限 100L→1000L ⇒ 红（其余 100L 条目仍在）', () => {
  const bad = REAL_SRC.replace(
    'java.util.Map.entry(RECHARGE_BONUS_PERCENT, 100L),',
    'java.util.Map.entry(RECHARGE_BONUS_PERCENT, 1000L),'
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) => p.includes('RECHARGE_BONUS_PERCENT 天花板不再是 100L')),
    fundCeilingProblems(bad).join('|')
  );
});

check('新增条目同值掩盖：赔付上限 10_000_000L 放大 ⇒ 红（同值条目仍在）', () => {
  const bad = REAL_SRC.replace(
    'java.util.Map.entry(COMPENSATION_EXPIRED_ITEM_CAP_CENTS, 10_000_000L),',
    'java.util.Map.entry(COMPENSATION_EXPIRED_ITEM_CAP_CENTS, 100_000_000L),'
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) =>
      p.includes('COMPENSATION_EXPIRED_ITEM_CAP_CENTS 天花板不再是')
    ),
    fundCeilingProblems(bad).join('|')
  );
});

check('删新增条目（客服单笔额度）⇒ 红', () => {
  const bad = REAL_SRC.replace(/^\s*java\.util\.Map\.entry\(CS_MONEY_SINGLE_LIMIT_CENTS.*\n/m, '');
  assert.ok(
    fundCeilingProblems(bad).some((p) => p.includes('缺少键 CS_MONEY_SINGLE_LIMIT_CENTS')),
    fundCeilingProblems(bad).join('|')
  );
});

check('塞判据外条目 ⇒ 红（未评审天花板不得入表）', () => {
  const bad = REAL_SRC.replace(
    'java.util.Map.entry(APPROVAL_SELF_APPROVE_MAX_CENTS, 10_000_000L));',
    'java.util.Map.entry(APPROVAL_SELF_APPROVE_MAX_CENTS, 10_000_000L),\n' +
      '            java.util.Map.entry(UNREVIEWED_FUND_KEY, 999999999L));'
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) => p.includes('判据外的键 UNREVIEWED_FUND_KEY')),
    fundCeilingProblems(bad).join('|')
  );
});

check('2026-12-25 新键：删平台担责免审上限条目 ⇒ 红', () => {
  const bad = REAL_SRC.replace(
    /^\s*java\.util\.Map\.entry\(CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS.*\n/m,
    ''
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) => p.includes('缺少键 CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS')),
    fundCeilingProblems(bad).join('|')
  );
});

check('2026-12-25 新键：盘盈免审上限 1_000_000L 放大到 10_000_000L ⇒ 红', () => {
  const bad = REAL_SRC.replace(
    'java.util.Map.entry(INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, 1_000_000L)',
    'java.util.Map.entry(INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS, 10_000_000L)'
  );
  assert.ok(
    fundCeilingProblems(bad).some((p) =>
      p.includes('INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS 天花板不再是 1_000_000L')
    ),
    fundCeilingProblems(bad).join('|')
  );
});

// 2026-12-30 gate-root-env-ban 负向：旧 GATE_ROOT 指空树不得改扫描根（仍按固定仓根判绿）
{
  const { runAsync } = await import('./lib/async-spawn.mjs');
  const { dirname, join, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const envR = await runAsync(
    process.execPath,
    [join(root, 'scripts', 'check-system-config-fund-ceilings.mjs')],
    { env: { ...process.env, GATE_ROOT: join(root, '__decoy_missing__') } }
  );
  assert.equal(
    envR.status,
    0,
    `旧 GATE_ROOT 改根不得生效（应仍绿）：${(envR.stderr || '').slice(-200)}`
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
