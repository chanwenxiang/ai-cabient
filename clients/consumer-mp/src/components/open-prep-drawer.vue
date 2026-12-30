<template>
  <view role="button" aria-label="关闭" class="drawer-mask" @click="onCancel">
    <view class="drawer-panel" role="dialog" aria-label="开通引导" @click.stop>
      <view class="drawer-handle" />
      <!-- 支付宝免密暂未开通，标题不得以「开通」为开门前提（与下方 drawer-sub 同口径） -->
      <!-- #ifdef MP-ALIPAY -->
      <text class="drawer-title">余额预授权开门</text>
      <!-- #endif -->
      <!-- #ifndef MP-ALIPAY -->
      <text class="drawer-title">开通后即可开门</text>
      <!-- #endif -->
      <!--
        V326（CB-014）：**已去掉消费者实名一步**。
        竞品口径：友宝/美智微/哈哈零兽/小麦便利/丰e足食 五家消费者流程都是
        「扫码 → 开门 → 拿货 → 关门自动扣款」，厂商写的是「支付授权 / 确认用户身份（=识别账号）」，
        **没有一家要消费者填身份证**。多一步表单就是一道流失点。
        官方依据：《微信支付分用户服务协议》2.3 —— 平台只返「是否可以使用服务的结果」，
        不含身份信息与分值 ⇒ 商家侧实名既无必要也越界。
        ⚠️ 商家侧实名**保留**（WithdrawEligibilityService，提现合规），与消费者无关。
      -->
      <!-- 2026-12-24：支付宝免密未开通，支付宝端不得以「开通免密」为开门前提表述 -->
      <!-- #ifdef MP-ALIPAY -->
      <text class="drawer-sub">支付宝免密暂未开通，当前使用余额预授权开门</text>
      <!-- #endif -->
      <!-- #ifndef MP-ALIPAY -->
      <text class="drawer-sub">首次使用需开通免密支付，或使用余额预授权开门</text>
      <!-- #endif -->

      <view class="prep-steps">
        <view class="prep-step" :class="{ done: payReady, active: !payReady }">
          <view class="prep-dot">{{ payReady ? '✓' : '1' }}</view>
          <!-- #ifdef MP-ALIPAY -->
          <text>余额预授权</text>
          <!-- #endif -->
          <!-- #ifndef MP-ALIPAY -->
          <text>开通免密或余额预授权</text>
          <!-- #endif -->
        </view>
      </view>

      <view v-if="!payReady" class="drawer-body">
        <text class="drawer-desc">{{ payDesc }}</text>
        <!-- 微信端没有支付宝渠道（2026-12-09 F5）：整块渠道选择器不出现，直接按微信支付分/余额走。 -->
        <!-- #ifndef MP-WEIXIN -->
        <view v-if="!entryChannel" class="channel-pick">
          <text class="field-label">本次扫码渠道</text>
          <view class="channel-chips">
            <!-- #ifndef MP-ALIPAY -->
            <text
              role="button"
              class="channel-chip"
              :class="{ on: pickedChannel === 'WECHAT' }"
              @click="pickedChannel = 'WECHAT'"
              >微信</text
            >
            <!-- #endif -->
            <text
              role="button"
              class="channel-chip"
              :class="{ on: pickedChannel === 'ALIPAY' }"
              @click="pickedChannel = 'ALIPAY'"
              >支付宝</text
            >
          </view>
        </view>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <view v-if="showWechatSign" class="btn-slot">
          <app-button
            :loading="busy"
            :disabled="busy"
            :label="busy ? '开通中…' : '开通微信支付分'"
            @click="onSignPayScore"
          />
        </view>
        <!-- #endif -->
        <!--
          2026-12-10 §22 P3：签约按钮从 `#ifndef MP-WEIXIN`（支付宝端 + H5）收窄为 `#ifdef H5`
          （仅开发/演示用）—— 与 §15 verify.vue 同口径：芝麻先享尚未开通，支付宝端不暴露一个
          点了只会报错的入口，改为由 payDesc 给一行如实说明。
        -->
        <!-- #ifdef H5 -->
        <view v-if="showAlipaySign" class="btn-slot">
          <app-button
            variant="alipay"
            :loading="busy"
            :disabled="busy"
            :label="busy ? '开通中…' : '开通支付宝免密'"
            @click="onSignAlipay"
          />
        </view>
        <!-- #endif -->
        <view class="fallback-block">
          <text class="fallback-title">或使用余额开门</text>
          <view class="balance-row">
            <text>可用余额</text>
            <text class="balance-val">{{ balanceYuan }}</text>
          </view>
          <text v-if="frozenYuan !== '¥0.00'" class="balance-sub"
            >含冻结 {{ frozenYuan }}（开门预授权等）</text
          >
          <text class="balance-warning">{{
            balanceInsufficient ? balanceInsufficientText : payReadyHintText
          }}</text>
          <!-- #ifndef MP-ALIPAY -->
          <view v-if="wechatPayLive || (devTools && wechatRechargeEnabled)" class="btn-slot">
            <app-button
              variant="wechat"
              :loading="busy"
              :disabled="busy"
              :label="
                busy
                  ? '处理中…'
                  : wechatPayLive
                    ? `微信支付充值 ¥${quickRechargeYuan}`
                    : `微信充值 ¥${quickRechargeYuan}`
              "
              @click="onWeChatRecharge"
            />
          </view>
          <!-- #endif -->
          <!-- A6：支付宝端已有支付宝充值按钮时不重复列体验按钮 -->
          <view
            v-if="devTools && mockRechargeEnabled && !(isMpAlipay && alipayRechargeEnabled)"
            class="btn-slot"
          >
            <app-button
              variant="soft"
              :loading="busy"
              :disabled="busy"
              :label="busy ? '发放中…' : `余额充值 ¥${quickRechargeYuan}`"
              @click="onMockRecharge"
            />
          </view>
          <!-- 支付宝充值仅保留在支付宝小程序。 -->
          <!-- #ifdef MP-ALIPAY -->
          <view v-if="alipayPayLive || (devTools && alipayRechargeEnabled)" class="btn-slot">
            <app-button
              variant="alipay"
              :loading="busy"
              :disabled="busy"
              :label="
                busy
                  ? '处理中…'
                  : `${alipayPayLive ? '支付宝支付' : '支付宝充值'} ¥${quickRechargeYuan}`
              "
              @click="onAlipayRecharge"
            />
          </view>
          <!-- #endif -->
          <!-- #ifndef MP-ALIPAY -->
          <view role="button" class="support-link app-link-chevron" @click="goRechargePage"
            >去充值页选择金额</view
          >
          <!-- #endif -->
          <!-- #ifdef MP-ALIPAY -->
          <view
            v-if="alipayPayLive || (devTools && alipayRechargeEnabled)"
            role="button"
            class="support-link app-link-chevron"
            @click="goRechargePage"
            >去充值页选择金额</view
          >
          <!-- #endif -->
        </view>
        <view role="button" class="support-link muted" @click="contactOps">联系现场运营</view>
      </view>

      <text v-if="err" class="err">{{ err }}</text>
      <!--
        2026-12-17 按钮收敛：cancel-link 手写 <text>（text-subtle #94a3b8 压白底 2.6:1）→ app-button text。
        · text 变体用 brand 色（--color-link），对比度优于原 text-subtle。
        · 默认 block=true：原 display:block 整行居中，text 变体 block 时满宽居中，形态一致。
      -->
      <view class="cancel-wrap">
        <app-button variant="text" aria-label="取消" label="稍后再说" @click="onCancel" />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { showSuccess, showConfirm } from '@/utils/notify';
import type { AccountDto } from '@aicabinet/shared-types';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import { consumerApi } from '@/utils/consumer-api';
import { loadConsumerFlags } from '@/utils/feature-flags';
import {
  availableCents,
  isPayReady,
  normalizeEntryChannel,
  parsePreauthCents,
  payReadyHint,
  preauthYuanLabel,
  resolveClientPreauthCents,
  type EntryChannel
} from '@/utils/account';
import { runAlipayRecharge, runMockRecharge, runWeChatRecharge } from '@/utils/recharge';
import { insufficientBalanceHint, isRechargeAvailable } from '@/utils/recharge-availability';
import { buildRechargeUrl, rechargeShortfallCents } from '@/utils/open-funnel';
import { secureRandomToken } from '@/utils/secure-id';
import {
  resolveMockEnabled,
  resolveSandboxRecharge,
  resolveWechatRechargeVisible,
  showDevTools
} from '@/utils/runtime-flags';

const props = defineProps<{
  account: AccountDto | null;
  entryChannel?: string | null;
  /** 柜机侧预授权门槛（分），来自 DeviceStatus.preauthCents */
  devicePreauthCents?: number | null;
  /** 当前柜号：去充值页带回流意图，充值成功自动续开原柜 */
  deviceId?: string;
}>();

const emit = defineEmits<{
  done: [channel?: EntryChannel | null];
  cancel: [];
}>();

const devTools = showDevTools();
const account = ref<AccountDto | null>(props.account);
const busy = ref(false);
const err = ref('');
const mockRechargeEnabled = ref(false);
const alipayRechargeEnabled = ref(false);
const alipayPayLive = ref(false);
const wechatRechargeEnabled = ref(false);
const wechatPayLive = ref(false);
const payScoreSignEnabled = ref(false);
const configPreauthCents = ref<number | null>(null);
const pickedChannel = ref<EntryChannel | null>(normalizeEntryChannel(props.entryChannel));
// #ifdef MP-ALIPAY
pickedChannel.value = 'ALIPAY';
// #endif

watch(
  () => props.account,
  (v) => {
    account.value = v;
  }
);

watch(
  () => props.entryChannel,
  (v) => {
    // #ifdef MP-ALIPAY
    pickedChannel.value = 'ALIPAY';
    return;
    // #endif
    const n = normalizeEntryChannel(v);
    if (n) pickedChannel.value = n;
  }
);

/**
 * 禁止 script setup 顶层 await：否则 setup 返回 Promise，
 * 父页无 Suspense 时 H5 会告警并偶发整页主区空白（BUG-006）。
 */
onMounted(async () => {
  // 2026-12-10 §22 P3：改走 loadConsumerFlags() 进程内缓存（命中即零请求；失败回空表 ⇒
  // 各开关 fail-closed，与原 catch 分支同口径）
  const cfg = await loadConsumerFlags();
  mockRechargeEnabled.value = resolveMockEnabled(cfg?.mockEnabled);
  alipayRechargeEnabled.value = resolveSandboxRecharge(cfg?.alipayRechargeEnabled);
  alipayPayLive.value = cfg?.alipayPayLive === 'true';
  wechatPayLive.value = cfg?.wechatPayLive === 'true';
  wechatRechargeEnabled.value = resolveWechatRechargeVisible({
    wechatRechargeEnabled: cfg?.wechatRechargeEnabled,
    wechatPayLive: cfg?.wechatPayLive
  });
  payScoreSignEnabled.value = cfg?.payScoreSignEnabled === 'true';
  configPreauthCents.value = parsePreauthCents(cfg?.preauthCents);
});

/**
 * 抽屉内生效的入口渠道。
 *
 * 🔴 2026-12-10 F3：支付宝端**不再优先信任 props**——本端没有微信支付分，
 * 若外部传进 WECHAT（如扫码带的 `channel=WECHAT`），原实现会得到：
 * `showWechatSign` 被 `#ifndef MP-ALIPAY` 裁掉、`showAlipaySign` 又因渠道不是 ALIPAY 为假
 * ⇒ 抽屉里一个签约按钮都没有，`payReadyHint` 还露出「微信支付分」字样。
 * 首页已用 `resolveEntryChannelForUi` 收口，这里是第二道保险（与 `pickedChannel` 的
 * `#ifdef MP-ALIPAY` 强制值同源）。
 */
const entryChannel = computed(() => {
  // #ifdef MP-ALIPAY
  return 'ALIPAY' as EntryChannel;
  // #endif
  // #ifndef MP-ALIPAY
  return normalizeEntryChannel(props.entryChannel) || pickedChannel.value;
  // #endif
});
const preauthCents = computed(() =>
  resolveClientPreauthCents({
    devicePreauthCents: props.devicePreauthCents,
    configPreauthCents: configPreauthCents.value
  })
);
const needYuan = computed(() => preauthYuanLabel(preauthCents.value));
/**
 * A3 开门前快捷充值金额 = 差额（当前柜门槛 − 可用余额，整数分），
 * 不再按全额门槛充（余额已有大半时多充一倍）；差额为 0 时回落门槛兜底。
 */
const quickRechargeCents = computed(() => {
  const shortfall = rechargeShortfallCents(preauthCents.value, availableCents(account.value));
  // U-F6 后差额可空（门槛未知）：未知/0 均回落门槛全额，避免 null 传入充值接口
  return shortfall != null && shortfall > 0 ? shortfall : preauthCents.value;
});
const quickRechargeYuan = computed(() => preauthYuanLabel(quickRechargeCents.value));
/** 与后端开门预授权门槛对齐；免密未开通且可用余额不足时不可完成开门准备 */
const balanceYuan = computed(() => (account.value ? fmtMoney(availableCents(account.value)) : '—'));
const frozenYuan = computed(() => fmtMoney(Math.max(0, account.value?.frozenCents || 0)));
const payReady = computed(() => isPayReady(account.value, entryChannel.value, preauthCents.value));
const payReadyHintText = computed(() =>
  payReadyHint(account.value, entryChannel.value, preauthCents.value)
);
const balanceInsufficient = computed(() => {
  if (!account.value || payReady.value) return false;
  return availableCents(account.value) < preauthCents.value;
});
const balanceInsufficientText = computed(() => {
  // #ifdef MP-ALIPAY
  // 2026-12-24 支付宝审查：支付未开通时不引导充值死路，改客服/敬请期待（开通后自动恢复）。
  return insufficientBalanceHint(
    { alipayPayLive: String(alipayPayLive.value) },
    'alipay',
    needYuan.value,
    { devMockAvailable: devTools && (mockRechargeEnabled.value || alipayRechargeEnabled.value) }
  );
  // #endif
  // #ifndef MP-ALIPAY
  return `可用余额不足 ¥${needYuan.value}（开门冻结额度），请先充值或开通免密后再开门`;
  // #endif
});
// 微信端已裁掉支付宝渠道（2026-12-09 F5）：这里再兜一层，杜绝任何来源的 ALIPAY 走到支付宝文案。
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
/** 2026-12-10 §22 P3：支付宝端不暴露签约入口（与 §15 verify.vue 同口径），文案如实说明。 */
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif

const payDesc = computed(() => {
  // A-2（2026-12-29）：支付宝包条件编译整段分流——此前 fallback 与 WECHAT 分支的
  // 「微信支付分」文案靠 entryChannel 运行时判据在支付宝端不可达，但字符串仍进
  // mp-alipay 产物 JS（机审/泄漏门禁面）；改条件编译后支付宝包内不存在该文案。
  // #ifdef MP-ALIPAY
  // 支付未开通时不引导充值死路（与 balanceInsufficientText 同口径）
  return isRechargeAvailable({ alipayPayLive: String(alipayPayLive.value) }, 'alipay', {
    devMockAvailable: devTools && (mockRechargeEnabled.value || alipayRechargeEnabled.value)
  })
    ? '支付宝免密（芝麻先享）暂未开通；可用余额充足时可预授权开门，不足请先充值或联系现场运营。'
    : '支付宝免密（芝麻先享）暂未开通，在线充值暂未开通、敬请期待；可用余额充足时可预授权开门，不足请联系客服或现场运营协助。';
  // #endif
  // #ifndef MP-ALIPAY
  const c = entryChannel.value;
  // 🔴 微信支付分品牌规范（CB-067 /《微信支付分合作品牌线上应用规范》）：微信侧文案不得出现
  // 「免确认」「无需每次确认」等表述（易被判定为对授权机制的误导）；统一走「先享后付」系口径。
  if (c === 'WECHAT')
    return payScoreSignEnabled.value
      ? '推荐开通微信支付分：先享后付，关门后自动按实际取货金额扣款。'
      : '微信支付分开通暂未开放；当前使用账户余额预授权开门，关门后按实际取货金额扣款。';
  if (c === 'ALIPAY' && !isMpWeixin) {
    // 非支付宝端（H5）选支付宝渠道：签约入口已收窄（§22 P3 / §15），如实说明
    return '支付宝免密（芝麻先享）暂未开通；当前使用账户余额预授权开门，关门后按实际取货金额扣款。';
  }
  return '可开通微信支付分先享后付，或使用账户余额预授权开门（支付宝免密暂未开通）。';
  // #endif
});
const showWechatSign = computed(
  () => payScoreSignEnabled.value && (!entryChannel.value || entryChannel.value === 'WECHAT')
);
const showAlipaySign = computed(() => !entryChannel.value || entryChannel.value === 'ALIPAY');

function goRechargePage() {
  emit('cancel');
  // A3：带回流意图（原柜 + 生效门槛 + 渠道），充值页差额默认金额、成功自动续开
  uni.navigateTo({
    url: buildRechargeUrl({
      deviceId: props.deviceId,
      thresholdCents: preauthCents.value,
      entryChannel: entryChannel.value
    })
  });
}

watch(
  payReady,
  (ready) => {
    // V326：不再以「已实名」为开通完成的前提，只看免密支付是否就绪（CB-014）
    if (ready) {
      emit('done', entryChannel.value);
    }
  },
  // 🔴 immediate（2026-10-20 真机死局实证）：账户在挂载时就已就绪（余额≥预授权 /
  //    上一轮签约已成功）⇒ 初始即 ✓ 态、按钮区被 v-if="!payReady" 全藏；旧 watch
  //    不监听初始值 ⇒ done 永不 emit、抽屉永不关闭，用户面对一个点不动的 ✓。
  { immediate: true }
);

/**
 * 重新拉账户（失败保留上一次结果：不能把抽屉打回「未就绪」）。
 *
 * 🔴 2026-12-10 P2：开通微信支付分后抽屉不刷新 —— 原实现在 `openBusinessView` 之后
 * **立刻**拉一次 account，而授权页此时还没确认，拉到的必然是「未开通」的旧态；
 * 抽屉停在未就绪 ⇒ 用户以为没开通会重复点。首页 onShow 会再刷一次（prepAccount → props），
 * 这里再补一段短轮询兜底服务端状态延迟。
 */
async function refreshAccount() {
  try {
    account.value = await consumerApi.account();
  } catch {
    /* keep last */
  }
}

const PAY_SCORE_POLL_ATTEMPTS = 6;
const PAY_SCORE_POLL_INTERVAL_MS = 1500;
/**
 * 短轮询的取消令牌（2026-12-10 §21 轻微）：原先 `waitPayScoreSettled()` 以 `void` 触发，
 * 抽屉关闭 / 卸载后仍会继续轮询最多 9s 并调 `account()`。卸载时递增令牌即可让在途循环自行退出。
 */
let payScorePollToken = 0;

function delay(ms: number) {
  return new Promise<void>((resolve) => setTimeout(resolve, ms));
}

/** 授权页确认后短轮询，直到免密就绪 / 次数用尽 / 抽屉卸载（不阻塞按钮，busy 已在 finally 释放）。 */
async function waitPayScoreSettled() {
  const token = ++payScorePollToken;
  for (let i = 0; i < PAY_SCORE_POLL_ATTEMPTS; i++) {
    await delay(PAY_SCORE_POLL_INTERVAL_MS);
    if (token !== payScorePollToken) return;
    await refreshAccount();
    if (token !== payScorePollToken) return;
    if (payReady.value || account.value?.payscoreEnabled) return;
  }
}

onBeforeUnmount(() => {
  // 抽屉卸载（首页 v-if 关闭）⇒ 取消在途的支付分短轮询
  payScorePollToken += 1;
});

async function onSignPayScore() {
  if (busy.value) return;
  if (!pickedChannel.value && !props.entryChannel) pickedChannel.value = 'WECHAT';
  busy.value = true;
  err.value = '';
  try {
    const res = await consumerApi.signPayScore();
    if (res.pending && res.signFormHtml) {
      // 🔴 真实渠道（CB-064/CB-067）：pending=true 表示待用户在微信支付分授权页确认。
      // 原实现直接刷 account 就结束 ⇒ 真实渠道下**永远不会拉起授权页**，「开通免密支付」按钮是哑的。
      // 现在按小程序端官方契约拉起授权页（extraData 形态，见 verify.vue 同款实现）。
      // #ifdef MP-WEIXIN
      const wxApi = globalThis as unknown as {
        wx?: { openBusinessView: (options: Record<string, unknown>) => void };
      };
      if (!wxApi.wx?.openBusinessView) {
        err.value = '微信支付分授权暂不可用，请稍后重试或使用余额开门';
        return;
      }
      wxApi.wx.openBusinessView({
        businessType: 'wxpayScoreEnable',
        extraData: {
          apply_permissions_token: res.signFormHtml
        },
        success: () => {
          showSuccess('已发起授权，确认后自动生效');
          void waitPayScoreSettled();
        },
        fail: (e: unknown) => {
          const msg =
            e && typeof e === 'object' && 'errMsg' in e
              ? String((e as { errMsg: unknown }).errMsg)
              : '';
          err.value = msg ? `未完成授权：${msg}` : '未完成授权，请稍后重试';
        }
      });
      // #endif
      // #ifndef MP-WEIXIN
      err.value = '免密收款仅支持在对应应用中开通';
      account.value = await consumerApi.account();
      // #endif
      // 🔴 微信端不在这里立刻拉 account（授权页未确认，拉到的必然是旧态）——改由
      // `waitPayScoreSettled()` 短轮询 + 首页 onShow 刷新收口。
      return;
    }
    account.value = await consumerApi.account();
    // lane B：签约接口返回不等于已生效——刷新后账户未开通时不得报「已开通」。
    if (account.value?.payscoreEnabled) {
      // 条件编译真排除：竞品品牌文案只进非支付宝产物（转义字面量已被泄漏门禁解码判红）
      let signSuccessText = '免密支付已开通';
      // #ifndef MP-ALIPAY
      signSuccessText = '支付分已开通';
      // #endif
      showSuccess(signSuccessText);
      if (payReady.value) emit('done', entryChannel.value || 'WECHAT');
    } else {
      err.value = '开通申请已提交，生效后即可开门；若长时间未生效请稍后重试';
      void waitPayScoreSettled();
    }
  } catch (e) {
    err.value = e instanceof Error ? e.message : '开通失败';
  } finally {
    busy.value = false;
  }
}

async function onSignAlipay() {
  if (busy.value) return;
  if (!pickedChannel.value && !props.entryChannel) pickedChannel.value = 'ALIPAY';
  busy.value = true;
  err.value = '';
  try {
    const res = await consumerApi.signAlipayAgreement();
    if (res.pending && res.signFormHtml) {
      // 兜底：后端返回的 signFormHtml 是支付宝 H5 签约表单，只能在支付宝 H5/内嵌浏览器
      // 用 <form> 自动提交打开。微信小程序（平台封锁）与支付宝小程序（无 document/Blob）
      // 都消费不了它。支付宝免密代扣资质接入中，暂以「余额预授权开门」兜底，等资质就绪
      // 后改走 my.tradePay 周期扣款签约（小程序原生能力）。
      await showConfirm({
        title: '支付宝免密暂未开放',
        content: '支付宝免密代扣正在接入中，暂未开放签约。当前可先充值余额，用余额预授权开门。',
        showCancel: false
      });
      account.value = await consumerApi.account();
      return;
    }
    account.value = await consumerApi.account();
    // lane B：同支付分，刷新后未开通不得报「已开通」。
    if (account.value?.alipayAgreementEnabled) {
      showSuccess('支付宝免密已开通');
      if (payReady.value) emit('done', entryChannel.value || 'ALIPAY');
    } else {
      err.value = '开通申请已提交，生效后即可开门；若长时间未生效请稍后重试';
    }
  } catch (e) {
    err.value = e instanceof Error ? e.message : '开通失败';
  } finally {
    busy.value = false;
  }
}

// 同一充值意图（渠道+金额）复用幂等键：响应丢失后重试不得二次真实扣款；成功后才换键
const rechargeKeys = new Map<string, string>();
function rechargeKey(channel: string, cents: number): string {
  const slot = `${channel}:${cents}`;
  let key = rechargeKeys.get(slot);
  if (!key) {
    key = `prep-${channel}-${Date.now()}-${secureRandomToken(6)}`;
    rechargeKeys.set(slot, key);
  }
  return key;
}
async function refreshAccountAfterRecharge(successLabel: string) {
  try {
    account.value = await consumerApi.account();
    showSuccess(successLabel);
  } catch {
    err.value = '充值已提交，余额刷新失败，请稍后查看余额，勿重复充值';
  }
}

async function onWeChatRecharge() {
  if (busy.value) return;
  busy.value = true;
  err.value = '';
  try {
    const cents = quickRechargeCents.value;
    await runWeChatRecharge(cents, rechargeKey('wechat', cents));
    rechargeKeys.delete(`wechat:${cents}`);
    await refreshAccountAfterRecharge('充值成功');
  } catch (error) {
    err.value = error instanceof Error ? error.message : '充值失败';
  } finally {
    busy.value = false;
  }
}

async function onAlipayRecharge() {
  if (busy.value) return;
  busy.value = true;
  err.value = '';
  try {
    const cents = quickRechargeCents.value;
    const { mode, settled } = await runAlipayRecharge(cents, rechargeKey('alipay', cents));
    if (!settled) {
      // 仅跳转外部收银台（到账靠异步通知）时走这里：MP-ALIPAY 当前不会命中
      showSuccess('已跳转支付宝，完成支付后自动到账');
      return;
    }
    // 🔴 2026-12-10 F4：MP 内 live 已经 tradePay + 轮询到 PAID ⇒ 必须刷新账户，
    // 否则抽屉余额不变、payReady 仍 false，用户会以为没充上而**重复充值**。
    rechargeKeys.delete(`alipay:${cents}`);
    await refreshAccountAfterRecharge(mode === 'live' ? '充值成功' : '余额已到账');
  } catch (error) {
    err.value = error instanceof Error ? error.message : '充值失败';
  } finally {
    busy.value = false;
  }
}

async function onMockRecharge() {
  if (busy.value) return;
  const confirmed = await showConfirm({
    title: '确认充值',
    content: `将发放 ¥${quickRechargeYuan.value} 余额（体验到账，不会真实扣款）。`,
    confirmText: '确认发放'
  });
  if (!confirmed) return;
  busy.value = true;
  err.value = '';
  try {
    const cents = quickRechargeCents.value;
    await runMockRecharge(cents, rechargeKey('mock', cents), isMpAlipay ? 'ALIPAY' : 'WECHAT');
    rechargeKeys.delete(`mock:${cents}`);
    await refreshAccountAfterRecharge('余额已到账');
  } catch (error) {
    err.value = error instanceof Error ? error.message : '余额发放失败';
  } finally {
    busy.value = false;
  }
}

async function contactOps() {
  await showConfirm({
    title: '联系工作人员',
    content: '请联系柜机所在点位的现场工作人员，并提供柜机编号。平台会为您核实处理余额。',
    showCancel: false,
    confirmText: '我知道了'
  });
}

function onCancel() {
  // 充值/签约在途时取消会让父级结束开门流程、后台却继续扣款/到账，须等其有结论
  if (busy.value) return;
  emit('cancel');
}
</script>

<style scoped>
.drawer-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  z-index: 200;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴 */
  width: 100%;
  min-height: 88rpx;
}
.drawer-panel {
  width: 100%;
  max-width: 520px;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  margin: 0 auto;
  background: var(--card-bg);
  border-radius: var(--radius-card) 30rpx 0 0;
  padding: 18rpx var(--gap-lg) calc(34rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  box-shadow: 0 -18rpx 55rpx rgba(15, 23, 42, 0.2);
  max-height: 90vh;
  overflow-y: auto;
  overscroll-behavior: contain;
}
.drawer-handle {
  width: 64rpx;
  height: 8rpx;
  background: var(--text-subtle);
  border-radius: 4rpx;
  margin: 0 auto var(--gap-md);
}
.drawer-title {
  font-size: var(--font-size-display-sm);
  font-weight: 700;
  color: var(--text-primary);
  display: block;
  text-align: center;
}
.drawer-sub {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  display: block;
  text-align: center;
  margin-top: var(--gap-xs);
  margin-bottom: 28rpx;
}
.prep-steps {
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 28rpx;
}
.prep-step {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.prep-step.done {
  color: var(--brand-wx);
}
.prep-dot {
  width: 48rpx;
  height: 48rpx;
  border-radius: 50%;
  background: var(--card-border);
  color: var(--text-muted);
  font-size: var(--font-size-caption);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
  box-shadow: 0 0 0 6rpx var(--surface-muted);
}
.prep-step.done .prep-dot {
  background: linear-gradient(135deg, var(--brand), var(--brand));
  color: var(--white);
  box-shadow: 0 0 0 6rpx var(--brand-soft);
}
.prep-line {
  width: 80rpx;
  height: 4rpx;
  background: var(--card-border);
  margin: 0 12rpx 20rpx;
}
.prep-line.done {
  background: var(--brand-wx);
}
.drawer-body {
  margin-top: var(--gap-xs);
}
/*
 * 块级按钮槽：小程序自定义组件默认 inline 级 + .app-btn--block 宽 100%
 * ⇒ 相邻两个 app-button 零间距贴死（真机实测）；间距只能挂在 wrapper 上。
 */
.btn-slot + .btn-slot {
  margin-top: 20rpx;
}
.field-label {
  font-size: var(--font-size-body);
  color: var(--text-muted);
  display: block;
  margin-bottom: var(--gap-xs);
}
.input {
  background: var(--page-bg);
  border: 1rpx solid var(--color-border-subtle);
  border-radius: 17rpx;
  padding: 22rpx var(--page-gutter);
  margin-bottom: 20rpx;
  font-size: var(--font-size-lg);
}
.drawer-desc {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  line-height: 1.5;
  display: block;
  margin-bottom: 20rpx;
}
.balance-row {
  display: flex;
  justify-content: space-between;
  padding: var(--gap-sm) 0 var(--gap-md);
  font-size: var(--font-size-md);
  color: var(--text-muted);
}
.balance-val {
  color: var(--color-text-primary);
  font-weight: 600;
}
.drawer-body > .app-btn {
  margin: var(--gap-sm) 0 0;
  width: 100%;
}
.btn-hover {
  opacity: 0.85;
}
.hint {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  display: block;
  text-align: center;
  margin-top: var(--gap-sm);
}
.fallback-block {
  margin-top: 28rpx;
  padding-top: var(--gap-md);
  border-top: 1rpx solid var(--color-border-subtle);
}
.fallback-title {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  margin-bottom: var(--gap-xs);
  font-weight: 600;
}
.balance-sub {
  display: block;
  margin: var(--gap-xs) 0 12rpx;
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
.balance-warning {
  display: block;
  padding: 20rpx;
  border-radius: var(--radius-control);
  background: var(--warning-soft);
  color: var(--warning);
  font-size: var(--font-size-body);
  line-height: 1.5;
}
.channel-pick {
  margin-bottom: var(--gap-sm);
}
.channel-chips {
  display: flex;
  gap: var(--gap-sm);
  margin-top: 12rpx;
}
.channel-chip {
  flex: 1;
  text-align: center;
  padding: 18rpx 0;
  /* 2026-12-14 热区可证：等分渠道胶囊補最小两轴 */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  border-radius: var(--radius-control);
  background: var(--surface-muted);
  color: var(--color-link-secondary);
  font-size: var(--font-size-md);
  border: 2rpx solid transparent;
}
.channel-chip.on {
  background: var(--brand-soft);
  color: var(--brand);
  border-color: var(--success);
  font-weight: 600;
}
.drawer-body > .app-btn,
.drawer-body > .app-btn {
  margin: var(--gap-sm) 0 0;
  width: 100%;
}
.balance-warning + .app-btn,
.balance-warning + .app-btn {
  margin-top: 22rpx;
}
.support-link {
  padding: 22rpx 0 4rpx;
  text-align: center;
  color: var(--brand);
  font-size: var(--font-size-body);
  font-weight: 500;
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.support-link.muted {
  color: var(--text-muted);
  font-weight: 400;
}
.err {
  color: var(--color-danger);
  font-size: var(--font-size-body);
  display: block;
  text-align: center;
  margin-top: var(--gap-sm);
}
/*
 * 2026-12-17：cancel-link 手写 <text> 已收敛到 app-button text；本容器只承接原 margin-top。
 * （app-button 是 margin:0 且样式隔离，间距只能由外部容器给。）
 */
.cancel-wrap {
  margin-top: var(--gap-md);
}
</style>
