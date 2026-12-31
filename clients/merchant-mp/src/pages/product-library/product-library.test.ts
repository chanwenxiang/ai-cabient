import { describe, expect, it } from 'vitest';
import pageSource from './product-library.vue?raw';
import navSource from '@/config/merchant-nav.ts?raw';
import endpointsSource from '@/api/endpoints.ts?raw';
import { merchantPackForPerm } from '@aicabinet/shared-rbac';

describe('商户端商品库/铺货模板（CB-109，2026-12-31）', () => {
  it('页面接线后端端点与权限，平台共享商品只读', () => {
    expect(pageSource).toContain('MerchantEndpoints.productLibrary');
    expect(pageSource).toContain('MerchantEndpoints.distributionTemplates');
    expect(pageSource).toContain("hasPerm(me.value, 'merchant:product-library:view')");
    expect(pageSource).toContain("hasPerm(me.value, 'merchant:product-library:edit')");
    expect(pageSource).toContain("item.ownerType === 'MERCHANT'");
    expect(pageSource).toContain('平台共享商品只读');
  });

  it('金额只走 shared-uni 单一转换函数，铺货说明幂等且不改数量', () => {
    expect(pageSource).toContain('yuanToCents');
    expect(pageSource).toContain('fmtMoney');
    expect(pageSource).not.toContain('/ 100');
    expect(pageSource).toContain('重复点击幂等');
    expect(pageSource).toContain('绝不改现有库存数量');
  });

  it('模板添加/移除/铺货与导出入口齐全', () => {
    expect(pageSource).toContain('distributionTemplateItems');
    expect(pageSource).toContain('distributionTemplateItem');
    expect(pageSource).toContain('distributionTemplateDistribute');
    expect(pageSource).toContain('productLibraryItemsExportUrl');
    expect(pageSource).toContain('distributionTemplatesExportUrl');
    expect(pageSource).toContain('currentMerchantId');
    expect(pageSource).toContain('onMerchantPick');
  });

  it('mp 真机无 URLSearchParams：用 toQuery；导出需专用导出码且不截断 50', () => {
    expect(pageSource).not.toContain('new URLSearchParams');
    expect(pageSource).toContain("from '@aicabinet/shared-uni/query'");
    expect(pageSource).toContain('toQuery(');
    expect(pageSource).toContain("hasPerm(me.value, 'merchant:product-library:export')");
    expect(pageSource).toContain('v-if="canExport"');
    expect(pageSource).toContain('function exportQuery()');
    expect(pageSource).toContain('return toQuery({});');
    expect(pageSource).toContain('function loadMore()');
    expect(pageSource).toContain('itemTotal');
    expect(pageSource).toContain('共 {{ itemTotal }} 条，已显示 {{ items.length }} 条');
  });

  it('切换商户同步清上下文（防串户）；编辑回填原归属/原状态不强制 ACTIVE', () => {
    expect(pageSource).toContain('switchMerchant(next)');
    expect(pageSource).toContain('items.value = [];');
    expect(pageSource).toContain('templates.value = [];');
    expect(pageSource).toContain('itemFormVisible.value = false;');
    expect(pageSource).toContain('!itemForm.id');
    expect(pageSource).toContain('!templateForm.id');
    expect(pageSource).not.toContain("status: row?.status || 'ACTIVE'");
    expect(pageSource).toContain('status: itemForm.status || null');
    expect(pageSource).toContain('ownerMerchantId: row?.ownerMerchantId || \'\'');
  });

  it('导航与权限包映射同批接线', () => {
    expect(navSource).toContain("key: 'product-library'");
    expect(navSource).toContain("perm: 'merchant:product-library:view'");
    expect(navSource).toContain("url: '/pages/product-library/product-library'");
    expect(endpointsSource).toContain('productLibraryList:');
    expect(endpointsSource).toContain('distributionTemplatesList:');
    expect(merchantPackForPerm('merchant:product-library:view')).toBe('biz');
    expect(merchantPackForPerm('merchant:product-library:edit')).toBe('biz');
  });
});
