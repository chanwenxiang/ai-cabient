<template>
  <view class="page-root">
    <app-nav-bar title="消息中心" home-url="/pages/home/home" />
    <OfflineBar />
    <app-underline-tabs
      layout="scroll"
      :items="filterTabs"
      :value="filter"
      @change="onFilterChange"
    />
    <view class="page-body">
      <list-skeleton v-if="loading && !list.length" :rows="4" label="消息" />
      <error-state
        v-else-if="loadError && !list.length"
        :title="loadError"
        hint="请检查网络后重试"
        @retry="load"
      />
      <empty-state
        v-else-if="!visibleList.length"
        icon="/static/menu/notice.png"
        :title="emptyTitle"
        hint="补货、结算到账会出现在这里。争议和库存请去「待办」。"
      >
        <!-- 筛选档位为空不等于没消息（且档位会被记忆）：给一键回全部，避免误判空列表 -->
        <app-button v-if="filter !== 'all'" label="查看全部消息" @click="onFilterChange('all')" />
      </empty-state>
      <view v-else class="msg-days">
        <!-- 按日聚合（MA-511 ③）：每天一张卡，日期在卡头；同一天指向同一业务对象的同名通知并成一行（正文逐条保留） -->
        <view v-for="g in dayGroupsView" :key="g.dayKey || 'unknown'" class="msg-day">
          <view v-if="g.dayLabel" class="msg-day-head">
            <text class="msg-day-label">{{ g.dayLabel }}</text>
            <text class="msg-day-count">{{ g.rows.length }} 条</text>
          </view>
          <view
            v-for="row in g.rows"
            :key="row.key"
            role="button"
            class="msg-row"
            :class="{ unread: row.unread }"
            hover-class="msg-row-hover"
            @click="onOpenRow(row)"
          >
            <view class="msg-head">
              <view class="msg-title-row">
                <view v-if="row.unread" class="wx-dot" />
                <text v-if="bizTypeLabel(row.lead.bizType)" class="biz-tag">{{
                  bizTypeLabel(row.lead.bizType)
                }}</text>
                <text class="msg-title">{{ sanitizeNotifyTitle(row.lead.title) }}</text>
                <text v-if="row.items.length > 1" class="msg-count">{{ row.items.length }} 条</text>
              </view>
              <text class="msg-time">{{ formatTime(row.lead.createdAt) }}</text>
            </view>
            <!--
              日结（DAILY_INCOME）正文是固定长句「…销售额 0.00 元、0 笔订单、客单价 0.00 元；费用 0.00 元，净入账 0.00 元。」，
              聚合行会铺出 2~4 行近似文字（2026-12-14 用户反馈「太挤」）⇒ 收成一行短摘要。
              抽不到（老通知没有「净入账」段、或被改写过的正文）时退回下面的逐条正文，不改后端文案。
            -->
            <view v-if="row.dailyText" class="msg-daily">
              <text class="msg-daily-item">{{ row.dailyText }}</text>
            </view>
            <template v-else>
              <view v-for="(body, i) in visibleBodies(row)" :key="i" class="msg-body">{{
                body
              }}</view>
              <view v-if="hiddenBodyCount(row) > 0" class="msg-more"
                >另有 {{ hiddenBodyCount(row) }} 条内容不同的通知</view
              >
              <!-- 日结的 bizId 就是日期键（2026-12-13），与卡头日期重复，故日结行不展示「关联单号」 -->
              <view v-if="row.lead.bizId" class="msg-biz"
                >关联单号：{{ displayBizNo(row.lead.bizId) }}</view
              >
            </template>
          </view>
        </view>
        <text v-if="listTruncated" class="list-cap"
          >仅显示最近 100 条，更早的消息请到对应单据页查看</text
        >
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import OfflineBar from '@/components/OfflineBar.vue';
import { readFilterMemory, writeFilterMemory } from '@/utils/filter-memory';
import { setMessagesTabBadge } from '@/utils/todo-badge';
import { writeAlertsClearHandoff } from '@/utils/alerts-kpi-handoff';
import { deviceNotificationTarget } from '@/utils/notification-nav';
import { showError, showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { merchantApi, hasPerm } from '@/utils/merchant-api';
import { useMerchantMe, isMerchantMeFromServer } from '@/composables/useMerchantMe';
import type { OpenApiNotificationDto } from '@aicabinet/shared-types';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import {
  displayBizNo,
  rewriteBizNosInText,
  sanitizeNotifyTitle,
  shanghaiParts
} from '@aicabinet/shared-uni/format';
import {
  buildMessageDayGroups,
  dedupeNotifications,
  markableMessageItems,
  type MessageRow
} from '@/utils/message-groups';

const { me, refresh: refreshMe } = useMerchantMe();

const loading = ref(false);
const loadError = ref('');
const list = ref<OpenApiNotificationDto[]>([]);
// MA-581：筛选值的唯一真源是 filters——类型由它派生，结构上不可能再出现「类型里有、tab 上没有」
// 的死筛选值（2026-12-09 下线「争议」tab 后遗留的 DISPUTE 就是这种形态）。
// 🔴 DISPUTE 通知本身仍在：「全部」里的行靠 bizTypeLabel 标「争议」、点击走
// NOTIFICATION_NAVIGATORS 跳争议页、且被「其他」的排除表挡住——那三处是活代码，勿一并删。
const filters = [
  { key: 'all', label: '全部' },
  { key: 'unread', label: '未读' },
  { key: 'REPLENISHMENT', label: '补货' },
  // 2026-12-09：去掉「争议」tab——争议的**处理入口**在「待办」（审核 KPI），
  // 消息中心只做通知流水，争议通知在「全部」里仍可见，避免两个争议入口。
  { key: 'ORDER', label: '订单' },
  { key: 'SETTLEMENT', label: '结算' },
  { key: 'WALLET', label: '钱包' },
  { key: 'OTHER', label: '其他' }
] as const;
type MsgFilter = (typeof filters)[number]['key'];
// 筛选记忆（2026-12-24 推广 filter-memory）：深链参数（applyEntryQuery）优先级高于记忆
const MESSAGES_FILTER_KEY = 'merchant_messages_filter';
const savedMsgFilter = readFilterMemory<{ filter: string }>(MESSAGES_FILTER_KEY).filter;
const filter = ref<MsgFilter>(
  filters.some((f) => f.key === savedMsgFilter) ? (savedMsgFilter as MsgFilter) : 'all'
);
watch(filter, () => {
  writeFilterMemory(MESSAGES_FILTER_KEY, { filter: filter.value });
});

function matchBizFilter(m: OpenApiNotificationDto, key: MsgFilter) {
  const t = String(m.bizType || '').toUpperCase();
  if (key === 'REPLENISHMENT') return t === 'REPLENISHMENT';
  if (key === 'ORDER') return t === 'ORDER';
  if (key === 'SETTLEMENT') return t === 'SETTLEMENT' || t === 'SPLIT' || t === 'DAILY_INCOME';
  if (key === 'WALLET') return t === 'WALLET' || t === 'WITHDRAW' || t === 'FEE_REMINDER';
  if (key === 'OTHER') {
    return ![
      'REPLENISHMENT',
      'DISPUTE',
      'ORDER',
      'SETTLEMENT',
      'SPLIT',
      'DAILY_INCOME',
      'WALLET',
      'WITHDRAW',
      'FEE_REMINDER'
    ].includes(t);
  }
  return true;
}

const visibleList = computed(() => {
  if (filter.value === 'all') return list.value;
  if (filter.value === 'unread') return list.value.filter((m) => !m.read);
  return list.value.filter((m) => matchBizFilter(m, filter.value));
});

// 按日聚合只重排展示：已读与跳转仍落在每一条消息上（见 utils/message-groups）
const dayGroups = computed(() =>
  buildMessageDayGroups(visibleList.value, {
    bodyOf: (m) => rewriteBizNosInText(m.body)
  })
);

type DailyFigures = { sales: string; orders: string; net: string };

/**
 * 日结通知（DAILY_INCOME）的正文是后端固定模板，但**同一天可能有两版**：
 *   ①「2026年12月13日 销售额 0.00 元、0 笔订单、客单价 0.00 元」
 *   ② 上面那句 + 「；费用 0.00 元，净入账 0.00 元。」
 * ⇒ 只要抽到「销售额」就按日结处理，订单/净入账缺哪项就少显示哪项（不要因为缺一段就整行退回长文）。
 */
function parseDaily(m: OpenApiNotificationDto): DailyFigures | null {
  if (String(m.bizType || '').toUpperCase() !== 'DAILY_INCOME') return null;
  const text = String(m.body || '');
  const sales = /销售额\s*(-?[\d.,]+)\s*元/.exec(text)?.[1];
  if (!sales) return null;
  return {
    sales: `¥${sales}`,
    orders: /(\d+)\s*笔订单/.exec(text)?.[1] ?? '',
    net: (() => {
      const n = /净入账\s*(-?[\d.,]+)\s*元/.exec(text)?.[1];
      return n ? `¥${n}` : '';
    })()
  };
}

/** 聚合行里挑信息最全的一条（优先带净入账的那版），拼成一行短摘要 */
function dailyTextOf(row: MessageRow): string | null {
  const parsed = row.items.map(parseDaily).filter((x): x is DailyFigures => !!x);
  if (!parsed.length) return null;
  const best = parsed.find((p) => p.net) || parsed[0];
  const parts = [`销售额 ${best.sales}`];
  if (best.orders) parts.push(`${best.orders} 单`);
  if (best.net) parts.push(`净入账 ${best.net}`);
  return parts.join(' · ');
}

type RowView = MessageRow & { dailyText: string | null };
type DayGroupView = { dayKey: string; dayLabel: string; rows: RowView[] };

/** 展示用：在聚合结果上挂日结摘要（不改 utils/message-groups 的纯聚合职责） */
const dayGroupsView = computed<DayGroupView[]>(() =>
  dayGroups.value.map((g) => ({
    dayKey: g.dayKey,
    dayLabel: g.dayLabel,
    rows: g.rows.map((r) => ({ ...r, dailyText: dailyTextOf(r) }))
  }))
);

const listUnreadCount = computed(() => list.value.filter((m) => !m.read).length);
/**
 * 服务端未读总数：列表只拉最近 100 条，纯按列表计数在未读超 100 时少报，
 * 且与「我的」页角标（服务端计数）对不上。null=尚未拉到/拉取失败，回退列表计数。
 */
const serverUnreadCount = ref<number | null>(null);
const unreadCount = computed(() => serverUnreadCount.value ?? listUnreadCount.value);
// 未读同步到「我的」Tab 角标（消息入口所在 Tab），读完自动清角标。
// 注意 watch 只在变化时触发：load 成功后须显式校准一次（见 load），
// 否则未读为 0 且与初始值相同时，上一会话残留角标永远清不掉。
watch(unreadCount, (n) => setMessagesTabBadge(n));

// 2026-10-23 审计 L5：接口只有 limit 无游标分页，满页=可能有更早消息被截，
// 显式提示防「列表没有=没收到」误判（与销售报表 Top 截断提示同口径）。
const rawListCount = ref(0);
const listTruncated = computed(() => rawListCount.value >= 100);
const unreadBadge = computed(() => (unreadCount.value > 99 ? '99+' : String(unreadCount.value)));
const filterTabs = computed(() =>
  filters.map((f) => ({
    key: f.key,
    label: f.label,
    badge: f.key === 'unread' && unreadCount.value > 0 ? unreadBadge.value : undefined,
    // 未读是真告警：保留红底；其余页签计数走中性色（2026-12-14）
    badgeTone: (f.key === 'unread' ? 'alert' : 'normal') as 'alert' | 'normal'
  }))
);

function onFilterChange(key: string) {
  filter.value = key as MsgFilter;
}

const emptyTitle = computed(() => {
  if (filter.value === 'unread') return '暂无未读消息';
  if (filter.value === 'all') return '暂无消息';
  return `暂无${filters.find((f) => f.key === filter.value)?.label || ''}消息`;
});

function applyEntryQuery(opts?: Record<string, string | undefined>) {
  const raw = String(opts?.filter || opts?.bizType || opts?.type || '')
    .trim()
    .toUpperCase();
  if (!raw) return;
  // all/unread 是小写键：转大写后直接比对永远命中不了，深链会停在记忆档位藏消息
  if (raw === 'ALL') {
    filter.value = 'all';
    return;
  }
  if (raw === 'UNREAD') {
    filter.value = 'unread';
    return;
  }
  if (raw === 'SPLIT' || raw === 'DAILY_INCOME') {
    filter.value = 'SETTLEMENT';
    return;
  }
  if (raw === 'WITHDRAW' || raw === 'FEE_REMINDER') {
    filter.value = 'WALLET';
    return;
  }
  // DISPUTE 无独立档位且被「其他」排除表挡住 ⇒ 回「全部」才能看到争议通知
  if (raw === 'DISPUTE') {
    filter.value = 'all';
    return;
  }
  if (
    raw === 'DEVICE' ||
    raw === 'ALERT' ||
    raw === 'ANNOUNCEMENT' ||
    raw === 'FEEDBACK' ||
    raw === 'OPS_MANUAL'
  ) {
    filter.value = 'OTHER';
    return;
  }
  const hit = filters.find((f) => f.key === raw);
  if (hit) filter.value = hit.key;
}

// R11-M-N8：load 代际守卫——onShow/下拉并发时旧响应晚到会整体覆盖 list，把用户
// 刚点的「已读」（markNotificationReadIfNeeded 本地置位）回滚成未读。声明必须
// 先于 onLoad/onShow 注册（H5 端回调可同步触发，同 R10-1 TDZ 家族）。
let listSeq = 0;

onLoad((opts) => {
  applyEntryQuery(opts as Record<string, string | undefined>);
});

onShow(load);

// 2026-11-10：pages.json 对该页开了 enablePullDownRefresh，此前没有对应处理函数，
// 下拉只会一直转圈不收回（与柜机盘点页修的是同族缺陷）。stop 放 finally 保证异常也收起。
onPullDownRefresh(async () => {
  try {
    await load();
  } finally {
    uni.stopPullDownRefresh();
  }
});

async function load() {
  const seq = ++listSeq;
  if (!list.value.length) loading.value = true;
  loadError.value = '';
  try {
    // 未读总数与列表并行拉；计数失败只回退列表计数，不拖垮列表本身
    const [rows, unread] = await Promise.all([
      merchantApi.notifications(100),
      merchantApi.notificationUnreadCount().catch(() => null)
    ]);
    if (seq !== listSeq) return;
    rawListCount.value = rows.length;
    list.value = dedupeNotifications(rows);
    // 计数接口单点失败时保留上次服务端总数，不得回退列表计数让角标假性下降
    // （未读超 100 时列表计数必然少报）；从未拉到过才回退列表计数。
    if (unread && Number.isFinite(Number(unread.count))) {
      serverUnreadCount.value = Math.max(0, Number(unread.count));
    }
    // 显式校准角标（含未读为 0 清残留，watch 变化触发覆盖不到这一情形）
    setMessagesTabBadge(unreadCount.value);
  } catch (e) {
    if (seq !== listSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    // 空列表时 error-state 已展示全文+重试，再弹 modal 是重复打扰；
    // 已有列表的刷新失败才需要 toast/modal 告知（MA-580 长文案走 showLongError）。
    if (list.value.length) showLongError(e, '加载失败');
  } finally {
    if (seq === listSeq) loading.value = false;
  }
}

function bizTypeLabel(type?: string) {
  const t = String(type || '').toUpperCase();
  if (t === 'REPLENISHMENT') return '补货';
  if (t === 'DISPUTE') return '争议';
  if (t === 'ORDER') return '订单';
  if (t === 'SETTLEMENT' || t === 'SPLIT') return '结算';
  if (t === 'DAILY_INCOME') return '日结收入';
  if (t === 'FEE_REMINDER') return '欠费提醒';
  if (t === 'WALLET' || t === 'WITHDRAW') return '钱包';
  if (t === 'DEVICE' || t === 'ALERT') return '告警';
  if (t === 'ANNOUNCEMENT') return '公告';
  if (t === 'FEEDBACK') return '反馈';
  if (t === 'OPS_MANUAL') return '平台消息';
  return '';
}

/** @returns 本次是否新标记成功（供服务端未读总数同步扣减） */
async function markNotificationReadIfNeeded(m: OpenApiNotificationDto): Promise<boolean> {
  // id 缺失时无法标记已读（生成类型可选），直接跳过，避免打到 /notifications/undefined/read
  if (m.read || m.id == null) return false;
  try {
    await merchantApi.markNotificationRead(m.id);
    m.read = true;
    return true;
  } catch {
    /* 忽略已读失败：保持未读 */
    return false;
  }
}

function navigateReplenishment(id: string) {
  uni.navigateTo({
    url: id
      ? `/pages/replenishment/replenishment?taskId=${encodeURIComponent(id)}`
      : '/pages/replenishment/replenishment'
  });
}

function navigateDispute(id: string) {
  uni.navigateTo({
    url: id
      ? `/pages/disputes/disputes?ticketId=${encodeURIComponent(id)}`
      : '/pages/disputes/disputes'
  });
}

function navigateOrder(id: string) {
  uni.navigateTo({
    url: id
      ? `/pages/order-detail/order-detail?orderId=${encodeURIComponent(id)}`
      : '/pages/orders/orders'
  });
}

function navigateSettlement(id: string) {
  // 不预设 status=FAILED：结算通知也可能是到账成功，带失败筛选会把目标行藏空；
  // 按 orderId 定位即可，状态以分账页实际数据为准。
  uni.navigateTo({
    url: id
      ? `/pages/splits/splits?orderId=${encodeURIComponent(id)}`
      : '/pages/settlements/settlements'
  });
}

/** 钱包跳转前置判据：无权限/不可知时返回 false，调用方不得先标已读再让用户吃闭门羹。 */
async function ensureWalletAccess(): Promise<boolean> {
  // 「无权限=看不见」：无 wallet:view 时入口不渲染，此守卫兜底消息深链直跳。
  // R11-M-N9（B-新3 点击时点收口）：me 尚未从服务端拉到（消息深链冷启动直跳）
  // 不可把「不可知」报成「无权限」——先重试拉一次 me，仍不可知按弱网提示。
  if (!isMerchantMeFromServer()) {
    try {
      await refreshMe();
    } catch {
      /* 保持现有 me，下方判据分流 */
    }
    if (!isMerchantMeFromServer()) {
      showError('网络异常，暂时无法确认权限，请重试');
      return false;
    }
  }
  if (!hasPerm(me.value, 'merchant:wallet:view')) {
    showError('当前账号无钱包查看权限');
    return false;
  }
  return true;
}

async function navigateWallet(id: string) {
  // 中危 52：带定位键进钱包，命中提现行高亮、未命中明示，不丢键打开全部
  const query = id ? `?requestNo=${encodeURIComponent(id)}` : '';
  if (await ensureWalletAccess()) uni.navigateTo({ url: `/pages/wallet/wallet${query}` });
}

/**
 * 日结收入（MerchantDailyIncomeNotifyScheduler）→ 账单页「按日明细」并定位到该日。
 * bizId 就是日结日期键，实测有两种形态：`2026-12-13`（当前）与 `20261213`（历史）⇒ 两种都认。
 * 改前指向钱包：钱包只有余额流水，看不到通知里的销售额/订单/客单价/净入账，
 * 用户 2026-12-14 报「点经营日报跳到钱包，显示不对」。
 */
function navigateDailyIncome(id: string) {
  const raw = String(id || '').trim();
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(raw) || /^(\d{4})(\d{2})(\d{2})$/.exec(raw);
  const query = m ? `?month=${m[1]}-${m[2]}&day=${m[1]}-${m[2]}-${m[3]}` : '';
  uni.navigateTo({ url: `/pages/bills/bills${query}` });
}

function navigateDevice(type: string, id: string) {
  // DEVICE/ALERT：bizId 即 deviceId（语义核实见 utils/notification-nav），
  // 直达柜机详情当前记录；无 bizId 的存量通知无定位键，清筛选进待办，
  // 不拿空键冒充定位。bizId 非可访问柜机时详情页明示错误。
  const target = deviceNotificationTarget(type, id);
  if (target.kind === 'device-detail') {
    uni.navigateTo({ url: target.url });
    return;
  }
  writeAlertsClearHandoff();
  uni.switchTab({ url: '/pages/alerts/alerts' });
}

function navigateFeedback(id: string) {
  // 中危 52：带 feedbackId 定位到该条反馈，未命中明示，不打开全部冒充定位
  const query = id ? `?feedbackId=${encodeURIComponent(id)}` : '';
  uni.navigateTo({ url: `/pages/feedback/feedback${query}` });
}

function navigateAnnouncement(id: string) {
  uni.navigateTo({
    url: id
      ? `/pages/announcements/detail?id=${encodeURIComponent(id)}`
      : '/pages/announcements/announcements'
  });
}

const NOTIFICATION_NAVIGATORS: Record<string, (id: string) => void> = {
  REPLENISHMENT: navigateReplenishment,
  DISPUTE: navigateDispute,
  ORDER: navigateOrder,
  SETTLEMENT: navigateSettlement,
  SPLIT: navigateSettlement,
  // 2026-10-20：日结收入/欠费催缴（MerchantDailyIncomeNotifyScheduler）接入消息中心。
  // 2026-12-14 修正：日结改跳「账单 → 按日明细」并定位当日（钱包只有余额流水，看不到日报字段）；
  // 欠费催缴（FEE_REMINDER）仍去钱包——那里才是补缴入口。
  DAILY_INCOME: navigateDailyIncome,
  FEE_REMINDER: navigateWallet,
  WALLET: navigateWallet,
  WITHDRAW: navigateWallet,
  DEVICE: (id: string) => navigateDevice('DEVICE', id),
  ALERT: (id: string) => navigateDevice('ALERT', id),
  ANNOUNCEMENT: navigateAnnouncement,
  FEEDBACK: navigateFeedback
};

function navigateForNotification(type: string, id: string) {
  NOTIFICATION_NAVIGATORS[type]?.(id);
}

let openingRow = false;
async function onOpenRow(row: RowView) {
  // 连点防重：标已读是 await，期间二次点击会重复标已读并重复 navigateTo 叠页
  if (openingRow) return;
  const lead = row.items[0];
  if (!lead) return;
  openingRow = true;
  try {
    const type = String(lead.bizType || '').toUpperCase();
    // 钱包类先判权限：无权限/不可知时保留未读，不得标已读后只弹一句无权限
    if (['FEE_REMINDER', 'WALLET', 'WITHDRAW'].includes(type)) {
      if (!(await ensureWalletAccess())) return;
    }
    // 中危 52：只标正文真正展示出来的条目；折叠的「另有 N 条」没看过，
    // 一并标已读是误标。日结行只展示一行摘要，按 1 条正文计。跳转按最新一条。
    const visibleCount = row.dailyText ? 1 : visibleBodies(row).length;
    const marked = await Promise.all(
      markableMessageItems(row, visibleCount).map((m) => markNotificationReadIfNeeded(m))
    );
    const markedCount = marked.filter(Boolean).length;
    if (markedCount > 0 && serverUnreadCount.value != null) {
      serverUnreadCount.value = Math.max(0, serverUnreadCount.value - markedCount);
    }
    if (!NOTIFICATION_NAVIGATORS[type]) {
      // 未知类型没有跳转目标：弹全文详情，不得点开无反应却已标已读（正文被截断时无处看全）
      uni.showModal({
        title: sanitizeNotifyTitle(lead.title) || '消息详情',
        content: row.bodies.join('\n') || '暂无详情',
        showCancel: false,
        confirmText: '知道了'
      });
      return;
    }
    // bizId 传原始值：各 navigator 内部已 encodeURIComponent，这里再编会双重编码
    navigateForNotification(type, lead.bizId ? String(lead.bizId) : '');
  } finally {
    openingRow = false;
  }
}

/**
 * 列表行只给正文留两行：聚合行最多展示 2 条互不相同的正文（各截 2 行），
 * 其余折成「另有 N 条内容不同的通知」——原文案在聚合行里逐条铺开时，
 * 一条日结通知就能占掉半个屏幕，把「今天有哪些事」挤成一段小字墙。
 */
const MAX_VISIBLE_BODIES = 2;

function visibleBodies(row: MessageRow) {
  return row.bodies.slice(0, MAX_VISIBLE_BODIES);
}

function hiddenBodyCount(row: MessageRow) {
  return Math.max(0, row.bodies.length - MAX_VISIBLE_BODIES) + row.hiddenBodies;
}

function formatTime(t?: string) {
  // 日期已由卡头的「今天 / 昨天 / M月D日」给出，行内只留时分，避免与卡头重复占位
  const p = shanghaiParts(t);
  return p ? `${p.hour}:${p.minute}` : '暂无';
}
</script>

<style scoped>
.page-root {
  min-height: 100%;
  padding: 0;
  background: var(--page-bg);
  box-sizing: border-box;
}
.list-cap {
  display: block;
  text-align: center;
  padding: 20rpx var(--gap-md) var(--gap-xs);
  color: var(--text-subtle);
  font-size: var(--font-size-caption);
}
.page-body {
  padding: var(--gap-sm) var(--page-gutter) calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
/*
 * 按日聚合（MA-511 ③）：每天一张卡（圆角/阴影/间距走全端卡片度量），卡头给日期，
 * 行间用发丝线分隔。改前是「通栏白底 + 灰色日期条 + 通栏行」，与全端卡片语言不一致，
 * 且一条日结通知的正文能占掉半屏。
 */
.msg-day {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  box-shadow: var(--shadow-card);
  margin-bottom: var(--gap-sm);
  overflow: hidden;
}
.msg-day-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: var(--gap-sm) var(--gap-lg) 0;
}
.msg-day-label {
  font-size: var(--font-size-caption);
  font-weight: 600;
  color: var(--text-primary);
}
.msg-day-count {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
.msg-row {
  width: 100%;
  min-height: 88rpx;
  padding: var(--gap-sm) var(--gap-lg) var(--gap-md);
  box-sizing: border-box;
}
.msg-row + .msg-row {
  border-top: 1rpx solid var(--color-border-subtle);
}
.msg-row-hover {
  background: var(--page-bg);
}
.msg-count {
  flex-shrink: 0;
  padding: 0 10rpx;
  border-radius: var(--radius-tag);
  background: var(--color-border-subtle);
  color: var(--text-muted);
  font-size: var(--font-size-xs);
}
.msg-more {
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.msg-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: var(--gap-sm);
}
.msg-title-row {
  display: flex;
  align-items: center;
  gap: 10rpx;
  min-width: 0;
  flex: 1;
}
.biz-tag {
  flex-shrink: 0;
  font-size: var(--font-size-xs);
  color: var(--brand);
  background: var(--brand-soft);
  padding: 2rpx 10rpx;
  border-radius: var(--radius-tag);
}
.msg-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.msg-time {
  flex-shrink: 0;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
/* 正文最多两行：超长业务文案（日结日报等）截断，点开行即跳到对应单据看全文 */
.msg-body {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.5;
}
.msg-biz {
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
/* 日结摘要：一行短字段，替代原来 2~4 行的近似长句 */
.msg-daily {
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.5;
}
.msg-daily-item {
  font-variant-numeric: tabular-nums;
}
</style>
