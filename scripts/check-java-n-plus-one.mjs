#!/usr/bin/env node
/**
 * 门禁：N+1 循环内单条查询检测（Java 后端）
 *
 * 背景：java-batch-query-safety 只查返回值安全（Map.of 空分支 / toMap 缺合并函数），
 * 不查 N+1 本身——命名盲区。AdCampaignService 曾在循环内逐条 assetRepository.findById，
 * ReplenishmentService 本轮也刚优化过同类问题，说明这是 recurring 性能反模式。
 *
 * 判据（先剥离注释与字符串，避免字面量/注释里的反例让门禁假红）：
 *   在「循环/逐条处理块」内出现 Repository/Mapper/Dao 的单条查询调用
 *   → 命中。循环块 = for(...) / .forEach(...) / .stream()...(map|flatMap|filter|peek)(...)
 *   单条查询 = .findById( / .findOne( / .getById( / .selectById(
 *
 * 误报豁免：scripts/.java-n-plus-one-allowlist.txt（每行 file:line，# 开头注释）
 *
 * 用法：
 *   node scripts/check-java-n-plus-one.mjs            # 门禁：命中即 exit 1
 *   node scripts/check-java-n-plus-one.mjs --dry-run  # 摸底：只输出不退出
 *   node scripts/check-java-n-plus-one.mjs --self-test # 内嵌正/负例验证判据
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-java-n-plus-one]';
const ALLOWLIST_PATH = join(ROOT, 'scripts', '.java-n-plus-one-allowlist.txt');

const SCAN_ROOTS = ['services', 'edge'].map((d) => join(ROOT, d));
const SKIP_DIRS = new Set(['node_modules', '.git', 'dist', 'target', '.tmp', 'test']);

/** 单条查询调用特征（方法名） */
const SINGLE_QUERY_RE = /\.(findById|findOne|getById|selectById)\s*\(/g;
/** 循环/逐条处理入口特征 */
const LOOP_OPENERS = [
  { re: /\bfor\s*\(/g, kind: 'for' },
  { re: /\.forEach\s*\(/g, kind: 'forEach' },
  { re: /\.stream\s*\(\s*\)\s*\.(?:map|flatMap|filter|peek|forEach)\s*\(/g, kind: 'stream' },
  { re: /\.iterator\s*\(\s*\)\s*\./g, kind: 'iterator' }
];

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

function walk(dir, out = []) {
  let entries;
  try {
    entries = readdirSync(dir, { withFileTypes: true });
  } catch {
    return out;
  }
  for (const e of entries) {
    if (SKIP_DIRS.has(e.name)) continue;
    const p = join(dir, e.name);
    if (e.isDirectory()) walk(p, out);
    else if (e.name.endsWith('.java')) out.push(p);
  }
  return out;
}

/** 剥离行注释、块注释、字符串与字符字面量（用空格占位，保留换行/长度） */
function stripCommentsAndStrings(src) {
  let out = '';
  let i = 0;
  const n = src.length;
  while (i < n) {
    const c = src[i];
    const c2 = src[i + 1];
    if (c === '/' && c2 === '/') {
      while (i < n && src[i] !== '\n') {
        out += ' ';
        i++;
      }
    } else if (c === '/' && c2 === '*') {
      out += '  ';
      i += 2;
      while (i < n && !(src[i] === '*' && src[i + 1] === '/')) {
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < n) {
        out += '  ';
        i += 2;
      }
    } else if (c === '"' || c === "'") {
      const quote = c;
      out += ' ';
      i++;
      while (i < n && src[i] !== quote) {
        if (src[i] === '\\' && i + 1 < n) {
          out += '  ';
          i += 2;
        } else {
          out += src[i] === '\n' ? '\n' : ' ';
          i++;
        }
      }
      if (i < n) {
        out += ' ';
        i++;
      }
    } else {
      out += c;
      i++;
    }
  }
  return out;
}

/** 找 openPos 处 '(' 对应的 ')'，返回位置；找不到返回 -1 */
function matchParen(src, openPos) {
  let depth = 0;
  let i = openPos;
  while (i < src.length) {
    if (src[i] === '(') depth++;
    else if (src[i] === ')') {
      depth--;
      if (depth === 0) return i;
    }
    i++;
  }
  return -1;
}

/** 找 openPos 处 '{' 对应的 '}'，返回 } 之后的位置 */
function matchBrace(src, openPos) {
  let depth = 1;
  let i = openPos + 1;
  while (i < src.length && depth > 0) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}') depth--;
    i++;
  }
  return i;
}

/** 找所有循环/逐条处理块范围 [start, end)
 *  for:  for(...) 后的 {} 块或到 ;
 *  方法调用(forEach/map/flatMap/...): lambda 体在 () 内，范围到匹配的 )
 */
function findLoopBlocks(src) {
  const blocks = [];
  for (const { re, kind } of LOOP_OPENERS) {
    re.lastIndex = 0;
    let m;
    while ((m = re.exec(src)) !== null) {
      const parenPos = m.index + m[0].length - 1; // 指向 opener 末尾的 '('
      if (parenPos < 0 || src[parenPos] !== '(') continue;
      const closeParen = matchParen(src, parenPos);
      if (closeParen === -1) continue;
      let end;
      if (kind === 'for') {
        let j = closeParen + 1;
        while (j < src.length && /\s/.test(src[j])) j++;
        if (src[j] === '{') {
          end = matchBrace(src, j);
        } else {
          let k = j;
          while (k < src.length && src[k] !== ';') k++;
          end = k + 1;
        }
      } else {
        end = closeParen;
      }
      blocks.push({ start: m.index, end, kind });
    }
  }
  return blocks;
}

/** 加载白名单：file:line 集合 */
function loadAllowlist() {
  const set = new Set();
  if (!existsSync(ALLOWLIST_PATH)) return set;
  const lines = readFileSync(ALLOWLIST_PATH, 'utf8').split(/\r?\n/);
  for (const line of lines) {
    const t = line.trim();
    if (!t || t.startsWith('#')) continue;
    set.add(t);
  }
  return set;
}

function rel(p) {
  return p.slice(ROOT.length + 1).replace(/\\/g, '/');
}

/** 主扫描 */
function scan(dryRun = false) {
  const allowlist = loadAllowlist();
  const files = [];
  for (const root of SCAN_ROOTS) {
    if (!existsSync(root)) continue;
    walk(root, files);
  }
  // 只扫 main 源码，不扫 test
  const javaFiles = files.filter((f) => f.includes(`${sep}main${sep}`) || f.includes('/main/'));

  const hits = [];
  for (const file of javaFiles) {
    const raw = readFileSync(file, 'utf8');
    const src = stripCommentsAndStrings(raw);
    const blocks = findLoopBlocks(src);
    if (blocks.length === 0) continue;
    // 找所有单条查询调用
    SINGLE_QUERY_RE.lastIndex = 0;
    let m;
    while ((m = SINGLE_QUERY_RE.exec(src)) !== null) {
      const qpos = m.index;
      const inBlock = blocks.some((b) => qpos >= b.start && qpos < b.end);
      if (!inBlock) continue;
      // 算行号（1-based）
      const line = raw.slice(0, qpos).split('\n').length;
      const key = `${rel(file)}:${line}`;
      if (allowlist.has(key)) continue;
      // 取上下文行
      const codeLine = raw.split('\n')[line - 1].trim();
      hits.push({ file: rel(file), line, method: m[1], code: codeLine.slice(0, 120) });
    }
  }
  return hits;
}

const sep = process.platform === 'win32' ? '\\' : '/';

function selfTest() {
  const cases = [
    {
      name: 'for 循环内 findById = 命中',
      src: `for (Item i : items) {\n  Asset a = repo.findById(i.getId());\n}`,
      expect: 1
    },
    {
      name: 'forEach 内 findById = 命中',
      src: `items.forEach(it -> {\n  Asset a = repo.findById(it.getId());\n});`,
      expect: 1
    },
    {
      name: 'stream map 内 findById = 命中',
      src: `items.stream().map(it -> repo.findById(it.getId()));`,
      expect: 1
    },
    {
      name: '循环外 findById = 不命中',
      src: `Asset a = repo.findById(id);\nfor (Item i : items) { process(i); }`,
      expect: 0
    },
    {
      name: '注释里的 findById = 不命中',
      src: `for (Item i : items) {\n  // repo.findById(i.getId())\n  process(i);\n}`,
      expect: 0
    },
    {
      name: '字符串里的 findById = 不命中',
      src: `for (Item i : items) {\n  log.info("findById test");\n}`,
      expect: 0
    }
  ];
  let pass = 0,
    fail_ = 0;
  for (const c of cases) {
    const src = stripCommentsAndStrings(c.src);
    const blocks = findLoopBlocks(src);
    let count = 0;
    SINGLE_QUERY_RE.lastIndex = 0;
    let m;
    while ((m = SINGLE_QUERY_RE.exec(src)) !== null) {
      if (blocks.some((b) => m.index >= b.start && m.index < b.end)) count++;
    }
    if (count === c.expect) {
      pass++;
      console.log(`  ok  ${c.name}`);
    } else {
      fail_++;
      console.error(`  FAIL ${c.name}: expect=${c.expect} got=${count}`);
    }
  }
  console.log(`${TAG} self-test: ${pass} passed, ${fail_} failed`);
  if (fail_ > 0) process.exit(1);
}

function main() {
  const args = process.argv.slice(2);
  if (args.includes('--self-test')) {
    selfTest();
    return;
  }
  const dryRun = args.includes('--dry-run');
  const hits = scan(dryRun);
  if (hits.length === 0) {
    console.log(`${TAG} OK: 0 hits`);
    return;
  }
  for (const h of hits) {
    console.log(
      `${TAG} ${dryRun ? '[dry-run]' : 'HIT'} ${h.file}:${h.line} .${h.method}  ${h.code}`
    );
  }
  console.log(
    `${TAG} ${dryRun ? 'dry-run' : 'FAIL'}: ${hits.length} hit(s)${dryRun ? '' : ' — 修复或在 scripts/.java-n-plus-one-allowlist.txt 登记 file:line 豁免'}`
  );
  if (!dryRun) process.exit(1);
}

main();
