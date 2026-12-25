#!/usr/bin/env node
/**
 * 重种 write-endpoint-attribution 基线（S9 第二层棘轮的快照生成器）。
 *
 * 此前基线由一次性的 `.tmp/seed-endpoint-baseline.mjs` 生成、未入库，
 * 于是「总量变化必须重种」只有判据没有工具（2026-12-24 落码自审 A6）。
 * 本脚本复用门禁导出的 controllerEndpoints 解析器，保证快照与判据同源，
 * 不另写一套提取逻辑（两套解析漂移 = 基线自证陷阱）。
 *
 * 用法：
 *   node scripts/seed-write-endpoint-attribution.mjs          # dry-run：只打印差异
 *   node scripts/seed-write-endpoint-attribution.mjs --write  # 写回基线 JSON
 *
 * 棘轮纪律（重种不是放行）：
 *   - maxUnattributed 只许减：新未归因端点会让它顶破旧天花板，门禁继续红，
 *     必须先补审计留痕（或显式人工降基线并在 note 说明），不许靠重种洗白。
 *   - attributed 上升同样打印逐控制器差异，人工复核后再 --write
 *     （解析链放宽/失败路径审计误算都会造假归因）。
 *   - 写注解数 != 解析端点数时拒绝写盘（解析盲区下种出的基线恒绿）。
 */
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { controllerEndpoints } from './check-write-endpoint-attribution.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const BASELINE_PATH = join(ROOT, 'scripts', 'write-endpoint-attribution-baseline.json');
const WRITE_RE = /@(?:Post|Put|Patch|Delete)Mapping/g;
const maskJava = (s) =>
  s.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' ')).replace(/\/\/[^\n]*/g, '');

function walk(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (name.endsWith('.java')) out.push(p);
  }
  return out;
}

const allJava = [
  'trade-service',
  'device-service',
  'common/common-core',
  'jiangyi-gateway'
].flatMap((s) => walk(join(ROOT, 'services', s, 'src', 'main', 'java')));
if (allJava.length === 0) {
  console.error('[seed-write-endpoint-attribution] Java 源提取数=0，拒绝重种（fail-closed）');
  process.exit(1);
}

const controllers = {};
const parseProblems = [];
for (const f of allJava) {
  const src = readFileSync(f, 'utf8');
  WRITE_RE.lastIndex = 0;
  if (!WRITE_RE.test(src)) continue;
  const rel = relative(ROOT, f).replace(/\\/g, '/');
  const { endpoints } = controllerEndpoints(src);
  const annoCount = (maskJava(src).match(WRITE_RE) || []).length;
  if (annoCount !== endpoints.length) {
    parseProblems.push(`${rel}：写注解 ${annoCount} 个但只解析出 ${endpoints.length} 个端点`);
  }
  if (endpoints.length === 0) continue;
  controllers[rel] = {
    endpoints: endpoints.length,
    attributed: endpoints.filter((e) => e.attributed).length
  };
}
if (parseProblems.length) {
  console.error('[seed-write-endpoint-attribution] 解析盲区，拒绝写盘：');
  for (const p of parseProblems) console.error('  - ' + p);
  process.exit(1);
}

const sorted = Object.fromEntries(
  Object.entries(controllers).sort(([a], [b]) => a.localeCompare(b))
);
const totalEndpoints = Object.values(sorted).reduce((n, c) => n + c.endpoints, 0);
const totalAttributed = Object.values(sorted).reduce((n, c) => n + c.attributed, 0);
const unattributed = totalEndpoints - totalAttributed;

const old = JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
const oldControllers = old.controllers || {};
const diffs = [];
for (const [file, c] of Object.entries(sorted)) {
  const o = oldControllers[file];
  if (!o) diffs.push(`+ 新控制器 ${file.split('/').pop()} ${c.attributed}/${c.endpoints}`);
  else if (o.endpoints !== c.endpoints || o.attributed !== c.attributed) {
    diffs.push(
      `~ ${file.split('/').pop()} ${o.attributed}/${o.endpoints} -> ${c.attributed}/${c.endpoints}`
    );
  }
}
for (const file of Object.keys(oldControllers)) {
  if (!sorted[file]) diffs.push(`- 控制器消失 ${file.split('/').pop()}`);
}
console.log(
  `[seed-write-endpoint-attribution] 控制器 ${Object.keys(sorted).length}，端点 ${old.totalEndpoints} -> ${totalEndpoints}，` +
    `归因 ${old.totalAttributed} -> ${totalAttributed}，未归因 ${unattributed}（天花板 maxUnattributed=${old.maxUnattributed}，只许减）`
);
for (const d of diffs) console.log('  ' + d);
if (unattributed > old.maxUnattributed) {
  console.error(
    `  ⚠ 未归因 ${unattributed} > 天花板 ${old.maxUnattributed}：重种后门禁仍红，` +
      '须先补审计留痕或显式人工降基线并在 note 说明，不许靠重种洗白。'
  );
}

if (!process.argv.includes('--write')) {
  console.log('dry-run（未写盘）；复核上列差异后加 --write 重种。');
  process.exit(0);
}

// 保留旧基线的附加字段（unattributedRationale/arithmetic/ceiling 等人工对账记录），
// 只覆盖机器字段；附加字段的数值须人工同步，勿让重种把分类备注整段抹掉。
const extraKeys = Object.keys(old).filter(
  (k) =>
    ![
      'note',
      'seedDate',
      'totalEndpoints',
      'totalAttributed',
      'maxUnattributed',
      'controllers'
    ].includes(k)
);
if (extraKeys.length) {
  console.log(`  ⚠ 保留附加字段 ${extraKeys.join(', ')}，其数值/分类须人工复核同步`);
}
const next = {
  ...old,
  note: old.note,
  seedDate: new Date().toISOString().slice(0, 10),
  totalEndpoints,
  totalAttributed,
  maxUnattributed: Math.min(old.maxUnattributed, unattributed),
  controllers: sorted
};
writeFileSync(BASELINE_PATH, JSON.stringify(next, null, 2) + '\n');
console.log(`已重种 ${relative(ROOT, BASELINE_PATH)}（maxUnattributed=${next.maxUnattributed}）`);
