<template>
  <view class="page-root">
    <web-view v-if="url" :src="url" @load="onWebviewLoad" />
    <view v-else class="empty">
      <text class="empty-title">绑定地址无效</text>
      <text class="empty-hint">请返回微信提醒页重新发起绑定</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onUnmounted, ref } from 'vue';
import { onLoad } from '@dcloudio/uni-app';
import { API_BASE_URL } from '@/config/api';
import { merchantApi } from '@/utils/merchant-api';
import { isOfficialBindCallbackUrl } from '@/utils/notify';

// 2026-12-09：回调成功后服务端只渲染静态 HTML，用户手动回退会重载一次性票据的
// bridge 页 ⇒ 看到「链接失效」误判失败。web-view 加载回调页时查权威绑定状态，
// 已绑定则自动返回（回到 notify 页 onShow 会刷新出「已绑定」）。
let autoReturned = false;
let returnTimer: ReturnType<typeof setTimeout> | null = null;
onUnmounted(() => {
  if (returnTimer !== null) clearTimeout(returnTimer);
});
function onWebviewLoad(e: { detail?: { src?: string } }) {
  const src = String(e?.detail?.src || '');
  if (autoReturned || !isOfficialBindCallbackUrl(src)) return;
  void merchantApi
    .notifyOfficialAccountStatus()
    .then((st) => {
      if (st?.bound && !autoReturned) {
        autoReturned = true;
        uni.showToast({ title: '服务号通知已绑定', icon: 'success' });
        returnTimer = setTimeout(() => uni.navigateBack(), 500);
      }
    })
    .catch(() => {
      /* 状态查询失败不打扰，用户仍可手动返回看成功页文案 */
    });
}

const url = ref('');

onLoad((opts) => {
  try {
    const raw = opts?.url ? decodeURIComponent(String(opts.url)) : '';
    const base = (
      API_BASE_URL ||
      (typeof window !== 'undefined' && window.location?.origin ? window.location.origin : '')
    ).replace(/\/+$/, '');
    const bridgePrefix = base ? `${base}/api/v2/public/wechat-official-account/bridge?ticket=` : '';
    // 前缀白名单：微信授权页，或我方同域桥接页（服务端生成，先种 nonce Cookie 再 302 授权）
    if (
      raw.startsWith('https://open.weixin.qq.com/') ||
      (bridgePrefix && /^https?:\/\//i.test(bridgePrefix) && raw.startsWith(bridgePrefix))
    ) {
      url.value = raw;
    }
  } catch {
    url.value = '';
  }
});
</script>

<style scoped>
.page-root {
  min-height: 100vh;
  background: var(--page-bg);
}
.empty {
  padding: 160rpx 48rpx;
  text-align: center;
}
.empty-title {
  display: block;
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.empty-hint {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
</style>
