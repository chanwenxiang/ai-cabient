import { getRuntimeApi } from './runtime-api';

/**
 * 前端异常可观测性：全局捕获 → 本地队列（上限/去重/采样）→ 批量上报。
 *
 * 🔴 后端接收端点【尚不存在】（2026-12-24 按文件名核查 services/：
 *    Telemetry / ErrorReport / ClientError / Frontend / Crash / sentry 均 0 命中）。
 *    因此默认不发网络请求：未配置 transport 时只入本地内存队列 + 原有 console 兜底，
 *    不臆造「已通」。后端落地后，各端设置环境变量 VITE_CLIENT_ERROR_REPORT_URL
 *    指向下述契约地址即可开启上报，前端无需改代码。
 *
 * 上报契约（待后端实现，trade-service 建议）：
 *   POST /api/client-errors        （小程序端为 {API_BASE_URL}/api/client-errors 全地址）
 *   Content-Type: application/json
 *   鉴权：无（异常可能发生在登录前；禁止带 token，见脱敏）。后端须做：
 *         IP/端 限流、body 大小上限（建议 64KB）、字段长度校验、落日志/表后告警聚合；
 *         返回 2xx 即视为接收（前端不解析响应体），4xx/5xx 前端有限重试后丢弃。
 *   Body: ClientErrorReportPayload（见下方类型，schemaVersion=1）
 *
 * 脱敏铁律：不带 token / Authorization / 手机号 / 邮箱 / URL query；
 * message 与 stack 入队前经 sanitizeErrorText scrub 并截断；route 只保留 path。
 * 失败不阻塞业务：capture/flush 永不抛错、永不 await 业务路径，transport 失败
 * 有限重试（默认整批最多 2 次尝试）后丢弃，队列满丢最旧。
 *
 * 本模块无 vue / @dcloudio/uni-app 依赖（同 app-guards 的注入原则），
 * consumer-mp / merchant-mp / admin-vue 共用同一实现。
 */

export type ClientErrorKind =
  'vue' | 'uni-onError' | 'unhandledrejection' | 'window-error' | 'manual';

export interface ClientErrorEvent {
  kind: ClientErrorKind;
  /** Error.name 或 'Error' */
  name: string;
  /** 已脱敏、已截断（≤500） */
  message: string;
  /** 已脱敏、已截断（≤4000），无堆栈时省略 */
  stack?: string;
  /** 仅 path（无 query/hash 参数），取不到时省略 */
  route?: string;
  /** Vue errorHandler 的 info 等附加上下文，已脱敏截断 */
  info?: string;
  /** 去重指纹：kind+name+message 首行+stack 首帧 的短哈希 */
  fingerprint: string;
  /** 去重窗口内同指纹累计次数（含首次） */
  count: number;
  /** 首次发生时间 ISO 字符串 */
  occurredAt: string;
}

export interface ClientErrorReportPayload {
  schemaVersion: 1;
  /** 端标识：'consumer-mp' | 'merchant-mp' | 'admin-vue' 等 */
  app: string;
  release?: string;
  sentAt: string;
  events: ClientErrorEvent[];
}

/** 返回 true=后端已接收；false/抛错=失败（有限重试后丢弃）。 */
export type ClientErrorTransport = (payload: ClientErrorReportPayload) => Promise<boolean>;

export interface ErrorReporterOptions {
  app: string;
  release?: string;
  /** 未配置 = 只入本地队列不发请求（后端端点未落地时的默认态） */
  transport?: ClientErrorTransport;
  /** 本地队列上限，默认 50；满时丢最旧 */
  maxQueue?: number;
  /** 单批上报条数，默认 10 */
  batchSize?: number;
  /** 同指纹去重窗口（ms），默认 60_000；窗口内只累计 count */
  dedupeWindowMs?: number;
  /** 采样率 0~1，默认 1（全量）；<1 时按 random 丢弃 */
  sampleRate?: number;
  /** 有 transport 时的定时 flush 间隔（ms），默认 15_000；0=不定时 */
  flushIntervalMs?: number;
  /** 整批最大尝试次数（含首次），默认 2 */
  maxAttempts?: number;
  /** 当前路由 path 提供者（各端注入），返回值仍会被脱敏 */
  getRoute?: () => string | undefined;
  now?: () => number;
  random?: () => number;
}

export interface ErrorReporter {
  /** 永不抛错。返回是否入队（去重/采样/队列策略可能返回 false）。 */
  capture(err: unknown, kind?: ClientErrorKind, info?: string): boolean;
  /** 永不抛错；无 transport 时为 no-op（队列保留，仍受上限约束）。 */
  flush(): Promise<void>;
  size(): number;
  /** 已丢弃计数（采样+队列溢出+重试耗尽），供调试/单测 */
  dropped(): number;
  dispose(): void;
}

const MESSAGE_MAX = 500;
const STACK_MAX = 4000;
const INFO_MAX = 200;

/**
 * 脱敏：token/Bearer/手机号/邮箱/长数字串/URL query 一律 scrub。
 * 宁可多 scrub，不可把凭证带进上报通道。
 */
export function sanitizeErrorText(input: string, maxLen: number): string {
  let s = String(input ?? '');
  s = s.replace(/\bBearer\s+[A-Za-z0-9._~+/=-]+/gi, 'Bearer [redacted]');
  s = s.replace(
    /\b(token|authorization|password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token)\b\s*[:=]\s*[^\s,;"']+/gi,
    '$1=[redacted]'
  );
  // JWT 形态（三段 base64url）
  s = s.replace(
    /\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b/g,
    '[redacted-jwt]'
  );
  // 中国大陆手机号
  s = s.replace(/\b1[3-9]\d{9}\b/g, '[redacted-phone]');
  s = s.replace(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g, '[redacted-email]');
  // URL query 串（可能带 code/token/手机号）
  s = s.replace(/(https?:\/\/[^\s"']+?)\?[^\s"']*/g, '$1?[redacted]');
  return s.length > maxLen ? `${s.slice(0, maxLen)}…[truncated]` : s;
}

/** route 只留 path：去 query 与 hash 参数。 */
export function sanitizeRoute(route: string | undefined): string | undefined {
  if (!route) return undefined;
  const path = String(route).split(/[?#]/)[0];
  return path ? sanitizeErrorText(path, 200) : undefined;
}

function fingerprintOf(kind: string, name: string, message: string, stack?: string): string {
  const firstFrame = stack
    ? (stack.split('\n').find((l) => l.includes('at ')) || '').replace(/:\d+:\d+\)?$/, '')
    : '';
  const raw = `${kind}|${name}|${message.split('\n')[0]}|${firstFrame.trim()}`;
  // djb2 短哈希，仅作去重键，不作安全用途
  let h = 5381;
  for (let i = 0; i < raw.length; i++) h = ((h << 5) + h + raw.charCodeAt(i)) >>> 0;
  return h.toString(36);
}

function normalizeError(err: unknown): { name: string; message: string; stack?: string } {
  if (err instanceof Error) {
    return { name: err.name || 'Error', message: err.message || String(err), stack: err.stack };
  }
  if (typeof err === 'string') return { name: 'Error', message: err };
  if (err && typeof err === 'object') {
    const o = err as Record<string, unknown>;
    const message =
      typeof o.message === 'string'
        ? o.message
        : typeof o.errMsg === 'string'
          ? o.errMsg
          : safeStringify(err);
    return {
      name: typeof o.name === 'string' && o.name ? o.name : 'Error',
      message,
      stack: typeof o.stack === 'string' ? o.stack : undefined
    };
  }
  return { name: 'Error', message: String(err) };
}

function safeStringify(v: unknown): string {
  try {
    return JSON.stringify(v) ?? String(v);
  } catch {
    return String(v);
  }
}

export function createErrorReporter(options: ErrorReporterOptions): ErrorReporter {
  const maxQueue = Math.max(1, options.maxQueue ?? 50);
  const batchSize = Math.max(1, options.batchSize ?? 10);
  const dedupeWindowMs = Math.max(0, options.dedupeWindowMs ?? 60_000);
  const sampleRate = Math.min(1, Math.max(0, options.sampleRate ?? 1));
  const maxAttempts = Math.max(1, options.maxAttempts ?? 2);
  const now = options.now ?? (() => Date.now());
  const random = options.random ?? (() => Math.random());

  const queue: ClientErrorEvent[] = [];
  const seenAt = new Map<string, { at: number; event: ClientErrorEvent }>();
  let droppedCount = 0;
  let flushing = false;
  let timer: ReturnType<typeof setInterval> | undefined;

  const flushIntervalMs = options.flushIntervalMs ?? 15_000;
  if (options.transport && flushIntervalMs > 0 && typeof setInterval === 'function') {
    timer = setInterval(() => {
      void reporter.flush();
    }, flushIntervalMs);
    // Node 单测/SSR 下不阻塞进程退出
    (timer as unknown as { unref?: () => void }).unref?.();
  }

  const reporter: ErrorReporter = {
    capture(err, kind = 'manual', info) {
      try {
        if (sampleRate < 1 && random() >= sampleRate) {
          droppedCount++;
          return false;
        }
        const norm = normalizeError(err);
        const message = sanitizeErrorText(norm.message, MESSAGE_MAX);
        const stack = norm.stack ? sanitizeErrorText(norm.stack, STACK_MAX) : undefined;
        const fingerprint = fingerprintOf(kind, norm.name, message, stack);
        const at = now();
        const seen = seenAt.get(fingerprint);
        if (seen && at - seen.at < dedupeWindowMs) {
          seen.event.count++;
          return false;
        }
        let route: string | undefined;
        try {
          route = sanitizeRoute(options.getRoute?.());
        } catch {
          route = undefined;
        }
        const event: ClientErrorEvent = {
          kind,
          name: sanitizeErrorText(norm.name, 100),
          message,
          ...(stack ? { stack } : {}),
          ...(route ? { route } : {}),
          ...(info ? { info: sanitizeErrorText(info, INFO_MAX) } : {}),
          fingerprint,
          count: 1,
          occurredAt: new Date(at).toISOString()
        };
        queue.push(event);
        seenAt.set(fingerprint, { at, event });
        while (queue.length > maxQueue) {
          queue.shift();
          droppedCount++;
        }
        // seenAt 防无界增长：与队列同量级修剪
        if (seenAt.size > maxQueue * 4) {
          for (const [k, v] of seenAt) {
            if (at - v.at >= dedupeWindowMs) seenAt.delete(k);
          }
        }
        return true;
      } catch {
        return false;
      }
    },

    async flush() {
      if (!options.transport || flushing || queue.length === 0) return;
      flushing = true;
      try {
        while (queue.length > 0) {
          const batch = queue.splice(0, batchSize);
          const payload: ClientErrorReportPayload = {
            schemaVersion: 1,
            app: options.app,
            ...(options.release ? { release: options.release } : {}),
            sentAt: new Date(now()).toISOString(),
            events: batch
          };
          let ok = false;
          for (let attempt = 0; attempt < maxAttempts && !ok; attempt++) {
            try {
              ok = await options.transport(payload);
            } catch {
              ok = false;
            }
          }
          if (!ok) {
            // 重试耗尽：整批丢弃，绝不无限堆积/阻塞业务
            droppedCount += batch.length;
            break;
          }
        }
      } catch {
        /* 永不抛错 */
      } finally {
        flushing = false;
      }
    },

    size() {
      return queue.length;
    },
    dropped() {
      return droppedCount;
    },
    dispose() {
      if (timer !== undefined) clearInterval(timer);
      timer = undefined;
    }
  };
  return reporter;
}

/** Vue app.config.errorHandler 形态（结构类型，避免 shared-uni 依赖 vue 类型细节）。 */
export function vueErrorHandler(
  reporter: ErrorReporter
): (err: unknown, instance: unknown, info: string) => void {
  return (err, _instance, info) => {
    reporter.capture(err, 'vue', info);
  };
}

interface BrowserErrorTarget {
  addEventListener?: (type: string, cb: (ev: unknown) => void) => void;
  removeEventListener?: (type: string, cb: (ev: unknown) => void) => void;
}

/**
 * 浏览器端（admin-vue / H5）全局捕获：window error + unhandledrejection。
 * 返回卸载函数；target 无 addEventListener（如小程序）时安全 no-op。
 */
export function installBrowserErrorHandlers(
  reporter: ErrorReporter,
  target: BrowserErrorTarget = globalThis as BrowserErrorTarget
): () => void {
  if (!target || typeof target.addEventListener !== 'function') return () => {};
  const onError = (ev: unknown) => {
    const e = ev as { error?: unknown; message?: string };
    reporter.capture(e?.error ?? e?.message ?? ev, 'window-error');
  };
  const onRejection = (ev: unknown) => {
    const e = ev as { reason?: unknown };
    reporter.capture(e?.reason ?? ev, 'unhandledrejection');
  };
  target.addEventListener('error', onError);
  target.addEventListener('unhandledrejection', onRejection);
  return () => {
    target.removeEventListener?.('error', onError);
    target.removeEventListener?.('unhandledrejection', onRejection);
  };
}

/**
 * 浏览器 fetch transport：不带凭证、不带 Authorization（脱敏铁律）。
 * url 为空返回 undefined（= 只入队不上报）。
 */
export function createFetchTransport(url: string | undefined): ClientErrorTransport | undefined {
  if (!url) return undefined;
  return async (payload) => {
    const fetchFn = (globalThis as { fetch?: unknown }).fetch;
    if (typeof fetchFn !== 'function') return false;
    const res = (await (fetchFn as (u: string, init: unknown) => Promise<{ ok?: boolean }>)(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
      credentials: 'omit',
      keepalive: true
    })) as { ok?: boolean };
    return res?.ok === true;
  };
}

interface UniRequestApi {
  request?: (opts: {
    url: string;
    method: string;
    header: Record<string, string>;
    data: unknown;
    timeout: number;
    success: (res: { statusCode?: number }) => void;
    fail: () => void;
  }) => void;
}

/**
 * 小程序 uni.request transport：不带 token header；url 须为全地址
 * （{API_BASE_URL}/api/client-errors）。url 为空返回 undefined。
 */
export function createUniRequestTransport(
  url: string | undefined,
  uniApi: UniRequestApi | null = getRuntimeApi('uni') as UniRequestApi | null
): ClientErrorTransport | undefined {
  if (!url) return undefined;
  return (payload) =>
    new Promise<boolean>((resolve) => {
      try {
        if (!uniApi || typeof uniApi.request !== 'function') {
          resolve(false);
          return;
        }
        uniApi.request({
          url,
          method: 'POST',
          header: { 'Content-Type': 'application/json' },
          data: payload,
          timeout: 5_000,
          success: (res) =>
            resolve(
              typeof res?.statusCode === 'number' && res.statusCode >= 200 && res.statusCode < 300
            ),
          fail: () => resolve(false)
        });
      } catch {
        resolve(false);
      }
    });
}
