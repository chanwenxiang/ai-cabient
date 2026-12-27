import { beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * 风控全量导出截断明示：downloadAuthFile 须回传 ExportGuardAspect 的
 * X-Export-Rows / X-Export-Truncated，此前整头丢弃、UI 只报「已导出」，
 * 达 5000 上限被截断也无从知晓。
 */
describe('parseExportHeaders · 导出元信息头', () => {
  beforeEach(() => {
    vi.resetModules();
    (globalThis as Record<string, unknown>).location = {
      origin: 'http://localhost',
      pathname: '/admin/risk',
      assign: vi.fn()
    };
  });

  function headers(map: Record<string, string>) {
    return { get: (name: string) => map[name] ?? null };
  }

  it('正常行数与未截断', async () => {
    const { parseExportHeaders } = await import('./client');
    expect(
      parseExportHeaders(headers({ 'X-Export-Rows': '123', 'X-Export-Truncated': 'false' }))
    ).toEqual({ rows: 123, truncated: false });
  });

  it('截断时 truncated=true', async () => {
    const { parseExportHeaders } = await import('./client');
    expect(
      parseExportHeaders(headers({ 'X-Export-Rows': '5000', 'X-Export-Truncated': 'true' }))
    ).toEqual({ rows: 5000, truncated: true });
  });

  it('缺头/坏值不假报行数', async () => {
    const { parseExportHeaders } = await import('./client');
    expect(parseExportHeaders(headers({}))).toEqual({ rows: null, truncated: false });
    expect(parseExportHeaders(headers({ 'X-Export-Rows': 'abc' }))).toEqual({
      rows: null,
      truncated: false
    });
    expect(parseExportHeaders(headers({ 'X-Export-Rows': '-1' }))).toEqual({
      rows: null,
      truncated: false
    });
  });
});
