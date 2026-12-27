import { describe, expect, it } from 'vitest';
import dashboardView from './DashboardView.vue?raw';
import { buildTodayBandLinks, sumTodayBandLinks, type TodayBandLink } from './dashboardTodayBand';

function link(label: string, count: number): TodayBandLink {
  return { label, count, path: '/x' };
}

describe('运营工作台今日需处理顶部带', () => {
  it('列全所有非零分类，chip 合计等于总数（30 = 前四类 23 + 其余 7）', () => {
    // 复现现场：分账异常 9 + 待审争议 1 + 异常中心 10 + 离线设备 3 = 23，
    // 其余分类合计 7，旧实现 slice(0, 4) 只列前四类，顶部对不上总数 30。
    const links = buildTodayBandLinks(
      [
        link('异常中心', 10),
        link('待审争议', 1),
        link('超时待支付', 2),
        link('停售货柜', 0),
        link('离线设备', 3),
        link('缺货柜/SKU', 2),
        link('临期批次', 0),
        link('补货任务', 1),
        link('异常会话', 1),
        link('对账差异', 0),
        link('分账异常', 9),
        link('未上柜超时', 1)
      ],
      null
    );
    expect(links.map((i) => i.label)).toEqual([
      '分账异常',
      '待审争议',
      '超时待支付',
      '异常中心',
      '异常会话',
      '离线设备',
      '未上柜超时',
      '缺货柜/SKU',
      '补货任务'
    ]);
    expect(sumTodayBandLinks(links)).toBe(30);
  });

  it('进件待办传入时计入 chip 与合计，不传（无权限）时两者都不计', () => {
    const base = [link('异常中心', 2)];
    const withOnboard = buildTodayBandLinks(base, link('进件待办', 3));
    expect(withOnboard.map((i) => i.label)).toEqual(['进件待办', '异常中心']);
    expect(sumTodayBandLinks(withOnboard)).toBe(5);

    const withoutOnboard = buildTodayBandLinks(base, null);
    expect(withoutOnboard.map((i) => i.label)).toEqual(['异常中心']);
    expect(sumTodayBandLinks(withoutOnboard)).toBe(2);
  });

  it('零待办分类不渲染，未登记优先级的新分类排最后但不丢', () => {
    const links = buildTodayBandLinks(
      [link('新分类', 4), link('补货任务', 1), link('异常中心', 0)],
      null
    );
    expect(links.map((i) => i.label)).toEqual(['补货任务', '新分类']);
    expect(sumTodayBandLinks(links)).toBe(5);
    expect(buildTodayBandLinks([link('异常中心', 0)], null)).toEqual([]);
    expect(sumTodayBandLinks([])).toBe(0);
  });

  it('DashboardView 顶部带不再截断分类，总数与 chip 同源', () => {
    expect(dashboardView).toContain('buildTodayBandLinks(');
    expect(dashboardView).toContain(
      'const totalIssues = computed(() => sumTodayBandLinks(priorityLinks.value));'
    );
    expect(dashboardView).not.toContain('.slice(0, 4)');
  });

  it('紧急明细是可点击 chip：切仅紧急筛选并滚动到告警明细', () => {
    expect(dashboardView).toContain('today-band__chip--urgent');
    expect(dashboardView).toContain('@click="goUrgentActions"');
    expect(dashboardView).toContain("severityFilter.value = 'urgent';");
    expect(dashboardView).toContain('ref="alertQueueRef"');
    expect(dashboardView).toContain("scrollIntoView({ behavior: 'smooth', block: 'start' })");
  });
});
