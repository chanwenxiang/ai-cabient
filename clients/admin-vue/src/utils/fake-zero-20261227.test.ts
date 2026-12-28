import { describe, expect, it } from 'vitest';
import devicePricingCard from '../components/device/DevicePricingCard.vue?raw';
import opsApprovalInbox from '../components/OpsApprovalInbox.vue?raw';
import useDevicePricing from '../composables/device/useDevicePricing.ts?raw';
import useWarehouseEntityDialogs from '../composables/warehouse/useWarehouseEntityDialogs.ts?raw';
import footfall from '../views/analytics/FootfallView.vue?raw';
import disputeList from '../views/disputes/DisputeListView.vue?raw';
import exceptionList from '../views/exceptions/ExceptionListView.vue?raw';
import lineManager from '../views/finance/LineManagerView.vue?raw';
import lineRoutes from '../views/finance/LineRoutesView.vue?raw';
import adCampaigns from '../views/growth/AdCampaignsView.vue?raw';
import merchantSplits from '../views/merchants/MerchantSplitsView.vue?raw';
import orderList from '../views/orders/OrderListView.vue?raw';
import coupons from '../views/promotions/CouponsView.vue?raw';
import promotions from '../views/promotions/PromotionsView.vue?raw';
import approvalInbox from '../views/system/ApprovalInboxView.vue?raw';
import orgSites from '../views/system/OrgSitesView.vue?raw';
import userList from '../views/users/UserListView.vue?raw';
import supplierReconciliation from '../views/warehouse/SupplierReconciliationView.vue?raw';
import warehouseMonthlyClose from '../views/warehouse/WarehouseMonthlyCloseSheetsView.vue?raw';
import warehouse from '../views/warehouse/WarehouseView.vue?raw';

/**
 * 假 0 回归（2026-12-27 P1）：财务外残留 yuanTextZero 已清，
 * 金额缺失必须走 yuanText（未统计）/ centsToYuanCsv（空串），不得回潮。
 */
const FIXED_SOURCES: Record<string, string> = {
  DevicePricingCard: devicePricingCard,
  OpsApprovalInbox: opsApprovalInbox,
  useDevicePricing,
  useWarehouseEntityDialogs,
  FootfallView: footfall,
  DisputeListView: disputeList,
  ExceptionListView: exceptionList,
  LineManagerView: lineManager,
  LineRoutesView: lineRoutes,
  AdCampaignsView: adCampaigns,
  MerchantSplitsView: merchantSplits,
  OrderListView: orderList,
  CouponsView: coupons,
  PromotionsView: promotions,
  ApprovalInboxView: approvalInbox,
  OrgSitesView: orgSites,
  UserListView: userList,
  SupplierReconciliationView: supplierReconciliation,
  WarehouseMonthlyCloseSheetsView: warehouseMonthlyClose,
  WarehouseView: warehouse
};

describe('假 0 治理：yuanTextZero 不回潮', () => {
  it.each(Object.entries(FIXED_SOURCES))('%s 不再引用 yuanTextZero', (_name, source) => {
    expect(source).not.toContain('yuanTextZero');
  });

  it('OrderList 金额 helper 缺失显未统计、CSV 缺失空串', () => {
    expect(orderList).toContain('return yuanText(cents)');
    expect(orderList).toContain('centsToYuanCsv(row.totalAmountCents)');
    expect(orderList).not.toContain('centsToYuanDigits(cents)');
  });

  it('合计未知不低估：应付汇总/批量提现走 sumKnown', () => {
    expect(warehouse).toContain('sumKnown(rows.map');
    expect(lineManager).toContain('sumKnown(targets.map((r) => r.amountCents))');
  });

  it('审批采购合计缺行金额抛错防盲批', () => {
    expect(approvalInbox).toContain('采购单明细金额未统计');
    expect(opsApprovalInbox).toContain('采购单明细金额未统计');
  });
});
