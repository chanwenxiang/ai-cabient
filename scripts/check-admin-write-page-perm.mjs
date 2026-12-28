#!/usr/bin/env node
/**
 * 门禁：admin 页面若发写请求，整页必须至少有一处权限表达。
 *
 * 背景（报告 §20.2 / §20.6，P3-75 / P3-76）：`WarehouseMonthlyCloseSheetsView.vue` 与
 * `PhoneVerifyView.vue` 整页**零权限判断**（grep `v-hasPermi|hasPerm|checkPermi|canEdit` 零命中），
 * 而它们各有 3 处写入口（生成月结单 / 差异处置 / 编辑行、登记 / 编辑 / 删除）。
 *
 * 这不是越权：后端四个写端点全部带 `@RequiresPermissions("ops:warehouse:edit")`、
 * `@RequiresPermissions("ops:phone-verify:edit"|"...:delete")`，无权限者点下去只会拿到 403。
 * 它是**可感受的可用性缺陷**：按钮对无权限者照常显示、照常可点，点了才报错 —— 而这些是
 * 财务与仓管共用的高频页，403 会被误读成「系统坏了」。同族的 P1-35（权限码层面错配）已修。
 *
 * 判据（贴真实责任边界，不看业务词）：
 *   页面内存在 `api.request(<端点>, 'POST'|'PUT'|'PATCH'|'DELETE')` 写调用
 *     ⇒ 整页必须至少有一处权限表达。
 *
 * 为什么是「整页」而不是「逐按钮」：报告 §20.4 实测 —— 本仓权限表达三套并行
 * （`v-hasPermi` 指令 / `auth.hasPerm()` 计算属性 / `canEdit|canReview|canRun` 变量），
 * 「按钮上有没有 v-hasPermi」的机械判据假阳性率极高（17 个候选抽验 6 个，5 个假阳性）。
 * 逐按钮判据需要四段链（按钮 → handler → 端点 → 后端注解）才可靠，那是脚本化全量核对
 * 而非静态门禁能承担的。所以本门禁只钉「**整页零权限表达**」这个最严重形态。
 *
 * 🔴 **它是充分条件、不是必要条件**（别把本门禁当成这类缺口的全覆盖）：
 * 「整页零权限」⇒ 一定存在裸奔的写按钮；但「个别按钮裸奔」⇏ 整页零权限 ——
 * 页面只要有**任何一处**权限表达（哪怕是另一个按钮的 `perm:`）就判绿。
 * 实证：`WarehouseMonthlyCloseSheetsView.vue` 的 `rowActions` 里「审批锁单」本来就有
 * `perm: 'ops:warehouse:edit'`，而「生成 / 处置 / 编辑」三个写入口裸奔 —— 这正是 P3-75，
 * 本门禁对它判绿。逐按钮缺口只能靠报告 §20.6 那类四段链脚本全量核对兜底。
 * （顺带更正报告一处：它说该页「全文件没有一处权限判断」，其实漏看了 `perm:` 字段。）

 *
 * 三类刻意不判红（实测确认，非人工白名单）：
 *   ① **组件**（`*Dialog.vue` / `*Modal.vue` / `*Drawer.vue`）：权限由父页面门控。
 *      实测 `SkuJiangyiLinkDialog.vue` 零权限表达，其父页面 `SkuListView.vue` 有 6 处。
 *   ② **自助端点**（`AdminEndpoints.rbacMe*`）：改自己的密码 / 2FA，任何登录用户可操作，
 *      本来就不该挂 ops 权限。实测 `ProfileView.vue` 只有 `rbacMe*` 写调用。
 *   ③ **非写调用**：判据只认 method 字面量。报告 §20.6 的教训 —— 第一版按「页面引用了哪些
 *      端点 key」判定，把纯 GET 的 print/PrintView 判成写页面；按 method 字面量匹配后假阳性消失。
 *
 * 用法：
 *   node scripts/check-admin-write-page-perm.mjs             # 扫真实仓库
 *   node scripts/check-admin-write-page-perm.mjs --self-test  # 真实文件注入，证明能红
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, dirname, relative as _relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-admin-write-page-perm]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const VIEWS = join(ROOT, 'clients', 'admin-vue', 'src', 'views');

/**
 * 权限表达：本仓三套并行 + CrudRowAction 的 perm 字段。
 *
 * <p>`can[A-Z]\w*` 刻意放宽 —— 实测 `FinanceView.vue` 用的是 `canAnalytics` / `canOrders`，
 * 窄枚举（canEdit|canReview|canRun…）会把它判成零权限页面（假阳性）。
 *
 * <p>`canAccessPath` **刻意不算**：它是「能否进入该路由」，页面级门控。无权限者进不来时
 * 按钮自然也看不到，但反过来 —— 有 canAccessPath 的页面里，写按钮仍可能对「进了页面却
 * 没有该写权限」的人照常可点（同一个 ops 用户常有 list 权限而无 edit 权限）。把它算作
 * 权限表达会让判据退化成「页面有路由守卫就算过」，正是 P3-75 那类缺口要防的。
 */
const PERM_EXPR = /v-hasPermi|hasPerm\s*\(|checkPermi|\bperm\s*:|\bcan[A-Z]\w*\s*[=:]/;

/**
 * 写调用：只认 method 字面量（见文件头 ③）。
 *
 * <p>🔴 泛型参数必须显式容许：`api.request<CloseSheet>(...)` —— 漏了 `(?:<[^>]*>)?` 会让
 * 带泛型的调用全部失配。实测 `WarehouseMonthlyCloseSheetsView.vue` 的 4 处写调用全是
 * `api.request<CloseSheet>(`，第一版判据因此判它「无写调用」而放过（self-test 抓出来的）。
 */
const WRITE_CALL =
  /api\.request\s*(?:<[^>]*>)?\s*\(\s*([^,]+?)\s*,\s*['"](POST|PUT|PATCH|DELETE)['"]/g;

/** 自助端点前缀（见文件头 ②）。 */
const SELF_ENDPOINT = /rbacMe/;

/** 组件：权限由父页面门控（见文件头 ①）。 */
const COMPONENT_FILE = /(Dialog|Modal|Drawer)\.vue$/;

function listVueFiles(dir) {
  const out = [];
  for (const entry of readdirSync(dir)) {
    const p = join(dir, entry);
    const s = statSync(p);
    if (s.isDirectory()) out.push(...listVueFiles(p));
    else if (p.endsWith('.vue')) out.push(p);
  }
  return out;
}

/**
 * 判定单个页面。
 *
 * @param {string} file 展示用路径
 * @param {string} src  页面源码
 * @returns {string[]} 问题列表（空 = 通过）
 */
export function checkPage(file, src) {
  if (COMPONENT_FILE.test(file)) return [];

  const calls = [...src.matchAll(WRITE_CALL)];
  // 按端点判断是否自助，而不是把端点名从源码里抹掉 —— 抹掉后
  // `api.request(AdminEndpoints.rbacMePassword, 'PUT')` 会退化成 `api.request(, 'PUT')`，
  // 仍然匹配写调用正则，于是自助页面被误判（实测踩过）。
  const nonSelf = calls.filter((m) => !SELF_ENDPOINT.test(m[1]));
  if (nonSelf.length === 0) return [];

  if (PERM_EXPR.test(src)) return [];

  const endpoints = [...new Set(nonSelf.map((m) => m[1].trim()))].slice(0, 3);
  return [
    `${file}: 整页零权限表达，但有 ${nonSelf.length} 处写调用（${endpoints.join(' / ')}）` +
      ` —— 无权限者按钮照常可点、点了才 403（P3-75/P3-76 同族）`
  ];
}

/** 扫整个 views 树。 */
export function runChecks(files) {
  const problems = [];
  for (const f of files) {
    problems.push(...checkPage(f, readFileSync(f, 'utf8')));
  }
  return problems;
}

function selfTest() {
  const cases = [];
  const read = (rel) => readFileSync(join(VIEWS, rel), 'utf8');

  // —— 正例：当前仓库必须绿 ——
  const okPage = read('warehouse/WarehouseMonthlyCloseSheetsView.vue');
  const okPhone = read('users/PhoneVerifyView.vue');
  const okSelf = read('profile/ProfileView.vue');
  const okDialog = read('skus/SkuJiangyiLinkDialog.vue');
  const okFinance = read('finance/FinanceView.vue');
  cases.push([
    '已修页面（WarehouseMonthlyCloseSheets）',
    'warehouse/WarehouseMonthlyCloseSheetsView.vue',
    okPage,
    0
  ]);
  cases.push(['已修页面（PhoneVerify）', 'users/PhoneVerifyView.vue', okPhone, 0]);
  cases.push(['自助端点页面（ProfileView）不该判红', 'profile/ProfileView.vue', okSelf, 0]);
  cases.push(['组件（Dialog）不该判红', 'skus/SkuJiangyiLinkDialog.vue', okDialog, 0]);
  cases.push(['canXxx 权限表达（FinanceView）不该判红', 'finance/FinanceView.vue', okFinance, 0]);

  // —— 反例：真实文件注入，还原成「整页零权限表达」必须判红 ——
  // 注意注入要移除**全部**权限表达：本判据抓的是「整页零权限」这个最严重形态，
  // 而 P3-75 的真实形态是「3 个写入口裸奔、但审批锁单有 perm」—— 那种形态页面级判据判绿，
  // 只能靠逐按钮核对（报告 §20.6 的四段链脚本）兜。详见文件头「为什么是整页」。
  cases.push([
    '注入：WarehouseMonthlyCloseSheets 去掉全部 v-hasPermi(.all) + rowActions 的 perm',
    'warehouse/WarehouseMonthlyCloseSheetsView.vue',
    okPage
      .replace(/\s*v-hasPermi="\[?'?ops:warehouse:edit'?\]?"/g, '')
      .replace(/\s*v-hasPermi\.all="[^"]*"/g, '')
      .replace(/,\s*\n?\s*perm:\s*'ops:warehouse:edit'/g, '')
      .replace(/ops:warehouse:edit/g, '')
      .replace(/canVoidWarehouseCloseSheet/g, 'allowVoid'),
    1
  ]);
  cases.push([
    '注入：PhoneVerify 去掉登记按钮 v-hasPermi + edit/delete 两处 perm',
    'users/PhoneVerifyView.vue',
    okPhone
      .replace(/\s*v-hasPermi="\[?'?ops:phone-verify:edit'?\]?"/g, '')
      .replace(/,\s*perm:\s*'ops:phone-verify:(edit|delete)'/g, ''),
    1
  ]);
  // 反例：把 canXxx 权限表达全删掉 ⇒ FinanceView 必须判红（证明 can[A-Z] 不是白送）
  cases.push([
    '注入：FinanceView 去掉全部权限表达（v-hasPermi + canXxx）',
    'finance/FinanceView.vue',
    okFinance
      .replace(/\s*v-hasPermi(?:\.\w+)?="[^"]*"/g, '')
      .replace(/\bcan[A-Z]\w*\s*[=:]/g, 'xx ='),
    1
  ]);

  let failed = 0;
  for (const [name, file, src, expect] of cases) {
    const problems = checkPage(file, src);
    const ok = problems.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条问题，实得 ${problems.length} 条` +
        (problems.length ? `\n    ${problems[0]}` : '')
    );
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（门禁判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例，含真实文件注入）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

if (!statSync(VIEWS, { throwIfNoEntry: false })) {
  console.error(`${TAG} 范围失效：${VIEWS} 不存在`);
  process.exit(1);
}
const files = listVueFiles(VIEWS);
if (files.length === 0) {
  console.error(`${TAG} 范围失效：views 下没有任何 .vue，门禁已失效`);
  process.exit(1);
}
const problems = runChecks(files);
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处「发写请求但整页零权限表达」：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(
  `${TAG} OK：${files.length} 个页面，发写请求的页面均有权限表达` +
    `（组件/自助端点/method 字面量三类例外见文件头）`
);
