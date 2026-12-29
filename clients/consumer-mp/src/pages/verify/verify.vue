<template>
  <view class="page-root">
    <!-- 标题与正文口径一致：支付宝免密（芝麻先享）暂未开通，标题不得再承诺「开通」 -->
    <!-- #ifdef MP-ALIPAY -->
    <app-nav-bar title="支付宝免密暂未开通" />
    <!-- #endif -->
    <!-- #ifndef MP-ALIPAY -->
    <app-nav-bar title="开通免密支付" />
    <!-- #endif -->
    <offline-pill />
    <view class="page-body">
      <!-- 标题去重：原顶栏/hero/步骤/卡标题四重同名，只留顶栏+卡标题 -->
      <view class="hero">
        <!-- #ifdef MP-ALIPAY -->
        <text class="hero-sub">{{
          rechargeUnavailable
            ? '可用余额充足时扫码开门、关门自动扣款'
            : '可先充值余额，扫码开门、关门自动扣款'
        }}</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text class="hero-sub">完成后即可扫码开门，关门自动扣款</text>
        <!-- #endif -->
      </view>

      <!--
        V326（CB-014）：**已去掉消费者实名一步**，只保留「开通免密支付」单步。
        依据：① 五家同行（友宝/美智微/哈哈零兽/小麦便利/丰e足食）消费者流程都是
        「扫码 → 开门 → 拿货 → 关门自动扣款」，无一家要消费者填身份证；
        ② 《微信支付分用户服务协议》2.3：平台只返「是否可以使用服务的结果」，
        不含身份信息与分值 ⇒ 商家侧实名无必要且越界；
        ③ 多一步表单 = 一道流失点（用户原话：顾客购买要实名肯定不愿意，流失客源）。
        ⚠️ **商家侧实名保留**（WithdrawEligibilityService，提现合规）——两者不要混为一谈。
      -->
      <!-- 2026-12-13 CB-103 布局批：已完成态不再显示步骤条（单步「开通免密支付」已打勾，
           与下方成功卡的大对勾 + 「可以开门购物了」重复，且把主信息压到第二屏）。 -->
      <view v-if="!payReady" class="card">
        <!-- #ifdef MP-ALIPAY -->
        <text class="card-desc"
          >支付宝免密（芝麻先享）暂未开通，暂无法签约。{{
            rechargeUnavailable
              ? '在线充值暂未开通，敬请期待；可用余额充足时可预授权开门，不足请联系客服或现场运营。'
              : '可先充值余额：'
          }}<template v-if="!rechargeUnavailable"
            >可用余额 ≥ ¥{{ needYuan }} 时可扫码开门，关门后按实际取货金额扣款。</template
          ></text
        >
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text class="card-desc"
          >开通后扫码即开门，关门后自动按实际取货金额扣款。微信支付分需通过微信侧评估后方可使用；
          可用余额 ≥ ¥{{ needYuan }} 也可临时开门。</text
        >
        <!-- #endif -->
        <view class="status-row">
          <text class="status-label">登录手机号</text>
          <text class="status-val">{{
            account ? displayPhone(account.phoneNumber) : '状态未知'
          }}</text>
        </view>
        <view class="status-row">
          <text class="status-label">可用余额</text>
          <text class="status-val">{{ balanceYuan }}</text>
        </view>
        <view v-if="account && (account.frozenCents || 0) > 0" class="status-row">
          <text class="status-label">冻结中</text>
          <text class="status-val">{{ frozenYuan }}</text>
        </view>
        <view class="status-row">
          <text class="status-label">开门预授权</text>
          <text class="status-val">约 ¥{{ needYuan }}</text>
        </view>
        <!-- #ifndef MP-ALIPAY -->
        <view class="status-row">
          <text class="status-label">微信支付分</text>
          <text class="status-val">{{
            !account ? '状态未知' : wechatReady ? '已开通' : '未开通'
          }}</text>
        </view>
        <!-- #endif -->
        <!-- 支付宝免密只在支付宝端展示（2026-12-09 F5：微信端删掉支付宝入口） -->
        <!-- #ifndef MP-WEIXIN -->
        <view class="status-row">
          <text class="status-label">支付宝免密</text>
          <text class="status-val">{{
            !account ? '状态未知' : alipayReady ? '已开通' : '未开通'
          }}</text>
        </view>
        <!-- #endif -->
        <!--
          🔴 从「我的」页未开通 chip 跳转过来时（?channel=WECHAT/ALIPAY），高亮对应按钮。
          成因取证（2026-10-08）：后端 24h 日志零签约请求 —— 用户到了开通页却没按
          对应的签约按钮（两个大按钮并排，不知道按哪个）。⇒ 用包裹层脉冲描边 + 一行
          提示把「下一步按哪个」指出来。⚠️ 脉冲加在**包裹层**上：app-button 是自定义
          组件，mp 端样式隔离导致页面选择器选不中它内部（lessons #288）。
        -->
        <!-- #ifndef MP-ALIPAY -->
        <view
          v-if="payScoreSignEnabled"
          class="btn-slot"
          :class="{ 'sign-pulse': pendingChannel === 'WECHAT' }"
        >
          <app-button
            :loading="signing"
            :disabled="!account || signing"
            :label="!account ? '状态确认中…' : signing ? '开通中…' : '开通微信支付分'"
            @click="onSignPayScore"
          />
          <text v-if="pendingChannel === 'WECHAT'" class="sign-pulse-hint"
            >↑ 点这里开通微信支付分</text
          >
        </view>
        <text v-else class="hint">微信支付分开通暂未开放，可先充值余额，用余额预授权开门。</text>
        <!-- #endif -->
        <!--
          2026-12-10 用户确认：**芝麻先享（支付宝免密）尚未开通**。
          支付宝小程序端因此不暴露签约按钮：
            · 后端在支付宝 OpenAPI 未配置时直接抛「支付宝代扣未启用」⇒ 按钮点下去只得一句生硬错误；
            · 即使将来配置了，MP 端也没有提交 `signFormHtml` 的路径（只有 H5 分支能提交，见 onSignAlipay）。
          ⇒ MP-ALIPAY 只给一行如实说明 + 引导充值；H5 保留原按钮（开发/演示用）。
          ⚠️ 芝麻先享开通后，MP 端需补一个 web-view 承载签约表单的入口 —— 上线前必须处理。
        -->
        <!-- #ifdef H5 -->
        <view class="btn-slot" :class="{ 'sign-pulse': pendingChannel === 'ALIPAY' }">
          <app-button
            variant="alipay"
            :loading="signingAlipay"
            :disabled="!account || signingAlipay"
            :label="!account ? '状态确认中…' : signingAlipay ? '开通中…' : '开通支付宝免密'"
            @click="onSignAlipay"
          />
          <text v-if="pendingChannel === 'ALIPAY'" class="sign-pulse-hint"
            >↑ 点这里开通支付宝免密</text
          >
        </view>
        <!-- #endif -->
        <!-- #ifdef MP-ALIPAY -->
        <text class="hint" :class="{ 'sign-pulse-hint': pendingChannel === 'ALIPAY' }"
          >支付宝免密（芝麻先享）暂未开通，{{
            rechargeUnavailable
              ? '在线充值暂未开通，可用余额充足时用余额预授权开门。'
              : '可先充值余额，用余额预授权开门。'
          }}</text
        >
        <!-- #endif -->
        <view role="button" class="link app-link-chevron" @click="goRecharge">{{
          rechargeUnavailable ? '在线充值暂未开通，查看说明' : '余额不足？去充值'
        }}</view>
        <text v-if="devTools" class="hint"
          ><!-- #ifdef MP-ALIPAY -->体验环境：支付宝代扣（芝麻先享）未配置，签约不可用。<!-- #endif --><!-- #ifndef MP-ALIPAY -->当前为体验开通流程；正式环境将跳转微信签约。<!-- #endif --></text
        >
        <text v-if="err" class="err">{{ err }}</text>
        <view
          v-if="accountLoadFailed || (err && account)"
          role="button"
          class="link"
          @click="loadAccountStatus"
        >
          状态加载失败，点击重试
        </view>
      </view>

      <view v-else class="card done-card">
        <text class="done-icon">✓</text>
        <text class="done-title">可以开门购物了</text>
        <text class="done-desc">扫柜门二维码即可开门取货</text>
        <!--
          微信支付分品牌标语（CB-067 规范 P11「支付分开通成功=弹窗」/ P4 品牌标语视觉规范）：
          🔴 规范要求「**不得在标语周围添加任何文本**」⇒ 标语**独立成块**、与上下文案保持明显间距，
          不得拼成一句文案；文字/比例/颜色不可改，logo 用官方 PDF 切图（不可重绘）。
          支付宝入口不展示本标语（品牌体系不同）。
        -->
        <!-- #ifndef MP-ALIPAY -->
        <view v-if="showPayScoreSlogan" class="done-score-slogan">
          <pay-score-tag variant="slogan" biz="先取后付" />
        </view>
        <!-- #endif -->
        <view class="done-meta">
          <text>支付方式由扫码入口决定</text>
          <text>可用余额 {{ balanceYuan }}</text>
        </view>
        <app-button label="去扫码开门" @click="goShop" />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onShow } from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import { showSuccess, showConfirm } from '@/utils/notify';
import { computed, ref } from 'vue';
import type { AccountDto } from '@aicabinet/shared-types';
import { consumerApi, ensureConsumerAuth } from '@/utils/consumer-api';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import {
  availableCents,
  isPayReady,
  parsePreauthCents,
  preauthYuanLabel,
  resolveClientPreauthCents
} from '@/utils/account';
import { showDevTools } from '@/utils/runtime-flags';
import { isRechargeAvailable } from '@/utils/recharge-availability';

const devTools = showDevTools();
const isMpAlipay = ref(false);
// #ifdef MP-ALIPAY
isMpAlipay.value = true;
// #endif
const account = ref<AccountDto | null>(null);
/** account 为 null = 状态未知（未加载/失败），不得显「未开通/未绑定/¥0」。 */
const accountLoadFailed = ref(false);
const signing = ref(false);
const signingAlipay = ref(false);
const err = ref('');
const fromOpen = ref(false);
/**
 * 从「我的」页未开通 chip 跳转时携带的目标渠道（?channel=WECHAT/ALIPAY）。
 * 仅用于 UI 引导（高亮对应签约按钮）；该渠道开通成功后立即清除，提示不再显示。
 */
const pendingChannel = ref<'WECHAT' | 'ALIPAY' | ''>('');
const configPreauthCents = ref<number | null>(null);
const payScoreSignEnabled = ref(false);
/** 支付宝在线充值未开通时不得引导「可先充值余额/去充值」死路（与 balance/mine 同口径） */
const alipayPayLive = ref(false);
const flagsLoaded = ref(false);
const rechargeUnavailable = computed(
  () =>
    isMpAlipay.value &&
    flagsLoaded.value &&
    !isRechargeAvailable({ alipayPayLive: String(alipayPayLive.value) }, 'alipay')
);

const preauthCents = computed(() =>
  resolveClientPreauthCents({ configPreauthCents: configPreauthCents.value })
);
const needYuan = computed(() => preauthYuanLabel(preauthCents.value));
const balanceYuan = computed(() => (account.value ? fmtMoney(availableCents(account.value)) : '—'));
const frozenYuan = computed(() => fmtMoney(Math.max(0, account.value?.frozenCents || 0)));
// 按本端渠道判就绪：另一渠道已开通不等于本端可开门（passwordFreeReady 是跨渠道口径）
let platformChannel: 'WECHAT' | 'ALIPAY' | null = null;
// #ifdef MP-WEIXIN
platformChannel = 'WECHAT';
// #endif
// #ifdef MP-ALIPAY
platformChannel = 'ALIPAY';
// #endif
const payReady = computed(() =>
  isPayReady(account.value, platformChannel || pendingChannel.value || null, preauthCents.value)
);
const wechatReady = computed(() => !!account.value?.payscoreEnabled);
const alipayReady = computed(() => !!account.value?.alipayAgreementEnabled);

/**
 * 是否展示微信支付分品牌标语（CB-067 规范 P11「支付分开通成功=弹窗」）。
 * 🔴 仅微信支付分已开通时展示——支付宝侧品牌体系不同（芝麻先享/信用代扣），不得混用。
 */
const showPayScoreSlogan = computed(() => !isMpAlipay.value && wechatReady.value);

function maskPhone(phone?: string | number) {
  const p = String(phone || '')
    .replaceAll(/\D/g, '')
    .replace(/^86(?=1\d{10}$)/, '');
  if (p.length < 7) return '未绑定（可在「我的」绑定手机号）';
  return p.slice(0, 3) + '****' + p.slice(-4);
}

/**
 * 登录手机号展示（2026-10-23 用户反馈显示 "wx1"）：后端建号对未绑手机号的用户写
 * 占位符（"wx"+userId / "ali"+userId，AuthService createWxConsumer，phone_number 列
 * NOT NULL+唯一索引所致）。非 11 位纯手机号一律按「未绑定」展示，避免占位符外露。
 */
function displayPhone(phone?: string | number) {
  const p = String(phone || '').trim();
  // 接口回脱敏号时原样展示，不得误判「未绑定」（脱敏口径不一致）；原文/+86 统一掩码。
  if (/^\d{3}\*{4}\d{4}$/.test(p)) return p;
  if (/^(\+?86)?1\d{10}$/.test(p.replaceAll(/[\s-]/g, ''))) return maskPhone(p);
  return '未绑定（可在「我的」绑定手机号）';
}

onLoad((opts) => {
  fromOpen.value =
    String(opts?.from || '')
      .trim()
      .toLowerCase() === 'open';
  const ch = String(opts?.channel || '')
    .trim()
    .toUpperCase();
  pendingChannel.value = ch === 'WECHAT' || ch === 'ALIPAY' ? ch : '';
});

let loginRedirecting = false;
onShow(async () => {
  const ok = await ensureConsumerAuth();
  if (!ok) {
    if (loginRedirecting) return;
    loginRedirecting = true;
    const qs = [
      fromOpen.value ? 'from=open' : '',
      pendingChannel.value ? `channel=${pendingChannel.value}` : ''
    ]
      .filter(Boolean)
      .join('&');
    uni.navigateTo({
      url:
        '/pages/login/login?redirect=' +
        encodeURIComponent('/pages/verify/verify' + (qs ? `?${qs}` : ''))
    });
    return;
  }
  loginRedirecting = false;
  await loadAccountStatus();
});

let accountLoadSeq = 0;
async function loadAccountStatus() {
  const seq = ++accountLoadSeq;
  try {
    // 🔴 2026-12-10 审查 §14 P3：原先每次 onShow 直打 consumerPublicConfig()；
    // 改走 flags 进程内缓存（命中即零请求），与其它页同口径。取不到 ⇒ 预授权走默认档。
    const [acc, cfg] = await Promise.all([consumerApi.account(), loadConsumerFlags()]);
    if (seq !== accountLoadSeq) return;
    account.value = acc;
    accountLoadFailed.value = false;
    // 目标渠道其实已开通（例如用户签完约返回本页）⇒ 引导提示立即失效
    if (pendingChannel.value === 'WECHAT' && acc.payscoreEnabled) pendingChannel.value = '';
    if (pendingChannel.value === 'ALIPAY' && acc.alipayAgreementEnabled) pendingChannel.value = '';
    configPreauthCents.value = parsePreauthCents(cfg?.preauthCents);
    payScoreSignEnabled.value = cfg?.payScoreSignEnabled === 'true';
    alipayPayLive.value = cfg?.alipayPayLive === 'true';
    flagsLoaded.value = true;
  } catch (e) {
    if (seq !== accountLoadSeq) return;
    if (!account.value) accountLoadFailed.value = true;
    err.value = e instanceof Error ? e.message : '加载账户失败';
  }
}

async function onSignPayScore() {
  if (!account.value || signing.value || !payScoreSignEnabled.value) return;
  signing.value = true;
  err.value = '';
  try {
    const res = await consumerApi.signPayScore();
    if (res.pending && res.signFormHtml) {
      // 真实渠道：signFormHtml 复用为 apply_permissions_token（CB-064），
      // 拉起微信支付分授权页，用户确认后由微信回调激活，本页 onShow 刷新状态
      pendingChannel.value = 'WECHAT';
      // #ifdef MP-WEIXIN
      // wx 为小程序专有全局（仓库无全局声明，用窄类型取用；openBusinessView 无 uni 包装）
      const wxApi = globalThis as unknown as {
        wx?: { openBusinessView: (options: Record<string, unknown>) => void };
      };
      if (!wxApi.wx?.openBusinessView) {
        err.value = '微信支付分授权暂不可用，请稍后重试或使用余额开门';
        return;
      }
      wxApi.wx.openBusinessView({
        businessType: 'wxpayScoreEnable',
        // 🔴 小程序端用 extraData 传 apply_permissions_token（官方《JSAPI 调起支付分授权页》
        // 的 queryString 是**公众号 H5**（wx.invoke）形态；小程序端 wx.openBusinessView 的
        // 参数表只有 businessType + extraData）。写成 queryString ⇒ 真机报「非法的参数」。
        // 官方：https://pay.weixin.qq.com/doc/v3/partner/4012677915
        extraData: {
          apply_permissions_token: res.signFormHtml
        },
        success: () => {
          showSuccess('已发起授权，确认后自动生效');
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
      // #endif
      return;
    }
    account.value = await consumerApi.account();
    // lane B：刷新后账户未开通时不得报开通成功、不得跳购物（后端 message 也可能只是受理回执）。
    if (account.value?.payscoreEnabled) {
      if (pendingChannel.value === 'WECHAT') pendingChannel.value = '';
      showSuccess(res.message || '开通成功');
      if (fromOpen.value) {
        setTimeout(goShop, 600);
      }
    } else {
      pendingChannel.value = 'WECHAT';
      err.value = '开通申请已提交，生效后即可开门；若长时间未生效请稍后重试';
    }
  } catch (e) {
    err.value = e instanceof Error ? e.message : '开通失败';
  } finally {
    signing.value = false;
  }
}

async function onSignAlipay() {
  if (!account.value || signingAlipay.value) return;
  signingAlipay.value = true;
  err.value = '';
  try {
    const res = await consumerApi.signAlipayAgreement();
    if (res.pending && res.signFormHtml) {
      // 生产：支付宝内 H5 自动提交签约表单；微信小程序不内嵌支付宝签约
      let isH5Runtime = false;
      // #ifdef H5
      isH5Runtime = true;
      // #endif
      if (isH5Runtime && typeof document !== 'undefined') {
        const blob = new Blob([res.signFormHtml], { type: 'text/html;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        // 页面即将整体跳走，blob URL 不会有机会再被引用——延迟回收防泄漏（审计 B3）。
        // 60s 足够覆盖慢网下签约表单的提交；签约页起来后本页已卸载。
        setTimeout(() => URL.revokeObjectURL(url), 60_000);
        globalThis.location.href = url;
        return;
      }
      // 2026-12-10 用户确认芝麻先享尚未开通：MP 端不暴露签约按钮（见模板注释），
      // 本分支只是后端万一返回 pending 时的兜底，文案与「未开通」的事实一致。
      await showConfirm({
        title: '支付宝免密暂未开通',
        content: '支付宝免密（芝麻先享）尚未开通，暂无法签约。可先充值余额，用余额预授权开门。',
        showCancel: false
      });
      account.value = await consumerApi.account();
      return;
    }
    account.value = await consumerApi.account();
    // lane B：同支付分，刷新后未开通不得报开通成功、不得跳购物。
    if (account.value?.alipayAgreementEnabled) {
      if (pendingChannel.value === 'ALIPAY') pendingChannel.value = '';
      showSuccess(res.message || '开通成功');
      if (fromOpen.value) {
        setTimeout(goShop, 600);
      }
    } else {
      pendingChannel.value = 'ALIPAY';
      err.value = '开通申请已提交，生效后即可开门；若长时间未生效请稍后重试';
    }
  } catch (e) {
    err.value = e instanceof Error ? e.message : '开通失败';
  } finally {
    signingAlipay.value = false;
  }
}

function goRecharge() {
  uni.navigateTo({ url: '/pages/recharge/recharge' });
}

function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}
</script>

<style scoped>
.page-root {
  min-height: 100%;
  background: var(--card-bg);
  padding: 0;
  box-sizing: border-box;
}
.page-body {
  /* 2026-10-23 三页侧距统一走 --page-gutter token（help/member/verify 口径一致） */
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
.steps {
  display: flex;
  align-items: center;
  justify-content: center;
  margin: 0 0 20rpx;
  padding: var(--gap-md) 22rpx;
  border-radius: var(--radius-card);
  background: var(--page-bg);
  border: 1rpx solid var(--color-border-subtle);
}
.step {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--gap-xs);
}
.step-dot {
  width: 56rpx;
  height: 56rpx;
  border-radius: 50%;
  background: var(--card-border);
  color: var(--text-muted);
  font-size: var(--font-size-md);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
}
.step.active .step-dot,
.step.done .step-dot {
  background: linear-gradient(135deg, var(--brand), var(--brand));
  color: var(--white);
}
.step-label {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
}
.step.active .step-label,
.step.done .step-label {
  color: var(--brand);
  font-weight: 600;
}
.step-line {
  width: 120rpx;
  height: 4rpx;
  background: var(--card-border);
  margin: 0 var(--gap-sm) 28rpx;
}
.step-line.done {
  background: var(--brand);
}
.card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-lg);
  margin: 0;
  border: none;
  box-shadow: none;
}
/*
 * 块级按钮槽：小程序自定义组件默认 inline 级 + .app-btn--block 宽 100%
 * ⇒ 相邻两个 app-button 零间距贴死；页面样式进不去组件内部，间距只能挂在 wrapper 上。
 */
.btn-slot + .btn-slot {
  margin-top: 20rpx;
}
/*
 * 从「我的」页未开通 chip 跳转过来时的**目标按钮引导**（2026-10-08）。
 * 取证：后端 24h 日志零签约请求 —— 用户到了开通页却没按对应按钮。两个大按钮并排，
 * 「下一步按哪个」必须有显式指向。脉冲只加在包裹层（页面自有节点，无样式隔离问题）；
 * app-button 内部选不中（lessons #288），所以用外圈描边 + 下方提示行。
 */
.btn-slot.sign-pulse {
  border-radius: var(--radius-btn, 16rpx);
  animation: sign-pulse-ring 1.6s ease-out infinite;
}
@keyframes sign-pulse-ring {
  0% {
    box-shadow: 0 0 0 0 rgba(13, 148, 136, 0.45);
  }
  70% {
    box-shadow: 0 0 0 16rpx rgba(13, 148, 136, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(13, 148, 136, 0);
  }
}
.sign-pulse-hint {
  display: block;
  margin-top: 10rpx;
  text-align: center;
  font-size: var(--font-size-caption);
  font-weight: 600;
  color: var(--brand);
}
.card-title {
  font-size: var(--font-size-xl);
  font-weight: 600;
  color: var(--color-text-primary);
  display: block;
}
.card-desc {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  margin: 12rpx 0 28rpx;
  display: block;
  line-height: 1.5;
}
.field-label {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  margin-bottom: 12rpx;
  margin-top: var(--gap-xs);
}
.input {
  width: 100%;
  min-height: 88rpx;
  height: 88rpx;
  line-height: 1.4;
  background: var(--page-bg);
  border: 1rpx solid var(--card-border);
  border-radius: var(--radius-panel);
  padding: 0 var(--page-gutter);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-lg);
  color: var(--color-text-primary);
  box-sizing: border-box;
}
.btn-stack > .app-btn + .app-btn {
  margin-top: var(--gap-sm);
}
.btn-hover {
  opacity: 0.85;
}
.err {
  color: var(--color-danger);
  font-size: var(--font-size-body);
  margin-top: var(--gap-sm);
  display: block;
}
.status-row {
  display: flex;
  justify-content: space-between;
  padding: 20rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.status-label {
  font-size: var(--font-size-md);
  color: var(--text-subtle);
}
.status-val {
  font-size: var(--font-size-md);
  color: var(--color-text-primary);
}
.hint {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  margin-top: var(--gap-md);
  display: block;
  line-height: 1.5;
}
.link {
  color: var(--color-link-secondary);
  font-size: var(--font-size-md);
  margin-top: 20rpx;
  /* 2026-12-14 热区可证（文字链） */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.done-card {
  text-align: center;
  padding: 48rpx var(--gap-lg);
}
/*
 * 微信支付分品牌标语容器（CB-067 规范 P6）：
 * 「不得在标语周围添加任何文本」⇒ 标语独立成块并留足间距（上下各 24rpx），
 * 不得与标题/描述贴在一起被读成一句话。
 */
.done-score-slogan {
  margin: var(--gap-md) 0;
  display: flex;
  justify-content: center;
}
.done-icon {
  font-size: 88rpx;
  display: block;
  margin-bottom: var(--gap-sm);
  color: var(--brand);
}
.done-title {
  font-size: var(--font-size-h3);
  font-weight: 600;
  color: var(--color-text-primary);
  display: block;
}
.done-desc {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  margin: 12rpx 0 var(--gap-sm);
  display: block;
}
.done-meta {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  margin-bottom: 28rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
</style>
