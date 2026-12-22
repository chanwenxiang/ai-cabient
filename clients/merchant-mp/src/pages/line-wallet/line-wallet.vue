<template>
  <WalletPage v-if="canView" ref="walletRef" role="line" />
  <view v-else class="denied-wrap">
    <empty-state
      icon="/static/menu/wallet.png"
      :title="meFromServer ? '无线长钱包查看权限' : '网络异常，暂时无法确认权限'"
      :hint="meFromServer ? '当前账号未绑定线长身份或无查看权限' : '请检查网络后重试'"
    >
      <app-button label="返回" @click="goBack" />
    </empty-state>
  </view>
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue';
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import WalletPage from '@/components/WalletPage.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';

const { me, meFromServer, refresh } = useMerchantMe();
// M-14：与商户钱包页同口径的权限门（只认服务端态），无权限给空态而非后端 403 原文。
const canView = computed(
  () => !!me.value && meFromServer.value && hasPerm(me.value, 'merchant:line-wallet:view')
);

const walletRef = ref<{ reload: () => Promise<void> } | null>(null);

onPullDownRefresh(async () => {
  try {
    await walletRef.value?.reload();
  } finally {
    uni.stopPullDownRefresh();
  }
});

onShow(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const hadView = canView.value;
  if (!me.value || !meFromServer.value) {
    try {
      await refresh();
    } catch {
      seedMerchantMeDisplayCache(me);
    }
  }
  if (!hadView && canView.value) {
    await nextTick();
    await walletRef.value?.reload();
  }
});

function goBack() {
  uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
}
</script>
