import { describe, expect, it } from 'vitest';
import dashboardView from './DashboardView.vue?raw';
import analyticsView from '../analytics/AnalyticsView.vue?raw';
import merchantSplitsView from '../merchants/MerchantSplitsView.vue?raw';
import { buildTodayBandLinks, sumTodayBandLinks, type TodayBandLink } from './dashboardTodayBand';

function link(label: string, count: number): TodayBandLink {
  return { label, count, path: '/x' };
}

describe('运营工作台今日需处理顶部带', () => {
  it('列全所有非零分类，chip 合计等于总数（30 = 前四类 23 + 其余 7）', () => {
    // 复现现场：分账异常 9 + 待审争议 1 + 异常中心 10 + 投放柜离线 3 = 23，
    // 其余分类合计 7，旧实现 slice(0, 4) 只列前四类，顶部对不上总数 30。
    const links = buildTodayBandLinks(
      [
        link('异常中心', 10),
        link('待审争议', 1),
        link('超时待支付', 2),
        link('停售货柜', 0),
        link('投放柜离线', 3),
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
      '投放柜离线',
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

  it('分账异常 chip 与告警行都带 EXCEPTION 筛选，目标页有对应选项', () => {
    // 现场：分账异常 9 条，点击只带 tab=splits 落到全部 20 条。
    expect(dashboardView).toContain("query: { tab: 'splits', status: 'EXCEPTION' }");
    expect(dashboardView).not.toContain("query: { tab: 'splits' }");
    expect(merchantSplitsView).toContain('value="EXCEPTION"');
    expect(merchantSplitsView).toContain('分账异常（失败/仅记账）');
  });

  it('紧急明细是可点击 chip：切仅紧急筛选并滚动到告警明细', () => {
    expect(dashboardView).toContain('today-band__chip--urgent');
    expect(dashboardView).toContain('@click="goUrgentActions"');
    expect(dashboardView).toContain("severityFilter.value = 'urgent';");
    expect(dashboardView).toContain('ref="alertQueueRef"');
    expect(dashboardView).toContain("scrollIntoView({ behavior: 'smooth', block: 'start' })");
  });

  it('紧急文案带明细抽样口径，告警表头计数随仅紧急筛选变', () => {
    expect(dashboardView).toContain('明细中紧急');
    expect(dashboardView).not.toContain('其中紧急明细');
    expect(dashboardView).toContain('filteredActions.length');
    expect(dashboardView).toContain(
      '紧急 {{ urgentActionCount }} / 明细共 {{ sortedActions.length }}'
    );
  });

  it('补货/缺货 chip 跳转参数与计数口径一致，待下架 chip 进顶部带求和', () => {
    expect(dashboardView).toContain("query: { tab: 'fulfillment', status: 'OPEN' }");
    expect(dashboardView).not.toContain("query: { tab: 'routes' }");
    expect(dashboardView).toContain(
      "query: { dimension: 'SHORTAGE', lifecycleStatus: 'DEPLOYED' }"
    );
    expect(dashboardView).not.toContain("dimension: 'ALL'");
    expect(dashboardView).toContain('pullOffOpenCount');
    expect(dashboardView).toContain("label: '待下架任务'");
    expect(dashboardView).toContain("query: { tab: 'expiry' }");
  });

  it('告警行透传定位字段，离线退化跳转带投放柜口径', () => {
    expect(dashboardView).toContain("dimension: 'SHORTAGE'");
    expect(dashboardView).toContain("...optQuery('skuId', row.skuId)");
    expect(dashboardView).toContain("{ tab: 'fulfillment', keyword: String(row.taskId) }");
    expect(dashboardView).toContain("{ tab: 'fulfillment', status: 'OPEN' }");
    expect(dashboardView).toContain("...optQuery('outboundId', row.taskId)");
    expect(dashboardView).toContain("...optQuery('keyword', row.orderId)");
    expect(dashboardView).toContain("...optQuery('date', row.reconDate)");
    expect(dashboardView).toContain("...optQuery('channel', row.channel)");
    expect(dashboardView).toContain("query: { online: 'OFFLINE', lifecycleStatus: 'DEPLOYED' }");
  });

  it('总数部分失败显部分未统计，stats 失败与异常计数 403 都算未知', () => {
    expect(dashboardView).toContain('部分未统计');
    expect(dashboardView).toContain('statsFailed.value');
    expect(dashboardView).toContain('statsNoPerm.value');
    expect(dashboardView).toContain('v-if="todayBandUnknown" class="today-band__partial"');
    expect(dashboardView).toContain(
      "exceptionCountFailed.value = !ex && canAccessPath('/exceptions');"
    );
    expect(dashboardView).not.toContain('exStatus !== 403');
  });

  it('未统计不假 0：对账 null、分区未统计、仅紧急空态、异常 KPI 无权限', () => {
    expect(dashboardView).toContain('reconciliationMismatches == null');
    expect(dashboardView).toContain("item.unknown ? '未统计' : item.count");
    expect(dashboardView).toContain('暂无紧急明细');
    expect(dashboardView).toContain("exceptionCountFailed || !canAccessPath('/exceptions')");
    expect(dashboardView).toContain("typeof bundle.openExceptionCount === 'number'");
    expect(dashboardView).not.toContain('total: bundle.openExceptionCount || 0');
  });

  it('在售/停售下钻限投放柜，营业额标毛额，明细按权限过滤并按到期排序', () => {
    expect(dashboardView).toContain("{ salesLocked: 'false', lifecycleStatus: 'DEPLOYED' }");
    expect(dashboardView).toContain("{ salesLocked: 'true', lifecycleStatus: 'DEPLOYED' }");
    expect(dashboardView).toContain('今日营业额');
    expect(dashboardView).toContain('毛额口径');
    expect(dashboardView).toContain('canHandleAction(row as OpsActionItem)');
    expect(dashboardView).toContain('dueTime(a.dueAt)');
    expect(dashboardView).toContain('totalIssues > 0 || urgentActionCount > 0');
  });

  it('大屏/分析都展示数据口径横幅，刷新失败挂过期标记', () => {
    expect(dashboardView).toContain('AdminEndpoints.dataScope');
    expect(analyticsView).toContain('AdminEndpoints.dataScope');
    expect(dashboardView).toContain('数据口径未确认');
    expect(analyticsView).toContain('数据口径未确认');
    expect(dashboardView).toContain('刷新失败，以下为上次成功数据');
  });

  it('分析页毛额 KPI 与净额趋势分开标注，完成率不再冒充自动识别率', () => {
    expect(analyticsView).toContain('今日营业额（毛额）');
    expect(analyticsView).toContain('净营收趋势');
    expect(analyticsView).toContain('有效订单量');
    expect(analyticsView).toContain('24h 会话完成率');
    expect(analyticsView).not.toContain('自动识别率');
    expect(analyticsView).toContain('rechargeScopeRestricted');
    expect(analyticsView).toContain('域受限未统计');
    expect(analyticsView).toContain("{ online: 'OFFLINE', lifecycleStatus: 'DEPLOYED' }");
  });

  it('审批/反馈/提现/退款/发票队列进工作台计数，下钻带同状态筛选', () => {
    // 此前这些待处理队列不进工作台：审批待办无角标可长期无人处理。
    expect(dashboardView).toContain('loadQueueCounts');
    expect(dashboardView).toContain("label: '审批待办'");
    expect(dashboardView).toContain("path: '/approval-inbox'");
    expect(dashboardView).toContain("query: { tab: 'withdraws', status: 'PENDING_REVIEW' }");
    expect(dashboardView).toContain("query: { status: 'PENDING_REVIEW' }");
    expect(dashboardView).toContain("query: { status: 'PENDING' }");
    expect(dashboardView).toContain("query: { status: 'RED_FLUSH_PENDING' }");
    expect(dashboardView).toContain(
      'Object.values(queueCounts.value).some((item) => item.unknown)'
    );
    const links = buildTodayBandLinks(
      [link('补货任务', 1), link('审批待办', 2), link('待审提现', 3)],
      null
    );
    expect(links.map((i) => i.label)).toEqual(['审批待办', '待审提现', '补货任务']);
    expect(sumTodayBandLinks(links)).toBe(6);
  });

  it('分析页过时响应不置 hydrated，全失败各块标失败', () => {
    expect(analyticsView).toContain('if (loadSeq.isCurrent(seq)) listHydrated.value = true;');
    expect(analyticsView).toContain('analyticsLoadingInflight');
    expect(analyticsView).toContain('boundedRateText');
  });
});
