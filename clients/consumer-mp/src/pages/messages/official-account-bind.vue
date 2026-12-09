<template>
  <view class="page-root">
    <web-view v-if="url" :src="url" @load="onWebviewLoad" />
    <!-- 地址无效：走共享 error-state，与其它页的错误态同一形态（返回靠本页原生导航栏，不另加按钮）。
         本页是 web-view 页，必须保留原生导航栏（web-view 会铺满整页并盖住自绘顶栏）。 -->
    <view v-else class="empty">
      <error-state title="绑定地址无效" hint="请返回消息中心重新发起绑定" :show-retry="false" />
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { onLoad } from '@dcloudio/uni-app';
import { API_BASE_URL } from '@/config/api';
import { consumerApi } from '@/utils/consumer-api';
import { isOfficialBindCallbackUrl } from '@/utils/notify';

// 2026-12-09：与商户端同——回调成功后 web-view 回退会重载一次性票据的 bridge 页
// 看到「链接失效」。加载回调页时查权威状态，已绑定则自动返回。
let autoReturned = false;
function onWebviewLoad(e: { detail?: { src?: string } }) {
  const src = String(e?.detail?.src || '');
  if (autoReturned || !isOfficialBindCallbackUrl(src)) return;
  void consumerApi
    .wechatOfficialStatus()
    .then((st) => {
      if (st?.bound && !autoReturned) {
        autoReturned = true;
        uni.showToast({ title: '服务号通知已绑定', icon: 'success' });
        setTimeout(() => uni.navigateBack(), 500);
      }
    })
    .catch(() => {
      /* 状态查询失败不打扰 */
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
  padding: 96rpx var(--gap-lg);
  text-align: center;
}
</style>
