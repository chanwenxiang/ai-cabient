import { describe, expect, it } from 'vitest';
import orderSource from './orders/OrderListView.vue?raw';
import feedbackSource from './feedback/FeedbackView.vue?raw';
import invoiceSource from './finance/InvoiceListView.vue?raw';
import disputeSource from './disputes/DisputeListView.vue?raw';
import couponsSource from './promotions/CouponsView.vue?raw';
import userSource from './users/UserListView.vue?raw';
import writeOffSource from './warehouse/WriteOffClaimLedgerView.vue?raw';
import expirySource from './warehouse/WarehouseExpiryAlertsView.vue?raw';
import exceptionSource from './exceptions/ExceptionListView.vue?raw';
import rechargeSource from './recharges/RechargeListView.vue?raw';
import sessionSource from './sessions/SessionListView.vue?raw';
import inventoryTabSource from '../components/warehouse/WarehouseInventoryTab.vue?raw';
import movementsTabSource from '../components/warehouse/WarehouseMovementsTab.vue?raw';

/**
 * 运营后台关键信息缺失回归钉（2026-12-25 审查）：接口已下发字段不得只显 ID/空白/假 0。
 */
describe('admin 关键信息展示', () => {
  it('订单商品列展示后端 coverImageUrl 封面图，无图有占位', () => {
    expect(orderSource).toContain('row.coverImageUrl');
    expect(orderSource).toContain('goods-thumb--empty');
  });

  it('反馈列表展示联系方式与回复/处理，追加回复不回填旧回复（旧回复只读展示）', () => {
    expect(feedbackSource).toContain('row.contactInfo');
    expect(feedbackSource).toContain('row.reply');
    expect(feedbackSource).toContain('row.handlerId');
    expect(feedbackSource).toContain("replyText.value = '';");
    expect(feedbackSource).not.toContain('replyText.value = row.reply');
  });

  it('发票展示承诺交付/交付时间/抬头类型/红冲，空值有说明', () => {
    expect(invoiceSource).toContain('row.promisedDeliverAt');
    expect(invoiceSource).toContain('row.deliveredAt');
    expect(invoiceSource).toContain('titleTypeLabel(row.titleType)');
    expect(invoiceSource).toContain('row.redFlushRefundCents');
    expect(invoiceSource).toContain("maskTaxNoDisplay(row.taxNo) || '未填'");
    expect(invoiceSource).not.toContain("{{ row.taxNo || '' }}");
  });

  it('争议设备列优先显 deviceDisplayName 而非只有 deviceId', () => {
    expect(disputeSource).toContain('row.deviceDisplayName');
    expect(disputeSource).toContain('selected.deviceDisplayName');
    expect(disputeSource).toContain('enrichedUserDisplay(row)');
    expect(disputeSource).toContain('enrichedUserDisplay(selected)');
  });

  it('enrichment 字段被高频页消费：姓名/脱敏手机/柜名/商户名为主，ID 为次', () => {
    // 订单：userName/userPhone + deviceDisplayName + merchantDisplayName（列表+详情+CSV）
    expect(orderSource).toContain('enrichedUserDisplay(row)');
    expect(orderSource).toContain('row.deviceDisplayName');
    expect(orderSource).toContain('row.merchantDisplayName');
    expect(orderSource).toContain('enrichedUserDisplay(detail)');
    expect(orderSource).toContain('detail.merchantDisplayName');
    expect(orderSource).toContain('row.userPhone');
    expect(orderSource).not.toContain("{{ row.userId ?? '无' }}");
    // 反馈：提交人/处理人/柜名
    expect(feedbackSource).toContain('row.handlerName');
    expect(feedbackSource).toContain('row.deviceName');
    expect(feedbackSource).toContain('enrichedUserDisplay(row)');
    // 发票/充值/会话：用户姓名+脱敏手机
    expect(invoiceSource).toContain('enrichedUserDisplay(row)');
    expect(rechargeSource).toContain('enrichedUserDisplay(row)');
    expect(sessionSource).toContain('enrichedUserDisplay(row)');
    expect(sessionSource).toContain('row.deviceDisplayName');
    // 异常：柜名/用户/负责人姓名
    expect(exceptionSource).toContain('row.deviceName');
    expect(exceptionSource).toContain('row.assigneeName');
    expect(exceptionSource).toContain('enrichedUserDisplay(row)');
    expect(exceptionSource).not.toContain("{{ row.assigneeUserId || '未领取' }}");
  });

  it('仓库 enrichment：商品图名/仓名/库位/操作人/服务端库存金额', () => {
    expect(expirySource).toContain('row.skuImageUrl');
    expect(expirySource).toContain('enrichedSkuDisplay(row)');
    expect(expirySource).toContain('row.warehouseName');
    expect(expirySource).toContain('row.stockAmountCents');
    expect(expirySource).not.toContain('<span>{{ row.skuId }}</span>');
    expect(inventoryTabSource).toContain('row.skuImageUrl');
    expect(inventoryTabSource).toContain('row.warehouseName');
    expect(inventoryTabSource).toContain('row.stockAmountCents');
    expect(movementsTabSource).toContain('row.warehouseName');
    expect(movementsTabSource).toContain('row.binCode');
    expect(movementsTabSource).toContain('row.operatorName');
    expect(movementsTabSource).toContain('row.skuImageUrl');
  });

  it('优惠券绑定活动显活动名，并展示使用范围/承担方', () => {
    expect(couponsSource).toContain('activityNameOf(row.activityId)');
    expect(couponsSource).toContain('scopeLabelOf(row.scopeType)');
    expect(couponsSource).toContain('costBearerLabel(row)');
  });

  it('用户积分缺失显未统计，不假装 0', () => {
    expect(userSource).toContain("row.availablePoints ?? '未统计'");
    expect(userSource).not.toContain('row.availablePoints ?? 0');
  });

  it('报损台账展示报损原因原文，近效期空批次/到期日有说明', () => {
    expect(writeOffSource).toContain('row.reason');
    expect(writeOffSource).toContain('未填报损原因');
    expect(expirySource).toContain('无批次号');
    expect(expirySource).toContain('未登记到期日');
  });
});
