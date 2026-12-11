import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 §14（2026-12-10）回归钉：订单详情页两处修复。
 *
 * 1. 订单取不到（404 / 缺 orderId）时不得空转轮询 —— `isOrderTerminal(undefined)` 按设计返回
 *    false（「无订单/缺状态视为未终态」），原先会每 3s 打到 180s 上限（约 60 次必然 404 的请求）。
 * 2. 公开配置改走 `loadConsumerFlags()` 缓存，不再每次 onShow 直打。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），这里用**源码契约**判据。
 */
const source = readFileSync(new URL('./order-detail.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

function autoRefreshBlock() {
  const start = script.indexOf('useAutoRefresh({');
  expect(start).toBeGreaterThan(-1);
  const end = script.indexOf('});', start);
  expect(end).toBeGreaterThan(start);
  return script.slice(start, end);
}

describe('order-detail.vue · 取不到订单时停表（§14 P3）', () => {
  it('shouldContinue 先判 loadNotFound，再判终态', () => {
    const block = autoRefreshBlock();
    expect(block).toContain('if (loadNotFound.value) return false;');
    expect(block).toContain('!isOrderTerminal(order.value?.status)');
  });

  it('初次加载中不会误停表（loadNotFound 只在确定取不到时置真）', () => {
    // bootstrap / reload 的两条「取不到」出口都必须置 loadNotFound
    const hits = script.match(/loadNotFound\.value = true/g) || [];
    expect(hits.length).toBeGreaterThanOrEqual(2);
  });

  it('轮询间隔与上限未被改动', () => {
    const block = autoRefreshBlock();
    expect(block).toContain('intervalMs: 3000');
    expect(block).toContain('maxDurationMs: 180_000');
  });
});

describe('order-detail.vue · 公开配置走缓存（§14 P3）', () => {
  it('不得再直打 consumerPublicConfig', () => {
    expect(script).not.toContain('consumerApi.consumerPublicConfig(');
    expect(script).toContain('loadConsumerFlags()');
  });

  it('过期命名与 seed 语义已清理', () => {
    expect(script).not.toContain('loadSupportPhone(');
    expect(script).not.toContain('seedConsumerFlags(');
    expect(script).toContain('async function loadPublicFlags()');
  });

  it('渠道选择开关仍只在开启时才拉账号（不多发请求）', () => {
    expect(script).toContain('payChannelSelectOn.value = payChannelSelectEnabled();');
    expect(script).toContain('if (payChannelSelectOn.value) {');
  });
});
