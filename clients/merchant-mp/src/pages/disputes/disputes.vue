<template>
  <view class="page-root">
    <app-nav-bar title="争议处理" home-url="/pages/home/home" />
    <app-underline-tabs layout="auto" :items="tabs" :value="activeTab" @change="switchTab" />
    <view class="page-body">
      <!-- 第四轮 B12：队列模式——结案/回复后自动打开下一条待处理 -->
      <view v-if="activeTab === 'OPEN' && list.length" class="queue-bar">
        <text class="queue-label">队列模式（处理完自动下一条）</text>
        <text
          role="switch"
          :aria-checked="queueMode"
          class="queue-switch"
          :class="{ on: queueMode }"
          @click="queueMode = !queueMode"
          >{{ queueMode ? '开' : '关' }}</text
        >
      </view>
      <list-skeleton v-if="loading && !list.length" :rows="3" label="争议" />
      <error-state v-else-if="error && !list.length" :title="error" @retry="load" />
      <empty-state
        v-else-if="!list.length"
        kind="alerts"
        icon="/static/menu/disputes.png"
        :title="`暂无${activeTabLabel}争议`"
        hint="用户申诉与识别复核会显示在这里"
      />
      <view v-else class="wx-cells">
        <view
          v-for="item in list"
          :key="item.ticketId"
          class="wx-cell"
          hover-class="wx-cell-hover"
          role="button"
          :aria-label="`争议 ${fullId(item.ticketId)} ${statusText(item.status)}`"
          @click="onDetail(item)"
        >
          <view class="card-head">
            <text class="card-title">{{ merchantDisputeDisplayCopy(item) || '争议' }}</text>
            <text class="sla-chip" :class="item.slaOverdue ? 'sla-overdue' : 'sla-ok'">{{
              disputeSlaListLabel(
                item,
                isTerminalDispute(item.status),
                displayLabel('dispute_status', 'RESOLVED'),
                displayLabel('order_status', 'PROCESSING')
              )
            }}</text>
          </view>
          <view class="card-meta">
            <text class="card-device">{{ item.deviceName || item.deviceId || '无柜机' }}</text>
            <text class="card-time">{{ formatTime(item.createdAt) }}</text>
            <text v-if="item.resolvedAt" class="card-time">
              结案 {{ formatTime(item.resolvedAt) }}
            </text>
            <text v-if="item.hasVideo" class="video-pill">有录像</text>
          </view>
          <view
            v-if="
              item.billedAmountCents != null ||
              item.claimedAmountCents != null ||
              item.refundedAmountCents != null
            "
            class="card-amount-line"
          >
            <text v-if="item.billedAmountCents != null"
              >已扣 {{ fmtMoney(item.billedAmountCents) }}</text
            >
            <text v-if="item.claimedAmountCents != null"
              >识别参考 {{ fmtMoney(item.claimedAmountCents) }}</text
            >
            <text v-if="item.refundedAmountCents != null"
              >已退 {{ fmtMoney(item.refundedAmountCents) }}</text
            >
          </view>
          <!-- MA-568：后端 MerchantDisputeSummaryDto 无 lastMessage 字段，此行恒不渲染（死 UI），已移除 -->
          <view class="card-foot">
            <text class="card-id">工单 {{ fullId(item.ticketId) }}</text>
            <!-- 2026-12-17 按钮收敛：可点的「回复」.reply-btn 实心胶囊 → app-button primary / sm / pill。
                 · 原 48rpx + ::after 外扩热区 → 组件 sm 档（72rpx + 组件自带 ::after 到 88rpx）。
                 · :block="false"：原 flex-shrink:0 自适应宽，与左侧工单号同行。 -->
            <app-button
              v-if="canReplyTicket(item)"
              size="sm"
              shape="pill"
              :block="false"
              label="回复"
              @click.stop="onReply(item)"
            />
            <!-- 无回复权限时的「详情」是**纯展示**（整卡可点，无 @click）⇒ 不转成按钮，保持原样 -->
            <view v-else class="reply-btn--ghost">详情</view>
          </view>
        </view>
        <view v-if="hasMore" class="load-more" role="button" @click="loadMore">
          {{ loadingMore ? UI_COPY.loading : `加载更多（已显示 ${list.length}/${listTotal}）` }}
        </view>
        <text v-else-if="listTruncated" class="trunc-hint"
          >共 {{ listTotal }} 条，已加载 {{ list.length }} 条</text
        >
      </view>

      <!-- 争议详情底部抽屉：替代 uni.showModal 长文本，小屏可滚动 -->
      <AppSheet
        :visible="detailVisible"
        :body-scroll="false"
        aria-label="争议详情"
        @close="closeDetail"
      >
        <text class="detail-title">{{ statusText(detail?.status) }}</text>
        <text class="detail-reason">{{
          merchantDisputeDisplayCopy(detail) || emptyDisplay(detail?.reason, 'reason')
        }}</text>
        <scroll-view scroll-y class="detail-scroll">
          <view class="detail-rows">
            <view class="detail-row"
              ><text class="detail-lbl">单号</text
              ><text class="detail-val">{{ emptyDisplay(detail?.ticketId, 'order') }}</text></view
            >
            <view class="detail-row"
              ><text class="detail-lbl">状态</text
              ><text class="detail-val">{{ statusText(detail?.status) }}</text></view
            >
            <view class="detail-row"
              ><text class="detail-lbl">柜机</text
              ><text class="detail-val">{{
                emptyDisplay(detail?.deviceName || detail?.deviceId, 'device')
              }}</text></view
            >
            <view v-if="detail?.orderId" class="detail-row"
              ><text class="detail-lbl">订单</text
              ><text class="detail-val">{{ detail.orderId }}</text></view
            >
            <view v-if="detail?.billedAmountCents != null" class="detail-row">
              <text class="detail-lbl">已扣金额</text
              ><text class="detail-val">{{ fmtMoney(detail.billedAmountCents) }}</text>
            </view>
            <view v-if="detail?.claimedAmountCents != null" class="detail-row">
              <text class="detail-lbl">识别参考</text
              ><text class="detail-val">{{ fmtMoney(detail.claimedAmountCents) }}</text>
            </view>
            <view v-if="detail?.refundedAmountCents != null" class="detail-row">
              <text class="detail-lbl">已退金额</text
              ><text class="detail-val">{{ fmtMoney(detail.refundedAmountCents) }}</text>
            </view>
            <view v-if="detailAmountDiffNote" class="detail-row amount-diff-row">
              <text class="detail-lbl">资金说明</text
              ><text class="detail-val amount-diff">{{ detailAmountDiffNote }}</text>
            </view>
            <view
              v-if="detail?.slaOverdue != null || detail?.slaHoursRemaining != null"
              class="detail-row"
            >
              <text class="detail-lbl">处理时限</text
              ><text class="detail-val" :class="detail?.slaOverdue ? 'sla-overdue' : 'sla-ok'">{{
                disputeSlaDetailLabel(detail || {})
              }}</text>
            </view>
            <view v-if="detail?.lastMessage" class="detail-row"
              ><text class="detail-lbl">最新</text
              ><text class="detail-val">{{ sanitizeNotifyTitle(detail.lastMessage) }}</text></view
            >
            <view v-if="detail?.assignee" class="detail-row"
              ><text class="detail-lbl">处理人</text
              ><text class="detail-val">{{ detail.assignee }}</text></view
            >
            <view v-if="detail?.createdAt" class="detail-row"
              ><text class="detail-lbl">创建时间</text
              ><text class="detail-val">{{ formatTime(detail.createdAt) }}</text></view
            >
            <view v-if="detail?.resolvedAt" class="detail-row"
              ><text class="detail-lbl">结案时间</text
              ><text class="detail-val">{{ formatTime(detail.resolvedAt) }}</text></view
            >
            <view v-if="detail?.operatorNote" class="detail-row"
              ><text class="detail-lbl">运营备注</text
              ><text class="detail-val">{{ detail.operatorNote }}</text></view
            >
          </view>
          <view v-if="(detail?.suggestedItems || []).length" class="suggest-block">
            <text class="detail-lbl">识别参考明细</text>
            <view v-for="(it, i) in detail?.suggestedItems || []" :key="i" class="suggest-row">
              <view class="suggest-top">
                <text class="suggest-name"
                  >{{ it.skuName || it.skuId || '商品' }} ×{{ it.quantity || 0 }}</text
                >
                <text class="suggest-amt">{{ fmtMoney(it.lineAmountCents) }}</text>
              </view>
              <text v-if="showSuggestUnit(it)" class="suggest-unit"
                >柜机单价 {{ fmtMoney(it.unitPriceCents) }}</text
              >
            </view>
          </view>
          <view
            v-if="isTerminalDispute(detail?.status) && (detail?.resolutionItems || []).length"
            class="suggest-block"
          >
            <text class="detail-lbl">人工判定明细</text>
            <text class="resolution-sub">以下为运营人工审核判定结果，以判定金额为准</text>
            <view
              v-for="(it, i) in detail?.resolutionItems || []"
              :key="'r-' + i"
              class="suggest-row"
            >
              <view class="suggest-top">
                <text class="suggest-name"
                  >{{ it.skuName || it.skuId || '商品' }} ×{{ it.quantity || 0 }}</text
                >
                <text class="suggest-amt">{{ fmtMoney(it.lineAmountCents) }}</text>
              </view>
            </view>
          </view>
          <view
            v-else-if="isTerminalDispute(detail?.status) && !(detail?.resolutionItems || []).length"
            class="suggest-block"
          >
            <text class="detail-lbl">人工判定明细</text>
            <text class="resolution-sub">以下为运营人工审核判定结果，以判定金额为准</text>
            <text class="resolution-empty">本次判定未计费商品（全额免责或退款）</text>
          </view>
          <view v-if="(detail?.evidence || []).length" class="video-block">
            <text class="detail-lbl">申诉证据图</text>
            <view class="evidence-row">
              <image
                v-for="img in detail?.evidence || []"
                :key="evidenceKey(img)"
                class="evidence-img"
                :src="evidenceSrc(img)"
                mode="aspectFill"
                role="button"
                aria-label="预览申诉证据图"
                @click="previewEvidence(img)"
              />
            </view>
          </view>
          <view v-if="playbackUrls.length" class="video-block">
            <text class="detail-lbl"
              >购物录像{{ playbackUrls.length > 1 ? `（${playbackUrls.length} 段）` : '' }}</text
            >
            <!-- 微信小程序 video 不支持 <track> 子节点（初始化异常/黑屏），已移除；
                 enable-progress-gesture=false：进度手势不再劫持 scroll-view 滑动（用户实测「卡住不能下滑」） -->
            <video
              v-for="(url, idx) in playbackUrls"
              :key="url.slice(-40) + idx"
              class="dispute-video"
              :src="url"
              controls
              object-fit="contain"
              :enable-progress-gesture="false"
              :show-center-play-btn="true"
              @error="onVideoError"
            />
          </view>
        </scroll-view>
        <!-- MA-513：录像核验必勾（判据由后端下发，与结案闸同源；未知则 fail-closed 禁用结案） -->
        <view v-if="canResolveDetail" class="video-ack">
          <view
            v-if="videoReviewRequired !== null"
            class="video-ack-row"
            role="checkbox"
            :aria-checked="videoAckChecked"
            data-testid="dispute-video-ack"
            @click="videoAckChecked = !videoAckChecked"
          >
            <text class="video-ack-box">{{ videoAckChecked ? '☑' : '☐' }}</text>
            <text class="video-ack-text">{{ videoAckLabel }}</text>
          </view>
          <text v-else class="video-ack-unknown"
            >无法确认本单的录像核验要求，请关闭后重新打开详情再试</text
          >
        </view>
        <text v-if="queueMode && queueProgress" class="queue-progress">{{ queueProgress }}</text>
        <!-- 第四轮 B12 回复模板：点选预填回复框，可编辑后再发，不直接发送 -->
        <view v-if="canReplyDetail" class="reply-templates">
          <text
            v-for="tpl in DISPUTE_REPLY_TEMPLATES"
            :key="tpl.label"
            role="button"
            class="reply-template-chip"
            @click="replyFromDetail(tpl.text)"
            >{{ tpl.label }}</text
          >
        </view>
        <view class="detail-actions">
          <app-button
            v-if="canResolveDetail && !detail?.assignee"
            :loading="claiming"
            label="认领工单"
            @click="claimFromDetail"
          />
          <app-button v-if="canReplyDetail" label="回复" @click="replyFromDetail" />
          <app-button
            v-if="canResolveDetail"
            variant="danger"
            :loading="resolving"
            :disabled="!canSubmitResolve"
            :label="displayLabel('dispute_resolution', 'WAIVE')"
            @click="resolveFromDetail('WAIVE')"
          />
          <!-- 第四轮 B12：常用结案（维持/按清单）前置，不再藏「更多」 -->
          <app-button
            v-if="canResolveDetail"
            variant="outline"
            :loading="resolving"
            :disabled="!canSubmitResolve"
            :label="displayLabel('dispute_resolution', 'KEEP')"
            @click="resolveFromDetail('KEEP')"
          />
          <app-button
            v-if="canResolveDetail"
            variant="outline"
            :loading="resolving"
            :disabled="!canSubmitResolve"
            :label="displayLabel('dispute_resolution', 'CONFIRM')"
            @click="resolveFromDetail('CONFIRM')"
          />
          <app-button
            v-if="queueMode && queueNext"
            variant="ghost"
            label="下一条"
            @click="goQueueNext"
          />
          <app-button
            v-if="detail?.orderId"
            variant="outline"
            label="查看订单"
            @click="goOrderFromDetail"
          />
          <app-button
            v-else-if="detail?.deviceId"
            variant="outline"
            label="查看柜机"
            @click="goDeviceFromDetail"
          />
          <app-button variant="ghost" label="关闭" @click="closeDetail" />
        </view>
      </AppSheet>

      <!-- 回复抽屉：话术预填走 v-model，不走原生 editable modal——
           原生弹窗 untouched-confirm 是否回传预填值无保障，预填后直接发送可能为空。 -->
      <AppSheet :visible="replyVisible" aria-label="回复争议" @close="closeReplySheet">
        <text class="detail-title">{{ DISPUTE_REPLY_PROMPT.title }}</text>
        <text class="reply-hint">{{ DISPUTE_REPLY_PROMPT.hint }}</text>
        <view class="reply-templates">
          <text
            v-for="tpl in DISPUTE_REPLY_TEMPLATES"
            :key="tpl.label"
            role="button"
            class="reply-template-chip"
            @click="replyText = tpl.text"
            >{{ tpl.label }}</text
          >
        </view>
        <textarea
          v-model="replyText"
          class="reply-textarea"
          :maxlength="DISPUTE_REPLY_PROMPT.maxLength"
          :placeholder="DISPUTE_REPLY_PROMPT.placeholder"
        />
        <text class="reply-counter"
          >{{ replyText.length }}/{{ DISPUTE_REPLY_PROMPT.maxLength }}</text
        >
        <view class="detail-actions">
          <app-button
            label="发送回复"
            :loading="replySending"
            :disabled="replySending || !replyText.trim()"
            @click="submitReply"
          />
          <app-button variant="ghost" label="取消" @click="closeReplySheet" />
        </view>
      </AppSheet>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue';
import { showError, showSuccess, showConfirm, showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import { displayLabel } from '@aicabinet/shared-dict';
import {
  emptyDisplay,
  formatDateTimeShort,
  fmtMoney,
  sanitizeNotifyTitle
} from '@aicabinet/shared-uni/format';
import { merchantDisputeDisplayCopy, merchantDisputeAmountDiffNote } from '@/utils/dispute-copy';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import AppSheet from '@/components/AppSheet.vue';
import {
  downloadDisputeEvidence,
  hasPerm,
  merchantApi,
  type MerchantDisputeTicket,
  type MerchantDisputeDetailView,
  isMerchantLoggedIn
} from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import {
  buildMerchantDisputeResolveBody,
  canReplyMerchantDispute,
  canSubmitMerchantDisputeResolve,
  isTerminalDisputeStatus,
  type MerchantDisputeResolutionType
} from '@/utils/money-ui-contracts';
import {
  DISPUTES_FOCUS_SCAN_MAX_PAGES,
  DISPUTES_PAGE_SIZE,
  appendDisputePageItems,
  applyDisputesFirstPage,
  disputeSlaDetailLabel,
  disputeSlaListLabel,
  merchantDisputeResolveConfirmContent,
  playablePlaybackUrl
} from '@/utils/dispute-list';
import { mergeDisputeDetailRow, resolveDisputeDetailPermissions } from '@/utils/dispute-detail';
import {
  DISPUTE_REPLY_TEMPLATES,
  disputeQueueProgress,
  nextDisputeInQueue
} from '@/utils/dispute-queue';
import {
  DISPUTE_REPLY_DENIED_MESSAGE,
  DISPUTE_REPLY_PROMPT,
  canStartDisputeClaim,
  canStartDisputeResolve,
  disputeDeviceDetailUrl,
  disputeOrderDetailUrl,
  disputeResolveTypeLabels,
  mergeClaimedDisputeDetail
} from '@/utils/dispute-actions';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canListDisputes = computed(() => hasPerm(me.value, 'merchant:disputes:list'));
const canReply = computed(() => hasPerm(me.value, 'merchant:disputes:reply'));
const canResolve = computed(() => hasPerm(me.value, 'merchant:disputes:resolve'));

const tabs = [
  { key: 'OPEN', label: displayLabel('dispute_status', 'OPEN') },
  { key: 'RESOLVED', label: displayLabel('dispute_status', 'RESOLVED') },
  { key: 'CLOSED', label: displayLabel('dispute_status', 'CLOSED') }
];

const activeTab = ref('OPEN');
const loading = ref(false);
const loadingMore = ref(false);
const error = ref('');
const list = ref<MerchantDisputeTicket[]>([]);
let loadSeq = 0;
const listTotal = ref(0);
const pageIndex = ref(0);
const hasMore = ref(false);
const PAGE_SIZE = DISPUTES_PAGE_SIZE;
const pendingTicketId = ref('');
const pendingSessionId = ref('');
const detailVisible = ref(false);
const detail = ref<MerchantDisputeDetailView | null>(null);
/** U-F11：详情请求序号——慢响应不得覆盖后打开的详情 */
let detailSeq = 0;
const detailAmountDiffNote = computed(() => merchantDisputeAmountDiffNote(detail.value));
/**
 * 可播放的录像地址。
 *
 * `videoPreviewUrl` 是后端签发的短时效 HTTP 地址（旧边缘链路取 MinIO 预签名；将邑柜机取
 * 台账 `jiangyi_order_video` 里的分片地址 —— 桶私有，同样必须服务端签发），拿不到就返回空。
 * 只在地址真的可播放时才渲染播放器。
 *
 * 旧模板在地址为空时回退到 `videoUri`，而它是 `minio://bucket/key` 私有协议地址，浏览器
 * `<video>` 解析不了（`net::ERR_UNKNOWN_URL_SCHEME`、黑屏 00:00）—— 该回退块已删除，
 * 因为把「不可播放」当成「有录像」展示本身就是误导。
 */
// 双摄：将邑柜每单左/右两段录像，ticket.videoPreviewUrls 为全部可播地址；
// 旧后端无该字段时回退单地址 videoPreviewUrl（2026-10-27 用户实测「有两段视频」）
const playbackUrls = computed<string[]>(() => {
  const urls = (detail.value?.videoPreviewUrls || [])
    .map((u) => playablePlaybackUrl(u))
    .filter(Boolean);
  if (urls.length) return urls;
  const first = playablePlaybackUrl(detail.value?.videoPreviewUrl);
  return first ? [first] : [];
});
/**
 * 证据图 fileId/url -> 本地临时路径。
 * image 标签无法携带 Authorization 头，直连证据流 URL 会 401；
 * 统一经 downloadDisputeEvidence 带鉴权下载（merchant-api 层有模块级缓存），失败留空由占位兜底。
 */
const evidenceLocalSrc = ref<Record<string, string>>({});

function evidenceKey(img: { fileId?: number; url?: string }) {
  return String(img.fileId ?? img.url ?? '');
}

function evidenceSrc(img: { fileId?: number; url?: string }) {
  const key = evidenceKey(img);
  return (key && evidenceLocalSrc.value[key]) || '';
}

async function hydrateEvidenceLocal(seq = detailSeq) {
  const imgs = detail.value?.evidence || [];
  if (!imgs.length) {
    evidenceLocalSrc.value = {};
    return;
  }
  const next: Record<string, string> = {};
  await Promise.all(
    imgs.map(async (img) => {
      const key = evidenceKey(img);
      if (!key) return;
      const local = await downloadDisputeEvidence(img);
      if (local) next[key] = local;
    })
  );
  if (seq !== detailSeq) return;
  evidenceLocalSrc.value = next;
}

function previewEvidence(img: { fileId?: number; url?: string }) {
  const src = evidenceSrc(img);
  if (!src) return;
  const urls = (detail.value?.evidence || []).map((e) => evidenceSrc(e)).filter(Boolean);
  uni.previewImage({ urls: urls.length ? urls : [src], current: src });
}
const canReplyDetail = ref(false);
/** 回复抽屉状态：话术预填直接写 replyText（v-model），发送读同一变量，不经原生弹窗回传。 */
const replyVisible = ref(false);
const replyText = ref('');
const replySending = ref(false);
const replyTicketId = ref('');
const canResolveDetail = ref(false);
const resolving = ref(false);
const claiming = ref(false);
/** 第四轮 B12 队列模式开关（默认关，不改变原处理习惯） */
const queueMode = ref(false);
const queueNext = computed(() =>
  nextDisputeInQueue(list.value, detail.value?.ticketId, isTerminalDispute)
);
const queueProgress = computed(() =>
  disputeQueueProgress(list.value, detail.value?.ticketId, isTerminalDispute)
);

function goQueueNext() {
  const next = queueNext.value;
  if (next) void onDetail(next);
}

/** 队列模式下处理完一条后自动打开下一条；无下一条则关抽屉并提示处理完 */
async function advanceQueueAfterHandled(handledTicketId?: string) {
  // 串单守卫：抽屉已切到另一单时只刷新列表，不关/不顶掉当前单
  if (detailVisible.value && detail.value?.ticketId !== handledTicketId) {
    await load();
    return;
  }
  const next = nextDisputeInQueue(list.value, handledTicketId, isTerminalDispute);
  await load();
  if (next) {
    const fresh = list.value.find((t) => t.ticketId === next.ticketId) || next;
    await onDetail(fresh);
  } else {
    detailVisible.value = false;
    showSuccess('队列已处理完');
  }
}

/**
 * MA-513：录像核验必勾。判据由后端详情下发（与结案闸同源），不用「有无可播地址」反推——
 * 将邑柜 `video_uri` 恒空但台账里有录像，两端判据不同源，猜错后端必 400。
 * `null` = 详情接口失败/未知 ⇒ fail-closed 禁用结案。
 */
const videoReviewRequired = ref<boolean | null>(null);
const videoAckChecked = ref(false);
const canSubmitResolve = computed(() =>
  canSubmitMerchantDisputeResolve({
    videoReviewRequired: videoReviewRequired.value,
    acknowledged: videoAckChecked.value
  })
);
const videoAckLabel = computed(() =>
  videoReviewRequired.value === true
    ? '我已对照上方购物录像核对'
    : '本单无平台录像（柜机录像若可播放，请先核对后再勾选），确认仍结案'
);

const activeTabLabel = computed(() => tabs.find((t) => t.key === activeTab.value)?.label || '');
const listTruncated = computed(
  () => listTotal.value > 0 && list.value.length > 0 && listTotal.value > list.value.length
);

/** MA-567：预签名过期（将邑 TTL 900s）后 video 黑屏——原先无 @error 无提示，只能关抽屉重开。 */
function onVideoError() {
  showError('录像地址已过期，请关闭抽屉后重新打开');
}

onLoad((opt) => {
  const q = (opt || {}) as Record<string, string | undefined>;
  pendingTicketId.value = String(q.ticketId || '').trim();
  pendingSessionId.value = String(q.sessionId || '').trim();
});
onShow(() => load());
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/**
 * 争议结案由运营侧异步处理：列表里还有未结案工单时每 10 秒静默跟进一次，结案即停表。
 * 已翻页 / 详情抽屉打开时不轮询（load() 会重置回第一页，会吞掉翻页结果与打断阅读）。
 */
useAutoRefresh({
  intervalMs: 10_000,
  load,
  shouldContinue: () => list.value.some((t) => !isTerminalDispute(t.status)),
  maxDurationMs: 300_000,
  canRefresh: () =>
    !loading.value && !loadingMore.value && pageIndex.value === 0 && !detailVisible.value
});

function switchTab(key: string) {
  activeTab.value = key;
  // MA-555：切 Tab 先作废旧列表——否则请求在途/失败时旧 Tab 的行会顶着新 Tab 标题显示
  // （商户会把待审工单当成已结案），error-state 也被 !list.length 挡掉永不显示。
  list.value = [];
  listTotal.value = 0;
  loading.value = true;
  load();
}

function isTerminalDispute(status?: string | null) {
  return isTerminalDisputeStatus(status);
}

function canReplyTicket(item: MerchantDisputeTicket | MerchantDisputeDetailView) {
  return canReplyMerchantDispute({ status: item.status, hasReplyPerm: canReply.value });
}

async function refreshDisputesMerchantMe(seq: number): Promise<boolean> {
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return false;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return false;
  if (!me.value) {
    seedMerchantMeDisplayCache(me);
  }
  // R5-A1/B4（B-新3 家族收口漏网）：弱网不可知 ≠「无争议权限」（原分支 navigateBack 踢回）
  if (!meFromServer.value) {
    loading.value = false;
    error.value = '网络异常，暂时无法确认权限，请重试';
    return false;
  }
  return true;
}

function applyDisputesResponse(
  res: MerchantDisputeTicket[] | { items?: MerchantDisputeTicket[]; total?: number }
) {
  const next = applyDisputesFirstPage(res);
  list.value = next.list;
  listTotal.value = next.total;
  pageIndex.value = next.pageIndex;
  hasMore.value = next.hasMore;
}

function denyDisputesAccess() {
  showError('无争议权限');
  uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
}

async function fetchDisputesList(seq: number) {
  const res = await merchantApi.disputes(activeTab.value, 0, PAGE_SIZE);
  if (seq !== loadSeq) return;
  applyDisputesResponse(res);
  await handlePendingSessionId(seq);
  await handlePendingTicketId(seq);
}

async function handlePendingSessionId(seq: number) {
  if (!pendingSessionId.value) return;
  const sid = pendingSessionId.value;
  pendingSessionId.value = '';
  let matched = list.value.filter((t) => t.sessionId === sid);
  // 首屏 PAGE_SIZE 缩小后，深链可能不在第 0 页：有限翻页扫描（对齐 splits）
  for (let p = 1; matched.length === 0 && p < DISPUTES_FOCUS_SCAN_MAX_PAGES && hasMore.value; p++) {
    const res = await merchantApi.disputes(activeTab.value, p, PAGE_SIZE);
    if (seq !== loadSeq) return;
    const next = appendDisputePageItems({
      list: list.value,
      pageIndex: p,
      res,
      pageSize: PAGE_SIZE,
      previousTotal: listTotal.value
    });
    list.value = next.list;
    listTotal.value = next.total;
    pageIndex.value = next.pageIndex;
    hasMore.value = next.hasMore;
    if (!next.appended && !next.hasMore) break;
    matched = list.value.filter((t) => t.sessionId === sid);
  }
  // 深链工单可能已结案/关闭：只扫当前 OPEN 页签会静默落空，依次扫其余页签并切过去
  for (const otherTab of ['RESOLVED', 'CLOSED']) {
    if (matched.length || otherTab === activeTab.value) continue;
    for (let p = 0; p < DISPUTES_FOCUS_SCAN_MAX_PAGES; p++) {
      const res = await merchantApi.disputes(otherTab, p, PAGE_SIZE);
      if (seq !== loadSeq) return;
      const page = appendDisputePageItems({
        list: [] as MerchantDisputeTicket[],
        pageIndex: p,
        res,
        pageSize: PAGE_SIZE,
        previousTotal: 0
      });
      matched = page.list.filter((t) => t.sessionId === sid);
      if (matched.length) {
        activeTab.value = otherTab;
        list.value = page.list;
        listTotal.value = page.total;
        pageIndex.value = page.pageIndex;
        hasMore.value = page.hasMore;
        break;
      }
      if (page.list.length < PAGE_SIZE) break;
    }
  }
  if (matched.length === 1) {
    onDetail(matched[0]);
  } else if (matched.length > 1) {
    list.value = matched;
    listTotal.value = matched.length;
    hasMore.value = false;
  } else {
    showError('未定位到该订单的争议工单，可能尚未生成或已超出可查范围');
  }
}

async function handlePendingTicketId(seq: number) {
  if (!pendingTicketId.value) return;
  const tid = pendingTicketId.value;
  pendingTicketId.value = '';
  let row: MerchantDisputeTicket | MerchantDisputeDetailView | undefined = list.value.find(
    (t) => t.ticketId === tid
  );
  if (!row) {
    try {
      const detailRes = await merchantApi.disputeDetail(tid);
      row = detailRes?.ticket;
    } catch {
      row = undefined;
    }
  }
  // 代际守卫：期间已切 Tab/刷新/手动打开另一单时，迟到的深链打开不得顶掉当前抽屉
  if (seq !== loadSeq) return;
  if (detailVisible.value && detail.value?.ticketId !== tid) return;
  if (row) onDetail(row);
  // ticket 深链未命中不得静默（与 session 深链同口径）：工单可能已删除/无权限/详情接口失败
  else showError('未定位到该争议工单，可能已不存在或超出可查范围');
}

async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const seq = ++loadSeq;
  // 🔴 复位 loadingMore（2026-10-23 第五轮审计）：loadMore 在途时下拉/切 tab/onShow/
  // 轮询触发 load() → seq 递增 → 迟到 loadMore 的 finally 因 seq 错位跳过复位 →
  // loadingMore 永久 true，分页死锁。同 orders/splits 已修模式的第三处漏网。
  loadingMore.value = false;
  if (!(await refreshDisputesMerchantMe(seq))) return;
  if (!canListDisputes.value) {
    denyDisputesAccess();
    return;
  }
  if (!list.value.length) loading.value = true;
  error.value = '';
  try {
    await fetchDisputesList(seq);
  } catch (e) {
    if (seq !== loadSeq) return;
    list.value = [];
    listTotal.value = 0;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function statusText(s?: string) {
  return displayLabel('dispute_status', s, '未知状态');
}

/** 一行一件且金额=柜机价时不再重复写「柜机价」。 */
function showSuggestUnit(it: {
  quantity?: number;
  unitPriceCents?: number;
  lineAmountCents?: number;
}) {
  const unit = Number(it.unitPriceCents || 0);
  if (unit <= 0) return false;
  const qty = Number(it.quantity || 0);
  if (qty <= 1 && Number(it.lineAmountCents || 0) === unit) return false;
  return true;
}

/**
 * 工单号 / 订单号都是客服与商户的**查询凭据**，列表必须与详情页展示同一个完整号。
 * 旧实现截断为前 12 位（W-8），导致「凭列表号查不到工单」——详情页给的是完整 19 位。
 * 此处只做空值兜底，不再截断。
 */
function fullId(id?: string) {
  return emptyDisplay(id, 'order');
}

function formatTime(t?: string) {
  return formatDateTimeShort(t, '暂无');
}

function closeDetail() {
  if (claiming.value || resolving.value) {
    showError('当前工单处理中，请等待完成后再关闭');
    return;
  }
  detailVisible.value = false;
}

async function onDetail(item: MerchantDisputeTicket | MerchantDisputeDetailView) {
  if (!item.ticketId) return;
  // 认领/结案在途锁定当前单：关抽屉打开另一单会让回调串单（合并/关抽屉/队列推进错单）
  if ((claiming.value || resolving.value) && item.ticketId !== detail.value?.ticketId) {
    showError('当前工单处理中，请等待完成后再打开其他工单');
    return;
  }
  const seq = ++detailSeq;
  let apiSlice: Parameters<typeof mergeDisputeDetailRow>[1] = null;
  try {
    const res = await merchantApi.disputeDetail(item.ticketId);
    apiSlice = res;
  } catch {
    // 列表摘要兜底
  }
  // U-F11：期间已打开另一条详情时，本次慢响应直接丢弃，不覆盖 detail/权限/录像判据
  if (seq !== detailSeq) return;
  const row = mergeDisputeDetailRow(item, apiSlice);
  detail.value = row;
  void hydrateEvidenceLocal(seq);
  const perms = resolveDisputeDetailPermissions({
    status: row.status,
    canReplyFromApi: apiSlice?.canReply,
    canResolveFromApi: apiSlice?.canResolve,
    hasReplyPerm: canReply.value,
    hasResolvePerm: canResolve.value
  });
  canReplyDetail.value = perms.canReplyDetail;
  canResolveDetail.value = perms.canResolveDetail;
  // MA-513：判据取详情接口的**顶层**字段（mergeDisputeDetailRow 只合并 api.ticket，顶层字段不进 row）；
  // 详情接口失败 ⇒ null（未知）⇒ fail-closed 禁用结案。
  videoReviewRequired.value = apiSlice ? (apiSlice.videoReviewRequired ?? null) : null;
  videoAckChecked.value = false;
  detailVisible.value = true;
}

async function claimFromDetail() {
  if (!canStartDisputeClaim({ ticketId: detail.value?.ticketId, claiming: claiming.value })) return;
  const ticketId = detail.value!.ticketId!;
  const snapshot = detail.value!;
  claiming.value = true;
  try {
    const ticket = await merchantApi.disputeClaim(ticketId);
    // 回调只合并回捕获的那一单；抽屉已切单时不污染当前单
    if (detail.value?.ticketId === ticketId) {
      detail.value = mergeClaimedDisputeDetail(snapshot, ticket);
    }
    showSuccess('已认领');
    await load();
  } catch (e) {
    showLongError(e, '认领失败');
  } finally {
    claiming.value = false;
  }
}

async function resolveFromDetail(type: MerchantDisputeResolutionType) {
  if (!canStartDisputeResolve({ ticketId: detail.value?.ticketId, resolving: resolving.value }))
    return;
  // 入口捕获 ticketId 并同步锁定：原 resolving 置位在确认弹窗 await 之后，
  // 确认期间关抽屉打开另一单，提交的 handledTicketId 变成新单、body 却是旧单的。
  const handledTicketId = detail.value!.ticketId!;
  resolving.value = true;
  try {
    await resolveFromDetailInner(type, handledTicketId);
  } finally {
    resolving.value = false;
  }
}

async function resolveFromDetailInner(
  type: MerchantDisputeResolutionType,
  handledTicketId: string
) {
  // MA-513：先判门闩再弹确认（按钮已禁用，这里挡深链/竞态；未勾选不该先问「确认结案」再报错）
  // M-3：CONFIRM 必须把识别参考清单与金额摆到确认面，并显式回传 items（后端不再兜底猜清单）。
  const suggested = (detail.value?.suggestedItems || []).filter(
    (it) => it && it.skuId && Number(it.quantity) > 0
  );
  if (type === 'CONFIRM' && !suggested.length) {
    showError('识别参考清单为空，无法按清单结案，请选择免单或维持原账单');
    return;
  }
  const body = buildMerchantDisputeResolveBody({
    resolutionType: type,
    videoReviewRequired: videoReviewRequired.value,
    acknowledged: videoAckChecked.value,
    items: type === 'CONFIRM' ? suggested : undefined
  });
  if (!body) {
    showError(
      videoReviewRequired.value === null
        ? '无法确认本单的录像核验要求，请重新打开详情后再试'
        : '请先勾选录像核验确认'
    );
    return;
  }
  const labels = disputeResolveTypeLabels(displayLabel);
  const confirmItems = suggested.map((it) => {
    const qty = Number(it.quantity || 0);
    const lineAmount = Number(it.lineAmountCents ?? 0) || Number(it.unitPriceCents ?? 0) * qty;
    return {
      name: String(it.skuName || it.skuId || '商品'),
      quantity: qty,
      amountText: fmtMoney(lineAmount)
    };
  });
  const confirmTotal = suggested.reduce((sum, it) => {
    const qty = Number(it.quantity || 0);
    return sum + (Number(it.lineAmountCents ?? 0) || Number(it.unitPriceCents ?? 0) * qty);
  }, 0);
  const billed = detail.value?.billedAmountCents;
  const refunded = Number(detail.value?.refundedAmountCents ?? 0);
  const refundCents = billed != null ? Math.max(0, Number(billed) - refunded) : null;
  const ok = await showConfirm({
    title: labels[type],
    content: merchantDisputeResolveConfirmContent(type, labels[type], {
      items: confirmItems,
      totalText: suggested.length ? fmtMoney(confirmTotal) : undefined,
      refundText: refundCents != null && refundCents > 0 ? fmtMoney(refundCents) : undefined,
      billedText: billed != null ? fmtMoney(billed) : undefined
    })
  });
  if (!ok) return;
  try {
    const res = await merchantApi.disputeResolve(handledTicketId, body);
    showSuccess(res.message || displayLabel('dispute_status', 'RESOLVED'));
    if (queueMode.value) {
      await advanceQueueAfterHandled(handledTicketId);
    } else {
      // 只关捕获的那一单的抽屉；已切单时不误关当前单
      if (detail.value?.ticketId === handledTicketId) detailVisible.value = false;
      await load();
    }
  } catch (e) {
    showLongError(e, '结案失败');
  }
}

function replyFromDetail(templateText?: string) {
  if (!detail.value) return;
  const item = detail.value;
  if (!queueMode.value) detailVisible.value = false;
  void onReply(item, templateText);
}

function goOrderFromDetail() {
  const oid = detail.value?.orderId;
  detailVisible.value = false;
  if (oid) {
    uni.navigateTo({ url: disputeOrderDetailUrl(oid) });
  }
}

async function loadMore() {
  if (!hasMore.value || loadingMore.value || loading.value) return;
  // 接口层审计（2026-10-20）M11：loadMore 也要占 loadSeq——若在飞时用户下拉/切 tab 触发
  // load() 重置列表，旧 loadMore 响应返回后会把第 1 页数据 append 到已重置的列表上。
  const seq = ++loadSeq;
  loadingMore.value = true;
  try {
    const next = pageIndex.value + 1;
    const res = await merchantApi.disputes(activeTab.value, next, PAGE_SIZE);
    if (seq !== loadSeq) return;
    const page = appendDisputePageItems({
      list: list.value,
      pageIndex: next,
      res,
      pageSize: PAGE_SIZE,
      previousTotal: listTotal.value
    });
    list.value = page.list;
    listTotal.value = page.total;
    pageIndex.value = page.pageIndex;
    hasMore.value = page.hasMore;
  } catch (e) {
    if (seq !== loadSeq) return;
    showLongError(e, '加载失败');
  } finally {
    if (seq === loadSeq) loadingMore.value = false;
  }
}

function goDeviceFromDetail() {
  const deviceId = detail.value?.deviceId;
  detailVisible.value = false;
  if (deviceId) {
    uni.navigateTo({ url: disputeDeviceDetailUrl(deviceId) });
  }
}

/** 打开回复抽屉：话术模板预填 replyText，可编辑后发送（不直接发送）。 */
function onReply(item: MerchantDisputeTicket | MerchantDisputeDetailView, templateText?: string) {
  if (!canReply.value) {
    showError(DISPUTE_REPLY_DENIED_MESSAGE);
    return;
  }
  if (replySending.value || !item.ticketId) return;
  replyTicketId.value = item.ticketId;
  replyText.value = templateText || '';
  replyVisible.value = true;
}

function closeReplySheet() {
  if (replySending.value) return;
  replyVisible.value = false;
  replyText.value = '';
  replyTicketId.value = '';
}

async function submitReply() {
  const ticketId = replyTicketId.value;
  const body = replyText.value.trim();
  if (!ticketId || replySending.value) return;
  if (!body) {
    showError(DISPUTE_REPLY_PROMPT.requiredMessage);
    return;
  }
  if (body.length > DISPUTE_REPLY_PROMPT.maxLength) {
    showError(`回复不能超过 ${DISPUTE_REPLY_PROMPT.maxLength} 字`);
    return;
  }
  replySending.value = true;
  try {
    await merchantApi.disputeReply(ticketId, body);
    showSuccess('已回复');
    replyVisible.value = false;
    replyText.value = '';
    replyTicketId.value = '';
    if (queueMode.value && detailVisible.value && detail.value?.ticketId === ticketId) {
      await advanceQueueAfterHandled(ticketId);
    } else {
      await load();
    }
  } catch (e) {
    showLongError(e, '回复失败');
  } finally {
    replySending.value = false;
  }
}
</script>

<style scoped src="./disputes.page.css"></style>
