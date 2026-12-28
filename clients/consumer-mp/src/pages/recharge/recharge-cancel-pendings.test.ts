import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §22 P3 回归钉：充值页三处修复。
 * ① 清理待支付不得假成功（逐笔失败要统计并如实提示）；
 * ② `onShow` 链补代际守卫（迟到的旧链不得覆盖新链结果，loading 只由最新一代收口）；
 * ③ 公开配置改走 `loadConsumerFlags()` 进程内缓存。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），这里用**源码契约**判据。
 */
const source = readFileSync(new URL('./recharge.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('recharge.vue · §22 修复', () => {
  it('🔴 清理待支付：不再无条件弹「已清理」，逐笔失败要统计并如实提示', () => {
    const start = script.indexOf('async function cancelPendings()');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, start + 4000);
    expect(body).toContain('const failed: string[] = [];');
    expect(body).toContain('failed.push(displayBizNo(r.orderId))');
    expect(body).toContain('showLongError(');
    expect(body).not.toContain("showSuccess('已清理')");
  });

  it('🔴 §24：清理范围不再只看首屏 20 条 —— 先分页扫全量 PENDING（有界）再确认', () => {
    expect(script).toContain('async function loadAllPendingOrders()');
    expect(script).toContain('const PENDING_SCAN_MAX_PAGES = 10;');
    expect(script).toContain('await loadAllPendingOrders()');
    expect(script).toContain('将取消 ${pendings.length} 笔未完成的充值单');
    // 确认文案里的数量必须来自扫描结果，而不是首屏的 pendingCount
    const start = script.indexOf('async function cancelPendings()');
    const body = script.slice(start, start + 4000);
    expect(body).not.toContain('将取消 ${pendingCount.value} 笔');
    expect(body).not.toContain("records.value.filter((r) => r.status === 'PENDING')");
  });

  it('onShow 链带代际守卫，recordsLoading 只由最新一代收口', () => {
    expect(script).toContain('let pageSeq = 0;');
    expect(script).toContain('const seq = ++pageSeq;');
    expect(script).toContain('if (seq !== pageSeq) return;');
    expect(script).toContain('if (seq === pageSeq) recordsLoading.value = false;');
    expect(script).toContain(
      'async function loadConfig(seq = pageSeq, bypassFailureCache = false)'
    );
  });

  it('公开配置走 loadConsumerFlags() 且支付页强制取新鲜值，不再直打 consumerPublicConfig()', () => {
    expect(script).toContain(
      "hasLoadedConsumerFlags, loadConsumerFlags } from '@/utils/feature-flags'"
    );
    // 2026-12-11 审阅 P2：资金字段（限额/payLive/开关）不能吃进程级旧缓存 ⇒ 本页必须 force
    expect(script).toContain('await loadConsumerFlags({ force: true, bypassFailureCache })');
    expect(script).not.toContain('consumerApi.consumerPublicConfig(');
  });
});
