/**
 * 消费端登录会话规划（debt-tracker C12d；承接 C3 expires）。
 * 纯函数：禁止依赖 uni / request；落盘仍由 consumer-api.applyTokenSession 执行。
 */

export type LoginResponseSlice = {
  token?: string | null;
  userId?: string | null;
  expiresInSeconds?: number | null;
  cookieEnabled?: boolean | null;
  serverBootEpoch?: number | null;
};

export type TokenSessionApplyPlan =
  | {
      mode: 'cookie';
      userId?: string;
      expiresAtMs: number;
      serverBootEpoch?: number;
    }
  | {
      mode: 'bearer';
      token: string;
      userId?: string;
      expiresAtMs: number;
      serverBootEpoch?: number;
    };

/** 校验登录响应过期字段；非法则抛错（文案与历史 applyTokenSession 一致）。 */
export function assertLoginExpires(data: LoginResponseSlice): number {
  if (
    data.expiresInSeconds == null ||
    !Number.isFinite(Number(data.expiresInSeconds)) ||
    Number(data.expiresInSeconds) <= 0
  ) {
    throw new Error('登录响应缺少有效过期时间');
  }
  return Number(data.expiresInSeconds);
}

/**
 * 规划落盘：H5 + cookieEnabled（或已在 Cookie 会话）→ cookie 模式；否则必须有 token。
 */
export function planTokenSessionApply(
  data: LoginResponseSlice,
  opts: { isH5: boolean; alreadyCookieAuth: boolean; nowMs?: number }
): TokenSessionApplyPlan {
  const expiresInSeconds = assertLoginExpires(data);
  const nowMs = opts.nowMs ?? Date.now();
  const expiresAtMs = nowMs + expiresInSeconds * 1000;
  const userId = data.userId ? String(data.userId) : undefined;
  // 2026-12-10 §17 观察：非数字串会让 Number() 得 NaN，而 `!= null` 对 NaN 判真 ⇒
  // consumer-api 会把 NaN 写进 `consumer_server_boot`，哨兵失效后「服务重启清会话」保护被绕过。
  // 非有限值一律按「没给」处理（不落盘，saved 保持旧值）。
  const bootEpoch = Number(data.serverBootEpoch);
  const serverBootEpoch =
    data.serverBootEpoch != null && Number.isFinite(bootEpoch) ? bootEpoch : undefined;
  const preferCookie = opts.isH5 && (Boolean(data.cookieEnabled) || opts.alreadyCookieAuth);
  if (preferCookie) {
    return { mode: 'cookie', userId, expiresAtMs, serverBootEpoch };
  }
  if (!data.token) {
    throw new Error('登录响应缺少 token');
  }
  return {
    mode: 'bearer',
    token: String(data.token),
    userId,
    expiresAtMs,
    serverBootEpoch
  };
}

export function passwordLoginBody(
  phone: string,
  password: string,
  captcha?: { captchaId: string; captchaCode: string }
) {
  return { phoneNumber: phone, password, ...(captcha ?? {}) };
}

export function smsLoginBody(phone: string, code: string) {
  return { phoneNumber: phone, code };
}

export function wxLoginBody(code: string, phoneNumber?: string, phoneCode?: string) {
  return {
    code,
    phoneNumber: phoneNumber || undefined,
    // 微信手机号快捷授权码（button open-type=getPhoneNumber 回传）：服务端经
    // getuserphonenumber 换取手机号，不信任客户端明文（C13）；企业主体小程序可用
    phoneCode: phoneCode || undefined
  };
}

export function alipayLoginBody(authCode: string) {
  return { authCode };
}

export function wxH5LoginBody(code: string) {
  return { code };
}
