<template>
  <view class="page">
    <app-nav-bar title="故障报修" />
    <view class="page-body">
      <view class="hero">
        <text class="hero-sub">柜机异常？提交后运营会尽快处理</text>
      </view>

      <view class="card">
        <text class="field-label">问题类型</text>
        <view class="issue-grid">
          <view
            v-for="item in issueOptions"
            role="button"
            :key="item.value"
            class="issue-chip"
            :class="{ active: issueType === item.value }"
            @click="issueType = item.value"
          >
            {{ item.label }}
          </view>
        </view>

        <text class="field-label">补充说明（选填）</text>
        <textarea
          v-model="description"
          class="textarea"
          maxlength="200"
          placeholder="描述具体情况，便于快速处理"
        />
        <text class="counter">{{ description.length }}/200</text>

        <text class="field-label">联系电话（选填）</text>
        <input
          class="input"
          type="number"
          maxlength="11"
          :value="contactPhone"
          placeholder="方便运营回访，默认用登录手机号"
          @input="contactPhone = eventInputValue($event)"
        />

        <!-- 2026-12-14 用户拍板「以意见反馈为准」：字段顺序与提交按钮位置对齐反馈页，
             柜机编号（必填）收到最后，并保留自动带入 + 扫码识别，不必手输 20 位编号 -->
        <text class="field-label">柜机编号</text>
        <view class="device-pick">
          <input
            class="input device-input"
            :value="deviceId"
            :placeholder="deviceHint"
            type="text"
            :adjust-position="true"
            @input="onDeviceInput"
          />
          <view
            class="device-scan"
            role="button"
            aria-label="扫码识别柜机编号"
            @click="onScanDevice"
            >扫码</view
          >
        </view>
        <text v-if="deviceId && deviceId === recentDeviceId" class="device-note"
          >已自动带入最近使用的柜机{{
            recentDeviceName ? `「${recentDeviceName}」` : ''
          }}，扫柜门上的码可更换</text
        >

        <app-button
          aria-label="提交报修"
          :loading="submitting && !submitted"
          :disabled="submitting || submitted"
          :label="submitted ? '已提交' : submitting ? '提交中…' : '提交报修'"
          @click="onSubmit"
        />
        <text v-if="err" class="err">{{ err }}</text>
      </view>

      <view class="tip-card">
        <text class="tip-title">处理说明</text>
        <text class="tip-body"
          >提交后运营通常在营业时间内跟进；紧急情况可拨打帮助中心客服热线。</text
        >
        <text role="button" class="tip-link app-link-chevron" @click="goHelp">查看帮助中心</text>
      </view>

      <!-- V666 我的报修：状态/处理结果/撤回（此前提交后无处跟踪） -->
      <view class="card mine-card">
        <text class="field-label">我的报修</text>
        <text v-if="mineLoading && !myReports.length" class="mine-note">加载中…</text>
        <text v-else-if="mineError" class="mine-note">{{ mineError }}</text>
        <text v-else-if="!myReports.length" class="mine-note"
          >暂无报修记录，提交后可在这里查看处理进度</text
        >
        <text v-if="locateReportId && !locateFound && mineLoaded && !mineError" class="mine-note"
          >未在报修记录中找到该条，可能已超出显示范围</text
        >
        <view
          v-for="item in myReports"
          :key="item.reportId"
          :id="String(item.reportId) === locateReportId ? 'locate-fault-report' : undefined"
          class="mine-item"
          :class="{ located: String(item.reportId) === locateReportId }"
        >
          <view class="mine-head">
            <text class="mine-type">{{ item.issueTypeLabel || issueLabel(item.issueType) }}</text>
            <text class="mine-status">{{ item.statusLabel || statusLabel(item.status) }}</text>
          </view>
          <text class="mine-meta">柜机编号 {{ item.deviceId }}</text>
          <text v-if="item.description" class="mine-meta">{{ item.description }}</text>
          <text v-if="item.createdAt" class="mine-meta"
            >提交于 {{ formatTime(item.createdAt) }}</text
          >
          <text v-if="item.handleNote" class="mine-result">处理结果：{{ item.handleNote }}</text>
          <text v-if="item.handledAt" class="mine-meta"
            >处理于 {{ formatTime(item.handledAt) }}</text
          >
          <app-button
            v-if="item.status === 'PENDING'"
            variant="ghost"
            label="撤回报修"
            :loading="withdrawingId === String(item.reportId)"
            @click="onWithdraw(item)"
          />
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onShow } from '@dcloudio/uni-app';
import { showConfirm, showError, showLongError, showSuccess } from '@/utils/notify';
import { computed, ref } from 'vue';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { scrollToLocateAnchor } from '@/utils/locate-record';

import { consumerApi, ensureConsumerAuth } from '@/utils/consumer-api';
import { eventInputValue, readDomFieldValue } from '@/utils/form-bind';
import { safeScanCodeWithReason, scanCodeErrorMessage } from '@aicabinet/shared-uni/safe-uni-call';
import { parseCabinetScan } from '@aicabinet/shared-uni/qrcode';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import { clearPendingSubmitAttempt, resolvePendingSubmitKey } from '@/utils/pending-submit';

type MyFaultReport = Awaited<ReturnType<typeof consumerApi.listMyFaultReports>>[number];

const deviceId = ref('');
/** 最近使用的柜机（扫码/开门流程写入），用于自动带入与提示 */
const recentDeviceId = ref('');
const recentDeviceName = ref('');

const deviceHint = computed(() =>
  deviceId.value ? '可修改，或点「扫码」重扫' : '扫码识别，或手动输入'
);
const issueType = ref('DOOR_OPEN');
const description = ref('');
const contactPhone = ref('');
const submitting = ref(false);
/** 成功后锁死本页提交（直至返回）：原先 finally 在 navigateBack 前 800ms
 *  窗口内先解锁，连点可重复报修（2026-12-27 P1）。V672 后端幂等键已补，
 *  杀进程重进同指纹重试复用同键走后端回放。 */
const submitted = ref(false);
const err = ref('');

/** 选项来自字典 device_fault_issue（运营可在后台字典管理调整） */
const issueOptions = computed(() => dictOptions('device_fault_issue'));

const myReports = ref<MyFaultReport[]>([]);
const mineLoading = ref(false);
const mineLoaded = ref(false);
const mineError = ref('');
const withdrawingId = ref('');
const locateReportId = ref('');
const locateFound = computed(
  () =>
    !!locateReportId.value &&
    myReports.value.some((r) => String(r.reportId) === locateReportId.value)
);

function issueLabel(t?: string) {
  return displayLabel('device_fault_issue', t, '其他');
}
function statusLabel(s?: string) {
  return displayLabel('device_fault_report_status', s, '—');
}
function formatTime(t?: string) {
  return formatDateTimeMinute(t, '');
}

async function loadMine() {
  if (mineLoading.value) return;
  mineLoading.value = true;
  try {
    const ok = await ensureConsumerAuth();
    if (!ok) {
      mineError.value = '登录后可查看报修进度';
      return;
    }
    myReports.value = await consumerApi.listMyFaultReports();
    mineLoaded.value = true;
    mineError.value = '';
    if (locateFound.value) scrollToLocateAnchor('locate-fault-report');
  } catch (e) {
    mineError.value = e instanceof Error ? e.message : '报修记录加载失败';
  } finally {
    mineLoading.value = false;
  }
}

async function onWithdraw(item: MyFaultReport) {
  const id = String(item.reportId);
  if (!id || withdrawingId.value || item.status !== 'PENDING') return;
  // 中危 48：确认前同步占位
  withdrawingId.value = id;
  try {
    const confirmed = await showConfirm({
      title: '撤回报修',
      content: '确认撤回这条报修？撤回后运营将不再跟进，如故障仍在可重新提交。',
      confirmText: '确认撤回'
    });
    if (!confirmed) return;
    await consumerApi.withdrawFaultReport(id);
    showSuccess('报修已撤回');
    await loadMine();
  } catch (e) {
    showLongError(e, '撤回失败');
    await loadMine();
  } finally {
    withdrawingId.value = '';
  }
}

onShow(() => {
  void loadMine();
});

onLoad((opts) => {
  locateReportId.value = String(opts?.reportId || '');
  const fromQuery = (opts?.deviceId as string) || '';
  const fromStorage = String(uni.getStorageSync('last_device_id') || '');
  recentDeviceId.value = fromStorage;
  recentDeviceName.value = String(uni.getStorageSync('last_device_name') || '');

  deviceId.value = fromQuery || fromStorage || '';
});

/** 扫码识别柜机编号（与首页开门扫码同一条链路），失败按取消/拒权/非柜机码分别提示 */
async function onScanDevice() {
  const outcome = await safeScanCodeWithReason();
  const raw = String(outcome.result || '').trim();
  if (!raw) {
    showError(scanCodeErrorMessage(outcome));
    return;
  }
  const parsed = parseCabinetScan(raw);
  if (!parsed.deviceId) {
    showError('无法识别柜机二维码，请对准柜门上的专用码，或手动输入柜机编号');
    return;
  }
  deviceId.value = parsed.deviceId;
  showSuccess('已识别柜机编号');
}

function onDeviceInput(e: unknown) {
  deviceId.value = eventInputValue(e);
}

function goHelp() {
  uni.navigateTo({ url: '/pages/help/help' });
}

function onSubmit() {
  let id = deviceId.value.trim().toUpperCase();
  if (!id) id = readDomFieldValue('input', '.device-input').toUpperCase();
  deviceId.value = id;
  if (!id) {
    err.value = '请输入柜机编号';
    return;
  }
  if (!/^(?:EG[0-9]{12}|[0-9]{6,12})$/.test(id)) {
    // 2026-10-16 编号规则定稿 EG+12 位：只认 EG 标准形态与纯数字 legacy（CAB-* 夹具不再认可）。
    err.value = '柜机编号格式不正确，请核对柜门上的编号后重试';
    return;
  }
  const phone = contactPhone.value.trim();
  if (phone && !/^1\d{10}$/.test(phone)) {
    err.value = '联系电话需为11位手机号';
    return;
  }
  if (submitting.value || submitted.value) return;
  // V672 后端幂等键：键+指纹落盘，传输未知/杀进程重进同指纹重试复用同键
  // 走后端回放原单；改柜机/类型/描述即新意图生成新键。
  const fingerprint = JSON.stringify({
    deviceId: id,
    issueType: issueType.value,
    description: description.value.trim(),
    contactPhone: phone
  });
  const pendingKey = 'consumer_pending_fault_report';
  let idempotencyKey = '';
  submitting.value = true;
  err.value = '';
  ensureConsumerAuth()
    .then(async (ok) => {
      if (!ok) {
        submitting.value = false;
        uni.navigateTo({
          url:
            '/pages/login/login?redirect=' +
            encodeURIComponent(
              '/pages/report/report' +
                (locateReportId.value
                  ? `?reportId=${encodeURIComponent(locateReportId.value)}`
                  : deviceId.value
                    ? `?deviceId=${encodeURIComponent(deviceId.value)}`
                    : '')
            )
        });
        return;
      }
      try {
        idempotencyKey = resolvePendingSubmitKey(pendingKey, fingerprint, 'fault-report') || '';
        if (!idempotencyKey) {
          err.value = '本地保存失败，无法安全提交报修，请清理存储空间后重试';
          return;
        }
        const res = await consumerApi.reportDeviceFault(id, {
          issueType: issueType.value,
          description: description.value.trim() || undefined,
          contactPhone: phone || undefined,
          idempotencyKey
        });
        clearPendingSubmitAttempt(pendingKey, idempotencyKey);
        submitted.value = true;
        showSuccess(res.message || '已提交');
        // 深链直达时页面栈可能只有本页，navigateBack 会失败且 submitted 已锁死，须回首页兜底。
        setTimeout(
          () =>
            uni.navigateBack({
              fail: () => uni.switchTab({ url: '/pages/index/index' })
            }),
          800
        );
      } catch (e) {
        const unknown = isRetriableMpTransportError(e);
        if (!unknown && idempotencyKey) {
          clearPendingSubmitAttempt(pendingKey, idempotencyKey);
        }
        err.value = unknown
          ? '提交结果尚未确认，请勿改内容直接重试，系统会核对原报修'
          : e instanceof Error
            ? e.message
            : '提交失败';
        if (unknown) void loadMine();
      } finally {
        // 成功后不解锁：保持禁用直至页面返回，堵住 800ms 窗口内重复提交。
        if (!submitted.value) submitting.value = false;
      }
    })
    .catch((e) => {
      // ensureConsumerAuth 自身 reject（如 wx.login 内部异常）不能吞掉，否则 submitting 永卡 true（审计 M1）
      err.value = e instanceof Error ? e.message : '提交失败';
      submitting.value = false;
    });
}
</script>

<style scoped>
.page {
  min-height: 100%;
  background: var(--card-bg);
  padding: 0;
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.hero {
  padding: var(--gap-sm) var(--gap-xs) var(--gap-md);
}
.hero-title {
  font-size: var(--font-size-h2);
  font-weight: 700;
  color: var(--color-text-primary);
  display: block;
}
.hero-sub {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  margin-top: var(--gap-xs);
  display: block;
}
.card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-lg);
}
.field-label {
  font-size: var(--font-size-body);
  color: var(--text-muted);
  display: block;
  margin-bottom: 12rpx;
  margin-top: var(--gap-xs);
}
.input {
  width: 100%;
  height: 88rpx;
  line-height: 88rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: 0 var(--page-gutter);
  font-size: var(--font-size-lg);
  font-family: var(--app-font);
  font-weight: 500;
  color: var(--text-primary);
  box-sizing: border-box;
  margin-bottom: var(--gap-sm);
}
/* 柜机编号：输入框 + 扫码按钮一行（按钮 88rpx 见方，满足热区阈值） */
.device-pick {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  margin-bottom: var(--gap-xs);
}
.device-input {
  flex: 1;
  min-width: 0;
  width: auto;
  margin-bottom: 0;
}
.device-scan {
  flex-shrink: 0;
  min-width: 88rpx;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0 var(--gap-sm);
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  color: var(--brand);
  font-size: var(--font-size-body);
  font-weight: 600;
}
.device-note {
  display: block;
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.issue-grid {
  display: flex;
  flex-wrap: wrap;
  /* 2026-12-14 用户拍板：筛选胶囊等分——与意见反馈同口径，4 个类型各占 1/4 */
  gap: var(--gap-xs);
  margin-bottom: 20rpx;
}
.issue-chip {
  flex: 1 1 calc(25% - 6rpx);
  min-width: 88rpx;
  /* 2026-12-14 热区可证：四等分类型胶囊补最小高度 */
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  text-align: center;
  padding: 14rpx 0;
  border-radius: var(--radius-card);
  background: var(--page-bg);
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
/* 最后一行只剩一个时不要被 flex-grow 拉成整行（实测 5 项时「其他」撑满 334） */
.issue-chip:last-child:nth-child(4n + 1) {
  flex-grow: 0;
}
.issue-chip.active {
  background: var(--brand-soft);
  color: var(--brand);
  font-weight: 600;
}
.textarea {
  width: 100%;
  min-height: 160rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: 20rpx var(--page-gutter);
  font-size: var(--font-size-md);
  box-sizing: border-box;
  margin-bottom: var(--gap-xs);
}
.counter {
  display: block;
  text-align: right;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin-bottom: 20rpx;
}
.tip-card {
  margin-top: var(--gap-xs);
  padding: var(--gap-md);
  border-radius: var(--radius-card);
  background: var(--page-bg);
}
.tip-title {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 650;
  color: var(--text-primary);
}
.tip-body {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.5;
}
.tip-link {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-caption);
  color: var(--brand);
  font-weight: 600;
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.btn-hover {
  opacity: 0.85;
}
.mine-card {
  margin-top: var(--gap-xs);
}
.mine-note {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  padding: var(--gap-xs) 0;
}
.mine-item {
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--page-bg);
}
.mine-item.located {
  background: var(--brand-soft);
  border-radius: var(--radius-control);
  padding-left: var(--gap-xs);
  padding-right: var(--gap-xs);
}
.mine-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.mine-type {
  font-size: var(--font-size-body);
  font-weight: 600;
  color: var(--text-primary);
}
.mine-status {
  font-size: var(--font-size-caption);
  color: var(--brand);
  font-weight: 600;
}
.mine-meta {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.mine-result {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  color: var(--text-primary);
}
.err {
  color: var(--color-danger);
  font-size: var(--font-size-body);
  display: block;
  margin-top: var(--gap-sm);
  text-align: center;
}
</style>
