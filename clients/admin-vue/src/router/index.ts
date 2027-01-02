import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import { nextTick } from 'vue';
import { isLoggedIn } from '@/api/client';
import { findNavByPath } from '@/config/menu';
import { useAuthStore } from '@/stores/auth';
import { useBrandStore } from '@/stores/brand';
import { safeRedirectPath } from '@/utils/safe-redirect';
import { resolveHomePath } from '@/composables/useNavAccess';
import { decideNavAccess } from '@/router/nav-access';

/** 已移除 NProgress：硬刷新时顶栏品牌色残条易卡住直到点击才消失（lessons #102） */

/** 旧 /warehouse?tab=x 的 tab → 新仓储子页映射（拆分自 WarehouseView 13 tab） */
const ROUTE_TAB_SUB: Record<string, string> = {
  warehouses: 'master',
  bins: 'master',
  suppliers: 'procurement',
  purchase: 'procurement',
  suggestions: 'procurement',
  returns: 'procurement',
  payables: 'procurement',
  stocktakes: 'stock',
  inventory: 'stock',
  movements: 'stock',
  monthly: 'stock',
  'channel-import': 'stock',
  transfers: 'fulfillment',
  outbounds: 'fulfillment',
  transit: 'fulfillment'
};

const bizChildren: RouteRecordRaw[] = [
  {
    path: 'dashboard',
    name: 'dashboard',
    component: () => import('@/views/dashboard/DashboardView.vue'),
    meta: { title: '运营工作台', group: '交易与客服' }
  },
  {
    path: 'analytics',
    name: 'analytics',
    component: () => import('@/views/analytics/AnalyticsView.vue'),
    meta: { title: '数据分析', group: '数据报表' }
  },
  {
    path: 'footfall',
    name: 'footfall',
    component: () => import('@/views/analytics/FootfallView.vue'),
    meta: { title: '客流坪效', group: '数据报表' }
  },
  {
    path: 'reports',
    name: 'reports',
    component: () => import('@/views/reports/DeviceReportView.vue'),
    meta: { title: '设备报表', group: '数据报表' }
  },
  {
    path: 'finance',
    name: 'finance',
    component: () => import('@/views/finance/FinanceView.vue'),
    meta: { title: '财务毛利', group: '数据报表' }
  },
  {
    path: 'fund-bills',
    name: 'fund-bills',
    component: () => import('@/views/finance/FundBillView.vue'),
    meta: { title: '资金账单', group: '财务结算' }
  },
  {
    path: 'settlement-bill-adjustments',
    name: 'settlement-bill-adjustments',
    component: () => import('@/views/finance/SettlementBillAdjustmentsView.vue'),
    meta: {
      title: '月结调整单',
      group: '财务结算',
      perm: 'ops:merchant-withdraw:list'
    }
  },
  {
    path: 'platform-fund',
    name: 'platform-fund',
    component: () => import('@/views/finance/PlatformFundView.vue'),
    meta: { title: '平台资金池', group: '财务结算', perm: 'ops:fund:list' }
  },
  {
    path: 'device-rental',
    name: 'device-rental',
    component: () => import('@/views/finance/DeviceRentalView.vue'),
    meta: { title: '设备租赁', group: '商户与场地', perm: 'ops:fund:list' }
  },
  {
    path: 'sales-reports',
    name: 'sales-reports',
    component: () => import('@/views/reports/SalesReportsView.vue'),
    meta: { title: '销售报表', group: '数据报表' }
  },
  {
    path: 'stock-health',
    name: 'stock-health',
    component: () => import('@/views/reports/StockHealthView.vue'),
    meta: { title: '库存健康', group: '柜机与商品' }
  },
  {
    path: 'stock-risk',
    name: 'stock-risk',
    component: () => import('@/views/reports/StockRiskView.vue'),
    meta: { title: '滞销与风险货柜', group: '柜机与商品', perm: 'ops:stock-health:list' }
  },
  {
    path: 'devices',
    name: 'devices',
    component: () => import('@/views/devices/DeviceListView.vue'),
    meta: { title: '设备管理', group: '柜机与商品' }
  },
  {
    path: 'device-map',
    name: 'device-map',
    component: () => import('@/views/devices/DeviceMapView.vue'),
    meta: { title: '投放地图', group: '柜机与商品' }
  },
  {
    path: 'device-kpi',
    name: 'device-kpi',
    component: () => import('@/views/devices/DeviceKpiView.vue'),
    meta: { title: '设备可用性', group: '柜机与商品' }
  },
  {
    path: 'repair-tickets',
    name: 'repair-tickets',
    component: () => import('@/views/devices/RepairTicketsView.vue'),
    meta: { title: '维修工单', group: '柜机与商品' }
  },
  {
    path: 'device-ops',
    name: 'device-ops',
    component: () => import('@/views/devices/DeviceOpsMonitorView.vue'),
    meta: { title: '设备运维', group: '柜机与商品' }
  },
  {
    path: 'devices/:id',
    name: 'device-detail',
    component: () => import('@/views/devices/DeviceDetailView.vue'),
    meta: {
      title: '设备详情',
      group: '柜机与商品',
      parentTitle: '设备管理',
      parentPath: '/devices'
    }
  },
  {
    path: 'sessions',
    name: 'sessions',
    component: () => import('@/views/sessions/SessionListView.vue'),
    meta: { title: '开门记录', group: '交易与客服' }
  },
  {
    path: 'orders',
    name: 'orders',
    component: () => import('@/views/orders/OrderListView.vue'),
    meta: { title: '订单管理', group: '交易与客服' }
  },
  {
    path: 'order-corrections',
    name: 'order-corrections',
    component: () => import('@/views/orders/OrderCorrectionsView.vue'),
    meta: { title: '订单纠错', group: '交易与客服' }
  },
  {
    path: 'skus',
    name: 'skus',
    component: () => import('@/views/skus/SkuListView.vue'),
    meta: { title: '商品管理', group: '柜机与商品' }
  },
  {
    path: 'product-library',
    name: 'product-library',
    component: () => import('@/views/skus/ProductLibraryView.vue'),
    meta: { title: '商品库与铺货模板', group: '柜机与商品', perm: 'ops:product-library:list' }
  },
  {
    path: 'sku-vision',
    name: 'sku-vision',
    component: () => import('@/views/skus/SkuVisionEnrollView.vue'),
    meta: { title: '识别入驻', group: '柜机与商品' }
  },
  {
    path: 'disputes',
    name: 'disputes',
    component: () => import('@/views/disputes/DisputeListView.vue'),
    meta: { title: '争议审核', group: '交易与客服' }
  },
  {
    path: 'exceptions',
    name: 'exceptions',
    component: () => import('@/views/exceptions/ExceptionListView.vue'),
    meta: { title: '异常中心', group: '交易与客服' }
  },
  {
    path: 'replenishment',
    name: 'replenishment',
    component: () => import('@/views/replenishment/ReplenishmentView.vue'),
    meta: { title: '补货调度', group: '补货与仓储' }
  },
  {
    path: 'prep-orders',
    name: 'prep-orders',
    component: () => import('@/views/replenishment/PrepOrderAdminView.vue'),
    meta: { title: '备货单管理', group: '补货与仓储', perm: 'ops:prep-order:list' }
  },
  {
    path: 'merchants',
    name: 'merchants',
    component: () => import('@/views/merchants/MerchantSplitsView.vue'),
    meta: { title: '商户与分账', group: '商户与场地' }
  },
  {
    path: 'line-managers',
    name: 'line-managers',
    component: () => import('@/views/finance/LineManagerView.vue'),
    meta: { title: '线长钱包', group: '商户与场地' }
  },
  {
    path: 'line-routes',
    name: 'line-routes',
    component: () => import('@/views/finance/LineRoutesView.vue'),
    meta: { title: '线路与提成', group: '补货与仓储', perm: 'ops:replenishment:list' }
  },
  {
    path: 'machine-payee-bills',
    name: 'machine-payee-bills',
    component: () => import('@/views/finance/MachinePayeeBillsView.vue'),
    meta: { title: '机器账单（场地方）', group: '商户与场地', perm: 'ops:device:list' }
  },
  {
    // 2026-12-01：补 name + meta.group（原路由只写了 title，fd9022bb 引入时遗漏）。
    // 缺 name 时 keep-alive 的 cache key 退化为 path（AdminLayout 的 `name || path`），
    // 页签 key 走 path ⇒ 不构成功能缺陷；补 name 是为了能 `router.push({ name: 'settlement-payees' })`
    // 且与其余 80 条组件路由一致。meta.group 同理：面包屑优先 findNavByPath（本页已在
    // menu.ts 登记「财务商户」），只有未登记时才回退 meta.group，缺失同样不致命 ——
    // 补齐是把「让兜底逻辑擦屁股」改成「声明自洽」，避免下一个依赖 meta.group 的消费点踩空。
    // perm 仍在 menu.ts（ops:settlement:view），守卫读 nav.perm。
    path: 'settlement-payees',
    name: 'settlement-payees',
    component: () => import('@/views/finance/SettlementPayeesView.vue'),
    meta: { title: '第三方收款方', group: '财务结算' }
  },
  {
    path: 'merchant-fee-ledgers',
    name: 'merchant-fee-ledgers',
    component: () => import('@/views/finance/MerchantFeeLedgerView.vue'),
    meta: { title: '商户费用台账', group: '财务结算', perm: 'ops:merchant-withdraw:list' }
  },
  {
    path: 'merchant-withdraw',
    name: 'merchant-withdraw',
    component: () => import('@/views/finance/MerchantWithdrawView.vue'),
    meta: { title: '商户提现', group: '财务结算' }
  },
  {
    path: 'reconciliation',
    name: 'reconciliation',
    component: () => import('@/views/reconciliation/ReconciliationView.vue'),
    meta: { title: '对账', group: '财务结算' }
  },
  {
    path: 'consistency',
    name: 'consistency',
    component: () => import('@/views/consistency/ConsistencyView.vue'),
    meta: { title: '数据一致性', group: '财务结算' }
  },
  {
    // 旧 /warehouse 保留为兼容入口：按 ?tab= 归入新的仓储子页（侧栏不再出现）
    path: 'warehouse',
    name: 'warehouse-legacy',
    redirect: (to) => {
      const tab = String((to.query as Record<string, unknown>).tab || '');
      const sub = ROUTE_TAB_SUB[tab] || 'master';
      // 保留 query.tab：子页 WarehouseView 会用它落位到具体 tab（only 子集内自动钳制）
      return { path: `/warehouse/${sub}`, query: { ...to.query } };
    }
  },
  {
    path: 'warehouse/master',
    name: 'warehouse-master',
    component: () => import('@/views/warehouse/WarehouseMasterPage.vue'),
    meta: { title: '仓库与库位', group: '补货与仓储' }
  },
  {
    path: 'warehouse/procurement',
    name: 'warehouse-procurement',
    component: () => import('@/views/warehouse/WarehouseProcurementPage.vue'),
    meta: { title: '采购与供应商', group: '补货与仓储' }
  },
  {
    //V311 配套（缺口 #4 方案 C）：待索赔台账 —— 谁该赔、赔多少钱
    path: 'warehouse/claims',
    name: 'warehouse-claims',
    component: () => import('@/views/warehouse/WriteOffClaimLedgerView.vue'),
    meta: { title: '待索赔台账', group: '补货与仓储' }
  },
  {
    // V327（E7 缺口 #9）：月结单台账 —— 两步法（CB-017）：生成草稿→审批锁单→逐行处置
    path: 'warehouse/monthly-close-sheets',
    name: 'warehouse-monthly-close-sheets',
    component: () => import('@/views/warehouse/WarehouseMonthlyCloseSheetsView.vue'),
    meta: { title: '月结单台账', group: '补货与仓储', perm: 'ops:warehouse:list' }
  },
  {
    // 入库调整单台账：此前只有详情/审批接口，历史单据无列表可查
    path: 'warehouse/inbound-adjustments',
    name: 'warehouse-inbound-adjustments',
    component: () => import('@/views/warehouse/WarehouseInboundAdjustmentsView.vue'),
    meta: { title: '入库调整单', group: '补货与仓储', perm: 'ops:warehouse:list' }
  },
  {
    // V326（E3 缺口 #8）：供应商月度对账单 —— 流水口径（V326 起有数据），期末=期初+应付−退货−付款
    path: 'warehouse/reconciliation',
    name: 'warehouse-reconciliation',
    component: () => import('@/views/warehouse/SupplierReconciliationView.vue'),
    meta: { title: '供应商对账单', group: '补货与仓储' }
  },
  {
    // V320（缺口 #6）：仓库侧近效期预警 —— 🔴 与设备侧的「补货预警」不是同一份数据
    path: 'warehouse/expiry-alerts',
    name: 'warehouse-expiry-alerts',
    component: () => import('@/views/warehouse/WarehouseExpiryAlertsView.vue'),
    meta: { title: '仓库近效期预警', group: '补货与仓储' }
  },
  {
    path: 'warehouse/stock',
    name: 'warehouse-stock',
    component: () => import('@/views/warehouse/WarehouseStockPage.vue'),
    meta: { title: '库存与盘点', group: '补货与仓储' }
  },
  {
    path: 'warehouse/fulfillment',
    name: 'warehouse-fulfillment',
    component: () => import('@/views/warehouse/WarehouseFulfillmentPage.vue'),
    meta: { title: '领货与调拨', group: '补货与仓储' }
  },
  {
    path: 'recharges',
    name: 'recharges',
    component: () => import('@/views/recharges/RechargeListView.vue'),
    meta: { title: '充值管理', group: '财务结算' }
  },
  {
    path: 'balance-refunds',
    name: 'balance-refunds',
    component: () => import('@/views/finance/BalanceRefundView.vue'),
    meta: { title: '余额退款', group: '财务结算' }
  },
  {
    path: 'invoices',
    name: 'invoices',
    component: () => import('@/views/finance/InvoiceListView.vue'),
    meta: { title: '开票申请', group: '财务结算' }
  },
  {
    path: 'merchant-onboarding',
    name: 'merchant-onboarding',
    component: () => import('@/views/merchants/MerchantOnboardingView.vue'),
    meta: { title: '进件工作台', group: '商户与场地' }
  },
  {
    path: 'users',
    name: 'users',
    component: () => import('@/views/users/UserListView.vue'),
    meta: { title: '用户余额', group: '营销与用户' }
  },
  {
    path: 'phone-verify',
    name: 'phone-verify',
    component: () => import('@/views/users/PhoneVerifyView.vue'),
    meta: { title: '手机验证', group: '营销与用户' }
  },
  {
    path: 'vision-mappings',
    name: 'vision-mappings',
    component: () => import('@/views/vision/VisionMappingView.vue'),
    meta: { title: '识别映射', group: '柜机与商品' }
  },
  {
    path: 'jiangyi-products',
    name: 'jiangyi-products',
    component: () => import('@/views/vision/JiangyiProductsView.vue'),
    meta: { title: '将邑商品', group: '柜机与商品' }
  },
  {
    path: 'ota',
    name: 'ota',
    component: () => import('@/views/ota/OtaView.vue'),
    meta: { title: '固件版本', group: '柜机与商品' }
  },
  {
    path: 'sla',
    name: 'sla',
    component: () => import('@/views/sla/SlaView.vue'),
    meta: { title: '服务时限监控', group: '柜机与商品' }
  },
  {
    path: 'risk',
    name: 'risk',
    component: () => import('@/views/risk/RiskView.vue'),
    meta: { title: '风控', group: '营销与用户' }
  },
  {
    path: 'operators',
    name: 'operators',
    component: () => import('@/views/system/OperatorManageView.vue'),
    meta: { title: '运营账号', group: '系统管理' }
  },
  {
    path: 'roles',
    name: 'roles',
    component: () => import('@/views/system/RoleManageView.vue'),
    meta: { title: '角色管理', group: '系统管理' }
  },
  {
    path: 'departments',
    name: 'departments',
    component: () => import('@/views/system/DepartmentManageView.vue'),
    meta: { title: '部门管理', group: '系统管理' }
  },
  {
    path: 'approval-inbox',
    name: 'approval-inbox',
    component: () => import('@/views/system/ApprovalInboxView.vue'),
    meta: { title: '审批待办', group: '系统管理' }
  },
  {
    path: 'approvals',
    name: 'approvals',
    component: () => import('@/views/system/ApprovalConfigView.vue'),
    meta: { title: '审批流配置', group: '系统管理' }
  },
  {
    path: 'menus',
    name: 'menus',
    component: () => import('@/views/system/MenuManageView.vue'),
    meta: { title: '菜单管理', group: '系统管理' }
  },
  { path: 'rbac', redirect: '/roles' },
  {
    path: 'dicts',
    name: 'dicts',
    component: () => import('@/views/system/DictManageView.vue'),
    meta: { title: '字典管理', group: '系统管理' }
  },
  {
    path: 'system-configs',
    name: 'system-configs',
    component: () => import('@/views/system/SystemConfigView.vue'),
    meta: { title: '参数配置', group: '系统管理' }
  },
  {
    path: 'alert-rules',
    name: 'alert-rules',
    component: () => import('@/views/system/AlertRuleView.vue'),
    meta: { title: '告警规则', group: '系统管理' }
  },
  {
    path: 'scheduled-tasks',
    name: 'scheduled-tasks',
    component: () => import('@/views/system/ScheduledTaskView.vue'),
    meta: { title: '定时任务', group: '系统管理' }
  },
  {
    path: 'org-sites',
    name: 'org-sites',
    component: () => import('@/views/system/OrgSitesView.vue'),
    meta: { title: '组织与点位', group: '商户与场地' }
  },
  {
    path: 'announcements',
    name: 'announcements',
    component: () => import('@/views/announcements/AnnouncementsView.vue'),
    meta: { title: '通知公告', group: '系统管理' }
  },
  {
    path: 'audit',
    name: 'audit',
    component: () => import('@/views/system/AuditLogView.vue'),
    meta: { title: '审计日志', group: '系统管理' }
  },
  {
    path: 'devops',
    name: 'devops',
    component: () => import('@/views/system/DevOpsHubView.vue'),
    meta: { title: 'DevOps 中心', group: '系统管理' }
  },
  {
    path: 'observability',
    name: 'observability',
    component: () => import('@/views/system/ObservabilityView.vue'),
    meta: { title: '日志中心', group: '系统管理' }
  },
  { path: 'oper-logs', redirect: '/audit' },
  {
    path: 'promotions',
    name: 'promotions',
    component: () => import('@/views/promotions/PromotionsView.vue'),
    meta: { title: '营销活动', group: '营销与用户' }
  },
  {
    path: 'coupons',
    name: 'coupons',
    component: () => import('@/views/promotions/CouponsView.vue'),
    meta: { title: '优惠券', group: '营销与用户' }
  },
  {
    path: 'ad-assets',
    name: 'ad-assets',
    component: () => import('@/views/growth/AdAssetsView.vue'),
    meta: { title: '素材库', group: '营销与用户' }
  },
  {
    path: 'ad-campaigns',
    name: 'ad-campaigns',
    component: () => import('@/views/growth/AdCampaignsView.vue'),
    meta: { title: '投放计划', group: '营销与用户' }
  },
  {
    path: 'points-redeem',
    name: 'points-redeem',
    component: () => import('@/views/growth/PointsRedeemView.vue'),
    meta: { title: '积分兑换管理', group: '营销与用户' }
  },
  {
    path: 'member-levels',
    name: 'member-levels',
    component: () => import('@/views/growth/MemberLevelsView.vue'),
    meta: { title: '会员等级规则', group: '营销与用户' }
  },
  {
    path: 'marketing-roi',
    name: 'marketing-roi',
    component: () => import('@/views/growth/MarketingRoiView.vue'),
    meta: { title: '活动效果分析', group: '数据报表' }
  },
  {
    // 增长报表族：积分负债/增长成本/首单漏斗/召回明细/满意度（此前后端有接口无页面）
    path: 'growth-reports',
    name: 'growth-reports',
    component: () => import('@/views/growth/GrowthReportsView.vue'),
    meta: { title: '增长报表', group: '数据报表' }
  },
  {
    path: 'replenishment-staff',
    name: 'replenishment-staff',
    component: () => import('@/views/growth/ReplenishmentStaffView.vue'),
    meta: { title: '补货员效率', group: '补货与仓储' }
  },
  {
    path: 'sku-review',
    name: 'sku-review',
    component: () => import('@/views/growth/SkuReviewView.vue'),
    meta: { title: '选品诊断', group: '柜机与商品' }
  },
  {
    path: 'user-analysis',
    name: 'user-analysis',
    component: () => import('@/views/growth/UserAnalysisView.vue'),
    meta: { title: '用户分析', group: '数据报表' }
  },
  {
    path: 'notifications',
    name: 'notifications',
    component: () => import('@/views/growth/NotificationsView.vue'),
    meta: { title: '消息记录', group: '营销与用户' }
  },
  {
    path: 'feedback',
    name: 'feedback',
    component: () => import('@/views/feedback/FeedbackView.vue'),
    meta: { title: '用户反馈', group: '交易与客服' }
  },
  {
    path: 'profile',
    name: 'profile',
    component: () => import('@/views/profile/ProfileView.vue'),
    meta: { title: '个人中心', group: '系统管理' }
  },
  {
    path: 'forbidden',
    name: 'forbidden',
    component: () => import('@/views/error/ForbiddenView.vue'),
    meta: { title: '无权访问', group: '系统管理' }
  },
  {
    // R19-23：RBAC 拉取失败（429/5xx/网络）专用落地页——与「无权访问」严格分开，
    // 否则瞬态故障会被当成权限问题（守卫里 restore 的返回值此前被忽略）。
    path: 'rbac-unavailable',
    name: 'rbac-unavailable',
    component: () => import('@/views/error/RbacUnavailableView.vue'),
    meta: { title: '权限加载失败', group: '系统管理' }
  }
];

const router = createRouter({
  history: createWebHistory('/admin/'),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/LoginView.vue'),
      meta: { public: true }
    },
    // 兼容书签/直开 /admin/index.html（history base 下会变成 /index.html）
    { path: '/index.html', redirect: '/dashboard' },

    {
      path: '/print',
      name: 'print',
      component: () => import('@/views/print/PrintView.vue'),
      // 权限走 findNavByPath('/print') 的 **perms**（OR：仓储/SKU/采购三选一），
      // 由 beforeEach 的 decideNavAccess 判定（MA-317 起 perms 才真的生效）
      meta: { title: '打印单据', group: '补货与仓储' }
    },
    {
      // 全屏态势大屏：脱离 AdminLayout（无侧栏/页签），权限同 /print 走
      // findNavByPath('/big-screen') → ops:dashboard:view 在 beforeEach 校验
      path: '/big-screen',
      name: 'big-screen',
      component: () => import('@/views/dashboard/BigScreenView.vue'),
      meta: { title: '运营大屏', group: '数据报表' }
    },
    {
      path: '/',
      component: () => import('@/layouts/AdminLayout.vue'),
      redirect: '/dashboard',
      children: [
        ...bizChildren,
        {
          path: ':pathMatch(.*)*',
          name: 'not-found',
          component: () => import('@/views/error/NotFoundView.vue'),
          meta: { title: '页面不存在', group: '系统管理' }
        }
      ]
    }
  ]
});

router.beforeEach(async (to) => {
  if (to.name === 'login' && isLoggedIn()) {
    const auth = useAuthStore();
    if (!auth.rbacHydrated) {
      await auth.restore();
    }
    const home = resolveHomePath(auth);
    const requested = safeRedirectPath(to.query.redirect, home);
    // 2026-12-15 审查 P3：权限判定只看路径 —— 带筛选条件的深链（/replenishment?tab=expiry&deviceId=…）
    // 原先整串喂给 findNavByPath（精确匹配）⇒ 判不出菜单 ⇒ 被丢回首页，筛选条件一起丢。
    const nav = findNavByPath(requested.split('?')[0] || requested);
    const ok = !!nav && (!nav.perm || auth.canAccessNav(nav));
    const dest = ok ? requested : home;
    return { path: dest };
  }
  if (to.meta.public) return true;
  if (!isLoggedIn()) {
    const redirect = safeRedirectPath(to.fullPath, '/dashboard');
    return { name: 'login', query: { redirect } };
  }

  // 错误页本身不做权限拦截，避免循环跳转
  if (to.name === 'forbidden' || to.name === 'not-found' || to.name === 'rbac-unavailable')
    return true;

  const auth = useAuthStore();
  if (!auth.rbacHydrated || auth.navLoadFailed) {
    const restored = await auth.restore();
    // R19-23：restore 失败 ≠ 没权限。restore 在 429/5xx/网络抖动时刻意不 logout（R15-K1/K2），
    // 此时 rbacHydrated 仍是 false ⇒ 后面的 hasPerm 全 false ⇒ 用户被送到「无权访问」。
    // 那是把「后端抖了一下」报成「你的权限被收走了」，排障方向完全错。
    // 区分判据：仍处于登录态（token 未被清）且 rbac 仍未就绪 ⇒ 归为「加载失败」，给可重试页。
    if (!restored && isLoggedIn() && (!auth.rbacHydrated || auth.navLoadFailed)) {
      return {
        name: 'rbac-unavailable',
        query: { from: to.fullPath, title: String(to.meta.title || '') },
        replace: true
      };
    }
  }
  const metaPerm = typeof to.meta.perm === 'string' ? to.meta.perm : '';
  const nav = findNavByPath(to.path);
  // MA-317：三条判据（未登记 / 功能码 / 菜单可见性）收进纯函数——旧写法在这里写了两遍
  // 且第二条以 `nav?.perm` 为前提，导致 `/print` 这类只在菜单里声明 `perms` 数组的隐藏页
  // 恒被放行（地址栏直入绕过侧栏）。判据本体见 router/nav-access.ts + 同名单测。
  const verdict = decideNavAccess({
    metaPerm,
    nav,
    hasPerm: (perm) => auth.hasPerm(perm),
    canAccessNav: (item) => auth.canAccessNav(item)
  });
  if (verdict === 'unregistered') {
    return {
      name: 'forbidden',
      query: {
        from: to.fullPath,
        title: String(to.meta.title || '')
      },
      replace: true
    };
  }
  if (verdict === 'denied') {
    // 默认工作台等落页无权限时，落到首个可进菜单（补货员等），避免一登录就「无权」
    if (to.path === '/dashboard' || to.path === '/') {
      const home = resolveHomePath(auth);
      return { path: home, replace: true };
    }
    return {
      name: 'forbidden',
      query: {
        from: to.fullPath,
        title: String(to.meta.title || nav?.title || '')
      },
      replace: true
    };
  }
  return true;
});

// 动态页面标题：每个路由的 meta.title 会拼到浏览器标签页上；切页后把焦点落到主内容（键盘/读屏）
router.afterEach((to) => {
  const brand = useBrandStore();
  const base = brand.documentBaseTitle || 'AI开门柜 · 运营管理系统';
  const pageTitle = to.meta.title as string | undefined;
  document.title = pageTitle ? `${pageTitle} · ${base}` : base;
  // 登录页自行聚焦手机号，避免与 #main-content 抢焦点
  if (to.path === '/login' || to.name === 'login') return;
  void nextTick(() => {
    const main = document.getElementById('main-content');
    if (!(main instanceof HTMLElement)) return;
    // 已在主内容内输入时不抢焦点（如表单 keep-alive 后回页）
    if (main.contains(document.activeElement)) return;
    main.focus({ preventScroll: true });
  });
});

export default router;
