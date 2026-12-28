import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §22 P3 回归钉：消息中心四处修复。
 * ① `unread` ref 只写不读（角标由 `filterCountSuffix` 从 `list` 计算）⇒ 连同
 *    `notificationUnreadCount()` 请求一起删掉；
 * ② `load()` 的 `finally` 按代际收口 `loading`（迟到的旧响应不得提前关掉新请求）；
 * ③ 公开配置走 `loadConsumerFlags()` 缓存（原先在 `Promise.all` 里且未 softFallback，
 *    公开配置不可用时整页加载失败）；
 * ④ 深链不再带目标页无人消费的参数（`recharge?orderId=` / `marketing?campaignId=`）。
 */
const source = readFileSync(new URL('./messages.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('messages.vue · §22 修复', () => {
  it('删掉只写不读的 unread ref 与 notificationUnreadCount() 请求', () => {
    expect(script).not.toContain('const unread = ref(0);');
    expect(script).not.toContain('unread.value');
    expect(script).not.toContain('consumerApi.notificationUnreadCount()');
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
    expect(script).toContain('/pages/recharge/recharge?orderId=${id}');
    expect(script).toContain('/pages/marketing/index?campaignId=${id}');
    expect(script).toContain('/pages/coupons/coupons?tab=UNUSED&couponId=${id}');
  });
});
