#!/usr/bin/env node
/**
 * check-dto-rate-nullable.mjs — DTO 里 rate/ratio 字段必须用包装类型（Double / BigDecimal）
 *
 * 背景（第二轮 P2-1 暴露）：AdminStatsDto / SlaRealtimeDto / AdminOpsDailyDto
 * 三个 DTO 里 doorSuccessRate24h / recognitionAutoRate24h / disputeRate 等字段用了 double
 * 不可空。当分母为 0 时，Service 层不得不硬返回 1.0（虚报识别率 100%），
 * 修起来要动 DTO + 3 个 Service + 前端类型声明（double -> Double 连锁）。
 *
 * 本门禁扫 services 下的 domain/ 与 dto/ 目录内所有 .java 的字段声明
 * （排除方法体里的局部变量、排除方法返回类型），抓以下 pattern：
 *
 *   (public|private|protected) (static|final)? double \w*(Rate|Ratio|SuccessRate|...) ;
 *
 * 发现即 FAIL。修复：改成 Double / BigDecimal，Service 层分母为 0 时返回 null。
 *
 * node scripts/check-dto-rate-nullable.mjs
 * node scripts/check-dto-rate-nullable.mjs --self-test
 */
import { existsSync, mkdirSync, writeFileSync, rmSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-dto-rate-nullable]';

// -- 可空 DTO 根目录（只扫 domain/dto 两层，排除 test） --------------------
const SCAN_DIRS = [
  'services/trade-service/src/main/java',
  'services/payment-service/src/main/java',
  'services/identity-service/src/main/java'
];

/** rate/ratio 家族 — 字段名后缀（大小写敏感，避免误抓 rateLimit 等） */
const RATE_SUFFIX_RE =
  '(Rate|Ratio|SuccessRate|FailRate|RecognitionRate|DisputeRate|CompletionRate|ConversionRate|OnlineRate|ReuseRate)\\w*';

/**
 * 字段声明正则：访问修饰符 + 可选修饰 + 类型 + 变量名 + 分号
 * 关键：字段声明一定以分号结尾、不带括号（排除方法返回类型）、
 *       不带赋值号（排除局部变量）。
 */
const FIELD_DECL_RE = new RegExp(
  `^\\s*(?:(?:public|private|protected)\\s+)?(?:(?:static|final|volatile|transient)\\s+)*double\\s+\\w*${RATE_SUFFIX_RE}\\s*;`,
  'gm'
);

/**
 * 允许清单——登记确实不该改的字段（极少场景）
 * { file, field, reason } 格式
 */
const ALLOW_LISTED = [];

function walk(dir, depth = 0) {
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
    if (e.isDirectory()) out.push(...walk(p, depth + 1));
    else if (e.name.endsWith('.java')) out.push(p);
  }
  return out;
}

function isDtoPath(p) {
  return /[\\/](?:domain|dto|model)[\\/]/.test(p) && !/[\\/]test[\\/]/.test(p);
}

function checkOneFile(filePath) {
  const rel = filePath.replace(root, '').replace(/^[\\/]/, '');
  const content = readFileSync(filePath, 'utf-8');

  // 屏蔽注释：块注释 /*...*/ 和行注释 //... 里的示例代码不应误命中
  const masked = content
    .replace(/\/\*[\s\S]*?\*\//g, (m) => ' '.repeat(m.length))
    .replace(/\/\/.*$/gm, (m) => ' '.repeat(m.length));

  const hits = [];
  FIELD_DECL_RE.lastIndex = 0;
  for (const m of masked.matchAll(FIELD_DECL_RE)) {
    const varMatch = m[0].match(/double\s+(\w+)/);
    const fieldName = varMatch ? varMatch[1] : '(unknown)';

    const allowed = ALLOW_LISTED.find((a) => a.file === rel && a.field === fieldName);
    if (allowed) {
      console.log(`${TAG}   allowlisted ${rel}#${fieldName} — ${allowed.reason}`);
      continue;
    }

    const lineNo = content.slice(0, m.index).split('\n').length;
    hits.push({ line: lineNo, field: fieldName });
  }
  return hits;
}

/**
 * 扫描面下限：2026-12-11 实测 trade-service 命中 209 个 DTO 文件（另两个服务目录尚未建）。
 * 低于该值说明遍历/目录改名/权限出了问题，必须判红 ——「0 文件 0 违规 = OK」是假绿
 *（与 check-java-batch-query-safety 的 MIN_JAVA_FILES 同口径）。
 */
const MIN_DTO_FILES = 150;

export function scanFloorError(total) {
  return total < MIN_DTO_FILES
    ? `只扫到 ${total} 个 DTO 文件（<${MIN_DTO_FILES}）——扫描面塌了（目录改名/权限/遍历失败），门禁不能算数`
    : null;
}

function run() {
  let total = 0;
  const failures = [];

  for (const scanDir of SCAN_DIRS) {
    const dirPath = join(root, scanDir);
    if (!existsSync(dirPath)) {
      // 目录缺失必须留痕：静默 continue 会让扫描面塌陷变成假绿
      console.log(`${TAG} 目录不存在，跳过：${scanDir}`);
      continue;
    }

    const allFiles = walk(dirPath).filter(isDtoPath);
    for (const f of allFiles) {
      const rel = f.replace(root, '').replace(/^[\\/]/, '');
      const hits = checkOneFile(f);
      for (const h of hits) {
        failures.push(`${rel}:${h.line} ${h.field} (double rate -> Double)`);
      }
      total++;
    }
  }

  console.log(`${TAG} 扫描 ${total} 个 DTO 文件`);

  const floorError = scanFloorError(total);
  if (floorError) {
    console.error(`${TAG} FAIL：${floorError}`);
    process.exit(1);
  }

  if (failures.length > 0) {
    console.error(`${TAG} FAIL：发现 ${failures.length} 处不可空 rate 字段：`);
    for (const f of failures) console.error(`  - ${f}`);
    console.error(`${TAG} 修法：把 double 改成 Double，Service 层分母=0 时返回 null`);
    process.exit(1);
  }

  console.log(`${TAG} OK：所有 DTO rate 字段已使用可空类型`);
}

// -- Self-Test -------------------------------------------------------------
function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-dto-rate');
  mkdirSync(tmpDir, { recursive: true });

  const fixtures = [
    [
      'MockBadStatsDto.java',
      [
        'package com.example.domain;',
        'public class MockBadStatsDto {',
        '  public double doorSuccessRate24h;',
        '  private Double recognitionRate;',
        '  public double weightKg;',
        '}'
      ].join('\n'),
      1,
      'double doorSuccessRate24h 应被抓'
    ],
    [
      'MockGoodDto.java',
      [
        'package com.example.dto;',
        'public class MockGoodDto {',
        '  public Double disputeRate;',
        '  public BigDecimal conversionRate;',
        '}'
      ].join('\n'),
      0,
      '全 Double 应无命中'
    ],
    [
      'MockMethodBody.java',
      [
        'package com.example.domain;',
        'public class MockMethodBody {',
        '  public Double rate;',
        '  public void compute() {',
        '    double localRate = 0.0;',
        '  }',
        '  public double myRate() { return 0.0; }',
        '}'
      ].join('\n'),
      0,
      '局部变量和方法返回类型应被排除'
    ],
    [
      'MockComment.java',
      [
        'package com.example.domain;',
        'public class MockComment {',
        '  // 示例：public double successRate;  <- 注释里的代码不应被抓',
        '  public Double actualRate;',
        '}'
      ].join('\n'),
      0,
      '注释里的示例代码不应命中'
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
      for (const h of hits) console.error(`      hit: ${h.line} ${h.field}`);
      fail++;
    }
  }

  // 清理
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

export { run as checkDtoRateNullable, checkOneFile };
