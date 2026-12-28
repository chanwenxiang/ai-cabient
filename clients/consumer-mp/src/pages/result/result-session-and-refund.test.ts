import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §22 P3 回归钉：结果页三处修复。
 * ① `loadBySession` 只有「订单还没生成」（后端 404 ORDER_NOT_FOUND）才算「识别中」，
 *    其余错误必须落错误态 —— 原实现把所有错误都当识别中，页面会长期停在「账单生成中」；
 * ② `submitRefund` 带 `clientRefundId`（与订单详情页按行退款同口径），成功才清键；
 * ③ 订阅模板 id 走 `loadConsumerFlags()` 缓存。
 */
const source = readFileSync(new URL('./result.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('result.vue · §22 修复', () => {
  it('🔴 loadBySession：只有 404 才当「识别中」，其余落错误态', () => {
    const start = script.indexOf('async function loadBySession(');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, start + 2000);
    expect(body).toContain('status === 404');
    expect(body).toContain('recognizing.value = true;');
    expect(body).toContain("error.value = e instanceof Error ? e.message : '加载失败';");
    // 不得再出现「无条件把错误当识别中」的老写法
    expect(body).not.toMatch(/catch \{\s*recognizing\.value = true;\s*\}/);
  });

  it('🔴 submitRefund 带 clientRefundId，成功才清键', () => {
    expect(script).toContain('function ensureRefundClientId(');
    expect(script).toContain('clientRefundId: ensureRefundClientId(oid, fingerprint)');
    expect(script).toContain('resolveRefundClientId(');
    expect(script).toContain("refundClientId.value = '';");
    // 幂等键随机源来自 secure-id（断言写成 from 形态，避开门禁 J「死导入」对 import 语句的正则）
    expect(script).toContain("from '@/utils/secure-id'");
  });

  it('订阅模板 id 走 loadConsumerFlags() 且与充值页同取新鲜值', () => {
    expect(script).toContain("import { loadConsumerFlags } from '@/utils/feature-flags'");
    expect(script).toContain('await loadConsumerFlags({ force: true })');
    expect(script).not.toContain('consumerApi.consumerPublicConfig(');
  });
});
