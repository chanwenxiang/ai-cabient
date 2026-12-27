import { describe, expect, it } from 'vitest';
import { ref } from 'vue';
import type { Router } from 'vue-router';
import { useWarehouseLabels } from './useWarehouseLabels';

function makeLabels() {
  return useWarehouseLabels({
    suppliers: ref([]),
    warehouses: ref([]),
    devices: ref([]),
    skus: ref([]),
    router: { resolve: () => ({ href: '' }) } as unknown as Router
  });
}

/** L-08：采购退货 VOIDED 此前无中文映射，列表直接显示裸码。 */
describe('采购退货状态标签', () => {
  it('VOIDED 显示已作废（大小写不敏感）', () => {
    const { returnStatusLabel } = makeLabels();
    expect(returnStatusLabel('VOIDED')).toBe('已作废');
    expect(returnStatusLabel('voided')).toBe('已作废');
  });

  it('既有状态不回退：COMPLETED/CANCELLED/空', () => {
    const { returnStatusLabel } = makeLabels();
    expect(returnStatusLabel('COMPLETED')).toBe('已完成');
    expect(returnStatusLabel('CANCELLED')).toBe('已取消');
    expect(returnStatusLabel(undefined)).toBe('已完成');
  });
});
