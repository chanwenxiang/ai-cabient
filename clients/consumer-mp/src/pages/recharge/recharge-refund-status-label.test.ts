import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { displayLabel } from '@aicabinet/shared-dict';

/**
 * 退余额状态文案回归钉：PARTIAL（部分退款）此前落 `default` 被显示成「处理中」，
 * 未知/空状态同样被洗成看似正常的进度（MA-146：兜底不能写「处理中」）。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），故用「源码契约 + 字典行为」两条判据。
 */
const source = readFileSync(new URL('./recharge.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

/** 与页面 refundStatusLabel 同式（字典优先；字典外枚举码收成中性占位）。 */
function pageLabel(status?: string) {
  const label = displayLabel('balance_refund_status', String(status || '').toUpperCase(), '—');
  return label === '未知' ? '—' : label;
}

describe('recharge.vue · 退余额状态文案', () => {
  it('🔴 映射函数走字典，且不再有「处理中」/「暂无」兜底', () => {
    const start = script.indexOf('function refundStatusLabel(');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, script.indexOf('\n}', start));
    expect(body).toContain("displayLabel('balance_refund_status'");
    expect(body).toContain("'—'");
    expect(body).toContain("label === '未知' ? '—' : label");
    expect(body).not.toContain("'处理中'");
    expect(body).not.toContain("'暂无'");
  });

  it('PARTIAL 显示「部分退款」，真实 PROCESSING 才显示「处理中」', () => {
    expect(pageLabel('PARTIAL')).toBe('部分退款');
    expect(pageLabel('PROCESSING')).toBe('处理中');
    expect(pageLabel('partial')).toBe('部分退款');
    expect(pageLabel('REFUNDED')).toBe('已退款');
  });

  it('🔴 未知/空状态是中性占位「—」，不是「处理中」', () => {
    expect(pageLabel('SOME_NEW_STATUS')).toBe('—');
    expect(pageLabel(undefined)).toBe('—');
    expect(pageLabel('')).toBe('—');
  });
});
