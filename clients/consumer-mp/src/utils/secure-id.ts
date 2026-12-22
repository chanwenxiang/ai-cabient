import { getRuntimeApi } from '@aicabinet/shared-uni/runtime-api';

/**
 * CSPRNG 短随机串：幂等键 / 客户端请求号（非密钥派生）。
 *
 * 熵源优先级（2026-12-10 P3 补齐小程序端平台 CSPRNG）：
 * 1. Web Crypto（`crypto.getRandomValues`）——H5 / 部分运行时；
 * 2. **平台 CSPRNG 池**——微信 `wx.getRandomValues`、支付宝 `my.getSecureRandom`
 *    （两端都没有 `crypto` 全局，旧实现直接落到时间戳兜底，幂等键可预测且同毫秒可撞）；
 *    两者的 API 都是**异步回调**，而本函数被同步上下文（幂等键拼接）大量调用，
 *    故在模块加载时预取一段随机池，同步取用、不足时异步补池；
 * 3. 时间戳 + 计数兜底——仅在池尚未就绪（冷启动头几毫秒）时命中。
 */
const POOL_BYTES = 64;
/** 池余量低于该值即提前异步补池，避免取空。 */
const POOL_REFILL_THRESHOLD = 16;

// 🔴 显式标注：TS 5.9 下 `new Uint8Array(0)` 推断为 `Uint8Array<ArrayBuffer>`，
// 而平台熵（`bytes.slice()`）是 `Uint8Array<ArrayBufferLike>` ⇒ 不标注会 TS2322。
let pool: Uint8Array = new Uint8Array(0);
let poolOffset = 0;
let refillInFlight = false;
let fallbackSeq = 0;
let weakRandomWarned = false;

type WxRandomApi = {
  getRandomValues?: (options: {
    length: number;
    success?: (res: { randomValues?: ArrayBuffer }) => void;
    fail?: () => void;
  }) => void;
};

type AlipayRandomApi = {
  getSecureRandom?: (options: {
    length: number;
    success?: (res: { data?: number[] | ArrayBuffer }) => void;
    fail?: () => void;
  }) => void;
};

function toBytes(raw: unknown, length: number): Uint8Array | null {
  if (!raw) return null;
  const bytes =
    raw instanceof ArrayBuffer
      ? new Uint8Array(raw)
      : Array.isArray(raw)
        ? Uint8Array.from(raw as number[])
        : null;
  if (!bytes || !bytes.length) return null;
  // 平台返回长度可能与请求不一致：按请求长度截取/不补齐（截断即可，熵不减少）
  return bytes.length >= length ? bytes.slice(0, length) : bytes;
}

/** 向平台要一段密码学随机数；两端都没有该能力时 resolve(null)。 */
function platformRandom(length: number): Promise<Uint8Array | null> {
  return new Promise((resolve) => {
    const wxApi = getRuntimeApi('wx') as WxRandomApi | undefined;
    if (typeof wxApi?.getRandomValues === 'function') {
      try {
        wxApi.getRandomValues({
          length,
          success: (res) => resolve(toBytes(res?.randomValues, length)),
          fail: () => resolve(null)
        });
      } catch {
        resolve(null);
      }
      return;
    }
    const myApi = getRuntimeApi('my') as AlipayRandomApi | undefined;
    if (typeof myApi?.getSecureRandom === 'function') {
      try {
        myApi.getSecureRandom({
          length,
          success: (res) => resolve(toBytes(res?.data, length)),
          fail: () => resolve(null)
        });
      } catch {
        resolve(null);
      }
      return;
    }
    resolve(null);
  });
}

async function refillPool(): Promise<void> {
  if (refillInFlight) return;
  refillInFlight = true;
  try {
    const bytes = await platformRandom(POOL_BYTES);
    if (bytes && bytes.length) {
      pool = bytes;
      poolOffset = 0;
    }
  } finally {
    refillInFlight = false;
  }
}

/** 从池里同步取 n 字节；池不够时触发异步补池并返回 null（调用方走时间戳兜底）。 */
function takeFromPool(n: number): Uint8Array | null {
  if (pool.length - poolOffset < n) {
    void refillPool();
    return null;
  }
  const out = pool.slice(poolOffset, poolOffset + n);
  poolOffset += n;
  if (pool.length - poolOffset < POOL_REFILL_THRESHOLD) void refillPool();
  return out;
}

// 模块加载即预取一次：冷启动头几毫秒之后就能拿到平台 CSPRNG 的熵。
void refillPool();

function toHex(bytes: Uint8Array): string {
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function secureRandomToken(byteLen = 8): string {
  const buf = new Uint8Array(byteLen);
  const cryptoObj = getRuntimeApi('crypto') as Crypto | undefined;
  if (cryptoObj && typeof cryptoObj.getRandomValues === 'function') {
    cryptoObj.getRandomValues(buf);
    return toHex(buf);
  }
  const pooled = takeFromPool(byteLen);
  if (pooled) return toHex(pooled);
  // 兜底：池未就绪（平台 API 缺失 / 冷启动首拍）。原实现仅 Date.now + 自增序号 ⇒
  // 同毫秒内可预测（2026-12-11 审阅 P3：幂等键可被猜到）。这里再混入 Math.random；
  // 只求「不可跨请求预测 + 不碰撞」，**不宣称密码学强度**（平台 CSPRNG 不可用时做不到），
  // 池就绪后下一次调用即恢复 getRandomValues。
  // F-10：平台 CSPRNG 不可用时显式 WARN 一次，把隐患从「无人知晓」变成「有据可查」。
  if (!weakRandomWarned) {
    weakRandomWarned = true;
    console.warn('[secure-id] 平台 CSPRNG 不可用，幂等键暂退化为弱随机兜底');
  }
  fallbackSeq = (fallbackSeq + 1) >>> 0;
  const t = Date.now();
  for (let i = 0; i < byteLen; i++) {
    const rnd = Math.floor(Math.random() * 256);
    buf[i] = (t + fallbackSeq * (i + 1) * 31 + rnd) & 0xff;
  }
  return toHex(buf);
}
