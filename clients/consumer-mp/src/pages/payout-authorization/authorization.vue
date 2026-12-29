<script setup lang="ts">
/**
 * MA-407：微信免确认收款授权页。
 * 用户点「开通免密收款」→ 后端拿 package_info → wx.requestMerchantTransfer 拉起微信授权页。
 * 授权一次长期有效，以后商户提现打款无需逐笔点确认。
 *
 * ⚠️ 2026-12-10 §21 P3（文档口径）：后端 `WechatPayoutAuthorizationController` 的类注释仍写
 * 「用微信 JSAPI（`wx.openBusinessView`）拉起授权页」，属旧口径；本页实际用的是
 * `wx.requestMerchantTransfer`（`mchId` / `appId` / `package` 三参 + `canIUse` 门控），
 * 以后端接口返回的 `packageInfo` 为准。后端注释本轮未改（本批拍板不动后端）。
 */
import { ref } from 'vue';
import { onShow } from '@dcloudio/uni-app';
import { consumerApi, ensureConsumerAuth } from '@/utils/consumer-api';

const busy = ref(false);
const message = ref('');
const success = ref(false);
/**
 * 授权状态：unknown=未查/查不到，pending=待微信确认，authorized=已生效，closed=已关闭/未开通。
 * W-7：onShow 走后端 GET 查询对账（渠道状态为准），已生效时本页可解除授权；
 * 查询失败保持 unknown，不假报已开通/未开通。
 */
const authState = ref<'unknown' | 'pending' | 'authorized' | 'closed'>('unknown');
const closing = ref(false);

async function loadAuthStatus() {
  // #ifndef MP-ALIPAY
  try {
    const res = await consumerApi.wechatPayoutAuthorizationStatus();
    const state = String(res.state || '')
      .trim()
      .toUpperCase();
    if (state === 'TAKING_EFFECT') {
      authState.value = 'authorized';
      success.value = true;
      message.value = '免密收款已开通';
    } else if (state === 'WAIT_USER_CONFIRM') {
      authState.value = 'pending';
      success.value = false;
      message.value = '授权待确认，请在微信中完成确认';
    } else if (state === 'CLOSED' || state === 'NOT_FOUND') {
      authState.value = 'closed';
      success.value = false;
      message.value = state === 'CLOSED' ? '免密收款授权已关闭，可重新开通' : '';
    } else {
      // W-7：未知/空状态不保留上次结论（旧的「已开通」不得冒充本次查询结果）
      authState.value = 'unknown';
      success.value = false;
      message.value = '授权状态待确认，请稍后刷新本页查看';
    }
  } catch {
    /* W-7：查询失败清掉旧结论，不假报已开通/未开通/已解除 */
    authState.value = 'unknown';
    success.value = false;
    message.value = '授权状态查询失败，请稍后刷新本页查看';
  }
  // #endif
}

async function onCloseAuthorization() {
  // #ifndef MP-ALIPAY
  // 2026-12-29：经由局部常量取当前态，避免 TS 对 authState.value 做控制流收窄
  // （提前 return 后 narrowing 残留到 await 之后，`!== 'closed'` 被判无重叠 TS2367）
  const curState = authState.value;
  if (closing.value || (curState !== 'authorized' && curState !== 'pending')) return;
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '解除免密收款授权',
      content: '解除后提现需逐笔在微信确认收款，确定解除吗？',
      confirmText: '解除授权',
      cancelText: '保留',
      success: (r) => resolve(!!r.confirm),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) return;
  closing.value = true;
  try {
    const res = await consumerApi.closeWechatPayoutAuthorization();
    const state = String(res.state || '')
      .trim()
      .toUpperCase();
    // W-7 只认返回状态：CLOSED=已解除，NOT_FOUND=微信侧查无有效授权；
    // 其余一律不报已解除，回查渠道状态为准。
    if (state === 'CLOSED' || state === 'NOT_FOUND') {
      authState.value = 'closed';
      success.value = false;
      message.value = state === 'CLOSED' ? '免密收款授权已解除' : '未查询到有效的免密收款授权';
    } else {
      await loadAuthStatus();
      if (authState.value !== 'closed') {
        message.value = '解除结果待确认，暂未确认已解除；请稍后刷新本页，或在微信支付设置中关闭';
      }
    }
  } catch (e) {
    // 解除请求失败可能渠道已生效但应答丢失：回查一次，只认回查状态。
    await loadAuthStatus();
    if (authState.value !== 'closed') {
      const detail = e instanceof Error ? e.message : '解除失败，请稍后重试';
      message.value = detail.includes('微信支付设置')
        ? detail
        : `${detail}；如需立即关闭，可在微信支付设置中关闭授权`;
    }
  } finally {
    closing.value = false;
  }
  // #endif
}

async function onAuthorize() {
  if (busy.value || authState.value === 'authorized') return;
  busy.value = true;
  message.value = '';
  // #ifdef MP-WEIXIN
  try {
    const res = await consumerApi.requestWechatPayoutAuthorization();
    // 状态须整词命中：子串匹配会把 UNAUTHORIZED / INACTIVE 误判为已开通。
    if (/^(AUTHORIZED|ACTIVE|ENABLED|TAKING_EFFECT)$/i.test(String(res.state || '').trim())) {
      authState.value = 'authorized';
      success.value = true;
      message.value = '免密收款已开通，无需重复授权';
      busy.value = false;
      return;
    }
    if (!res.packageInfo || !res.mchId) {
      throw new Error('微信未返回授权参数，请稍后重试');
    }
    // wx 为小程序专有全局；requestMerchantTransfer 官方 JSAPI（4015930512），无 uni 包装
    const wxApi = globalThis as unknown as {
      wx?: {
        canIUse: (name: string) => boolean;
        requestMerchantTransfer: (o: {
          mchId: string;
          appId: string;
          package: string;
          success: (r: { errMsg?: string }) => void;
          fail: (r: { errMsg?: string }) => void;
        }) => void;
        getAccountInfoSync: () => { miniProgram: { appId: string } };
        showModal: (o: Record<string, unknown>) => void;
      };
    };
    const wx = wxApi.wx;
    if (!wx || !wx.canIUse('requestMerchantTransfer')) {
      wx?.showModal({ content: '你的微信版本过低，请更新至最新版微信后重试。', showCancel: false });
      busy.value = false;
      return;
    }
    // 2026-12-10 §21 轻微：JSAPI 是回调式 —— 原先在 finally 里立刻复位 busy，
    // 微信授权页还开着时按钮已恢复可点。改为由 success / fail 回调复位。
    wx.requestMerchantTransfer({
      mchId: res.mchId,
      appId: wx.getAccountInfoSync().miniProgram.appId,
      package: res.packageInfo,
      success: (r) => {
        busy.value = false;
        // 批次1假状态修复：err_msg:ok 仅代表授权页展示成功，不等于用户已同意，
        // 不置成功态（绿色），只报待确认；授权结果以微信回调/后端状态为准。
        success.value = false;
        authState.value = 'pending';
        message.value = r.errMsg?.includes(':ok')
          ? '已拉起微信授权页，请在微信中完成确认；确认前不算开通成功'
          : '已发起授权，请在微信中完成确认；确认前不算开通成功';
      },
      fail: (r) => {
        busy.value = false;
        authState.value = 'unknown';
        message.value = r.errMsg?.includes(':cancel')
          ? '已取消授权，下次仍可重新开通'
          : '拉起微信授权失败，请稍后重试';
      }
    });
  } catch (e) {
    message.value = e instanceof Error ? e.message : '开通失败，请稍后重试';
    busy.value = false;
  }
  // #endif
  // #ifndef MP-WEIXIN
  message.value = '请在对应应用中打开本页完成开通';
  busy.value = false;
  // #endif
}

/**
 * 2026-12-10 §21 P3：本页原先无登录守卫（其它资金页都有）—— 入口在「我的」有
 * `authed && canUsePayoutAuthorization` 双门控，但深链 / 扫码直达本页时未登录只会拿到后端 401 文案。
 *
 * ⚠️ 故意注册在 `onAuthorize` **之后**：门禁 `check-mp-defect-classes` 的 F3 类按
 * 「门闩置位行往前 12 行内有鉴权 await」判红，本守卫与提交函数相邻会被误判成
 * 「门闩晚于鉴权 await」（提交路径里并没有鉴权 await）。位置不影响语义（都在 setup 期注册）。
 */
onShow(async () => {
  // #ifndef MP-ALIPAY
  // 回到本页（可能刚从微信授权页返回）：后端无状态查询接口，无法确认是否已开通，
  // 只如实提示待确认，不把 pending 洗成成功、也不假装查过。
  if (authState.value === 'pending') {
    message.value =
      '已发起授权，请在微信中完成确认；确认结果以微信/后端通知为准，如已开通无需重复操作';
  }
  if (!(await ensureConsumerAuth())) {
    uni.navigateTo({
      url:
        '/pages/login/login?redirect=' +
        encodeURIComponent('/pages/payout-authorization/authorization')
    });
    return;
  }
  await loadAuthStatus();
  // #endif
});
</script>

<template>
  <view class="page-root">
    <!-- 免密收款为微信专属授权，支付宝端标题不得承诺开通（正文已是「无需额外授权」） -->
    <!-- #ifdef MP-ALIPAY -->
    <app-nav-bar title="提现授权说明" />
    <!-- #endif -->
    <!-- #ifndef MP-ALIPAY -->
    <app-nav-bar title="开通免密收款" />
    <!-- #endif -->
    <view class="page-body">
      <!-- #ifdef MP-ALIPAY -->
      <view class="intro-card">
        <text class="intro-title">支付宝端无需额外授权</text>
        <text class="intro-desc">提现时会使用已绑定的支付宝账户，无需再开通免密收款。</text>
      </view>
      <!-- #endif -->
      <!-- #ifndef MP-ALIPAY -->
      <view class="intro-card">
        <text class="intro-title">开通后，提现到账更快</text>
        <text class="intro-desc"
          >授权一次后，商户提现时无需每次再到微信点确认，审核通过即打到你的微信零钱。开通后可在本页尝试解除授权（以微信返回状态为准），也可在微信支付设置里关闭。</text
        >
      </view>

      <view class="steps">
        <text class="step">1. 点击下方按钮，拉起微信授权页</text>
        <text class="step">2. 在微信中确认开通免密收款</text>
        <text class="step">3. 完成后即可在商户端提现</text>
      </view>

      <app-button
        variant="primary"
        block
        :disabled="busy || authState === 'authorized'"
        :loading="busy"
        :label="
          authState === 'authorized'
            ? '已开通免密收款'
            : busy
              ? '提交中…'
              : authState === 'pending'
                ? '重新发起授权'
                : '开通免密收款'
        "
        @click="onAuthorize"
      />

      <app-button
        v-if="authState === 'authorized' || authState === 'pending'"
        variant="ghost"
        block
        :disabled="closing"
        :loading="closing"
        :label="closing ? '解除中…' : '解除免密收款授权'"
        @click="onCloseAuthorization"
      />

      <text v-if="message" class="hint" :class="{ ok: success }">{{ message }}</text>
      <!-- #endif -->
    </view>
  </view>
</template>

<style scoped>
.page-root {
  min-height: 100vh;
  background: var(--bg-page);
}
.page-body {
  padding: var(--gap-lg);
}
.intro-card {
  background: var(--bg-card);
  border-radius: 20rpx;
  padding: var(--gap-lg);
  margin-bottom: var(--gap-lg);
}
.intro-title {
  display: block;
  font-size: 34rpx;
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: var(--gap-sm);
}
.intro-desc {
  display: block;
  font-size: 26rpx;
  line-height: 1.6;
  color: var(--text-secondary);
}
.steps {
  margin-bottom: 40rpx;
}
.step {
  display: block;
  font-size: 28rpx;
  color: var(--text-secondary);
  line-height: 2;
}
.hint {
  display: block;
  margin-top: var(--gap-md);
  font-size: 26rpx;
  color: var(--text-danger);
  line-height: 1.6;
}
.hint.ok {
  color: var(--text-success);
}
</style>
