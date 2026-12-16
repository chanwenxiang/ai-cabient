import { describe, expect, it } from 'vitest';
import { entrySignature, readEntryOptions } from './entry-options';

describe('entry-options 热启动入口参数', () => {
  it('优先 getEnterOptionsSync（后台再扫码拿新 query）', () => {
    const opt = readEntryOptions({
      getEnterOptionsSync: () => ({ path: 'pages/index/index', query: { deviceId: 'D2' } }),
      getLaunchOptionsSync: () => ({ path: 'pages/index/index', query: { deviceId: 'D1' } })
    });
    expect(opt.query?.deviceId).toBe('D2');
  });

  it('getEnterOptionsSync 抛错/缺失时退回 getLaunchOptionsSync', () => {
    const thrown = readEntryOptions({
      getEnterOptionsSync: () => {
        throw new Error('unsupported');
      },
      getLaunchOptionsSync: () => ({ query: { deviceId: 'D1' } })
    });
    expect(thrown.query?.deviceId).toBe('D1');

    const absent = readEntryOptions({
      getLaunchOptionsSync: () => ({ query: { deviceId: 'D0' } })
    });
    expect(absent.query?.deviceId).toBe('D0');
  });

  it('两者都不可用时返回空对象，不抛错', () => {
    expect(readEntryOptions(undefined)).toEqual({});
    expect(readEntryOptions({})).toEqual({});
  });

  it('签名对 query 键序稳定，新扫码 query/path/scene 变化会变化', () => {
    const a = entrySignature({ path: 'pages/index/index', scene: 1011, query: { b: '2', a: '1' } });
    const b = entrySignature({ path: 'pages/index/index', scene: 1011, query: { a: '1', b: '2' } });
    const c = entrySignature({ path: 'pages/index/index', scene: 1011, query: { a: '1', b: '3' } });
    expect(a).toBe(b);
    expect(a).not.toBe(c);
    expect(entrySignature(undefined)).toBe('');
  });
});
