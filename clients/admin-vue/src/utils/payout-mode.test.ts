import { describe, expect, it } from 'vitest';
import { payoutModeConfirmText, payoutModeKind, payoutModeLabel } from '@/utils/payout-mode';

/** 打款模式未知不得洗成真实出款/记账打款任一确定态。 */
describe('payoutMode', () => {
  it('only strict boolean mockEnabled gives a definite label', () => {
    expect(payoutModeKind({ mockEnabled: true })).toBe('mock');
    expect(payoutModeLabel({ mockEnabled: true })).toBe('记账打款');
    expect(payoutModeKind({ mockEnabled: false })).toBe('real');
    expect(payoutModeLabel({ mockEnabled: false })).toBe('真实出款');
  });

  it('missing field / load failure / not loaded yet is unknown, never real payout', () => {
    for (const mode of [null, undefined, {}, { unknown: true }, { note: 'x' }]) {
      expect(payoutModeKind(mode)).toBe('unknown');
      expect(payoutModeLabel(mode)).toBe('打款模式未知');
      expect(payoutModeConfirmText(mode)).toContain('打款模式未知');
    }
  });

  it('confirm text states mock vs real truthfully', () => {
    expect(payoutModeConfirmText({ mockEnabled: true })).toContain('不向渠道真实转账');
    expect(payoutModeConfirmText({ mockEnabled: false })).toContain('真实转账');
  });
});
