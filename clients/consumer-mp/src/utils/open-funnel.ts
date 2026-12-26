/**
 * 消费者主漏斗（开门 / 欠款补缴 / 充值回流）纯判据。
 *
 * 金额一律整数分（Cents）。抽成纯函数是因为 vitest 跑在 node 环境，
 * 判据散在 .vue 里落不了单测，而这里恰是静默缺陷高发区：
 * - 409 待支付拦截误判 ⇒ 错误卡给错动作（重试开门必然再 409，死胡同）；
 * - 差额充值默认金额算错 ⇒ 充完仍不够门槛，用户被迫二次充值。
 */

/** 服务端 409 待支付拦截文案锚（与 format.ts 注释中「您有 1 笔待支付账单…」同源）。 */
const PENDING_PAYMENT_RE = /待支付|未支付|待补缴|欠款|pending[^a-z]*payment|unpaid/i;

/**
 * 是否为「有待支付账单，禁止开门」的 409 拦截。
 * 必须同时命中状态与文案：同为 409 的还有会话已结束回放、柜机占用等，
 * 只看状态会把它们误导去付款；只看文案会把普通订单状态提示误判为开门拦截。
 * 传输层偶发不带 status 时，强文案（待支付账单/欠款）仍可判。
 */
export function isPendingPaymentBlock(err: unknown): boolean {
  if (!err) return false;
  const e = err as { status?: number; message?: string; errMsg?: string };
  const msg = typeof err === 'string' ? err : String(e.message || e.errMsg || '');
  if (!PENDING_PAYMENT_RE.test(msg)) return false;
  if (e.status === 409) return true;
  return e.status == null && /待支付账单|待支付订单|未支付账单|欠款/.test(msg);
}

/** 可补缴订单 id（PENDING / UNPAID，与订单列表/详情同判据；PROCESSING 不可补缴）。 */
export function payableOrderIds(
  orders: ReadonlyArray<{ orderId?: string | null; status?: string | null }> | null | undefined
): string[] {
  const ids: string[] = [];
  for (const o of orders || []) {
    const id = String(o?.orderId || '').trim();
    const status = String(o?.status || '').toUpperCase();
    if (id && (status === 'PENDING' || status === 'UNPAID') && !ids.includes(id)) ids.push(id);
  }
  return ids;
}

/**
 * 差额（分）= 门槛 − 可用余额，下限 0；绝不产出负数/小数分。
 * U-F6：门槛未知/非法或可用余额未知 ⇒ null（未知），不得按 0 处理——
 * 0 会被充值页误读为「已达门槛」并给出直接开门。
 */
export function rechargeShortfallCents(
  thresholdCents: number | null | undefined,
  availableCents: number | null | undefined
): number | null {
  const threshold = Number(thresholdCents);
  const available = Number(availableCents);
  if (!Number.isSafeInteger(threshold) || threshold <= 0) return null;
  if (availableCents == null || !Number.isFinite(available)) return null;
  return Math.max(0, threshold - Math.floor(available));
}

export interface DefaultRechargeAmount {
  amountCents: number;
  /** true = 命中可选档位；false = 自定义金额（差额超过最大档位时向上取整到元） */
  isPreset: boolean;
  shortfallCents: number;
}

/**
 * 充值页默认金额：
 * - 无回流意图 / 差额为 0 ⇒ 现有默认规则（fallbackCents，当前 ¥20），不改变普通充值体验；
 * - 有差额 ⇒ 向上取整到最小的「够用」可选档位（充完即达门槛，不多充一档）；
 * - 差额超过最大档位 ⇒ 自定义金额 = 差额向上取整到元（整数分），受单次上限钳制。
 */
export function defaultRechargeAmountCents(opts: {
  shortfallCents: number;
  presetCents: readonly number[];
  fallbackCents: number;
  maxCents?: number;
}): DefaultRechargeAmount {
  const shortfall = Math.max(0, Math.floor(Number(opts.shortfallCents) || 0));
  const presets = [...opts.presetCents]
    .filter((v) => Number.isSafeInteger(v) && v > 0)
    .sort((a, b) => a - b);
  if (shortfall <= 0) {
    return {
      amountCents: opts.fallbackCents,
      isPreset: presets.includes(opts.fallbackCents),
      shortfallCents: 0
    };
  }
  const preset = presets.find((v) => v >= shortfall);
  if (preset) return { amountCents: preset, isPreset: true, shortfallCents: shortfall };
  let amount = Math.ceil(shortfall / 100) * 100;
  const max = Number(opts.maxCents);
  if (Number.isSafeInteger(max) && max > 0) amount = Math.min(amount, max);
  return { amountCents: amount, isPreset: false, shortfallCents: shortfall };
}

export interface RechargeIntent {
  deviceId: string;
  /** 当前柜预授权门槛（分）；未知时为 null，充值页再查柜状态补齐 */
  thresholdCents: number | null;
  entryChannel: string | null;
}

/** 去充值时带回流意图：柜号 + 当前柜门槛 + 渠道，充值成功自动续开原柜不重扫。 */
export function buildRechargeUrl(intent: Partial<RechargeIntent>): string {
  const q: string[] = [];
  const deviceId = String(intent.deviceId || '')
    .trim()
    .toUpperCase();
  if (deviceId) q.push(`reopenDeviceId=${encodeURIComponent(deviceId)}`);
  const threshold = Number(intent.thresholdCents);
  if (Number.isSafeInteger(threshold) && threshold > 0) q.push(`preauthCents=${threshold}`);
  const channel = String(intent.entryChannel || '')
    .trim()
    .toUpperCase();
  if (channel === 'WECHAT' || channel === 'ALIPAY') q.push(`entryChannel=${channel}`);
  return q.length ? `/pages/recharge/recharge?${q.join('&')}` : '/pages/recharge/recharge';
}

/** 解析充值页回流意图；柜号形态与开门白名单同口径（EG+12 位 / 纯数字 legacy），非法即丢弃。 */
export function parseRechargeIntent(
  options: Record<string, string | undefined> | null | undefined
): RechargeIntent | null {
  const deviceId = String(options?.reopenDeviceId || '')
    .trim()
    .toUpperCase();
  if (!/^(?:EG[0-9]{12}|[0-9]{6,12})$/.test(deviceId)) return null;
  const threshold = Number(options?.preauthCents);
  const channel = String(options?.entryChannel || '')
    .trim()
    .toUpperCase();
  return {
    deviceId,
    thresholdCents: Number.isSafeInteger(threshold) && threshold > 0 ? threshold : null,
    entryChannel: channel === 'WECHAT' || channel === 'ALIPAY' ? channel : null
  };
}
