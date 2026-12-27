/**
 * 商户经营分析「构成图」的指标计算与 ECharts option 构建（纯函数，便于单测）。
 *
 * 演进（O5）：构成图最早是组件里手写的 CSS 百分比条（`salesBarWidth` + 宽度内联样式），
 * 2026-09-21 起改用 **ECharts** 渲染（`uni-echarts` 组件）。为免把「取哪个字段、怎么
 * 格式化、怎么组织 option」散进组件，这里统一收敛成纯函数，组件只负责挂载图表。
 *
 * ⚠️ 缺字段 = 未知：构成图不画假 0 条（该行不进图），避免把未统计读成零销售。
 * ⚠️ 金额字段单位是**分**（`revenueCents` / `marginCents`），展示前由 `formatSalesMetric` 换算。
 */
import type { EChartsOption } from 'echarts';
import { fmtMoney } from '@aicabinet/shared-uni/format';

export type SalesChartMetric = 'revenue' | 'margin' | 'qty' | 'orders';

export interface SalesChartMetricOption {
  value: SalesChartMetric;
  label: string;
}

/** 指标切换项；数组顺序即 UI 顺序。 */
export const SALES_CHART_METRICS: SalesChartMetricOption[] = [
  { value: 'revenue', label: '营收' },
  { value: 'margin', label: '毛利' },
  { value: 'qty', label: '销量' },
  { value: 'orders', label: '订单' }
];

/** 只声明本模块真正读取的字段（结构子类型，兼容 OpenApiSalesReportRowDto）。 */
export interface SalesChartRow {
  dimKey?: string;
  dimLabel?: string;
  orderCount?: number | null;
  qty?: number | null;
  revenueCents?: number | null;
  marginCents?: number | null;
}

/** 构成图最多展示的维度数（与前手写版 `slice(0, 8)` 一致）。 */
export const SALES_CHART_MAX_ROWS = 8;

function num(v?: number | null): number {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
}

/** 指标原始值：缺失/非法 ⇒ null（未知），与真实 0 区分。 */
export function salesMetricRaw(row: SalesChartRow, metric: SalesChartMetric): number | null {
  const raw =
    metric === 'margin'
      ? row.marginCents
      : metric === 'qty'
        ? row.qty
        : metric === 'orders'
          ? row.orderCount
          : row.revenueCents;
  if (raw == null) return null;
  const n = Number(raw);
  return Number.isFinite(n) ? n : null;
}

/** 取某行在某指标下的原始值（缺字段/非法值 ⇒ 0）。 */
export function salesMetricValue(row: SalesChartRow, metric: SalesChartMetric): number {
  switch (metric) {
    case 'margin':
      return num(row.marginCents);
    case 'qty':
      return num(row.qty);
    case 'orders':
      return num(row.orderCount);
    case 'revenue':
    default:
      return num(row.revenueCents);
  }
}

/** 展示文案：金额类走 ¥（分→元），计数类带单位。 */
export function formatSalesMetric(value: number, metric: SalesChartMetric): string {
  const v = num(value);
  if (metric === 'qty') return `${v} 件`;
  if (metric === 'orders') return `${v} 单`;
  return fmtMoney(v);
}

/**
 * 构建构成图的 ECharts option（横向条形，按当前指标归一化）。
 *
 * 取值/格式化全部复用上面的纯函数，因此单测能覆盖「渲染成什么样」而不必挂载组件。
 * 视觉与接入前保持一致：维度名在左、值在条末、条色与页面主色一致。
 */
export function buildSalesChartOption(
  rows: SalesChartRow[],
  metric: SalesChartMetric,
  limit: number = SALES_CHART_MAX_ROWS
): EChartsOption {
  // 先按当前指标降序再取 TopN：旧实现按入参序 slice，切到毛利/销量时展示的
  // 仍是营收前 8 名而非该指标 Top8；指标缺失的行未知，不以 0 顶替进图。
  const picked = (rows || [])
    .filter((r) => salesMetricRaw(r, metric) != null)
    .sort((a, b) => salesMetricValue(b, metric) - salesMetricValue(a, metric))
    .slice(0, Math.max(1, limit));
  const labels = picked.map((r) => r.dimLabel || r.dimKey || '');
  const values = picked.map((r) => salesMetricValue(r, metric));
  const formatValue = (value: unknown) => formatSalesMetric(Number(value), metric);

  return {
    animation: false,
    // right 必须给条末数值留位：right:0 时 label(position:right) 溢出画布被裁，
    // 真机截图实证只显示「¥31.」（.50 丢失）。72 够放「¥12,345.67」。
    grid: { left: 0, right: 72, top: 8, bottom: 0, containLabel: true },
    tooltip: {
      trigger: 'item',
      formatter: (p: unknown) => {
        const params = p as { name?: string; value?: unknown };
        return `${params.name ?? ''}<br/>${formatValue(params.value)}`;
      },
      textStyle: {
        // 微信小程序上 tooltip 文字有阴影，官方建议置 1 规避。
        textShadowBlur: 1
      }
    },
    xAxis: { type: 'value', show: false },
    yAxis: {
      type: 'category',
      inverse: true,
      data: labels,
      axisTick: { show: false },
      axisLine: { show: false },
      axisLabel: {
        fontSize: 11,
        color: '#6b7280',
        width: 70,
        overflow: 'truncate'
      }
    },
    series: [
      {
        type: 'bar',
        data: values,
        barMaxWidth: 14,
        itemStyle: { color: '#2563eb', borderRadius: [0, 4, 4, 0] },
        label: {
          show: true,
          position: 'right',
          fontSize: 11,
          color: '#6b7280',
          formatter: (p: unknown) => formatValue((p as { value?: unknown }).value)
        },
        // 0 值维度不留空轨，避免看起来像「漏了数据」。
        silent: false
      }
    ]
  };
}

/**
 * 图表高度（rpx）：每条 56 + 上下留白 24，下限 120（2 条可读）、上限 420。
 * 2026-12-09 真机反馈：固定 420rpx 在单条/双条时留出大片空白（截图实证），
 * 改为按条数自适应；条数 <2 时组件不出图（见 business 的 chartRowCount）。
 */
export function salesChartHeightRpx(rowCount: number): number {
  const n = Math.max(0, Math.min(SALES_CHART_MAX_ROWS, Math.floor(num(rowCount))));
  return Math.max(120, Math.min(420, n * 56 + 24));
}
