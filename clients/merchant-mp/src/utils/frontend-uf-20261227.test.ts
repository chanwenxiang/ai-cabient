import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** U-F4/F5/F11 回归钉（2026-12-27 前端审查批）。 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const pricing = read('../pages/pricing/pricing.vue');
const prepDetail = read('../pages/prep-order-detail/prep-order-detail.vue');
const disputes = read('../pages/disputes/disputes.vue');

describe('U-F merchant 前端批', () => {
  it('U-F4 销量失败/截断柜显未统计，不假 0', () => {
    expect(pricing).toContain('velocityLoadedDeviceIds');
    expect(pricing).toContain('近7天销量 未统计');
    expect(pricing).not.toContain('velocityLoaded.value = true');
  });

  it('U-F5 自动保存途中再编辑排队再存，不假报已保存', () => {
    expect(prepDetail).toContain('autoSaveEditGen');
    expect(prepDetail).toContain('autoSaveQueued = true');
    expect(prepDetail).toContain('void save(true);');
  });

  it('U-F11 争议详情慢响应有序号守卫', () => {
    expect(disputes).toContain('const seq = ++detailSeq;');
    expect(disputes).toContain('if (seq !== detailSeq) return;');
    expect(disputes).toContain('void hydrateEvidenceLocal(seq);');
  });
});
