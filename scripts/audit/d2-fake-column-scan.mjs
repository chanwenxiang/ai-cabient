#!/usr/bin/env node
/**
 * D2「假表格」扫描：表格列引用的字段，在**该表格自己绑定的数据数组**里不存在 ⇒ 该列永远空/「暂无」。
 *
 * 判据（四步，缺一不可）：
 *   ① 按 `<el-table>…</el-table>` 块切分，每块取 `:data="…ARRAY…"` 的数组名；
 *   ② 块内提取列字段：`prop="X"` 与 `row.X` / `scope.row.X` / `item.X`；
 *   ③ 真实浏览器打开该页，拦截 API 响应，**按数组名分组**收集每个元素的 key；
 *   ④ 只有该数组**元素数 > 0** 时才比对（数组为空 ⇒ 数据不足，SKIP，不算假表格）。
 *
 * 为什么必须按块 + 按数组分组（2026-12-01 第一版踩坑）：
 *   第一版全局收集 key、全局提取 row.X，结果 8 页里 6 页判红——因为
 *   页面通常返回多个数组（`devices` 有数据、`topSkus` 空），全局 key 掩盖不了空数组，
 *   而无数据数组又被当成「字段不存在」。这类误报会让报告直接失去可信度。
 *
 * 用法：
 *   node scripts/audit/d2-fake-column-scan.mjs [--limit N] [--only 关键字] [--json 路径]
 */
import fs from 'node:fs';
import path from 'node:path';
import { chromium } from 'playwright';

const ROOT = process.cwd();
const BASE = 'http://127.0.0.1:5175/admin';
const argv = process.argv;
const LIMIT = argv.includes('--limit') ? Number(argv[argv.indexOf('--limit') + 1]) : 999;
const ONLY = argv.includes('--only') ? argv[argv.indexOf('--only') + 1] : '';

if (!fs.existsSync('.tmp/admin-auth.json')) {
  console.error('缺少 .tmp/admin-auth.json（先跑 .tmp/pw-login.mjs 登录）');
  process.exit(1);
}

function parseRoutes() {
  const src = fs
    .readFileSync(path.join(ROOT, 'clients/admin-vue/src/router/index.ts'), 'utf8')
    .split(/\r?\n/)
    .map((l) => l.replace(/\/\/.*$/, ''))
    .join('\n');
  const body = src.slice(
    src.indexOf('const bizChildren'),
    src.indexOf('const router = createRouter')
  );
  const offsets = [...body.matchAll(/path: '/g)].map((m) => m.index);
  const out = [];
  for (let i = 0; i < offsets.length; i++) {
    const seg = body.slice(offsets[i], offsets[i + 1] ?? body.length);
    const comp = (seg.match(/import\('@\/(views\/[^']+)'\)/) || [])[1];
    if (!comp) continue;
    const p = (seg.match(/path: '([^']*)'/) || [])[1];
    if (p.includes(':')) continue;
    out.push({ route: '/' + p, view: comp });
  }
  return out;
}

const stripLineComments = (s) =>
  s
    .split(/\r?\n/)
    .map((l) => {
      const i = l.indexOf('//');
      return i < 0 ? l : l.slice(0, i) + ' '.repeat(l.length - i);
    })
    .join('\n');

/**
 * 从一个列区块里提取字段，并标记该字段是否**前端已做空值守卫**。
 *
 * 🔴 为什么需要 guarded（2026-12-01 实测）：`OrderReadModel` 类上有
 *   `@JsonInclude(NON_NULL)`，值为 null 的字段**根本不出现**在响应里。若列写了
 *   `v-if="row.refundedAt"` 或 `row.payTradeNo || row.paymentOperationId`，
 *   说明作者本就预期它可能为空 ⇒ 这是正常工作，不是「假表格」。
 *   不区分就会把「合法的可空字段」全判成缺陷（本次误报了 3 条）。
 */
function collectColFields(block) {
  const map = new Map(); // field -> guarded
  for (const col of block.matchAll(
    /<el-table-column\b[\s\S]*?<\/el-table-column>|<el-table-column\b[^>]*\/>/g
  )) {
    if (/type="(expand|selection|index)"/.test(col[0])) continue;
    const seg = col[0];
    for (const f of seg.matchAll(/\b(?:row|scope\.row|item)\.([A-Za-z_$][\w$]*)/g)) {
      const field = f[1];
      const guarded =
        new RegExp(`v-if="[^"]*\\b(?:row|scope\\.row|item)\\.${field}\\b`).test(seg) ||
        new RegExp(`\\b(?:row|scope\\.row|item)\\.${field}\\s*(?:\\|\\||\\?\\?|\\?)`).test(seg);
      map.set(field, Boolean(map.get(field)) || guarded);
    }
    for (const f of seg.matchAll(/prop="([A-Za-z_$][\w$]*)"/g)) {
      if (!map.has(f[1])) map.set(f[1], false);
    }
  }
  for (const skip of ['index', '$index', 'length', 'toString', 'value', 'label', 'key'])
    map.delete(skip);
  return [...map.entries()].map(([field, guarded]) => ({ field, guarded }));
}

/**
 * 从 View 源码解析表格：两种形态
 *   ① `<el-table :data="…ARRAY…">` —— 能精确映射到接口数组名；
 *   ② `<CrudTable :table="crudXxx">` —— admin 有 61 个页面用它，列写在**默认插槽**里，
 *      没有 el-table 包裹，数据是 useCrudTable 映射后的 rows，无法静态对上接口数组名
 *      ⇒ 标记为 `__crud__`，运行时用「所有非空数组的 key 并集」比对（宽松但不会漏页面）。
 */
function extractTables(viewRel) {
  const abs = path.join(ROOT, 'clients/admin-vue/src', viewRel);
  if (!fs.existsSync(abs)) return [];
  const src = stripLineComments(fs.readFileSync(abs, 'utf8'));
  const tables = [];

  // ① CrudTable 块
  const crudRanges = [];
  for (const m of src.matchAll(/<CrudTable\b[\s\S]*?<\/CrudTable>/g)) {
    crudRanges.push([m.index, m.index + m[0].length]);
    const fields = collectColFields(m[0]);
    if (fields.length) tables.push({ arrName: '__crud__', fields, kind: 'CrudTable' });
  }

  // ② el-table 块（先挖掉 CrudTable 范围，避免两套结构互相串味——2026-12-01 实测：
  //    不挖会把 CrudTable 展开行里的 row.x 错挂到别处的 :data 数组上，产出误报）
  let rest = src;
  for (const [s, e] of crudRanges) rest = rest.slice(0, s) + ' '.repeat(e - s) + rest.slice(e);

  for (const m of rest.matchAll(/<el-table\b[\s\S]*?<\/el-table>/g)) {
    const block = m[0];
    const dataExpr = (block.match(/:data="([^"]+)"/) || [])[1];
    if (!dataExpr) continue;
    const ids = (dataExpr.match(/[A-Za-z_$][\w$]*/g) || []).filter(
      (x) => !['data', 'row', 'item', 'scope', 'value', 'items'].includes(x)
    );
    const arrName = ids.pop() || '';
    if (!arrName) continue;
    const fields = collectColFields(block);
    if (fields.length) tables.push({ arrName, fields, kind: 'el-table' });
  }
  return tables;
}

/** 按数组名分组收集 key：{ arrName: Set<key>, __count__: n } */
function collectByArray(node, groups, depth = 0) {
  if (depth > 6 || node === null || typeof node !== 'object') return;
  if (Array.isArray(node)) {
    for (const it of node) collectByArray(it, groups, depth + 1);
    return;
  }
  for (const [k, v] of Object.entries(node)) {
    if (Array.isArray(v) && v.length && typeof v[0] === 'object' && v[0] !== null) {
      if (!groups.has(k)) groups.set(k, { keys: new Set(), count: 0 });
      const g = groups.get(k);
      g.count = Math.max(g.count, v.length);
      for (const el of v) {
        if (el && typeof el === 'object') for (const kk of Object.keys(el)) g.keys.add(kk);
      }
    }
    collectByArray(v, groups, depth + 1);
  }
}

const routes = parseRoutes()
  .filter((r) => (ONLY ? r.route.includes(ONLY) : true))
  .slice(0, LIMIT);
const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({
  viewport: { width: 1600, height: 1000 },
  storageState: '.tmp/admin-auth.json'
});

const findings = [];
const skipped = [];
const authBroken = [];
let tableCount = 0;

for (const r of routes) {
  const tables = extractTables(r.view);
  if (!tables.length) continue;
  tableCount += tables.length;

  const page = await ctx.newPage();
  const groups = new Map();
  page.on('response', async (res) => {
    if (!res.url().includes('/api/v2/ops/admin/')) return;
    try {
      const j = await res.json();
      if (j?.data != null) collectByArray(j.data, groups);
    } catch {
      /* 非 JSON */
    }
  });

  try {
    await page.goto(`${BASE}${r.route}`, { waitUntil: 'networkidle', timeout: 25000 });
    await page.waitForTimeout(1200);
  } catch {
    /* 超时用已抓数据 */
  }

  // 🔴 页面健康检查：登录态失效/权限加载失败时页面不会发业务请求，
  // 此时「数组为空」是环境问题，不是数据问题。必须单独归类，否则会把
  // 「没加载出来」误报成「没有假表格」（2026-12-01 实测：token 过期导致 3 张表被误判为无数据）。
  const bodyText = await page
    .locator('body')
    .innerText()
    .catch(() => '');
  const broken = /权限加载失败|无权访问|页面不存在|重新登录/.test(bodyText);
  if (broken) {
    const hit = (bodyText.match(/权限加载失败|无权访问|页面不存在/) || ['未知'])[0];
    skipped.push({ route: r.route, arrName: '(整页)', reason: `页面未正常加载：${hit}` });
    authBroken.push(r.route);
    await page.close();
    continue;
  }

  for (const t of tables) {
    let keys;
    let rowsSeen;
    if (t.arrName === '__crud__') {
      // CrudTable：数据是 useCrudTable 映射后的 rows，静态对不上接口数组名。
      // 🔴 不能用「所有非空数组的并集」（2026-12-01 实测：页面右侧的待办/审批数组
      //    taskId/instanceId/bizType… 会把并集污染，导致 54 张业务表全被误判）。
      // 正解：选与该表格列字段**重合度最高**的非空数组；重合度 <50% 说明找不到它的数据源
      // （多为该表本身没数据），此时 SKIP，不下结论。
      let best = null;
      let bestOverlap = 0;
      for (const g of groups.values()) {
        if (!g.count) continue;
        const hit = t.fields.filter((f) => g.keys.has(f.field)).length;
        const overlap = t.fields.length ? hit / t.fields.length : 0;
        if (overlap > bestOverlap) {
          bestOverlap = overlap;
          best = g;
        }
      }
      if (!best || bestOverlap < 0.6) {
        skipped.push({
          route: r.route,
          arrName: 'CrudTable',
          reason: `无匹配数据源（最高重合度 ${(bestOverlap * 100).toFixed(0)}%，阈值 60%）`
        });
        continue;
      }
      keys = best.keys;
      rowsSeen = best.count;
    } else {
      const g = groups.get(t.arrName);
      if (!g || g.count === 0) {
        skipped.push({ route: r.route, arrName: t.arrName, reason: '数组为空/未出现' });
        continue;
      }
      keys = g.keys;
      rowsSeen = g.count;
    }
    const missing = t.fields.filter((f) => !keys.has(f.field) && !f.guarded).map((f) => f.field);
    if (missing.length) {
      findings.push({
        route: r.route,
        view: r.view,
        arrName: t.arrName,
        rowsSeen,
        missing,
        totalFields: t.fields.length,
        arrKeys: [...keys]
      });
    }
  }
  await page.close();
}

await browser.close();

if (authBroken.length) {
  console.log(
    `\n🔴 ${authBroken.length} 个页面未正常加载（登录态/权限问题），本次结论**不完整**：`
  );
  authBroken.forEach((r) => console.log(`   ${r}`));
  console.log(`   处置：重跑 .tmp/pw-login.mjs 刷新登录态后再扫。\n`);
}
console.log(
  `页面 ${routes.length} 个，表格 ${tableCount} 张；可判定后：疑似假表格 ${findings.length} 处，跳过 ${skipped.length} 处\n`
);
for (const f of findings) {
  console.log(`  ${f.route} → :data="${f.arrName}"（${f.rowsSeen} 行）`);
  console.log(`      列字段缺失 ${f.missing.length}/${f.totalFields}：${f.missing.join(', ')}`);
  console.log(
    `      该数组实际 key：${f.arrKeys.slice(0, 12).join(', ')}${f.arrKeys.length > 12 ? '…' : ''}`
  );
}
if (!findings.length) console.log('  （无）');
if (skipped.length) {
  console.log(`\n跳过（数组为空，不能算假表格）：`);
  for (const s of skipped.slice(0, 15)) console.log(`  ${s.route} → ${s.arrName}`);
  if (skipped.length > 15) console.log(`  … 其余 ${skipped.length - 15}`);
}

const outPath = argv.includes('--json')
  ? argv[argv.indexOf('--json') + 1]
  : '.tmp/d2-fake-column-result.json';
fs.mkdirSync(path.dirname(outPath), { recursive: true });
fs.writeFileSync(
  outPath,
  JSON.stringify({ tableCount, findings, skipped, authBroken }, null, 2),
  'utf8'
);
console.log(`\n明细已写 ${outPath}`);
