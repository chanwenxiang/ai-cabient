import { describe, expect, it } from 'vitest';
import {
  canConfirmSatelliteReceive,
  canReceiveSatellitePurchase,
  canSubmitSatellitePurchase,
  defaultSatelliteReceiveBatch,
  defaultSatelliteReceiveExpiry,
  lastPurchaseUnitCostCents,
  parsePurchaseQtyInput,
  satellitePurchaseStatusLabel,
  satellitePurchaseSubmitHint,
  satelliteReceiveHint
} from './purchase-display'; 

describe('purchase-display', () => {
  it('maps purchase status to Chinese without hash prefix', () => {
    expect(satellitePurchaseStatusLabel('PENDING_APPROVAL')).toBe('待审核');
    expect(satellitePurchaseStatusLabel('CREATED')).toBe('待收货');
  });

  it('submit requires warehouse, supplier and selected qty', () => {
    expect(
      canSubmitSatellitePurchase({
        warehouseId: 'WH-1',
        supplierId: 'SUP-1',
        lines: [{ selected: true, qty: 2 }]
      })
    ).toBe(true);
    expect(
      canSubmitSatellitePurchase({
        warehouseId: '',
        supplierId: 'SUP-1',
        lines: [{ selected: true, qty: 2 }]
      })
    ).toBe(false);
    expect(
      canSubmitSatellitePurchase({
        warehouseId: 'WH-1',
        supplierId: 'SUP-1',
        lines: [{ selected: true, qty: 0 }]
      })
    ).toBe(false);
  });

  it('only pending receive statuses can confirm inbound', () => {
    expect(canReceiveSatellitePurchase('CREATED')).toBe(true);
    expect(canReceiveSatellitePurchase('PENDING_APPROVAL')).toBe(false);
  });

  it('receive confirm needs batch, expiry and qty', () => {
    expect(
      canConfirmSatelliteReceive([
        { batchNo: '20261005', expiryDate: '2026-12-31', receivedQty: 2 }
      ])
    ).toBe(true);
    expect(
      canConfirmSatelliteReceive([{ batchNo: '', expiryDate: '2026-12-31', receivedQty: 2 }])
    ).toBe(false);
  });

  it('receive confirm gates every line (audit P2-19) and rejects empty rows', () => {
    // 提交发全量行：单行批次被清空时整单必须拦下（原 some() 会放行）
    expect(
      canConfirmSatelliteReceive([
        { batchNo: 'B1', expiryDate: '2026-12-31', receivedQty: 2 },
        { batchNo: '', expiryDate: '2026-12-31', receivedQty: 2 }
      ])
    ).toBe(false);
    // 空行数组保持不可提交（every 对空数组为 true，需显式守卫）
    expect(canConfirmSatelliteReceive([])).toBe(false);
  });

  it('B8 数量直输只认非负整数并钳制', () => {
    expect(parsePurchaseQtyInput('50')).toBe(50);
    expect(parsePurchaseQtyInput(' 0 ')).toBe(0);
    expect(parsePurchaseQtyInput('')).toBeNull();
    expect(parsePurchaseQtyInput('1.5')).toBeNull();
    expect(parsePurchaseQtyInput('-3')).toBeNull();
    expect(parsePurchaseQtyInput('99999')).toBe(9999);
    expect(parsePurchaseQtyInput('2', { min: 3, max: 10 })).toBe(3);
  });

  it('B8 上次价同供应商优先、最新单为准、驳回单不算', () => {
    const orders = [
      {
        purchaseOrderId: 9,
        supplierId: 'SUP-2',
        status: 'RECEIVED',
        lines: [{ skuId: 'SKU-A', unitCostCents: 999 }]
      },
      {
        purchaseOrderId: 8,
        supplierId: 'SUP-1',
        status: 'RECEIVED',
        lines: [{ skuId: 'SKU-A', unitCostCents: 320 }]
      },
      {
        purchaseOrderId: 10,
        supplierId: 'SUP-1',
        status: 'REJECTED',
        lines: [{ skuId: 'SKU-A', unitCostCents: 111 }]
      }
    ];
    expect(lastPurchaseUnitCostCents(orders, 'SKU-A', 'SUP-1')).toBe(320);
    expect(lastPurchaseUnitCostCents(orders, 'SKU-A', 'SUP-3')).toBe(999);
    expect(lastPurchaseUnitCostCents(orders, 'SKU-B', 'SUP-1')).toBeNull();
  });

  it('defaults batch to yyyymmdd and expiry about 90 days out', () => {
    const now = new Date('2026-10-05T00:00:00');
    expect(defaultSatelliteReceiveBatch(now)).toBe('20261005');
    expect(defaultSatelliteReceiveExpiry(now)).toBe('2027-01-03');
  });

  it('禁用按钮给缺项原因（2026-12-24 体验审查）', () => {
    expect(
      satellitePurchaseSubmitHint({ warehouseId: '', supplierId: '', lines: [] })
    ).toContain('选择仓库');
    expect(
      satellitePurchaseSubmitHint({
        warehouseId: 'WH-1',
        supplierId: 'SUP-1',
        lines: [{ selected: true, qty: 1 }]
      })
    ).toBe('');
    expect(satelliteReceiveHint([{ batchNo: '', expiryDate: '', receivedQty: 0 }])).toContain(
      '补齐批次'
    );
    expect(
      satelliteReceiveHint([{ batchNo: 'B1', expiryDate: '2027-01-01', receivedQty: 1 }])
    ).toBe('');
  });
}); 
