import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-28「跳转定位当前记录」同类扫回归钉（商户小程序）。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const handoff = read('./alerts-kpi-handoff.ts');
const home = read('../pages/home/home.vue');
const alerts = read('../pages/alerts/alerts.vue');
const messages = read('../pages/messages/messages.vue');
const orders = read('../pages/orders/orders.vue');
const bills = read('../pages/bills/bills.vue');
const pricing = read('../pages/pricing/pricing.vue');
const splits = read('../pages/splits/splits.vue');
const disputes = read('../pages/disputes/disputes.vue');
const replenishDetail = read('../composables/useReplenishmentDetail.ts');
const selfReplenish = read('../pages/self-replenish/self-replenish.vue');

describe('待办交接定位', () => {
  it('交接同时声明类别与柜机口径，旧字符串兼容', () => {
    expect(handoff).toContain('writeAlertsClearHandoff');
    expect(handoff).toContain("String(parsed.deviceId || '').trim()");
    expect(alerts).toContain('deviceFilter.value = handoff.deviceId');
  });
  it('工作台优先待办行按类型+柜机定位，消息告警清旧筛选', () => {
    expect(home).toContain('goTodoItem(item)');
    expect(home).toContain('matchTodoKpiCategory(item.type, k)');
    expect(messages).toContain('writeAlertsClearHandoff()');
  });
  it('切组织后旧柜机筛选自动清', () => {
    expect(alerts).toContain('scope && !scope.has(deviceFilter.value)');
  });
});

describe('深链不被筛选记忆藏空', () => {
  it('订单深链清旧关键词/时间/零额并落记忆', () => {
    expect(orders).toContain('深链定位优先于筛选记忆');
    expect(orders).toContain('persistOrdersFilter();');
  });
  it('定价记忆柜失效清筛选并明示', () => {
    expect(pricing).toContain('原筛选柜机已不在当前柜机列表，已清除柜机筛选');
  });
  it('账单换月/换柜清定位日，空月也报定位日无明细', () => {
    expect(bills).toContain('手动换月后深链定位日失效');
    expect(bills).not.toContain('bill.value?.days?.length');
  });
  it('临时补货指定柜缺失明示回落，不静默串柜', () => {
    expect(selfReplenish).toContain('指定柜机不在当前柜机列表');
  });
});

describe('有限分页扫描不宣称不存在', () => {
  it('分账深链大页扫描，截断时只报未定位到', () => {
    expect(splits).toContain('FOCUS_SCAN_PAGE_SIZE = 100');
    expect(splits).toContain('focusScanTruncated');
    expect(splits).toContain('未定位到该订单的分账');
  });
  it('争议 session 深链扫已结案/关闭页签，未命中明示', () => {
    expect(disputes).toContain("['RESOLVED', 'CLOSED']");
    expect(disputes).toContain('未定位到该订单的争议工单');
  });
  it('补货任务深链翻页扫描，截断时不宣称已取消', () => {
    expect(replenishDetail).toContain('replenishmentTasks(undefined, p, 100)');
    expect(replenishDetail).toContain('未定位到该补货任务');
  });
  it('消息深链 id 一律编码', () => {
    expect(messages).not.toContain('?taskId=${id}');
    expect(messages).not.toContain('?ticketId=${id}');
    expect(messages).not.toContain('orderId=${id}');
  });
});
