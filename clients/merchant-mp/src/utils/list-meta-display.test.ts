import { describe, expect, it } from 'vitest';
import {
  adjustmentMeta,
  feeSettledLabel,
  splitFailureReasonLabel,
  splitSettleMeta,
  tallyTimeLabel
} from './list-meta-display';

const fmt = (iso?: string | null) => `T(${iso})`;

describe('list-meta-display', () => {
  it('理货时间：配货=完成、盘点=盘点，缺失不占行', () => {
    expect(tallyTimeLabel('restock', '2026-12-25T01:00:00Z', fmt)).toBe(
      '完成 T(2026-12-25T01:00:00Z)'
    );
    expect(tallyTimeLabel('stocktake', '2026-12-25T01:00:00Z', fmt)).toBe(
      '盘点 T(2026-12-25T01:00:00Z)'
    );
    expect(tallyTimeLabel('restock', null, fmt)).toBe('');
    expect(tallyTimeLabel('stocktake', '  ', fmt)).toBe('');
  });

  it('分账结算信息：批次+已结算优先于预计结算', () => {
    expect(
      splitSettleMeta(
        { settlementBatchNo: 'B1', settledAt: '2026-12-25T01:00:00Z', settleAfter: 'x' },
        fmt
      )
    ).toBe('批次 B1 · 已结算 T(2026-12-25T01:00:00Z)');
    expect(splitSettleMeta({ settleAfter: '2026-12-26T01:00:00Z' }, fmt)).toBe(
      '预计结算 T(2026-12-26T01:00:00Z)'
    );
    expect(splitSettleMeta({}, fmt)).toBe('');
  });

  it('费用结清时间与调整单元信息', () => {
    expect(feeSettledLabel({ settledAt: '2026-12-25T01:00:00Z' }, fmt)).toBe(
      '结清于 T(2026-12-25T01:00:00Z)'
    );
    expect(feeSettledLabel({}, fmt)).toBe('');
    expect(adjustmentMeta({ billNo: 'MB1', createdAt: 'a', reviewedAt: 'b' }, fmt)).toBe(
      '账单 MB1 · 发起 T(a) · 审批 T(b)'
    );
    expect(adjustmentMeta({ billNo: 'MB1' }, fmt)).toBe('账单 MB1');
    expect(adjustmentMeta({}, fmt)).toBe('');
  });

  it('分账失败原因映射：英文码不裸露，中文说明保留', () => {
    expect(splitFailureReasonLabel('NOT_ENOUGH_BALANCE')).toBe('商户账户余额不足');
    expect(splitFailureReasonLabel('NO_AUTH')).toContain('未授权');
    expect(splitFailureReasonLabel('SOME_UNKNOWN_CODE')).toBe(
      '分账失败，请核对微信收款账户后重试'
    );
    expect(splitFailureReasonLabel('接收方账户已注销，请联系运营')).toBe(
      '接收方账户已注销，请联系运营'
    );
    expect(splitFailureReasonLabel('')).toBe('');
    expect(splitFailureReasonLabel(null)).toBe('');
  });
});
