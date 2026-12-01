#!/usr/bin/env node
/**
 * D1 v2「假控件」扫描：有 UI、但配置字段**没有任何消费点**（后端业务读 + 四端前端消费都为 0）。
 *
 * 🔴 v1 的教训（2026-12-01 两次险些误删）：
 *   v1 只扫**后端 Java** 的读取面，结果把两个「跨端配置」判成了假控件——
 *   `useStockingList` 后端零业务读取，但商户端首页用它控制备货单入口显隐（home.vue:387）；
 *   `replenishInputType` 后端零读取，但商户端补货页用它切换录入模式（replenishment.vue:529）。
 *   配置存后端、前端消费是标准模式 ⇒ **读取面全集 = 后端业务读 + 四端前端消费**。
 *   另外同名 getter 会串台（`MerchantDeviceSettingsDto.deviceType` 撞上 `DeviceInfo.getDeviceType`），
 *   跨行三元（`? … :` 换行）会漏判真读——v1 因此 13 条里 5 条是误报。
 *
 * 输出分三类：
 *   假控件  ：有 UI 绑定（admin/merchant-mp），且后端真读=0、四端前端消费=0
 *   遗留字段：无 UI 绑定、也无消费（如已下线的 stockingType/tallyMode——UI 删了字段还在）
 *   合法    ：有绑定且有消费（含跨端消费），或有后端真读
 *
 * 用法：node scripts/audit/d1-writeonly-config-scan.mjs
 */
import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const DTO_DIR = path.join(
  ROOT,
  'services/common/common-core/src/main/java/com/aicabinet/common/dto'
);

/** 后端扫描面 */
const BACKEND_DIRS = [
  'services/trade-service/src/main/java',
  'services/common/common-core/src/main/java'
];
/** 前端扫描面（读取面全集必须含前端——v1 只扫后端差点误删 3 个合法配置） */
const FRONTEND_DIRS = [
  'clients/admin-vue/src',
  'clients/consumer-mp/src',
  'clients/merchant-mp/src',
  'packages/shared-uni/src'
];

function walk(dir, acc = [], extRe) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (/node_modules|dist|target|\.git/.test(ent.name)) continue;
      walk(p, acc, extRe);
    } else if (extRe.test(ent.name)) acc.push(p);
  }
  return acc;
}

const maskComments = (src) =>
  src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1 ');

// ── 前端索引：每个字段的「绑定次数」与「消费次数」 ───────────────────────
const feBind = new Map(); // field -> [位置]
const feUse = new Map(); // field -> [位置]（非绑定的消费引用）

const feFiles = [
  ...FRONTEND_DIRS.flatMap((d) => walk(path.join(ROOT, d), [], /\.vue$/)),
  ...FRONTEND_DIRS.flatMap((d) => walk(path.join(ROOT, d), [], /\.ts$/))
];
const feText = feFiles.map((abs) => {
  const rel = path.relative(ROOT, abs).replace(/\\/g, '/');
  const src = maskComments(fs.readFileSync(abs, 'utf8'));
  return { rel, src };
});

for (const { rel, src } of feText) {
  // 绑定：v-model="…X" / :checked="…X" / checked="…X"
  for (const m of src.matchAll(/(?:v-model|:checked|checked)="[^"]*\b([A-Za-z_$][\w$]*)"/gm)) {
    const field = m[1];
    if (!feBind.has(field)) feBind.set(field, []);
    feBind.get(field).push(rel);
  }
  // 消费：字段名的任意引用，但绑定行之外才算消费
  for (const m of src.matchAll(/\b([A-Za-z_$][\w$]*)\b/g)) {
    const field = m[1];
    if (!feBind.has(field) && !feUse.has(field)) continue;
    const lineStart = src.lastIndexOf('\n', m.index) + 1;
    const lineEnd = src.indexOf('\n', m.index);
    const line = src.slice(lineStart, lineEnd === -1 ? src.length : lineEnd);
    if (/v-model|:checked|checked=/.test(line)) continue; // 绑定行不算消费
    if (!feUse.has(field)) feUse.set(field, []);
    feUse.get(field).push(rel);
  }
}

// ── 配置类 DTO 字段提取 ────────────────────────────────────────────────
const dtoFiles = walk(DTO_DIR, [], /\.java$/).filter((f) =>
  /Config|Settings|Preference/i.test(path.basename(f))
);

const allLines = [];
for (const d of BACKEND_DIRS) {
  for (const abs of walk(path.join(ROOT, d), [], /\.java$/)) {
    const rel = path.relative(ROOT, abs).replace(/\\/g, '/');
    if (/\.test\.java$/.test(rel)) continue;
    const src = maskComments(fs.readFileSync(abs, 'utf8'));
    src.split(/\r?\n/).forEach((line, i) => allLines.push({ rel, line, no: i + 1 }));
  }
}

const results = [];

for (const f of dtoFiles) {
  const src = maskComments(fs.readFileSync(f, 'utf8'));
  const m = /record\s+(\w+)\s*\(([\s\S]*?)\)\s*\{/.exec(src);
  if (!m) continue;
  const dtoName = m[1];
  const fields = m[2]
    .split(',')
    .map((s) => s.trim().split(/\s+/).pop())
    .filter((name) => /^[a-z][A-Za-z0-9]*$/.test(name));

  for (const field of fields) {
    // ① 后端使用点分类
    const getter = `get${field[0].toUpperCase()}${field.slice(1)}()`;
    let realRead = 0;
    const backendSamples = [];
    for (const u of allLines) {
      if (!u.line.includes(getter)) continue;
      if (/\.set[A-Z]/.test(u.line)) continue; // 写
      if (/log\.|audit|appendLog/i.test(u.line) && /"/.test(u.line)) continue; // 日志
      if (/new\s+\w+Dto\(|to\w*Dto\(/.test(u.line)) continue; // 透传（new 行）
      if (/if\s*\(|switch\s*\(|\.filter|\.map\(|== |!= |> ?\d|< ?\d|\? .+: /.test(u.line)) {
        realRead++;
        backendSamples.push(`${u.rel}:${u.no}`);
        continue;
      }
      backendSamples.push(`${u.rel}:${u.no} (uncategorized)`);
    }
    // ② 前端消费（绑定之外）
    const feConsume = (feUse.get(field) || []).length;
    // ③ UI 绑定
    const binds = feBind.get(field) || [];

    const hasUi = binds.length > 0;
    const consumed = realRead > 0 || feConsume > 0;
    const kind = hasUi && !consumed ? '假控件' : !hasUi && !consumed ? '遗留字段' : '合法';

    if (kind !== '合法') {
      results.push({
        dto: dtoName,
        field,
        kind,
        uiBinds: binds.slice(0, 4),
        feConsumeCount: feConsume,
        realRead,
        backendSamples: backendSamples.slice(0, 4)
      });
    }
  }
}

// ── 输出 ────────────────────────────────────────────────────────────────
const fake = results.filter((r) => r.kind === '假控件');
const legacy = results.filter((r) => r.kind === '遗留字段');
console.log(
  `配置类 DTO ${dtoFiles.length} 个；假控件候选 ${fake.length}，遗留字段（无 UI）${legacy.length}\n`
);

if (fake.length) {
  console.log('===== 假控件（有 UI、无人消费）=====');
  for (const r of fake) {
    console.log(`  ${r.dto}.${r.field}  绑定于：${r.uiBinds.join(' , ')}`);
    console.log(`      后端真读=${r.realRead} 前端消费=${r.feConsumeCount}`);
    r.backendSamples.forEach((s) => console.log(`        ${s}`));
  }
}
if (legacy.length) {
  console.log('\n===== 遗留字段（UI 已删，字段仍在 DTO/实体/表）=====');
  for (const r of legacy) console.log(`  ${r.dto}.${r.field}`);
}

fs.writeFileSync(
  path.join(ROOT, '.tmp/d1-writeonly-result.json'),
  JSON.stringify({ fake, legacy }, null, 2),
  'utf8'
);
console.log('\n明细已写 .tmp/d1-writeonly-result.json');
