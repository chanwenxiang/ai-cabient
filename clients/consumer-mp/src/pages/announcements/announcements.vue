<template>
  <view class="page page-root">
    <app-nav-bar title="通知公告" />
    <offline-pill />
    <view class="page-body">
      <list-skeleton v-if="loading && !list.length" :rows="3" label="公告" />
      <view v-else-if="error && !list.length" class="state">
        <text class="err">{{ error }}</text>
        <app-button label="重试" @click="load" />
      </view>
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/notice.png"
        title="暂无通知公告"
        hint="平台维护、活动与规则变更会在这里发布"
      >
        <app-button label="扫码购物" @click="goShop" />
      </empty-state>
      <view v-else class="list">
        <view
          v-for="item in list"
          role="button"
          :key="item.announceId"
          class="card"
          hover-class="card-hover"
          @click="goDetail(item.announceId)"
        >
          <view class="card-head">
            <text
              v-if="priorityLabel(item.priority)"
              class="tag"
              :class="priorityClass(item.priority)"
            >
              {{ priorityLabel(item.priority) }}
            </text>
            <text v-if="typeLabel(item.announceType)" class="tag type">{{
              typeLabel(item.announceType)
            }}</text>
            <text v-if="unread(item.announceId)" class="unread-dot" aria-label="未读">新</text>
            <text class="time">{{ formatTime(item.publishAt) }}</text>
          </view>
          <text class="title">{{ item.title }}</text>
          <text class="preview">{{ previewText(item.content) }}</text>
          <text v-if="expireHint(item.expireAt)" class="expire">{{
            expireHint(item.expireAt)
          }}</text>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { displayLabel } from '@aicabinet/shared-dict';
import OfflinePill from '@/components/offline-pill.vue';
import { useAnnouncementsList } from '@aicabinet/shared-uni/announcements';
import { consumerApi } from '@/utils/consumer-api';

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
} = useAnnouncementsList(() => consumerApi.listAnnouncements(), { previewMax: 72 });

function typeLabel(t?: string) {
  const v = String(t || '').toUpperCase();
  if (!v) return '';
  if (v === 'MAINTENANCE') return '维护';
  if (v === 'ACTIVITY' || v === 'CAMPAIGN') return '活动';
  if (v === 'RULE' || v === 'POLICY') return '规则';
  if (v === 'SYSTEM') return '系统';
  // 未知类型走字典，不裸露英文码
  return displayLabel('announcement_type', v, '未知类型');
}

function expireHint(expireAt?: string) {
  if (!expireAt) return '';
  const t = new Date(expireAt).getTime();
  if (!Number.isFinite(t)) return '';
  const diff = t - Date.now();
  if (diff <= 0) return '已过展示期';
  const days = Math.ceil(diff / (24 * 60 * 60 * 1000));
  if (days <= 3) return `展示至 ${formatTime(expireAt)} · 即将下线`;
  return `展示至 ${formatTime(expireAt)}`;
}

onShow(() => {
  void load();
});

onPullDownRefresh(() => Promise.resolve(load()).finally(() => uni.stopPullDownRefresh()));

function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}
</script>

<style scoped>
.page {
  min-height: 100%;
  padding: 0;
  background: var(--page-bg);
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
/* 2026-12-14 热区可证：公告卡用全局 .card（整卡可点），本页补显式两轴 */
.card {
  min-width: 88rpx;
  min-height: 88rpx;
}
.state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--gap-sm);
  padding: 80rpx var(--page-gutter);
  color: var(--text-muted);
  font-size: var(--font-size-md);
}
.err {
  color: var(--color-danger);
  text-align: center;
}
.retry {
  margin-top: var(--gap-xs);
  background: var(--brand);
  color: var(--white);
  border: none;
}
.list {
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
/* 2026-12-13 CB-103：页级 .card 覆写已删（背景/圆角/内边距/阴影全部走 App.vue 全局 .card + 令牌） */
.card-hover {
  opacity: 0.92;
}
.card-head {
  display: flex;
  flex-wrap: wrap;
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
.tag.type {
  color: var(--brand-deep);
  background: var(--brand-soft);
}
.tag.high {
  color: var(--warning);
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
}
.time {
  color: var(--text-muted);
  font-size: var(--font-size-caption);
  margin-left: auto;
}
.title {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 650;
  color: var(--text-primary);
  line-height: 1.4;
}
.preview {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  line-height: 1.55;
}
.expire {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-sm);
  color: var(--warning);
}
</style>
