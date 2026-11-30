declare const uni: unknown;
declare const my: unknown;
declare const wx: unknown;

export type RuntimeApiName = 'uni' | 'my' | 'wx' | 'crypto' | 'location' | 'history';

export function getRuntimeApi(name: RuntimeApiName): unknown {
  if (typeof globalThis !== 'undefined') {
    const value = (globalThis as Record<string, unknown>)[name];
    if (value !== undefined) return value;
  }
  switch (name) {
    case 'uni':
      return typeof uni !== 'undefined' ? uni : undefined;
    case 'my':
      return typeof my !== 'undefined' ? my : undefined;
    case 'wx':
      return typeof wx !== 'undefined' ? wx : undefined;
    default:
      return undefined;
  }
}
