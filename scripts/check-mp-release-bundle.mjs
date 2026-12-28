#!/usr/bin/env node
/**
 * 门禁：`dist/build/mp-weixin` 必须是「真·发布包」，不是 dev 包。
 *
 * 背景（2026-11-19 线上事故，用户报「扫码后提示真机访问不了电脑的 localhost」）：
 * `build:mp-weixin` 与 `build:mp-weixin:dev` **共用同一个输出目录**
 * `dist/build/mp-weixin`，而 `--mode development` 会把 API 基址编译成
 * `http://127.0.0.1:8080`（见 packages/shared-uni/src/api-base.ts 的 devFallback）。
 * 于是「跑 dev 构建做本地回归 → 顺手从同一目录上传」就会把 dev 包发到线上：
 * 线上所有请求打回环地址，真机必然失败，且**构建日志全绿**。
 *
 * 判据（三条，任一不满足即红）：
 *  1. 构建类型标记 `dist/build/.build-kind` 的 kind 必须是 `release`
 *     （由 scripts/mark-mp-build-kind.mjs 在构建末尾写入）。这条能识别
 *     「目录里躺着的其实是 dev 包」，且不依赖启发式——按 LAN 基址 grep 不可靠，
 *     因为提示文案里本来就写着 `http://192.168.1.8`。
 *  2. 产物里不得出现**带 scheme 的回环地址**（`http(s)://127.0.0.1|localhost`）。
 *     文案里的 `localhost` 字样、正则 `/localhost|127\.0\.0\.1/` 都不带 scheme，不误判。
 *  3. `project.config.json` 的 `urlCheck` 必须为 true、appid 必须是真 appid。
 *
 * 用法：
 *   node scripts/check-mp-release-bundle.mjs [distDir]
 *     - 传 distDir（构建脚本内联调用，cwd=包目录）：目录缺失即红，判据全严格；
 *     - 不传（聚合门禁链）：依次检查两端 dist/build/mp-weixin，**没有产物就跳过**
 *       ——CI 不构建小程序，硬红会把「没产物」误报成「产物是 dev 包」。
 *
 * 夹具：scripts/check-mp-release-bundle.test.mjs（S8④）。
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const TAG = '[check-mp-release-bundle]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');

const DEFAULT_ROOTS = [
  'clients/consumer-mp/dist/build/mp-weixin',
  'clients/consumer-mp/dist/build/mp-alipay',
  'clients/merchant-mp/dist/build/mp-weixin'
];

const LOOPBACK_URL_RE = /https?:\/\/(?:127\.0\.0\.1|localhost)(?=[:/\s"'`]|$)/i;
const SCAN_EXT = ['.js', '.json', '.wxml', '.wxss', '.axml', '.acss'];

/**
 * 纯判定：给已收集好的材料，返回问题清单（空数组=绿）。
 *
 * @param {{hasMarker:boolean, marker:object|null, files:{rel:string,src:string}[], config:object|null, platform?:'weixin'|'alipay'}} input
 * @returns {string[]}
 */
export function evaluateBundle(input) {
  const platform = input.platform === 'alipay' ? 'alipay' : 'weixin';
  const buildScript = platform === 'alipay' ? 'build:mp-alipay' : 'build:mp-weixin';
  const bundleName = platform === 'alipay' ? 'mp-alipay' : 'mp-weixin';
  const failures = [];

  // 1) 构建类型标记
  if (!input.hasMarker) {
    failures.push(
      '缺少构建类型标记 dist/build/.build-kind，无法确认这是发布包',
      `请用 pnpm ${buildScript} 重新构建（它会写标记）后再上传`
    );
  } else if (!input.marker) {
    failures.push('无法解析 dist/build/.build-kind，删除后重新构建');
  } else if (input.marker.kind !== 'release') {
    failures.push(
      `当前产物是 ${input.marker.kind} 包（${input.marker.markedAt || '未知时间'}），不是发布包`,
      `dev 构建与 release 构建共用 dist/build/${bundleName}，dev 包的 API 基址是 127.0.0.1`,
      '上传它会让线上所有请求打回环地址（真机报「访问不了电脑的 localhost」）',
      `请跑 pnpm ${buildScript}（release）后再上传`
    );
  }

  // 2) 产物内不得有带 scheme 的回环基址
  const offenders = [];
  for (const f of input.files) {
    const m = f.src.match(LOOPBACK_URL_RE);
    if (m) offenders.push(`${f.rel} -> ${m[0]}`);
  }
  if (offenders.length) {
    failures.push(
      `产物里出现回环 API 基址（${offenders.length} 处）`,
      ...offenders.slice(0, 5),
      `这不是发布包：请跑 pnpm ${buildScript} 重新构建`
    );
  }

  // 2b) 产物里不得有 demo 账号提示文案（VITE_DEMO_* 误带进生产包的指纹；
  // 值本身已被内联、键名消失，只能按提示文案识别。2026-12-27 P1）
  const demoOffenders = [];
  for (const f of input.files) {
    if (/体验账号：|体验验证码：/.test(f.src)) demoOffenders.push(f.rel);
  }
  if (demoOffenders.length) {
    failures.push(
      `产物里出现 demo 账号提示（${demoOffenders.length} 处），疑似 VITE_DEMO_* 误带进生产包`,
      ...demoOffenders.slice(0, 5),
      '清掉构建环境里的 VITE_DEMO_* 后重新构建（demo 值兼作短信万能码）'
    );
  }

  // 3) 产物配置（微信 project.config.json / 支付宝 mini.project.json）
  if (!input.config) {
    failures.push(
      platform === 'alipay'
        ? '缺少 mini.project.json（支付宝产物必带，appid 由 inject-alipay-mp-env 注入）'
        : '缺少 project.config.json'
    );
  } else {
    // 支付宝 mini.project.json 的 appid 字段有 appid / app_id 两种写法
    // （inject-alipay-mp-env 两者都写，IDE 迁移后可能只剩 app_id），都认。
    const appid = String(input.config.appid || input.config.app_id || '').trim();
    if (!appid || appid === 'touristappid') {
      failures.push(`appid 无效：${appid || '(空)'}`);
    }
    if (platform === 'alipay' && input.appJson?.usePrivacyCheck !== true) {
      failures.push(
        'app.json usePrivacyCheck 不为 true：支付宝隐私功能不启用，隐私弹窗链路真机不生效',
        '跑 build:mp-alipay 时 inject-alipay-mp-env 会把产物 app.json 改成 true'
      );
    }
    if (input.config.setting?.urlCheck !== true) {
      failures.push(
        `urlCheck=${input.config.setting?.urlCheck}，发布包必须为 true（合法域名校验开启）`,
        platform === 'alipay'
          ? '跑 build:mp-alipay 时 inject-alipay-mp-env --mode release 会把产物改成 true'
          : '跑 build:mp-weixin 时 --mode release 会把产物改成 true'
      );
    }
  }

  return failures;
}

/** `dist/build/` 下允许存在的产物目录名；其余一律视为残留旧包（2026-12-09 复审新增）。 */
export const ALLOWED_BUNDLE_DIRS = ['mp-weixin', 'mp-alipay'];

/**
 * 纯判定：`dist/build/` 里是否残留了非产物目录（旧包 / 备份包）。
 *
 * 背景（2026-12-09 商户端复审）：`dist/build/.mp-weixin-old-1104` 与 `.mp-weixin-prod-1104`
 * 两个 11-04 的旧包在目录里躺了一个月，其中 old 是 dev 包（基址 http://127.0.0.1）。
 * 开发者工具按目录名导入/上传，选错即把 dev 包发上线 —— 与 2026-11-19 事故同型。
 *
 * @param {string[]} names `dist/build/` 下的目录名
 * @returns {string[]} 问题清单（空数组=绿）
 */
export function evaluateStrayDirs(names) {
  const stray = (names || []).filter((n) => !ALLOWED_BUNDLE_DIRS.includes(n));
  if (!stray.length) return [];
  return [
    `dist/build/ 下存在非产物目录：${stray.join('、')}`,
    '旧包/备份包与发布包同处一层，导入/上传时极易选错（dev 包的基址是回环地址）',
    '请删除这些目录（或移出 dist/），只保留 mp-weixin / mp-alipay'
  ];
}

/** 收集一个产物的材料（不做判定）。 */
export function collectBundle(distDir) {
  const markerFile = join(distDir, '..', '.build-kind');
  const key = basename(distDir);
  let hasMarker = existsSync(markerFile);
  let marker = null;
  if (hasMarker) {
    try {
      const parsed = JSON.parse(readFileSync(markerFile, 'utf8'));
      if (parsed && parsed.entries && typeof parsed.entries === 'object') {
        // 新格式：一个 .build-kind 登记同一包目录下多个产物（mp-weixin / mp-alipay）
        if (parsed.entries[key]) {
          marker = parsed.entries[key];
        } else {
          hasMarker = false; // 本产物没被标记，交给「缺少标记」判据
        }
      } else if (parsed && parsed.distDir && basename(parsed.distDir) === key) {
        marker = parsed; // 旧单条格式（向后兼容）
      } else if (parsed) {
        hasMarker = false;
      }
    } catch {
      marker = null; // 损坏：保持 hasMarker=true ⇒ 判「无法解析」
    }
  }

  const files = [];
  function walk(dir) {
    for (const name of readdirSync(dir)) {
      const p = join(dir, name);
      if (statSync(p).isDirectory()) {
        walk(p);
        continue;
      }
      if (!SCAN_EXT.some((ext) => name.endsWith(ext))) continue;
      files.push({ rel: p.slice(distDir.length + 1), src: readFileSync(p, 'utf8') });
    }
  }
  walk(distDir);

  // 平台按产物目录名判定，不按配置文件存在性：支付宝目录里混入 project.config.json
  // （旧包残留/误拷贝）时旧判据会按微信口径验 appid/urlCheck，mini.project.json
  // 与 usePrivacyCheck 全被跳过，假绿。
  const platform = basename(distDir) === 'mp-alipay' ? 'alipay' : 'weixin';
  const configFile =
    platform === 'alipay'
      ? join(distDir, 'mini.project.json')
      : join(distDir, 'project.config.json');
  let appJson = null;
  const appJsonFile = join(distDir, 'app.json');
  if (existsSync(appJsonFile)) {
    try {
      appJson = JSON.parse(readFileSync(appJsonFile, 'utf8'));
    } catch {
      appJson = null;
    }
  }
  let config = null;
  if (existsSync(configFile)) {
    try {
      config = JSON.parse(readFileSync(configFile, 'utf8'));
    } catch {
      config = null;
    }
  }

  return {
    hasMarker,
    marker,
    files,
    config,
    appJson,
    platform
  };
}

function runOne(label, distDir) {
  const failures = evaluateBundle(collectBundle(distDir));
  if (failures.length) {
    console.error(`${TAG} FAIL（${label}）：${failures[0]}`);
    for (const line of failures.slice(1)) console.error(`  ${line}`);
    console.error(`  （产物目录：${distDir}）`);
    return false;
  }
  return true;
}

function main() {
  const arg = process.argv[2];

  // 构建脚本内联调用：目录必须存在，判据全严格
  if (arg) {
    const distDir = resolve(process.cwd(), arg);
    if (!existsSync(distDir)) {
      console.error(`${TAG} FAIL：产物目录不存在：${distDir}`);
      console.error('  先跑 build:mp-weixin');
      process.exit(1);
    }
    const bundle = collectBundle(distDir);
    const failures = evaluateBundle(bundle);
    if (failures.length) {
      console.error(`${TAG} FAIL：${failures[0]}`);
      for (const line of failures.slice(1)) console.error(`  ${line}`);
      process.exit(1);
    }
    // 同层残留旧包（2026-12-09 复审）：构建脚本内联调用时一并检查 dist/build/ 的兄弟目录
    const parentDir = resolve(distDir, '..');
    const strayFailures = evaluateStrayDirs(
      readdirSync(parentDir, { withFileTypes: true })
        .filter((d) => d.isDirectory())
        .map((d) => d.name)
    );
    if (strayFailures.length) {
      console.error(`${TAG} FAIL：${strayFailures[0]}`);
      for (const line of strayFailures.slice(1)) console.error(`  ${line}`);
      process.exit(1);
    }

    console.log(
      `${TAG} OK：release 包（appid=${bundle.config.appid || bundle.config.app_id} urlCheck=true 无回环基址）`
    );
    return;
  }

  // 聚合链：没有产物就跳过（CI 不构建小程序）
  const present = DEFAULT_ROOTS.map((rel) => ({ rel, dir: join(ROOT, rel) })).filter((x) =>
    existsSync(x.dir)
  );
  if (present.length === 0) {
    console.log(`${TAG} OK：本机/CI 无小程序产物，跳过（构建时会由 build:mp-weixin 内联校验）`);
    return;
  }
  const bad = present.filter((x) => runOne(x.rel, x.dir) === false);
  if (bad.length) process.exit(1);

  // 残留旧包：按包目录逐个检查 dist/build/ 的兄弟目录（present 里的 dir 形如 <pkg>/dist/build/mp-weixin）
  const strayBad = [];
  for (const rel of ['clients/consumer-mp/dist/build', 'clients/merchant-mp/dist/build']) {
    const dir = join(ROOT, rel);
    if (!existsSync(dir)) continue;
    const failures = evaluateStrayDirs(
      readdirSync(dir, { withFileTypes: true })
        .filter((d) => d.isDirectory())
        .map((d) => d.name)
    );
    if (failures.length) strayBad.push({ rel, failures });
  }
  if (strayBad.length) {
    for (const item of strayBad) {
      console.error(`${TAG} FAIL（${item.rel}）：${item.failures[0]}`);
      for (const line of item.failures.slice(1)) console.error(`  ${line}`);
    }
    process.exit(1);
  }

  console.log(`${TAG} OK：${present.length} 个产物均为 release 包，dist/build/ 无残留旧包`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
