import { describe, expect, it } from 'vitest';
import {
  buildTodayBandLinks,
  TODAY_BAND_PRIORITY_ORDER,
  type TodayBandLink
} from './dashboardTodayBand';

function link(label: string, count: number): TodayBandLink {
  return { label, count, path: '/x' };
}

describe('工作台新 chip 优先级登记', () => {
  it('租金逾期/月结草稿/SKU诊断均已登记，不落到未登记排最后', () => {
    for (const label of ['设备租金逾期', '场地租金逾期', '月结草稿', 'SKU诊断待评审']) {
      expect(TODAY_BAND_PRIORITY_ORDER).toContain(label);
    }
    const links = buildTodayBandLinks(
      [link('补货任务', 1), link('SKU诊断待评审', 1), link('设备租金逾期', 1)],
      null
    );
    expect(links.map((i) => i.label)).toEqual(['设备租金逾期', 'SKU诊断待评审', '补货任务']);
  });
});
