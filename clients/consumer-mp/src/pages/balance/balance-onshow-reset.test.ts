import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 §7 P3（2026-12-10）回归钉：余额页 onShow 的 reset 不得被在途翻页丢掉。
 *
 * 背景：原 `loadTransactions` 入口是**无条件** `if (loading.value) return`，翻页在途时
 * onShow 的 reset 被整条丢弃；此时 `page !== 0` 又把自动轮询关掉（canRefresh），
 * 列表只能等用户手动下拉才刷新。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），这里用**源码契约**判据。
 */
const source = readFileSync(new URL('./balance.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

function loadTransactionsBody() {
  const start = script.indexOf('function loadTransactions');
  expect(start).toBeGreaterThan(-1);
  const end = script.indexOf('\n}\n', start);
  expect(end).toBeGreaterThan(start);
  return script.slice(start, end);
}

describe('balance.vue · onShow reset 优先于在途翻页（§7 P3）', () => {
  it('不得再出现无条件的 loading 早退（reset 必须能抢占在途追加）', () => {
    expect(script).not.toContain('if (loading.value) return Promise.resolve();');
    expect(script).toContain('if (!reset && loading.value) return Promise.resolve();');
  });

  it('有代际守卫：递增计数 + 迟到的旧响应整拍丢弃', () => {
    const body = loadTransactionsBody();
    expect(body).toContain('const seq = ++txSeq;');
    expect(body).toContain('if (seq !== txSeq) return;');
  });

  it('迟到的旧请求不得把新请求的 loading 提前关掉', () => {
    const body = loadTransactionsBody();
    expect(body).toContain('if (seq === txSeq) loading.value = false;');
    expect(body).not.toMatch(/\.finally\(\(\) => \{\s*loading\.value = false;/);
  });

  it('翻页仍受 hasMore / loading 闩约束（触底不连发两页）', () => {
    const body = loadTransactionsBody();
    expect(body).toContain('if (!reset && !hasMore.value) return Promise.resolve();');
    expect(body).toContain('if (!reset && loading.value) return Promise.resolve();');
  });

  it('自动轮询口径未被改动（翻页后仍不轮询；§21 起在途账户请求也不轮询）', () => {
    expect(script).toContain(
      'canRefresh: () => !loading.value && !accountLoading.value && page.value === 0'
    );
    expect(script).toContain('page.value === 0');
  });
});
