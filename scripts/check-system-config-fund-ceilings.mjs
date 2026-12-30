#!/usr/bin/env node
/**
 * MA-292：SystemConfigService 资金键天花板与元单位键的静态判据。
 *
 * FUND_KEY_CEILINGS / FUND_YUAN_KEYS 这两张表此前不在任何门禁判据内——把天花板改成
 * 999999999L 门禁照样绿（台账 MA-292 原文）。这里把「键 → 天花板常量」逐条钉死：
 * 换值、删条目、把元键塞进整数守卫族（Long.parseLong 会 400 掉合法小数）都判红。
 *
 * 2026-12-24 收口：源码 FUND_KEY_CEILINGS 已扩到 47 条并改 java.util.Map.ofEntries(
 * （Map.of 上限 10 对），旧锚点 Map.of( 对真实源码判红、夹具却对旧形态判绿——
 * 锚点与判据同步到 ofEntries 形态，新增 40 条全部纳入；判据按「键+天花板」配对
 * 匹配，不再分别 includes（多个条目同为 100L/3650L/10_000_000L，改一处旧判据
 * 会被同值条目掩盖）。
 *
 *   node scripts/check-system-config-fund-ceilings.mjs
 */
import { readFileSync } from 'node:fs';
import { resolve as resolvePath, join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { maskForScan } from './check-preauth-zero-semantics.mjs';

const TAG = '[check-system-config-fund-ceilings]';
// 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根
// （CI 可被改指假树假绿）；夹具走 fundCeilingProblems(src) 注入。
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const SVC =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/SystemConfigService.java';

/** 键 → 天花板来源（常量名，保持与源码逐字一致）。 */
const FEN_CEILING_ENTRIES = [
  ['MERCHANT_WITHDRAW_FEE_BPS', 'CommissionParamBounds.WITHDRAW_FEE_BPS_MAX'],
  ['LINE_WITHDRAW_FEE_BPS', 'CommissionParamBounds.WITHDRAW_FEE_BPS_MAX'],
  ['BALANCE_REFUND_MAX_CENTS', 'CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING'],
  ['BALANCE_REFUND_MIN_CENTS', 'CommissionParamBounds.REFUND_LIMIT_CENTS_CEILING'],
  ['CHECKOUT_PREAUTH_CENTS', 'CommissionParamBounds.PREAUTH_CENTS_CEILING'],
  // MA-389：这张表不是「只有分」——本键单位是百分数，天花板 100 是字面量。
  // 它决定「这笔分成能不能发分账请求」，属资金路由闸，必须与写/读两侧同口径。
  ['PROFIT_SHARING_RECEIVER_MAX_PERCENT', '100L'],
  // 2026-12-07 平台分成比例：bps 上限 10000=100%（超了等于平台拿走全部，属荒谬值）。
  ['PLATFORM_COMMISSION_RATE_BPS', '10_000L'],
  // C1：充值赠送/折扣/时段/退款风控比例/通道费率/短信探针（与源码同序）
  ['RECHARGE_BONUS_PERCENT', '100L'],
  ['PRICING_CLEARANCE_DISCOUNT_PERCENT', '99L'],
  ['PRICING_TIME_WINDOW_DISCOUNT_PERCENT', '99L'],
  ['PRICING_CLEARANCE_STOCK_AGE_DAYS', '3650L'],
  ['PRICING_TIME_WINDOW_START_HOUR', '23L'],
  ['PRICING_TIME_WINDOW_END_HOUR', '23L'],
  ['REFUND_SELF_RISK_MAX_RATIO_PERCENT', '100L'],
  ['FUND_CHANNEL_FEE_BPS', '1000L'],
  ['SMS_DELIVERY_PROBE_FAIL_ALERT_PERCENT', '100L'],
  // 第五轮路A：活动折扣敞口/短信配额/识别图保留
  ['PROMOTION_ALL_SCOPE_MAX_DISCOUNT_BPS', '9_999L'],
  ['PROMOTION_DAILY_DISCOUNT_CAP_CENTS', '100_000_000L'],
  ['SMS_GLOBAL_DAILY_LIMIT', '1_000_000L'],
  ['SMS_IP_HOURLY_LIMIT', '10_000L'],
  ['SMS_IP_DAILY_LIMIT', '100_000L'],
  ['SMS_QUOTA_WARN_PERCENT', '100L'],
  ['RECOGNITION_IMAGE_RETENTION_DAYS', '3650L'],
  // 第六轮路A：P0 短信兜底/滞销阈值
  ['MERCHANT_INCIDENT_SMS_FALLBACK_MINUTES', '1440L'],
  ['MERCHANT_INCIDENT_SMS_INTERVAL_MINUTES', '10080L'],
  ['MERCHANT_INCIDENT_SMS_MAX_PER_INCIDENT', '10L'],
  ['MERCHANT_SLOW_MOVER_COVER_DAYS', '3650L'],
  // 落码自审 B3：客服动钱额度/自助退款多维闸/识别异常熔断/自动免单/V606 赔付/注销冷却
  ['CS_MONEY_SINGLE_LIMIT_CENTS', '1_000_000L'],
  ['CS_MONEY_DAILY_LIMIT_CENTS', '10_000_000L'],
  ['REFUND_SELF_MAX_HOURS', '8760L'],
  ['REFUND_SELF_MAX_DAILY', '1000L'],
  ['REFUND_SELF_RISK_WINDOW_DAYS', '3650L'],
  ['REFUND_SELF_RISK_MAX_COUNT', '1000L'],
  ['SETTLEMENT_ANOMALY_MAX_AMOUNT_CENTS', '10_000_000L'],
  ['SETTLEMENT_ANOMALY_MAX_ITEMS', '1000L'],
  ['DISPUTE_AUTO_WAIVE_HOURS', '8760L'],
  ['DISPUTE_AUTO_WAIVE_MAX_PER_ROUND', '10_000L'],
  ['DISPUTE_AUTO_WAIVE_PER_USER_MAX', '1000L'],
  ['DISPUTE_AUTO_WAIVE_PER_USER_WINDOW_DAYS', '3650L'],
  ['COMPENSATION_MISCHARGE_COUPON_CENTS', '10_000_000L'],
  ['COMPENSATION_EXPIRED_ITEM_MULTIPLIER', '100L'],
  ['COMPENSATION_EXPIRED_ITEM_CAP_CENTS', '10_000_000L'],
  ['COMPENSATION_DISPUTE_OVERDUE_HOURS', '8760L'],
  ['COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS', '10_000_000L'],
  ['COMPENSATION_APPROVAL_AUTO_MAX_CENTS', '10_000_000L'],
  ['COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS', '10_000_000L'],
  ['ACCOUNT_DELETE_NEWCOMER_COOLDOWN_DAYS', '3650L'],
  // 2026-12-25 太严放宽批次（V636/V637）：小额免审/报损阈值/盘盈入库免审上限/单人自批上限。
  // 逐条与源码同值同序——这些是放宽后的「防手填多一个 0」宽松天花板，不是业务现值。
  ['CS_MONEY_PLATFORM_EXEMPT_MAX_CENTS', '100_000L'],
  ['INVENTORY_LOSS_SINGLE_THRESHOLD_CENTS', '10_000_000L'],
  ['INVENTORY_LOSS_DAILY_THRESHOLD_CENTS', '10_000_000L'],
  ['INVENTORY_LOSS_STRICT_SINGLE_THRESHOLD_CENTS', '10_000_000L'],
  ['INVENTORY_LOSS_STRICT_DAILY_THRESHOLD_CENTS', '10_000_000L'],
  ['INVENTORY_GAIN_AUTO_APPROVE_MAX_CENTS', '1_000_000L'],
  ['INVENTORY_GAIN_AUTO_APPROVE_DAILY_MAX_CENTS', '10_000_000L'],
  ['WAREHOUSE_INBOUND_AUTO_APPROVE_MAX_CENTS', '1_000_000L'],
  ['WAREHOUSE_INBOUND_AUTO_APPROVE_DAILY_MAX_CENTS', '10_000_000L'],
  ['APPROVAL_SELF_APPROVE_MAX_CENTS', '10_000_000L']
];
/** MA-179 元单位键：键 → 天花板（分，字面量逐字一致）。 */
const YUAN_CEILING_ENTRIES = [
  ['PLATFORM_FUND_PLAN_BUFFER_YUAN', '10_000_000L'],
  ['PLATFORM_FUND_RECON_TOLERANCE_YUAN', '1_000_000L']
];

/** 抓取 `anchor` 起、到第一个 `endToken` 止的代码块（等长掩码后的源码）。 */
function blockOf(src, anchor, endToken) {
  const i = src.indexOf(anchor);
  if (i < 0) return null;
  const j = src.indexOf(endToken, i);
  if (j < 0) return null;
  return src.slice(i, j + endToken.length);
}

/** 正则转义（天花板常量含 `.`）。 */
function escapeRegExp(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/**
 * 纯判据：喂掩码后的源码，返回违规列表（供 sibling 夹具直接驱动）。
 * 天花板按「键 + 天花板」配对匹配 Map.entry(KEY, [(long)] CEILING)——
 * 分别 includes 会被同值条目（多个 100L 等）掩盖单条换值。
 */
export function fundCeilingProblems(src) {
  const problems = [];
  const fenBlock = blockOf(src, 'FUND_KEY_CEILINGS = java.util.Map.ofEntries(', ');');
  if (fenBlock === null) {
    problems.push('找不到 FUND_KEY_CEILINGS 表——天花板判据失效，不得判绿');
  } else {
    for (const [key, ceiling] of FEN_CEILING_ENTRIES) {
      if (!fenBlock.includes(key)) {
        problems.push(`FUND_KEY_CEILINGS 缺少键 ${key}（删条目 = 天花板失效）`);
        continue;
      }
      const pair = new RegExp(
        `Map\\.entry\\(\\s*${key}\\s*,\\s*(?:\\(long\\)\\s*)?${escapeRegExp(ceiling)}\\s*\\)`
      );
      if (!pair.test(fenBlock))
        problems.push(`FUND_KEY_CEILINGS 的 ${key} 天花板不再是 ${ceiling}（换值须过评审）`);
    }
    // 表内条目与判据逐条对账：判据外键 = 未评审条目；条数不等 = 形态漂移/重复条目。
    const foundKeys = [...fenBlock.matchAll(/Map\.entry\(\s*([A-Z][A-Z0-9_]+)\s*,/g)].map(
      (m) => m[1]
    );
    for (const key of foundKeys) {
      if (!FEN_CEILING_ENTRIES.some(([k]) => k === key)) {
        problems.push(`FUND_KEY_CEILINGS 出现判据外的键 ${key}——请先补进本门禁再改值`);
      }
    }
    if (foundKeys.length !== FEN_CEILING_ENTRIES.length) {
      problems.push(
        `FUND_KEY_CEILINGS 条目数 ${foundKeys.length} 与判据 ${FEN_CEILING_ENTRIES.length} 不等（新增/删除/重复条目须同步本门禁）`
      );
    }
  }
  const yuanBlock = blockOf(src, 'FUND_YUAN_KEYS = java.util.Map.of(', ');');
  if (yuanBlock === null) {
    problems.push('找不到 FUND_YUAN_KEYS 表（MA-179 元单位键守卫被删）');
  } else {
    for (const [key, ceiling] of YUAN_CEILING_ENTRIES) {
      if (!yuanBlock.includes(key)) {
        problems.push(`FUND_YUAN_KEYS 缺少元键 ${key}`);
        continue;
      }
      const pair = new RegExp(`${key}\\s*,\\s*${escapeRegExp(ceiling)}\\b`);
      if (!pair.test(yuanBlock)) problems.push(`FUND_YUAN_KEYS 的 ${key} 天花板不再是 ${ceiling}`);
    }
  }
  if (!/FUND_YUAN_KEYS\.containsKey\(key\)/.test(src)) {
    problems.push('validateFundKeyValue 不再走 FUND_YUAN_KEYS 分支（元键会被整数校验 400）');
  }
  // 元键不得混进整数守卫族（Long.parseLong 会拒掉合法的 ≤2 位小数）
  const guardedBlock = blockOf(src, 'FUND_GUARDED_KEYS = java.util.Set.of(', ');');
  if (guardedBlock !== null) {
    for (const [key] of YUAN_CEILING_ENTRIES) {
      if (guardedBlock.includes(key)) {
        problems.push(`元键 ${key} 混进了 FUND_GUARDED_KEYS（整数校验会 400 掉合法小数元值）`);
      }
    }
  }
  return problems;
}

function main() {
  const src = maskForScan(readFileSync(join(ROOT, SVC), 'utf8'));
  const problems = fundCeilingProblems(src);
  if (problems.length) {
    console.error(`${TAG} FAIL：\n  - ` + problems.join('\n  - '));
    process.exit(1);
  }
  console.log(
    `${TAG} OK：FEN 天花板 ${FEN_CEILING_ENTRIES.length} 条 + 元键 ${YUAN_CEILING_ENTRIES.length} 条 + 元键校验分支，逐条对上`
  );
}

if (
  process.argv[1] &&
  resolvePath(process.argv[1]) === resolvePath(fileURLToPath(import.meta.url))
) {
  main();
}
