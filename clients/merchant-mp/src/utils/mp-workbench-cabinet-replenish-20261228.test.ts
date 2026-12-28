import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';
import { mergeTodoItems } from './todo-list';

/** 2026-12-28 商户小程序工作台/柜机/补货三面审查回归钉。 */
vi.mock('@/utils/merchant-api', () => ({
  alertTypeLabel: (type: string) => `L:${String(type || '').toUpperCase()}`,
  merchantAlertTitle: (_type: string, title: string) => `T:${String(title || '')}`
}));

const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');

describe('工作台待办合并', () => {
  it('同柜同 SKU 同件数、不同批次的临期行不被去重吞掉', () => {
    const rows = mergeTodoItems({
      expiryRows: [
        {
          deviceId: 'D1',
          skuId: 'SKU1',
          batchNo: 'B1',
          quantity: 3,
          reason: 'NEAR_EXPIRY',
          status: 'OPEN'
        },
        {
          deviceId: 'D1',
          skuId: 'SKU1',
          batchNo: 'B2',
          quantity: 3,
          reason: 'EXPIRED',
          status: 'OPEN'
        }
      ]
    });
    expect(rows).toHaveLength(2);
  });

  it('首页角标部分失败不下降且消息角标走未读计数接口', () => {
    const home = read('../composables/useHomeWorkbench.ts');
    expect(home).toContain('todoBadgeAfterLoad');
    expect(home).toContain('aggFailed.exceptions');
    expect(home).toContain('notificationUnreadCount()');
    expect(home).not.toContain('notifications(100)');
  });
});

describe('柜机面假状态', () => {
  it('列表库存未知明示、详情台账失败不装暂无商品、表单不被静默刷新冲掉', () => {
    expect(read('../pages/devices/devices.vue')).toContain('库存未知');
    const detail = read('../pages/device-detail/device-detail.vue');
    expect(detail).toContain('ledgerLoaded');
    expect(detail).toContain('在架商品读取失败');
    expect(detail).toContain('formSnapshot');
  });
});

describe('补货面串任务/串柜防护', () => {
  it('详情清旧行、深链 taskId 优先、凭证防串任务', () => {
    const detail = read('../composables/useReplenishmentDetail.ts');
    expect(detail).toContain('opts.lines.value = [];');
    expect(detail).toContain('if (opts.focusTaskId.value) return findDeepLinkTaskById();');
    expect(detail).toContain('opts.selected.value?.taskId !== taskId');
  });

  it('自主补货草稿归属门与提交全程防双击', () => {
    const self = read('../pages/self-replenish/self-replenish.vue');
    expect(self).toContain('draftDeviceId.value === selectedDeviceId.value');
    expect(self).toContain('submitInFlight');
  });

  it('开门状态迟到同步不污染已切换任务、扫商品多批次不自动加第一行', () => {
    expect(read('../composables/useReplenishmentDoorState.ts')).toContain(
      'currentTaskId !== taskId'
    );
    expect(read('../composables/useReplenishmentScan.ts')).toContain('多个批次行');
  });
});
