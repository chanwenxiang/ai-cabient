import { describe, expect, it } from 'vitest';
import couponsSource from './promotions/CouponsView.vue?raw';
import memberLevelsSource from './growth/MemberLevelsView.vue?raw';
import lineManagerSource from './finance/LineManagerView.vue?raw';
import merchantWithdrawSource from './finance/MerchantWithdrawView.vue?raw';
import balanceRefundSource from './finance/BalanceRefundView.vue?raw';
import onboardingSource from './merchants/MerchantOnboardingView.vue?raw';
import replenishmentSource from './replenishment/ReplenishmentView.vue?raw';
import warehouseSource from './warehouse/WarehouseView.vue?raw';
import disputeSource from './disputes/DisputeListView.vue?raw';
import visionSource from './vision/VisionMappingView.vue?raw';
import approvalInboxSource from '@/components/OpsApprovalInbox.vue?raw';
import skuSource from './skus/SkuListView.vue?raw';
import orderSource from './orders/OrderListView.vue?raw';
import deviceListSource from './devices/DeviceListView.vue?raw';
import deviceReportSource from './reports/DeviceReportView.vue?raw';

/**
 * 「跳转定位当前记录」同类扫回归（2026-12-28）：
 * 带定位参数跳转的目标页必须真正消费（筛选/切 tab/高亮/明示），
 * 切 tab/刷新/同页二次跳转不丢失，不落未过滤全量假装定位成功。
 */
describe('deep-link locate: consistency dead links', () => {
  it('coupons consumes defId as keyword (backend q numeric = couponDefId)', () => {
    expect(couponsSource).toContain('route.query.defId');
    expect(couponsSource).toContain('qDefId ||');
  });

  it('member levels consumes memberId with explicit not-locatable notice', () => {
    expect(memberLevelsSource).toContain('route.query.memberId');
    expect(memberLevelsSource).toContain('member-level-focus-member');
    expect(memberLevelsSource).toContain('没有该会员的积分记录');
  });
});

describe('deep-link locate: approval inbox targets', () => {
  it('producer carries bizId into each business page', () => {
    expect(approvalInboxSource).toContain('tab=purchase&keyword=');
    expect(approvalInboxSource).toContain('/merchant-withdraw?tab=withdraws&requestId=');
    expect(approvalInboxSource).toContain('/merchant-withdraw?tab=adjust');
    expect(approvalInboxSource).toContain('/line-managers?tab=withdraws&requestId=');
    expect(approvalInboxSource).toContain('/balance-refunds?status=ALL&keyword=');
  });

  it('line managers consumes tab + requestId with highlight', () => {
    expect(lineManagerSource).toContain('tabFromRoute');
    expect(lineManagerSource).toContain('route.query.requestId');
    expect(lineManagerSource).toContain('withdrawRowClassName');
    expect(lineManagerSource).toContain('line-withdraw-focus');
  });

  it('merchant withdraw consumes tab + requestId', () => {
    expect(merchantWithdrawSource).toContain('tabFromRoute');
    expect(merchantWithdrawSource).toContain('merchant-withdraw-focus');
  });

  it('balance refunds consumes keyword + status over localStorage tab', () => {
    expect(balanceRefundSource).toContain('statusFromRoute() ||');
    expect(balanceRefundSource).toContain('route.query.keyword');
    expect(balanceRefundSource).toContain('applyRouteQuery');
  });

  it('warehouse consumes keyword for purchase order locate', () => {
    expect(warehouseSource).toContain('route.query.keyword');
  });

  it('replenishment maps tab=requests to fulfillment and consumes requestId', () => {
    expect(replenishmentSource).toContain("rawTab === 'requests' ? 'fulfillment'");
    expect(replenishmentSource).toContain('route.query.requestId');
    expect(replenishmentSource).toContain('replenishment-request-focus');
  });
});

describe('deep-link locate: onboarding / vision / watch gaps', () => {
  it('onboarding consumes status and locates single record across pages', () => {
    expect(onboardingSource).toContain('statusFromRoute');
    expect(onboardingSource).toContain('onboarding-focus');
    expect(onboardingSource).toContain("q.set('onboardingId', String(highlightId.value))");
    expect(onboardingSource).toContain('row.onboardingId === highlightId.value');
  });

  it('dispute go-mapping carries deviceId and vision filters by keyword', () => {
    expect(disputeSource).toContain('query.deviceId = row.deviceId');
    expect(visionSource).toContain('route.query.keyword');
    expect(visionSource).toContain('vision-mapping-focus');
    expect(visionSource).toContain('focusKeyword');
  });

  it('same-page re-jump watches cover every applied query key', () => {
    expect(skuSource).toContain('route.query.scope');
    expect(orderSource).toContain('route.query.payChannel');
    expect(deviceListSource).toContain('route.query.lifecycleStatus');
    expect(deviceReportSource).toContain('route.query.deviceId');
  });
});
