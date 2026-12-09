import type { Component } from 'vue';
import {
  Bell,
  Box,
  Coin,
  Collection,
  Cpu,
  DataAnalysis,
  DataBoard,
  Document,
  Goods,
  House,
  Key,
  Location,
  Lock,
  Medal,
  Menu,
  Monitor,
  Money,
  Notebook,
  Odometer,
  OfficeBuilding,
  Picture,
  Promotion,
  Setting,
  Timer,
  Tools,
  TrendCharts,
  User,
  UserFilled,
  View,
  Wallet,
  Warning
} from '@element-plus/icons-vue';
import { NAV_ITEMS, type NavItem } from '@/config/menu';

/** 侧栏树节点：目录(dir) 或叶子菜单(leaf) */
export interface SidebarNode {
  key: string;
  label: string;
  icon: Component;
  path?: string;
  children?: SidebarNode[];
}

const PATH_ICONS: Record<string, Component> = {
  // 2026-12-09 CB-085：补齐 10 个回退成文档图标的菜单（按语义选，均已在 import 内）
  '/jiangyi-products': Box,
  '/warehouse/monthly-close-sheets': Document,
  '/warehouse/reconciliation': Coin,
  '/settlement-bill-adjustments': Document,
  '/platform-fund': Coin,
  '/device-rental': Money,
  '/line-routes': Promotion,
  '/machine-payee-bills': Coin,
  '/settlement-payees': Wallet,
  '/print': Tools,
  '/dashboard': Odometer,
  '/big-screen': DataBoard,
  '/analytics': DataAnalysis,
  '/footfall': Location,
  '/reports': DataBoard,
  '/finance': Money,
  '/sales-reports': DataBoard,
  '/stock-health': Box,
  '/user-analysis': User,
  '/fund-bills': Coin,
  '/devices': Monitor,
  '/device-map': Location,
  '/device-kpi': DataBoard,
  '/repair-tickets': Tools,
  '/device-ops': Tools,
  '/sessions': Key,
  '/orders': Document,
  '/skus': Goods,
  '/sku-review': TrendCharts,
  '/sku-vision': View,
  '/vision-mappings': View,
  '/ota': Cpu,
  '/sla': Timer,
  '/disputes': Warning,
  '/exceptions': Warning,
  '/replenishment': Box,
  '/merchants': OfficeBuilding,
  '/merchant-onboarding': Wallet,
  '/line-managers': UserFilled,
  '/merchant-fee-ledgers': Document,
  '/merchant-withdraw': Wallet,
  '/reconciliation': Coin,
  '/consistency': Document,
  '/warehouse/master': House,
  '/warehouse/procurement': Goods,
  // 待索赔台账：赔付金额台账 ⇒ Money；未登记会回退 Document，与仓储组（House/Goods/…）观感不一致
  '/warehouse/claims': Money,
  '/warehouse/expiry-alerts': Warning,
  '/warehouse/stock': Collection,
  '/warehouse/fulfillment': Location,
  '/recharges': Wallet,
  '/balance-refunds': Wallet,
  '/invoices': Document,
  '/users': User,
  '/phone-verify': UserFilled,
  '/risk': Lock,
  '/operators': User,
  '/roles': UserFilled,
  '/departments': UserFilled,
  '/approvals': Document,
  '/menus': Menu,
  '/dicts': Collection,
  '/system-configs': Tools,
  '/alert-rules': Warning,
  '/scheduled-tasks': Timer,
  '/promotions': DataAnalysis,
  '/coupons': Goods,
  '/ad-assets': Picture,
  '/ad-campaigns': Promotion,
  '/points-redeem': Coin,
  '/member-levels': Medal,
  '/marketing-roi': DataAnalysis,
  '/replenishment-staff': User,
  '/notifications': Bell,
  '/feedback': Warning,
  '/announcements': Document,
  '/audit': Notebook,
  '/org-sites': OfficeBuilding,
  '/devops': Setting,
  '/observability': Notebook,
  '/profile': UserFilled
};

const GROUP_META: { key: string; label: string; icon: Component }[] = [
  { key: 'overview', label: '概览', icon: DataBoard },
  { key: 'trade', label: '交易履约', icon: Document },
  { key: 'device', label: '设备商品', icon: Monitor },
  // 2026-12-09：合并「仓储+履约仓储」→「仓储履约」；拆「财务商户」→「财务结算/商户管理」
  { key: 'warehouse', label: '仓储履约', icon: House },
  { key: 'finance', label: '财务结算', icon: Coin },
  { key: 'merchant', label: '商户管理', icon: OfficeBuilding },
  { key: 'growth', label: '增长风控', icon: Lock },
  { key: 'sys', label: '系统', icon: Setting },
  /** 未登记分组兜底：有权限的菜单仍可见，避免侧栏静默丢失 */
  { key: 'other', label: '其他', icon: Menu }
];

const GROUP_KEY: Record<string, string> = {
  概览: 'overview',
  交易履约: 'trade',
  设备商品: 'device',
  仓储履约: 'warehouse',
  // 旧分组兼容（历史书签/缓存指向旧组名）
  仓储: 'warehouse',
  履约仓储: 'warehouse',
  财务结算: 'finance',
  商户管理: 'merchant',
  财务商户: 'finance',
  增长风控: 'growth',
  系统: 'sys',
  其他: 'other',
  // 旧分组兼容（书签/缓存）
  业务: 'trade',
  运营: 'finance'
};

function resolveGroupKey(group: string | undefined | null): string {
  const raw = String(group || '').trim();
  if (!raw) return 'other';
  const mapped = GROUP_KEY[raw];
  if (mapped) return mapped;
  if (typeof console !== 'undefined' && console.warn && import.meta.env.DEV) {
    console.warn(`[侧栏] 未知菜单分组「${raw}」，已归入「其他」`);
  }
  return 'other';
}

function toLeaf(item: NavItem): SidebarNode {
  return {
    key: item.path,
    label: item.title,
    path: item.path,
    icon: PATH_ICONS[item.path] ?? Document
  };
}

/** 按权限过滤后的树型侧栏（一级分类 → 叶子，与菜单管理一致） */
export function buildSidebarTree(canAccess: (item: NavItem) => boolean): SidebarNode[] {
  const accessible = NAV_ITEMS.filter((item) => {
    if (item.path === '/profile') return false;
    return canAccess(item);
  });

  return GROUP_META.flatMap((group): SidebarNode[] => {
    const groupItems = accessible.filter((item) => resolveGroupKey(item.group) === group.key);
    if (!groupItems.length) return [];
    return [
      {
        key: group.key,
        label: group.label,
        icon: group.icon,
        children: groupItems.map(toLeaf)
      }
    ];
  });
}

/** 返回当前路径需要展开的全部祖先 key */
export function sidebarOpenKeysForPath(path: string): string[] {
  const normalized = path.startsWith('/devices/') ? '/devices' : path;
  const item = NAV_ITEMS.find((entry) => entry.path === normalized);
  if (!item) return [];
  return [resolveGroupKey(item.group)];
}
