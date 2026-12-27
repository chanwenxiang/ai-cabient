import { describe, expect, it } from 'vitest';
import { canCaptureForBarCode, captureStateMatchesBarCode } from './jiangyi-capture-guard';

describe('jiangyi-capture 状态归属守卫', () => {
  it('查询 A 后手改 B：A 的待采集状态不放行 B', () => {
    expect(captureStateMatchesBarCode('690A', '690B')).toBe(false);
    expect(
      canCaptureForBarCode({ stateForBarCode: '690A', barCode: '690B', jiangyiState: 'NEED_PHONE' })
    ).toBe(false);
    expect(
      canCaptureForBarCode({ stateForBarCode: '690A', barCode: '690B', jiangyiState: 'REJECTED' })
    ).toBe(false);
  });

  it('当前条码已查且待采集/驳回才放行，空白差异不误杀', () => {
    expect(
      canCaptureForBarCode({
        stateForBarCode: ' 690A ',
        barCode: '690A',
        jiangyiState: 'NEED_PHONE'
      })
    ).toBe(true);
    expect(
      canCaptureForBarCode({ stateForBarCode: '690A', barCode: '690A', jiangyiState: 'REJECTED' })
    ).toBe(true);
  });

  it('未查状态或非待采集状态一律不放行', () => {
    for (const s of ['READY', 'REVIEWING', 'NEW', '', null, undefined]) {
      expect(
        canCaptureForBarCode({ stateForBarCode: '690A', barCode: '690A', jiangyiState: s })
      ).toBe(false);
    }
    expect(
      canCaptureForBarCode({ stateForBarCode: '', barCode: '690A', jiangyiState: 'NEED_PHONE' })
    ).toBe(false);
    expect(
      canCaptureForBarCode({ stateForBarCode: '690A', barCode: '', jiangyiState: 'NEED_PHONE' })
    ).toBe(false);
  });
});
