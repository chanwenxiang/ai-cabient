import { readFileSync } from 'node:fs';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { consumerBizTypeLabel, consumerMessageTarget } from '../utils/message-list';
import { API_PREFIX, ConsumerEndpoints } from '../api/endpoints';

/**
 * 2026-12-30 消费者请求闭环回归（2026-12-30 改行为测试）：
 * - 退款成功通知 bizType=REFUND/BALANCE_REFUND 消息中心必须能点开到当前记录；
 * - 发票驳回理由/接收邮箱/申请时间/红冲额后端回带，消费者必须看得到。
 * 落点/角标/API 走纯函数与 mock 行为断言；模板展示位无法在 uni 环境
 * mount，保留剥注释后的结构邻近断言（v-if 与插值同段，注释假锚不算）。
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
const recharge = read('./recharge/recharge.vue');
const invoices = read('./invoices/invoices.vue');

describe('退款通知消息定位（行为）', () => {
  it('REFUND 带 orderId 进订单详情且编码，无 id 回订单列表不冒充定位', () => {
    expect(consumerMessageTarget({ bizType: 'REFUND', bizId: 'O 1' })).toEqual({
      kind: 'navigate',
      url: '/pages/order-detail/order-detail?orderId=O%201'
    });
    expect(consumerMessageTarget({ bizType: 'REFUND', bizId: '' })).toEqual({
      kind: 'ordersTab',
      pendingOnly: false
    });
    expect(consumerBizTypeLabel('REFUND')).toBe('退款');
  });

  it('BALANCE_REFUND 带 requestNo 定位退余额申请，角标退余额', () => {
    expect(consumerMessageTarget({ bizType: 'BALANCE_REFUND', bizId: 'R9' })).toEqual({
      kind: 'navigate',
      url: '/pages/recharge/recharge?refundRequestNo=R9'
    });
    expect(consumerMessageTarget({ bizType: 'balance_refund', bizId: null })).toEqual({
      kind: 'navigate',
      url: '/pages/recharge/recharge'
    });
    expect(consumerBizTypeLabel('BALANCE_REFUND')).toBe('退余额');
  });

  it('未知 bizType 明示 toast，不点了没反应', () => {
    expect(consumerMessageTarget({ bizType: 'WAT', bizId: '1' })).toEqual({
      kind: 'toast',
      title: '该消息暂无可打开的页面'
    });
    expect(consumerBizTypeLabel('WAT')).toBe('');
  });
});

describe('发票字段回带（API 行为）', () => {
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

  it('listMyInvoices 走 accountInvoices 且驳回/邮箱/红冲字段原样回传', async () => {
    const mod = await import('../utils/consumer-api');
    H.mpRequest.mockResolvedValueOnce([
      {
        invoiceId: 7,
        orderId: 'O1',
        title: '抬头',
        amountCents: 100,
        status: 'REJECTED',
        rejectReason: '抬头错误',
        email: 'a@b.c',
        createdAt: '2026-12-30T00:00:00Z',
        redFlushRefundCents: 50
      }
    ]);
    const rows = await mod.consumerApi.listMyInvoices();
    expect(rows[0].rejectReason).toBe('抬头错误');
    expect(rows[0].email).toBe('a@b.c');
    expect(rows[0].createdAt).toBe('2026-12-30T00:00:00Z');
    expect(rows[0].redFlushRefundCents).toBe(50);
    // 路径真值用 API_PREFIX 拼写钉住（裸试点字面量禁散落，见 check-consumer-endpoints）
    expect(ConsumerEndpoints.accountInvoices).toBe(`${API_PREFIX}/account/invoices`);
    expect(H.mpRequest).toHaveBeenCalledWith(
      expect.anything(),
      ConsumerEndpoints.accountInvoices,
      'GET',
      undefined,
      true,
      false
    );
  }, 15000);
});

describe('模板展示位（结构邻近，剥注释）', () => {
  it('充值页消费 refundRequestNo：高亮滚动、超上限可见、未命中明示、登录回跳保留', () => {
    expectNear(
      recharge,
      "r.requestNo === locateRefundRequestNo ? 'locate-balance-refund'",
      'outline'
    );
    expect(recharge).toContain("scrollToLocateAnchor('locate-balance-refund')");
    expectNear(
      recharge,
      'locateRefundRequestNo && locateRefundScanned && !locateRefundFound',
      '未找到该笔退余额申请'
    );
    expect(recharge).toContain(
      'refundRequestNo=${encodeURIComponent(locateRefundRequestNo.value)}'
    );
    // 超 50 条上限的定位行仍可见：visibleRefundRequests 把 located 补进 rows
    expectNear(
      recharge,
      'refundRequests.value.find((r) => r.requestNo === locateRefundRequestNo.value)',
      'rows.push(located)',
      500
    );
  });

  it('审核说明/失败原因带标签且各自 v-if，不与申请原因混排', () => {
    expectNear(recharge, 'v-if="r.reviewRemark"', '审核说明：{{ r.reviewRemark }}');
    expectNear(recharge, 'v-if="r.failReason"', '失败原因：{{ r.failReason }}');
    expectNear(recharge, 'v-if="r.reason"', '申请原因：{{ r.reason }}');
  });

  it('发票驳回理由/接收邮箱/申请时间/红冲额均同段展示，invoiceId 可定位', () => {
    expectNear(invoices, 'v-if="inv.rejectReason"', '驳回理由');
    expectNear(invoices, '驳回理由', '{{ inv.rejectReason }}');
    expectNear(invoices, 'v-if="inv.email"', '接收邮箱');
    expectNear(invoices, '接收邮箱', '{{ inv.email }}');
    expectNear(invoices, 'v-if="inv.createdAt"', '申请时间');
    expectNear(
      invoices,
      'inv.redFlushRefundCents != null && inv.redFlushRefundCents > 0',
      '红冲退款'
    );
    expectNear(invoices, '红冲退款', 'fmtMoney(inv.redFlushRefundCents)');
    expectNear(invoices, "inv.invoiceId === locateInvoiceId ? 'locate-invoice'", 'outline');
    expect(invoices).toContain("scrollToLocateAnchor('locate-invoice')");
  });
});
