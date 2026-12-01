#!/usr/bin/env node
/**
 * D3「半空壳」扫描：后端暴露了写接口（POST/PUT/DELETE/PATCH），但四端前端**从未引用**
 * ⇒ 功能没有入口，属于「只能看不能改」或「接口存在但没人用」的半空壳。
 *
 * 为什么不用「路径精确比对」：前端路径是 `'${ops}/merchants/' + id + '/role-templates'` 这类
 * 拼接/模板串，精确归一化要展开多级常量，容易假阴（把有调用判成无调用）。改用
 * **资源段启发式**：取后端路径去掉参数占位后的末两个段作搜索词，在四端 src 全文里查。
 * 资源名（role-templates、margin-locks…）通常唯一，误报可控；每条结论都带搜索词，可人工复核。
 *
 * 归属推断（仅用于分组，不参与判定）：
 *   /api/v2/ops/admin/**  → 管理后台
 *   /api/v2/merchant/**   → 商户端（后台也可能用）
 *   /api/v2/**（其余）     → 消费者端 / 公共
 *   /internal/**          → 内部服务调用（不属任何端，单列）
 *
 *   node scripts/audit/d3-half-shell-scan.mjs [--json 路径]
 */
import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const CLIENT_DIRS = [
  { key: 'admin', label: '管理系统', dir: 'clients/admin-vue/src' },
  { key: 'consumer', label: '消费者小程序(含支付宝)', dir: 'clients/consumer-mp/src' },
  { key: 'merchant', label: '商户小程序', dir: 'clients/merchant-mp/src' }
];

function walk(dir, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (ent.name === 'node_modules' || ent.name === 'dist') continue;
      walk(p, acc);
    } else if (/\.(ts|js|vue|axml)$/.test(ent.name)) acc.push(p);
  }
  return acc;
}

// ── Step 1：后端写接口 ────────────────────────────────────────────────
const BACKEND_DIRS = ['services/trade-service/src/main/java'];
const backendFiles = BACKEND_DIRS.flatMap((d) => walkApiJava(path.join(ROOT, d)));

function walkApiJava(dir, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (ent.name === 'test') continue;
      walkApiJava(p, acc);
    } else if (/Controller\.java$/.test(ent.name)) acc.push(p);
  }
  return acc;
}

const WRITE_RE =
  /@(Post|Put|Delete|Patch)Mapping\s*\(\s*(?:value\s*=\s*)?(?:path\s*=\s*)?"([^"]*)"/g;
const CLASS_MAPPING_RE = /@RequestMapping\s*\(\s*(?:value\s*=\s*)?(?:path\s*=\s*)?"([^"]*)"/;

const normalize = (p) =>
  p
    .split('?')[0]
    .replace(/\{[^}]*\}/g, ':p')
    .replace(/\$\{[^}]*\}/g, ':p')
    .replace(/\/+$/, '')
    .replace(/\/{2,}/g, '/') || '/';

const endpoints = [];
for (const abs of backendFiles) {
  const src = fs.readFileSync(abs, 'utf8');
  const rel = path.relative(ROOT, abs).replace(/\\/g, '/');
  const classM = CLASS_MAPPING_RE.exec(src);
  const base = classM ? classM[1] : '';
  // 只收「写」映射；同一方法上可能同时有 @RequiresPermissions
  for (const m of src.matchAll(WRITE_RE)) {
    const method = m[1].toUpperCase();
    const sub = m[2] || '';
    const full = normalize(`${base}/${sub}`);
    // 权限码：取该映射后 400 字符内最近的 @RequiresPermissions / @PreAuthorize
    const tail = src.slice(m.index, m.index + 400);
    const perm =
      (/@RequiresPermissions\(\s*(?:\{[^}]*\}|"[^"]*")/.exec(tail) || [])[0]?.replace(
        /@RequiresPermissions\(\s*/,
        ''
      ) ||
      (/hasAuthority\('([^']+)'\)/.exec(tail) || [])[1] ||
      '';
    endpoints.push({
      file: rel,
      method,
      path: full,
      base,
      perm: perm.replace(/["{}]/g, '').slice(0, 60)
    });
  }
}

// ── Step 2：前端文本索引（四端全量源码拼一份，便于整词检索） ────────────
const SHARED_DIRS = ['packages/shared-api/src'];
const sharedText = SHARED_DIRS.flatMap((d) => walk(path.join(ROOT, d)))
  .map((f) => fs.readFileSync(f, 'utf8'))
  .join('\n');

const clientText = {};
for (const c of CLIENT_DIRS) {
  const files = walk(path.join(ROOT, c.dir));
  clientText[c.key] = files.map((f) => fs.readFileSync(f, 'utf8')).join('\n') + '\n' + sharedText;
  clientText[c.key + ':files'] = files.length;
}

/** 用「末两个非参数段」作为搜索词，如 /x/merchants/:p/role-templates ⇒ role-templates + merchants */
function keywordsOf(p) {
  const segs = p.split('/').filter((s) => s && s !== ':p');
  return segs.slice(-2);
}

function referencedIn(text, kws) {
  if (!kws.length) return false;
  // 末段必须有；上一段也必须有（避免 role-templates 这种通用词单独命中造成假阴）
  return kws.every((k) => text.includes(k));
}

const ownedBy = (p) => {
  if (p.startsWith('/api/v2/ops/admin')) return 'admin';
  if (p.startsWith('/internal')) return 'internal';
  if (p.startsWith('/api/v2/merchant')) return 'merchant';
  return 'consumer';
};

const rows = [];
for (const e of endpoints) {
  const kws = keywordsOf(e.path);
  const owner = ownedBy(e.path);
  const hits = Object.fromEntries(
    CLIENT_DIRS.map((c) => [c.key, referencedIn(clientText[c.key], kws)])
  );
  const anyHit = Object.values(hits).some(Boolean);
  const isCallback = /(notify|callback|webhook|return-url)/.test(e.path);
  rows.push({
    ...e,
    keywords: kws,
    owner,
    hits,
    orphan: !anyHit && !isCallback && owner !== 'internal'
  });
}

// ── 自检：解析器先用已知样本校验自己（铁律）─────────────────────────────
// 登录接口前端必然调用（admin 登录链路）。若它被判成「零引用」，
// 说明索引面不全或匹配逻辑失效 ⇒ 后面所有结论都不可信，直接红退出。
const SELF_CHECK_PATH = '/api/v2/auth/admin-password-login';
const selfCheck = rows.find((r) => r.path === SELF_CHECK_PATH);
if (!selfCheck) {
  console.error(`[自检失败] 没有解析到后端接口 ${SELF_CHECK_PATH} —— 后端解析失效`);
  process.exit(1);
}
if (selfCheck.orphan) {
  console.error(
    `[自检失败] ${SELF_CHECK_PATH} 被判为「前端零引用」，但登录必然调用它 ⇒ 索引面/匹配逻辑失效，结论不可信`
  );
  process.exit(1);
}

// ── Step 3：输出 ─────────────────────────────────────────────────────
const orphans = rows.filter((r) => r.orphan);
const byOwner = {};
for (const r of orphans) byOwner[r.owner] = (byOwner[r.owner] || 0) + 1;

console.log(`后端写接口 ${rows.length} 个（${backendFiles.length} 个 Controller）`);
console.log(
  `四端源码：${CLIENT_DIRS.map((c) => `${c.label} ${clientText[c.key + ':files']} 文件`).join(' / ')}`
);
console.log(`\n前端零引用的写接口：${orphans.length} 个（按归属：${JSON.stringify(byOwner)}）`);

const ORDER = ['admin', 'merchant', 'consumer', 'internal'];
const OWNER_LABEL = {
  admin: '管理后台',
  merchant: '商户端',
  consumer: '消费者端/公共',
  internal: '内部调用'
};
for (const o of ORDER) {
  const list = orphans.filter((r) => r.owner === o);
  if (!list.length) continue;
  console.log(`\n===== ${OWNER_LABEL[o]}（${list.length}）=====`);
  for (const r of list) {
    console.log(`  ${r.method.padEnd(6)} ${r.path}`);
    console.log(
      `         搜索词=${r.keywords.join(' + ')} | ${r.file.split('/').pop()}${r.perm ? ' | perm=' + r.perm : ''}`
    );
  }
}

const outPath = process.argv.includes('--json')
  ? process.argv[process.argv.indexOf('--json') + 1]
  : '.tmp/d3-half-shell-result.json';
fs.mkdirSync(path.dirname(outPath), { recursive: true });
fs.writeFileSync(
  outPath,
  JSON.stringify({ total: rows.length, orphanCount: orphans.length, byOwner, rows }, null, 2),
  'utf8'
);
console.log(`\n明细已写 ${outPath}`);
