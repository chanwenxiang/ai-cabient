/**
 * 小程序「最近一次进入参数」读取（2026-12-15 审查 P3：热启动扫码）。
 *
 * 背景：首页 onLoad 以前只读 `uni.getLaunchOptionsSync()`，它只反映**冷启动**参数；
 * 小程序在后台被再次扫码唤醒（热启动）时，页面不会重新 onLoad，必须靠 onShow +
 * `getEnterOptionsSync()` 拿到本次进入的 query（微信 `wx.getEnterOptionsSync`，
 * 支付宝同名能力由 uni 透传）。低版本基础库无此 API 时仍退回 launch options。
 */
export type EntryOptionsLike = {
  query?: Record<string, unknown>;
  path?: string;
  scene?: number | string;
};

export type EntryOptionsApi = {
  getEnterOptionsSync?: () => EntryOptionsLike;
  getLaunchOptionsSync?: () => EntryOptionsLike;
};

/** 优先 getEnterOptionsSync（最近一次进入），异常/缺失时退回 getLaunchOptionsSync（冷启动）。 */
export function readEntryOptions(api: EntryOptionsApi | undefined): EntryOptionsLike {
  const getters = [api?.getEnterOptionsSync, api?.getLaunchOptionsSync];
  for (const getter of getters) {
    try {
      const opt = typeof getter === 'function' ? getter.call(api) : undefined;
      if (opt && typeof opt === 'object') return opt;
    } catch {
      /* 低版本基础库无此 API：继续尝试下一个 */
    }
  }
  return {};
}

/** 把进入参数归一成稳定签名，用于 onShow 判断是不是一次新的「扫码进入」。 */
export function entrySignature(opt: EntryOptionsLike | undefined): string {
  if (!opt || typeof opt !== 'object') return '';
  const query = opt.query && typeof opt.query === 'object' ? opt.query : {};
  const keys = Object.keys(query).sort();
  const queryText = keys.map((k) => `${k}=${String(query[k] ?? '')}`).join('&');
  return `${String(opt.path ?? '')}|${String(opt.scene ?? '')}|${queryText}`;
}
