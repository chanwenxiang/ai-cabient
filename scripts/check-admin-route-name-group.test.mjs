#!/usr/bin/env node
/**
 * `check-admin-route-name-group.mjs` 的负向夹具。
 *
 * 判据本身（analyzeRoutes / parseNavGroups）从被测脚本 import —— 测试与生产跑同一份实现，
 * 不在这里抄第二份（抄一份的测试永远绿，改真实实现它也不红）。
 *
 * 每个用例都构造**合成路由源**，只让单一变量变化，其余保持合规，避免「多处同时违规」
 * 让断言变成「反正会红」的空断言（假绿同源问题）。
 *
 *   node scripts/check-admin-route-name-group.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { analyzeRoutes, parseNavGroups } from './check-admin-route-name-group.mjs';

const TAG = '[check-admin-route-name-group.test]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const GROUPS = ['概览', '财务商户', '系统'];

let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

/** 合成路由源：每行一条 entry，便于单变量变化 */
function makeRouter(entries) {
  return [
    'const bizChildren: RouteRecordRaw[] = [',
    ...entries.map((e) => `  { ${e} },`),
    '];',
    '',
    'const router = createRouter({ routes: [] });',
    ''
  ].join('\n');
}

const OK_ENTRY =
  "path: 'orders', name: 'orders', component: () => import('@/views/orders/OrderListView.vue'), meta: { title: '订单', group: '财务商户' }";

// ── 1) 合规输入必须绿（先证明判据不是恒红） ────────────────────────────────
{
  const r = analyzeRoutes(makeRouter([OK_ENTRY]), GROUPS);
  // total=1 < MIN_COMPONENT_ROUTES(70) ⇒ 只会剩「解析器可能失效」这一条 fail-closed 问题
  const onlyFailClosed = r.problems.length === 1 && r.problems[0].includes('解析器可能失效');
  assert(r.total === 1, `合规输入应解析出 1 条组件路由，实际 ${r.total}`);
  assert(onlyFailClosed, `合规输入不该有业务问题，实际：${r.problems.join(' | ')}`);
}

// ── 2) 缺 name ⇒ 红，且错误里点名路径 ─────────────────────────────────────
{
  const r = analyzeRoutes(
    makeRouter([
      "path: 'orders', component: () => import('@/views/orders/OrderListView.vue'), meta: { title: '订单', group: '财务商户' }"
    ]),
    GROUPS
  );
  assert(
    r.problems.some((p) => p.includes('/orders') && p.includes('缺 name')),
    `缺 name 必须红并点名 /orders，实际：${r.problems.join(' | ')}`
  );
}

// ── 3) 缺 meta.group ⇒ 红 ────────────────────────────────────────────────
{
  const r = analyzeRoutes(
    makeRouter([
      "path: 'orders', name: 'orders', component: () => import('@/views/orders/OrderListView.vue'), meta: { title: '订单' }"
    ]),
    GROUPS
  );
  assert(
    r.problems.some((p) => p.includes('/orders') && p.includes('缺 meta.group')),
    `缺 group 必须红，实际：${r.problems.join(' | ')}`
  );
}

// ── 4) group 不在 NAV_GROUPS ⇒ 红，且列出合法值 ───────────────────────────
{
  const r = analyzeRoutes(
    makeRouter([
      "path: 'orders', name: 'orders', component: () => import('@/views/orders/OrderListView.vue'), meta: { title: '订单', group: '财务' }"
    ]),
    GROUPS
  );
  const hit = r.problems.find((p) => p.includes("group='财务'") && p.includes('不在 NAV_GROUPS'));
  assert(Boolean(hit), `非法分组必须红，实际：${r.problems.join(' | ')}`);
  assert(
    Boolean(hit && hit.includes('财务商户')),
    `错误信息必须列出合法分组（否则用户不知道填什么）：${hit}`
  );
}

// ── 5) name 重复 ⇒ 红（vue-router 只告警，push({name}) 行为不确定） ────────
{
  const r = analyzeRoutes(
    makeRouter([
      OK_ENTRY,
      "path: 'orders2', name: 'orders', component: () => import('@/views/orders/OrderListView.vue'), meta: { title: '订单2', group: '财务商户' }"
    ]),
    GROUPS
  );
  assert(
    r.problems.some((p) => p.includes("name 'orders' 重复")),
    `重名必须红，实际：${r.problems.join(' | ')}`
  );
}

// ── 6) 注释里的 name/group 不算数（剥注释必须生效） ───────────────────────
// 🔴 注释必须写在 `path:` **之后**：analyzeRoutes 以 `path: '` 为切片起点，
//    写在 path 之前的注释根本不在 seg 里 —— 那样这条用例对「剥注释失效」恒绿，
//    形同没测（2026-12-01 负向注入实测：第一版就是这么写的，注入 `return line;`
//    不剥注释仍然全绿）。
{
  const src = [
    'const bizChildren: RouteRecordRaw[] = [',
    '  {',
    "    path: 'ghost',",
    "    // name: 'ghost', group: '财务商户'", // 注释里有，实体没有
    "    component: () => import('@/views/x.vue'),",
    "    meta: { title: 'x' }",
    '  },',
    '];',
    '',
    'const router = createRouter({ routes: [] });'
  ].join('\n');
  const r = analyzeRoutes(src, GROUPS);
  assert(
    r.problems.some((p) => p.includes('/ghost') && p.includes('缺 name')),
    `注释里的 name 不能算声明（否则注释能骗过门禁），实际：${r.problems.join(' | ')}`
  );
  assert(
    r.problems.some((p) => p.includes('/ghost') && p.includes('缺 meta.group')),
    `注释里的 group 不能算声明，实际：${r.problems.join(' | ')}`
  );
}

// ── 7) redirect 条目不算页 ⇒ 不要求 name/group ───────────────────────────
{
  const r = analyzeRoutes(
    makeRouter([
      OK_ENTRY,
      "path: 'rbac', redirect: '/roles'",
      "path: 'oper-logs', redirect: '/audit'"
    ]),
    GROUPS
  );
  assert(r.total === 1, `redirect 不该计入组件路由（实际 ${r.total}）`);
  assert(
    !r.problems.some((p) => p.includes('/rbac') || p.includes('/oper-logs')),
    `redirect 不该被判红，实际：${r.problems.join(' | ')}`
  );
}

// ── 8) 解析锚点缺失 ⇒ 红（fail-closed，不许静默绿） ───────────────────────
{
  const r = analyzeRoutes('const somethingElse = 1;', GROUPS);
  assert(r.total === 0, '锚点缺失时组件路由应为 0');
  assert(
    r.problems.some((p) => p.includes('解析锚点缺失')),
    `锚点缺失必须红，实际：${r.problems.join(' | ')}`
  );
}

// ── 9) NAV_GROUPS 解析：真实 menu.ts 必须解析出 8 个分组 ──────────────────
{
  const groups = parseNavGroups(
    readFileSync(join(ROOT, 'clients/admin-vue/src/config/menu.ts'), 'utf8')
  );
  assert(
    groups.length === 8,
    `真实 NAV_GROUPS 应为 8 个，实际 ${groups.length}：${groups.join(',')}`
  );
  // 2026-12-25 V641 导航重排：8 组新名（旧名 交易履约/设备商品/仓储履约/商户管理/增长风控/概览/系统 已停用）
  for (const g of [
    '交易与客服',
    '柜机与商品',
    '补货与仓储',
    '商户与场地',
    '财务结算',
    '营销与用户',
    '数据报表',
    '系统管理'
  ]) {
    assert(groups.includes(g), `NAV_GROUPS 应含「${g}」，实际：${groups.join(',')}`);
  }
}

// ── 10) 真实仓面必须零业务问题（锚点：88 条组件路由全合规；2026-12-30 新增入库调整单/增长报表两页 82→84；2026-12-31 P1 第1批新增备货单管理/商品库与铺货模板/滞销与风险货柜三页 84→87；同日 P1 第2批新增订单纠错页 /order-corrections 87→88，name/group/菜单登记齐全） ─────────
{
  const r = analyzeRoutes(
    readFileSync(join(ROOT, 'clients/admin-vue/src/router/index.ts'), 'utf8'),
    parseNavGroups(readFileSync(join(ROOT, 'clients/admin-vue/src/config/menu.ts'), 'utf8'))
  );
  assert(
    r.total === 88,
    `真实路由组件页应为 88 条（锚点变了要么是加了页、要么解析器失效），实际 ${r.total}`
  );
  assert(r.problems.length === 0, `真实仓面应零问题，实际：${r.problems.join(' | ')}`);
}

console.log(`${TAG} OK：${checks} 项断言全过`);
