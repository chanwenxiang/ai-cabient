<template>
  <view class="page">
    <app-nav-bar title="公告详情" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="loading && !item" class="card state">{{ UI_COPY.loading }}</view>
      <error-state
        v-else-if="error && !item"
        :title="error"
        :hint="
          missingId
            ? '请从「通知公告」列表点开一条公告'
            : notFound
              ? '该公告可能已下线，可返回列表查看其他公告'
              : '请检查网络后重试'
        "
        :show-retry="!missingId && !notFound"
        @retry="() => load()"
      >
        <!-- MA-501：服务端 404（不存在/已下线）与缺参同判——重试读的还是同一个 id 必然再失败，改指路 -->
        <app-button v-if="missingId || notFound" label="返回公告列表" @click="goList" />
      </error-state>
      <view v-else-if="item" class="card article">
        <view class="meta">
          <text
            v-if="priorityLabel(item.priority)"
            class="tag"
            :class="priorityClass(item.priority)"
          >
            {{ priorityLabel(item.priority) }}
          </text>
          <text class="time">{{ formatTime(item.publishAt) }}</text>
        </view>
        <text class="title">{{ item.title }}</text>
        <text class="content">{{ item.content }}</text>
      </view>
    </view></view
  >
</template>

<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app';
import { useAnnouncementDetail } from '@aicabinet/shared-uni/announcements';
import { merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

const {
  loading,
  error,
  missingId,
  notFound,
  item,
  load,
  formatTime,
  priorityLabel,
  priorityClass
} = useAnnouncementDetail((id) => merchantApi.getAnnouncement(id));

function goList() {
  uni.redirectTo({
    url: '/pages/announcements/announcements',
    fail: () => uni.reLaunch({ url: '/pages/announcements/announcements' })
  });
}

onLoad((query) => {
  const announceId = Number(query?.id || 0);
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  load(announceId);
});
</script>

<style scoped>
.page {
  padding: 0;
  min-height: 100vh;
  box-sizing: border-box;
}
.card {
  background: var(--card-bg, #ffffff);
  border-radius: var(--radius-card);
  padding: var(--gap-lg) 28rpx;
  box-shadow: 0 8rpx 24rpx rgba(13, 148, 136, 0.06);
}
.state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--gap-sm);
  color: var(--text-muted);
}
.meta {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: var(--gap-sm);
}
.tag {
  font-size: var(--font-size-sm);
  line-height: 1;
  padding: var(--gap-xs) 12rpx;
  border-radius: var(--radius-pill);
  font-weight: 600;
}
.tag.high {
  color: var(--warning, #b45309);
  background: #f5e7dd;
}
.tag.urgent {
  color: var(--color-danger);
  background: #f7e4e4;
}
.time {
  color: var(--text-subtle);
  font-size: var(--font-size-caption);
}
.title {
  display: block;
  font-size: var(--font-size-h2);
  font-weight: 700;
  color: var(--brand-deep);
  line-height: 1.35;
  margin-bottom: var(--gap-md);
}
.content {
  display: block;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: var(--font-size-lg);
  color: var(--text-muted, #334155);
  line-height: 1.75;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter, var(--gap-md))
    calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
</style>
