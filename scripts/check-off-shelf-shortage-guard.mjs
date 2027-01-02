#!/usr/bin/env node
/**
 * check-off-shelf-shortage-guard.mjs — 商户端商品下架（V677 off_shelf_at）缺货/低库存/滞销判据门禁
 *
 * 背景（V677 Muse 审查 P2 建议 + P1 #2/#3/#5 缺陷簇）：
 * `SkuOnShelf.isOnShelf` 只判 `sku_catalog.status=ACTIVE`（档案态），与商户端「单柜/全店下架」
 * （`device_sku_inventory.off_shelf_at`）正交。只做 `SkuOnShelf` 过滤的缺货、低库存、库存健康、
 * 滞销或货道建议方法，会把商户已主动下架的商品当成「缺货/滞销」继续催办、推送、给补货建议。
 *
 * 判据（方法体切片级，非整文件级——防「同文件别的方法有 isOffShelf」假绿）：
 *   凡 trade-service `src/main/java` 下方法体同时满足：
 *     ① 引用 `SkuOnShelf`（档案在架判据）
 *     ② 承担缺货/低库存/库存健康/滞销/在架过滤职责（命中 SHORTAGE_TOKENS）
 *   则该方法体切片内必须出现下架排除原语之一（OFF_SHELF_PRIMITIVES）：
 *     `.isOffShelf(` / `findOffShelfRowsByDeviceIds(` / `findOffShelfSkuIds(` / `offShelfKeys` / `offShelfSkus`
 *
 * 豁免（棘轮：只允许减少，豁免项消失或已自带下架原语 ⇒ 报「豁免陈旧」判红）：
 *   - `MerchantAnalyticsService#estimateStockoutLoss`：经营分析「缺货 N 种·估损」按柜群汇总口径，
 *     V677 P2 审查明确「分析视图残留进 backlog」，不属催办/补货待办链路，本期不改经营分析口径。
 *
 * 防假绿：
 *   - 扫描与判据全部在 maskComments 后的等长文本上进行（注释里的 `.isOffShelf(` 不算数，行号不变）；
 *     字符串字面量内容同样以空格填充（防字符串里的 `{`/`}` 干扰花括号配对）。
 *   - 扫描文件数与命中方法数下限 fail-closed，防目录改名/正则损坏导致 0 命中假绿。
 *
 *   node scripts/check-off-shelf-shortage-guard.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-off-shelf-shortage-guard]';

export const SCAN_DIR = 'services/trade-service/src/main/java';
export const MIN_JAVA_FILES = 800;
export const MIN_MATCHED_METHODS = 5;

/** 承担缺货/低库存/滞销/在架建议过滤职责的方法体信号（在剥注释后的代码上匹配） */
export const SHORTAGE_TOKENS = new RegExp(
  [
    'SkuStockLevel',
    'lowStock',
    'LowStock',
    'SlowMover',
    'slowMover',
    'STOCKOUT',
    'stockout',
    'Stockout',
    'shortage',
    'Shortage',
    'onlyOnShelf',
    'onShelfOnly'
  ].join('|')
);

/** 下架排除原语（柜×SKU 粒度标记位或其派生键集） */
export const OFF_SHELF_PRIMITIVES = new RegExp(
  [
    '\\.isOffShelf\\s*\\(',
    'findOffShelfRowsByDeviceIds\\s*\\(',
    'findOffShelfSkuIds\\s*\\(',
    'offShelfKeys\\b',
    'offShelfSkus\\b'
  ].join('|')
);

/** 显式窄豁免：key = `<SimpleClassName>#<methodName>`，value = 取舍依据（必填非空） */
export const EXEMPTIONS = new Map([
  [
    'MerchantAnalyticsService#estimateStockoutLoss',
    '经营分析「缺货 N 种·估损」柜群汇总口径：V677 P2 拍板分析视图残留进 backlog，不属催办/补货待办链路'
  ]
]);

/** 等长空格掩码注释与字符串/字符字面量内容，保持字节偏移与行号不变 */
export function maskJava(source) {
  return String(source)
    .replace(/\/\*[\s\S]*?\*\//g, (m) => ' '.repeat(m.length))
    .replace(/\/\/[^\n]*/g, (m) => ' '.repeat(m.length))
    .replace(/"(?:\\.|[^"\\])*"/g, (m) => `"${' '.repeat(m.length - 2)}"`)
    .replace(/'(?:\\.|[^'\\])*'/g, (m) => `'${' '.repeat(m.length - 2)}'`);
}

export function lineNumberAt(source, index) {
  let line = 1;
  for (let i = 0; i < index; i++) {
    if (source[i] === '\n') line++;
  }
  return line;
}

/** 抽取 Java 具名方法切片（花括号配平，基于已掩码源码） */
export function extractMethods(source) {
  const masked = maskJava(source);
  const out = [];
  const methodRe =
    /(?:public|private|protected)\s+(?:static\s+)?[\w<>\[\],.?]+\s+(\w+)\s*\([^;{}]*\)\s*(?:throws\s+[\w,.]+)?\s*\{/g;
  for (const match of masked.matchAll(methodRe)) {
    let depth = 1;
    let i = match.index + match[0].length;
    while (i < masked.length && depth > 0) {
      if (masked[i] === '{') depth++;
      else if (masked[i] === '}') depth--;
      i++;
    }
    out.push({
      name: match[1],
      line: lineNumberAt(source, match.index),
      body: masked.slice(match.index, i)
    });
  }
  return out;
}

export function isShortageSkuOnShelfSlice(body) {
  return /\bSkuOnShelf\b/.test(body) && SHORTAGE_TOKENS.test(body);
}

export function hasOffShelfPrimitive(body) {
  return OFF_SHELF_PRIMITIVES.test(body);
}

function simpleClassName(relPath) {
  const base = relPath.split('/').pop() || relPath;
  return base.replace(/\.java$/, '');
}

/**
 * 评估一组 `{ relPath, content }` Java 源文件。
 * 返回 `{ violations, staleExemptions, scannedFiles, matchedMethods }`（纯函数，不退出进程）。
 */
export function evaluateSources(files, exemptions = EXEMPTIONS) {
  const violations = [];
  const staleExemptions = [];
  const usedExemptions = new Set();
  let matchedMethods = 0;

  for (const { relPath, content } of files) {
    if (!relPath.endsWith('.java') || !relPath.includes('/src/main/java/')) continue;
    const cls = simpleClassName(relPath);
    for (const m of extractMethods(content)) {
      if (!isShortageSkuOnShelfSlice(m.body)) continue;
      matchedMethods++;
      const key = `${cls}#${m.name}`;
      const exemptReason = exemptions.get(key);
      if (exemptReason !== undefined) {
        if (!exemptReason || !String(exemptReason).trim()) {
          staleExemptions.push(`${key} 豁免理由为空（每条豁免必须写明取舍依据）`);
        }
        if (hasOffShelfPrimitive(m.body)) {
          staleExemptions.push(
            `${key} 已自带下架排除原语，豁免不再必要，请移出 EXEMPTIONS（棘轮只减不增）`
          );
        }
        usedExemptions.add(key);
        continue;
      }
      if (!hasOffShelfPrimitive(m.body)) {
        violations.push(
          `${relPath}:${m.line} ${key} 引用 SkuOnShelf 做缺货/低库存/滞销判定，但方法体内无下架排除原语` +
            `（须含 .isOffShelf( / findOffShelfRowsByDeviceIds( / findOffShelfSkuIds( / offShelfKeys / offShelfSkus）`
        );
      }
    }
  }

  for (const key of exemptions.keys()) {
    if (!usedExemptions.has(key)) {
      staleExemptions.push(
        `${key} 未再命中门禁判据（方法已删除/改名或不再承担该职责），请移出 EXEMPTIONS`
      );
    }
  }

  return { violations, staleExemptions, scannedFiles: files.length, matchedMethods };
}

function walkJava(dir, depth = 0) {
  if (depth > 10 || !existsSync(dir)) return [];
  const out = [];
  for (const e of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, e.name);
    if (e.isDirectory()) out.push(...walkJava(p, depth + 1));
    else if (e.name.endsWith('.java')) out.push(p);
  }
  return out;
}

export function scanRepository(repoRoot = root) {
  const absDir = join(repoRoot, SCAN_DIR);
  const paths = walkJava(absDir);
  const files = paths.map((p) => ({
    relPath: relative(repoRoot, p).replace(/\\/g, '/'),
    content: readFileSync(p, 'utf8')
  }));
  return evaluateSources(files);
}

export function formatReport(result) {
  const lines = [];
  if (result.scannedFiles < MIN_JAVA_FILES) {
    lines.push(
      `扫描 Java 文件数 ${result.scannedFiles} < 下限 ${MIN_JAVA_FILES}（扫描面塌了，fail-closed）`
    );
  }
  if (result.matchedMethods < MIN_MATCHED_METHODS) {
    lines.push(
      `命中受检方法数 ${result.matchedMethods} < 下限 ${MIN_MATCHED_METHODS}（判据失效或漏扫，fail-closed）`
    );
  }
  for (const v of result.violations) lines.push(v);
  for (const s of result.staleExemptions) lines.push(`豁免问题：${s}`);
  return lines;
}

function main() {
  const result = scanRepository(root);
  const problems = formatReport(result);
  if (problems.length > 0) {
    for (const p of problems) console.error(`${TAG} FAIL: ${p}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK: 扫描 ${result.scannedFiles} 个 Java 文件，${result.matchedMethods} 个 SkuOnShelf 缺货/低库存/滞销方法均处理下架标记（豁免 ${EXEMPTIONS.size} 项）`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main();
}
