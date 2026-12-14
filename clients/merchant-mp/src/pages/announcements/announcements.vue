<template>
  <view class="page">
    <app-nav-bar title="通知公告" home-url="/pages/home/home" />
    <view class="page-body">
      <list-skeleton v-if="loading && !list.length" :rows="3" label="公告" />
      <error-state v-else-if="error && !list.length" :title="error" @retry="load" />
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/notice.png"
        title="暂无平台公告"
        hint="运营发布的维护、活动与规则通知会出现在这里"
      />
      <view v-else class="wx-cells">
        <!-- MA-575：有旧数据时刷新失败不再静默——error-state 被 !list.length 挡掉，给非阻塞提示 -->
        <view
          v-if="error"
          style="
            margin: var(--gap-xs) 0;
            padding: 12rpx var(--gap-sm);
            border-radius: var(--radius-tag);
            background: var(--warning-soft, #fff7ed);
            color: var(--color-warning, var(--warning, #b45309));
            font-size: 24rpx;
          "
        >
          刷新失败，当前显示的是上次数据
        </view>
        <view
          v-for="item in list"
          role="button"
          :key="item.announceId"
          class="wx-cell"
          hover-class="wx-cell-hover"
          @click="goDetail(item.announceId)"
        >
          <view class="head">
            <text
              v-if="priorityLabel(item.priority)"
              class="tag"
              :class="priorityClass(item.priority)"
            >
              {{ priorityLabel(item.priority) }}
            </text>
            <text v-if="unread(item.announceId)" class="unread-dot" aria-label="未读">新</text>
            <text class="time">{{ formatTime(item.publishAt) }}</text>
          </view>
          <text class="title">{{ item.title }}</text>
          <text class="preview">{{ previewText(item.content) }}</text>
          <text class="action app-link-chevron">查看详情</text>
        </view>
      </view>
    </view></view
  >
</template>

<script setup lang="ts">
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { useAnnouncementsList } from '@aicabinet/shared-uni/announcements';
import { merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';

const {
  loading,
  error,
  list,
  unread,
  load,
  goDetail,
  formatTime,
  previewText,
  priorityLabel,
  priorityClass
} = useAnnouncementsList(() => merchantApi.listAnnouncements());

onShow(() => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  void load();
});

onPullDownRefresh(async () => {
  try {
    await load();
  } finally {
    uni.stopPullDownRefresh();
  }
});
</script>

<style scoped>
.page {
  padding: 0;
  min-height: 100vh;
  box-sizing: border-box;
}
.card {
  margin-bottom: 0;
}
/* 2026-12-14 热区可证：公告行用全局 .wx-cell（整行可点），补显式两轴 */
.wx-cell {
  min-width: 88rpx;
  min-height: 88rpx;
}
.state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--gap-sm);
  color: var(--text-muted);
}
.item-hover {
  opacity: 0.92;
}
.head {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: 12rpx;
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
.unread-dot {
  color: var(--white);
  background: var(--color-danger);
  font-size: var(--font-size-xs);
  line-height: 1;
  padding: 6rpx 10rpx;
  border-radius: var(--radius-pill);
  margin-left: var(--gap-xs);
}
.time {
  margin-left: auto;
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
}
.title {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 650;
  color: var(--brand-deep);
  line-height: 1.4;
}
.preview {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  line-height: 1.55;
}
.action {
  display: block;
  margin-top: var(--gap-sm);
  font-size: var(--font-size-caption);
  color: var(--brand);
  font-weight: 600;
  text-align: right;
  min-width: 140rpx;
}
.page-body {
  padding: 0 0 calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
</style>
