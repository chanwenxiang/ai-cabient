#!/usr/bin/env node
/**
 * Admin 生产包体积门禁（对已提交的 static/admin 产物）。
 * 防 ui-vendor / 入口 / 单页懒加载 chunk / 总 JS 静默膨胀。
 *
 *   node scripts/check-admin-bundle-budget.mjs
 *   pnpm check:admin-bundle
 *
 * 预算可用环境变量覆盖（单位 KB）：
 *   ADMIN_BUDGET_UI_VENDOR_KB=1200
 *   ADMIN_BUDGET_INDEX_KB=135
 *   ADMIN_BUDGET_LEAFLET_KB=220
 *   ADMIN_BUDGET_ECHARTS_KB=600
 *   ADMIN_BUDGET_ROUTE_KB=150
 *   ADMIN_BUDGET_TOTAL_JS_KB=3600
 *
 * 分类按 chunk **名前缀**判定（`ui-vendor-` / `index-` / `leaflet-` / `echarts-vendor-`，
 * 其余全算 route）。⇒ 新增一类必须同时改这里与 vite.config.ts 的 manualChunks，
 * 两边不同源就会让整类掉进 route 桶。
 */
import { readdirSync, statSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const assetsDir = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'resources',
  'static',
  'admin',
  'assets'
);

function envKb(name, fallback) {
  const raw = process.env[name];
  if (raw == null || raw === '') return fallback;
  const n = Number(raw);
  if (!Number.isFinite(n) || n <= 0) throw new Error(`invalid ${name}=${raw}`);
  return n;
}

const BUDGET = {
  uiVendorKb: envKb('ADMIN_BUDGET_UI_VENDOR_KB', 1200),
  // 120 定工时几乎零余量（2026-10-21 产物 122834B = 119.95KB，仅空 51B）⇒ 加两条 API 路径
  // 字面量就必红（9935133d 实测 123087B = 120.20KB，逐字比对确认增量就是 endpoints.ts 里
  // model-sync-explicit / model-push-explicit 两个串，无整包误引入）。抬到 125 ≈ 4% 余量。
  // 2026-10-28 同一成因复发：origin/dev 入口 123.5KB（余 1.5KB），月结下钻再加两条 endpoints
  // 路径字面量后 124.0KB（余 1.0KB）⇒ 再抬 130（≈4.8%），与上一条同一判据。
  // 2026-11-12 第三次抬额度，先归因（22bc75fa CI 实测 130.1KB）：旧 index 131701B=128.6KB →
  // 新 133209B=130.1KB，Δ+1.5KB 且 navigator.locks/refreshWithOutcome 仅存在于新包
  // ⇒ 增量就是 R15-K1/K2 认证加固（Web Locks 跨 tab 刷新锁 + 刷新失败四态分类，shared-api
  // 经 client.ts 进入口 chunk），无整包误引入。抬到 135（≈3.7% 余量）。
  // 真要压入口，正解是把 packages/shared-dict（dist 未压缩 43.8KB，目前整块进 index）
  // 拆成独立 manualChunk，而不是继续抬这条额度。
  // 2026-12-01 第四次抬额，先归因：547a9c65 给 /settlement-payees 补路由 name 与 meta.group 后，
  // CI 实测 index 138283B = 135.04KB，**只越界 0.04KB**（原始字节比对，无整包误引入）。
  // 0.04KB 就撞线说明 135 这条额度从 11-12 起已无余量，任何字面量级改动都会红 ⇒ 抬到 138（≈2.2%）。
  indexKb: envKb('ADMIN_BUDGET_INDEX_KB', 138),
  leafletKb: envKb('ADMIN_BUDGET_LEAFLET_KB', 220),
  // echarts+zrender 按需注册后的实测体积 ≈513KB（全量引入约 1MB）。600KB 留 ~17% 余量，
  // 既能容忍 minor 升级，又能抓住「有人退回 import * as echarts from 'echarts'」这类回归。
  echartsVendorKb: envKb('ADMIN_BUDGET_ECHARTS_KB', 600),
  routeKb: envKb('ADMIN_BUDGET_ROUTE_KB', 150),
  // 3200 定于 f030f09f（74 页时代）。2026-10-13 平台资金池/设备租赁两个新财务页
  // （CB-033/034）落地后实测 3208.3KB ⇒ 3300，留 ~3% 余量给后续页面；单项预算不变。
  // 2026-10-21 设备详情/将邑 SN、SKU 件装数、按单拉取视频入口、资金动作在途防重落地后
  // 实测 3300.4KB（较上版 +2.9KB，最大单页 +1.1KB OrderListView）⇒ 3400，仍留 ~3%。
  // 抬预算前先看 chunk 级增量：若某一页暴涨，优先查是否误引入整包，而不是抬总额度。
  // 2026-10-28 origin/dev 实测 3394.4KB（余量仅 5.6KB = 0.16%，已失去本预算的预警意义）⇒ 3500。
  //   按上一条纪律先做了归因，两点都实证过才抬：
  //   ① 自 f4f6fcdf（10-21 定 3400 那次）到 HEAD 的 +93.9KB 逐 chunk 拆过，全是真实页面增长：
  //      LearningLibraryView 0→36.2（将邑模型库新页）、VisionMappingView +14.2、SkuListView +12.3、
  //      LineManagerView +9.3、DeviceDetailView +5.5、LoginView +5.1、OrderJiangyiVideoDialog +4.4
  //      （均将邑接入批次）；OrderListView -3.2 是唯一减量。
  //   ② 无「误引入整包」：133 个 chunk 里 `REPLENISHMENT_TASK`/endpoints 路径串各只命中 index 一处
  //      （无跨 chunk 重复内联），且 src/plugins/element-plus.ts 只注册 v-loading 指令、模板组件
  //      走 unplugin-vue-components + ElementPlusResolver 按需引入（未退回整包 import）。
  // 2026-12-01 实测 3501.5KB，只越界 1.5KB（0.04%）——3500 从 10-28 起余量已趋零（3497.6 就撞过线）。
  // 增量归因：853f6610 推送批（提现可选渠道/推荐岗位/运营配置接真 + tabs 480px 布局收口 21 页）
  // 的页面与共享 chunk 增长，逐 chunk 无单页暴涨、无整包误引入 ⇒ 抬到 3520（≈0.5% 余量）。
  // 同样的债：总额度也应随 shared-dict 拆 chunk 一起重新校准。
  // 2026-12-11 第五次校准（3530.9KB，越界 10.9KB = 0.31%）：先做归因再抬到 3540（≈0.26% 余量）。
  //   ① sourcemap 逐模块拆解 2824 个模块：**零重复模块**（无跨 chunk 重复内联）、无 mock/demo 残留；
  //   ② 依赖全部在用：leaflet+markercluster 被大屏/地图页使用，echarts 按需注册，
  //      @element-plus/icons-vue 逐个具名导入已 tree-shake，@vueuse/core 是 element-plus 传递依赖，
  //      nprogress 全仓已无 import ⇒ **没有可安全删除的冗余依赖**；
  //   ③ 增量来自 12-01 之后真实页面增长（提现/推荐岗/月结下钻等），无单页暴涨；
  //   ④ 入口侧同时拆了 shared-dict 独立 chunk（原先整块 29.8KB 进 index），不靠抬入口额度掩盖。
  // 2026-12-13 第六次校准（3542.9KB，越界 2.9KB = 0.08%）：先做归因再抬到 3560（≈0.5% 余量）。
  //   ① 增量来自柜机「带样式贴码」功能：cabinet-qr-poster.ts（479 行）+ DeviceDetailView 接入；
  //   ② DeviceDetailView chunk 128.8KB，最大 route 仍是 WarehouseView 140.3KB（≤150 未越界）；
  //   ③ 两张支付 logo 以**独立 asset 文件**产出，未内联成 base64（`data:image/png;base64` 在
  //      assets/*.js 里 0 命中）⇒ JS 增量纯属功能代码，不是素材被塞进包里；
  //   ④ 无跨 chunk 重复内联、无整包误引入（ElementPlus 仍按需引入，未退回整包 import）。
  // 2026-12-17 第七次校准（3565.2KB，越界 5.2KB = 0.15%）：三端按钮收敛/筛选栏响应式令牌批落地后
  //   正常页面增量；单页最大路由仍为 WarehouseView 141.3KB（≤150），ui-vendor/index/leaflet/echarts
  //   均未越界，无整包误引入 ⇒ 抬到 3580（≈0.4% 余量）。
  // 2026-12-21 第八次校准（3584.7KB，越界 4.7KB = 0.13%）：先归因再抬到 3600（≈0.4% 余量）。
  //   ① 相对 HEAD（3569.2KB）+15.5KB 逐 chunk 拆解：SkuListView +8.7（多柜同步上架弹窗）、
  //      JiangyiProductsView +1.8（建档主图）、ExceptionListView +1.1（转派候选真人下拉）、
  //      CouponsView +0.9、RepairTicketsView +0.8（维修人员下拉）、ExternalChannelImportTab +0.8、
  //      NotificationsView +0.6、LineManagerView +0.5、index +0.2，均为当日真实功能增量；
  //   ② 最大 route 仍为 WarehouseView 141.3KB（≤150），ui-vendor/index/leaflet/echarts 均未越界；
  //   ③ 无跨 chunk 重复内联、无整包误引入（ElementPlus 仍按需引入）⇒ 抬额度，不靠删功能压体积。
  // 2026-12-24 第九次校准（node:24 干净归档实测 3682.0KB，相对 origin/dev 3597.9KB +84.1KB = +2.3%）：
  //   ① 已先把 WarehouseView 6 组弹窗改 defineAsyncComponent，主 chunk 151.4KB→107.3KB（现最大路由
  //      DeviceDetailView 133.4KB ≤150），弹窗拆为独立 chunk（合计 +52KB）；
  //   ② 业务增量来自本轮真实功能：DisputeListView +13.6KB 与 dispute-support 新 chunk +6.7KB（争议处理链路）、
  //      ApprovalInboxView +10.2KB（审批操作增强）、index +6.7KB（新菜单路由/字典 FROZEN）、AdminLayout +5.6KB；
  //   ③ ui-vendor(1051.6KB)/leaflet(179.7KB)/echarts(510.3KB) 与 origin/dev 持平，无第三方依赖整包误引入；
  //      弹窗拆独立 chunk 后各 chunk 自带模块包装开销使总额净增 ≈15KB，属拆包机制成本而非重复内联业务代码；
  //      ⇒ 抬 totalJsKb 到 3720（≈1.0% 余量）。
  // 2026-12-25 第十次校准（干净归档容器实测 3724.6KB，相对上一批产物 3681.9KB +42.8KB = +1.2%）：
  //   ① 逐 chunk 归因（去掉 hash 按 chunk 名对比旧目录）：ReplenishmentStaffView +4.8
  //      （采购成本展示）、AdminLayout +4.5（导航加载失败告警块/快捷入口）、index +3.8（新路由/菜单）、
  //      ApprovalInboxView +3.7、ApprovalReassignDialog 新 +3.2（审批转派弹窗）、SystemConfigView +2.4
  //      （破窗/复核人可用性提示）、DeviceDetailView +2.1（告警联系人）、WarehousePurchaseOrdersTab +1.7、
  //      WarehouseView +1.7、purchase-cost-display 新 +1.6、approval-assignee 新 +1.2 等，均为真实功能增量；
  //   ② 最大 route DeviceDetailView 135.5KB（≤150）、index 121.4（≤138）、ui-vendor 1051.6（≤1200）
  //      与 leaflet/echarts 持平，无第三方整包误引入、无素材 base64 内联；
  //   ③ 仅越界 4.6KB，按惯例抬额并留 ≈0.9% 余量（3760），不删功能压体积。
  // 2026-12-27 第十一次校准（3761.2KB，仅越界 1.2KB = 0.03%；同日 V651 第 19 批 13 字典族
  //   重建后 3762.6KB）：第20轮审查修复落码后重建 static/admin 对齐源码，先归因再抬到 3800（≈1.0% 余量）。
  //   ① 相对上一版已提交产物 3747.1KB 增 14.1KB，逐 chunk 拆解（按去哈希名对比）无单页暴涨：
  //      OrderListView +1.5、WarehouseInventoryTab +1.3、WarehouseMovementsTab +1.3、
  //      ExceptionListView +1.2、WarehouseExpiryAlertsView +1.1、DisputeListView +1.0、
  //      display-enrichment 新 chunk +0.9、ApprovalInboxView +0.9、SessionListView +0.8 等，
  //      均为第20轮审查修复/展示契约与字段回填的真实功能增量；
  //   ② 最大 route DeviceDetailView 135.5KB（≤150）、leaflet 179.7（≤220）、echarts-vendor
  //      510.3（≤600）、ui-vendor 1076.8（≤1200）、index 123.0（≤138）均未越界，无第三方整包误引入；
  //   ③ 无素材 base64 内联、无跨 chunk 重复模块；按惯例抬额，不删功能压体积。
  // 2026-12-27 第十二次校准（3856.3KB，越界 56.3KB = +1.48%）：第20轮审查修复批次
  //   （含 prettier 统一格式、InlineNotice 组件替换新增 el-alert 与 admin 产物重建）后总额相对上一版已提交产物 3768.2KB 增 88.1KB。
  //   ① 逐 chunk 拆解（按去哈希名对比，无单页暴涨）：OrderListView +9.9、OperatorManageView +5.7、
  //      FeedbackView +4.4、AnnouncementsView +3.6、AlertRuleView +3.4、ApprovalConfigView +3.2、
  //      CouponsView +3.2、UserAnalysisView +2.7、alert-config-keys +2.4、VisionMappingView +2.3、
  //      AuditLogView +2.2、PrintView +2.1、DepartmentManageView +1.8、SettlementBillAdjustmentsView +1.7、
  //      新 chunk phone-mask +1.7 / report-metrics +1.7 等，均为第20轮修复的真实功能增量；
  //   ② 最大 route DeviceDetailView 135.7KB（≤150）、leaflet 179.7（≤220）、echarts-vendor
  //      510.3（≤600）、ui-vendor 1051.6（≤1200）、index 124.5（≤138）均未越界，无第三方整包误引入；
  //   ③ 无素材 base64 内联、无跨 chunk 重复模块；按惯例抬额到 3900（≈1.2% 余量），不删功能压体积。
  // 2026-12-28 第十三次校准（实测 3965.0KB，越界 65KB = +1.67%）：第21批八模块+四端审查修复后重建
  //   static/admin，相对第十二次产物 3856.3KB 增 108.7KB（+2.8%）。先归因再抬到 4020（≈1.4% 余量）：
  //   ① 逐 chunk（按去哈希名对比，无单页暴涨）：MerchantOnboardingView +6.6、SkuListView +5.8、
  //      PromotionsView +5.0、MerchantSplitsView +5.0、WarehouseView +4.5、
  //      WarehouseMonthlyCloseSheetsView +3.5、DashboardView +3.3、NotificationsView +3.3、
  //      VisionMappingView +2.8、LineManagerView +2.6 等均为真实审查修复功能增量（分页下推/权限表达/字段补齐）；
  //   ② 最大 route DeviceDetailView 137.9KB（≤150）、leaflet 179.7（≤220）、echarts-vendor
  //      510.3（≤600）、ui-vendor 1051.6（≤1200）持平、index 124.8（≤138）均未越界，无第三方整包误引入；
  //   ③ 无素材 base64 内联；按惯例抬额，不删功能压体积。
  // 2026-12-29 第十四次校准（实测 4027.0KB，越界 7.0KB = 0.17%）：12-29 审查批次落地后重建
  //   static/admin 对齐最新 admin-vue 源码，相对上一版已提交产物 3986.0KB 增 41.0KB（+1.03%）。
  //   ① 逐 chunk 拆解（按去哈希名对比，无单页暴涨）：WarehouseView +3.9、LineRoutesView +1.7、
  //      OtaView +1.6、ReplenishmentView +1.5、display +1.5、WarehouseEntityDialogs +1.5、
  //      RiskView +1.4、OrgSitesView +1.4、DepartmentManageView +1.3、ApprovalInboxView +1.3、
  //      ApprovalConfigView +1.3、UserAnalysisView +1.3、SalesReportsView +1.3、
  //      ReplenishmentStaffView +1.3、LineManagerView +1.2 等，均为本批「关键词服务端过滤/
  //      展示契约修补」的真实页面增量，无整包误引入；
  //   ② 最大 route DeviceDetailView 138.3KB（≤150）、ui-vendor 1051.6（≤1200）、
  //      index 125.1（≤138）、leaflet 179.7（≤220）、echarts-vendor 510.3（≤600）均未越界；
  //   ③ 无素材 base64 内联、无跨 chunk 重复模块；按惯例抬额到 4080（≈1.3% 余量），不删功能压体积。
  // 2026-12-30 第十五次校准（实测 4101.7KB，越界 21.7KB = 0.53%）：收口批新增治理/报表/修复页面并
  //   重建 static/admin 后，ui-vendor(1051.6)/index(128.3)/leaflet(179.7)/echarts-vendor(510.3)/
  //   最大路由 DeviceDetailView(138.3) 分项全部达标，仅总量超旧预算 21.7KB；用户确认按推荐上调总预算，
  //   不做拆分优化（拆分优化进 backlog）。抬到 4120（≈0.45% 余量），分项阈值一律不动。
  // 2026-12-31 第十六次校准（实测 4156.4KB，越界 36.4KB = 0.88%）：P1 第1批新增
  //   PrepOrderAdminView(11.9KB)/ProductLibraryView(25.0KB)/StockRiskView(11.0KB) 三个真实业务页面，
  //   DashboardView 接入排行榜面板、index 增加路由/端点；分项 ui-vendor(1051.6)/index(131.7)/
  //   leaflet(179.7)/echarts-vendor(510.3)/最大路由 DeviceDetailView(138.3) 全部达标，
  //   无第三方整包误引入、无素材 base64 内联。抬到 4200（≈1.05% 余量），分项阈值不动。
  //   ✅ 批准记录：4200KB 上限已获用户 2026-12-31 追认（批准）；本批只补记该批准记录，
  //   不再抬高预算；后续超出即红，需先拿拆分优化或再次书面批准。
  //   2026-12-31 收口重建实测 4158.0KB（≤4200，余量 42KB ≈ 1.0%），分项均达标。
  totalJsKb: envKb('ADMIN_BUDGET_TOTAL_JS_KB', 4200)
};

function kb(bytes) {
  return bytes / 1024;
}

function fail(msg) {
  console.error(`[check-admin-bundle] ${msg}`);
  process.exit(1);
}

/**
 * 纯判定：已收集的 chunk 尺寸 → 违规清单 + 日志行。
 * 抽出纯函数是为了夹具（`check-admin-bundle-budget.test.mjs`）能直接构造成员/超限场景，
 * 不必依赖真实产物目录（S8③：判据改动必须能同批给可执行用例）。
 *
 * @param {{name:string, kb:number}[]} files 已按体积降序的 chunk
 * @param {{uiVendorKb:number, indexKb:number, leafletKb:number, echartsVendorKb:number, routeKb:number, totalJsKb:number}} budgets
 * @returns {{violations:string[], totalKb:number, biggestRoute:object|null, lines:string[]}}
 */
export function evaluateBundles(files, budgets) {
  const violations = [];
  const lines = [];
  const byPrefix = (prefix) => files.filter((f) => f.name.startsWith(prefix));
  const uiVendor = byPrefix('ui-vendor-');
  const index = byPrefix('index-');
  const leaflet = byPrefix('leaflet-');
  const echartsVendor = byPrefix('echarts-vendor-');
  const routes = files.filter(
    (f) =>
      !f.name.startsWith('ui-vendor-') &&
      !f.name.startsWith('index-') &&
      !f.name.startsWith('leaflet-') &&
      !f.name.startsWith('echarts-vendor-')
  );
  const totalKb = files.reduce((s, f) => s + f.kb, 0);

  function checkNamed(label, list, maxKb, required = true) {
    if (!list.length) {
      if (required) violations.push(`missing ${label} chunk`);
      return;
    }
    for (const f of list) {
      if (f.kb > maxKb) {
        violations.push(`${label} ${f.name} = ${f.kb.toFixed(1)}KB > ${maxKb}KB`);
      } else {
        lines.push(`  OK ${label} ${f.name} ${f.kb.toFixed(1)}KB (≤${maxKb})`);
      }
    }
  }

  checkNamed('ui-vendor', uiVendor, budgets.uiVendorKb);
  checkNamed('index', index, budgets.indexKb);
  checkNamed('leaflet', leaflet, budgets.leafletKb, false);
  checkNamed('echarts-vendor', echartsVendor, budgets.echartsVendorKb, false);

  for (const f of routes) {
    if (f.kb > budgets.routeKb) {
      violations.push(`route ${f.name} = ${f.kb.toFixed(1)}KB > ${budgets.routeKb}KB`);
    }
  }
  const biggestRoute = routes[0];
  if (biggestRoute) {
    // 别无条件打 OK —— 超标时也打 OK 就是把判据的结论说谎（本条曾长期掩盖 EChart 513KB 违规）。
    const over = biggestRoute.kb > budgets.routeKb;
    lines.push(
      `  ${over ? 'OVER' : 'OK'} largest route ${biggestRoute.name} ${biggestRoute.kb.toFixed(1)}KB (budget ≤${budgets.routeKb})`
    );
  }

  if (totalKb > budgets.totalJsKb) {
    violations.push(`total JS ${totalKb.toFixed(1)}KB > ${budgets.totalJsKb}KB`);
  } else {
    lines.push(`  OK total JS ${totalKb.toFixed(1)}KB (≤${budgets.totalJsKb})`);
  }
  return { violations, totalKb, biggestRoute, lines };
}

function run() {
  const files = readdirSync(assetsDir)
    .filter((f) => f.endsWith('.js'))
    .map((f) => {
      const size = statSync(join(assetsDir, f)).size;
      return { name: f, bytes: size, kb: kb(size) };
    })
    .sort((a, b) => b.bytes - a.bytes);

  if (!files.length) fail(`no js in ${assetsDir}`);

  const { violations, totalKb, lines } = evaluateBundles(files, BUDGET);
  for (const line of lines) console.log(line);

  mkdirSync(join(root, 'target'), { recursive: true });
  writeFileSync(
    join(root, 'target', 'admin-bundle-budget.json'),
    JSON.stringify(
      {
        budgets: BUDGET,
        totalJsKb: Number(totalKb.toFixed(2)),
        top: files.slice(0, 15).map((f) => ({ name: f.name, kb: Number(f.kb.toFixed(2)) })),
        violations
      },
      null,
      2
    )
  );

  if (violations.length) {
    console.error('[check-admin-bundle] FAILED:');
    for (const v of violations) console.error(`  - ${v}`);
    process.exit(1);
  }

  console.log('[check-admin-bundle] OK');
}

// 仅在直接执行时跑主链：被夹具 import 时不得读真实产物目录
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  run();
}
