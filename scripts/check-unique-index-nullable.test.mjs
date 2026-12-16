/**
 * 自测：`check-unique-index-nullable` 必须**会红**（可空列裸进唯一索引）且**不假红**
 * （COALESCE 归一 / 部分索引 WHERE ... IS NOT NULL 覆盖的列）。
 * Run: node scripts/check-unique-index-nullable.test.mjs
 *
 * 为什么必须有这个文件：本门禁的判据是「迁移 DDL 文本 → 可空性证据 → 索引表达式解析」三段，
 * 任何一段写歪都是**静默失效**（要么恒绿放行 MA-625/626 同族漏洞，要么恒红逼人加豁免）。
 * 所以夹具同时钉三条：① 合成 SQL 的绿/红/豁免/漂移/fail-closed；② 真实树上的
 * V565/V566 必须绿、V552/V556 必须红（证明判据既能放行修法、又能抓住真漏洞）；
 * ③ 门禁 CLI 在当前树必须 rc=0。
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import {
  buildColumnEvidence,
  indexSignature,
  judge,
  parseUniqueIndexes,
  validateExemptions
} from './check-unique-index-nullable.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-unique-index-nullable.test]';
const MIGRATION_DIR = join(ROOT, 'services/trade-service/src/main/resources/db/migration');
const VERSIONED = /^V([\d._]+)__.+\.sql$/i;

let failures = 0;
function check(name, cond, extra = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failures++;
    console.error(`  RED  ${name}${extra ? ` —— ${extra}` : ''}`);
  }
}

// ── ① 合成 SQL：绿 / 红 / 豁免 / 漂移 / fail-closed ─────────────────────────
const demoTable = `CREATE TABLE t_demo (
    id      BIGSERIAL   PRIMARY KEY,
    ref_id  VARCHAR(64),
    bin_id  BIGINT,
    sku_id  VARCHAR(64) NOT NULL
);`;
const evidence = buildColumnEvidence([{ name: 'V1__demo.sql', sql: demoTable }]);

{
  const idx = parseUniqueIndexes(
    `CREATE UNIQUE INDEX ux_ok ON t_demo (sku_id, COALESCE(bin_id, -1)) WHERE ref_id IS NOT NULL;`,
    'V2__ok.sql'
  );
  const r = judge(idx, evidence);
  check(
    '绿：COALESCE 包裹的可空列 + WHERE ... IS NOT NULL 覆盖的列都不判红',
    r.problems.length === 0,
    r.problems.join(' | ')
  );
  check(
    '解析：COALESCE 列被识别为 coalesced',
    idx[0].elements.some((e) => /COALESCE/.test(e))
  );
  check('解析：WHERE 覆盖列抽到 ref_id', idx[0].whereNotNull.includes('ref_id'));
}

{
  const idx = parseUniqueIndexes(
    `CREATE UNIQUE INDEX ux_bad ON t_demo (ref_id, bin_id);`,
    'V3__bad.sql'
  );
  const r = judge(idx, evidence);
  check('红：可空列裸进唯一索引必须判红', r.problems.length === 2, r.problems.join(' | '));
  check(
    '红：逐条点名缺项（ref_id 与 bin_id）',
    r.problems.some((p) => /t_demo\.ref_id/.test(p)) &&
      r.problems.some((p) => /t_demo\.bin_id/.test(p)),
    r.problems.join(' | ')
  );
  check('红：NOT NULL 列（sku_id）不该被点名', !r.problems.some((p) => /sku_id/.test(p)));

  const ex = judge(idx, evidence, {
    'V3__bad.sql::ux_bad': { why: '该列写入侧恒非空（业务确认）' }
  });
  check(
    '豁免：登记条目后放行且留痕',
    ex.problems.length === 0 && ex.exempted.length === 1,
    JSON.stringify(ex)
  );

  const noWhy = judge(idx, evidence, { 'V3__bad.sql::ux_bad': {} });
  check('豁免：没有 why 的条目不放行（fail-closed）', noWhy.problems.length === 2);
}

{
  const names = new Map([['V3__bad.sql', new Set(['ux_bad'])]]);
  check(
    '漂移：豁免指向已不存在的索引必须判红',
    validateExemptions({ 'V3__bad.sql::ux_gone': { why: 'x' } }, names).length === 1
  );
  check(
    '漂移：豁免指向已不存在的迁移文件必须判红',
    validateExemptions({ 'V9__gone.sql::ux_bad': { why: 'x' } }, names).length === 1
  );
  check(
    '漂移：条目仍在则不判红',
    validateExemptions({ 'V3__bad.sql::ux_bad': { why: 'x' } }, names).length === 0
  );
  check(
    '漂移：缺 why 的条目判红',
    validateExemptions({ 'V3__bad.sql::ux_bad': {} }, names).length === 1
  );
}

{
  const unknown = judge(
    parseUniqueIndexes('CREATE UNIQUE INDEX ux_x ON t_nope (a);', 'V4__x.sql'),
    evidence
  );
  check(
    'fail-closed：表定义查不到 ⇒ 红（无法判定可空性）',
    unknown.problems.length === 1 && /无法判定可空性/.test(unknown.problems[0]),
    unknown.problems.join(' | ')
  );
  const broken = judge(
    parseUniqueIndexes('CREATE UNIQUE INDEX ux_y ON t_demo (ref_id', 'V5__y.sql'),
    evidence
  );
  check(
    'fail-closed：括号不配平解析失败 ⇒ 红',
    broken.problems.length === 1 && /解析失败/.test(broken.problems[0])
  );
}

{
  const before = parseUniqueIndexes(
    'CREATE UNIQUE INDEX ux_z ON t_demo (sku_id, COALESCE(bin_id, -1));',
    'V6__z.sql'
  );
  const after = parseUniqueIndexes(
    'CREATE UNIQUE INDEX ux_z ON t_demo (sku_id, COALESCE(bin_id, -1)); -- 只改注释',
    'V6__z.sql'
  );
  check(
    '签名：只改注释不改变索引签名（存量索引不会被当成新增）',
    indexSignature(before[0]) === indexSignature(after[0])
  );
}

{
  const idx = parseUniqueIndexes(
    'CREATE UNIQUE INDEX ux_one_nullable ON t_demo (ref_id);',
    'V7__one_nullable.sql'
  );
  const r = judge(idx, evidence);
  check(
    '红：单列可空唯一索引也逐条点名',
    r.problems.length === 1 && /t_demo\.ref_id/.test(r.problems[0]),
    r.problems.join(' | ')
  );
}

// ── ② 真实树：V565/V566 必须绿；V552/V556 必须红 ───────────────────────────
const allFiles = readdirSync(MIGRATION_DIR)
  .filter((f) => VERSIONED.test(f))
  .map((f) => ({ name: f, version: VERSIONED.exec(f)[1] }))
  .sort((a, b) => {
    const pa = a.version.split(/[._]+/).filter(Boolean).map(Number);
    const pb = b.version.split(/[._]+/).filter(Boolean).map(Number);
    for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
      const d = (pa[i] ?? 0) - (pb[i] ?? 0);
      if (d !== 0) return d;
    }
    return a.file.localeCompare(b.file);
  })
  .map(({ name }) => ({ name, sql: readFileSync(join(MIGRATION_DIR, name), 'utf8') }));
const realEvidence = buildColumnEvidence(allFiles);

function judgeFile(name) {
  const sql = readFileSync(join(MIGRATION_DIR, name), 'utf8');
  return judge(parseUniqueIndexes(sql, name), realEvidence);
}

{
  const r = judgeFile('V565__warehouse_movement_idempotency_index_fix.sql');
  check(
    '真实树绿：V565 部分索引（WHERE idempotency_key IS NOT NULL）',
    r.problems.length === 0,
    r.problems.join(' | ')
  );
}
{
  const r = judgeFile('V566__stocktake_line_null_bin_unique.sql');
  check(
    '真实树绿：V566 表达式索引（COALESCE(bin_id,-1)）',
    r.problems.length === 0,
    r.problems.join(' | ')
  );
}
{
  const r = judgeFile('V563__platform_bill_line_refund_no.sql');
  check(
    "真实树：V563 的 COALESCE(platform_refund_no,'') 判绿（不是靠豁免）",
    !r.problems.some((p) => /platform_refund_no/.test(p)) && r.exempted.length === 0,
    r.problems.join(' | ')
  );
}
{
  const r = judgeFile('V552__warehouse_movement_idempotency.sql');
  check(
    '真实树红：V552 的 uk_wh_movement_ref_business 必须点名可空 bin_id',
    r.problems.some(
      (p) => /uk_wh_movement_ref_business/.test(p) && /warehouse_movement\.bin_id/.test(p)
    ),
    r.problems.join(' | ')
  );
}
{
  const r = judgeFile('V556__stocktake_line_unique_add_bin.sql');
  check(
    '真实树红：V556 的 ux_stocktake_line_stk_sku_batch_bin 必须点名可空 bin_id',
    r.problems.some(
      (p) =>
        /ux_stocktake_line_stk_sku_batch_bin/.test(p) && /warehouse_stocktake_line\.bin_id/.test(p)
    ),
    r.problems.join(' | ')
  );
}

// ── ③ 门禁 CLI 在当前树必须绿 ─────────────────────────────────────────────
{
  const r = await runAsync(
    process.execPath,
    [join(ROOT, 'scripts/check-unique-index-nullable.mjs')],
    {
      cwd: ROOT
    }
  );
  check(
    'CLI：当前树 rc=0',
    r.status === 0,
    `rc=${r.status} ${(r.stderr || r.stdout || '').slice(0, 300)}`
  );
}

if (failures) {
  console.error(`${TAG} RED：${failures} 条断言失败`);
  process.exit(1);
}
console.log(`${TAG} OK：绿/红/豁免/漂移/fail-closed 与真实树双向全部按预期`);
