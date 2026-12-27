#!/usr/bin/env node
/**
 * check-java-batch-query-safety.mjs — 批量查询返回值安全约束
 *
 * 背景（第二轮 ReplenishmentService N+1 暴露）：prefetchDevices/prefetchRoutes
 * 空集合时用 Map.of()，Collectors.toMap() 没指定 HashMap factory ——
 * ImmutableCollections 不允许 null key/value，调用方 map.get(null) 直接 NPE。
 * 修复把空分支换成 new HashMap<>()、toMap 指定四参 factory。
 *
 * 本门禁扫 services 目录下所有模块的 src/main/java：
 *
 *   R1. findByXxxIn / listXxx / searchXxx 等「批量查询」方法的 empty 分支
 *       不能用 Map.of() 返回空 Map —— 必须 new HashMap<>()。
 *   R2. Collectors.toMap 两参数版必须有合并函数（防 duplicate key 抛异常）；
 *       四参版推荐 HashMap::new factory（非强制，但门禁会提示）。
 *
 * node scripts/check-java-batch-query-safety.mjs
 * node scripts/check-java-batch-query-safety.mjs --self-test
 */
import { existsSync, mkdirSync, writeFileSync, rmSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-java-batch-query-safety]';

/**
 * R1 窄豁免（file:line → 依据）：只豁免「只读返回空 Map、且调用方 key 恒非空」的场景。
 * 🔴 不可整体删掉 R1：Java ImmutableCollections.MapN.get(null) 仍会 requireNonNull 抛 NPE
 * （JDK 21 实测），空 Map.of() 并非对任意 key 都安全。每条豁免必须写明 key 来源与无写操作，
 * 行号漂移即重新报红（棘轮只许收缩）。
 */
const R1_READONLY_ALLOWLIST = new Map([
  [
    'services/trade-service/src/main/java/com/aicabinet/trade/service/OpsSessionOrderQueryService.java:554',
    'loadRecognitionEndBySession 空分支只读返回；唯一调用方 :144 用 s.getSessionId() 取键（ShoppingSession 主键恒非空），无 put/merge 写入'
  ],
  [
    'services/trade-service/src/main/java/com/aicabinet/trade/service/OpsSessionOrderQueryService.java:562',
    '同上：sessionIds 为空分支只读返回空 Map，调用方只用非空 sessionId 取键'
  ]
]);

const SCAN_DIRS = [
  'services/trade-service/src/main/java',
  'services/payment-service/src/main/java',
  'services/identity-service/src/main/java'
];

/** 批量查询方法名后缀（Repository / Service 层） */
const _BATCH_QUERY_HINTS = ['findBy', 'list', 'search', 'prefetch', 'load', 'batchGet', 'query'];

/**
 * 扫描面下限：2026-12-11 实测 trade-service 有 994 个 Java 文件（另两个目录尚未建）。
 * 低于该值说明遍历/目录出了问题，必须判红，否则「0 文件 0 隐患 = OK」是假绿。
 */
const MIN_JAVA_FILES = 800;

export function scanFloorError(total) {
  return total < MIN_JAVA_FILES
    ? `只扫到 ${total} 个 Java 文件（<${MIN_JAVA_FILES}）——扫描面塌了（目录改名/权限/遍历失败），门禁不能算数`
    : null;
}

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

/**
 * 屏蔽注释里的示例代码。
 */
function maskComments(content) {
  return content
    .replace(/\/\*[\s\S]*?\*\//g, (m) => ' '.repeat(m.length))
    .replace(/\/\/.*$/gm, (m) => ' '.repeat(m.length));
}

function checkOneFile(filePath, allowlist = R1_READONLY_ALLOWLIST) {
  const rel = filePath
    .replace(root, '')
    .replace(/^[\\/]/, '')
    .replace(/\\/g, '/');
  const content = readFileSync(filePath, 'utf-8');
  const masked = maskComments(content);
  const _lines = masked.split('\n');

  const hits = [];

  // R1: 批量查询 empty 分支用 Map.of()
  // 匹配：先出现 findByXxxIn / listXxx 等批量查询调用 → 然后在 empty/isEmpty 判断分支里 return Map.of()
  // 简化判据：任何 Service 方法体里的 `return Map.of();` 如果在某个 batch query 调用之后（同一方法作用域）
  // 就认为是批量查询的 empty 分支。
  //
  // 更简单：直接抓 Service 层（非 Controller）方法体里所有 `return Map.of();`，
  // 然后人工判断哪些是批量查询空分支。这里用保守策略——任何 Service 层 Map.of() 都提示。

  // 简化：抓 `Map.of()` 单独一行（空 Map 返回）
  const MAP_OF_EMPTY_RE = /\breturn\s+Map\.of\(\s*\)\s*;/g;
  MAP_OF_EMPTY_RE.lastIndex = 0;
  for (const m of masked.matchAll(MAP_OF_EMPTY_RE)) {
    const lineNo = content.slice(0, m.index).split('\n').length;
    hits.push({
      rule: 'R1',
      line: lineNo,
      kind: 'map.of',
      msg: 'Service 层 return Map.of() —— 如果是批量查询 empty 分支，应改用 new HashMap<>() 避免 null key NPE'
    });
  }

  // R2: Collectors.toMap 两参数（缺合并函数）→ duplicate key 抛 IllegalStateException
  //
  // 🔴 2026-12-11 审阅 P2：旧正则 `toMap\(\s*[^,)\s]+...` 用 `[^,)\s]+` 排除空白，
  // 于是 prettier 折行的 `toMap(\n  A::a,\n  b -> b\n)` 全部漏判（门禁对主流写法形同虚设）。
  // 改为结构化扫描：找到每个 `Collectors.toMap(` 的开括号后，按嵌套深度数**顶层逗号**：
  // 1 个 = 两参数（缺合并函数）；≥2 个 = 已带 merge/factory。
  for (const m of masked.matchAll(/Collectors\s*\.\s*toMap\s*\(/g)) {
    const openIdx = m.index + m[0].length - 1;
    const commas = topLevelCommaCount(masked, openIdx);
    if (commas !== 1) continue;
    const lineNo = content.slice(0, m.index).split('\n').length;
    hits.push({
      rule: 'R2',
      line: lineNo,
      kind: 'tomap-2args',
      msg: 'Collectors.toMap 两参数 —— 缺合并函数，duplicate key 会抛 IllegalStateException。建议加 (a,b)->a 或 HashMap::new factory'
    });
  }

  return hits.filter((h) => !(h.rule === 'R1' && allowlist.has(`${rel}:${h.line}`)));
}

/**
 * 从 `(` 开始按 ()/{} 嵌套深度数**顶层**逗号（忽略字符串字面量与字符字面量里的逗号）。
 * 括号不配平（源码被截断/正则失配）时返回 -1，调用方按「不确定」跳过而不是乱报。
 */
function topLevelCommaCount(src, openParenIdx) {
  let depth = 0;
  let commas = 0;
  for (let i = openParenIdx; i < src.length; i++) {
    const c = src[i];
    if (c === '"' || c === "'") {
      // 跳过字面量（maskComments 已把注释涂空，但字符串内容仍在）
      const quote = c;
      i++;
      while (i < src.length && src[i] !== quote) {
        if (src[i] === '\\') i++;
        i++;
      }
      continue;
    }
    if (c === '(' || c === '{' || c === '[') depth++;
    else if (c === ')' || c === '}' || c === ']') {
      depth--;
      if (depth === 0) return commas;
      if (depth < 0) return -1;
    } else if (c === ',' && depth === 1) commas++;
  }
  return -1;
}

function run() {
  let total = 0;
  const failures = [];

  for (const scanDir of SCAN_DIRS) {
    const dirPath = join(root, scanDir);
    if (!existsSync(dirPath)) {
      // 🔴 2026-12-11 审阅 P2：旧实现静默 `continue`，目录改名/权限问题会让门禁
      // 「扫 0 个文件 × 0 处隐患 = OK」假绿。这里留痕，并在下面用总数下限兜底。
      console.log(`${TAG} 目录不存在，跳过：${scanDir}`);
      continue;
    }

    const javaFiles = walk(dirPath);
    for (const f of javaFiles) {
      const rel = f.replace(root, '').replace(/^[\\/]/, '');
      const hits = checkOneFile(f);
      for (const h of hits) {
        failures.push(`  ${rel}:${h.line} [${h.rule}] ${h.msg}`);
      }
      total++;
    }
  }

  console.log(`${TAG} 扫描 ${total} 个 Java 文件`);

  const floorError = scanFloorError(total);
  if (floorError) {
    console.error(`${TAG} FAIL：${floorError}`);
    process.exit(1);
  }

  if (failures.length > 0) {
    console.error(`${TAG} FAIL：发现 ${failures.length} 处批量查询安全隐患（R1/R2）：`);
    for (const f of failures) console.error(`  - ${f}`);
    console.error(
      `${TAG} 修法：Map.of() 空分支 → new java.util.HashMap<>()（确属只读且调用方 key 恒非空时，在 R1_READONLY_ALLOWLIST 登记 file:line + 依据）；toMap 两参加 (a,b)->a + java.util.HashMap::new`
    );
    process.exit(1);
  }

  console.log(`${TAG} OK：未发现批量查询安全隐患`);
}

// -- Self-Test -------------------------------------------------------------
function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-batch-query');
  mkdirSync(tmpDir, { recursive: true });

  const fixtures = [
    [
      'MockServiceBad.java',
      [
        'package com.example.service;',
        'public class MockService {',
        '  public Map<String, DeviceInfo> prefetchDevices(Collection<String> ids) {',
        '    if (ids.isEmpty()) {',
        '      return Map.of();', // R1 命中
        '    }',
        '    return deviceRepo.findByDeviceIdIn(ids).stream()',
        '        .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a,b)->a, HashMap::new));',
        '  }',
        '}'
      ].join('\n'),
      1,
      '应抓到 1 个 R1（Map.of() 空分支）'
    ],
    [
      'MockServiceGood.java',
      [
        'package com.example.service;',
        'public class MockService {',
        '  public Map<String, DeviceInfo> prefetchDevices(Collection<String> ids) {',
        '    if (ids.isEmpty()) {',
        '      return new HashMap<>();',
        '    }',
        '    return deviceRepo.findByDeviceIdIn(ids).stream()',
        '        .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a,b)->a, HashMap::new));',
        '  }',
        '}'
      ].join('\n'),
      0,
      '全正确用法应无命中'
    ],
    [
      'TomapWrappedBad.java',
      [
        'package com.example.service;',
        'public class WrappedBad {',
        '  public Map<String, SkuCatalog> index(List<SkuCatalog> rows) {',
        '    return rows.stream()',
        '        .collect(',
        '            Collectors.toMap(',
        '                SkuCatalog::getSkuId,',
        '                s -> s',
        '            )',
        '        );',
        '  }',
        '}'
      ].join('\n'),
      1,
      'prettier 折行的两参数 toMap → 必须命中（旧正则排除空白，漏判）'
    ],
    [
      'TomapLambdaCommaGood.java',
      [
        'package com.example.service;',
        'public class LambdaCommaGood {',
        '  public Map<String, SkuCatalog> index(List<SkuCatalog> rows) {',
        '    return rows.stream()',
        '        .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a));',
        '  }',
        '}'
      ].join('\n'),
      0,
      '三参数 toMap（合并函数里的逗号不算顶层）→ 不命中'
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
      for (const h of hits) console.error(`      hit: ${h.rule} line ${h.line}: ${h.msg}`);
      fail++;
    }
  }
  // R1 窄豁免双向自检：未登记仍红，登记后放行（证明不是把 R1 整体关掉）
  {
    const f = join(tmpDir, 'MockServiceReadonlyExempt.java');
    writeFileSync(
      f,
      [
        'package com.example.service;',
        'public class MockServiceReadonlyExempt {',
        '  public Map<String, DeviceInfo> prefetchDevices(Collection<String> ids) {',
        '    if (ids.isEmpty()) {',
        '      return Map.of();',
        '    }',
        '    return Map.of();',
        '  }',
        '}'
      ].join('\n')
    );
    const rel = f
      .replace(root, '')
      .replace(/^[\\/]/, '')
      .replace(/\\/g, '/');
    const unregistered = checkOneFile(f);
    const registered = checkOneFile(f, new Map([[`${rel}:5`, '只读空返回、调用方 key 恒非空']]));
    if (unregistered.length === 2 && registered.length === 1) {
      console.log('  ✓ R1 窄豁免：未登记 2 命中仍红、登记 1 条后仅剩 1 条（R1 未整体关闭）');
      pass++;
    } else {
      console.error(
        `  ✗ R1 窄豁免：未登记 ${unregistered.length} / 登记后 ${registered.length}（期望 2 / 1）`
      );
      fail++;
    }
  }
  try {
    rmSync(tmpDir, { recursive: true, force: true });
  } catch {}
  console.log(`${TAG} 自检结束：${pass}/${pass + fail} 通过`);
  process.exit(fail === 0 ? 0 : 1);
}

// 仅在直接执行时跑主链：被夹具 import 时不得顺手扫全树（否则测试输出与耗时都被污染）
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.includes('--self-test') || process.argv.includes('--selftest')) {
    selfTest();
  } else {
    run();
  }
}

export { run as checkJavaBatchQuerySafety, checkOneFile };
