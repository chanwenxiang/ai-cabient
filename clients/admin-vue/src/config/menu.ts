export interface NavItem {
  path: string;
  title: string;
  /** 一级分组（与菜单管理 ops:nav:* 目录一致） */
  group: string;
  keywords?: string[];
  /** 若依风格菜单权限码（C 级）；缺省则登录可见 */
  perm?: string;
  /**
   * 多权限码（OR 语义）：页面实际要调多个模块的接口时用。
   *
   * <p>P3-r19-6（2026-11-12）：`/print` 只登记了 `ops:warehouse:list`，但页面还会读
   * `/ops/skus`（`ops:sku:list`）与 `purchase-orders/{id}`（`ops:procurement:list`）——
   * 只有 sku 权限的人点「打印标签」被守卫拦成「无权访问」，只有 warehouse 权限的人
   * 进去后 403 被 softFallback 吞成「暂无打印内容」。两者都是假象。
   * 声明 `perms` 后，任一权限即可进入；页面内再按实际 403 显式提示。
   */
  perms?: string[];
  /**
   * 全局搜索命中本页时把搜索词带进 ?keyword=（页面首查即定位，如搜破窗进参数页、
   * 搜 super_admin_phone 进告警页）；侧栏跳转不带词。仅认 route.query.keyword 的页可标。
   */
  searchKeywordQuery?: boolean;
}

/** 侧栏 / 菜单管理共用的一级分类顺序 */
export const NAV_GROUPS = [
  '交易与客服',
  '柜机与商品',
  '补货与仓储',
  '商户与场地',
  '财务结算',
  '营销与用户',
  '数据报表',
  '系统管理'
] as const;

const BASE_NAV: NavItem[] = [
  {
    path: '/dashboard',
    title: '运营工作台',
    group: '交易与客服',
    perm: 'ops:dashboard:view',
    keywords: ['概览', '工作台', 'dashboard', '异常', '预警']
  },
  {
    path: '/orders',
    title: '订单管理',
    group: '交易与客服',
    perm: 'ops:order:list',
    keywords: ['交易履约', 'order']
  },
  {
    path: '/order-corrections',
    title: '订单纠错',
    group: '交易与客服',
    perm: 'ops:order-correction:list',
    keywords: ['额外退款', '纠错明细', '关单', '黑名单', '催缴', '异常订单']
  },
  {
    path: '/sessions',
    title: '开门记录',
    group: '交易与客服',
    perm: 'ops:session:list',
    keywords: ['交易履约', '会话', 'session']
  },
  {
    path: '/disputes',
    title: '争议审核',
    group: '交易与客服',
    // 客服角色常只授裁决码 ops:dispute:resolve：perms-only（OR），勿再加 perm 单码，
    // 否则 decideNavAccess 先按 perm 判 denied，客服看不到菜单也进不来（第六轮）。
    perms: ['ops:dispute', 'ops:dispute:resolve'],
    keywords: ['交易履约', '争议', 'dispute']
  },
  {
    path: '/feedback',
    title: '用户反馈',
    group: '交易与客服',
    // 同争议：客服只授回复码时也须可见（perms-only OR，见 /disputes 注释）
    perms: ['ops:feedback', 'ops:feedback:reply'],
    keywords: ['增长风控', '反馈', '投诉', '建议', 'feedback']
  },
  {
    path: '/exceptions',
    title: '异常中心',
    group: '交易与客服',
    perm: 'ops:exception:list',
    keywords: ['交易履约', '异常', '超时', 'exception']
  },

  {
    path: '/device-ops',
    // 设备三名去重（审查 §三.1）：运维处置 / 档案 / 可用率，各写清职能，旧名留关键词
    title: '柜机运维处置',
    group: '柜机与商品',
    perm: 'ops:device-ops:list',
    keywords: ['设备商品', '设备运维', '运维', '离线', '锁机', 'device-ops']
  },
  {
    path: '/devices',
    title: '柜机档案',
    group: '柜机与商品',
    perm: 'ops:device:list',
    keywords: ['设备商品', '设备管理', '设备列表', '柜机', 'device']
  },
  {
    path: '/device-map',
    title: '投放地图',
    group: '柜机与商品',
    perm: 'ops:device-map:view',
    keywords: ['设备商品', '地图', '点位', '坐标', '投放']
  },
  {
    path: '/device-kpi',
    title: '柜机可用率',
    group: '柜机与商品',
    perm: 'ops:device-kpi:view',
    keywords: ['设备商品', '设备可用性', '设备', '可用性', '可用率', 'KPI', '锁机', '恢复', '离线']
  },
  {
    path: '/repair-tickets',
    title: '维修工单',
    group: '柜机与商品',
    perm: 'ops:repair:list',
    keywords: ['设备商品', '维修', '工单', 'repair']
  },
  {
    path: '/ota',
    title: '固件版本',
    group: '柜机与商品',
    perm: 'ops:ota:list',
    keywords: ['仓储履约', 'ota', '固件', '升级', '版本']
  },
  {
    path: '/sla',
    title: '服务时限监控',
    group: '柜机与商品',
    perm: 'ops:sla',
    keywords: ['仓储履约', 'sla', '服务时限', '开门成功率', '识别耗时', '在线率']
  },
  {
    path: '/stock-health',
    // 命名去重：本页看柜机侧缺货/临期预警，与补货与仓储组「仓库存与盘点」（台账）区分
    title: '柜机库存预警',
    group: '柜机与商品',
    perm: 'ops:stock-health:list',
    keywords: ['概览', '库存健康', '缺货', '断货', '临期', '柜机库存', 'stock']
  },
  {
    path: '/stock-risk',
    title: '滞销与风险货柜',
    group: '柜机与商品',
    perm: 'ops:stock-health:list',
    keywords: ['滞销', '风险货柜', '离线', '异常', '临期', '排行榜', 'stock', 'risk']
  },
  {
    path: '/skus',
    title: '商品管理',
    group: '柜机与商品',
    perm: 'ops:sku:list',
    keywords: ['设备商品', 'sku', '商品', '定价', '条码', '品牌']
  },
  {
    path: '/product-library',
    title: '商品库与铺货模板',
    group: '柜机与商品',
    perm: 'ops:product-library:list',
    keywords: ['商品库', '铺货模板', '多柜铺货', '组织关联', 'product', 'template']
  },
  {
    path: '/sku-review',
    title: '选品诊断',
    group: '柜机与商品',
    perm: 'ops:sku-review:list',
    keywords: ['设备商品', '选品', '淘汰', '滞销', '动销', 'sku-review']
  },
  {
    path: '/sku-vision',
    title: '识别入驻',
    group: '柜机与商品',
    perm: 'ops:sku:list',
    keywords: ['设备商品', 'sku', '识别', '入驻', 'vision', '类名', '端侧']
  },
  {
    path: '/jiangyi-products',
    title: '将邑商品',
    group: '柜机与商品',
    // 第七章商品面：按条码查厂商状态/建档/批量刷新/看驳回原因；拍照采集在商户小程序
    // 🔴 菜单权限码必须是「菜单级」(C/M) 权限：路由守卫除 hasPerm 外还要过
    //    isNavMenuActive，而 /rbac/me/nav 只返回 C/M 类型的 ACTIVE 码 ⇒ 挂 F 类型码
    //    （如原来的 ops:sku:edit）会让本页对所有人永久「无权访问」，超管也不例外。
    //    写操作（建档/批量刷新）由页内按钮按 ops:sku:edit 单独控制。
    perm: 'ops:sku:list',
    keywords: ['设备商品', '将邑', '商品', '建档', '采集', '条码', '上架', '驳回']
  },
  {
    path: '/vision-mappings',
    title: '识别映射',
    group: '柜机与商品',
    // 旧 ops:vision:list 随旧映射控制器删除（批5）；页面数据源=AdminJiangyiController（ops:device:*）
    perm: 'ops:device:list',
    keywords: ['设备商品', '映射', 'vision', '类名', '端侧']
  },

  {
    path: '/replenishment',
    title: '补货调度',
    group: '补货与仓储',
    perm: 'ops:replenishment:list',
    keywords: ['仓储履约', '补货', '开门', '路线']
  },
  {
    path: '/prep-orders',
    title: '备货单管理',
    group: '补货与仓储',
    perm: 'ops:prep-order:list',
    keywords: ['备货单', '待确认', '已生成', '锁定', '撤销', 'prep', 'order']
  },
  {
    path: '/warehouse/fulfillment',
    // 🔴 铁律 80 / CB-074（2026-10-29）：分仓→柜是补货员**自提自送**，没有「在途」这一段
    //   ——旧标题把它说成柜机那边也有运输在途。本页 = 出库领货 + 跨仓调拨。
    title: '领货与调拨',
    group: '补货与仓储',
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '调拨', '出库', '领货', '上柜', '未结', '履约']
  },
  {
    path: '/warehouse/stock',
    // 命名去重：仓库台账侧，与柜机与商品组「柜机库存预警」（柜机侧缺货/临期）区分
    title: '仓库存与盘点',
    group: '补货与仓储',
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '库存与盘点', '库存', '批次', '盘点', '流水', '月结', 'stock']
  },
  {
    path: '/warehouse/expiry-alerts',
    title: '仓库近效期预警',
    group: '补货与仓储',
    // 🔴 与设备侧「补货预警」同用 `ops:warehouse:list`：看仓库里哪些批次快到期
    //   是**仓库管理**的日常动作，不该只给补货调度角色。
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '效期', '过期', '临期', '预警', '批次', 'expiry', 'near-expiry']
  },
  {
    path: '/warehouse/master',
    title: '仓库与库位',
    group: '补货与仓储',
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '仓库', '库位', '货位', 'warehouse']
  },
  {
    path: '/warehouse/procurement',
    title: '采购与供应商',
    group: '补货与仓储',
    // 与旧「仓库」菜单同码：V111 的采购权授予存在历史漂移（部分仓库角色没跟上），
    // 若用 procurement:list 会让这些角色整页消失；页内 tab 级权限+空态提示兜底
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '采购', '供应商', '建议', '退货', '应付', 'procurement']
  },
  {
    path: '/warehouse/reconciliation',
    title: '供应商对账单',
    group: '补货与仓储',
    // 🔴 D28-B15：V326 上线时漏登记侧栏——路由在（warehouse/reconciliation）但 findNavByPath
    //   解析不到 ⇒ beforeEach fail-closed，直链必 403，页面成死路。
    //   菜单码沿用兄弟子页口径 `ops:warehouse:list`（ACTIVE 菜单表里没有任何行用
    //   ops:procurement:list，挂它会过 hasPerm 却卡 isNavMenuActive ⇒ 仍然 403）；
    //   「生成对账单」按钮由页内 canList（ops:procurement:list，= 后端注解）收口，
    //   只有查看权的人看到页壳 + 「无采购查看权限」空态。
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '对账', '供应商', '月度对账', 'reconciliation']
  },
  {
    path: '/warehouse/monthly-close-sheets',
    title: '月结单台账',
    group: '补货与仓储',
    // AU-176：V327 月结单面，后端 OpsWarehouseController close-sheets 族 = ops:warehouse:list
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '月结', '月结单', '台账', 'close-sheet']
  },
  {
    path: '/warehouse/inbound-adjustments',
    title: '入库调整单',
    group: '补货与仓储',
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '入库', '调整单', '审批', 'inbound-adjustments'],
    searchKeywordQuery: true
  },
  {
    path: '/warehouse/claims',
    title: '待索赔台账',
    group: '补货与仓储',
    // 🔴 刻意沿用 `ops:warehouse:list`（与「采购与供应商」同码），**不用**
    //   `ops:replenishment:list` —— 后者只授予了补货调度角色，
    //   而查「谁该赔钱」是**财务/仓库管理**的日常动作，不该只给补货员看。
    //   页内 `v-if="canList"` + 空态提示兜底，权限不足时不至于白屏。
    perm: 'ops:warehouse:list',
    keywords: ['仓储履约', '报损', '索赔', '台账', '赔付', '责任', 'claim', 'write-off']
  },
  {
    path: '/replenishment-staff',
    title: '补货员效率',
    group: '补货与仓储',
    perm: 'ops:replenishment:list',
    keywords: ['仓储履约', '补货员', '效率', '任务', '准时率', 'replenishment-staff']
  },
  {
    path: '/line-routes',
    title: '线路与提成',
    group: '补货与仓储',
    perm: 'ops:replenishment:list',
    keywords: ['商户管理', '线路', '提成', '路线', 'route']
  },

  {
    path: '/merchants',
    title: '商户与分账',
    group: '商户与场地',
    perm: 'ops:merchant:list',
    keywords: ['商户管理', '商户', '分账', '开关']
  },
  {
    path: '/merchant-onboarding',
    title: '进件工作台',
    group: '商户与场地',
    perm: 'ops:merchant:onboard:list',
    keywords: ['商户管理', '进件', '微信', '支付宝', '支付分', 'onboarding']
  },
  {
    path: '/org-sites',
    title: '组织与点位',
    group: '商户与场地',
    perm: 'ops:org:list',
    keywords: ['系统', '组织', '点位', '场地', '合同', '布机', '撤机', 'org']
  },
  {
    path: '/line-managers',
    title: '线长钱包',
    group: '商户与场地',
    perm: 'ops:line-manager:list',
    keywords: ['商户管理', '线长', '提现', '佣金', '钱包']
  },
  {
    path: '/device-rental',
    title: '设备租赁',
    group: '商户与场地',
    // 读面与 OpsDeviceRentalController 的列表权限对齐（ops:fund:list），管理动作页内 ops:rental:manage
    perm: 'ops:fund:list',
    keywords: ['财务结算', '租赁', '租金', '押金', '账单', 'rental']
  },
  {
    path: '/machine-payee-bills',
    title: '机器账单（场地方）',
    group: '商户与场地',
    perm: 'ops:device:list',
    keywords: ['财务结算', '机器账单', '场地', '电费', '返点', '收款人']
  },

  {
    path: '/fund-bills',
    title: '资金账单',
    group: '财务结算',
    perm: 'ops:fund:list',
    keywords: ['财务结算', '资金', '账单', '账务', 'ledger']
  },
  {
    path: '/platform-fund',
    title: '平台资金池',
    group: '财务结算',
    // AU-176（2026-10-18）：路由/meta.perm/菜单三缺二 ⇒ 全员（含超管）403；后端 V341 早已就绪
    perm: 'ops:fund:list',
    keywords: ['财务结算', '平台资金', '资金池', '备付', '归集', 'platform-fund']
  },
  {
    path: '/merchant-withdraw',
    title: '商户提现',
    group: '财务结算',
    perm: 'ops:merchant-withdraw:list',
    keywords: ['商户管理', '商户提现', '钱包', '打款', '结算']
  },
  {
    path: '/merchant-fee-ledgers',
    title: '商户费用台账',
    group: '财务结算',
    perm: 'ops:merchant-withdraw:list',
    keywords: ['财务结算', '费用台账', '租金', '流量费', '欠费', '重跑日扣', '结清']
  },
  {
    path: '/settlement-bill-adjustments',
    title: '月结调整单',
    group: '财务结算',
    perm: 'ops:merchant-withdraw:list',
    keywords: ['财务结算', '月结', '调整', '冲正', '退款', 'settlement']
  },
  {
    path: '/settlement-payees',
    title: '第三方收款方',
    group: '财务结算',
    perm: 'ops:settlement:view',
    keywords: ['财务结算']
  },
  {
    path: '/reconciliation',
    title: '对账',
    group: '财务结算',
    perm: 'ops:reconciliation:list',
    keywords: ['财务结算', '对账', 'recon']
  },
  {
    path: '/consistency',
    title: '数据一致性',
    group: '财务结算',
    perm: 'ops:consistency:list',
    keywords: ['财务结算', '一致性', '巡检', 'consistency', '库存', '金额']
  },
  {
    path: '/recharges',
    title: '充值管理',
    group: '财务结算',
    perm: 'ops:recharge:list',
    keywords: ['财务结算', '充值', '余额']
  },
  {
    path: '/balance-refunds',
    title: '余额退款',
    group: '财务结算',
    perm: 'ops:balance-refund:list',
    keywords: ['财务结算', '余额退款', '退余额', '原路退']
  },
  {
    path: '/invoices',
    title: '开票申请',
    group: '财务结算',
    perm: 'ops:invoice:list',
    keywords: ['商户管理', '开票', '发票', '税号', 'invoice']
  },

  {
    path: '/users',
    title: '用户余额',
    group: '营销与用户',
    perm: 'ops:user:list',
    keywords: ['商户管理', '用户', '余额', '实名', '灰度']
  },
  {
    path: '/phone-verify',
    title: '手机验证',
    group: '营销与用户',
    perm: 'ops:phone-verify:list',
    keywords: ['增长风控', '手机验证', '验证流水']
  },
  {
    path: '/risk',
    title: '风控',
    group: '营销与用户',
    perm: 'ops:risk:list',
    keywords: ['增长风控', '黑名单', '风险']
  },
  {
    path: '/promotions',
    title: '营销活动',
    group: '营销与用户',
    perm: 'ops:promotion:list',
    keywords: ['增长风控', '营销', '活动', 'promotion', '满减', '折扣']
  },
  {
    path: '/coupons',
    title: '优惠券',
    group: '营销与用户',
    perm: 'ops:coupon:list',
    keywords: ['增长风控', '优惠券', 'coupon', '发券']
  },
  {
    path: '/points-redeem',
    title: '积分兑换管理',
    group: '营销与用户',
    perm: 'ops:points:list',
    keywords: ['增长风控', '积分', '兑换', 'points', 'redeem']
  },
  {
    path: '/member-levels',
    title: '会员等级规则',
    group: '营销与用户',
    perm: 'ops:member-level:list',
    keywords: ['增长风控', '会员', '等级', '积分倍率', 'member-level']
  },
  {
    path: '/ad-assets',
    title: '素材库',
    group: '营销与用户',
    perm: 'ops:ad:list',
    keywords: ['增长风控', '素材', '广告', '媒体', '上传']
  },
  {
    path: '/ad-campaigns',
    title: '投放计划',
    group: '营销与用户',
    // H51：OpsAdController 投放计划接口只要求 ops:ad:list / ops:ad:edit，ops:ad:campaign:list 后端零引用；
    // V170 对内置角色同时授了 ops:ad:list，改后不丢菜单。
    perm: 'ops:ad:list',
    keywords: ['增长风控', '投放', '广告', 'campaign', '轮播']
  },
  {
    path: '/notifications',
    title: '消息记录',
    group: '营销与用户',
    perm: 'ops:notify:list',
    keywords: ['增长风控', '消息', '通知', 'notification']
  },

  {
    path: '/big-screen',
    title: '运营大屏',
    group: '数据报表',
    // H51：后端无接口要求 ops:bigscreen:view（大屏数据接口用 ops:dashboard:view / ops:analytics:view，
    // workbench 仅认 dashboard:view）。V154 把 bigscreen:view 恰好授给了有 dashboard:view 的角色，
    // 改用 ops:dashboard:view 后内置角色可见集不变，且与页面实际 API 权限对齐。
    perm: 'ops:dashboard:view',
    keywords: ['概览', '大屏', '监控', 'big screen', '驾驶舱']
  },
  {
    path: '/analytics',
    title: '数据分析',
    group: '数据报表',
    perm: 'ops:analytics:view',
    keywords: ['概览', '图表', '趋势', '营收', 'analytics', '看板']
  },
  {
    path: '/footfall',
    title: '客流坪效',
    group: '数据报表',
    perm: 'ops:analytics:footfall:view',
    keywords: ['概览', '客流', '坪效', '热区', '转化', 'footfall', '热力']
  },
  {
    path: '/reports',
    // 命名去重（审查 §三.1）：与设备运维/档案/可用率区分，本页是营收报表
    title: '柜机营收报表',
    group: '数据报表',
    perm: 'ops:report:device',
    keywords: ['概览', '设备报表', '报表', 'report', '设备营收', '柜机营收']
  },
  {
    path: '/sales-reports',
    title: '销售报表',
    group: '数据报表',
    perm: 'ops:sales-report:list',
    keywords: ['概览', '销售', '商品报表', '货柜报表', '商户报表']
  },
  {
    path: '/finance',
    // 命名去重：本页是经营分析（数据报表组），与「财务结算」组（账单/提现/对账）区分
    title: '经营毛利分析',
    group: '数据报表',
    perm: 'ops:finance:view',
    keywords: ['概览', '财务毛利', '财务', '毛利', '成本', '利润', 'finance']
  },
  {
    path: '/user-analysis',
    title: '用户分析',
    group: '数据报表',
    perm: 'ops:user-analysis:view',
    keywords: ['概览', '用户', '复购', '活跃', '沉睡', 'user-analysis']
  },
  {
    path: '/marketing-roi',
    title: '活动效果分析',
    group: '数据报表',
    perm: 'ops:marketing-roi:view',
    keywords: ['增长风控', '活动', 'ROI', '营销', '核销', 'marketing-roi']
  },
  {
    path: '/growth-reports',
    title: '增长报表',
    group: '数据报表',
    // 五 tab 各认各的后端权限（积分/营销报表/用户分析/争议），任一菜单级权限可进，页内按权限显隐 tab
    perms: [
      'ops:points:list',
      'ops:marketing-roi:view',
      'ops:user-analysis:view',
      'ops:dispute:satisfaction'
    ],
    keywords: ['增长风控', '积分负债', '增长成本', '漏斗', '召回', '满意度', 'growth-reports']
  },

  {
    path: '/operators',
    title: '运营账号',
    group: '系统管理',
    perm: 'ops:rbac:assign',
    keywords: ['系统', '运营账号', '用户授权', '角色分配', '商户范围', 'operator']
  },
  {
    path: '/roles',
    title: '角色管理',
    group: '系统管理',
    perm: 'ops:rbac:role',
    keywords: ['系统', '角色', '权限字符', '分配权限', 'rbac', 'role']
  },
  {
    path: '/departments',
    title: '部门管理',
    group: '系统管理',
    perm: 'ops:dept:list',
    keywords: ['系统', '部门', '财务', '总部', '采购', '经理', 'department']
  },
  {
    path: '/menus',
    title: '菜单管理',
    group: '系统管理',
    perm: 'ops:rbac:menu',
    keywords: ['系统', '菜单', '目录', '按钮', 'M', 'C', 'F', '权限树']
  },
  {
    path: '/approval-inbox',
    title: '审批待办',
    group: '系统管理',
    perm: 'ops:approval:list',
    keywords: ['系统', '审批', '待办', '批量审批', 'approval', 'inbox']
  },
  {
    path: '/approvals',
    title: '审批流配置',
    group: '系统管理',
    perm: 'ops:approval:config',
    keywords: ['系统', '审批', '流程', '节点', '部门', 'approval']
  },
  {
    path: '/dicts',
    title: '字典管理',
    group: '系统管理',
    perm: 'ops:dict:list',
    keywords: ['系统', '字典', 'dict', '枚举']
  },
  {
    path: '/system-configs',
    title: '参数配置',
    group: '系统管理',
    perm: 'ops:config:list',
    // 破窗/危险配置复核入口在本页复核卡（不在菜单里单列）：全局搜这些词必须能找到本页，
    // 否则紧急时搜「破窗」无结果（2026-12-27 实测）。超管电话/值班归告警页，不在此抢词。
    keywords: [
      '系统',
      '参数',
      '配置',
      'config',
      'settings',
      '破窗',
      'break-glass',
      'breakglass',
      '危险配置',
      '双人复核',
      '复核'
    ],
    searchKeywordQuery: true
  },
  {
    path: '/alert-rules',
    title: '告警规则',
    group: '系统管理',
    perm: 'ops:config:list',
    // 告警族键只在本页维护：搜键名/口语词（super_admin_phone、超管电话、值班）直达本页定位，
    // 不让运营先去参数页搜到 0 条再猜（别名口径与 utils/alert-config-keys 一致）。
    keywords: [
      '系统',
      '告警',
      '规则',
      'SLA',
      '阈值',
      '卡点',
      'super_admin_phone',
      'ops.alert.super_admin_phone',
      '超管电话',
      '超管手机号',
      '值班',
      '值班表',
      'oncall',
      'oncall_roster',
      '告警升级',
      '升级链'
    ],
    searchKeywordQuery: true
  },
  {
    path: '/scheduled-tasks',
    title: '定时任务',
    group: '系统管理',
    perm: 'ops:task:list',
    keywords: ['系统', '定时', '任务', '调度', 'job', 'task']
  },
  {
    path: '/announcements',
    title: '通知公告',
    group: '系统管理',
    perm: 'ops:announcement:list',
    keywords: ['系统', '公告', '通知', 'announce']
  },
  {
    path: '/audit',
    title: '审计日志',
    group: '系统管理',
    perm: 'ops:audit:list',
    keywords: ['系统', '审计', '日志', 'audit']
  },
  {
    path: '/devops',
    title: 'DevOps 中心',
    group: '系统管理',
    perm: 'ops:devops:view',
    keywords: [
      '系统',
      'devops',
      'grafana',
      'prometheus',
      'actions',
      'sonar',
      'github',
      '监控',
      'CI'
    ]
  },
  {
    path: '/observability',
    title: '日志中心',
    group: '系统管理',
    // 复用 ops:devops:view：日志/链路与 DevOps 中心是同一类运维能力，V249 已把该码从非 admin
    // 角色回收（即同权=仅 admin 可见）。刻意不新增权限码 —— 复用已有 C 级菜单行（V229）即可让
    // 侧栏可见，免去一条仅为一屏 iframe 服务的迁移与角色授权。
    perm: 'ops:devops:view',
    keywords: [
      '系统',
      '日志',
      'log',
      'loki',
      '链路',
      'trace',
      'tempo',
      'grafana',
      '看日志',
      '可观测'
    ]
  },
  {
    path: '/profile',
    title: '个人中心',
    group: '系统管理',
    keywords: ['系统', '账号', 'profile', '我']
  }
];

export const NAV_ITEMS: NavItem[] = BASE_NAV;

export function findNavByPath(path: string) {
  if (path.startsWith('/devices/') && path !== '/devices') {
    return {
      path,
      title: '柜机详情',
      group: '柜机与商品',
      parentTitle: '柜机档案',
      parentPath: '/devices',
      perm: 'ops:device:list'
    };
  }
  // 打印页不进侧栏，但必须按「谁能进」而不是「仓储专属」——它同时服务 sku 标签与采购单
  if (path === '/print') {
    return {
      path: '/print',
      title: '打印单据',
      group: '补货与仓储',
      parentTitle: '仓库与库位',
      parentPath: '/warehouse/master',
      perms: ['ops:warehouse:list', 'ops:sku:list', 'ops:procurement:list']
    };
  }
  return NAV_ITEMS.find((n) => n.path === path);
}

export function searchNavItems(query: string, canAccess?: (item: NavItem) => boolean): NavItem[] {
  // 空格/连字符/下划线不敏感：break glass、break-glass、super admin phone 都能命中
  const normalize = (text: string) =>
    text
      .trim()
      .toLowerCase()
      .replace(/[\s\-_]+/g, '');
  const q = normalize(query);
  const base = canAccess ? NAV_ITEMS.filter(canAccess) : NAV_ITEMS;
  if (!q) return base;
  return base.filter((item) => {
    const hay = [item.title, item.group, item.path, ...(item.keywords || [])]
      .filter(Boolean)
      .join(' ');
    return normalize(hay).includes(q);
  });
}
