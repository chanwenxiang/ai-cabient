import { describe, expect, it } from 'vitest';
import source from './DeviceDetailView.vue?raw';
import pricingCardSource from '../../components/device/DevicePricingCard.vue?raw';

/**
 * 覆盖价输入契约：字符串草稿端到端，不经浮点元值。
 * 数值型 model（centsToYuanNumber + el-input-number）曾把 1 分回填成
 * 0.009999999776482582（float32 的 0.01）露在在售商品覆盖价输入框里；
 * 回填必须走 centsToYuanInput 整数拆分（1 分恒为 "0.01"），写回走 yuanToCents。
 */
describe('DeviceDetailView price input unit contract', () => {
  it('shows stored cents as yuan text in the editable price field', () => {
    expect(source).toContain(
      'centsToYuanInput(pricingRowFor(card.skuId)?.overridePriceCents)'
    );
    expect(source).toContain('placeholder="覆盖价（元）"');
    expect(source).toContain('<span class="sku-price-unit">元</span>');
    expect(source).toContain('cardPriceDraft[card.skuId]');
  });

  it('converts yuan text back to cents before saving, bounds checked in cents', () => {
    expect(source).toContain('const cents = text === \'\' ? null : yuanToCents(text);');
    expect(source).toContain('cents < row.minPriceCents');
    expect(source).toContain('cents > row.maxPriceCents');
    expect(source).toContain('await savePricingRow(row, cents);');
  });

  it('does not bind the editable field to a float yuan number or stored cents', () => {
    expect(source).not.toContain('centsToYuanNumber(pricingRowFor(card.skuId)');
    expect(source).not.toContain(
      ':model-value="pricingRowFor(card.skuId)?.overridePriceCents ?? undefined"'
    );
  });

  it('single-cabinet pricing card uses the same string-draft contract', () => {
    expect(pricingCardSource).toContain('centsToYuanInput(row.overridePriceCents)');
    expect(pricingCardSource).toContain('priceDraft[row.skuId]');
    expect(pricingCardSource).not.toContain('centsToYuanNumber');
    expect(pricingCardSource).toContain('cents < row.minPriceCents');
    expect(pricingCardSource).toContain('await savePrice(row, cents);');
  });
});
