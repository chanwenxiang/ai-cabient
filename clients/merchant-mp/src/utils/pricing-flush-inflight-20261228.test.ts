import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 定价 flush 在途保存回归钉：失焦保存未落定时切柜，不得误报草稿未保存。 */
const pricing = readFileSync(new URL('../pages/pricing/pricing.vue', import.meta.url), 'utf8');

describe('定价草稿 flush 与在途保存', () => {
  it('同行保存共享在途结果，flush 等待落定而非把 savingKeys 命中计失败', () => {
    expect(pricing).toContain('const savingPriceTasks = new Map<string, Promise<boolean>>();');
    expect(pricing).toContain('if (inFlight) return inFlight;');
    expect(pricing).toContain('await savePrice(current, true)');
  });

  it('等待期间改出的新草稿不被回填冲掉，flush 复查续存且有防死循环上限', () => {
    expect(pricing).toContain("if ((draft.value[key] || '').trim() === raw)");
    expect(pricing).toContain('attempt >= 3');
  });
});
