#!/usr/bin/env node
/**
 * 门禁：审计门禁不得接受环境变量改扫描根（中危 66 同族，2026-12-30）。
 *
 * 背景：check-shared-types-consistency 此前 `process.env.GATE_ROOT` 可把
 * 扫描根改指假树，CI 里设一个环境变量即可让门禁对空树报绿；同族形态在
 * money-guard / bill-download / refund-propagation 三个门禁里各有一份，
 * 2026-12-30 一并清掉。本门禁防复发：scripts 下 check-*.mjs（非夹具）
 * 代码里出现 process.env.<*ROOT*> 或 process.env['<*ROOT*>'] 即红。
 * 夹具注入沙箱走 evaluate(root) 纯函数参数，不走环境变量。
 *
 * fail-closed：扫到的 check-*.mjs 低于下限即红（扫描面塌陷不假绿）。
 * 注释与字符串先掩掉：注释里写「不接受 GATE_ROOT」不算违规。
 *
 *   node scripts/check-gate-root-env-ban.mjs
 * 夹具：scripts/check-gate-root-env-ban.test.mjs
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-gate-root-env-ban]';
export const MIN_GATE_FILES = 100;

/**
 * 掩掉注释（等长，保行号）；CRLF 先归一。keepStrings=false 时连字符串/
 * 模板串字面量一并掩掉（点形态判据用）；keepStrings=true 时保留字符串
 * 内容（方括号形态的键在字符串里，必须保留才能判，但注释仍掩——否则
 * 注释里举例的方括号写法会被自己的判据咬中，2026-12-30 自咬实证）。
 */
export function maskCode(src, { keepStrings = false } = {}) {
  const s = String(src).replace(/\r\n?/g, '\n');
  const out = s.split('');
  let state = 'code';
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    const n = s[i + 1];
    if (state === 'code') {
      if (c === '/' && n === '/') {
        out[i] = out[i + 1] = ' ';
        state = 'line';
        i++;
      } else if (c === '/' && n === '*') {
        out[i] = out[i + 1] = ' ';
        state = 'block';
        i++;
      } else if (c === '"' || c === "'" || c === '`') {
        state = c;
        if (!keepStrings) out[i] = ' ';
      }
    } else if (state === 'line') {
      if (c === '\n') state = 'code';
      else out[i] = ' ';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out[i] = out[i + 1] = ' ';
        state = 'code';
        i++;
      } else if (c !== '\n') out[i] = ' ';
    } else {
      // 字符串/模板串
      if (c === '\\') {
        if (!keepStrings) {
          out[i] = ' ';
          if (i + 1 < s.length && s[i + 1] !== '\n') out[i + 1] = ' ';
        }
        i++;
      } else if (c === state) {
        if (!keepStrings) out[i] = ' ';
        state = 'code';
      } else if (c === '\n' && state !== '`') {
        state = 'code';
      } else if (c !== '\n' && !keepStrings) out[i] = ' ';
    }
  }
  return out.join('');
}

/** 纯判定：files 为 { 相对路径: 源码 }，返回问题清单（空 = 绿）。 */
export function evaluate(files, opts = {}) {
  const minFiles = opts.minFiles ?? MIN_GATE_FILES;
  const problems = [];
  const names = Object.keys(files).sort();
  if (names.length < minFiles) {
    problems.push(
      `只扫到 ${names.length} 个 check-*.mjs（< ${minFiles}）——扫描面塌陷，零命中是假绿`
    );
  }
  for (const rel of names) {
    const raw = String(files[rel]).replace(/\r\n?/g, '\n');
    // 方括号形态：键在字符串里，掩注释、留字符串后判（注释里举例不算违规，
    // 真代码方括号改根仍红——判据未放宽，只修注释假阳性）
    const codeKeepStrings = maskCode(raw, { keepStrings: true });
    for (const m of codeKeepStrings.matchAll(
      /process\.env\[\s*['"]([A-Za-z0-9_]*ROOT[A-Za-z0-9_]*)['"]\s*\]/g
    )) {
      const line = codeKeepStrings.slice(0, m.index).split('\n').length;
      problems.push(
        `${rel}:${line} process.env['${m[1]}'] 环境变量改扫描根——扫描根须固定仓根，夹具走 evaluate(root) 注入`
      );
    }
    const code = maskCode(raw);
    for (const m of code.matchAll(/process\.env\.([A-Za-z0-9_]*ROOT[A-Za-z0-9_]*)\b/g)) {
      const line = code.slice(0, m.index).split('\n').length;
      problems.push(
        `${rel}:${line} process.env.${m[1]} 环境变量改扫描根——扫描根须固定仓根，夹具走 evaluate(root) 注入`
      );
    }
  }
  return problems;
}

function walk(dir, out = []) {
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      if (name === 'node_modules') continue;
      walk(full, out);
    } else if (/^check-.*\.mjs$/.test(name) && !name.endsWith('.test.mjs')) out.push(full);
  }
  return out;
}

function main() {
  const scriptsDir = join(ROOT, 'scripts');
  let files;
  try {
    files = {};
    for (const full of walk(scriptsDir)) {
      files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
    }
  } catch (e) {
    console.error(`${TAG} FAIL：扫不到 scripts（${e.message}），fail-closed`);
    process.exit(1);
  }
  const problems = evaluate(files);
  if (problems.length) {
    console.error(`${TAG} FAIL：\n  ${problems.join('\n  ')}`);
    process.exit(1);
  }
  console.log(`${TAG} OK：${Object.keys(files).length} 个门禁均不接受环境变量改扫描根`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
