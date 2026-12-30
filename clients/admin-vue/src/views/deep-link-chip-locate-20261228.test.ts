import { describe, expect, it } from 'vitest';
import stockHealthSource from './reports/StockHealthView.vue?raw';
import replenishmentSource from './replenishment/ReplenishmentView.vue?raw';
import warehouseSource from './warehouse/WarehouseView.vue?raw';
import warehouseRouteSource from '@/composables/warehouse/useWarehouseRouteLifecycle.ts?raw';
import warehouseLoaderSource from '@/composables/warehouse/useWarehouseTabLoader.ts?raw';
import warehouseFiltersSource from '@/composables/warehouse/useWarehouseListFilters.ts?raw';
import merchantSplitsSource from './merchants/MerchantSplitsView.vue?raw';
import reconciliationSource from './reconciliation/ReconciliationView.vue?raw';

/**
 * 工作台 chip/告警行下钻深链目标页消费回归（2026-12-28）：
 * 缺货 SHORTAGE、补货 OPEN/keyword、未上柜 outboundId、分账 deviceId/keyword、
 * 对账 date/channel 必须真正落筛选，残留筛选清零，定位提示可见可清除。
 */
describe('deep-link chip locate: stock health SHORTAGE + skuId', () => {
  it('SHORTAGE is a valid dimension with radio option', () => {
    expect(stockHealthSource).toContain('value="SHORTAGE">缺货/低库存');
    expect(stockHealthSource).toContain("'ALL', 'SHORTAGE', 'STOCKOUT'");
  });

  it('dimension deep link clears absent residual filters, menu entry keeps them', () => {
    expect(stockHealthSource).toContain('const hasDimension = VALID_DIMS.has(dimRaw)');
    expect(stockHealthSource).toContain('无 dimension（菜单直达）则保留用户上次选择');
  });

  it('skuId is passed through, front-filtered as fallback, with clearable locate bar', () => {
    expect(stockHealthSource).toContain("q.set('skuId', focusSkuId.value.trim())");
    // 请求时点快照 focusAtFetch（防切筛选后旧响应按新 focus 过滤串行）：
    // 单页装得下时本页全集过滤、多页时全量扫描逐页过滤，total 只报命中数不冒充全量。
    expect(stockHealthSource).toContain('const focusAtFetch = focusSkuId.value;');
    expect(stockHealthSource).toContain('allItems.filter((r) => r.skuId === focusAtFetch)');
    expect(stockHealthSource).toContain('rows.filter((r) => r.skuId === focusAtFetch)');
    expect(stockHealthSource).toContain('total = matched.length;');
    expect(stockHealthSource).toContain('focusScanTruncated.value = total > FOCUS_SCAN_MAX;');
    expect(stockHealthSource).toContain('stock-health-sku-focus');
    expect(stockHealthSource).toContain('route.query.skuId');
  });
});

describe('deep-link chip locate: replenishment OPEN + keyword', () => {
  it('status dropdown has OPEN pending option', () => {
    expect(replenishmentSource).toContain('label="待处理（待执行+进行中）" value="OPEN"');
  });

  it('applyRouteQuery consumes status and keyword on fulfillment tab', () => {
    expect(replenishmentSource).toContain('route.query.status');
    expect(replenishmentSource).toContain('route.query.keyword');
    expect(replenishmentSource).toContain('fulfillmentKeyword.value = qKeyword');
  });

  it('syncRouteQuery preserves status and keyword', () => {
    expect(replenishmentSource).toContain('query.status = fulfillmentStatus.value');
    expect(replenishmentSource).toContain('query.keyword = fulfillmentKeyword.value.trim()');
  });
});

describe('deep-link chip locate: warehouse transit outboundId', () => {
  it('route lifecycle consumes, syncs and watches outboundId', () => {
    expect(warehouseRouteSource).toContain('route.query.outboundId');
    expect(warehouseRouteSource).toContain('query.outboundId = deps.focusOutboundId.value');
    expect(warehouseRouteSource).toContain('deps.route.query.outboundId');
  });

  it('transit request passes outboundId through and list filters/highlights it', () => {
    expect(warehouseLoaderSource).toContain("q.set('outboundId', deps.focusOutboundId.value)");
    expect(warehouseFiltersSource).toContain(
      "String(r.outboundId ?? '') === deps.focusOutboundId.value"
    );
    expect(warehouseFiltersSource).toContain('clearFocusOutbound');
  });

  it('locate tag is visible and clearable', () => {
    expect(warehouseSource).toContain('transit-outbound-focus');
    expect(warehouseSource).toContain('@close="clearFocusOutbound"');
  });
});

describe('deep-link chip locate: merchant splits deviceId + keyword', () => {
  it('consumes deviceId and keyword, passes them to the splits API', () => {
    expect(merchantSplitsSource).toContain('route.query.deviceId');
    expect(merchantSplitsSource).toContain('route.query.keyword');
    expect(merchantSplitsSource).toContain("q.set('deviceId', splitDeviceId.value.trim())");
    expect(merchantSplitsSource).toContain("q.set('keyword', splitKeyword.value.trim())");
  });

  it('filters are visible/clearable and EXCEPTION option stays', () => {
    expect(merchantSplitsSource).toContain('split-device-filter');
    expect(merchantSplitsSource).toContain('split-keyword-filter');
    expect(merchantSplitsSource).toContain('value="EXCEPTION"');
  });
});

describe('deep-link chip locate: reconciliation date + channel', () => {
  it('consumes date into date filter and channel/status stay wired', () => {
    expect(reconciliationSource).toContain('route.query.date');
    expect(reconciliationSource).toContain('recon-date-filter');
    expect(reconciliationSource).toContain('route.query.channel');
    expect(reconciliationSource).toContain('route.query.status');
  });

  it('date filters by reconDate and pushes from/to to backend', () => {
    expect(reconciliationSource).toContain("String(row.reconDate ?? '').slice(0, 10)");
    expect(reconciliationSource).toContain("q.set('from', dateFilter.value)");
    expect(reconciliationSource).toContain('query.date = dateFilter.value');
  });
});
