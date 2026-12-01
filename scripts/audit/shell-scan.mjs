#!/usr/bin/env node
/**
 * 四端「空壳」静态扫描（一次性审计工具，**不是**门禁）。
 *
 * 背景：用户反馈后台/小程序里存在「看着有功能、实际是假的」空壳项，
 * 典型三类（2026-12-01 由 `MerchantSplitsView` 的 diff 反推）：
 *   ① 假控件：radio/switch 能点能存，但后端零业务消费；
 *   ② 假表格：列 prop 与接口字段对不上 ⇒ 永远显示「暂无」；
 *   ③ 半空壳：列表只能看，没有新增/编辑/删除入口。
 *
 * 本脚本负责**静态可判**的那部分（S1/S3/S4/S5），输出候选清单供人工/动态复核。
 * S6（假控件）/S7（假表格）需要跨语言或运行时比对，由后续动态测试负责。
 *
 * 判据（每条都对应一种可解释的空壳形态）：
 *   S1 无数据源页   ：页面文件 ≥80 行、有模板结构，但零 API 引用 ⇒ 疑似纯占位
 *   S3 硬编码假数据 ：组件级常量数组（≥3 个对象字面量）且被模板消费 ⇒ 疑似假数据
 *   S4 空实现函数   ：函数体为空/只有 return，且被 @click 绑定 ⇒ 死按钮
 *   S5 无处理函数控件：<el-button>/<button>/<view @click> 既无 @click 也无 native-type
 *
 * 刻意排除（否则报告会被噪音淹没）：
 *   - 纯静态说明页（about/privacy/help/agreement/terms）—— 本来就该没有数据源；
 *   - 状态映射常量（options/STATUS_/MAP/labels）—— 不是假数据，是字典；
 *   - 单行标签的简单按钮（由 S5 的多行标签解析器处理，注释先屏蔽）。
 *
 *   node scripts/audit/shell-scan.mjs [--json 输出路径]
 */
import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const CLIENTS = [
  { key: 'admin', label: '管理系统', dirs: ['clients/admin-vue/src'] },
  {
    key: 'consumer',
    label: '消费者小程序(微信+支付宝)',
    dirs: ['clients/consumer-mp/src'],
    splitByPlatform: true
  },
  { key: 'merchant', label: '商户小程序', dirs: ['clients/merchant-mp/src'] },
  { key: 'alipay', label: '支付宝小程序', dirs: ['clients/alipay-mp-shell'] }
];

/** 纯静态说明页：本来就无数据源，不算空壳 */
const STATIC_PAGE_RE = /(about|privacy|help|agreement|terms|protocol|intro|guide)/i;
/** 状态/字典常量命名：不是假数据 */
const DICT_CONST_RE = /(STATUS|OPTIONS|LABELS|MAP|DICT|CHOICES|ENUMS|TABS|COLUMNS|_list|_LIST)$/;

function walk(dir, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (ent.name === 'node_modules' || ent.name === 'dist') continue;
      walk(p, acc);
    } else if (/\.(vue|axml)$/.test(ent.name)) acc.push(p);
  }
  return acc;
}

/** 行注释与块注释替换成等长空格，保住行号与列位 */
function maskComments(src) {
  let out = '';
  let i = 0;
  const n = src.length;
  let mode = 'code'; // code | line | block | str
  let quote = '';
  while (i < n) {
    const c = src[i];
    const c2 = src.slice(i, i + 2);
    // 逗号表达式 ((a),(b),(c)) 会触发 eslint no-unused-expressions，改成等价语句块
    if (mode === 'code') {
      if (c2 === '//') {
        mode = 'line';
        out += '  ';
        i += 2;
      } else if (c2 === '/*') {
        mode = 'block';
        out += '  ';
        i += 2;
      } else if (c === '"' || c === "'" || c === '`') {
        mode = 'str';
        quote = c;
        out += c;
        i++;
      } else {
        out += c;
        i++;
      }
      continue;
    }
    if (mode === 'line') {
      if (c === '\n') {
        mode = 'code';
        out += c;
      } else {
        out += ' ';
      }
      i++;
      continue;
    }
    if (mode === 'block') {
      if (c2 === '*/') {
        mode = 'code';
        out += '  ';
        i += 2;
      } else {
        out += c === '\n' ? '\n' : ' ';
        i++;
      }
      continue;
    }
    // str
    if (c === '\\') {
      out += src.slice(i, i + 2);
      i += 2;
    } else if (c === quote) {
      mode = 'code';
      out += c;
      i++;
    } else {
      out += c;
      i++;
    }
  }
  return out;
}

const lineOf = (src, idx) => src.slice(0, idx).split('\n').length;

/** S1：有模板但零数据源（只判页面级，组件本来就不该直接调接口） */
function checkNoDataSource(relPath, raw, masked) {
  if (STATIC_PAGE_RE.test(relPath)) return null;
  if (/\/components?\//.test(relPath) || /\/composables\//.test(relPath)) return null;
  if (!/\/(pages|views)\//.test(relPath)) return null;
  const lines = raw.split('\n').length;
  if (lines < 80) return null;
  const hasTemplate = /<template>|<view|<page/.test(masked);
  if (!hasTemplate) return null;
  const apiRefs = [
    /@\/api\//,
    /from ['"].*\/api\//,
    /\/api\/v\d/,
    /uni\.request/,
    /ApiClient/,
    /\.request\(/,
    /\$api\b/,
    // 各端真实取数入口（2026-12-01 实测）：
    /consumer-api|merchant-api|admin-api/,
    /useCrudTable|useListCsv|use-auto-refresh/
  ];
  if (apiRefs.some((re) => re.test(masked))) return null;
  // 取数委托给子组件（页面只做组装）也是合理结构，不算空壳
  if (/from '@\/components\//.test(masked)) return null;
  return {
    type: 'S1',
    title: '疑似无数据源页面',
    detail: `${lines} 行模板但零 API 引用、也未委托子组件`
  };
}

/** S3：硬编码假数据（组件级常量数组 ≥3 个对象字面量，且被模板消费） */
function checkHardcodedData(raw, masked) {
  const declRe = /const\s+([A-Za-z_$][\w$]*)\s*(?::[^=]+)?=\s*\[/g;
  const hits = [];
  for (const m of masked.matchAll(declRe)) {
    const name = m[1];
    if (DICT_CONST_RE.test(name)) continue;
    const start = m.index + m[0].length;
    let depth = 1;
    let i = start;
    while (i < masked.length && depth > 0) {
      if (masked[i] === '[') depth++;
      else if (masked[i] === ']') depth--;
      i++;
    }
    const body = masked.slice(start, i - 1);
    const objCount = (body.match(/\{[^}]*\}/g) || []).length;
    if (objCount < 3) continue;
    // 被模板消费：v-for / :data / {{ name }}
    const consumed =
      new RegExp(`v-for=["'][^"']*\\b${name}\\b`).test(masked) ||
      new RegExp(`:data=["']\\s*${name}\\s*["']`).test(masked) ||
      new RegExp(`\\{\\{\\s*${name}`).test(masked);
    if (!consumed) continue;
    hits.push({
      type: 'S3',
      title: '本地常量（需判断是否应为接口数据）',
      detail: `${name} 含 ${objCount} 个对象字面量且被模板直接消费（非字典常量）`,
      line: lineOf(masked, m.index)
    });
  }
  return hits;
}

/** S4：空实现函数 + S5：无处理函数控件 */
function checkDeadHandlers(raw, masked) {
  const hits = [];
  // 空函数体：function x() {} / const x = () => {} / x() { return; }
  const emptyFnRe =
    /(?:function\s+([A-Za-z_$][\w$]*)\s*\([^)]*\)\s*\{\s*\}|(?:const|let)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?\([^)]*\)\s*=>\s*\{\s*\}|(?:const|let)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?function\s*\([^)]*\)\s*\{\s*\})/g;
  for (const m of masked.matchAll(emptyFnRe)) {
    const name = m[1] || m[2] || m[3];
    const bound =
      new RegExp(`@click(?:\\.[a-z]+)*=["'][^"']*\\b${name}\\b`).test(masked) ||
      new RegExp(`\\b${name}\\s*\\}`).test(masked);
    hits.push({
      type: 'S4',
      title: '空实现函数',
      detail: `${name}() 函数体为空${bound ? '，且被点击事件绑定（死按钮）' : ''}`,
      line: lineOf(masked, m.index)
    });
  }

  // S5：无处理函数的按钮（只判 el-button/button；view/text 在 uni-app 里等价于 div/span，
  // 大量用于纯布局，判它们会产生上千条噪音——2026-12-01 第一版实测 2037 条，全是误报）
  const tagRe = /<(el-button|button)(?=[\s/>])/g;
  for (const m of masked.matchAll(tagRe)) {
    const tag = m[1];
    const start = m.index;
    const end = findTagEnd(masked, start);
    if (end < 0) continue;
    const attrs = masked.slice(start, end);
    if (
      /@click|native-type|v-on:click|@tap|bindtap|catchtap|disabled|v-if|v-else|v-for/.test(attrs)
    )
      continue;
    // el-dropdown 的触发器按钮：点击由父级 trigger="click" + @command 处理，按钮自身无需 @click
    // （2026-12-01 实测：不加这条，22 条 S5 全是它）
    const before = masked.slice(Math.max(0, start - 300), start);
    if (before.lastIndexOf('<el-dropdown') > before.lastIndexOf('</el-dropdown>')) continue;
    // 自闭合控件（如 el-button 内的图标容器）跳过
    const selfClose = /\/\s*$/.test(attrs);
    if (selfClose) continue;
    hits.push({
      type: 'S5',
      title: '无处理函数控件',
      detail: `<${tag}> 既无 @click 也无 native-type/disabled`,
      line: lineOf(masked, start)
    });
  }
  return hits;
}

/**
 * 找标签的结束 '>'：必须跳过引号内的 '>'。
 * 否则 `:disabled="count > 0"` 会让解析提前截断，后面的 @click 被漏判成「无处理函数」
 * （2026-12-01 实测：第一版用 indexOf('>')，S5 的 22 条几乎全是这个原因）。
 */
function findTagEnd(src, start) {
  let i = start;
  let quote = '';
  while (i < src.length) {
    const c = src[i];
    if (quote) {
      if (c === quote) quote = '';
    } else if (c === '"' || c === "'") {
      quote = c;
    } else if (c === '>') {
      return i;
    }
    i++;
  }
  return -1;
}

/**
 * S6：端间差异（仅 consumer-mp —— 同一份源码构建微信/支付宝两个小程序）
 * 只出现 `#ifdef MP-WEIXIN`（或 `#ifndef MP-ALIPAY`）而没有支付宝对应分支，
 * 往往意味着「微信有这个功能、支付宝端是空白」。属候选，需人工确认是否设计如此。
 */
function checkPlatformGap(masked) {
  const weixin = (masked.match(/#ifdef\s+MP-WEIXIN|#ifndef\s+MP-ALIPAY/g) || []).length;
  const alipay = (masked.match(/#ifdef\s+MP-ALIPAY|#ifndef\s+MP-WEIXIN/g) || []).length;
  if (weixin === 0 && alipay === 0) return null;
  if (weixin >= 2 && alipay === 0) {
    return {
      type: 'S6',
      title: '端间差异：仅微信分支',
      detail: `微信专属条件块 ${weixin} 处、支付宝对应分支 0 处 —— 该端可能缺同一功能`
    };
  }
  if (alipay >= 2 && weixin === 0) {
    return {
      type: 'S6',
      title: '端间差异：仅支付宝分支',
      detail: `支付宝专属条件块 ${alipay} 处、微信对应分支 0 处`
    };
  }
  return null;
}

const results = [];
let scanned = 0;

for (const client of CLIENTS) {
  for (const rel of client.dirs) {
    for (const abs of walk(path.join(ROOT, rel))) {
      scanned++;
      const raw = fs.readFileSync(abs, 'utf8');
      const masked = maskComments(raw);
      const relPath = path.relative(ROOT, abs).replace(/\\/g, '/');
      const found = [];
      const s1 = checkNoDataSource(relPath, raw, masked);
      if (s1) found.push(s1);
      found.push(...checkHardcodedData(raw, masked));
      found.push(...checkDeadHandlers(raw, masked));
      if (client.splitByPlatform) {
        const gap = checkPlatformGap(masked);
        if (gap) found.push(gap);
      }
      for (const f of found)
        results.push({ client: client.key, clientLabel: client.label, file: relPath, ...f });
    }
  }
}

// ── 输出 ────────────────────────────────────────────────────────────────
const byType = {};
const byClient = {};
for (const r of results) {
  byType[r.type] = (byType[r.type] || 0) + 1;
  byClient[r.clientLabel] = (byClient[r.clientLabel] || 0) + 1;
}

console.log(`扫描 ${scanned} 个页面/组件文件，命中 ${results.length} 条候选\n`);
console.log('按端：', byClient);
console.log('按类型：', byType, '\n');

const TYPE_LABEL = {
  S1: 'S1 疑似无数据源页面',
  S3: 'S3 疑似硬编码假数据',
  S4: 'S4 空实现函数',
  S5: 'S5 无处理函数控件',
  S6: 'S6 端间差异候选'
};
for (const t of ['S1', 'S3', 'S4', 'S5', 'S6']) {
  const rows = results.filter((r) => r.type === t);
  if (!rows.length) continue;
  console.log(`\n===== ${TYPE_LABEL[t]}（${rows.length}）=====`);
  for (const r of rows.slice(0, 40)) {
    console.log(`  [${r.client}] ${r.file}${r.line ? ':' + r.line : ''}\n      ${r.detail}`);
  }
  if (rows.length > 40) console.log(`  … 其余 ${rows.length - 40} 条见 JSON`);
}

const outPath = process.argv.includes('--json')
  ? process.argv[process.argv.indexOf('--json') + 1]
  : '.tmp/shell-scan-result.json';
fs.mkdirSync(path.dirname(outPath), { recursive: true });
fs.writeFileSync(
  outPath,
  JSON.stringify({ scanned, counts: { byType, byClient }, results }, null, 2),
  'utf8'
);
console.log(`\n明细已写 ${outPath}`);
