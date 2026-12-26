import { describe, expect, it } from 'vitest';
import { errorMessage, isSessionAuthError, isUserDismiss } from '@/utils/error-message';

describe('errorMessage', () => {
  it('含中文的业务文案原样展示', () => {
    expect(errorMessage(new Error('库存不足，无法出库'))).toBe('库存不足，无法出库');
    expect(errorMessage('请先登录')).toBe('请先登录');
    expect(errorMessage({ message: '权限不足' })).toBe('权限不足');
  });

  it('纯英文技术文案不直达运营，回落中文 fallback', () => {
    expect(errorMessage(new TypeError("Cannot read properties of undefined (reading 'id')"))).toBe(
      '操作失败，请重试或联系管理员'
    );
    expect(errorMessage(new Error('INVALID_TOKEN'), '登录已失效')).toBe('登录已失效');
    expect(errorMessage(undefined, '删除失败')).toBe('删除失败');
  });

  it('剥掉业务文案后面的堆栈帧', () => {
    expect(errorMessage(new Error('保存失败\n    at save (app.ts:1:1)'))).toBe('保存失败');
  });
});

describe('isSessionAuthError / isUserDismiss', () => {
  it('英文错误码仍可判会话失效（分类走原始文案，不受展示净化影响）', () => {
    expect(isSessionAuthError(new Error('INVALID_TOKEN'))).toBe(true);
    expect(isSessionAuthError(new Error('登录已失效'))).toBe(true);
    expect(isSessionAuthError(new Error('库存不足'))).toBe(false);
  });

  it('MessageBox 取消/关闭不提示', () => {
    expect(isUserDismiss('cancel')).toBe(true);
    expect(isUserDismiss('close')).toBe(true);
    expect(isUserDismiss(new Error('cancel'))).toBe(false);
  });
});
