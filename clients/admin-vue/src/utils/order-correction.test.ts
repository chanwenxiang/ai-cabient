import { describe, expect, it } from 'vitest';
import {
  correctionSignature,
  correctionStateLabel,
  correctionStateTagType,
  correctionTypeLabel,
  parseExtraRefundCents,
  resolveClientRequestNo,
  validateCorrectionReason
} from './order-correction';

describe('纠错类型与状态展示', () => {
  it('映射中文文案与标签色', () => {
    expect(correctionTypeLabel('EXTRA_REFUND')).toBe('额外退款');
    expect(correctionTypeLabel('UNPAID_REMIND')).toBe('未付催缴');
    expect(correctionStateLabel('SUCCEEDED')).toBe('已成功');
    expect(correctionStateTagType('SUCCEEDED')).toBe('success');
    expect(correctionStateTagType('FAILED')).toBe('danger');
    expect(correctionStateTagType('UNKNOWN')).toBe('info');
  });
});

describe('validateCorrectionReason', () => {
  it('要求 4-200 字', () => {
    expect(validateCorrectionReason('少退')).toContain('4 字');
    expect(validateCorrectionReason('价格设置错误补差')).toBe('');
    expect(validateCorrectionReason('x'.repeat(201))).toContain('200');
  });
});

describe('parseExtraRefundCents 严格整数分', () => {
  it('合法金额转整数分且精度正确', () => {
    expect(parseExtraRefundCents('12.30').cents).toBe(1230);
    expect(parseExtraRefundCents('0.01').cents).toBe(1);
    expect(parseExtraRefundCents('5').cents).toBe(500);
  });
  it('拒绝 0、负数、三位小数与科学计数法（不静默四舍五入）', () => {
    expect(parseExtraRefundCents('0').error).not.toBe('');
    expect(parseExtraRefundCents('-1.00').cents).toBeNull();
    expect(parseExtraRefundCents('1.005').cents).toBeNull();
    expect(parseExtraRefundCents('1e3').cents).toBeNull();
    expect(parseExtraRefundCents('').cents).toBeNull();
  });
});

describe('resolveClientRequestNo 幂等键复用', () => {
  it('同指纹失败重试复用原键，参数变更换键，成功后（清缓存）也换键', () => {
    let seq = 0;
    const gen = () => `KEY_${++seq}_ABCDEF`;
    const sig = correctionSignature('refund', 'ORD-1', 1000, '价格错误', 30);
    const first = resolveClientRequestNo(null, sig, gen);
    // 未成功（网络超时/在途拒绝）重试同参：复用原 clientRequestNo
    const retry = resolveClientRequestNo({ signature: sig, clientRequestNo: first }, sig, gen);
    expect(retry).toBe(first);
    // 改了金额：新键
    const changedSig = correctionSignature('refund', 'ORD-1', 2000, '价格错误', 30);
    const changed = resolveClientRequestNo(
      { signature: sig, clientRequestNo: first },
      changedSig,
      gen
    );
    expect(changed).not.toBe(first);
    // 上次成功清缓存后，主动再发起一笔同额退款：新键
    const nextAfterSuccess = resolveClientRequestNo(null, sig, gen);
    expect(nextAfterSuccess).not.toBe(first);
  });
});
