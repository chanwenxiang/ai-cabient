import { describe, expect, it } from 'vitest';
import prepOrderView from './replenishment/PrepOrderAdminView.vue?raw';
import productLibraryView from './skus/ProductLibraryView.vue?raw';
import stockRiskView from './reports/StockRiskView.vue?raw';
import rankingsPanel from '@/components/dashboard/RankingsPanel.vue?raw';
import routerSource from '@/router/index.ts?raw';
import menuSource from '@/config/menu.ts?raw';
import endpointsSource from '@/api/endpoints.ts?raw';

function fetchPageBlock(source: string) {
  const start = source.indexOf('fetchPage: async');
  if (start < 0) return '';
  const end = source.indexOf('\n});', start);
  return source.slice(start, end);
}

describe('P1 第1批 Admin 前端契约（2026-12-31）', () => {
  it('备货单：关键词下推后端、状态页签、详情深链、批量改与导出同源', () => {
    expect(prepOrderView).toContain('AdminEndpoints.prepOrdersList');
    expect(prepOrderView).toContain("q.set('keyword'");
    expect(prepOrderView).toContain('route.query.prepOrderId');
    expect(prepOrderView).toContain('AdminEndpoints.prepOrdersBatchUpdateItems');
    expect(prepOrderView).toContain('AdminEndpoints.prepOrdersExport');
    expect(prepOrderView).toContain('DRAFT');
    expect(prepOrderView).toContain('LOCKED');
    expect(prepOrderView).toContain('已撤销');
    // 导出按钮文案与实际一致：后端导出全部筛选结果，不得显示「导出选中 (N)」
    expect(prepOrderView).toContain('导出当前筛选结果');
    expect(prepOrderView).not.toContain('crud.exportButtonLabel');
    expect(fetchPageBlock(prepOrderView)).not.toContain('.filter(');
  });

  it('商品库/模板：金额只走单一转换函数、权限码、铺货幂等说明与双导出', () => {
    expect(productLibraryView).toContain('yuanToCents');
    expect(productLibraryView).toContain('yuanText');
    expect(productLibraryView).not.toMatch(/\/\s{0,}100\b/);
    expect(productLibraryView).toContain('ops:product-library:edit');
    expect(productLibraryView).toContain('ops:product-library:export');
    expect(productLibraryView).toContain('AdminEndpoints.distributionTemplateDistribute');
    expect(productLibraryView).toContain('重复点击幂等');
    expect(productLibraryView).toContain('AdminEndpoints.productLibraryItemsExport');
    expect(productLibraryView).toContain('AdminEndpoints.distributionTemplatesExport');
    // 组织商户下拉：服务端搜索，不再固定只取前 50；辅助接口失败不得拖死主列表
    expect(productLibraryView).toContain('remote-method="searchMerchants"');
    expect(productLibraryView).toContain("q.set('q'");
    expect(productLibraryView).not.toContain(
      "merchantsList(new URLSearchParams({ page: '0', size: '50' })"
    );
    expect(productLibraryView).not.toContain('loadMerchantOptions');
    expect(productLibraryView).toContain('Promise.allSettled');
    // 模板覆盖容量不再写死默认 8：空串=不覆盖（null 回落条目容量）
    expect(productLibraryView).toContain('留空 = 不覆盖，回落条目容量');
    expect(productLibraryView).not.toContain('capacity: templateItemForm.capacity || null');
    // 编辑不强制 ACTIVE：取不到原状态就不带 status
    expect(productLibraryView).toContain('status: itemForm.status || null');
    expect(productLibraryView).not.toContain("status: row?.status || 'ACTIVE'");
  });

  it('滞销/风险：可配置阈值默认值、后端查询、下钻当前柜', () => {
    expect(stockRiskView).toContain('AdminEndpoints.slowMoverConfig');
    expect(stockRiskView).toContain('AdminEndpoints.slowMoversList');
    expect(stockRiskView).toContain('AdminEndpoints.cabinetRiskList');
    expect(stockRiskView).toContain('configWindow = ref(14)');
    expect(stockRiskView).toContain('configCover = ref(30)');
    expect(stockRiskView).toContain('configSold = ref(0)');
    expect(stockRiskView).toContain('/devices/');
    expect(stockRiskView).toContain('/stock-health?deviceId=');
    // 配置加载失败/未加载时不得拿默认值盲存；辅助接口失败不拖死主列表
    expect(stockRiskView).toContain('Promise.allSettled');
    expect(stockRiskView).toContain('if (!slowConfig.value)');
    expect(stockRiskView).toContain('滞销阈值配置尚未加载成功');
  });

  it('首页排行榜：7/30/90 天切换、与报表同口径、空数据不假 0', () => {
    expect(rankingsPanel).toContain('AdminEndpoints.dashboardRankings');
    expect(rankingsPanel).toContain(':value="7"');
    expect(rankingsPanel).toContain(':value="30"');
    expect(rankingsPanel).toContain(':value="90"');
    expect(rankingsPanel).toContain('empty-text="暂无数据"');
    expect(rankingsPanel).toContain('netRevenueCents');
  });

  it('路由/菜单/端点同批接线', () => {
    expect(routerSource).toContain("path: 'prep-orders'");
    expect(routerSource).toContain("path: 'product-library'");
    expect(routerSource).toContain("path: 'stock-risk'");
    expect(menuSource).toContain("path: '/prep-orders'");
    expect(menuSource).toContain("path: '/product-library'");
    expect(menuSource).toContain("path: '/stock-risk'");
    expect(endpointsSource).toContain('prepOrdersList:');
    expect(endpointsSource).toContain('productLibraryItemsList:');
    expect(endpointsSource).toContain('slowMoversList:');
    expect(endpointsSource).toContain('dashboardRankings:');
  });
});
