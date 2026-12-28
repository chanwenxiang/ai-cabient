import { describe, expect, it } from 'vitest';
import {
  SALES_CHART_MAX_ROWS,
  SALES_CHART_METRICS,
  buildSalesChartOption,
  salesChartHeightRpx,
  formatSalesMetric,
  salesMetricValue,
  type SalesChartMetric,
  type SalesChartRow
} from './sales-chart';

const row = {
  dimKey: 'SKU-1',
  dimLabel: '可乐',
  revenueCents: 12_300,
  marginCents: 4_500,
  qty: 7,
  orderCount: 3
};

/** 从 option 里取出实用片段（EChartsOption 是联合类型，测试里按下标取需窄化）。 */
function seriesData(option: ReturnType<typeof buildSalesChartOption>): number[] {
  const series = option.series as Array<{ data: number[] }>;
  return series[0].data;
}
function axisLabels(option: ReturnType<typeof buildSalesChartOption>): string[] {
  const axis = option.yAxis as { data: string[] };
  return axis.data;
}
function seriesLabelFormatter(option: ReturnType<typeof buildSalesChartOption>) {
  const series = option.series as Array<{ label: { formatter: (p: unknown) => string } }>;
  return series[0].label.formatter;
}
function tooltipFormatter(option: ReturnType<typeof buildSalesChartOption>) {
  const tooltip = option.tooltip as { formatter: (p: unknown) => string };
  return tooltip.formatter;
}

describe('SALES_CHART_METRICS', () => {
  it('提供 4 个指标且首个为营收（默认口径保持不变）', () => {
    expect(SALES_CHART_METRICS.map((m) => m.value)).toEqual(['revenue', 'margin', 'qty', 'orders']);
    expect(SALES_CHART_METRICS[0].value).toBe('revenue');
  });
});

describe('salesMetricValue', () => {
  it('按指标取对应字段', () => {
    expect(salesMetricValue(row, 'revenue')).toBe(12_300);
    expect(salesMetricValue(row, 'margin')).toBe(4_500);
    expect(salesMetricValue(row, 'qty')).toBe(7);
    expect(salesMetricValue(row, 'orders')).toBe(3);
  });

  it('缺字段 / null / undefined / NaN / 非数字一律按 0（不进 NaN）', () => {
    expect(salesMetricValue({}, 'revenue')).toBe(0);
    expect(salesMetricValue({ marginCents: null }, 'margin')).toBe(0);
    expect(salesMetricValue({ qty: undefined }, 'qty')).toBe(0);
    expect(salesMetricValue({ orderCount: NaN }, 'orders')).toBe(0);
    expect(salesMetricValue({ revenueCents: 'abc' as unknown as number }, 'revenue')).toBe(0);
  });

  it('未知指标回退营收（运行时防御，类型上不会出现）', () => {
    expect(salesMetricValue(row, 'nope' as SalesChartMetric)).toBe(12_300);
  });
});

describe('formatSalesMetric', () => {
  it('金额类走 ¥ 且保留两位', () => {
    expect(formatSalesMetric(12_300, 'revenue')).toBe('¥123.00');
    expect(formatSalesMetric(4_599, 'margin')).toBe('¥45.99');
  });

  it('计数类带单位', () => {
    expect(formatSalesMetric(7, 'qty')).toBe('7 件');
    expect(formatSalesMetric(3, 'orders')).toBe('3 单');
  });

  it('非法值按 0 格式化', () => {
    expect(formatSalesMetric(NaN, 'revenue')).toBe('¥0.00');
    expect(formatSalesMetric(undefined as unknown as number, 'qty')).toBe('0 件');
  });
});

describe('buildSalesChartOption', () => {
  it('按当前指标降序（inverse 使最高维度显示在最上）', () => {
    const rows: SalesChartRow[] = [
      { dimKey: 'A', dimLabel: '甲', revenueCents: 100 },
      { dimKey: 'B', revenueCents: 200 }
    ];
    const option = buildSalesChartOption(rows, 'revenue');
    expect(axisLabels(option)).toEqual(['B', '甲']);
    expect(seriesData(option)).toEqual([200, 100]);
    expect((option.yAxis as { inverse?: boolean }).inverse).toBe(true);
  });

  it('缺 dimLabel 时回退 dimKey；两者都缺则空串（不产生 undefined 标签）', () => {
    const option = buildSalesChartOption(
      [{ dimKey: 'K', revenueCents: 0 }, { revenueCents: 0 }],
      'revenue'
    );
    expect(axisLabels(option)).toEqual(['K', '']);
  });

  it('切换指标只换取值、不动维度顺序', () => {
    const rows: SalesChartRow[] = [{ dimKey: 'A', revenueCents: 100, qty: 9, orderCount: 2 }];
    expect(seriesData(buildSalesChartOption(rows, 'revenue'))).toEqual([100]);
    expect(seriesData(buildSalesChartOption(rows, 'qty'))).toEqual([9]);
    expect(seriesData(buildSalesChartOption(rows, 'orders'))).toEqual([2]);
    expect(axisLabels(buildSalesChartOption(rows, 'qty'))).toEqual(['A']);
  });

  it(`最多只取该指标 Top ${SALES_CHART_MAX_ROWS} 条（先排序后截断）`, () => {
    const rows: SalesChartRow[] = Array.from({ length: SALES_CHART_MAX_ROWS + 5 }, (_, i) => ({
      dimKey: `S${i}`,
      revenueCents: i,
      qty: SALES_CHART_MAX_ROWS + 5 - i
    }));
    expect(seriesData(buildSalesChartOption(rows, 'revenue'))).toHaveLength(SALES_CHART_MAX_ROWS);
    expect(seriesData(buildSalesChartOption(rows, 'revenue', 3))).toEqual([12, 11, 10]);
    // 切销量指标时 Top3 是销量最高的三行，不是营收前三行
    expect(seriesData(buildSalesChartOption(rows, 'qty', 3))).toEqual([13, 12, 11]);
  });

  it('指标缺失的行不进图（未知 ≠ 假 0 条），真实 0 保留', () => {
    expect(
      seriesData(
        buildSalesChartOption([{}, { revenueCents: null }, { revenueCents: 0 }], 'revenue')
      )
    ).toEqual([0]);
  });

  it('空集合/非法集合不抛异常', () => {
    expect(() => buildSalesChartOption([], 'revenue')).not.toThrow();
    expect(seriesData(buildSalesChartOption([], 'revenue'))).toEqual([]);
    expect(axisLabels(buildSalesChartOption([], 'revenue'))).toEqual([]);
    expect(buildSalesChartOption(undefined as unknown as SalesChartRow[], 'qty')).toBeTruthy();
  });

  it('条末标签与 tooltip 文案复用 formatSalesMetric（金额/计数口径一致）', () => {
    const option = buildSalesChartOption([{ dimKey: 'A', revenueCents: 12_300 }], 'revenue');
    expect(seriesLabelFormatter(option)({ value: 12_300 })).toBe('¥123.00');
    expect(tooltipFormatter(option)({ name: 'A', value: 12_300 })).toBe('A<br/>¥123.00');
    const qtyOption = buildSalesChartOption([{ dimKey: 'A', qty: 7 }], 'qty');
    expect(seriesLabelFormatter(qtyOption)({ value: 7 })).toBe('7 件');
  });
});

describe('salesChartHeightRpx（2026-12-09 自适应高度）', () => {
  it('单条不再撑满 420：2 条=136、8 条封顶 420', () => {
    expect(salesChartHeightRpx(0)).toBe(120);
    expect(salesChartHeightRpx(1)).toBe(120);
    expect(salesChartHeightRpx(2)).toBe(136);
    expect(salesChartHeightRpx(4)).toBe(248);
    expect(salesChartHeightRpx(8)).toBe(420);
    expect(salesChartHeightRpx(99)).toBe(420);
  });
});

describe('salesChartOption 数值标签不被裁', () => {
  it('grid.right 留足空间（right:0 会把条末金额裁成 ¥31.）', () => {
    const opt = buildSalesChartOption(
      [{ dimKey: 'a', dimLabel: '雪碧柠檬味汽水 330ml', revenueCents: 3150 }],
      'revenue'
    );
    const grid = opt.grid as { right?: number };
    expect(Number(grid.right)).toBeGreaterThanOrEqual(56);
  });
});
