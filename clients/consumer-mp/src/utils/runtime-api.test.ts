import { execFileSync } from 'node:child_process';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getRuntimeApi } from '@aicabinet/shared-uni/runtime-api';

const runtimeApiUrl = new URL('../../../../packages/shared-uni/src/runtime-api.ts', import.meta.url)
  .href;

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('getRuntimeApi', () => {
  it('reads APIs from globalThis when available', () => {
    const api = { getAuthCode: vi.fn() };
    vi.stubGlobal('my', api);
    expect(getRuntimeApi('my')).toBe(api);
  });

  it('falls back to the Alipay global when globalThis is unavailable', () => {
    const output = execFileSync(
      process.execPath,
      [
        '--experimental-strip-types',
        '--input-type=module',
        '-e',
        `import { getRuntimeApi } from ${JSON.stringify(runtimeApiUrl)};
const api = { marker: 'alipay' };
globalThis.my = api;
Object.defineProperty(globalThis, 'globalThis', { configurable: true, value: undefined });
process.stdout.write(getRuntimeApi('my') === api ? 'ok' : 'bad');`
      ],
      { encoding: 'utf8' }
    );
    expect(output).toBe('ok');
  });
});
