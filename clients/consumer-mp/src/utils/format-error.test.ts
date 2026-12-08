import { describe, expect, it } from 'vitest';

import { formatError } from '@aicabinet/shared-uni/format';

/**
 * 2026-12-08 支付宝真测实锤（钉跨端契约）：
 * 服务端带精确金额/业务细节的中文驳回文案，必须原样透传，
 * 不得被 formatError 的 kind 固定文案覆盖成误导性提示。
 */
describe('formatError 服务端中文业务文案透传', () => {
  it('412 精确金额文案透传（不得覆盖成「默认预授权约 ¥20」）', () => {
    const err = Object.assign(new Error('可用余额不足，开门需预授权冻结 ¥0.10（可用 ¥3.00）'), {
      status: 412
    });
    const out = formatError(err);
    expect(out).toContain('¥0.10');
    expect(out).toContain('¥3.00');
    expect(out).not.toContain('约 ¥20');
  });

  it('409 欠款闸文案透传（不得误报为余额不足）', () => {
    const err = Object.assign(new Error('您有 1 笔待支付账单，请先补缴后再开门'), {
      status: 409
    });
    expect(formatError(err)).toBe('您有 1 笔待支付账单，请先补缴后再开门');
  });

  it('注销守卫 409 文案透传（注销场景同契约）', () => {
    const err = Object.assign(new Error('账户余额未清零（含冻结），请先消费或提现到 0 后再注销'), {
      status: 409
    });
    expect(formatError(err)).toContain('余额未清零');
  });

  it('英文/技术错误仍走 kind 固定文案兜底（透传策略不破坏既有兜底）', () => {
    const err = Object.assign(new Error('insufficient balance'), { status: 412 });
    expect(formatError(err)).toContain('可用余额不足，请先充值后再开门');
  });

  it('errMsg 通道（uni.request 原始错误）中文文案同样透传', () => {
    expect(formatError({ errMsg: '柜机正在使用或补货中，请稍后再试' })).toBe(
      '柜机正在使用或补货中，请稍后再试'
    );
  });
});
