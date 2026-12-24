import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-24 第四轮报告快赢回归钉（A6/A7/A10/A14，消费者小程序）。
 * 源码断言口径与同目录既有 *-test.ts 一致；真机行为仍需 mp-weixin 验收。
 */
const index = readFileSync(new URL('./index/index.vue', import.meta.url), 'utf8');
const result = readFileSync(new URL('./result/result.vue', import.meta.url), 'utf8');
const coupons = readFileSync(new URL('./coupons/coupons.vue', import.meta.url), 'utf8');
const marketing = readFileSync(new URL('./marketing/index.vue', import.meta.url), 'utf8');
const api = readFileSync(new URL('../utils/consumer-api.ts', import.meta.url), 'utf8');

describe('A6 扫码失败手动输柜号兜底', () => {
  it('失败打开手输并预填上次柜号，取消不弹层', () => {
    expect(index).toContain('function openManualEntry()');
    expect(index).toContain("uni.getStorageSync('last_device_id')");
    expect(index).toContain("if (outcome.status !== 'cancelled') openManualEntry();");
    expect(index).not.toContain('if (showManualEntry.value) showManual.value = true;');
  });
});

describe('A7 去人为延迟与并行', () => {
  it('结算完成不再 delay(1200)，识别慢 25s 给稍后再看', () => {
    expect(index).not.toContain('await delay(1200);');
    expect(index).toContain('recognitionElapsedSec.value >= 25');
  });

  it('结果页会话与会话订单两查并行', () => {
    expect(result).toContain('await Promise.all([');
    expect(result).toContain('settle(consumerApi.getSession(sid))');
    expect(result).toContain('settle(consumerApi.getSessionOrder(sid))');
  });
});

describe('A10 券包与领券', () => {
  it('券包默认可用、无设为优先使用、清旧残留', () => {
    expect(coupons).toContain("const activeTab = ref('UNUSED');");
    expect(coupons).not.toContain('pickForNextOpen');
    expect(coupons).not.toContain("label=\"设为优先使用\"");
    expect(coupons).toContain("uni.removeStorageSync('preferred_coupon_id');");
  });

  it('领券成功不强制跳券包', () => {
    expect(marketing).not.toContain('setTimeout(() => openPath(');
  });
});

describe('A14 401 登录回跳带原参数', () => {
  it('requireConsumerAuth 合并当前页参数，结果页 goLogin 带 session/order', () => {
    expect(api).toContain('function withCurrentPageParams(redirect: string)');
    expect(api).toContain('withCurrentPageParams(redirect)');
    expect(result).toContain('sessionId=${encodeURIComponent(sessionId.value)}');
    expect(result).toContain('orderId=${encodeURIComponent(order.value.orderId)}');
  });
});
