#!/usr/bin/env node
/**
 * check-bulk-edit-script-safety.mjs — Node 批量修代码脚本的安全约束
 *
 * 背景（第二轮 lint 脚本事故暴露）：一个 ESLint API 批量修 .mjs 脚本的 Node 工具，
 * 用正则替换未使用变量名时**没跳过 import 语句行**，把
 *   import { statSync } from 'node:fs' 改成了 import { _statSync } from 'node:fs'
 * 直接搞挂了 6 个门禁（SyntaxError: 导入不存在的 _statSync）。
 *
 * 本门禁扫 scripts/ 目录下所有自己就是批量修代码的 .mjs / .cjs / .js 脚本：
 *   - 含 replace() 或 replaceAll() + 正则（批量文本替换）
 *   - 且**没有** skip import 行的守卫（import / require 开头）
 * 发现即 FAIL —— 任何批量修改代码的脚本都必须跳过 import 行。
 *
 * node scripts/check-bulk-edit-script-safety.mjs
 * node scripts/check-bulk-edit-script-safety.mjs --self-test
 */
import { existsSync, mkdirSync, writeFileSync, rmSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-bulk-edit-script-safety]';

const _SCAN_DIRS = ['scripts'];

/** 批量替换可疑 pattern —— 同时出现 replace + 正则 flag (g) 或 replaceAll */
const REPLACE_CALL_RE = /\.(?:replace|replaceAll)\s*\(/g;

/** 多文件遍历特征 —— 真正批量修代码的脚本必然循环多个文件路径 */
const MULTI_FILE_HINTS = [
  /glob\s*\(|fast-glob|globby/, // glob 库
  /readdirSync|readdir\s*\(|fs\.readdir/, // 目录遍历
  /\.map\s*\(\s*.*join\(|files\s*\.forEach/, // 对文件列表 forEach
  /for\s*\(.*of\s+\w*Files|for\s*\(.*in\s+\w*Files/ // for...of 遍历文件
];

const IMPORT_GUARD_HINTS = [
  /\bskipImport\b/,
  /\bskipImportLines\b/,
  /\bpreserveImport\b/,
  /\bguardImport\b/,
  /\bIMPORT_LINE\b/,
  /import\s*\).*continue|continue.*import/,
  /\bstartsWith\s*\([^)]*['"]import/
];

function _walk(dir, depth = 0) {
  if (depth > 8) return [];
  const out = [];
  let entries;
  try {
    entries = readdirSync(dir, { withFileTypes: true });
  } catch {
    return out;
  }
  for (const e of entries) {
    const p = join(dir, e.name);
    if (e.isDirectory()) out.push(..._walk(p, depth + 1));
    else if (
      /\.(mjs|cjs|js)$/.test(e.name) &&
      !e.name.endsWith('.test.mjs') &&
      !e.name.endsWith('.test.js')
    ) {
      // 只检查名字暗示"修代码/打补丁/迁移"的脚本 —— 这些才会重演 lint 事故
      const lname = e.name.toLowerCase();
      const isDangerousScript =
        /(fix|patch|migrate|bulk[-_]?edit|batch[-_]?edit|transform|inject[-_]env)/.test(lname);
      if (isDangerousScript) out.push(p);
    }
  }
  return out;
}

function checkOneFile(filePath) {
  const content = readFileSync(filePath, 'utf-8');

  const hits = [];

  // 五条件缺一不可 —— 真正危险的批量修代码脚本必然同时具备：
  //  1. 读文件    2. replace/正则替换    3. 写文件    4. 遍历多文件
  //  5. 目标文件是 JS/TS 源码（CSS/JSON/Vue 无 import 概念，replace 它们不会搞砸 import）
  const hasFileRead = /readFileSync|readFile\(|fs\.readFile/.test(content);
  const hasFileWrite = /writeFileSync|writeFile\(|fs\.writeFile|fs\.promises\.writeFile/.test(
    content
  );
  REPLACE_CALL_RE.lastIndex = 0;
  const replaceLines = new Set();
  for (const m of content.matchAll(REPLACE_CALL_RE)) {
    const lineNo = content.slice(0, m.index).split('\n').length;
    replaceLines.add(lineNo);
  }
  const hasMultiFile = MULTI_FILE_HINTS.some((re) => re.test(content));

  // 关键：脚本目标是 JS/TS 源码（有 import 概念），不是 CSS/JSON/Vue
  const targetsJsSource =
    /\.m?js['"]|\.mjs['"]|\.ts['"]|\.jsx['"]|\.tsx['"]/i.test(content) &&
    !/\.css['"]|\.json['"]|\.vue['"]|\.scss['"]/.test(
      content.replace(/\.m?js['"]|\.mjs['"]|\.ts['"]|\.jsx['"]|\.tsx['"]/gi, '')
    );

  // 不满足五条件 → 不是危险脚本 → 不关心
  if (!hasFileRead || !hasFileWrite || replaceLines.size === 0 || !hasMultiFile || !targetsJsSource)
    return hits;

  // 检查有没有 skip import 的守卫
  const hasImportGuard = IMPORT_GUARD_HINTS.some((re) => re.test(content));
  if (hasImportGuard) return hits; // 有守卫 = OK

  for (const lineNo of replaceLines) {
    hits.push({ line: lineNo });
  }

  return hits;
}

function run() {
  let totalScripts = 0;
  const failures = [];

  for (const scanDir of _SCAN_DIRS) {
    const dirPath = join(root, scanDir);
    if (!existsSync(dirPath)) continue;

    const scripts = _walk(dirPath);
    for (const f of scripts) {
      totalScripts++;
      const rel = f.replace(root, '').replace(/^[\\/]/, '');
      const hits = checkOneFile(f);
      if (hits.length > 0) {
        for (const h of hits) failures.push(`${rel}:${h.line} 批量 replace 但无 skip import 守卫`);
      }
    }
  }

  console.log(
    `${TAG} 扫描 ${totalScripts} 个 .mjs/.cjs/.js 脚本（四条件：read+replace+write+遍历多文件）`
  );

  if (failures.length > 0) {
    console.error(`${TAG} FAIL：发现 ${failures.length} 处批量修代码脚本缺 import 守卫：`);
    for (const f of failures) console.error(`  - ${f}`);
    console.error(
      `${TAG} 修法：在 replace 前加 if (lines[i].startsWith('import ')) continue; 守卫`
    );
    process.exit(1);
  }

  console.log(`${TAG} OK：所有批量修代码脚本均有 import 守卫`);
  process.exit(0);
}

// -- Self-Test -------------------------------------------------------------
function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-bulk-edit');
  mkdirSync(tmpDir, { recursive: true });

  const fixtures = [
    [
      'BadScript.mjs',
      [
        'import { readFileSync, writeFileSync, readdirSync } from "node:fs";',
        'function fixDir(dir) {',
        '  const files = readdirSync(dir).filter(f => f.endsWith(".mjs"));',
        '  for (const file of files) {',
        '    let c = readFileSync(dir + "/" + file, "utf-8");',
        '    c = c.replace(/statSync/g, "_statSync");',
        '    writeFileSync(dir + "/" + file, c);',
        '  }',
        '}'
      ].join('\n'),
      1,
      '批量 replace + read + write + 遍历多 JS 文件，但没 skip import 行，应被抓'
    ],
    [
      'GoodScript.mjs',
      [
        'import { readFileSync, writeFileSync, readdirSync } from "node:fs";',
        'function fixDir(dir) {',
        '  const files = readdirSync(dir).filter(f => f.endsWith(".mjs"));',
        '  for (const file of files) {',
        '    let c = readFileSync(dir + "/" + file, "utf-8");',
        '    const lines = c.split("\\n");',
        '    for (const i in lines) {',
        '      if (lines[i].startsWith("import ")) continue;',
        '      lines[i] = lines[i].replace(/statSync/g, "_statSync");',
        '    }',
        '    writeFileSync(dir + "/" + file, lines.join("\\n"));',
        '  }',
        '}'
      ].join('\n'),
      0,
      '有 import 守卫应无命中'
    ]
  ];

  let pass = 0,
    fail = 0;
  for (const [path, content, expectHit, desc] of fixtures) {
    const f = join(tmpDir, path);
    writeFileSync(f, content);
    const hits = checkOneFile(f);
    const got = hits.length;
    if (got === expectHit) {
      console.log(`  ✓ ${path}: ${desc}`);
      pass++;
    } else {
      console.error(`  ✗ ${path}: ${desc} — expected ${expectHit}, got ${got}`);
      fail++;
    }
  }

  try {
    rmSync(tmpDir, { recursive: true, force: true });
  } catch {}
  console.log(`${TAG} 自检结束：${pass}/${pass + fail} 通过`);
  process.exit(fail === 0 ? 0 : 1);
}

// 仅在直接执行时跑主链：被夹具 import 时不得顺手扫全树
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.includes('--self-test') || process.argv.includes('--selftest')) {
    selfTest();
  } else {
    run();
  }
}

export { run as checkBulkEditScriptSafety, checkOneFile };
