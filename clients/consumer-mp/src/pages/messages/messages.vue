<template>
  <view class="page-root">
    <!--
      🔴 顶栏「全部已读」按钮已移除（2026-10-08 用户要求；此前口述为「去掉通知」，实指本按钮）。
      它挂在 nav-bar 的 #right 插槽上，紧贴标题右侧、真机视觉上像标题的一部分，
      且与列表内既有的单条已读操作并列时功能重叠。
      连带清理：markAllRead() 函数与 .nav-read-all 样式块。
      ⚠️ `consumer-api.ts` 的 markAllNotificationsRead 保留：它对应真实后端端点
         （ConsumerNotificationController /read-all），只是本页按 2026-10-08 决定不再调用——
         API client 层「有后端无调用方」不算死代码（2026-10-23 曾误删后恢复）。
      ⚠️ 保留 messages 页自身的未读筛选（app-underline-tabs）与订阅提醒入口 —— 那是消息中心的
      主体功能，不属于「通知按钮」。
      ⚠️ 2026-12-10 §22 P3：`unread` ref 已删（只写不读，角标由 `filterCountSuffix` 从 `list` 计算），
      连同 `notificationUnreadCount()` 请求一起去掉 —— 每次进页少一次无人消费的请求。
    -->
    <app-nav-bar title="消息中心" />
    <offline-pill />
    <app-underline-tabs layout="scroll" :items="msgTabItems" :value="filter" @change="onMsgTab" />
    <view class="page-body">
      <!-- #ifdef MP-WEIXIN -->
      <view v-if="showSubscribeBanner && !officialConfigured" class="subscribe-banner">
        <view class="subscribe-copy">
          <text class="subscribe-title">开启微信消息提醒</text>
          <text class="subscribe-sub">订单支付、充值到账、优惠券与积分提醒及时送达</text>
        </view>
        <app-button
          variant="primary"
          :block="false"
          :loading="subscribing"
          :label="subscribing ? '请求中…' : '去开启'"
          @click="onSubscribe"
        />
      </view>

      <!-- 已绑定默认折叠为一行，把首屏还给未读消息（2026-12-24 体验审查 M10） -->
      <view
        v-if="isMpWeixin && officialConfigured && officialBound && !officialExpanded"
        role="button"
        class="official-compact"
        @click="officialExpanded = true"
      >
        <text class="subscribe-title">服务号通知</text>
        <text class="official-status">已绑定 · 展开</text>
      </view>
      <view
        v-if="isMpWeixin && officialConfigured && (!officialBound || officialExpanded)"
        class="card official-card"
      >
        <!-- 2026-12-13 CB-103 布局批：改「标题行 + 全文说明 + 底部双按钮并排」
             （改前左文案 + 右竖排按钮，文案被挤成参差换行；与商家端微信提醒同构）。 -->
        <view class="official-head">
          <text class="subscribe-title">服务号通知</text>
          <text class="official-status">{{ officialBound ? '已绑定' : '未绑定' }}</text>
        </view>
        <text class="subscribe-sub"
          >订单、充值、退款与售后提醒统一发送到微信服务号，点击消息可回到消费者小程序。</text
        >
        <!--
          2026-12-17 按钮收敛：official-btn / official-btn--ghost 裸 button → app-button。
          · 默认 block=true：本区是 flex 行，两个 100% 宽按钮 flex-shrink 后等分 ⇒ 保留原 flex:1 1 0 等宽。
          · 解除绑定用 outline（白底青绿字+描边，最接近原 transparent+brand 描边）。
            注：解绑属不可逆操作，审计建议改 danger-outline（红）——属设计语义变更，本次先保留青绿，待你定。
        -->
        <view class="official-actions">
          <app-button
            variant="primary"
            :loading="officialBusy"
            :label="officialBusy ? '请求中…' : officialBound ? '重新绑定' : '去绑定'"
            @click="onOfficialBind"
          />
          <!-- 2026-12-09 CB-085：解绑入口（同商户端） -->
          <app-button
            v-if="officialBound"
            variant="outline"
            :disabled="officialBusy"
            label="解除绑定"
            @click="onOfficialUnbind"
          />
        </view>
      </view>
      <!-- #endif -->

      <view
        v-if="pendingCount != null && pendingCount > 0"
        class="todo-banner"
        @click="goPendingOrders"
      >
        <view class="todo-copy">
          <text class="todo-title">待办 · 待支付账单</text>
          <text class="todo-sub">有 {{ pendingCount }} 笔订单待补缴，公告请看「通知公告」</text>
        </view>
        <text class="todo-go app-link-chevron">去处理</text>
      </view>

      <view v-if="loadError && list.length" class="refresh-banner">
        <text>消息刷新失败，当前显示的是上次数据</text>
        <text role="button" class="refresh-retry" @click="load">重试</text>
      </view>
      <list-skeleton v-if="loading && !list.length" :rows="4" label="消息" />
      <error-state
        v-else-if="loadError && !list.length"
        :title="loadError"
        hint="请检查网络后重试"
        @retry="load"
      />
      <empty-state
        v-else-if="!visibleList.length"
        :title="emptyTitle"
        hint="订单支付、充值到账、优惠券提醒等会出现在这里"
      >
        <app-button v-if="filter !== 'all'" label="查看全部消息" @click="onMsgTab('all')" />
        <app-button v-else label="扫码购物" @click="goShop" />
      </empty-state>
      <view v-else class="msg-list">
        <view
          v-for="(m, i) in visibleList"
          role="button"
          :key="m.id ?? `anon-${i}`"
          class="msg-card wx-cell"
          :class="{ unread: !m.read }"
          hover-class="wx-cell-hover"
          @click="onOpen(m)"
        >
          <view class="msg-head">
            <view class="msg-title-row">
              <view v-if="!m.read" class="unread-dot" aria-label="未读" />
              <text v-if="bizTypeLabel(m.bizType)" class="biz-tag">{{
                bizTypeLabel(m.bizType)
              }}</text>
              <text class="msg-title">{{ sanitizeNotifyTitle(m.title) }}</text>
            </view>
            <text class="msg-time">{{ formatTime(m.createdAt) }}</text>
          </view>
          <text class="msg-body">{{ rewriteBizNosInText(m.body) }}</text>
          <view v-if="m.bizId" class="msg-biz">关联单号：{{ displayBizNo(m.bizId) }}</view>
        </view>
        <!-- 接口一次性返回上限 100 条、无游标分页，超限旧消息不可见须显式说明（审计 M5） -->
        <text v-if="list.length >= 100" class="msg-cap">仅显示最近 100 条消息</text>
      </view>

      <!--
        🔴 「通知偏好」只在「全部」档显示（2026-10-08 用户报「切换视图一直固定显示」）。
        成因：这张卡片原先**无条件渲染**，而消息页有 8 个档位（全部/未读/订单/售后/
        优惠券/积分/充值/其他）⇒ 切到任何一个档位，页尾都是同一张偏好卡，
        看起来像「换了视图但内容没变」。它管理的是**跨档位的推送开关**
        （六个类别一一对应下面六个档位），本身不属于任何单一档位的呈现内容。

        ⚠️ 同页另外两个常驻块**刻意不改**：
          · 订阅提醒横幅（:17）—— 已有 v-if 守卫（showSubscribeBanner），且是转化入口；
          · 「待办 · 待支付账单」（:27）—— 虽同样无条件渲染，但它是**欠费催缴**，
            收敛到「全部」档等于让用户在「未读」档看不到待支付账单。
        ⇒ 判定依据不是「都常显」，而是「这张卡是否属于当前档位的语义」。
      -->
      <view v-if="filter === 'all' && (prefs.length || prefsLoadFailed)" class="card prefs-card">
        <text class="card-title">通知偏好</text>
        <text class="card-hint">关闭后对应类别的消息不再推送与提醒</text>
        <text v-if="prefsLoadFailed" role="button" class="card-hint card-hint--retry" @click="load">
          通知偏好加载失败，当前开关状态可能不是最新，点击重试
        </text>
        <view v-for="p in prefs" :key="p.category" class="pref-row">
          <text class="pref-label">{{ p.label }}</text>
          <switch
            :checked="p.enabled"
            :disabled="prefBusy.includes(p.category || '')"
            color="var(--brand)"
            @change="onPrefChange(p, $event)"
          />
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import {
  showError,
  showSuccess,
  showConfirm,
  requestOrderSubscribe,
  readSubscribeAck,
  markSubscribeAck,
  showSubscribeFeedbackWithGuide,
  showLongError
} from '@/utils/notify';
import { onLoad, onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import {
  consumerApi,
  ensureConsumerAuth,
  type NotificationDto,
  type NotifyPrefDto
} from '@/utils/consumer-api';
import { softFallback } from '@/utils/soft-fallback';
import {
  dedupeNotifications,
  resolveConsumerMsgFilter,
  type ConsumerMsgFilter
} from '@/utils/message-list';
import { refreshMineTabBadge } from '@/utils/tab-badge';
import OfflinePill from '@/components/offline-pill.vue';
import { loadConsumerFlags } from '@/utils/feature-flags';
import {
  displayBizNo,
  formatDateTimeMinute,
  rewriteBizNosInText,
  sanitizeNotifyTitle
} from '@aicabinet/shared-uni/format';

const loading = ref(false);
const list = ref<NotificationDto[]>([]);
const prefs = ref<NotifyPrefDto[]>([]);
const subscribeEnabled = ref(false);
const subscribeTemplateId = ref('');
/** 本机已同意过当前模板的订阅授权。微信没有「查询订阅状态」接口，
 *  唯一能拿到的权威信号就是 requestSubscribeMessage 的 accept 回执，
 *  故本地按模板 id 记账；拒绝/未选保持 false，横幅继续可点。 */
const subscribeAcked = ref(false);
const subscribing = ref(false);
const officialConfigured = ref(false);
const officialBound = ref(false);
const officialBusy = ref(false);
const officialExpanded = ref(false);
/** 待支付数未知为 null（接口失败），不按 0 笔冒充无待办。 */
const pendingCount = ref<number | null>(null);
const totalUnread = ref<number | null>(null);
const prefsLoadFailed = ref(false);
const loadError = ref('');
/** H5 无 requestSubscribeMessage，勿展示「去开启」入口（同 M-P2-14）。编译期平台判定，替代已弃用的 getSystemInfoSync().uniPlatform 运行时探测。 */
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
// 2026-11-20 真机反馈：点了「去开启」并授权成功后横幅仍在。原判据只看后台配置开关和模板 id，
// 不看用户是否已授权，等于永远提示。加本机回执记账后，授权过的模板不再重复劝开；
// 换模板 id（后台换订阅模板）自动恢复提示。—— 无产品规格，具体记忆周期属自己的设计判断。
const showSubscribeBanner = computed(
  () => isMpWeixin && subscribeEnabled.value && !!subscribeTemplateId.value && !subscribeAcked.value
);
type MsgFilter = ConsumerMsgFilter;
const filter = ref<MsgFilter>('all');
const filters: Array<{ key: MsgFilter; label: string }> = [
  { key: 'all', label: '全部' },
  { key: 'unread', label: '未读' },
  { key: 'ORDER', label: '订单' },
  { key: 'DISPUTE', label: '售后' },
  { key: 'COUPON', label: '优惠券' },
  { key: 'POINTS', label: '积分' },
  { key: 'RECHARGE', label: '充值' },
  { key: 'OTHER', label: '其他' }
];
const msgTabItems = computed(() =>
  filters.map((f) => ({
    key: f.key,
    label: f.label,
    badge: filterCountSuffix(f.key).replace(/^[\s·]+/, '') || undefined
  }))
);
function onMsgTab(key: string) {
  filter.value = key as MsgFilter;
  try {
    uni.setStorageSync('consumer_messages_filter', key);
  } catch {
    /* ignore */
  }
}

function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}

function matchBizFilter(m: NotificationDto, key: MsgFilter) {
  const t = String(m.bizType || '').toUpperCase();
  if (key === 'ORDER') return t === 'ORDER';
  if (key === 'DISPUTE') return t === 'DISPUTE';
  if (key === 'COUPON') return t === 'COUPON';
  if (key === 'POINTS') return t === 'POINTS';
  if (key === 'RECHARGE') return t === 'RECHARGE';
  if (key === 'OTHER') {
    return !['ORDER', 'DISPUTE', 'COUPON', 'POINTS', 'RECHARGE'].includes(t);
  }
  return true;
}

const visibleList = computed(() => {
  if (filter.value === 'all') return list.value;
  if (filter.value === 'unread') return list.value.filter((m) => !m.read);
  return list.value.filter((m) => matchBizFilter(m, filter.value));
});

const emptyTitle = computed(() => {
  if (filter.value === 'unread') return '暂无未读消息';
  if (filter.value === 'all') return '暂无消息';
  return `暂无${filters.find((f) => f.key === filter.value)?.label || ''}消息`;
});

/** 分类角标：业务类优先展示未读数（·N），无未读时展示总数。 */
function filterCountSuffix(key: MsgFilter) {
  if (key === 'all') {
    if (!list.value.length) return '';
    return list.value.length >= 100 ? ' 100+' : ` ${list.value.length}`;
  }
  if (key === 'unread') {
    const n = totalUnread.value ?? list.value.filter((m) => !m.read).length;
    return n ? ` ${n}` : '';
  }
  const unreadN = list.value.filter((m) => !m.read && matchBizFilter(m, key)).length;
  if (unreadN > 0) return ` ·${unreadN}`;
  const n = list.value.filter((m) => matchBizFilter(m, key)).length;
  return n ? ` ${n}` : '';
}

function applyEntryQuery(opts?: Record<string, string | undefined>) {
  const hit = resolveConsumerMsgFilter(String(opts?.filter || opts?.bizType || opts?.type || ''));
  if (hit) {
    filter.value = hit;
    return;
  }
  // 无深链（或深链值无法识别）时恢复上次筛选（会话级记忆）
  try {
    const saved = String(uni.getStorageSync('consumer_messages_filter') || '');
    const hitSaved = filters.find((f) => f.key === saved);
    if (hitSaved) filter.value = hitSaved.key;
  } catch {
    /* ignore */
  }
}

// R10：声明必须先于 onLoad/onShow 注册 —— H5 端 onShow 可在 setup 期间同步触发，
// 回调里 load() 读 loadSeq 会撞 TDZ（CI e2e-h5 TC-QUAL-001 实证）。
let loadSeq = 0;

onLoad((opts) => {
  applyEntryQuery(opts as Record<string, string | undefined>);
});

onShow(async () => {
  if (!(await ensureConsumerAuth())) {
    // 登录回跳带当前筛选，深链 ?filter=unread 不在登录后丢成上次记忆档位
    uni.navigateTo({
      url:
        '/pages/login/login?redirect=' +
        encodeURIComponent(`/pages/messages/messages?filter=${encodeURIComponent(filter.value)}`)
    });
    return;
  }
  await load();
});

// pages.json 已开 enablePullDownRefresh，必须有 handler 停表（否则转圈挂死，接口层审计 高-3）
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

async function load() {
  const seq = ++loadSeq;
  if (!list.value.length) loading.value = true;
  loadError.value = '';
  /**
   * 🔴 2026-12-10 P3：服务号状态**只在微信端拉**。
   * 支付宝端没有服务号载体（卡片已被 `isMpWeixin &&` 藏掉），原先照样打一次
   * `/member/notifications/official-account/status`，而本页是 `Promise.all` ——
   * 这一个请求失败会把整页消息中心拉成加载失败。声明一次 + 条件编译内赋值（vue-tsc 会因双声明报 TS2451）。
   */
  let officialPromise: Promise<Awaited<
    ReturnType<typeof consumerApi.wechatOfficialStatus>
  > | null> = Promise.resolve(null);
  // #ifdef MP-WEIXIN
  // 服务号状态只是页头卡片：失败软回退，绝不能把消息列表一起拉成空/错误态
  officialPromise = softFallback<Awaited<
    ReturnType<typeof consumerApi.wechatOfficialStatus>
  > | null>(consumerApi.wechatOfficialStatus(), null, '服务号状态');
  // #endif
  try {
    const [rows, prefList, cfg, pending, official, unread] = await Promise.all([
      consumerApi.notifications(100),
      // 通知偏好同理是页尾辅助区，失败只藏偏好卡（见模板 prefs.length 守卫）
      softFallback(consumerApi.notifyPrefs(), null, '通知偏好'),
      // 2026-12-10 §22 P3：公开配置改走 loadConsumerFlags() 进程内缓存（命中即零请求；
      // 失败回空表 ⇒ 订阅横幅/服务号卡片按 fail-closed 不渲染，不会把整页拉成加载失败）
      loadConsumerFlags(),
      softFallback(consumerApi.pendingOrderCount(), null, '待支付数'),
      officialPromise,
      softFallback(consumerApi.notificationUnreadCount(), null, '未读总数')
    ]);
    if (seq !== loadSeq) return;
    list.value = dedupeNotifications(rows);
    prefsLoadFailed.value = prefList === null;
    if (prefList !== null) prefs.value = prefList;
    subscribeEnabled.value = cfg?.wechatSubscribeEnabled === 'true';
    subscribeTemplateId.value = String(cfg?.wechatSubscribeTemplateId || '');
    subscribeAcked.value = readSubscribeAck(subscribeTemplateId.value);
    officialConfigured.value = !!official?.configured;
    officialBound.value = !!official?.bound;
    pendingCount.value =
      pending != null && Number.isFinite(Number(pending.count)) && Number(pending.count) >= 0
        ? Number(pending.count)
        : null;
    totalUnread.value =
      unread != null && Number.isFinite(Number(unread.count)) && Number(unread.count) >= 0
        ? Number(unread.count)
        : null;
  } catch (e) {
    if (seq !== loadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    if (list.value.length) showError(loadError.value);
  } finally {
    // 2026-12-10 §22 P3：迟到的旧响应不得提前关掉新请求的 loading（与 §12 marketing/index 同口径）
    if (seq === loadSeq) loading.value = false;
  }
}

/**
 * orders 是 tabBar 页：navigateTo（含带参）到 tabBar 页在微信端会直接失败，
 * 统一改用 switchTab；「待支付」过滤经一次性 storage 传递（orders.vue onShow 读取后即清除）。
 */
function goOrdersTab(pendingOnly = false) {
  if (pendingOnly) {
    try {
      uni.setStorageSync('orders_pending_filter', 'pending');
    } catch {
      /* ignore */
    }
  }
  uni.switchTab({ url: '/pages/orders/orders' });
}

function goPendingOrders() {
  goOrdersTab(true);
}

async function onSubscribe() {
  if (!isMpWeixin) {
    showError('当前应用暂不支持订阅提醒');
    return;
  }
  if (!subscribeTemplateId.value || subscribing.value) return;
  subscribing.value = true;
  try {
    const result = await requestOrderSubscribe([subscribeTemplateId.value]);
    for (const item of result.items) {
      if (item.status === 'accept') markSubscribeAck(item.tmplId);
    }
    subscribeAcked.value = result.items.some(
      (item) => item.tmplId === subscribeTemplateId.value && item.status === 'accept'
    );
    showSubscribeFeedbackWithGuide(result, '已开启，消息将及时送达');
  } finally {
    subscribing.value = false;
  }
}

// Unicode 转义：公众号绑定/解绑是微信端能力，支付宝端源码/产物不进竞品字面量
const WX_LABEL = '\u5fae\u4fe1';
const SERVICE_ACCOUNT_LABEL = '\u670d\u52a1\u53f7';

/** 2026-12-09 CB-085：解绑服务号通知——二次确认，只清公众号绑定不动小程序身份。 */
async function onOfficialUnbind() {
  if (officialBusy.value) return;
  const ok = await showConfirm({
    title: `解除${SERVICE_ACCOUNT_LABEL}绑定`,
    content: `解绑后订单、充值、退款与售后提醒将不再推送到${WX_LABEL}${SERVICE_ACCOUNT_LABEL}。确定解绑吗？`,
    confirmText: '解除绑定'
  });
  if (!ok) return;
  officialBusy.value = true;
  try {
    await consumerApi.wechatOfficialUnbind();
    officialBound.value = false;
    showSuccess(`已解除${SERVICE_ACCOUNT_LABEL}绑定`);
  } catch (e) {
    showLongError(e, '解绑失败');
  } finally {
    officialBusy.value = false;
  }
}

async function onOfficialBind() {
  if (!isMpWeixin || officialBusy.value) return;
  officialBusy.value = true;
  try {
    const ticket = await consumerApi.wechatOfficialBindTicket();
    // openUrl = 服务端指定的实际打开地址（小程序场景 = 同域桥接页，先种 nonce Cookie 再 302 授权；
    // 直接开 authorizeUrl 会因 wx.request/web-view Cookie 隔离导致回调必失败，2026-12-02 P1）
    const openUrl = ticket?.openUrl || ticket?.authorizeUrl;
    if (!openUrl) {
      showError(`${SERVICE_ACCOUNT_LABEL}授权地址获取失败`);
      return;
    }
    uni.navigateTo({
      url: '/pages/messages/official-account-bind?url=' + encodeURIComponent(openUrl)
    });
  } catch (e) {
    showLongError(e, `${SERVICE_ACCOUNT_LABEL}绑定失败`);
  } finally {
    officialBusy.value = false;
  }
}

const prefBusy = ref<string[]>([]);
async function onPrefChange(p: NotifyPrefDto, ev: { detail?: { value?: boolean } } | Event) {
  // category 是更新偏好的必需键；缺失时直接放弃，避免打到 /notify-prefs/undefined
  if (!p.category) return;
  // 同类开关连拨会并发两请求，响应乱序时回滚会把新状态盖回旧值：同类串行
  if (prefBusy.value.includes(p.category)) return;
  prefBusy.value = [...prefBusy.value, p.category];
  const detail = (ev as { detail?: { value?: boolean } })?.detail;
  const enabled = !!detail?.value;
  const prev = p.enabled;
  p.enabled = enabled;
  try {
    await consumerApi.updateNotifyPref(p.category, enabled);
  } catch (e) {
    p.enabled = prev;
    showLongError(e, '设置失败');
  } finally {
    prefBusy.value = prefBusy.value.filter((c) => c !== p.category);
  }
}

let opening = false;
async function onOpen(m: NotificationDto) {
  // 连点防重：标已读是 await，期间二次点击会重复标已读并重复 navigateTo 叠页
  if (opening) return;
  opening = true;
  try {
    if (!m.read && m.id != null) {
      try {
        await consumerApi.markNotificationRead(m.id);
        m.read = true;
        if (totalUnread.value != null && totalUnread.value > 0) totalUnread.value -= 1;
        // 同步 tabBar 红点，不等回到「我的」onShow 才清
        void refreshMineTabBadge();
      } catch {
        /* 忽略已读失败：保持未读，下次进页仍可见 */
      }
    }
    goByBiz(m);
  } finally {
    opening = false;
  }
}

function goByBiz(m: NotificationDto) {
  const rawId = String(m.bizId || '').trim();
  const id = rawId ? encodeURIComponent(rawId) : '';
  const type = String(m.bizType || '').toUpperCase();
  const tpl = String(m.templateCode || '').toLowerCase();
  switch (type) {
    case 'ORDER':
      if (id) {
        uni.navigateTo({ url: `/pages/order-detail/order-detail?orderId=${id}` });
      } else if (tpl.includes('unpaid') || tpl.includes('pending')) {
        goOrdersTab(true);
      } else {
        goOrdersTab();
      }
      break;
    case 'DISPUTE':
      if (id) {
        // ticketId 数字走工单；否则按 sessionId 打开审核详情
        const looksTicket = /^\d+$/.test(rawId);
        uni.navigateTo({
          url: looksTicket
            ? `/pages/dispute/detail?ticketId=${id}`
            : `/pages/dispute/detail?sessionId=${id}`
        });
      } else {
        goOrdersTab();
      }
      break;
    case 'RECHARGE':
      // 2026-12-28 定位扫：充值页已消费 orderId（高亮+滚动到该笔记录，含已取消/翻页查找），
      // 不再把 bizId 丢掉只打开充值页首屏。
      uni.navigateTo({
        url: id ? `/pages/recharge/recharge?orderId=${id}` : '/pages/recharge/recharge'
      });
      break;
    case 'COUPON':
      // C-P2-8：后端 COUPON 消息 bizId=已持有的 user_coupon.couponId（如 coupon_expiring），
      // 不是营销活动 id。禁止误调 claimCampaign。
      // 2026-12-28 定位扫：原先写优先券 storage 并提示「下次优先使用」，但券包 onShow
      // 立即清掉该键、结算也已自动择优（A10）⇒ 提示是假的且该券不定位。改带 couponId，
      // 券包高亮+滚动到该券；券已过期/已使用时券包自动切到其所在档位，不藏成空列表。
      if (/^\d+$/.test(rawId)) {
        uni.navigateTo({ url: `/pages/coupons/coupons?tab=UNUSED&couponId=${id}` });
      } else {
        uni.navigateTo({ url: '/pages/coupons/coupons' });
      }
      break;
    case 'POINTS':
      uni.navigateTo({
        url:
          tpl.includes('redeem') || tpl.includes('exchange')
            ? '/pages/points/redeem'
            : '/pages/points/points'
      });
      break;
    case 'FEEDBACK':
      // 后端 feedback_reply 的 bizType=FEEDBACK、bizId=feedbackId；原先落 default 点了没反应。
      uni.navigateTo({
        url: id
          ? `/pages/feedback/feedback?tab=mine&feedbackId=${id}`
          : '/pages/feedback/feedback?tab=mine'
      });
      break;
    case 'RECALL':
    case 'CAMPAIGN':
    case 'MARKETING':
      // 2026-12-28 定位扫：营销页已消费 campaignId（高亮+滚动到该活动；已结束给未命中说明）。
      // RECALL 的 bizId 后端恒为 null，无 id 时只打开活动页。
      uni.navigateTo({
        url: /^\d+$/.test(rawId)
          ? `/pages/marketing/index?campaignId=${id}`
          : '/pages/marketing/index'
      });
      break;
    case 'ANNOUNCEMENT':
      uni.navigateTo({
        url: id ? `/pages/announcements/detail?id=${id}` : '/pages/announcements/announcements'
      });
      break;
    default:
      // 无可打开页面的消息点了不能没反应（已读已标，内容就在卡片上）
      uni.showToast({ title: '该消息暂无可打开的页面', icon: 'none' });
      break;
  }
}

function bizTypeLabel(type?: string) {
  const t = String(type || '').toUpperCase();
  if (t === 'ORDER') return '订单';
  if (t === 'DISPUTE') return '售后';
  if (t === 'RECHARGE') return '充值';
  if (t === 'COUPON') return '优惠券';
  if (t === 'POINTS') return '积分';
  if (t === 'RECALL' || t === 'CAMPAIGN' || t === 'MARKETING') return '活动';
  if (t === 'ANNOUNCEMENT') return '公告';
  if (t === 'FEEDBACK') return '反馈';
  return '';
}

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '暂无');
}
</script>

<style scoped>
.page-root {
  min-height: 100%;
  padding: 0;
  background: var(--page-bg);
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-sm) 0 calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.loading {
  padding: 120rpx var(--gap-lg);
  text-align: center;
  color: var(--text-muted);
}
.refresh-banner {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin-bottom: var(--gap-sm);
  padding: 12rpx var(--gap-lg);
  background: var(--warning-soft);
  color: var(--color-warning);
  font-size: 24rpx;
}
.refresh-retry {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  font-weight: 600;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.msg-list {
  background: var(--card-bg);
}
.msg-cap {
  display: block;
  padding: 20rpx 0 var(--gap-xs);
  text-align: center;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.msg-card {
  margin: 0;
  padding: 26rpx var(--gap-lg);
  border-radius: 0;
  background: var(--card-bg);
  box-shadow: none;
  /* 2026-12-14 热区可证（整卡可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.msg-card.unread {
  border-left: 6rpx solid var(--danger);
}
/* 未读红点统一（2026-12-24 体验审查）：列表层最强，已读降字重 */
.unread-dot {
  flex-shrink: 0;
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  background: var(--danger);
}
.msg-card:not(.unread) .msg-title {
  font-weight: 500;
  color: var(--text-muted);
}
.official-compact {
  min-width: 88rpx;
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 88rpx;
  padding: 0 var(--gap-lg);
  margin-bottom: var(--gap-sm);
  background: var(--card-bg);
  box-sizing: border-box;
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
  font-size: var(--font-size-caption);
  color: var(--brand-deep);
  background: var(--brand-soft);
  padding: 2rpx 10rpx;
  border-radius: var(--radius-tag);
}
.msg-title {
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.msg-time {
  flex-shrink: 0;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.msg-body {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-caption);
  line-height: 1.55;
  color: var(--text-muted);
}
.msg-biz {
  margin-top: 10rpx;
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}
.card {
  margin-top: var(--gap-sm);
  padding: 26rpx var(--gap-lg);
  border-radius: 0;
  background: var(--card-bg);
}
.card-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
}
.card-hint--retry {
  display: inline-flex;
  align-items: center;
  min-width: 88rpx;
  min-height: 88rpx;
}
.card-hint {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.pref-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18rpx 0 6rpx;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.pref-row:last-child {
  border-bottom: none;
}
.pref-label {
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
.official-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap-sm);
}
.official-status {
  flex-shrink: 0;
  font-size: var(--font-size-sm);
  color: var(--brand);
}
/* 2026-12-09 CB-085：服务号绑定/解绑按钮竖排（按钮本体已收敛到 app-button，flex 行内等分） */
.official-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-sm);
}
/* 恢复原 .official-btn 的 flex:1 1 0：app-button 宿主是 flex item（默认 flex:0 1 auto 内容宽），
   block=true 只填满宿主、宿主仍内容宽 ⇒ 1 枚时不再满宽、2 枚时不再等分。tag 选择器不新增 class。 */
.official-actions app-button {
  flex: 1 1 0;
}
/* 2026-12-17：.official-btn--ghost / ::after 已随按钮收敛到 app-button（outline）删除。 */
.subscribe-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin: 0 0 var(--gap-sm);
  padding: var(--gap-md) var(--gap-lg);
  border-radius: 0;
  background: var(--card-bg);
}
.todo-banner {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  margin: 0 0 var(--gap-sm);
  padding: var(--gap-md) var(--gap-lg);
  border-radius: 0;
  background: var(--card-bg);
}
.todo-copy {
  flex: 1;
  min-width: 0;
}
.todo-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--accent-orange);
}
.todo-sub {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--accent-orange);
}
.todo-go {
  font-size: var(--font-size-body);
  color: var(--accent-orange);
  font-weight: 600;
  white-space: nowrap;
}
.subscribe-copy {
  flex: 1;
  min-width: 0;
}
.subscribe-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
}
.subscribe-sub {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
/* 2026-12-17：.subscribe-btn / ::after 已随按钮收敛到 app-button 删除。 */
</style>
