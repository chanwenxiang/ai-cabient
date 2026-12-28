import { ref } from 'vue';
import { merchantApi } from './merchant-api';

/**
 * 商户端「扩展功能」开关的进程内缓存（对称于 C 端的 `feature-flags.ts`）。
 *
 * 来源：后端公开配置接口（`MerchantEndpoints.publicMerchantConfig`，`SystemConfigService#merchantPublicConfig`）。
 *
 * 🔴 fail-closed：配置没取到（网络失败 / 字段缺失 / 值不是 true|1）时一律按「关」处理
 * ⇒ 图表不显示，页面与接入前完全一致。绝不因为「拿不到配置」而把新功能放出来。
 */
const cache = ref<Record<string, string> | null>(null);
let inflight: Promise<Record<string, string>> | null = null;
/**
 * 2026-10-24 缺陷类门禁 N（负缓存钉死）：原先失败也 `cache = {}` 永久钉死 ⇒ 首次拉取
 * 赶上网络抖动，整个进程生命周期的开关全关、再无重试（C 端 feature-flags 10-23 同型
 * 已修，商户端漏修）。现失败只记负缓存时间戳：TTL 窗口内直接回空表（fail-closed 不变、
 * 不刷接口），窗口过后允许重试。
 */
const FAILURE_RETRY_MS = 30_000;
let lastFailureAt = 0;
/**
 * 正缓存 TTL（对称 C 端 feature-flags 的 5 分钟）：此前成功后进程内永不失效，
 * 运营改了客服电话/订阅模板/提现参数（分）后，工作台与「我的」下拉多少次都是旧值，
 * 只能杀进程。过期后下一次读取重拉；重拉失败回旧值（见 loadMerchantFlags）。
 */
const CACHE_TTL_MS = 5 * 60_000;
let fetchedAt = 0;

function enabled(raw: unknown): boolean {
  // 严格白名单值：与钉住契约一致（"TRUE"/任意串属异常配置，按关处理而非静默放开开关）
  return raw === true || raw === 'true' || raw === '1';
}

/**
 * 拉取并缓存公开配置。TTL 内命中正缓存；`refresh` 强制重拉（不先清缓存，
 * 避免刷新窗口内开关闪关/提现参数闪空）。失败时不入正缓存、仅 30s 负缓存窗口
 * 内免重试；已有旧值时回旧值，首拉失败仍回空表 fail-closed。
 */
export async function loadMerchantFlags(opts?: {
  refresh?: boolean;
}): Promise<Record<string, string>> {
  if (!opts?.refresh && cache.value && Date.now() - fetchedAt < CACHE_TTL_MS) {
    return cache.value;
  }
  if (inflight) return inflight;
  if (!opts?.refresh && lastFailureAt && Date.now() - lastFailureAt < FAILURE_RETRY_MS) {
    return cache.value ?? {};
  }
  inflight = merchantApi
    .merchantPublicConfig()
    .then((cfg) => {
      cache.value = cfg || {};
      fetchedAt = Date.now();
      return cache.value;
    })
    .catch(() => {
      lastFailureAt = Date.now();
      return cache.value ?? ({} as Record<string, string>);
    })
    .finally(() => {
      inflight = null;
    });
  return inflight;
}

function nonNegativeCents(raw: unknown): number | null {
  if (typeof raw !== 'string' && typeof raw !== 'number') return null;
  const text = String(raw).trim();
  if (!/^\d+$/.test(text)) return null;
  const value = Number(text);
  return Number.isSafeInteger(value) ? value : null;
}

/** 商户提现单笔下限（分）；null=未取到，由后端裁决；0=不限制。 */
export function merchantWithdrawMinCents(): number | null {
  return nonNegativeCents(cache.value?.merchantWithdrawMinCents);
}

/** 线长提现单笔下限（分）；语义同商户端。 */
export function lineWithdrawMinCents(): number | null {
  return nonNegativeCents(cache.value?.lineWithdrawMinCents);
}

function feeParams(prefix: 'merchant' | 'line') {
  const flatFeeCents = nonNegativeCents(cache.value?.[`${prefix}WithdrawFeeCents`]);
  const feeBps = nonNegativeCents(cache.value?.[`${prefix}WithdrawFeeBps`]);
  const feeCapCents = nonNegativeCents(cache.value?.[`${prefix}WithdrawFeeCapCents`]);
  // feeBps 超 10000（100%）属配置错误，预览会算出超过提现额的手续费，按未取到处理
  if (flatFeeCents == null || feeBps == null || feeBps > 10_000 || feeCapCents == null) return null;
  return { flatFeeCents, feeBps, feeCapCents };
}

/**
 * 商户提现手续费参数（固定分/万分比/封顶分，B13 预览用）；null=未取到，不展示预览。
 * 个别商户有覆盖费率时此为全局参数，预览文案须标预估。
 */
export function merchantWithdrawFeeParams() {
  return feeParams('merchant');
}

/** 线长提现手续费参数；语义同商户端。 */
export function lineWithdrawFeeParams() {
  return feeParams('line');
}

/** 商户端经营分析图表（`merchant.charts.enabled`）。 */
export function merchantChartsEnabled(): boolean {
  return enabled(cache.value?.chartsEnabled);
}

/** 商户订阅消息模板 ID（公开配置下发，空串表示未配）。 */
export function merchantSubscribeTemplateId(): string {
  const raw = cache.value?.wechatSubscribeTemplateId;
  return typeof raw === 'string' ? raw.trim() : '';
}

/**
 * 每日经营日报模板 ID（MA-377，公开配置下发，空串表示未配）。
 *
 * 日报是**独立模板**：它的 data 键是金额/笔数（amount/number），与待办提醒模板的
 * thing1/thing2/time3 完全不同，不能共用一个 id——共用只会让微信回 400 且商户端无感。
 */
export function merchantDailyReportTemplateId(): string {
  const raw = cache.value?.wechatDailyReportTemplateId;
  return typeof raw === 'string' ? raw.trim() : '';
}

/** 后端是否已配齐小程序凭据 + 商户订阅模板（能真正下发推送）。 */
export function merchantSubscribeEnabled(): boolean {
  return enabled(cache.value?.wechatSubscribeEnabled);
}

/** CB-018④：商户端客服热线（`merchant.service_phone`；空串=未配置，前端不渲染入口）。 */
export function merchantServicePhone(): string {
  const raw = cache.value?.servicePhone;
  return typeof raw === 'string' ? raw.trim() : '';
}

/** CB-018④：运营支持邮箱（`ops.support_email` 下发；空串=未配置）。 */
export function merchantSupportEmail(): string {
  const raw = cache.value?.supportEmail;
  return typeof raw === 'string' ? raw.trim() : '';
}
