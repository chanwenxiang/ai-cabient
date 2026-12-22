#!/usr/bin/env node
/**
 * 前端 prod 依赖审计门禁。
 * uni-app 锁死的 vite/esbuild 传递漏洞列入 IGNORE_GHSAS（仅构建链，非运行时产物），
 * 其余 moderate+ 一律失败，防止新 CVE 静默进入。
 *
 *   node scripts/audit-frontend-deps.mjs
 *   pnpm audit:frontend
 */
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');

/**
 * @dcloudio/uni-app-vite → vite@5.4.x / esbuild，无法单独大升而不拆 uni 工具链。
 * 升级 uni 主版本后再复核并删条目。
 */
const IGNORE_GHSAS = new Set([
  'GHSA-fx2h-pf6j-xcff', // vite high — uni 传递
  'GHSA-4w7w-66w2-5vf9', // vite moderate — uni 传递
  'GHSA-v6wh-96g9-6wx3', // vite moderate — uni 传递
  'GHSA-67mh-4wv8-2f99', // esbuild moderate — uni 传递
  // 2026-11-18 CI 新报：picomatch <=4.0.7 ReDoS，经 @dcloudio/uni-cli-shared →
  // @rollup/pluginutils / unimport 进入，只参与 uni 编译期的 glob 展开，不进 mp-weixin 产物。
  // npm advisory 的 patched_versions = "<0.0.0"、recommendation = "None" ⇒ **官方尚无修复版本**，
  // 且 uni 工具链锁版本不能单独大升（铁律 22）。触发条件是恶意 glob 模式，非用户可控输入。
  // 升级 uni 工具链或官方出补丁后必须删掉本条。
  'GHSA-fc5q-39xc-vjpf', // picomatch high — uni 编译期传递，无 OSS 修复
  // 2026-12-02 npm audit 库新增通告，依赖路径实测全部为 @dcloudio/uni-* 传递
  // （pnpm audit --prod --json findings 路径取证），uni 锁 3.0.0-4010520240507001
  // 不可单独升级（铁律 22）。升级 uni 或官方出补丁后必须删掉这三条。
  'GHSA-37g9-w4hg-h9qr', // ws high — uni-mp-weixin 传递（构建/模拟器侧；小程序运行时无 Node ws）
  'GHSA-c859-jr93-m5j4', // minimatch moderate — uni-cli-shared > unplugin-auto-import 构建链
  'GHSA-6jpm-p5cq-9q44', // terser moderate — uni-app-vite > vite 构建链（sourcemap 不上生产）
  // 2026-12-04 npm 通告新增（CI 2026-12-05 首红）。两条都是 vue-i18n 的 **SSR sanitize** 漏洞，
  // 依赖路径实测唯一：根 overrides 钉的 @intlify/core-base@9.14.5 ← @dcloudio/uni-cli-shared（编译期）。
  // 不忽略的理由逐条排除：
  //   ① 本仓没有 SSR：三端都是 SPA / mp-weixin，无 vue/server-renderer 渲染路径；
  //   ② 全仓无 useI18n/createI18n 调用（grep 0 命中），不存在 escapeParameter 与不可信翻译；
  //   ③ uni 运行时用自研 @dcloudio/uni-i18n，不经 vue-i18n 的 sanitize；
  //   ④ @intlify 官方明确 v9/v10 不再修复（advisory："v9 and v10 are not supported"），
  //      而 uni 锁 3.0.0-4010520240507001 不能单独大升（铁律 22）。
  // 2026-12-22 同族新增 GHSA-7356-3q55-jvxm（@intlify/shared / core-base 9.14.5，unquoted attr
  // 内引号绕过 sanitizer）：影响面/不可利用依据同上述四条，v9/v10 仍无修复版；升级 uni 工具链
  // 后必须删掉以下三条并重跑本门禁。
  'GHSA-9qc3-h48f-7h96', // vue-i18n high — @intlify/core-base 9.14.5（uni 编译期传递，无 SSR）
  'GHSA-786j-gfwp-vhm5', // vue-i18n moderate — 同上
  'GHSA-7356-3q55-jvxm', // vue-i18n high — @intlify/shared / core-base 9.14.5（同族 sanitize，无 SSR）
  // 2026-12-17 npm 通告新增（CI run 49984526727 首红）：Vite dev server 解析器任意代码执行
  // （CVE-2026-140097，critical）。入口唯一：@dcloudio/uni-app-vite → @vitejs/plugin-vue →
  // vite@5.4.21；通告修复线为 >=6.4.6（无 5.x 补丁），uni 锁 3.0.0-4010520240507001 不能单独大升。
  // 影响条件仅限显式对网络暴露的 Vite dev server（--host / server.host）；本仓两端
  // vite.config.ts 的 server.host 均为 127.0.0.1，且生产只消费静态构建产物、不运行 dev server。
  // 升级 uni 工具链或补齐 5.x 补丁后必须删掉本条。
  'GHSA-p4f5-76q4-ffq7' // vite critical — uni 编译期传递，仅 dev server 且未对外暴露
]);

const SEVERITY_RANK = { critical: 4, high: 3, moderate: 2, low: 1, info: 0 };
const FAIL_AT_OR_ABOVE = SEVERITY_RANK.moderate;

function collectGhsaIds(entry, out) {
  if (!entry) return;
  for (const via of entry.via || []) {
    if (typeof via === 'string') continue;
    const id = via.url?.match(/GHSA-[a-z0-9-]+/i)?.[0] || via.source;
    if (typeof id === 'string' && id.startsWith('GHSA-')) out.add(id);
    if (via.severity) entry._severities = entry._severities || new Set();
    if (via.severity) entry._severities.add(String(via.severity).toLowerCase());
  }
}

const r = spawnSync(
  'pnpm',
  ['audit', '--registry', 'https://registry.npmjs.org/', '--prod', '--json'],
  { cwd: root, encoding: 'utf8', shell: true, maxBuffer: 20 * 1024 * 1024 }
);

// R15-H2：spawn 自身失败必须 fail-closed。注意 pnpm audit 在「发现漏洞」时本就
// exit 1 且 stdout 仍带完整 JSON——那是正常路径，不能按 status 一刀切；
// 真正的假绿根因是 registry/网络故障时 stdout 为空，被下方 `|| '{}'` 吞成空报告
// → 零 actionable → exit 0（CVE 门禁在基础设施故障时静默绿）。
if (r.error) {
  console.error('[audit-frontend] pnpm audit failed to spawn:', r.error.message);
  process.exit(1);
}
if (!r.stdout || !r.stdout.trim()) {
  console.error(
    `[audit-frontend] pnpm audit produced no stdout (exit=${r.status}, registry/network failure?)`
  );
  console.error((r.stderr || '').slice(-800));
  process.exit(1);
}

let report;
try {
  report = JSON.parse(r.stdout);
} catch {
  console.error('[audit-frontend] failed to parse pnpm audit JSON');
  console.error((r.stderr || r.stdout || '').slice(-800));
  process.exit(1);
}

// R15-H2：结构守门——两种格式任缺其一 = 报告形态不符合预期（上游契约变更/截断），
// 宁可红不可绿。2026-11-11 实证：pnpm 9 的 `--json` 输出是 npm6 老格式（advisories），
// **没有** `vulnerabilities` 键 ⇒ 旧脚本 `report.vulnerabilities || {}` 恒空、
// actionable 恒空、自落地起从未真正拦过任何漏洞（24 条 advisory 全部漏网）。
const vulns = report.vulnerabilities ?? report.advisories;
if (!vulns || typeof vulns !== 'object' || Array.isArray(vulns)) {
  console.error(
    '[audit-frontend] pnpm audit JSON has neither `vulnerabilities` nor `advisories` — treating as failure'
  );
  process.exit(1);
}

const actionable = [];

for (const [name, entry] of Object.entries(vulns)) {
  const ids = new Set();
  collectGhsaIds(entry, ids);
  // pnpm 也可能把 id 放在顶层
  if (entry.github_advisory_id) ids.add(entry.github_advisory_id);

  const severities = new Set(
    [...(entry._severities || [])].concat(
      entry.severity ? [String(entry.severity).toLowerCase()] : []
    )
  );
  if (!severities.size && entry.via) {
    for (const via of entry.via) {
      if (via && typeof via === 'object' && via.severity) {
        severities.add(String(via.severity).toLowerCase());
      }
    }
  }

  const maxRank = Math.max(0, ...[...severities].map((s) => SEVERITY_RANK[s] || 0));
  if (maxRank < FAIL_AT_OR_ABOVE) continue;

  const allIgnored = ids.size > 0 && [...ids].every((id) => IGNORE_GHSAS.has(id));
  if (allIgnored) {
    console.log(`[audit-frontend] ignored (uni toolchain): ${name} ${[...ids].join(',')}`);
    continue;
  }

  actionable.push({
    name,
    severity: [...severities].sort((a, b) => (SEVERITY_RANK[b] || 0) - (SEVERITY_RANK[a] || 0))[0],
    ids: [...ids]
  });
}

// R15-H2：存量基线棘轮（模式同 admin barehex 基线：只减不增、新增必红）。
// 2026-11-11 实测快照：24 条 advisory（low2/moderate13/high11），门禁从未工作期间
// 积累的存量以构建链传递为主（vite/@vue/@intlify/follow-redirects/brace-expansion/
// minimatch/postcss/source-map-js/echarts）——全部固化进基线；今后任何**新增** GHSA
// 直接红，存量靠依赖升级逐条出清后从本列表删除。
const KNOWN_BASELINE_GHSAS = new Set([
  // vite（uni 传递，构建链）
  'GHSA-587h-7wmj-h5pm', // high
  'GHSA-rq7h-c2jc-7f22', // moderate
  'GHSA-r825-w8mm-5pxw', // moderate
  'GHSA-698v-4r3x-3vcv', // moderate
  // source-map-js（vite 传递）
  'GHSA-68fv-2mgg-jv7q', // high
  // follow-redirects（axios 传递）
  'GHSA-q3jh-wrc6-jgq8', // high
  'GHSA-mrwp-f3q8-3g9p', // high
  'GHSA-8r9p-f939-6h3c', // high
  // brace-expansion（minimatch 传递）
  'GHSA-qhr7-859c-m2p7', // high
  'GHSA-6j4f-fj2g-mc7p', // high
  'GHSA-q2hr-2g5m-vwhr', // moderate
  // @vue/server-renderer（vue 3.4 锁版）
  'GHSA-g2v6-rqmx-r4w6', // high
  // @intlify/*（vue-i18n 传递）
  'GHSA-83rm-6c8r-g728', // high
  // postcss-selector-parser（构建链）
  'GHSA-rj75-hqrm-r3gf', // moderate
  // minimatch（构建链）
  'GHSA-g3hv-75wg-m249', // moderate
  // echarts（运行时图表库，待升级出清）
  'GHSA-fgmj-fm8m-jvvx' // moderate
]);

const overBaseline = actionable.filter(
  (a) => !a.ids.length || !a.ids.every((id) => KNOWN_BASELINE_GHSAS.has(id))
);
if (overBaseline.length) {
  console.error('[audit-frontend] NEW vulnerabilities beyond baseline (fail-closed):');
  for (const a of overBaseline) {
    console.error(`  - ${a.name} (${a.severity}) ${a.ids.join(' ') || '(no GHSA id)'}`);
  }
  process.exit(1);
}

if (actionable.length) {
  console.log(
    `[audit-frontend] ${actionable.length} known-baseline vulnerability/advisory entries (ratchet; upgrade to shrink)`
  );
}

console.log('[audit-frontend] OK (prod; uni-locked GHSA ignored)');
process.exit(0);
