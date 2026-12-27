import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 小程序 P1 回归钉（消费者端）：防连点双发 + 未知态不伪装确定状态。 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const marketing = read('./marketing/index.vue');
const report = read('./report/report.vue');
const recharge = read('./recharge/recharge.vue');
const verify = read('./verify/verify.vue');
const flags = read('../utils/feature-flags.ts');

describe('营销领券同步上锁', () => {
  it('按活动 id 上锁在 requireConsumerAuth await 之前（防跨券连点互冲锁）', () => {
    const lock = marketing.indexOf('tryAcquireClaimLock(claimingIds, c.id)');
    const auth = marketing.indexOf('await requireConsumerAuth');
    expect(lock).toBeGreaterThan(-1);
    expect(auth).toBeGreaterThan(lock);
    expect(marketing).toContain('if (!tryAcquireClaimLock(claimingIds, c.id)) return;');
  });
});

describe('故障报修成功后禁用', () => {
  it('成功置 submitted 且 finally 不解锁，按钮禁用', () => {
    expect(report).toContain('submitted.value = true;');
    expect(report).toContain('if (!submitted.value) submitting.value = false;');
    expect(report).toContain(':disabled="submitting || submitted"');
    expect(report).toContain('if (submitting.value || submitted.value) return;');
  });
});

describe('充值未知/失败态', () => {
  it('配置失败显未知+重试，未开通仅在 configLoaded 后', () => {
    expect(recharge).toContain('configLoadFailed');
    expect(recharge).toContain('暂无法确认是否开通在线充值');
    expect(recharge).toContain('hasLoadedConsumerFlags()');
    expect(flags).toContain('export function hasLoadedConsumerFlags');
    expect(flags).toContain('bypassFailureCache');
  });

  it('记录失败不清空伪装暂无记录', () => {
    expect(recharge).toContain('recordsLoadFailed');
    expect(recharge).toContain('充值记录加载失败');
    expect(recharge).not.toContain('records.value = [];');
    expect(recharge).toContain('refundLoadFailed');
  });
});

describe('免密页未知态', () => {
  it('account 未知显状态未知且签约禁用', () => {
    expect(verify).toContain("'状态未知'");
    expect(verify).toContain(':disabled="!account || signing"');
    expect(verify).toContain('accountLoadFailed');
  });
});
