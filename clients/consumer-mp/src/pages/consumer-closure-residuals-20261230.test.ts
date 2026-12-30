import { readFileSync } from 'node:fs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { API_PREFIX, ConsumerEndpoints } from '../api/endpoints';
import { canSupplementDispute, supplementEvidenceRemain } from '../utils/dispute-copy';
import { canFollowUpFeedback } from '../utils/feedback-draft';
import { consumerBizTypeLabel, consumerMessageTarget } from '../utils/message-list';

/**
 * 2026-12-30 消费者残留闭环回归（2026-12-30 改行为测试）：
 * - 故障报修：我的报修进度/撤回/结案通知定位（V666）；
 * - 争议补充证据、反馈追问入口存在且走端点登记；
 * - 发票/报修驳回结案通知消息中心能点开到当前记录。
 * 落点/端点/API/入口谓词走行为断言；模板展示位保留剥注释结构邻近断言。
 */
const H = vi.hoisted(() => ({ mpRequest: vi.fn() }));
vi.mock('@aicabinet/shared-uni/request', () => ({
  mpRequest: H.mpRequest,
  createMpApiError: (m: string, s?: number, c?: string) =>
    Object.assign(new Error(m), { status: s, code: c }),
  formatMpRequestError: (m?: string) => m || '',
  isMpAuthFailure: () => false,
  isRetriableMpTransportError: () => false,
  refreshTokenSilently: vi.fn(async () => false)
}));
vi.mock('@/utils/notify', () => ({ showConfirm: vi.fn(async () => true) }));
vi.mock('@aicabinet/shared-dict', () => ({ clearDictOverrides: vi.fn() }));

/** 中危 67：断言前剥注释，目标串只在注释里不得假绿。 */
function stripComments(src: string): string {
  return src
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .split('\n')
    .filter((line) => !line.trimStart().startsWith('//'))
    .join('\n');
}
const read = (rel: string) => stripComments(readFileSync(new URL(rel, import.meta.url), 'utf8'));
/** 结构化接线：b 必须出现在 a 之后 window 字符内（同分支段）。 */
function expectNear(src: string, a: string, b: string, window = 400) {
  const i = src.indexOf(a);
  expect(i, 'missing anchor: ' + a).toBeGreaterThanOrEqual(0);
  expect(src.slice(i, i + window)).toContain(b);
}
const report = read('./report/report.vue');
const feedback = read('./feedback/feedback.vue');
const disputeDetail = read('./dispute/detail.vue');

describe('端点登记（行为：实际生成路径）', () => {
  it('报修进度/撤回、反馈追问、争议补充端点路径与编码', () => {
    // 路径真值用 API_PREFIX 拼写钉住（裸试点字面量禁散落，见 check-consumer-endpoints）
    expect(ConsumerEndpoints.deviceFaultReportsMine).toBe(
      `${API_PREFIX}/devices/fault-reports/mine`
    );
    expect(ConsumerEndpoints.deviceFaultReportWithdraw('12/3')).toBe(
      `${API_PREFIX}/devices/fault-reports/12%2F3/withdraw`
    );
    expect(ConsumerEndpoints.feedbackFollowUp(9)).toBe(`${API_PREFIX}/feedback/9/follow-up`);
    expect(ConsumerEndpoints.disputeSupplementEvidence('T 1')).toBe(
      `${API_PREFIX}/disputes/T%201/supplement-evidence`
    );
  });
});

describe('API 方法（行为：mock 请求层）', () => {
  beforeEach(() => {
    vi.resetModules();
    (globalThis as Record<string, unknown>).uni = {
      getStorageSync: () => 'tok-abc',
      setStorageSync: () => undefined,
      removeStorageSync: () => undefined,
      getStorageInfoSync: () => ({ keys: [] })
    };
    H.mpRequest.mockReset();
  });

  it('listMyFaultReports / withdrawFaultReport 走登记端点', async () => {
    const mod = await import('../utils/consumer-api');
    H.mpRequest.mockResolvedValueOnce([{ reportId: 3, status: 'PENDING' }]);
    const rows = await mod.consumerApi.listMyFaultReports();
    expect(rows[0].reportId).toBe(3);
    expect(H.mpRequest).toHaveBeenCalledWith(
      expect.anything(),
      ConsumerEndpoints.deviceFaultReportsMine,
      'GET',
      undefined,
      true,
      false
    );
    H.mpRequest.mockResolvedValueOnce({ reportId: 3, status: 'WITHDRAWN' });
    await mod.consumerApi.withdrawFaultReport(3);
    expect(H.mpRequest).toHaveBeenLastCalledWith(
      expect.anything(),
      ConsumerEndpoints.deviceFaultReportWithdraw(3),
      'POST',
      undefined,
      true,
      false
    );
  }, 15000);

  it('followUpFeedback / supplementDisputeEvidence 带 body 走登记端点', async () => {
    const mod = await import('../utils/consumer-api');
    H.mpRequest.mockResolvedValueOnce({ feedbackId: 9 });
    await mod.consumerApi.followUpFeedback(9, '还没解决');
    expect(H.mpRequest).toHaveBeenCalledWith(
      expect.anything(),
      ConsumerEndpoints.feedbackFollowUp(9),
      'POST',
      { content: '还没解决' },
      true,
      false
    );
    H.mpRequest.mockResolvedValueOnce({ ticketId: 'T1' });
    await mod.consumerApi.supplementDisputeEvidence('T1', {
      evidenceFileIds: [11],
      note: '补图'
    });
    expect(H.mpRequest).toHaveBeenLastCalledWith(
      expect.anything(),
      ConsumerEndpoints.disputeSupplementEvidence('T1'),
      'POST',
      { evidenceFileIds: [11], note: '补图' },
      true,
      false
    );
  }, 15000);
});

describe('入口谓词（行为）', () => {
  it('反馈仅已回复/已处理可追问', () => {
    expect(canFollowUpFeedback('REPLIED')).toBe(true);
    expect(canFollowUpFeedback('handled')).toBe(true);
    expect(canFollowUpFeedback('PENDING')).toBe(false);
    expect(canFollowUpFeedback('')).toBe(false);
    expect(canFollowUpFeedback(null)).toBe(false);
  });

  it('争议仅 OPEN 可补充，证据总量上限 5 前端先拦', () => {
    expect(canSupplementDispute('OPEN')).toBe(true);
    expect(canSupplementDispute('open')).toBe(true);
    expect(canSupplementDispute('RESOLVED')).toBe(false);
    expect(canSupplementDispute(null)).toBe(false);
    expect(supplementEvidenceRemain(0, 0)).toBe(5);
    expect(supplementEvidenceRemain(3, 1)).toBe(1);
    expect(supplementEvidenceRemain(5, 2)).toBe(0);
  });
});

describe('驳回/结案通知定位（行为）', () => {
  it('INVOICE 带 invoiceId、FAULT_REPORT 带 reportId 落当前记录', () => {
    expect(consumerMessageTarget({ bizType: 'INVOICE', bizId: '42' })).toEqual({
      kind: 'navigate',
      url: '/pages/invoices/invoices?invoiceId=42'
    });
    expect(consumerMessageTarget({ bizType: 'FAULT_REPORT', bizId: '7' })).toEqual({
      kind: 'navigate',
      url: '/pages/report/report?reportId=7'
    });
    expect(consumerMessageTarget({ bizType: 'INVOICE', bizId: '' })).toEqual({
      kind: 'navigate',
      url: '/pages/invoices/invoices'
    });
    expect(consumerBizTypeLabel('INVOICE')).toBe('发票');
    expect(consumerBizTypeLabel('FAULT_REPORT')).toBe('报修');
  });
});

describe('模板展示位（结构邻近，剥注释）', () => {
  it('报修页展示状态/处理结果、待处理可撤回、reportId 定位', () => {
    expect(report).toContain('我的报修');
    expectNear(report, 'class="mine-status"', 'item.statusLabel || statusLabel(item.status)', 200);
    expect(report).toContain("displayLabel('device_fault_report_status'");
    expectNear(report, 'v-if="item.handleNote"', '处理结果：{{ item.handleNote }}');
    expectNear(report, 'v-if="item.status === \'PENDING\'"', '撤回报修');
    expectNear(
      report,
      "String(item.reportId) === locateReportId ? 'locate-fault-report'",
      'located'
    );
    expect(report).toContain("scrollToLocateAnchor('locate-fault-report')");
    expectNear(report, 'locateReportId && !locateFound', '未在报修记录中找到该条');
  });

  it('反馈追问入口由谓词守卫且提交走 followUpFeedback', () => {
    expectNear(feedback, 'v-if="canFollowUp(item)"', '提交追问', 600);
    expectNear(feedback, 'class="follow-up-wrap"', '@click="submitFollowUp(item)"', 800);
    expect(feedback).toContain('consumerApi.followUpFeedback(id, content)');
  });

  it('争议补充入口由 canSupplement 守卫且选图走 pickAndUploadEvidence', () => {
    expectNear(disputeDetail, 'v-if="canSupplement"', '补充证据');
    expect(disputeDetail).toContain('pickAndUploadEvidence(');
    expect(disputeDetail).toContain('consumerApi.supplementDisputeEvidence');
  });
});
