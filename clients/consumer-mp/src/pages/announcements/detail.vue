<template>
  <view class="page">
    <app-nav-bar title="公告详情" />
    <view v-if="loading && !item" class="state">{{ UI_COPY.loading }}</view>
    <view v-else-if="error && !item" class="state">
      <text class="err">{{ error }}</text>
      <!-- MA-035/MA-501：「缺编号」与「服务端 404（不存在/已下线）」都不可通过重试恢复——
           重试读的还是同一个 id ⇒ 必然再失败。两类都改指路「返回公告列表」，只留网络类错误给重试。 -->
      <text v-if="missingId" class="hint">请从「通知公告」列表点开一条公告</text>
      <text v-else-if="notFound" class="hint">该公告可能已下线，可返回列表查看其他公告</text>
      <app-button v-if="!missingId && !notFound" label="重试" @click="() => load()" />
      <app-button v-else label="返回公告列表" @click="goList" />
    </view>
    <view v-else-if="item" class="article">
      <view class="meta">
        <text v-if="priorityLabel(item.priority)" class="tag" :class="priorityClass(item.priority)">
          {{ priorityLabel(item.priority) }}
        </text>
        <text v-if="typeLabel(item.announceType)" class="tag type">{{
          typeLabel(item.announceType)
        }}</text>
        <text class="time">{{ formatTime(item.publishAt) }}</text>
      </view>
      <text class="title">{{ item.title }}</text>
      <text v-if="item.expireAt" class="expire">展示至 {{ formatTime(item.expireAt) }}</text>
      <text v-if="scopeText(item.targetScope)" class="scope">{{
        scopeText(item.targetScope)
      }}</text>
      <text class="content">{{ item.content }}</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { displayLabel } from '@aicabinet/shared-dict';
import { useAnnouncementDetail } from '@aicabinet/shared-uni/announcements';
import { consumerApi } from '@/utils/consumer-api';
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
} = useAnnouncementDetail((id) => consumerApi.getAnnouncement(id));

function goList() {
  uni.redirectTo({
    url: '/pages/announcements/announcements',
    fail: () => uni.reLaunch({ url: '/pages/announcements/announcements' })
  });
}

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

function scopeText(scope?: string) {
  const s = String(scope || '').toUpperCase();
  if (!s || s === 'ALL' || s === 'CONSUMER') return '';
  if (s === 'MERCHANT') return '面向商户（本页仅作同步查阅）';
  return `适用范围：${scope}`;
}

let currentId = 0;

onLoad((query) => {
  currentId = Number(query?.id || 0);
  load(currentId);
});

// 页面声明 enablePullDownRefresh：下拉重载并必须 stopPullDownRefresh，避免转圈不回
onPullDownRefresh(async () => {
  try {
    await load(currentId);
  } finally {
    uni.stopPullDownRefresh();
  }
});
</script>

<style scoped>
.page {
  min-height: 100%;
  padding: 0 0 64rpx;
  background: var(--card-bg);
  box-sizing: border-box;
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
.hint {
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  text-align: center;
}
.retry {
  background: var(--brand);
  color: var(--white);
  border: none;
}
.article {
  margin: 20rpx var(--page-gutter) 0;
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  padding: 28rpx var(--page-gutter);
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
.tag.type {
  color: var(--brand);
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
.time {
  color: var(--text-subtle);
  font-size: var(--font-size-caption);
}
.title {
  display: block;
  font-size: var(--font-size-h2);
  font-weight: 700;
  color: var(--text-primary);
  line-height: 1.35;
  margin-bottom: var(--gap-sm);
}
.expire,
.scope {
  display: block;
  margin-bottom: 12rpx;
  font-size: var(--font-size-caption);
  color: var(--warning);
}
.scope {
  color: var(--text-muted);
}
.content {
  display: block;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: var(--font-size-lg);
  color: var(--text-muted);
  line-height: 1.75;
}
</style>
