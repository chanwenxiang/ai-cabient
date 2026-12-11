#!/usr/bin/env node
/**
 * 门禁：merchant-mp 页面若发**写请求**，整页必须至少有一处权限表达。
 *
 * 背景（MA-576，2026-12-11 商户端补审）：`pages/ops-config` 的保存补货配置，
 * 后端 `MerchantPortalService#saveMyOpsConfig` 在服务层强制
 * `merchant:replenishment:request`（控制器注解只是 `view` 粗门），而页面**零权限表达**：
 * 无权限者照样看到 4 个开关、照样能拨动，点保存才 403。同形缺口在 admin 侧已有
 * `check-admin-write-page-perm.mjs`（P3-75/76），本门禁是小程序端的对应物。
 *
 * 判据（贴真实责任边界，不看业务词）：
 *   页面内存在写调用 ⇒ 整页必须至少有一处权限表达。
 *
 * 写调用的识别（🔴 小程序端**没有** method 字面量）：
 *   页面调用 `merchantApi.<fn>(`，而 `<fn>` 在 `utils/merchant-api.ts` 里发的
 *   method 是 POST/PUT/PATCH/DELETE ⇒ 记为写调用。merchant-api 是 `merchantApi = {…}`
 *   对象字面量，逐个 entry 切片后找 method 字面量——比"端点名猜写读"可靠。
 *   另直接 `request(..., 'PUT')` 的调用也算。
 *
 * 为什么是「整页」而不是「逐按钮」：与 admin 同门禁同理由——
 *   逐按钮判据需要「按钮 → handler → API → 后端注解」四段链，静态门禁假阳性极高。
 *   本门禁只钉「**整页零权限表达**」这个最严重形态（MA-576 正是此形态）。
 *   🔴 它是充分条件、不是必要条件：「个别按钮裸奔」页面有别的权限表达时判绿。
 *
 * 刻意不判红（后端注解实测，非人工白名单扩大）：
 *   ① 自助写入的 API 函数：后端只要求 `merchant:portal:access`（页面准入粗门，能进页面就有）
 *      或完全不要求权限 —— 前端再挂商户细门反而误伤：
 *        - `verifyIdentity`：`AccountController#/account/verify` 按登录用户鉴权、无权限注解；
 *        - `notifyWxBind` / `notifyWxUnbind` / `notifyOfficialAccountBindTicket` /
 *          `notifyOfficialAccountUnbind` / `notifySubscribe`：`MerchantPortalController`
 *          只标 `@RequiresPermissions("merchant:portal:access")`。
 *   ② 登录态切换：`merchantLogin` / `logoutMerchantSession` 不属于业务写入权限面。
 *
 * 用法：
 *   node scripts/check-mp-write-page-perm.mjs              # 扫真实仓库
 *   node scripts/check-mp-write-page-perm.mjs --self-test  # 真实文件注入，证明能红
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-mp-write-page-perm]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const MP_SRC = join(ROOT, 'clients', 'merchant-mp', 'src');
const API_FILE = join(MP_SRC, 'utils', 'merchant-api.ts');

/** 权限表达（与 admin 侧同口径，含本仓 hasPerm / canXxx 两种写法）。 */
const PERM_EXPR = /hasPerm\s*\(|\bcan[A-Z]\w*\s*[=:]|\bperm\s*:/;

/** 自助写入：后端按登录用户/页面准入粗门鉴权，不该再挂商户细门（见文件头 ①）。 */
const SELF_SERVICE_FNS = new Set([
  'verifyIdentity',
  'notifyWxBind',
  'notifyWxUnbind',
  'notifyOfficialAccountBindTicket',
  'notifyOfficialAccountUnbind',
  'notifySubscribe'
]);

/** 非业务写入：登录态切换不算业务写权限面（见文件头 ②）。 */
const NON_BUSINESS_FNS = new Set(['merchantLogin', 'logoutMerchantSession']);

/**
 * 解析 `merchantApi` 对象字面量，返回「会发写请求」的方法名集合。
 * @param {string} apiSrc merchant-api.ts 源码
 * @returns {Set<string>}
 */
export function parseWriteApiFns(apiSrc) {
  const start = apiSrc.indexOf('export const merchantApi');
  if (start < 0) throw new Error('merchant-api.ts 里找不到 `export const merchantApi`（锚点失效）');
  const body = apiSrc.slice(start);
  const entry = /\n {2}([A-Za-z0-9_]+)\s*:/g;
  const entries = [];
  for (const m of body.matchAll(entry)) entries.push({ name: m[1], at: m.index });
  const write = new Set();
  entries.forEach((e, i) => {
    const slice = body.slice(e.at, i + 1 < entries.length ? entries[i + 1].at : body.length);
    if (NON_BUSINESS_FNS.has(e.name)) return;
    if (/['"](?:POST|PUT|PATCH|DELETE)['"]/.test(slice)) write.add(e.name);
  });
  return write;
}

/**
 * 判定单个页面。
 * @param {string} rel 相对 `clients/merchant-mp/src` 的路径
 * @param {string} src 页面源码
 * @param {Set<string>} writeFns 写方法名集合
 * @returns {string[]} 问题列表（空 = 通过）
 */
export function checkPage(rel, src, writeFns) {
  const apiCalls = [...src.matchAll(/merchantApi\.([A-Za-z0-9_]+)\s*\(/g)]
    .map((m) => m[1])
    .filter((n) => writeFns.has(n) && !SELF_SERVICE_FNS.has(n));
  const directWrites = [
    ...src.matchAll(/\brequest\s*(?:<[^>]*>)?\s*\(\s*[^,]+,\s*['"](?:POST|PUT|PATCH|DELETE)['"]/g)
  ];
  const writeCount = apiCalls.length + directWrites.length;
  if (writeCount === 0) return [];
  if (PERM_EXPR.test(src)) return [];
  const names = [...new Set(apiCalls)].slice(0, 3);
  return [
    `${rel}: 整页零权限表达，但有 ${writeCount} 处写调用（${names.join(' / ') || 'request 直调'}）` +
      ` —— 无权限者按钮照常可点、点了才 403（MA-576 同族）`
  ];
}

function listPageFiles(dir, out = []) {
  for (const entry of readdirSync(dir)) {
    const p = join(dir, entry);
    const s = statSync(p);
    if (s.isDirectory()) listPageFiles(p, out);
    else if (p.endsWith('.vue') && p.includes(`${'pages'}`)) out.push(p);
  }
  return out;
}

function selfTest() {
  const writeFns = parseWriteApiFns(readFileSync(API_FILE, 'utf8'));
  const read = (rel) => readFileSync(join(MP_SRC, rel), 'utf8');
  const cases = [];

  // —— 正例：当前仓库必须绿 ——
  const opsConfig = read('pages/ops-config/ops-config.vue');
  cases.push(['已修页面（ops-config，MA-576）', 'pages/ops-config/ops-config.vue', opsConfig, 0]);
  cases.push([
    '自助页面（notify）不该判红',
    'pages/notify/notify.vue',
    read('pages/notify/notify.vue'),
    0
  ]);
  cases.push([
    '合成页：只调自助写（verifyIdentity）不判红',
    'pages/synthetic3/synthetic3.vue',
    '<script setup lang="ts">\nconst go = () => merchantApi.verifyIdentity({});\n</script>',
    0
  ]);
  cases.push([
    '未调写 API 的页面不该判红（messages）',
    'pages/messages/messages.vue',
    read('pages/messages/messages.vue'),
    0
  ]);

  // —— 反例：真实文件注入，还原成「整页零权限表达」必须判红 ——
  cases.push([
    '注入：ops-config 去掉全部权限表达',
    'pages/ops-config/ops-config.vue',
    opsConfig.replace(/hasPerm\s*\(/g, 'xx(').replace(/\bcanConfigure\b/g, 'xxFlag'),
    1
  ]);
  cases.push([
    '合成页：调写 API 且零权限表达',
    'pages/synthetic/synthetic.vue',
    '<script setup lang="ts">\nconst save = () => merchantApi.saveOpsConfig({}, "M1");\n</script>',
    1
  ]);
  cases.push([
    '合成页：request 直调 PUT 且零权限表达',
    'pages/synthetic2/synthetic2.vue',
    "<script setup lang=\"ts\">\nconst save = () => request('/api/v2/x', 'PUT', {});\n</script>",
    1
  ]);

  let failed = 0;
  for (const [name, rel, src, expect] of cases) {
    const problems = checkPage(rel, src, writeFns);
    const ok = problems.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条问题，实得 ${problems.length} 条` +
        (problems.length ? `\n    ${problems[0]}` : '')
    );
  }
  if (writeFns.size < 10) {
    console.error(`${TAG} 解析到的写方法只有 ${writeFns.size} 个（期望 ≥10），锚点可能失效`);
    process.exit(1);
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（门禁判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例，写方法 ${writeFns.size} 个）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

if (!statSync(MP_SRC, { throwIfNoEntry: false })) {
  console.error(`${TAG} 范围失效：${MP_SRC} 不存在`);
  process.exit(1);
}
const writeFns = parseWriteApiFns(readFileSync(API_FILE, 'utf8'));
const files = listPageFiles(join(MP_SRC, 'pages'));
if (files.length === 0) {
  console.error(`${TAG} 范围失效：pages 下没有任何 .vue，门禁已失效`);
  process.exit(1);
}
const problems = [];
for (const f of files) {
  const rel = f.slice(MP_SRC.length + 1).replace(/\\/g, '/');
  problems.push(...checkPage(rel, readFileSync(f, 'utf8'), writeFns));
}
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处「发写请求但整页零权限表达」：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(
  `${TAG} OK：${files.length} 个页面，发写请求的页面均有权限表达` +
    `（写方法 ${writeFns.size} 个；自助写方法 ${SELF_SERVICE_FNS.size} 个例外见文件头）`
);
