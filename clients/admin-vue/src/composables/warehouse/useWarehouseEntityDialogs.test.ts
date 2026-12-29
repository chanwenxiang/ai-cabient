import { beforeEach, describe, expect, it, vi } from 'vitest';
import { computed, ref } from 'vue';

vi.mock('element-plus', () => ({
  ElMessage: { error: vi.fn(), success: vi.fn(), warning: vi.fn() },
  ElMessageBox: { confirm: vi.fn() }
}));

vi.mock('@/api/client', () => ({ api: { request: vi.fn() } }));
vi.mock('@/api/endpoints', () => ({
  AdminEndpoints: {
    suppliersPayablePay: (id: string | number) => `/payables/${id}/pay`,
    merchantsCatalogPage: (extra?: Record<string, string | number>) =>
      `/merchants?${new URLSearchParams(extra as Record<string, string>).toString()}`,
    lineManagersList: (q: URLSearchParams) => `/line-managers?${q.toString()}`
    // rbacOperatorsPage 刻意不 mock：负责人池加载失败走 catch，不消费 api.request mock 队列
  }
}));

import { api } from '@/api/client';
import { useWarehouseEntityDialogs } from './useWarehouseEntityDialogs';

function makeDialogs() {
  return useWarehouseEntityDialogs({
    saving: ref(false),
    dialogBootLoading: ref(false),
    tab: ref('payables'),
    loadedTabs: ref(new Set<string>()),
    loadTab: vi.fn().mockResolvedValue(undefined),
    filterWarehouseId: ref(''),
    activeWarehouses: computed(() => []),
    skus: ref([]),
    loadWarehousesSoft: vi.fn().mockResolvedValue(undefined),
    ensureMeta: vi.fn().mockResolvedValue(undefined)
  });
}

describe('供应商付款幂等键', () => {
  beforeEach(() => vi.clearAllMocks());

  it('首次响应丢失后重试复用同一稳定键', async () => {
    vi.mocked(api.request)
      .mockRejectedValueOnce(new Error('response lost'))
      .mockResolvedValueOnce({});
    const dialogs = makeDialogs();
    dialogs.openPay({ payableId: 7, balanceCents: 10000 });
    Object.assign(dialogs.paymentForm, {
      payeeId: 41,
      payeeAccountId: 42,
      voucherNo: 'VOUCHER-1',
      paidAt: '2026-11-28T10:00'
    });

    await dialogs.savePayment();
    await dialogs.savePayment();

    const calls = vi.mocked(api.request).mock.calls;
    expect(calls).toHaveLength(2);
    const first = calls[0]?.[2] as {
      idempotencyKey: string;
      payeeId: number;
      payeeAccountId: number;
      voucherNo: string;
      paidAt: string;
    };
    const second = calls[1]?.[2] as typeof first;
    expect(first.idempotencyKey).toMatch(/^supplier-pay-/);
    expect(first.payeeId).toBe(41);
    expect(first.payeeAccountId).toBe(42);
    expect(first.voucherNo).toBe('VOUCHER-1');
    expect(first.paidAt).toMatch(/Z$/);
    expect(second.idempotencyKey).toBe(first.idempotencyKey);
    expect(second.paidAt).toBe(first.paidAt);
  });
});

describe('经营模式商户/线长下拉池', () => {
  beforeEach(() => vi.clearAllMocks());

  it('商户远程搜索映射选项，已绑商户不在结果时注入合成选项', async () => {
    vi.mocked(api.request).mockResolvedValueOnce({
      items: [{ merchantId: 'M1', merchantName: '甲商户' }],
      total: 1
    });
    const dialogs = makeDialogs();
    dialogs.warehouseForm.merchantId = 'M9';
    await dialogs.searchMerchantOptions('甲');
    expect(dialogs.merchantSearchFailed.value).toBe(false);
    expect(dialogs.merchantOptions.value).toEqual([
      { merchantId: 'M9', label: '当前绑定商户（M9）' },
      { merchantId: 'M1', label: '甲商户（M1）' }
    ]);
  });

  it('商户搜索失败标记 failed 以便 UI 回退手填', async () => {
    vi.mocked(api.request).mockRejectedValueOnce(new Error('403'));
    const dialogs = makeDialogs();
    await dialogs.searchMerchantOptions();
    expect(dialogs.merchantSearchFailed.value).toBe(true);
  });

  it('线长池只取已绑 userId 的 ACTIVE 线长', async () => {
    vi.mocked(api.request)
      .mockResolvedValueOnce({ items: [], total: 0 }) // 商户搜索
      .mockResolvedValueOnce({
        items: [
          {
            managerId: 1,
            managerName: '线长甲',
            phone: '13800000001',
            userId: 11,
            status: 'ACTIVE'
          },
          { managerId: 2, managerName: '未绑线长', phone: '13800000002', status: 'ACTIVE' },
          { managerId: 3, managerName: '停用线长', userId: 13, status: 'INACTIVE' }
        ],
        total: 3
      });
    const dialogs = makeDialogs();
    dialogs.openWarehouse();
    await vi.waitFor(() => expect(dialogs.lineLeaderLoading.value).toBe(false));
    expect(dialogs.lineLeaderPoolFallback.value).toBe(false);
    expect(dialogs.lineLeaderOptions.value).toEqual([
      { userId: 11, label: '线长甲（13800000001） · 用户 11' }
    ]);
  });
});
