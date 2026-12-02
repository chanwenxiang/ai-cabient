<template>
  <view class="page-root">
    <web-view v-if="url" :src="url" />
    <view v-else class="empty">
      <text class="empty-title">绑定地址无效</text>
      <text class="empty-hint">请返回消息中心重新发起绑定</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { onLoad } from '@dcloudio/uni-app';
import { API_BASE_URL } from '@/config/api';

const url = ref('');

onLoad((opts) => {
  try {
    const raw = opts?.url ? decodeURIComponent(String(opts.url)) : '';
    const base = (
      API_BASE_URL ||
      (typeof window !== 'undefined' && window.location?.origin ? window.location.origin : '')
    ).replace(/\/+$/, '');
    const bridgePrefix = base ? `${base}/api/v2/public/wechat-official-account/bridge?ticket=` : '';
    // 前缀白名单：微信授权页，或我方同域桥接页（/bridge?ticket=，服务端生成、
    // 先种 nonce Cookie 再 302 到微信授权——2026-12-02 P1 修复，见服务端 WeChatOfficialAccountOAuthController）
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
