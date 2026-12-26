import { describe, expect, it } from 'vitest';
import { donutOption, escapeChartHtml } from '@/utils/echarts';

/** 第13轮：ECharts tooltip 是 HTML 渲染面，类目标签等后端文本拼串前必须转义。 */
describe('escapeChartHtml / donutOption tooltip', () => {
  it('escapes html metacharacters', () => {
    expect(escapeChartHtml('<img src=x onerror="a">&\'')).toBe(
      '&lt;img src=x onerror=&quot;a&quot;&gt;&amp;&#39;'
    );
  });

  it('donut tooltip formatter does not emit raw label html', () => {
    const option = donutOption({
      parts: [{ label: '<script>alert(1)</script>', value: 3, color: '#fff' }],
      valueLabel: '营收<b>',
      formatValue: () => '¥1<i>'
    });
    const tooltip = option.tooltip as {
      formatter: (p: unknown) => string;
    };
    const html = tooltip.formatter({
      name: '<script>alert(1)</script>',
      value: 3,
      percent: 100
    });
    expect(html).not.toContain('<script>');
    expect(html).toContain('&lt;script&gt;alert(1)&lt;/script&gt;');
    expect(html).toContain('营收&lt;b&gt;');
    expect(html).toContain('¥1&lt;i&gt;');
  });
});
