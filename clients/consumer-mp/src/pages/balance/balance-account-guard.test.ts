import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §21 P3 回归钉：余额页账户请求的两处修复。
 * ① `loadAccount` 补代际守卫（列表侧早有 `txSeq`，账户侧原先没有 ⇒ 旧响应可覆盖新余额），
 *    并把在途标记 `accountLoading` 纳入 `canRefresh`，避免轮询 tick 与在途 `refreshAll` 叠请求；
 * ② 账户取不到不再静默 —— 余额区给一行「余额刷新失败，请下拉重试」（不用 toast，避免 8s 轮询刷屏）。
 */
const source = readFileSync(new URL('./balance.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('balance.vue · §21 修复', () => {
  it('🔴 loadAccount 带代际守卫，accountLoading 只由最新一代收口', () => {
    expect(script).toContain('let accountSeq = 0;');
    expect(script).toContain('const seq = ++accountSeq;');
    expect(script).toContain('if (seq !== accountSeq) return;');
    expect(script).toContain('if (seq === accountSeq) accountLoading.value = false;');
  });

  it('在途标记纳入 canRefresh（轮询不再与在途 refreshAll 叠请求）', () => {
    expect(script).toContain(
      'canRefresh: () => !loading.value && !accountLoading.value && page.value === 0'
    );
  });

  it('账户失败不再静默：余额区渲染提示行', () => {
    expect(script).toContain('const accountLoadFailed = ref(false);');
    expect(script).toContain('accountLoadFailed.value = true;');
    expect(script).toContain('accountLoadFailed.value = false;');
    expect(source).toContain('余额刷新失败，请下拉重试');
    expect(source).toContain('.summary-sub.warn');
  });
});
