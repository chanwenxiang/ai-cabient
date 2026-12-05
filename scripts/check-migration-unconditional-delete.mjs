#!/usr/bin/env node
/**
 * 门禁：迁移里禁止**无条件整表删除**（`DELETE FROM <t>;` / `TRUNCATE`）。
 *
 * 背景（P1-6，报告 §03）：`V344__production_demo_seed_guard.sql:142/144/146` 在生产执行
 * 三处无条件整表 DELETE：
 *   DELETE FROM points_redeem_item;
 *   DELETE FROM member_level_rule;      -- 「上线前整表清空」
 *   DELETE FROM payment_reconciliation;
 * 而 V344 恰恰**只在生产执行**（`seed_env='none'`）—— 保护方向反了：越是生产越执行无条件整表删除。
 *
 * 已有真实事故（V497 脚本头实证）：「V344 清演示数据时把功能必需的配置表一起清空了，
 * 生产 2026-11-20 实测 0 行」⇒ 会员等级名回退英文编码、会员价折扣整体失效；
 * `payment_reconciliation` 被清则直接毁掉对账审计痕迹。
 *
 * 🔴 V344 已应用（checksum 落库）⇒ 铁律 50 禁重写，无法就地修。所以本门禁**只钉增量**：
 * 基线（{@link BASELINE_VERSION}）之后的迁移里再出现无条件整表删除即判红。
 *
 * 正确写法（V375 范例）：删之前先断言「只删该删的行」，发现意外引用就
 * `RAISE EXCEPTION` 交人工判断 —— 绝不静默级联、绝不无条件清空。
 *
 * 判据：
 *   ① `DELETE FROM <table>;`（分号紧跟表名 ⇒ 无 WHERE）→ 红
 *   ② `TRUNCATE [TABLE] <table>` → 红（没有任何"只清一部分"的可能）
 *
 * 用法：
 *   node scripts/check-migration-unconditional-delete.mjs
 *   node scripts/check-migration-unconditional-delete.mjs --all        # 盘点存量（不判红）
 *   node scripts/check-migration-unconditional-delete.mjs --self-test
 */
import { readFileSync, readdirSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-migration-unconditional-delete]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const MIGRATION_DIR = join(ROOT, 'services/trade-service/src/main/resources/db/migration');

/** 基线：此版本及之前的迁移视为存量（V344 在那批里，已应用禁改）。 */
const BASELINE_VERSION = 545;

/**
 * 等长空格覆盖注释与字符串字面量，保留行号。
 *
 * <p>🔴 必须同时处理**字符串字面量**：`SELECT 'DELETE FROM t;' FROM x;` 里的是文本，
 * 不是删除动作（self-test 抓到的假红）。也要处理 `''` 转义与 `$$ ... $$` 之外的块注释。
 */
function maskComments(src) {
  const out = src.split('');
  let i = 0;
  while (i < out.length) {
    const two = src.slice(i, i + 2);
    if (two === '--') {
      while (i < out.length && src[i] !== '\n') {
        out[i] = ' ';
        i++;
      }
      continue;
    }
    if (two === '/*') {
      out[i] = ' ';
      i++;
      out[i] = ' ';
      i++;
      while (i < out.length && src.slice(i, i + 2) !== '*/') {
        if (src[i] !== '\n') out[i] = ' ';
        i++;
      }
      if (i < out.length) {
        out[i] = ' ';
        i++;
        out[i] = ' ';
        i++;
      }
      continue;
    }
    if (src[i] === "'") {
      out[i] = ' ';
      i++;
      while (i < out.length) {
        if (src[i] === "'" && src[i + 1] === "'") {
          out[i] = ' ';
          out[i + 1] = ' ';
          i += 2;
          continue;
        }
        if (src[i] === "'") {
          out[i] = ' ';
          i++;
          break;
        }
        if (src[i] !== '\n') out[i] = ' ';
        i++;
      }
      continue;
    }
    i++;
  }
  return out.join('');
}

/**
 * 找出无条件整表删除。
 *
 * @returns {{kind: 'DELETE'|'TRUNCATE', table: string, line: number}[]}
 */
export function findUnconditionalDeletes(sql) {
  const clean = maskComments(sql);
  const lines = clean.split('\n');
  const hits = [];
  lines.forEach((line, idx) => {
    // ① DELETE FROM t;  —— 分号紧跟表名（允许空白）⇒ 没有 WHERE
    const del = /\bDELETE\s+FROM\s+"?([a-z0-9_]+)"?\s*;/i.exec(line);
    if (del) hits.push({ kind: 'DELETE', table: del[1].toLowerCase(), line: idx + 1 });
    // ② TRUNCATE [TABLE] t
    const trunc = /\bTRUNCATE\s+(?:TABLE\s+)?(?:ONLY\s+)?"?([a-z0-9_]+)"?/i.exec(line);
    if (trunc) hits.push({ kind: 'TRUNCATE', table: trunc[1].toLowerCase(), line: idx + 1 });
  });
  return hits;
}

function listMigrations() {
  return readdirSync(MIGRATION_DIR)
    .filter((f) => /^V\d+__.*\.sql$/.test(f))
    .map((f) => ({ file: f, version: Number(/^V(\d+)__/.exec(f)[1]) }))
    .sort((a, b) => a.version - b.version);
}

function scan({ all }) {
  const problems = [];
  let checked = 0;
  for (const { file } of listMigrations()) {
    const { version } = { version: Number(/^V(\d+)__/.exec(file)[1]) };
    if (!all && version <= BASELINE_VERSION) continue;
    checked++;
    const sql = readFileSync(join(MIGRATION_DIR, file), 'utf8');
    for (const hit of findUnconditionalDeletes(sql)) {
      problems.push(
        `${file}:${hit.line} 无条件整表 ${hit.kind}：${hit.table}` +
          ` —— 迁移在生产执行，无条件清空会毁掉真实数据（P1-6 / V344 已发生：V497 补偿）`
      );
    }
  }
  return { problems, checked };
}

function selfTest() {
  const cases = [];
  const add = (name, sql, expect) => cases.push([name, sql, expect]);

  // —— 正例 ——
  add('带 WHERE 的 DELETE 不算', 'DELETE FROM t WHERE x = 1;', 0);
  add('带 WHERE 且换行的 DELETE 不算', 'DELETE FROM t\n WHERE x IN (SELECT 1);', 0);
  add('注释里的整表 DELETE 不算', '-- DELETE FROM ghost;\nSELECT 1;', 0);
  add('DELETE 后接其他语句', 'DELETE FROM t WHERE id = 1; DELETE FROM u WHERE id = 2;', 0);

  // —— 反例 ——
  add('无条件 DELETE', 'DELETE FROM payment_reconciliation;', 1);
  add('无条件 DELETE 带注释尾巴', 'DELETE FROM member_level_rule; -- 上线前整表清空', 1);
  add('TRUNCATE TABLE', 'TRUNCATE TABLE t;', 1);
  add('TRUNCATE 简写', 'TRUNCATE t;', 1);
  add('形似但不是 DELETE-FROM-分号', "SELECT 'DELETE FROM t;' FROM x;", 0);

  let failed = 0;
  for (const [name, sql, expect] of cases) {
    const hits = findUnconditionalDeletes(sql);
    const ok = hits.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条，实得 ${hits.length} 条` +
        (hits.length ? `（${hits.map((h) => `${h.kind} ${h.table}`).join(', ')}）` : '')
    );
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

const all = process.argv.includes('--all');
const { problems, checked } = scan({ all });

if (all) {
  if (problems.length) {
    console.log(`${TAG} 存量盘点：${problems.length} 处无条件整表删除（不判红）`);
    for (const p of problems) console.log(`  - ${p}`);
    console.log(
      `\n  存量均在基线 V${BASELINE_VERSION} 之前（V344），已应用 ⇒ 铁律 50 禁改；` +
        `其后果由 V497 补偿。本门禁只防未来。`
    );
  } else {
    console.log(`${TAG} 存量盘点：无无条件整表删除`);
  }
  process.exit(0);
}

if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处新增的无条件整表删除：`);
  for (const p of problems) console.error(`  - ${p}`);
  console.error(
    `\n  正确写法（V375 范例）：删之前先断言「只删该删的行」，发现意外引用就 RAISE EXCEPTION\n` +
      `  交人工判断 —— 绝不静默级联、绝不无条件清空。配置类表用 upsert 补回而非删除。`
  );
  process.exit(1);
}

console.log(`${TAG} OK：基线 V${BASELINE_VERSION} 之后 ${checked} 个迁移无无条件整表删除`);
