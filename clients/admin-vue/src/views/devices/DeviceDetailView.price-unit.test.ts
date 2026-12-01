import { describe, expect, it } from 'vitest';
import source from './DeviceDetailView.vue?raw';

describe('DeviceDetailView price input unit contract', () => {
  it('shows stored cents as yuan in the editable price field', () => {
    expect(source).toContain('centsToYuanNumber(pricingRowFor(card.skuId)?.overridePriceCents)');
    expect(source).toContain(':precision="2"');
    expect(source).toContain('placeholder="覆盖价（元）"');
    expect(source).toContain('<span class="sku-price-unit">元</span>');
  });

  it('converts yuan back to cents before saving', () => {
    expect(source).toContain('const cents = yuanToCents(v);');
    expect(source).toContain('await savePricingRow(row, cents);');
  });

  it('does not coerce null min/max price bounds to 0 yuan', () => {
    expect(source).toContain('pricingRowFor(card.skuId)?.minPriceCents == null');
    expect(source).toContain('pricingRowFor(card.skuId)?.maxPriceCents == null');
  });

  it('does not bind the editable field directly to stored cents', () => {
    expect(source).not.toContain(
      ':model-value="pricingRowFor(card.skuId)?.overridePriceCents ?? undefined"'
    );
  });
});
