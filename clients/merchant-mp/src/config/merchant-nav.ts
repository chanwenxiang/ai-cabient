/** 商户小程序固定导航（主流：前端写死 + 权限/功能包裁剪，不读运营菜单树） */
export type MerchantPack = 'field' | 'biz' | 'team';

export interface MerchantNavItem {
  key: string;
  title: string;
  desc?: string;
  /** tab 页或分包路径 */
  url: string;
  tab?: boolean;
  perm: string | string[];
  pack: MerchantPack;
  icon?: string;
}

export const MERCHANT_FIELD_NAV: MerchantNavItem[] = [
  {
    key: 'replenishment',
    title: '补货任务',
    desc: '扫码到柜 · 签到 · 核对上架',
    url: '/pages/replenishment/replenishment',
    perm: 'merchant:replenishment:view',
    pack: 'field',
    icon: 'replenish'
  },
  {
    key: 'devices',
    title: '柜机管理',
    desc: '在线状态 · 商品库存',
    url: '/pages/devices/devices',
    tab: true,
    perm: 'merchant:devices:list',
    pack: 'field',
    icon: 'cabinet'
  },
  {
    key: 'alerts',
    title: '待办事项',
    desc: '缺货 · 临期 · 离线 · 争议',
    url: '/pages/alerts/alerts',
    tab: true,
    perm: 'merchant:alerts:view',
    pack: 'field',
    icon: 'pending'
  }
];

export const MERCHANT_BIZ_NAV: MerchantNavItem[] = [
  {
    key: 'ops-config',
    title: '补货配置',
    desc: '拍照 · 补货单',
    url: '/pages/ops-config/ops-config',
    perm: 'merchant:replenishment:view',
    pack: 'field',
    icon: 'replenish'
  },
  {
    key: 'messages',
    title: '消息中心',
    desc: '补货任务 · 结算到账 · 系统通知',
    url: '/pages/messages/messages',
    perm: 'merchant:portal:access',
    pack: 'biz',
    icon: 'notice'
  },
  {
    key: 'pricing',
    title: '点位定价',
    desc: '按柜机调整 SKU 售价',
    url: '/pages/pricing/pricing',
    perm: 'merchant:pricing:view',
    pack: 'biz',
    icon: 'pricing'
  },
  {
    key: 'settlements',
    title: '结算对账',
    desc: '日结与对账单导出',
    url: '/pages/settlements/settlements',
    perm: 'merchant:settlements:view',
    pack: 'biz',
    icon: 'settlements'
  },
  {
    key: 'bills',
    title: '账单',
    desc: '月度销售报表·按日明细',
    url: '/pages/bills/bills',
    perm: 'merchant:settlements:view',
    pack: 'biz',
    icon: 'settlements'
  },
  {
    key: 'wallet',
    title: '商户钱包',
    desc: '可提现余额与自主提现',
    url: '/pages/wallet/wallet',
    perm: 'merchant:wallet:view',
    pack: 'biz',
    icon: 'wallet'
  },
  {
    key: 'splits',
    title: '分账明细',
    desc: '分账状态与失败原因',
    url: '/pages/splits/splits',
    perm: 'merchant:splits:list',
    pack: 'biz',
    icon: 'splits'
  },
  {
    key: 'line-wallet',
    title: '线长钱包',
    desc: '线长余额与自主提现（非商户分账）',
    url: '/pages/line-wallet/line-wallet',
    perm: 'merchant:line-wallet:view',
    pack: 'biz',
    icon: 'line-wallet'
  },
  {
    key: 'orders',
    title: '柜机订单',
    desc: '本商户柜机成交与争议单',
    url: '/pages/orders/orders',
    perm: 'merchant:orders:list',
    pack: 'biz',
    icon: 'orders'
  },
  {
    key: 'disputes',
    title: '争议处理',
    desc: '消费者账单申诉',
    url: '/pages/disputes/disputes',
    perm: 'merchant:disputes:list',
    pack: 'biz',
    icon: 'disputes'
  },
  {
    key: 'business',
    title: '经营分析',
    desc: '营收、毛利与商品表现',
    url: '/pages/business/business',
    // 页面主体为经营分析（analytics/*），入口权限与页面实际接口对齐，避免"能进但内容全 403"
    perm: 'merchant:analytics:view',
    pack: 'biz',
    icon: 'business'
  },
  {
    key: 'product-library',
    title: '商品库与铺货模板',
    desc: '商品库维护 · 模板铺货到多柜',
    url: '/pages/product-library/product-library',
    perm: 'merchant:product-library:view',
    pack: 'biz',
    icon: 'business'
  }
];

export const MERCHANT_DOCS_NAV: MerchantNavItem[] = [
  {
    key: 'tax',
    title: '税号',
    desc: '月结开票用的公司名称和税号',
    url: '/pages/tax/tax',
    perm: ['merchant:profile:edit', 'merchant:analytics:view'],
    pack: 'biz',
    icon: 'settlements'
  },
  {
    key: 'notify',
    title: '微信提醒',
    desc: '订阅柜机离线、缺货与订单推送',
    url: '/pages/notify/notify',
    perm: 'merchant:alerts:view',
    pack: 'field',
    icon: 'notice'
  }
];

/** 原工作台「更多功能」；搬到「我的」，权限条目仍以 MERCHANT_BIZ_NAV 为准 */
const MORE_FROM_BIZ_KEYS = ['pricing', 'settlements', 'disputes', 'business'] as const;

export const MERCHANT_MORE_NAV: MerchantNavItem[] = [
  {
    key: 'purchase',
    title: '采购入库',
    desc: '货进本人负责的分仓',
    url: '/pages/purchase/purchase',
    perm: 'merchant:replenishment:view',
    pack: 'field',
    icon: 'replenish'
  },
  {
    key: 'self-replenish',
    // 2026-12-09：与「批量备货」区分——本页是单柜临时补货
    title: '临时补货',
    desc: '缺啥补啥（单柜临时），直接生成补货任务并领货上柜',
    url: '/pages/self-replenish/self-replenish',
    perm: 'merchant:replenishment:view',
    pack: 'field',
    icon: 'replenish'
  },
  {
    key: 'repair-requests',
    title: '维修申请',
    desc: '柜机故障报修与进度',
    url: '/pages/repair-requests/repair-requests',
    perm: 'merchant:repair:view',
    pack: 'field',
    icon: 'cabinet'
  },
  {
    key: 'warehouse-stocktake',
    title: '仓库盘点',
    desc: '对本人负责的分仓盘点实盘，拍照留证，差异过账',
    url: '/pages/warehouse-stocktake/warehouse-stocktake',
    perm: 'merchant:replenishment:view',
    pack: 'field',
    icon: 'replenish'
  },
  ...MORE_FROM_BIZ_KEYS.map((key) => MERCHANT_BIZ_NAV.find((i) => i.key === key)).filter(
    (item): item is MerchantNavItem => Boolean(item)
  )
];

export const MERCHANT_MORE_NAV_KEYS = new Set(MERCHANT_MORE_NAV.map((i) => i.key));

/**
 * 重复入口收敛（2026-12-27）：以下入口只在工作台快捷格 / 底部 Tab 出现，
 * 「我的」不再重复列一份。条目本身（路由 + perm + pack）保留在 FIELD/BIZ
 * 配置里供工作台 canAccessNav 同源裁剪，删的只是「我的」的第二份入口。
 */
export const MERCHANT_WORKBENCH_NAV_KEYS = new Set([
  'replenishment',
  'devices',
  'alerts',
  'business',
  'orders',
  'wallet',
  'pricing'
]);

/** 「我的」经营工具合并清单：原「更多功能」+「经营工具」两组并一，剔除工作台/Tab 已有入口 */
export const MERCHANT_MINE_NAV: MerchantNavItem[] = [
  ...MERCHANT_MORE_NAV,
  ...MERCHANT_BIZ_NAV.filter((i) => !MERCHANT_MORE_NAV_KEYS.has(i.key))
].filter((i) => !MERCHANT_WORKBENCH_NAV_KEYS.has(i.key));

export const MERCHANT_TEAM_NAV: MerchantNavItem[] = [
  {
    key: 'team',
    title: '团队成员',
    desc: '查看与邀请商户账号',
    url: '/pages/team/team',
    perm: 'merchant:users:list',
    pack: 'team',
    icon: 'team'
  }
];
