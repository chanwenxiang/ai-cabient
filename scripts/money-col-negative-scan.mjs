import { execFileSync } from 'node:child_process';

// 核心资金域金额列（报告 §04#7 优先级三表 + 平台资金/佣金/结算/退款域）。
// delta/可负语义列（*_delta_cents、调整单）不进本轮约束候选，单独人工判。
const CANDIDATES = [
  ['wallet_account', 'balance_cents'],
  ['wallet_account', 'frozen_cents'],
  ['wallet_ledger', 'amount_cents'],
  ['wallet_ledger', 'balance_after'],
  ['platform_fund_account', 'balance_cents'],
  ['platform_fund_flow', 'amount_cents'],
  ['platform_fund_flow', 'balance_after_cents'],
  ['payment_operation', 'amount_cents'],
  ['payment_operation', 'charge_cents'],
  ['payment_operation', 'balance_before_cents'],
  ['payment_operation', 'balance_after_cents'],
  ['merchant_settlement_bill', 'gross_cents'],
  ['merchant_settlement_bill', 'merchant_cents'],
  ['merchant_settlement_bill', 'pending_cents'],
  ['merchant_settlement_bill', 'platform_cents'],
  ['merchant_settlement_bill', 'settled_cents'],
  ['merchant_fee_ledger', 'amount_cents'],
  ['commission_clawback', 'clawback_cents'],
  ['commission_clawback', 'refund_gmv_cents'],
  ['line_commission_daily', 'commission_cents'],
  ['line_commission_daily', 'gmv_cents'],
  ['staff_commission_daily', 'commission_cents'],
  ['staff_commission_daily', 'gmv_cents'],
  ['balance_refund_request', 'amount_cents'],
  ['balance_refund_allocation', 'amount_cents']
];

const DOCKER = process.env.DOCKER_BIN || 'C:/Program Files/Docker/Docker/resources/bin/docker.exe';
const PG_CONTAINER = process.env.PG_CONTAINER || 'ai-cabinet-postgres-1';
const pg = (sql) =>
  execFileSync(DOCKER, ['exec', '-i', PG_CONTAINER, 'psql', '-U', 'aicabinet', '-tA'], {
    input: sql,
    encoding: 'utf8'
  });

const unions = CANDIDATES.map(
  ([t, c]) =>
    `SELECT '${t}' AS tbl, '${c}' AS col, COUNT(*) FILTER (WHERE ${c} < 0) AS neg, COUNT(*) FILTER (WHERE ${c} IS NULL) AS nul, COUNT(*) AS total FROM ${t}`
).join('\nUNION ALL\n');
const rows = pg(unions + ';')
  .trim()
  .split('\n');
console.log('table|column|negatives|nulls|total');
let negatives = [];
for (const r of rows) {
  const [t, c, neg, nul, total] = r.split('|');
  console.log(`${t}|${c}|${neg}|${nul}|${total}`);
  if (Number(neg) > 0) negatives.push(`${t}.${c}=${neg}`);
}
console.log('---');
console.log(
  negatives.length
    ? 'NEGATIVE: ' + negatives.join(', ')
    : 'ALL-CLEAN：候选列全部无负值，可加 CHECK NOT VALID'
);
