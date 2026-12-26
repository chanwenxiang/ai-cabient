import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** U-F8 回归钉：「全部」tab key 为空串，存储/深链须用 ALL 哨兵才可恢复。 */
const source = readFileSync(new URL('./coupons.vue', import.meta.url), 'utf8');
const recharge = readFileSync(new URL('../recharge/recharge.vue', import.meta.url), 'utf8');

describe('U-F8/U-F6 consumer 前端批', () => {
  it('全部 tab 以 ALL 哨兵存储并恢复', () => {
    expect(source).toContain("uni.setStorageSync('consumer_coupons_tab', key || 'ALL')");
    expect(source).toContain("if (saved === 'ALL') activeTab.value = '';");
    expect(source).not.toContain("getStorageSync('consumer_coupons_tab') !== ''");
  });

  it('U-F6 门槛未知不报已达、不给直接开门', () => {
    expect(recharge).toContain('const intentShortfallCents = ref<number | null>(null);');
    expect(recharge).toContain('v-else-if="intentShortfallCents === 0"');
    expect(recharge).toContain('v-if="intentShortfallCents === 0"');
    expect(recharge).not.toContain('v-if="intentShortfallCents <= 0"');
  });
});
