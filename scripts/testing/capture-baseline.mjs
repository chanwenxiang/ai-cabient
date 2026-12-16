#!/usr/bin/env node
/**
 * 测试前后资金/库存基线快照（P0 前置，测试计划 §5.4）。
 *
 * 通过 SSH 在测试服务器执行只读 SQL（经 postgres 容器内 psql），把 §5.4 的 12 条基线查询
 * 结果落盘 `docs/testing/baseline/<runId>.json`（含 runId、时间戳、构建 SHA、环境标识、库名、
 * 每条 SQL 与结果、执行时间）。只读，不写库。
 *
 * 用法：
 *   node scripts/testing/capture-baseline.mjs --run-id 2026-12-16-pre --label pre
 *   node scripts/testing/capture-baseline.mjs --run-id 2026-12-16-post --label post --ssh ai-cabinet-prod
 */
import { spawnSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const TAG = '[capture-baseline]';

export const BASELINE_QUERIES = [
  {
    id: 'consumer_balance',
    title: '消费者余额合计（user_account）',
    sql: 'SELECT COALESCE(sum(balance_cents),0) FROM user_account'
  },
  {
    id: 'balance_ledger',
    title: '消费者余额变动流水（payment_operation）',
    sql: 'SELECT count(*), COALESCE(sum(balance_after_cents - balance_before_cents),0) FROM payment_operation WHERE user_id IS NOT NULL AND balance_before_cents IS NOT NULL AND balance_after_cents IS NOT NULL'
  },
  {
    id: 'wallet_accounts',
    title: '三域钱包（wallet_account）',
    sql: 'SELECT domain, count(*), COALESCE(sum(balance_cents),0) FROM wallet_account GROUP BY domain ORDER BY domain'
  },
  {
    id: 'orders',
    title: '订单合计（cabinet_order）',
    sql: 'SELECT count(*), COALESCE(sum(total_amount_cents),0), COALESCE(sum(paid_amount_cents),0), COALESCE(sum(refunded_cents),0) FROM cabinet_order'
  },
  {
    id: 'revenue_split',
    title: '分账（order_revenue_split）',
    sql: 'SELECT status, count(*), COALESCE(sum(merchant_cents),0) FROM order_revenue_split GROUP BY status ORDER BY status'
  },
  {
    id: 'device_inventory',
    title: '柜内库存（device_sku_inventory）',
    sql: 'SELECT count(*), COALESCE(sum(quantity),0) FROM device_sku_inventory'
  },
  {
    id: 'device_lot',
    title: '柜内批次账（device_sku_lot）',
    sql: 'SELECT count(*), COALESCE(sum(quantity),0) FROM device_sku_lot'
  },
  {
    id: 'reconciliation',
    title: '对账（payment_reconciliation）',
    sql: 'SELECT status, count(*) FROM payment_reconciliation GROUP BY status ORDER BY status'
  },
  {
    id: 'user_coupon',
    title: '券（user_coupon）',
    sql: 'SELECT status, count(*) FROM user_coupon GROUP BY status ORDER BY status'
  },
  {
    id: 'points_ledger',
    title: '积分流水（member_points_log）',
    sql: 'SELECT count(*), COALESCE(sum(points),0) FROM member_points_log'
  },
  {
    id: 'device_rental_deposit',
    title: '租赁押金（device_rental_deposit）',
    sql: 'SELECT status, count(*), COALESCE(sum(amount_cents),0), COALESCE(sum(balance_cents),0) FROM device_rental_deposit GROUP BY status ORDER BY status'
  },
  {
    id: 'balance_refund_request',
    title: '余额退款挂账（balance_refund_request）',
    sql: 'SELECT status, count(*), COALESCE(sum(amount_cents),0) FROM balance_refund_request GROUP BY status ORDER BY status'
  },
  {
    id: 'meta_db',
    title: '环境元信息（库名/用户/时间）',
    sql: "SELECT current_database(), current_user, to_char(now() at time zone 'Asia/Shanghai','YYYY-MM-DD HH24:MI:SS')"
  },
  {
    id: 'meta_flyway',
    title: 'Flyway 最新已应用版本（flyway_schema_history）',
    sql: 'SELECT version, installed_on FROM flyway_schema_history WHERE version IS NOT NULL AND success ORDER BY installed_rank DESC LIMIT 1'
  }
];

function arg(name, fallback = '') {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}

function runSsh(host, command, input) {
  return spawnSync('ssh', ['-o', 'ConnectTimeout=15', '-o', 'BatchMode=yes', host, command], {
    input,
    encoding: 'utf8'
  });
}

function main() {
  const runId = arg('run-id') || new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
  const label = arg('label', 'pre');
  const host = arg('ssh', 'ai-cabinet-prod');
  const container = arg('container', 'ai-cabinet-postgres-1');
  const envLabel = arg('env', 'test-server-prod-profile');
  if (!/^[A-Za-z0-9._-]+$/.test(runId)) {
    console.error(`${TAG} FAIL：runId 只允许字母数字._-：${runId}`);
    process.exit(2);
  }
  const marker = '__BASE__';
  // 用 json_agg 包成单个 JSON 字符串返回：多行结果/空结果都稳定产出 1 行，便于按 id 解析
  const lines = BASELINE_QUERIES.map(
    (q, i) =>
      `SELECT '${marker}${i}|' || COALESCE(json_agg(row_to_json(t))::text,'[]') FROM (${q.sql}) t;`
  );
  // 每个查询可能返回多行；不加分号分隔冲突：逐条以 select 结果行输出，psql -At -F '|' 解析
  const sql = `${lines.join('\n')}\n`;
  const startedAt = new Date().toISOString();
  const t0 = Date.now();
  const psqlCmd = `docker exec -i ${container} sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F"|" -v ON_ERROR_STOP=1'`;
  const res = runSsh(host, psqlCmd, sql);
  const elapsedMs = Date.now() - t0;
  if (res.status !== 0) {
    console.error(`${TAG} FAIL：远程 SQL 执行失败（exit=${res.status}）`);
    console.error((res.stderr || res.stdout || '').slice(0, 2000));
    process.exit(1);
  }
  const rawByIndex = new Map();
  for (const line of (res.stdout || '').split(/\r?\n/)) {
    if (!line.trim()) continue;
    const m = line.match(/^__BASE__(\d+)\|([\s\S]*)$/);
    if (!m) continue;
    rawByIndex.set(Number(m[1]), m[2]);
  }
  const shaRes = runSsh(
    host,
    'cat /data/apps/ai-cabinet/.last-deployed-sha 2>/dev/null || echo unknown'
  );
  const deployedSha = (shaRes.stdout || '').trim() || 'unknown';
  const results = BASELINE_QUERIES.map((q, i) => {
    const rawText = rawByIndex.get(i);
    let rows = [];
    if (rawText !== undefined) {
      try {
        rows = JSON.parse(rawText);
      } catch {
        rows = rawText ? [rawText] : [];
      }
    }
    return {
      id: q.id,
      title: q.title,
      sql: q.sql,
      ok: rawByIndex.has(i),
      rows,
      raw: rawText ?? ''
    };
  });
  const missing = results.filter((r) => !r.ok);
  if (missing.length > 0) {
    console.error(`${TAG} FAIL：以下查询无结果：${missing.map((m) => m.id).join(', ')}`);
    process.exit(1);
  }
  const out = {
    runId,
    label,
    timestamp: startedAt,
    elapsedMs,
    deployedSha,
    env: envLabel,
    sshHost: host,
    container,
    queries: results
  };
  const outDir = join(ROOT, 'docs', 'testing', 'baseline');
  mkdirSync(outDir, { recursive: true });
  const outFile = join(outDir, `${runId}.json`);
  writeFileSync(outFile, `${JSON.stringify(out, null, 2)}\n`, 'utf8');
  console.log(
    `${TAG} OK：写入 docs/testing/baseline/${runId}.json（${results.length} 条查询，${elapsedMs}ms，deployedSha=${deployedSha}）`
  );
  for (const r of results) {
    console.log(`  ${r.id}: ${r.raw}`);
  }
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) main();
