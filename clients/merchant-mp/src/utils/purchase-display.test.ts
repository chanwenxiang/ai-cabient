import { describe, expect, it } from 'vitest';
import {
  canConfirmSatelliteReceive,
  canReceiveSatellitePurchase,
  canWithdrawSatellitePurchase,
  canSubmitSatellitePurchase,
  defaultSatelliteReceiveBatch,
  defaultSatelliteReceiveExpiry,
  isSuspectSingleUnitPurchaseCost,
  parsePurchaseQtyInput,
  purchaseCatalogPriceLabel,
  purchaseLineAmountCents,
  purchaseLineTotalUnits,
  purchaseLineAmountText,
  purchaseOrderTotalCents,
  purchaseOrderTotalText,
  purchaseSelectedTotalCents,
  satellitePurchaseStatusLabel,
  satellitePurchaseSubmitHint,
  satelliteReceiveHint,
  satellitePurchaseApprovalText,
  satellitePurchaseRejectText,
  matchesSatellitePurchaseFilter,
  matchesPurchaseSkuKeyword,
  purchaseLineRemainingQty,
  purchaseOrderQtySummary,
  purchaseOrderLineUnitLabel,
  satelliteReceiveSubmittedLines,
  satelliteReceiveMinExpiryDate,
  isSatellitePurchaseCreateAccepted,
  isSatellitePurchaseReceiveSuccess
} from './purchase-display';

describe('purchase-display', () => {
  it('maps purchase status to Chinese without hash prefix', () => {
    expect(satellitePurchaseStatusLabel('PENDING_APPROVAL')).toBe('待审核');
    expect(satellitePurchaseStatusLabel('CREATED')).toBe('待收货');
    // 未知状态原样露出，不冒充处理中
    expect(satellitePurchaseStatusLabel('FOO')).toBe('未知状态（FOO）');
    expect(satellitePurchaseStatusLabel('')).toBe('状态未知');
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
    expect(canReceiveSatellitePurchase('PARTIAL_RECEIVED')).toBe(true);
    // 待审核不能收货：页面明示审核通过后才出现确认收货，不放宽状态机
    expect(canReceiveSatellitePurchase('PENDING_APPROVAL')).toBe(false);
    expect(canReceiveSatellitePurchase('RECEIVED')).toBe(false);
  });

  it('receive confirm needs batch, expiry and qty', () => {
    expect(
      canConfirmSatelliteReceive(
        [{ batchNo: '20261005', expiryDate: '2026-12-31', receivedQty: 2 }],
        '2026-10-05'
      )
    ).toBe(true);
    expect(
      canConfirmSatelliteReceive(
        [{ batchNo: '', expiryDate: '2026-12-31', receivedQty: 2 }],
        '2026-10-05'
      )
    ).toBe(false);
  });

  it('receive confirm gates every line (audit P2-19) and rejects empty rows', () => {
    // 提交发全量行：单行批次被清空时整单必须拦下（原 some() 会放行）
    expect(
      canConfirmSatelliteReceive(
        [
          { batchNo: 'B1', expiryDate: '2026-12-31', receivedQty: 2 },
          { batchNo: '', expiryDate: '2026-12-31', receivedQty: 2 }
        ],
        '2026-10-05'
      )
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

  it('目录采购价标签：每件价（折合单罐价）· 售价，整数分转元', () => {
    expect(
      purchaseCatalogPriceLabel({
        catalogUnitCostCents: 3600,
        basePriceCents: 300,
        unit: '罐',
        packQty: 24
      })
    ).toBe('每件采购价¥36.00（折合¥1.50/罐） · 售价¥3.00/罐');
    // 折合价四舍五入到分展示：1000/24=41.67 分 → ¥0.42
    expect(
      purchaseCatalogPriceLabel({ catalogUnitCostCents: 1000, basePriceCents: 300, packQty: 24 })
    ).toBe('每件采购价¥10.00（折合¥0.42/罐） · 售价¥3.00/罐');
    // 无件装省略折合段；无售价省略售价段；单位随目录 unit
    expect(
      purchaseCatalogPriceLabel({
        catalogUnitCostCents: 250,
        basePriceCents: 400,
        unit: '瓶',
        packQty: 1
      })
    ).toBe('每件采购价¥2.50 · 售价¥4.00/瓶');
    expect(purchaseCatalogPriceLabel({ catalogUnitCostCents: 3600, packQty: 24 })).toBe(
      '每件采购价¥36.00（折合¥1.50/罐）'
    );
  });

  it('疑似按单罐录入：packQty>1 且每件采购价<=单罐售价（含等号）', () => {
    const base = { basePriceCents: 300, unit: '罐', packQty: 24 };
    expect(isSuspectSingleUnitPurchaseCost({ ...base, catalogUnitCostCents: 300 })).toBe(true);
    expect(isSuspectSingleUnitPurchaseCost({ ...base, catalogUnitCostCents: 250 })).toBe(true);
    expect(isSuspectSingleUnitPurchaseCost({ ...base, catalogUnitCostCents: 301 })).toBe(false);
    expect(isSuspectSingleUnitPurchaseCost({ ...base, catalogUnitCostCents: 3600 })).toBe(false);
    // 无件装不判定；无售价不误报
    expect(
      isSuspectSingleUnitPurchaseCost({
        catalogUnitCostCents: 250,
        basePriceCents: 300,
        packQty: 1
      })
    ).toBe(false);
    expect(isSuspectSingleUnitPurchaseCost({ catalogUnitCostCents: 250, packQty: 24 })).toBe(false);
  });

  it('申请合计只按目录采购价（整数分），不带入上次价', () => {
    expect(
      purchaseSelectedTotalCents([
        { catalogUnitCostCents: 3600, packQty: 24, selected: true, qty: 2 },
        { catalogUnitCostCents: 1200, packQty: 12, selected: true, qty: 3 },
        { catalogUnitCostCents: 9999, packQty: 1, selected: false, qty: 5 },
        { catalogUnitCostCents: 9999, packQty: 1, selected: true, qty: 0 }
      ])
    ).toBe(3600 * 2 + 1200 * 3);
  });

  it('单据行金额/总额/总瓶数：件数×每件单价、件数×件装数，退货不冲减总额', () => {
    const lines = [
      { orderedQty: 2, unitCostCents: 3600, packQty: 24, returnedQty: 1 },
      { orderedQty: 3, unitCostCents: 1200, packQty: 12 },
      { orderedQty: 1, packQty: 1 }
    ];
    expect(purchaseLineAmountCents(lines[0])).toBe(7200);
    expect(purchaseLineTotalUnits(lines[0])).toBe(48);
    expect(purchaseLineTotalUnits(lines[2])).toBe(1);
    expect(purchaseOrderTotalCents(lines)).toBe(7200 + 3600);
    expect(purchaseOrderTotalCents([])).toBe(0);
    expect(purchaseOrderTotalCents(undefined)).toBe(0);
    // 单价缺失不假 0：行金额/合计显「暂无/未填全」
    expect(purchaseLineAmountText({ orderedQty: 2 })).toBe('暂无');
    expect(purchaseOrderTotalText([])).toBe('暂无');
    expect(
      purchaseOrderTotalText([{ orderedQty: 2, unitCostCents: 3600 }, { orderedQty: 1 }])
    ).toBe('¥72.00（单价未填全）');
  });

  it('defaults batch to yyyymmdd and expiry about 90 days out', () => {
    const now = new Date('2026-10-05T00:00:00');
    expect(defaultSatelliteReceiveBatch(now)).toBe('20261005');
    expect(defaultSatelliteReceiveExpiry(now)).toBe('2027-01-03');
  });

  it('禁用按钮给缺项原因（2026-12-24 体验审查）', () => {
    expect(satellitePurchaseSubmitHint({ warehouseId: '', supplierId: '', lines: [] })).toContain(
      '选择仓库'
    );
    expect(
      satellitePurchaseSubmitHint({
        warehouseId: 'WH-1',
        supplierId: 'SUP-1',
        lines: [{ selected: true, qty: 1 }]
      })
    ).toBe('');
    expect(
      satelliteReceiveHint([{ batchNo: '', expiryDate: '', receivedQty: 1 }], '2026-10-05')
    ).toContain('补齐批次');
    expect(
      satelliteReceiveHint(
        [{ batchNo: 'B1', expiryDate: '2027-01-01', receivedQty: 1 }],
        '2026-10-05'
      )
    ).toBe('');
  });
});

describe('批次2 采购撤回', () => {
  it('待审核/待收货且未收货可撤回', () => {
    expect(canWithdrawSatellitePurchase({ status: 'PENDING_APPROVAL', lines: [] })).toBe(true);
    expect(
      canWithdrawSatellitePurchase({ status: 'CREATED', lines: [{ alreadyReceived: 0 }] })
    ).toBe(true);
  });

  it('已收货/已退/终态不可撤回', () => {
    expect(
      canWithdrawSatellitePurchase({ status: 'CREATED', lines: [{ alreadyReceived: 1 }] })
    ).toBe(false);
    expect(canWithdrawSatellitePurchase({ status: 'CREATED', lines: [{ returnedQty: 1 }] })).toBe(
      false
    );
    for (const status of ['PARTIAL_RECEIVED', 'RECEIVED', 'REJECTED', 'CANCELLED', '']) {
      expect(canWithdrawSatellitePurchase({ status, lines: [] })).toBe(false);
    }
  });
});

describe('审批展示/列表筛选/收货行语义（2026-12-27 采购单 sweep）', () => {
  it('待审核说清节点与待处理人，多人截断；未回填明说未同步', () => {
    expect(
      satellitePurchaseApprovalText({
        status: 'PENDING_APPROVAL',
        approvalCurrentNodeName: '财务审批',
        approvalPendingAssigneeNames: ['张三', '李四', '王五'],
        approvalSelfSubmitted: true
      })
    ).toBe('待审核 · 财务审批 · 待张三、李四等3人处理 · 您提交的单据');
    expect(satellitePurchaseApprovalText({ status: 'PENDING_APPROVAL' })).toContain('未同步');
    expect(
      satellitePurchaseApprovalText({ status: 'PENDING_APPROVAL', approvalPendingForMe: true })
    ).toContain('待您处理');
    expect(satellitePurchaseApprovalText({ status: 'CREATED' })).toBe('');
  });

  it('已驳回给原因，缺失明说未同步', () => {
    expect(
      satellitePurchaseRejectText({ status: 'REJECTED', approvalRejectReason: '价格偏高' })
    ).toBe('驳回原因：价格偏高');
    expect(satellitePurchaseRejectText({ status: 'REJECTED' })).toContain('未同步');
    expect(satellitePurchaseRejectText({ status: 'CREATED', approvalRejectReason: 'x' })).toBe('');
  });

  it('状态分组与关键词筛选（单号/供应商/商品/待处理人）', () => {
    const order = {
      purchaseOrderId: 42,
      supplierName: '华润饮料',
      warehouseName: '城东分仓',
      status: 'PARTIAL_RECEIVED',
      refNo: 'MP-1',
      approvalPendingAssigneeNames: ['张三'],
      lines: [{ skuId: 'SKU-9', skuName: '可乐' }]
    };
    expect(matchesSatellitePurchaseFilter(order, 'RECEIVABLE', '')).toBe(true);
    expect(matchesSatellitePurchaseFilter(order, 'PENDING_APPROVAL', '')).toBe(false);
    expect(matchesSatellitePurchaseFilter(order, 'ALL', '可乐')).toBe(true);
    expect(matchesSatellitePurchaseFilter(order, 'ALL', '42')).toBe(true);
    expect(matchesSatellitePurchaseFilter(order, 'ALL', '不存在')).toBe(false);
    expect(matchesPurchaseSkuKeyword({ skuId: 'SKU-9', skuName: '可乐' }, 'sku-9')).toBe(true);
    expect(matchesPurchaseSkuKeyword({ skuId: 'SKU-9', skuName: '可乐' }, '雪碧')).toBe(false);
  });

  it('待收/汇总/单位回落', () => {
    const lines = [
      { orderedQty: 5, alreadyReceived: 2, returnedQty: 1 },
      { orderedQty: 3, receivedQty: 3 }
    ];
    expect(purchaseLineRemainingQty(lines[0])).toBe(3);
    expect(purchaseOrderQtySummary(lines)).toEqual({
      lineCount: 2,
      orderedCases: 8,
      receivedCases: 5,
      remainingCases: 3,
      returnedCases: 1
    });
    expect(purchaseOrderLineUnitLabel({ packQty: 24 })).toBe('罐');
    expect(purchaseOrderLineUnitLabel({ packQty: 1 })).toBe('件');
    expect(purchaseOrderLineUnitLabel({ unit: '瓶', packQty: 12 })).toBe('瓶');
  });

  it('整行未到保持已收数即不提交；临期 7 天内拦下并给下限', () => {
    const lines = [
      { batchNo: 'B1', expiryDate: '2027-02-01', receivedQty: 5, alreadyReceived: 0 },
      // 整行未到：实收=已收=0，不提交，也不因批次为空拦整单
      { batchNo: '', expiryDate: '', receivedQty: 0, alreadyReceived: 0 },
      // 已收满行：不提交
      { batchNo: '', expiryDate: '', receivedQty: 3, alreadyReceived: 3 }
    ];
    expect(satelliteReceiveSubmittedLines(lines)).toHaveLength(1);
    expect(canConfirmSatelliteReceive(lines, '2026-12-27')).toBe(true);
    // 全部保持已收数 = 无可入库增量，不可确认且提示说清
    expect(
      canConfirmSatelliteReceive(
        [{ batchNo: 'B1', expiryDate: '2027-02-01', receivedQty: 0, alreadyReceived: 0 }],
        '2026-12-27'
      )
    ).toBe(false);
    expect(
      satelliteReceiveHint(
        [{ batchNo: 'B1', expiryDate: '2027-02-01', receivedQty: 0, alreadyReceived: 0 }],
        '2026-12-27'
      )
    ).toContain('整行未到');
    // 临期：2026-12-27 + 7 = 2027-01-03，之前到期拒收
    expect(satelliteReceiveMinExpiryDate(new Date('2026-12-27T04:00:00Z'))).toBe('2027-01-03');
    expect(
      canConfirmSatelliteReceive(
        [{ batchNo: 'B1', expiryDate: '2027-01-02', receivedQty: 1, alreadyReceived: 0 }],
        '2026-12-27'
      )
    ).toBe(false);
    expect(
      satelliteReceiveHint(
        [{ batchNo: 'B1', expiryDate: '2027-01-02', receivedQty: 1, alreadyReceived: 0 }],
        '2026-12-27'
      )
    ).toContain('2027-01-03');
    // 纯批次修正（无增量）不触发临期拦截
    expect(
      canConfirmSatelliteReceive(
        [
          {
            batchNo: 'B2',
            expiryDate: '2026-12-30',
            receivedQty: 3,
            alreadyReceived: 3,
            batchEdited: true
          }
        ],
        '2026-12-27'
      )
    ).toBe(true);
  });
});

describe('采购回包校验：2xx 不等于成功（中危）', () => {
  it('收货须单号一致且状态已收货/部分收货', () => {
    expect(isSatellitePurchaseReceiveSuccess({ purchaseOrderId: 8, status: 'RECEIVED' }, 8)).toBe(
      true
    );
    expect(
      isSatellitePurchaseReceiveSuccess({ purchaseOrderId: '8', status: 'PARTIAL_RECEIVED' }, 8)
    ).toBe(true);
    expect(
      isSatellitePurchaseReceiveSuccess({ purchaseOrderId: 8, status: 'PENDING_APPROVAL' }, 8)
    ).toBe(false);
    expect(isSatellitePurchaseReceiveSuccess({ purchaseOrderId: 9, status: 'RECEIVED' }, 8)).toBe(
      false
    );
    expect(isSatellitePurchaseReceiveSuccess(null, 8)).toBe(false);
    expect(isSatellitePurchaseReceiveSuccess({ status: 'RECEIVED' }, 8)).toBe(false);
    // 仅批次修正（无数量增量）状态仍 CREATED 算成功；有增量时 CREATED 不算
    expect(
      isSatellitePurchaseReceiveSuccess({ purchaseOrderId: 8, status: 'CREATED' }, 8, false)
    ).toBe(true);
    expect(
      isSatellitePurchaseReceiveSuccess({ purchaseOrderId: 8, status: 'CREATED' }, 8, true)
    ).toBe(false);
    expect(
      isSatellitePurchaseReceiveSuccess({ purchaseOrderId: 8, status: 'REJECTED' }, 8, false)
    ).toBe(false);
  });
  it('建单回放已驳回/已取消不算提交成功', () => {
    expect(
      isSatellitePurchaseCreateAccepted({ purchaseOrderId: 8, status: 'PENDING_APPROVAL' })
    ).toBe(true);
    expect(isSatellitePurchaseCreateAccepted({ purchaseOrderId: 8, status: 'REJECTED' })).toBe(
      false
    );
    expect(isSatellitePurchaseCreateAccepted({ purchaseOrderId: 8, status: 'CANCELLED' })).toBe(
      false
    );
    expect(isSatellitePurchaseCreateAccepted({ status: 'CREATED' })).toBe(false);
    expect(isSatellitePurchaseCreateAccepted(null)).toBe(false);
  });
});
