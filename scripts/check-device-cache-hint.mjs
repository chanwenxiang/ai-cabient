#!/usr/bin/env node
/**
 * check-device-cache-hint.mjs — DeviceInfo/Warehouse 等高频读 Domain 的缓存提示
 *
 * 背景：DeviceInfo、ReplenishmentRoute、Warehouse 等领域对象在 Service 层被
 * 高频 findById 调用（ReplenishmentService 的 prefetch 只是其中一个例子）。
 * 本门禁统计每个 Service 类里对同一 Repository 的 findById 调用密度，
 * 超过阈值时 HINT 是否该加 @Cacheable / Redisson 本地缓存。
 *
 * 注意：本门禁只输出 HINT（不 FAIL），是性能优化锚点，不是安全红线。
 *
 * node scripts/check-device-cache-hint.mjs
 * node scripts/check-device-cache-hint.mjs --self-test
 */
import { mkdirSync, writeFileSync, rmSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-device-cache-hint]';

const SCAN_DIR = join(root, 'services', 'trade-service', 'src', 'main', 'java');

/** 高频 Domain Repository 名（只读领域才考虑缓存，高频写入的 Warehouse 等不进此列） */
const HOT_REPOS = [
  'DeviceInfo',
  'DeviceCatalog',
  'ReplenishmentRoute',
  'MinioVideo'
  // 注意：Warehouse / WarehouseSkuStock 是高频写入领域（采购、出库、月结），
  // 数据一致性优先级远高于读缓存，缓存命不中也没意义 → 不进 HOT_REPOS
];

const PER_SERVICE_THRESHOLD = 5; // 同一个 repo 被一个 Service 类里调用 >= 5 次时提示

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
    else if (e.name.endsWith('Service.java')) out.push(p);
  }
  return out;
}

function maskComments(content) {
  return content
    .replace(/\/\*[\s\S]*?\*\//g, (m) => ' '.repeat(m.length))
    .replace(/\/\/.*$/gm, (m) => ' '.repeat(m.length));
}

function checkOneService(filePath) {
  const rel = filePath.replace(root, '').replace(/^[\\/]/, '');
  const content = readFileSync(filePath, 'utf-8');
  const masked = maskComments(content);

  // 统计每个 HOT_REPO 在当前 Service 文件里被调用的次数
  const repoCalls = {};
  for (const repo of HOT_REPOS) {
    // 模式：xxxRepository.findByXxx / xxxRepository.findById
    // 或者 deviceInfoRepository.findById / warehouseRepository.findById
    const REPO_CALL_RE = new RegExp(`\\b${repo.toLowerCase()}Repository\\.[A-Za-z]+\\(`, 'gi');
    const matches = [...masked.matchAll(REPO_CALL_RE)];
    if (matches.length > 0) {
      repoCalls[repo] = matches.length;
    }
  }

  return { rel, repoCalls };
}

function run() {
  const serviceFiles = walk(SCAN_DIR);
  const hints = [];

  for (const f of serviceFiles) {
    const { rel, repoCalls } = checkOneService(f);
    for (const [repo, count] of Object.entries(repoCalls)) {
      if (count >= PER_SERVICE_THRESHOLD) {
        hints.push({ rel, repo, count });
      }
    }
  }

  console.log(`${TAG} 扫描 ${serviceFiles.length} 个 Service 文件`);

  if (hints.length > 0) {
    console.warn(`${TAG} HINT：发现 ${hints.length} 处高频读取，建议加 @Cacheable / Redisson：`);
    // 按 count 降序
    hints.sort((a, b) => b.count - a.count);
    for (const h of hints) {
      console.warn(
        `  ${h.rel}: ${h.repo}Repository 调用 ${h.count} 次（阈值 ${PER_SERVICE_THRESHOLD}）`
      );
    }
    console.warn(`${TAG} 本门禁为 HINT 级别，不阻断 CI`);
  } else {
    console.log(`${TAG} OK：无明显高频读取热点`);
  }

  process.exit(0);
}

// -- Self-Test -------------------------------------------------------------
function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-device-cache');
  mkdirSync(tmpDir, { recursive: true });

  const fixtures = [
    [
      'HotService.java',
      [
        'public class HotService {',
        '  DeviceInfoRepository deviceInfoRepository;',
        '  public void m1() { deviceInfoRepository.findById("a"); }',
        '  public void m2() { deviceInfoRepository.findById("b"); }',
        '  public void m3() { deviceInfoRepository.findById("c"); }',
        '  public void m4() { deviceInfoRepository.findById("d"); }',
        '  public void m5() { deviceInfoRepository.findById("e"); }',
        '}'
      ].join('\n'),
      1,
      '同一个 repo 调用 >= 阈值应提示'
    ],
    [
      'ColdService.java',
      [
        'public class ColdService {',
        '  DeviceInfoRepository deviceInfoRepository;',
        '  public void m1() { deviceInfoRepository.findById("a"); }',
        '}'
      ].join('\n'),
      0,
      '低于阈值不提示'
    ]
  ];

  let pass = 0,
    fail = 0;
  for (const [path, content, expectHints, desc] of fixtures) {
    const f = join(tmpDir, path);
    writeFileSync(f, content);
    const { repoCalls } = checkOneService(f);
    const hotCount = Object.values(repoCalls).filter((c) => c >= PER_SERVICE_THRESHOLD).length;
    if (hotCount === expectHints) {
      console.log(`  ✓ ${path}: ${desc}`);
      pass++;
    } else {
      console.error(
        `  ✗ ${path}: ${desc} — expected ${expectHints} hints, got ${hotCount} (calls: ${JSON.stringify(repoCalls)})`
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

// 仅在直接执行时跑主链：被夹具 import 时不得顺手扫全树
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.includes('--self-test') || process.argv.includes('--selftest')) {
    selfTest();
  } else {
    run();
  }
}

export { run as checkDeviceCacheHint, checkOneService, PER_SERVICE_THRESHOLD };
