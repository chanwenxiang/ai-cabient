#!/usr/bin/env node
/**
 * `check-admin-bundle-budget.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 *
 * 直接调门禁导出的 `evaluateBundles`，不读真实产物目录（门禁尾部有 main 守卫）。
 * 覆盖：单项超限、总量超限、必需 chunk 缺失、单页路由超限、全绿。
 *
 *   node scripts/check-admin-bundle-budget.test.mjs
 */
import { evaluateBundles } from './check-admin-bundle-budget.mjs';

const TAG = '[check-admin-bundle-budget.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const BUDGETS = {
  uiVendorKb: 1200,
  indexKb: 138,
  leafletKb: 220,
  echartsVendorKb: 600,
  routeKb: 150,
  // 与门禁默认额度同步（2026-12-31 第十六次校准：4120 → 4200，已获用户 2026-12-31 追认，见门禁内归因注释）
  totalJsKb: 4200
};
const entry = (name, kb) => ({ name, kb });

// 1) 全绿：都在额度内
{
  const { violations } = evaluateBundles(
    [entry('ui-vendor-a.js', 1000), entry('index-a.js', 100), entry('WarehouseView-a.js', 140)],
    BUDGETS
  );
  assert(violations.length === 0, `全绿场景不应违规：${violations.join('|')}`);
}

// 2) 入口超限 ⇒ 红（本批收口的核心判据）
{
  const { violations } = evaluateBundles(
    [entry('ui-vendor-a.js', 1000), entry('index-a.js', 139)],
    BUDGETS
  );
  assert(
    violations.some((v) => v.startsWith('index index-a.js') && v.includes('> 138KB')),
    `入口超限应判红：${violations.join('|')}`
  );
}

// 3) 总量超限 ⇒ 红（即使每个单项都在额度内）
{
  const routes = Array.from({ length: 21 }, (_, i) => entry(`Route${i}-a.js`, 149.9));
  const { violations } = evaluateBundles([entry('ui-vendor-a.js', 1200), ...routes], BUDGETS);
  assert(
    violations.some((v) => v.startsWith('total JS') && v.includes('> 4200KB')),
    `总量超限应判红：${violations.join('|')}`
  );
  assert(
    !violations.some((v) => v.startsWith('route ')),
    `单项未超限不应误报路由：${violations.join('|')}`
  );
}

// 4) 必需 chunk 缺失 ⇒ 红（产物目录塌陷不能静默绿）
{
  const { violations } = evaluateBundles([entry('WarehouseView-a.js', 10)], BUDGETS);
  assert(
    violations.some((v) => v === 'missing ui-vendor chunk') &&
      violations.some((v) => v === 'missing index chunk'),
    `缺失必需 chunk 应判红：${violations.join('|')}`
  );
}

// 5) 单页路由超限 ⇒ 红（含 largest route 提示行）
{
  const { violations, lines } = evaluateBundles(
    [entry('ui-vendor-a.js', 1000), entry('index-a.js', 100), entry('HugeView-a.js', 151)],
    BUDGETS
  );
  assert(
    violations.some((v) => v.startsWith('route HugeView-a.js') && v.includes('> 150KB')),
    `路由超限应判红：${violations.join('|')}`
  );
  assert(
    lines.some((l) => l.includes('OVER largest route HugeView-a.js')),
    `超限路由不得打 OK：${lines.join('|')}`
  );
}

// 6) 第十一次校准（3760 → 3800）：实测 3761.2KB 不再触发总量超限（超旧额 1.2KB，归因后抬额）
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('index-a.js', 121.4),
    ...Array.from({ length: 18 }, (_, i) => entry(`Route${i}-a.js`, 140)),
    entry('TailView-a.js', 68.2)
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(Math.abs(total - 3761.2) < 0.01, `夹具总大小应为 3761.2KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    !violations.some((v) => v.startsWith('total JS')),
    `3761.2KB 在 3800KB 额度内不应判总量超限：${violations.join('|')}`
  );
}

// 7) 第十二次校准（3800 → 3900）：实测 3856.3KB 在 4200KB 额度内不触发总量超限
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('index-a.js', 124.5),
    ...Array.from({ length: 18 }, (_, i) => entry(`Route${i}-a.js`, 140)),
    entry('TailView-a.js', 160.2)
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(Math.abs(total - 3856.3) < 0.01, `夹具总大小应为 3856.3KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    !violations.some((v) => v.startsWith('total JS')),
    `3856.3KB 在 4200KB 额度内不应判总量超限：${violations.join('|')}`
  );
}

// 8) 第十三次校准（3900 → 4020）：实测 3965.0KB 在 4200KB 额度内不触发总量超限
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('index-a.js', 124.8),
    ...Array.from({ length: 19 }, (_, i) => entry(`Route${i}-a.js`, 140)),
    entry('TailView-a.js', 128.6)
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(Math.abs(total - 3965.0) < 0.01, `夹具总大小应为 3965.0KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    !violations.some((v) => v.startsWith('total JS')),
    `3965.0KB 在 4200KB 额度内不应判总量超限：${violations.join('|')}`
  );
}

// 9) 第十四次校准（4020 → 4080）：实测 4027.0KB 在 4200KB 额度内不触发总量超限
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('index-a.js', 125.1),
    ...Array.from({ length: 19 }, (_, i) => entry(`Route${i}-a.js`, 140)),
    entry('TailView-a.js', 149),
    entry('TailView2-a.js', 41.3)
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(Math.abs(total - 4027.0) < 0.01, `夹具总大小应为 4027.0KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    !violations.some((v) => v.startsWith('total JS')),
    `4027.0KB 在 4200KB 额度内不应判总量超限：${violations.join('|')}`
  );
}

// 10) 第十五次校准（4080 → 4120）：实测 4101.7KB 在 4200KB 额度内不超总量（超旧额 21.7KB）
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('echarts-vendor-a.js', 510.3),
    entry('leaflet-a.js', 179.7),
    entry('DeviceDetailView-a.js', 138.3),
    entry('index-a.js', 128.3),
    ...Array.from({ length: 17 }, (_, i) => entry(`Route${i}-a.js`, 116.3)),
    entry('Route17-a.js', 116.4)
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(Math.abs(total - 4101.7) < 0.01, `夹具总大小应为 4101.7KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    !violations.some((v) => v.startsWith('total JS')),
    `4101.7KB 在 4200KB 额度内不应判总量超限：${violations.join('|')}`
  );
}

// 11) 第十六次校准（4120 → 4200）：P1 第1批实测 4156.4KB 在 4200KB 额度内不超总量
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('echarts-vendor-a.js', 510.3),
    entry('leaflet-a.js', 179.7),
    entry('DeviceDetailView-a.js', 138.3),
    entry('index-a.js', 128.3),
    ...Array.from({ length: 17 }, (_, i) => entry(`Route${i}-a.js`, 116.3)),
    entry('Route17-a.js', 116.4),
    entry('ProductLibraryView-a.js', 54.7)
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(Math.abs(total - 4156.4) < 0.01, `夹具总大小应为 4156.4KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    !violations.some((v) => v.startsWith('total JS')),
    `4156.4KB 在 4200KB 额度内不应判总量超限：${violations.join('|')}`
  );
}

// 12) 超过新总额度 4200KB 仍判红（阈值上移不放水）
{
  const chunks = [
    entry('ui-vendor-a.js', 1051.6),
    entry('echarts-vendor-a.js', 510.3),
    entry('leaflet-a.js', 179.7),
    entry('DeviceDetailView-a.js', 138.3),
    entry('index-a.js', 128.3),
    ...Array.from({ length: 19 }, (_, i) => entry(`Route${i}-a.js`, 117.9))
  ];
  const total = chunks.reduce((s, f) => s + f.kb, 0);
  assert(total > 4200, `夹具总大小应 >4200KB（实际 ${total}）`);
  const { violations } = evaluateBundles(chunks, BUDGETS);
  assert(
    violations.some((v) => v.startsWith('total JS') && v.includes('> 4200KB')),
    `超过 4200KB 仍应判红：${violations.join('|')}`
  );
}

console.log(`${TAG} OK：${checks} 条断言通过`);
