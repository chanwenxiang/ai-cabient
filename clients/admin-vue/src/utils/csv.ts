/** CSV helpers for admin list import/export. */

export function fileStamp(d = new Date()): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

export function csvFileName(prefix: string, d = new Date()): string {
  return `${prefix}_${fileStamp(d)}.csv`;
}

/** Safe display string for CSV / UI — never rely on Object.toString(). */
function unknownToDisplayString(value: unknown): string {
  if (value == null) return '';
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean' || typeof value === 'bigint') {
    return String(value);
  }
  if (typeof value === 'symbol') return value.description ?? '';
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value);
    } catch {
      return '';
    }
  }
  return '';
}

/**
 * Escape a CSV cell and neutralize formula injection (OWASP CSV Injection).
 * Excel/WPS treat cells starting with = + - @ TAB CR as formulas.
 *
 * R2-A15：负数金额（如 `-500.00`）不是公式，前缀 `'` 会让 Excel 把它当文本、无法求和。
 * 纯十进制数（可选负号、两位小数或整数）豁免；`-1+2`、`-cmd|...` 这类仍按公式处理。
 * 带正号的金额（`+500.00`，流水/增减列常见）同理豁免；但 `+8613800000000`
 * 这类无小数点的正号长整数仍中和（手机号形态，不得被 Excel 当数值吞掉 +86）。
 */
const PLAIN_DECIMAL_RE = /^(?:-?\d+(?:\.\d+)?|\+\d+\.\d+)$/;

export function escapeCsvCell(value: unknown): string {
  let s = unknownToDisplayString(value);
  // 第19轮C面：Excel 忽略前导空白/控制符再判公式，只看首字符可被 " =cmd" 绕过
  const stripped = s.replace(/^[ \t\r\n\f\v\u00A0\uFEFF]+/, '');
  if (/^[=+\-@]/.test(stripped) && !PLAIN_DECIMAL_RE.test(stripped)) {
    s = `'${s}`;
  }
  if (/[",\n\r]/.test(s)) return `"${s.replaceAll('"', '""')}"`;
  return s;
}

/**
 * 前端 CSV 落盘兜底：脱敏单元格中嵌入的手机号/邮箱/身份证/税号（统一社会信用代码），
 * 后端 DTO 已脱敏是主防线，这里防某个列表接口漏脱敏、或备注/原因/名称等自由文本
 * 里嵌了联系方式就整表落盘。此前只认整格形态，自由文本嵌入 PII 原样导出。
 * 两侧须非数字/字母数字，条码/订单号等更长编码串不误伤；与后端
 * CsvCells.escapeFreeText 同口径（税号前4后4、身份证前3后4、手机前3后4）。
 *
 * 例外：前端对所有单元格无差别脱敏（后端标识列走不脱敏的 escape 通道），
 * 恰好 18 位的纯数字单号（日期+流水/雪花号）此前被身份证规则整段掩掉、
 * 导出无法勾稽。纯数字 18 位须出生日期段（第 7-14 位）为真实日期才按
 * 身份证掩；带 X 校验位的形态单号不会出现，无条件掩。
 */
function isPlausibleIdCard(m: string): boolean {
  if (/[Xx]$/.test(m)) return true;
  const year = Number(m.slice(6, 10));
  const month = Number(m.slice(10, 12));
  const day = Number(m.slice(12, 14));
  if (year < 1900 || year > new Date().getFullYear() || month < 1 || month > 12 || day < 1) {
    return false;
  }
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
  const daysInMonth = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1];
  return day <= daysInMonth;
}

export function maskCsvPiiCell(value: unknown): unknown {
  if (typeof value !== 'string') return value;
  return (
    value
      .replace(
        /(?<![0-9A-Za-z])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}(?![0-9A-Za-z])/g,
        (m) => `${m[0]}***${m.slice(m.indexOf('@'))}`
      )
      .replace(/(?<!\d)\d{17}[\dXx](?![\dXx])/g, (m) =>
        isPlausibleIdCard(m) ? `${m.slice(0, 3)}***********${m.slice(-4)}` : m
      )
      // 税号大小写一并判：自由文本手写小写税号此前整段漏检（与后端 CsvCells 同口径）
      .replace(
        /(?<![0-9A-Za-z])(?=[0-9A-HJ-NPQRTUWXYa-hj-npqrtuwxy]*[A-HJ-NPQRTUWXYa-hj-npqrtuwxy])[0-9][0-9A-HJ-NPQRTUWXYa-hj-npqrtuwxy]{17}(?![0-9A-Za-z])/g,
        (m) => `${m.slice(0, 4)}****${m.slice(-4)}`
      )
      // 分组银行卡 4-4-4-4（空格/连字符）：纯数字长串不 blanket 掩（单号勾稽），分组形态才判
      .replace(/(?<!\d)(?:\d{4}[ -]){3}\d{4}(?:[ -]\d{1,3})?(?!\d)/g, (m) => {
        const digits = m.replace(/\D/g, '');
        return `****${digits.slice(-4)}`;
      })
      // 座机：区号+分隔符+7/8 位，保留区号与尾 4
      .replace(
        /(?<!\d)(0\d{2,3})[- ](\d{7,8})(?!\d)/g,
        (_m, area: string, num: string) => `${area}-****${num.slice(-4)}`
      )
      // 手机号变体：+86/86 前缀、空格/连字符分组此前整段漏检
      .replace(/(?<!\d)(?:\+?86[ -]?)?1[3-9]\d(?:[ -]?\d{4}){2}(?!\d)/g, (m) => {
        const digits = m.replace(/\D/g, '').replace(/^86(?=1\d{10}$)/, '');
        return `${digits.slice(0, 3)}****${digits.slice(-4)}`;
      })
  );
}

export function toCsv(headers: string[], rows: Array<Array<unknown>>): string {
  const lines = [headers.map(escapeCsvCell).join(',')];
  for (const row of rows) {
    lines.push(row.map((cell) => escapeCsvCell(maskCsvPiiCell(cell))).join(','));
  }
  return `\uFEFF${lines.join('\n')}`;
}

export function downloadCsv(filename: string, headers: string[], rows: Array<Array<unknown>>) {
  const blob = new Blob([toCsv(headers, rows)], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

/** 一行 CSV 及其在原文件中的物理行号（1 起，行首所在行）。 */
export type CsvParsedRow = {
  cells: string[];
  lineNo: number;
};

type CsvParseState = {
  rows: CsvParsedRow[];
  row: string[];
  cell: string;
  inQuotes: boolean;
  cellStarted: boolean;
  /** 当前物理行号（1 起）；引号内换行与行尾换行都推进 */
  lineNo: number;
  /** 当前逻辑行行首的物理行号 */
  rowStartLineNo: number;
};

function handleQuotedChar(state: CsvParseState, raw: string, i: number): number {
  const ch = raw[i];
  if (ch === '"') {
    if (raw[i + 1] === '"') {
      state.cell += '"';
      return i + 1;
    }
    state.inQuotes = false;
    return i;
  }
  if (ch === '\n') state.lineNo += 1;
  state.cell += ch;
  return i;
}

function flushRow(state: CsvParseState) {
  state.row.push(state.cell);
  state.cell = '';
  state.cellStarted = false;
  // 全空行仍丢弃（不导入），但物理行号已推进，后续行报错行号与原文件一致
  if (state.row.some((c) => c.trim() !== '')) {
    state.rows.push({ cells: state.row, lineNo: state.rowStartLineNo });
  }
  state.row = [];
}

function handleUnquotedChar(state: CsvParseState, ch: string) {
  // 第19轮C面：引号只在单元格首（可带前导空格）开启包裹，中间引号（如 12"寸）
  // 按字面处理——原实现任意位置切换状态会吞分隔符/换行把多行并成一行静默导入
  if (ch === '"' && state.cell.trim() === '') {
    state.cell = '';
    state.inQuotes = true;
    state.cellStarted = true;
    return;
  }
  if (ch === ',') {
    state.row.push(state.cell);
    state.cell = '';
    state.cellStarted = false;
    return;
  }
  if (ch === '\n') {
    flushRow(state);
    state.lineNo += 1;
    state.rowStartLineNo = state.lineNo;
    return;
  }
  state.cell += ch;
  state.cellStarted = true;
}

/**
 * Minimal CSV parser: supports quoted fields and commas.
 * 每行带物理行号：全空行被丢弃、引号内可含换行，按数据下标推算行号
 * （idx + 2）会与原文件错位，导入报错必须用这里的 lineNo 定位。
 */
export function parseCsvWithLineNumbers(text: string): CsvParsedRow[] {
  const raw = text
    .replace(/^\uFEFF/, '')
    .replaceAll('\r\n', '\n')
    .replaceAll('\r', '\n');
  const state: CsvParseState = {
    rows: [],
    row: [],
    cell: '',
    inQuotes: false,
    cellStarted: false,
    lineNo: 1,
    rowStartLineNo: 1
  };
  let i = 0;
  while (i < raw.length) {
    const ch = raw[i];
    if (state.inQuotes) {
      i = handleQuotedChar(state, raw, i) + 1;
      continue;
    }
    handleUnquotedChar(state, ch);
    i += 1;
  }
  if (state.inQuotes) {
    throw new Error('CSV 引号未闭合，文件可能损坏或截断');
  }
  state.row.push(state.cell);
  if (state.row.some((c) => c.trim() !== '')) {
    state.rows.push({ cells: state.row, lineNo: state.rowStartLineNo });
  }
  return state.rows;
}

export function parseCsv(text: string): string[][] {
  return parseCsvWithLineNumbers(text).map((r) => r.cells);
}

/**
 * 表头行 + 数据行转对象。lineNos 与 rows 一一对应（含表头行，来自
 * parseCsvWithLineNumbers）；不传时按无空行/无引号内换行推算（旧口径）。
 */
export function csvRowsToObjects(
  rows: string[][],
  lineNos?: readonly number[]
): Record<string, string>[] {
  if (rows.length < 2) return [];
  const headers = rows[0].map((h) => h.trim());
  // 第19轮C面：重复表头此前后列静默覆盖前列、多余列静默丢弃，导入预览与落库不一致
  const seen = new Set<string>();
  for (const h of headers) {
    if (h && seen.has(h)) throw new Error(`CSV 表头「${h}」重复，请核对文件列结构`);
    seen.add(h);
  }
  return rows.slice(1).map((cols, rowIdx) => {
    if (cols.length > headers.length && cols.slice(headers.length).some((c) => c.trim() !== '')) {
      throw new Error(
        `CSV 第 ${lineNos?.[rowIdx + 1] ?? rowIdx + 2} 行列数多于表头，请核对文件列结构`
      );
    }
    const obj: Record<string, string> = {};
    headers.forEach((h, i) => {
      obj[h] = (cols[i] ?? '').trim();
    });
    return obj;
  });
}

/**
 * 导入入口：文本 → 数据行对象 + 与之对齐的物理行号（不含表头）。
 * 导入方报错/回传后端 rowNo 必须用 lineNos，不要按下标 idx + 2 推算。
 */
export function parseCsvObjects(text: string): {
  rows: Record<string, string>[];
  lineNos: number[];
} {
  const parsed = parseCsvWithLineNumbers(text);
  const lineNos = parsed.map((r) => r.lineNo);
  return {
    rows: csvRowsToObjects(
      parsed.map((r) => r.cells),
      lineNos
    ),
    lineNos: lineNos.slice(1)
  };
}

/**
 * 导入文件解码（第19轮C面）：Excel 在中文 Windows 另存 CSV 默认 GBK，
 * file.text() 按 UTF-8 硬解会表头乱码、整批导入错位。严格 UTF-8 失败回落 GB18030。
 */
export function decodeCsvBytes(bytes: ArrayBuffer): string {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    return new TextDecoder('gb18030').decode(bytes);
  }
}
