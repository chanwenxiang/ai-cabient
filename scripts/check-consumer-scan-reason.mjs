#!/usr/bin/env node
/**
 * 门禁：消费者小程序**扫码必须保留失败原因**（禁止 `safeScanCode`）。
 *
 * 🔴 缺陷类（2026-12-10 消费者小程序审查 P2-6）：
 * `safeScanCode()` 是「只取码文本」的兼容旧包装，它把 `cancel / denied / failed / unsupported`
 * 四种终态全部压成 `null`。调用方因此**无法区分**「用户主动取消」与「相机权限被拒」，
 * 只能弹一句「扫码取消或失败」——权限被拒的用户没有任何自救路径（去设置 / 改手动输入）。
 * 正确形态是 `safeScanCodeWithReason()` + `scanCodeErrorMessage()`（两者都已有单测）。
 *
 * 判据（对**去注释后**的源码执行——注释里写满正确做法但代码没改是最常见的假绿）：
 *   1. `clients/consumer-mp/src/**` 的 `.vue` / `.ts`（排除 `*.test.ts`）里不得出现
 *      标识符 `safeScanCode`（`\b` 词边界：`safeScanCodeWithReason` 不算命中）；
 *   2. 防空转锚点：全树必须至少出现一次 `safeScanCodeWithReason`（判据退化即红）；
 *   3. 防空转锚点：扫描到的文件数 < {@link MIN_FILES} 即红（路径表达式失效会变成恒绿）。
 *
 * 范围外：`packages/shared-uni/src/safe-uni-call.ts` 是 `safeScanCode` 的**定义处**
 * （保留兼容旧调用方），本门禁只管消费者小程序的调用侧。
 *
 * 用法：node scripts/check-consumer-scan-reason.mjs
 * 负向夹具：scripts/check-consumer-scan-reason.test.mjs
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-consumer-scan-reason]';
const SCAN_DIR = join('clients', 'consumer-mp', 'src');
const MIN_FILES = 50;
/** 词边界：`safeScanCodeWithReason` 里 `safeScanCode` 后面跟单词字符，不会命中。 */
const FORBIDDEN_RE = /\bsafeScanCode\b/g;
const _REQUIRED_RE = /\bsafeScanCodeWithReason\b/;

/** 抹掉注释（保留行号），字符串原样保留。 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  let state = 'code';
  while (i < src.length) {
    const c = src[i];
    const d = src[i + 1];
    if (state === 'code') {
      if (c === '/' && d === '/') {
        state = 'line';
        out += '  ';
        i += 2;
        continue;
      }
      if (c === '/' && d === '*') {
        state = 'block';
        out += '  ';
        i += 2;
        continue;
      }
      // .vue 模板区的 HTML 注释：一并抹掉，避免注释里的旧写法造成假红
      if (c === '<' && src.startsWith('<!--', i)) {
        state = 'html';
        out += '    ';
        i += 4;
        continue;
      }
      if (c === "'" || c === '"' || c === '`') {
        state = c;
        out += c;
        i += 1;
        continue;
      }
      out += c;
      i += 1;
      continue;
    }
    if (state === 'line') {
      if (c === '\n') {
        state = 'code';
        out += '\n';
      } else {
        out += ' ';
      }
      i += 1;
      continue;
    }
    if (state === 'block') {
      if (c === '*' && d === '/') {
        state = 'code';
        out += '  ';
        i += 2;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    if (state === 'html') {
      if (c === '-' && d === '-' && src[i + 2] === '>') {
        state = 'code';
        out += '   ';
        i += 3;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    // 字符串态
    if (c === '\\') {
      out += c + (d ?? '');
      i += 2;
      continue;
    }
    if (c === state) {
      state = 'code';
    }
    out += c;
    i += 1;
  }
  return out;
}

/**
 * 纯判据：entries = [{ rel, source }]（调用方负责只传扫描范围内的文件）。
 * @returns {{ failures: string[], scanned: number, reasonUsages: number }}
 */
export function checkScanReason(entries) {
  const failures = [];
  let reasonUsages = 0;

  for (const { rel, source } of entries) {
    const masked = maskComments(String(source));
    reasonUsages += (masked.match(/\bsafeScanCodeWithReason\b/g) || []).length;
    for (const m of masked.matchAll(FORBIDDEN_RE)) {
      const line = masked.slice(0, m.index).split('\n').length;
      const text = String(source).split('\n')[line - 1]?.trim() || '';
      failures.push(
        `${rel}:${line} 仍在用 safeScanCode（丢失败原因）⇒ 必须用 safeScanCodeWithReason + scanCodeErrorMessage：${text}`
      );
    }
  }

  if (entries.length < MIN_FILES) {
    failures.push(
      `扫描到的文件数 ${entries.length} < ${MIN_FILES}：路径表达式可能已失效（防空转）`
    );
  }
  if (reasonUsages === 0) {
    failures.push(
      '全树找不到 safeScanCodeWithReason：判据已退化（要么没人用带原因的扫码，要么文件被移走）'
    );
  }

  return { failures, scanned: entries.length, reasonUsages };
}

function walk(dir, out = []) {
  let entries;
  try {
    entries = readdirSync(dir);
  } catch {
    return out;
  }
  for (const name of entries) {
    const full = join(dir, name);
    const st = statSync(full);
    if (st.isDirectory()) {
      if (name === 'node_modules' || name === 'dist') continue;
      walk(full, out);
      continue;
    }
    if (!/\.(vue|ts)$/.test(name)) continue;
    if (/\.(test|spec)\.ts$/.test(name)) continue;
    out.push(full);
  }
  return out;
}

function main() {
  const dir = join(ROOT, SCAN_DIR);
  const files = walk(dir);
  const entries = files.map((full) => ({
    rel: relative(ROOT, full).replaceAll('\\', '/'),
    source: readFileSync(full, 'utf8')
  }));
  const { failures, scanned, reasonUsages } = checkScanReason(entries);

  if (failures.length > 0) {
    console.error(`${TAG} FAIL：`);
    for (const f of failures) console.error(`  - ${f}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${scanned} 个文件零 safeScanCode（丢原因）调用；safeScanCodeWithReason 命中 ${reasonUsages} 处`
  );
}

if (process.argv[1] && process.argv[1].endsWith('check-consumer-scan-reason.mjs')) {
  main();
}
