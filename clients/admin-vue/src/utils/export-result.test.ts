import { describe, expect, it, vi, beforeEach } from 'vitest';

vi.mock('element-plus', () => ({
  ElMessage: { error: vi.fn(), success: vi.fn(), warning: vi.fn() }
}));

import { ElMessage } from 'element-plus';
import { notifyExportResult } from './export-result';

describe('notifyExportResult（高危18：导出截断不得报全量成功）', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('截断：warning 明示已达上限，不报 success', () => {
    notifyExportResult({ rows: 5000, truncated: true });
    expect(ElMessage.warning).toHaveBeenCalledTimes(1);
    expect(String(vi.mocked(ElMessage.warning).mock.calls[0]![0])).toContain('已达导出上限');
    expect(ElMessage.success).not.toHaveBeenCalled();
  });

  it('全量：success 报全部条数', () => {
    notifyExportResult({ rows: 123, truncated: false }, '已导出订单');
    expect(ElMessage.success).toHaveBeenCalledWith('已导出订单全部 123 条');
    expect(ElMessage.warning).not.toHaveBeenCalled();
  });

  it('行数未知：只报已导出，不编造条数', () => {
    notifyExportResult({ rows: null, truncated: false });
    expect(ElMessage.success).toHaveBeenCalledWith('已导出');
  });
});
