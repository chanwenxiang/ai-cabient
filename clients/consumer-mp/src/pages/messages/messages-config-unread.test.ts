import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §22 P3 回归钉：消息中心四处修复。
 * ① `unread` ref 只写不读（角标由 `filterCountSuffix` 从 `list` 计算）⇒ 当时删掉了
 *    `notificationUnreadCount()` 请求。**2026-12-29 口径变更**：分页列表只能数到已加载
 *    的 100 条，未读角标改为服务端总数 `totalUnread`（请求 `notificationUnreadCount()` 回来，
 *    失败回退本地列表计数，不得假报 0）；旧的 `unread` ref 仍不存在（已改名 totalUnread）。
 * ② `load()` 的 `finally` 按代际收口 `loading`（迟到的旧响应不得提前关掉新请求）；
 * ③ 公开配置走 `loadConsumerFlags()` 缓存（原先在 `Promise.all` 里且未 softFallback，
 *    公开配置不可用时整页加载失败）；
 * ④ 深链不再带目标页无人消费的参数（`recharge?orderId=` / `marketing?campaignId=`）。
 */
const source = readFileSync(new URL('./messages.vue', import.meta.url), 'utf8');
// 2026-12-30：点击落点抽到纯函数 consumerMessageTarget（utils/message-list.ts）
const messageList = readFileSync(new URL('../../utils/message-list.ts', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('messages.vue · §22 修复', () => {
  it('未读总数走服务端 totalUnread，旧 unread ref 不复存在（2026-12-29）', () => {
    expect(script).not.toContain('const unread = ref(0);');
    expect(script).not.toContain('unread.value');
    expect(script).toContain('const totalUnread = ref<number | null>(null);');
    expect(script).toContain('consumerApi.notificationUnreadCount()');
    // 服务端未读数缺失/失败时回退本地列表计数，不得假报 0
    expect(script).toContain('totalUnread.value ?? list.value.filter((m) => !m.read).length');
  });

  it('loading 只由最新一代收口', () => {
    expect(script).toContain('if (seq === loadSeq) loading.value = false;');
  });

  it('公开配置走 loadConsumerFlags() 缓存', () => {
    expect(script).toContain("import { loadConsumerFlags } from '@/utils/feature-flags'");
    expect(script).toContain('loadConsumerFlags()');
    expect(script).not.toContain('consumerApi.consumerPublicConfig(');
  });

  it('深链定位参数已被目标页消费（2026-12-28 定位扫后口径）', () => {
    expect(messageList).toContain('/pages/recharge/recharge?orderId=${id}');
    expect(messageList).toContain('/pages/marketing/index?campaignId=${id}');
    expect(messageList).toContain('/pages/coupons/coupons?tab=UNUSED&couponId=${id}');
    // messages.vue 必须真消费纯函数落点跳转，不许抽走后页面另写一套无定位跳转
    expect(script).toContain('const target = consumerMessageTarget(m);');
    expect(script).toContain('uni.navigateTo({ url: target.url });');
  });
});
