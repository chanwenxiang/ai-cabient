<template>
  <view class="page">
    <app-nav-bar title="微信提醒" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="intro">
        <text class="intro-title">通知设置</text>
        <text class="intro-desc"
          >两类通知互不重复：服务号收经营日报/提现结果，小程序只收柜机异常提醒。</text
        >
      </view>

      <view class="card">
        <view class="row">
          <text class="field-label">小程序微信绑定</text>
          <text class="status-val">{{ bindLabel }}</text>
        </view>
        <text class="section-desc"
          >仅用于柜机离线、停售等设备异常提醒（微信订阅消息）；日报与提现结果走服务号，与此无关。</text
        >
        <view v-if="isMpWeixin && wxBound === null" class="actions bind-actions">
          <view class="bind-action">
            <app-button
              variant="outline"
              block
              :loading="statusLoading"
              label="重试"
              @click="loadNotifyStatus"
            />
          </view>
        </view>
        <view v-else-if="isMpWeixin && subscribeReady" class="actions bind-actions">
          <view class="bind-action">
            <app-button
              variant="soft"
              block
              :loading="notifyBusy"
              :label="wxBound ? '重新绑定' : '开启提醒'"
              @click="onBindWx"
            />
          </view>
          <!-- 2026-12-09 CB-085：解绑入口（openId 唯一约束会锁死换号，必须可自助解绑） -->
          <view v-if="wxBound" class="bind-action">
            <app-button
              variant="outline"
              block
              :loading="notifyBusy"
              label="解除绑定"
              @click="onUnbindWx"
            />
          </view>
        </view>
        <text v-else-if="!isMpWeixin" class="hint">仅微信小程序可开启推送</text>
        <text v-else-if="!subscribeReady" class="hint">未配置订阅模板，暂不能推送</text>
      </view>

      <!-- 服务号卡：改前是「左侧文案 + 右侧竖排按钮」的左右结构，长文案被按钮挤成参差换行；
           改为与上面同构的「标题行 + 全文说明 + 标签 + 底部双按钮」。 -->
      <view
        v-if="isMpWeixin && (officialConfigured || officialLoadFailed)"
        class="card official-card"
      >
        <view class="row">
          <text class="field-label">服务号通知</text>
          <text class="status-val">{{
            officialBound === null ? '状态未知' : officialBound ? '已绑定' : '未绑定'
          }}</text>
        </view>
        <text class="section-desc"
          >经营日报（含低库存/临期汇总）、提现成功与失败、争议结果发送到服务号，点击可回小程序。</text
        >
        <view class="official-types">
          <text>经营日报</text>
          <text>提现结果</text>
        </view>
        <view v-if="officialBound === null" class="actions bind-actions">
          <view class="bind-action">
            <app-button
              variant="outline"
              block
              :loading="statusLoading"
              label="重试"
              @click="loadNotifyStatus"
            />
          </view>
        </view>
        <view v-else class="actions bind-actions">
          <view class="bind-action">
            <app-button
              variant="soft"
              block
              :loading="officialBusy"
              :label="officialBound ? '重新绑定' : '去绑定'"
              @click="onOfficialBind"
            />
          </view>
          <view v-if="officialBound" class="bind-action">
            <app-button
              variant="outline"
              block
              :loading="officialBusy"
              label="解除绑定"
              @click="onUnbindOfficial"
            />
          </view>
        </view>
      </view>

      <view v-if="subscribeReady" class="card">
        <text class="field-label">设备与待办提醒</text>
        <text class="section-desc"
          >小程序订阅消息按次发送；其余提醒走服务号或站内待办，不在此列。</text
        >
        <view class="notify-types">
          <view v-for="t in alertTypeOptions" :key="t.value" class="notify-type">
            <switch
              :checked="enabledTypes.includes(t.value)"
              :disabled="notifyBusy"
              color="var(--brand)"
              :aria-label="t.label"
              @change="(e) => onToggleType(t.value, switchEnabled(e))"
            />
            <text>{{ t.label }}</text>
          </view>
        </view>
        <text v-if="!prefsLoaded" class="hint">提醒偏好尚未加载成功，保存已禁用，请先重试加载</text>
        <view class="actions">
          <app-button
            v-if="!prefsLoaded"
            variant="outline"
            block
            :loading="statusLoading"
            label="重试加载偏好"
            @click="loadNotifyStatus"
          />
          <app-button
            v-else
            variant="primary"
            block
            :loading="notifyBusy"
            label="保存"
            @click="onSaveSubscribe"
          />
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onShow } from '@dcloudio/uni-app';
import {
  hasSubscribeTemplates,
  MERCHANT_ALERT_TYPES,
  requestMerchantSubscribe,
  wxLoginCode,
  showError,
  showSuccess,
  showConfirm,
  showLongError,
  showSubscribeFeedback,
  showSubscribeFeedbackWithGuide,
  subscribeFeedbackText,
  type SubscribeRequestResult
} from '@/utils/notify';
import { isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { seedMerchantMeDisplayCache, useMerchantMe } from '@/composables/useMerchantMe';
import { loadMerchantFlags, merchantSubscribeTemplateId } from '@/utils/merchant-config';

const { me, refresh: refreshMe } = useMerchantMe();
const notifyBusy = ref(false);
const officialConfigured = ref(false);
/** null = 状态未知（未加载/接口失败），不得伪装「未绑定」引导重复绑定。 */
const officialBound = ref<boolean | null>(null);
const officialLoadFailed = ref(false);
const officialBusy = ref(false);
const wxBound = ref<boolean | null>(null);
const statusLoading = ref(false);
const enabledTypes = ref<string[]>([]);
// MA-R3-2：后端订阅是全量替换，偏好未成功加载时禁止提交（否则 [] = 关停全部告警）
const prefsLoaded = ref(false);
/** 未保存的开关编辑：onShow 重拉不得覆盖（去服务号绑定页回来编辑丢失）。 */
const prefsDirty = ref(false);
const alertTypeOptions = MERCHANT_ALERT_TYPES;
const runtimeSubscribeTmplId = ref('');
const subscribeReady = computed(() => hasSubscribeTemplates(subscribeTmplIds()));
/** 编译期平台判定，替代已弃用的 getSystemInfoSync().uniPlatform 运行时探测。 */
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
const bindLabel = computed(() =>
  wxBound.value === null ? '状态未知' : wxBound.value ? '已绑定' : '未绑定'
);

function subscribeTmplIds(): string[] {
  const id = (runtimeSubscribeTmplId.value || '').trim();
  return id ? [id] : [];
}

/** 后端回的未知/已下线类型不回填：保存时原样带回可能被后端整单拒绝，开关也无处展示。 */
function knownTypes(types?: string[] | null): string[] {
  const allowed = new Set<string>(alertTypeOptions.map((t) => t.value));
  return [...new Set((types || []).filter((t) => allowed.has(t)))];
}

function onToggleType(type: string, on: boolean) {
  if (notifyBusy.value) return;
  const set = new Set(enabledTypes.value);
  if (on) set.add(type);
  else set.delete(type);
  enabledTypes.value = [...set];
  prefsDirty.value = true;
}

function switchEnabled(e: unknown) {
  const ev = e as { detail?: { value?: boolean } };
  return !!ev?.detail?.value;
}

async function onBindWx() {
  if (notifyBusy.value) return;
  if (wxBound.value === null) {
    showError('绑定状态未知，请重试确认后再操作');
    return;
  }
  if (!isMpWeixin) {
    showError('请在微信小程序中开启提醒');
    return;
  }
  if (!subscribeReady.value) {
    showError('未配置订阅模板，无法开启推送');
    return;
  }
  notifyBusy.value = true;
  let subscribe: SubscribeRequestResult | null = null;
  try {
    subscribe = await requestMerchantSubscribe(subscribeTmplIds());
    const code = await wxLoginCode();
    const prefs = await merchantApi.notifyWxBind(code);
    wxBound.value = !!prefs.wxBound;
    // 未保存的开关编辑不被绑定回包覆盖；无脏编辑才同步服务端偏好
    if (!prefsDirty.value) enabledTypes.value = knownTypes(prefs.enabledAlertTypes);
    prefsLoaded.value = true;
    if (subscribe.status === 'ok') showSubscribeFeedback(subscribe, '微信提醒已绑定');
    else showSubscribeFeedbackWithGuide(subscribe, '微信提醒已绑定');
  } catch (e) {
    const reason = e instanceof Error ? e.message : '绑定失败';
    if (subscribe) showLongError(`${subscribeFeedbackText(subscribe)}；${reason}`, '绑定失败');
    else showError(reason);
  } finally {
    notifyBusy.value = false;
  }
}

/** 2026-12-09 CB-085：解绑小程序提醒——二次确认，清 openId 与订阅偏好。 */
async function onUnbindWx() {
  if (!isMpWeixin || notifyBusy.value) return;
  const ok = await showConfirm({
    title: '解除小程序绑定',
    content: '解绑后将不再收到柜机异常提醒，已保存的提醒偏好也会清除。确定解绑吗？',
    confirmText: '解除绑定'
  });
  if (!ok) return;
  notifyBusy.value = true;
  try {
    const prefs = await merchantApi.notifyWxUnbind();
    wxBound.value = !!prefs.wxBound;
    enabledTypes.value = knownTypes(prefs.enabledAlertTypes);
    prefsDirty.value = false;
    prefsLoaded.value = true;
    showSuccess('已解除小程序绑定');
  } catch (e) {
    showLongError(e, '解绑失败');
  } finally {
    notifyBusy.value = false;
  }
}

/** 2026-12-09 CB-085：解绑服务号通知——二次确认。 */
async function onUnbindOfficial() {
  if (officialBusy.value) return;
  const ok = await showConfirm({
    title: '解除服务号绑定',
    content: '解绑后经营日报、提现结果与争议结果将不再推送到服务号。确定解绑吗？',
    confirmText: '解除绑定'
  });
  if (!ok) return;
  officialBusy.value = true;
  try {
    await merchantApi.notifyOfficialAccountUnbind();
    officialBound.value = false;
    showSuccess('已解除服务号绑定');
  } catch (e) {
    showLongError(e, '解绑失败');
  } finally {
    officialBusy.value = false;
  }
}

async function onOfficialBind() {
  if (officialBound.value === null) {
    showError('绑定状态未知，请重试确认后再操作');
    return;
  }
  if (!isMpWeixin || officialBusy.value) return;
  officialBusy.value = true;
  try {
    const ticket = await merchantApi.notifyOfficialAccountBindTicket();
    // openUrl = 服务端指定的实际打开地址（同域桥接页先种 nonce Cookie 再 302 授权；
    // 直接开 authorizeUrl 会因 wx.request/web-view Cookie 隔离导致回调必失败，2026-12-02 P1）
    const openUrl = ticket?.openUrl || ticket?.authorizeUrl;
    if (!openUrl) {
      showError('服务号授权地址获取失败');
      return;
    }
    uni.navigateTo({
      url: '/pages/notify/official-account-bind?url=' + encodeURIComponent(openUrl)
    });
  } catch (e) {
    showLongError(e, '服务号绑定失败');
  } finally {
    officialBusy.value = false;
  }
}

async function onSaveSubscribe() {
  if (notifyBusy.value) return;
  // MA-R3-2：后端是全量替换（既有偏好统一关闭，再按本次勾选重建）。偏好未成功加载时提交 []
  // 会静默关停商户全部告警订阅 ⇒ 未加载成功一律不提交。
  if (!prefsLoaded.value) {
    showError('提醒偏好尚未加载成功，请先点重试加载偏好');
    return;
  }
  notifyBusy.value = true;
  let subscribe: SubscribeRequestResult | null = null;
  const typesToSave = knownTypes(enabledTypes.value);
  try {
    // 全部关闭时不请求订阅授权（弹了也无提醒可发），文案也不得报「已开启」
    if (isMpWeixin && typesToSave.length) {
      subscribe = await requestMerchantSubscribe(subscribeTmplIds());
    }
    const prefs = await merchantApi.notifySubscribe(typesToSave);
    enabledTypes.value = knownTypes(prefs.enabledAlertTypes);
    prefsDirty.value = false;
    prefsLoaded.value = true;
    if (!typesToSave.length) {
      showSuccess('偏好已保存，提醒已全部关闭');
    } else if (!isMpWeixin) {
      showSuccess('偏好已保存（推送请在微信小程序开启）');
    } else if (wxBound.value !== true) {
      showSuccess('偏好已保存，请先绑定微信后才能收到提醒');
    } else if (subscribe?.status === 'ok') {
      showSubscribeFeedback(subscribe, '提醒已开启，偏好已保存');
    } else if (subscribe) {
      showSubscribeFeedbackWithGuide(subscribe, '提醒已开启，偏好已保存');
    } else {
      showSuccess('偏好已保存');
    }
  } catch (e) {
    const reason = e instanceof Error ? e.message : '保存失败';
    if (subscribe) showLongError(`${subscribeFeedbackText(subscribe)}；${reason}`, '保存失败');
    else showError(reason);
  } finally {
    notifyBusy.value = false;
  }
}

onShow(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
  }
  await loadMerchantFlags({ refresh: true });
  runtimeSubscribeTmplId.value = merchantSubscribeTemplateId();
  await loadNotifyStatus();
});

async function loadNotifyStatus() {
  if (statusLoading.value) return;
  statusLoading.value = true;
  try {
    // MA-R3-2：两接口分别落地——任一失败不连累另一个（原先 Promise.all 一失败就整块丢弃，
    // 偏好停在 []，此时点「保存」会把 [] 当「关闭全部提醒」提交）。
    const [prefsRes, officialRes] = await Promise.allSettled([
      merchantApi.notifyPrefs(),
      merchantApi.notifyOfficialAccountStatus()
    ]);
    if (prefsRes.status === 'fulfilled') {
      wxBound.value = !!prefsRes.value.wxBound;
      if (!prefsDirty.value) enabledTypes.value = knownTypes(prefsRes.value.enabledAlertTypes);
      prefsLoaded.value = true;
    } else {
      // 失败保持未知态（null），不回落「未绑定」；已确认过的值也不被一次抖动抹掉。
      if (!prefsLoaded.value) wxBound.value = null;
      prefsLoaded.value = false;
      showError('提醒偏好加载失败，绑定状态未知，请重试');
    }
    if (officialRes.status === 'fulfilled') {
      officialConfigured.value = !!officialRes.value?.configured;
      officialBound.value = !!officialRes.value?.bound;
      officialLoadFailed.value = false;
    } else if (officialBound.value === null) {
      officialLoadFailed.value = true;
    }
  } finally {
    statusLoading.value = false;
  }
}
</script>

<style scoped src="./notify.page.css"></style>
