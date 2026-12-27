import { displayLabel } from '@aicabinet/shared-dict';

/**
 * shared-api 等包以 tsc 编译本文件时没有 vite/client 类型，ImportMeta.env 不存在。
 * 与 vite/client 同形声明合并（DEV/MODE 不加 readonly，否则与 vite 声明修饰符冲突）；
 * 有 vite/client 的端（admin/双小程序）合并后口径不变。
 * 🔴 勿改成 `const meta = import.meta as ...` 别名读 env：Vite 只静态替换字面量
 * `import.meta.env.DEV/MODE`，别名读法产物里保留裸 import.meta，运行时 env 为
 * undefined ⇒ dev 小数分警告恒不触发（8ef18508 实测 admin 产物如此）。
 */
declare global {
  interface ImportMetaEnv {
    DEV: boolean;
    MODE: string;
  }
  interface ImportMeta {
    readonly env: ImportMetaEnv;
  }
}

type DateInput = string | number | Date | null | undefined;

/** 小程序/H5 空值文案（对齐运营后台「无 / 暂无」语义，避免裸 `-`） */
export const EMPTY = {
  none: '无',
  text: '暂无',
  device: '无柜机',
  session: '无会话',
  order: '无单号',
  money: '暂无',
  date: '暂无',
  status: '未知状态',
  channel: '未知渠道',
  batch: '无批次',
  expiry: '未填',
  reason: '暂无说明'
} as const;

export type EmptyKind = keyof typeof EMPTY;

/** 空值展示：null / 空白 → 语义文案；有值则原样字符串化 */
export function emptyDisplay(
  value: string | number | null | undefined,
  kind: EmptyKind = 'text'
): string {
  if (value == null) return EMPTY[kind];
  const s = String(value).trim();
  return s ? s : EMPTY[kind];
}

function parseDate(value: DateInput): Date | null {
  if (value == null || value === '') return null;
  const date = value instanceof Date ? value : new Date(value);
  return Number.isNaN(date.getTime()) ? null : date;
}

function pad2(n: number): string {
  return n < 10 ? '0' + n : String(n);
}

/**
 * 东八区墙钟。微信小程序（尤其真机/低版本基础库）没有 Intl，不能用 DateTimeFormat。
 * 中国无夏令时，UTC+8 固定。
 */
function shanghaiClock(date: Date) {
  const sh = new Date(date.getTime() + 8 * 60 * 60 * 1000);
  return {
    year: String(sh.getUTCFullYear()),
    month: pad2(sh.getUTCMonth() + 1),
    day: pad2(sh.getUTCDate()),
    hour: pad2(sh.getUTCHours()),
    minute: pad2(sh.getUTCMinutes()),
    second: pad2(sh.getUTCSeconds())
  };
}

/** 完整时间：YYYY-MM-DD HH:mm:ss（东八区） */
export function formatDateTime(value?: DateInput, fallback: string = EMPTY.none): string {
  const date = parseDate(value ?? null);
  if (!date) return value != null && value !== '' ? String(value) : fallback;
  const p = shanghaiClock(date);
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}:${p.second}`;
}

/** 列表常用：YYYY-MM-DD HH:mm（东八区） */
export function formatDateTimeMinute(value?: DateInput, fallback: string = EMPTY.date): string {
  const date = parseDate(value ?? null);
  if (!date) return value != null && value !== '' ? String(value) : fallback;
  const p = shanghaiClock(date);
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}`;
}

/** 紧凑时间：MM/DD HH:mm（东八区），适合移动端列表 */
export function formatDateTimeShort(value?: DateInput, fallback: string = EMPTY.date): string {
  const date = parseDate(value ?? null);
  if (!date) return value != null && value !== '' ? String(value) : fallback;
  const p = shanghaiClock(date);
  return `${p.month}/${p.day} ${p.hour}:${p.minute}`;
}

/**
 * 纯日期：MM/DD。对 `yyyy-MM-dd` 这类无时分的 LocalDate 输入按字面取月日，
 * 不叠加时区偏移——否则 `new Date('2026-12-09')` 被当 UTC 解析后 +8h，会显示成「12/09 08:00」。
 * 用于结算批次「计划入账日」等只有日期语义的字段（MA-526）。带时分的时间戳仍走东八区墙钟取月日。
 */
export function formatDateShort(value?: DateInput, fallback: string = EMPTY.date): string {
  const raw = String(value ?? '').trim();
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(raw);
  if (m) return `${m[2]}/${m[3]}`;
  const date = parseDate(value ?? null);
  if (!date) return value != null && value !== '' ? String(value) : fallback;
  const p = shanghaiClock(date);
  return `${p.month}/${p.day}`;
}

/** 东八区当天 00:00 的时间戳，用于「今天」筛选 */
export function startOfTodayShanghaiMs(now: Date = new Date()): number {
  const p = shanghaiClock(now);
  return new Date(`${p.year}-${p.month}-${p.day}T00:00:00+08:00`).getTime();
}

/**
 * 东八区日历日键 `YYYY-MM-DD`，与 {@link formatDateTimeMinute} 等展示函数同源口径。
 * 按设备本地时区取日键会让「跨午夜」的消息分到前一天（显示 12-11、分组却是 12-10），
 * 需要按日分组的地方一律用这里，不要自己调 `getFullYear/getDate`。无法解析返回空串。
 */
export function shanghaiDateKey(value?: DateInput): string {
  const date = parseDate(value ?? null);
  if (!date) return '';
  const p = shanghaiClock(date);
  return `${p.year}-${p.month}-${p.day}`;
}

/**
 * 东八区墙钟分量（month/day/hour/minute 已补零；weekday 0=周日）。
 * 需要自定义格式（如「M月D日 周X」、导出文件名）时用这里，不要自己调
 * `getFullYear/getMonth/getDate/getDay`——那取的是设备本地时区，跨午夜会与展示分叉（MA-579）。
 * 无法解析返回 null。
 */
export function shanghaiParts(value?: DateInput) {
  const date = parseDate(value ?? null);
  if (!date) return null;
  const p = shanghaiClock(date);
  const weekday = new Date(date.getTime() + 8 * 60 * 60 * 1000).getUTCDay();
  return { ...p, weekday };
}

/**
 * 金额契约是整数分；小数分说明上游口径漂移（元误传/浮点残留）。
 * 展示保持旧截断行为（不改生产），dev 构建 warn 点名，避免静默截断藏错账。
 * dev 判定与 runtime-flags 同口径（uni build --mode development 时 DEV 仍为 false）。
 */
function warnFractionalCents(fn: string, n: number) {
  const isDev =
    !!import.meta.env?.DEV || String(import.meta.env?.MODE || '').toLowerCase() === 'development';
  if (isDev && !Number.isInteger(n) && typeof console !== 'undefined' && console.warn) {
    console.warn(`[${fn}] 收到非整数分 ${n}，已截断展示；金额契约应为整数分，请查上游口径`);
  }
}

/**
 * 金额分 → 展示文本，**返回值自带 `¥`**（`-¥5.00` 表示负额）。
 * 🔴 因此模板里不要再写 `¥{{ fmtMoney(x) }}` —— 那会渲染成 `¥¥5.00`，
 * 负数更会变 `¥-¥5.00`。要「纯数字元」（输入框预填、列头已带「(元)」）用 {@link centsToYuanDigits}。
 */
export function fmtMoney(cents?: number | null, empty: string = EMPTY.money) {
  if (cents == null || !Number.isFinite(Number(cents))) return empty;
  warnFractionalCents('fmtMoney', Number(cents));
  const n = Math.trunc(Number(cents));
  const sign = n < 0 ? '-' : '';
  const abs = Math.abs(n);
  const whole = Math.floor(abs / 100);
  const frac = String(abs % 100).padStart(2, '0');
  return `${sign}¥${whole}.${frac}`;
}

/**
 * 金额分 → **不带货币符号**的元文本（`19.99`），整数拆分不做浮点除法。
 * 用于 `<input>` 预填与「列头已写 (元)」的数字位；其余展示一律用 {@link fmtMoney}。
 */
export function centsToYuanDigits(cents?: number | null, empty = '0.00'): string {
  if (cents == null || !Number.isFinite(Number(cents))) return empty;
  warnFractionalCents('centsToYuanDigits', Number(cents));
  const n = Math.trunc(Number(cents));
  const sign = n < 0 ? '-' : '';
  const abs = Math.abs(n);
  return `${sign}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
}

/**
 * 元（表单输入）→ 分（整数）。按**十进制字符串**拆整/小位并四舍五入到分，
 * 不做 `yuan * 100`、也不用 `toFixed(2)`：两者都先把十进制压进二进制浮点，
 * `0.29*100=28.999…`、`2.675` 的二进制值略小于十进制故 `toFixed(2)` 给 `2.67`
 * （覆盖价输 2.675 元会落 267 分而非 268 分）。字符串口径下第三位小数 ≥5 即进位
 * （半分及以上进 1 分，负数按绝对值同理，即远离零的 HALF_UP）。
 * number 入参先经 `String(n)` 取最短往返十进制（`String(2.675)==='2.675'`、
 * 浮点残留 `2.99999999` 也在此边界归一为 300 分），再走同一条字符串路径。
 * @returns 非法输入或超出安全整数范围返回 null（B-24）
 */
export function yuanToCents(yuan: unknown): number | null {
  if (yuan == null || yuan === '') return null;
  // §12 #89：拒绝科学计数法字符串（'1e3'、'1E-3'）——Number() 会把它静默当合法数值，
  // 金额录入里这类输入必须按非法处理（返回 null），不能悄悄变成整数分
  if (typeof yuan === 'string' && /[eE]/.test(yuan)) return null;
  const n = Number(yuan);
  if (!Number.isFinite(n)) return null;
  // 超过 Number 安全整数对应元时字符串拆分/乘 100 会丢精度
  const maxAbsYuan = Math.floor(Number.MAX_SAFE_INTEGER / 100);
  if (Math.abs(n) > maxAbsYuan) return null;
  const text = (typeof yuan === 'string' ? yuan.trim() : String(n))
    .replace(/^\+/, '')
    .replace(/^(-?)\./, '$10.')
    .replace(/\.$/, '.0');
  const match = /^(-?)(\d+)(?:\.(\d+))?$/.exec(text);
  if (!match) {
    // 非十进制文本（十六进制串等 Number() 能吞的形态）不猜口径，按非法处理
    if (typeof yuan === 'string') return null;
    // number 的 String() 出现科学计数法只剩极小值（<1e-6 元），四舍五入必为 0 分
    return Math.abs(n) < 0.005 ? 0 : null;
  }
  const [, minus, whole, frac = ''] = match;
  const centsAbs =
    Number(whole) * 100 +
    Number((frac + '00').slice(0, 2)) +
    (frac.length > 2 && frac[2] >= '5' ? 1 : 0);
  const cents = minus ? -centsAbs : centsAbs;
  if (!Number.isSafeInteger(cents)) return null;
  return cents;
}

export type OpenErrorKind =
  | 'balance'
  | 'device_not_found'
  | 'device_paused'
  | 'device_gathering'
  | 'device_busy'
  | 'rate_limit'
  | 'other';

function errorText(err: unknown): string {
  if (!err) return '';
  if (typeof err === 'string') return err;
  const e = err as { message?: string; errMsg?: string };
  return String(e.message || e.errMsg || '');
}

export function classifyOpenError(err: unknown): OpenErrorKind {
  const e = err as { status?: number; message?: string; errMsg?: string } | null;
  const msg = errorText(err);
  if (e?.status === 429 || /too many door open|过于频繁/i.test(msg)) return 'rate_limit';
  if (
    e?.status === 404 ||
    /设备不存在|柜机不存在|device not found|编号无效|检查设备编号|检查柜机编号/i.test(msg)
  ) {
    return 'device_not_found';
  }
  if (/余额不足|请先充值|insufficient balance|BALANCE/i.test(msg)) return 'balance';
  // 将邑采集模式锁（CB-023）的 409 文案是「设备商品采集中，暂停营业…」——
  // 必须先于 /暂停营业/ 判定，否则消费者会把「采集中上新」误读成「柜机被锁机/停业」
  if (/商品采集|采集中/i.test(msg)) return 'device_gathering';
  if (/暂停营业|已锁机|sales.?lock|LOCKED/i.test(msg)) return 'device_paused';
  if (/补货|使用中|占用|SESSION|REPLENISHMENT|正在购物/i.test(msg)) return 'device_busy';
  return 'other';
}

export function formatError(err: unknown): string {
  if (!err) return '未知错误';
  // 服务端中文业务文案直接透传（2026-12-08 支付宝真测实锤）：
  // 412「可用余额不足，开门需预授权冻结 ¥0.10（可用 ¥3.00）」这类带精确金额的
  // 驳回文案，会被下方 kind 固定文案覆盖成误导性的「默认预授权约 ¥20」；
  // 409「您有 1 笔待支付账单…」同理。message 本身是中文 ⇒ 它就是服务端
  // 精心写的用户文案，透传优先；固定文案只兜英文/技术错误与空文案。
  const raw = err as { message?: string; errMsg?: string };
  const msg = raw?.message || raw?.errMsg;
  if (msg && /[\u4e00-\u9fa5]/.test(String(msg))) return localizeApiMessage(String(msg));
  const kind = classifyOpenError(err);
  if (kind === 'rate_limit') return '开门过于频繁，请稍后再试';
  if (kind === 'balance')
    return '可用余额不足，请先充值后再开门（默认预授权约 ¥20，或开通免密支付）';
  if (kind === 'device_not_found') return '柜机不存在或编号有误，请重新扫描柜门二维码';
  if (kind === 'device_paused') return '柜机已暂停营业，请稍后再试或换一台';
  if (kind === 'device_gathering') return '柜机正在商品采集上新，暂停开放，请稍后再试或换一台';
  if (kind === 'device_busy') return '柜机正在使用或补货中，请稍后再试';
  if (typeof err === 'string') return localizeApiMessage(err);
  const e = err as { message?: string; errMsg?: string };
  if (e.message) return localizeApiMessage(String(e.message));
  if (e.errMsg) return localizeApiMessage(String(e.errMsg));
  return '请求失败';
}

/**
 * 将后端 / SDK 英文或技术错误文案转为用户可读中文。
 * 已含中文的业务提示原样返回。
 */
export function localizeApiMessage(
  message?: string | null,
  fallback = '操作失败，请稍后重试'
): string {
  const msg = String(message || '').trim();
  if (!msg) return fallback;
  if (/[\u4e00-\u9fff]/.test(msg)) return msg;

  if (/requestPayment:fail\s*cancel|cancel.*payment|user cancel/i.test(msg)) {
    return '已取消支付';
  }
  if (/request:fail|timeout|network|ERR_NETWORK|Failed to fetch|ECONN/i.test(msg)) {
    return '网络异常，请稍后重试';
  }
  if (/unauthorized|token.*(expired|invalid)|login.*(required|expired)/i.test(msg)) {
    return '登录已失效，请重新登录';
  }
  if (/forbidden|permission|access denied/i.test(msg)) {
    return '权限不足';
  }
  if (/not found|404/i.test(msg)) {
    return '未找到相关数据';
  }
  if (/conflict|already exists|duplicate/i.test(msg)) {
    return '他人已修改，请刷新';
  }
  if (/too many|rate limit|429/i.test(msg)) {
    return '操作过于频繁，请稍后再试';
  }
  if (/internal|server error|500/i.test(msg)) {
    return '服务暂时不可用，请稍后重试';
  }
  // 纯英文技术码（如 SESSION_STATE_INVALID）不直接展示
  if (/^[A-Z][A-Z0-9_ .\-:()]+$/.test(msg)) {
    return fallback;
  }
  return fallback;
}

/** 将争议 reason / 内部英文话术转为可读中文（商户/消费者列表共用） */
export function localizeDisputeReason(reason?: string | null): string {
  const r = (reason || '').trim();
  if (!r) return '';
  if (/recognition needs manual review/i.test(r) || /no charge yet/i.test(r)) {
    return '商品识别结果需要人工确认，本次暂未扣款。审核完成后会生成账单。';
  }
  if (/confidence/i.test(r) && /threshold|below|manual/i.test(r)) {
    return '部分商品识别置信度不足，需人工确认后再扣款。';
  }
  if (/timeout|识别超时|STIMEOUT/i.test(r)) {
    return '识别超时，本次暂未扣款，工作人员正在核对账单。';
  }
  if (
    /非生产|重力信号|仅有重力|重力回填|模拟\/兜底|模拟识别|gravity-fill|gravity-mismatch|mock-v/i.test(
      r
    )
  ) {
    return '商品识别结果需要人工确认，本次暂未扣款。审核完成后会生成账单。';
  }
  const letters = (r.match(/[A-Za-z]/g) || []).length;
  const cjk = (r.match(/[\u4e00-\u9fff]/g) || []).length;
  if (letters >= 8 && cjk === 0) {
    return '商品识别结果需要人工确认，本次暂未扣款。审核完成后会生成账单。';
  }
  return r;
}

export function orderStatusLabel(status?: string) {
  return displayLabel('order_status', status, '未知状态');
}

/**
 * 订单号 / 会话号 / 充值单 / 支付流水 / 异常单 / 分账单等「字母+十六进制」业务编号 → 纯数字展示。
 * 不转换柜机编号、SKU、配置键等业务编码。导航/接口仍用原始 id。
 */
const LEDGER_OR_PAYMENT_OP_PREFIX =
  /^(?:MOCK-[A-Z]+-)?(?:BL|BR|MW|LW|MP|RF|ADJ|EX|ADM|CHARGE|REFUND|PSO|PSC|PO|PSR-FULL|PSR|PS|MS|WTF|STK|WO|ST|CLAMP|EXT|ALI-AG|PREVIEW)-?/i;

export function displayBizNo(id?: string | number | null, empty: string = EMPTY.order): string {
  if (id == null) return empty;
  const raw = String(id).trim();
  if (!raw) return empty;
  if (/^\d+$/.test(raw)) return raw;

  const isLedgerOrPaymentOp = LEDGER_OR_PAYMENT_OP_PREFIX.test(raw);

  // 盘点单 PD20261028-001（2026-10-28）：可读业务单号原样展示——它的「PD」后面直接跟日期，
  // 没有分隔符，下面的「剥前缀」会把 PD 吃掉只剩 20261028001，故先单独放行。
  if (/^PD\d{8}-\d{3,}$/i.test(raw)) return raw;

  // 柜机 / SKU / 仓库等可读编码原样展示（余额流水 BL- 等须先排除，避免 BL- 里的 L 命中 [G-Z]）
  if (!isLedgerOrPaymentOp) {
    if (/^(CAB|SKU|ORG|WH|BIN|LOT|ROUTE)[-_]/i.test(raw)) return raw;
    if (/^[A-Z]{2,}[-_][A-Z]*\d/i.test(raw) && /[G-Z]/i.test(raw)) return raw;
  }

  const withoutMock = raw.replace(/^MOCK-[A-Z]+-/i, '');
  const withoutLedgerPrefix = withoutMock.replace(
    /^(BL|BR|MW|LW|MP|RF|ADJ|EX|ADM|CHARGE|REFUND|PSO|PSC|PO|PSR-FULL|PSR|PS|MS|WTF|STK|WO|ST|CLAMP|EXT|ALI-AG|PREVIEW)-?/i,
    ''
  );
  const body =
    withoutLedgerPrefix !== withoutMock
      ? withoutLedgerPrefix.replace(/-/g, '')
      : withoutMock
          .replace(/^(PSC|ALI-AG|PREVIEW)-?/i, '')
          .replace(/^[A-Z]+-?/i, '')
          .replace(/-/g, '');

  // 前缀剥掉后已是纯数字（如历史 PO-12）→ 直接展示数字
  if (/^\d+$/.test(body) && body.length >= 1) return body;

  const hex = body.replace(/[^0-9A-Fa-f]/g, '');
  if (hex.length >= 8 && /^[0-9A-Fa-f]+$/i.test(hex)) {
    const slice = hex.length > 15 ? hex.slice(-15) : hex;
    const digits = hexToDecimalString(slice);
    if (digits) return digits;
  }

  // 🔴 MA-006（2026-10-31）：这里曾经兜底成「取全部数字」（`E2E-TAIL-0001` → `20001`），
  // 于是列表显示的单号既搜不回来、又与同行「复制单号」（真值）不一致——与下面
  // shortBizNo 的 @deprecated 理由同一条。走到这一行的都是「剥完已知前缀仍含字母」的
  // 混合编号，数字段并不等价于该编号本身 ⇒ 原样展示。
  return raw;
}

/** 十六进制 → 十进制字符串；不依赖 BigInt（兼容旧微信基础库）。 */
function hexToDecimalString(hex: string): string | null {
  try {
    if (typeof BigInt === 'function') {
      return BigInt(`0x${hex}`).toString();
    }
  } catch {
    /* fall through to digit loop */
  }
  let dec = '0';
  for (const ch of hex) {
    const nibble = parseInt(ch, 16);
    if (Number.isNaN(nibble)) return null;
    dec = decimalMulAdd(dec, 16, nibble);
  }
  return dec.replace(/^0+(?=\d)/, '') || '0';
}

function decimalMulAdd(dec: string, mul: number, add: number): string {
  let carry = add;
  let out = '';
  for (let i = dec.length - 1; i >= 0; i--) {
    const n = Number(dec[i]) * mul + carry;
    out = String(n % 10) + out;
    carry = Math.floor(n / 10);
  }
  while (carry > 0) {
    out = String(carry % 10) + out;
    carry = Math.floor(carry / 10);
  }
  return out || '0';
}

/**
 * @deprecated 不要用它展示单号（2026-09-18 起）。
 * 列表取末尾 N 位、详情页给全号 ⇒ 同一单号两处对不上，客服按列表号搜不到。
 * 消费者端 6 处调用已全部改为 `displayBizNo`（全号）；确需缩短请走 UI 侧的
 * `text-overflow: ellipsis`，不要在数据层永久丢掉字符。
 */
export function shortBizNo(
  id?: string | number | null,
  maxLen = 14,
  empty: string = EMPTY.order
): string {
  const full = displayBizNo(id, empty);
  if (full === empty) return full;
  return full.length <= maxLen ? full : full.slice(-maxLen);
}

/** 用户可见文案去掉「#16 / #{taskId}」前缀，保留编号本身。 */
export function stripHashIdMarkers(text?: string | null): string {
  if (text == null || text === '') return '';
  return String(text)
    .replace(/#\{\w+\}/gu, '')
    .replace(/#(?=[\w.-])/gu, '')
    .replace(/[ \t]{2,}/g, ' ')
    .trim();
}

/** 把正文里嵌套的字母+十六进制业务号替换为纯数字（消息模板等） */
export function rewriteBizNosInText(text?: string | null): string {
  if (text == null || text === '') return '';
  return stripHashIdMarkers(
    String(text).replace(
      /\b(?:MOCK-[A-Z]+-)?(?:BL|MW|LW|RF|ADJ|EX|ADM)-?[0-9A-Fa-f]{8,}\b|\b[OSDR][0-9A-Fa-f]{10,}\b/g,
      (m) => displayBizNo(m, m)
    )
  );
}

/**
 * 通知标题去掉「#单号 / #{var}」井号。
 * 例：「新补货任务 #16」→「新补货任务 16」
 */
export function sanitizeNotifyTitle(text?: string | null): string {
  return stripHashIdMarkers(text);
}

/** 商品名+规格（如东鹏特饮250ml）；名称已含规格时不重复拼接 */
export function formatSkuNameWithSpec(
  skuName?: string | null,
  spec?: string | null,
  skuIdFallback?: string | null
): string {
  const name = String(skuName || '').trim();
  const trimmedSpec = String(spec || '').trim();
  if (name && trimmedSpec && !name.includes(trimmedSpec)) {
    return `${name}${trimmedSpec}`;
  }
  if (name) return name;
  return String(skuIdFallback || '').trim() || '商品';
}

/** 要货/理货商品：`100179  东鹏特饮250ml` */
export function formatReplenRequestProduct(line: {
  skuId?: string | null;
  skuName?: string | null;
  spec?: string | null;
}): string {
  const skuId = String(line.skuId || '').trim();
  const product = formatSkuNameWithSpec(line.skuName, line.spec, skuId);
  if (skuId && product !== skuId) {
    return `${skuId}\u00a0\u00a0${product}`;
  }
  return product;
}

/** 要货明细一行：`100179  东鹏特饮250ml  ×8` */
export function formatReplenRequestLine(line: {
  skuId?: string | null;
  skuName?: string | null;
  spec?: string | null;
  requestedQty?: number | null;
}): string {
  const qty = line.requestedQty ?? 0;
  return `${formatReplenRequestProduct(line)}\u00a0\u00a0×${qty}`;
}

function moneyOrNone(cents: number | null): string {
  return cents == null ? '无' : fmtMoney(cents);
}

/**
 * 调价历史明细：把审计原文 `base=350 override null -> 360` 转成可读中文。
 * 已是中文的记录原样返回。
 */
export function formatMerchantPriceHistoryDetail(detail?: string | null): string {
  const raw = String(detail || '').trim();
  if (!raw) return '暂无明细';
  const override = raw.match(/^base=(\d+)\s+override\s+(null|-?\d+)\s*->\s*(-?\d+)$/i);
  if (override) {
    const base = Number(override[1]);
    const from = override[2].toLowerCase() === 'null' ? null : Number(override[2]);
    const to = Number(override[3]);
    return `覆盖价 ${moneyOrNone(from)} → ${fmtMoney(to)}（基准 ${fmtMoney(base)}）`;
  }
  const reset = raw.match(/^reset to base (\d+)\s*\(was override (null|-?\d+)\)$/i);
  if (reset) {
    const base = Number(reset[1]);
    const from = reset[2].toLowerCase() === 'null' ? null : Number(reset[2]);
    return from == null
      ? `取消覆盖，恢复基准 ${fmtMoney(base)}`
      : `取消覆盖，恢复基准 ${fmtMoney(base)}（原覆盖 ${fmtMoney(from)}）`;
  }
  return raw;
}

// ── 将邑枚举中文映射（商户端/后台共用，避免界面露出英文码）──
const JIANGYI_STATE: Record<string, string> = {
  NEW: '未建档',
  READY: '可补货（免采集）',
  NEED_PHONE: '待手机采集',
  REJECTED: '已驳回',
  REVIEWING: '手机图审核中',
  CABINET_PENDING: '审核通过，可补货',
  CABINET_REVIEWING: '柜内图审核中',
  // 厂商新增/演进状态一律归这里：不露裸英文码（2026-11-10 实测：柜内采集上传期间
  // 7.5 会回七态表之外的值，原显示 UNKNOWN）
  UNKNOWN: '未知状态'
};
const JIANGYI_NEXT_ACTION: Record<string, string> = {
  CREATE_PRODUCT: '先建档',
  PHONE_CAPTURE: '手机拍摄采集',
  WAIT_PHONE_REVIEW: '等待手机图审核',
  RESTOCK: '补货上架',
  RESTOCK_THEN_CABINET_CAPTURE: '补货后柜内采集',
  CABINET_CAPTURE: '柜内采集',
  WAIT_CABINET_REVIEW: '等待柜内图审核'
};
const JIANGYI_CATEGORY: Record<string, string> = {
  bottle: '瓶装',
  box: '盒装',
  bag: '袋装',
  bowl: '碗装',
  egg: '蛋类'
};
const JIANGYI_STAGE: Record<string, string> = {
  BUILDING: '生成中',
  READY: '已生成',
  SENT: '已下发',
  APPLIED: '已应用',
  NOT_REQUIRED: '无需下发'
};
const JIANGYI_PHASE: Record<string, string> = {
  PREPARING: '准备中',
  UNLOCKING: '开锁中',
  CAMERA_PREPARING: '相机准备',
  CAPTURING: '拍摄中',
  UPLOADING: '上传中',
  DONE: '完成',
  FAILED: '失败',
  CANCELLED: '已取消'
};
const pick = (m: Record<string, string>, code?: string | null) => (code && m[code]) || code || '—';
/**
 * 商品状态文案（2026-11-10）：厂商新增状态不在七态表时显示「未知状态（原始值）」，
 * 既不露裸英文码、又保留原始值供排查（后端已把未知状态的原始字符串落库）。
 */
export const jiangyiStateText = (c?: string | null) => {
  const raw = String(c ?? '').trim();
  if (!raw) return '—';
  return JIANGYI_STATE[raw] ?? `未知状态（${raw}）`;
};
export const jiangyiNextActionText = (c?: string | null) => pick(JIANGYI_NEXT_ACTION, c);
export const jiangyiCategoryText = (c?: string | null) => pick(JIANGYI_CATEGORY, c);
export const jiangyiStageText = (c?: string | null) => pick(JIANGYI_STAGE, c);
export const jiangyiPhaseText = (c?: string | null) => pick(JIANGYI_PHASE, c);
