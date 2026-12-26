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
 */
const PLAIN_DECIMAL_RE = /^-?\d+(\.\d+)?$/;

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

export function toCsv(headers: string[], rows: Array<Array<unknown>>): string {
  const lines = [headers.map(escapeCsvCell).join(',')];
  for (const row of rows) {
    lines.push(row.map(escapeCsvCell).join(','));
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

type CsvParseState = {
  rows: string[][];
  row: string[];
  cell: string;
  inQuotes: boolean;
  cellStarted: boolean;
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
  state.cell += ch;
  return i;
}

function flushRow(state: CsvParseState) {
  state.row.push(state.cell);
  state.cell = '';
  state.cellStarted = false;
  if (state.row.some((c) => c.trim() !== '')) {
    state.rows.push(state.row);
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
    return;
  }
  state.cell += ch;
  state.cellStarted = true;
}

/** Minimal CSV parser: supports quoted fields and commas. */
export function parseCsv(text: string): string[][] {
  const raw = text
    .replace(/^\uFEFF/, '')
    .replaceAll('\r\n', '\n')
    .replaceAll('\r', '\n');
  const state: CsvParseState = { rows: [], row: [], cell: '', inQuotes: false, cellStarted: false };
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
  if (state.row.some((c) => c.trim() !== '')) state.rows.push(state.row);
  return state.rows;
}

export function csvRowsToObjects(rows: string[][]): Record<string, string>[] {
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
      throw new Error(`CSV 第 ${rowIdx + 2} 行列数多于表头，请核对文件列结构`);
    }
    const obj: Record<string, string> = {};
    headers.forEach((h, i) => {
      obj[h] = (cols[i] ?? '').trim();
    });
    return obj;
  });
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
