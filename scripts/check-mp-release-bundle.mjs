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
 *  4. 产物不得**过期**：源码（本包 src/static/vite.config/package.json 或
 *     packages 各包 src，排除测试文件）内容与构建标记里的 sourceHash 不一致，
 *     目录里躺着的就是旧包——2026-12-29 实证：两端 mp-weixin 停在 12-28
 *     构建、源码已改到 12-29，本门禁此前仍判绿，旧包可被当新包验收/上传。
 *     判据用内容哈希而非 mtime：审计/预检过程触碰源码 mtime（内容未变、
 *     git diff 为空）曾两次把新鲜产物误判过期（2026-12-30 org-scope.ts），
 *     且 mtime 也挡不住「内容改了但时间戳被回拨」。无 sourceHash 的旧标记
 *     仍按 markedAt 与源码 mtime 比较兜底，重建一次即换新标记。
 *
 * 用法：
 *   node scripts/check-mp-release-bundle.mjs [distDir]
 *     - 传 distDir（构建脚本内联调用，cwd=包目录）：目录缺失即红，判据全严格；
 *     - 不传（聚合门禁链）：三端产物（消费者微信/支付宝 + 商户微信）**全无**才跳过
 *       （CI 不构建小程序）；只要有一份在场，缺任何一份即红——此前缺一份仍绿，
 *       本机只重建一端、另两端过期/缺失时聚合链照样报 OK（2026-12-29 审查）。
 *
 * 夹具：scripts/check-mp-release-bundle.test.mjs（S8④）。
 */
import { createHash } from 'node:crypto';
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

/** 中危 60：真实 appid 钉值（manifest 同源），只判非空会被错包/测试号蒙混。 */
export const EXPECTED_APPIDS = {
  'consumer-mp:weixin': 'wx6dacefb3671de630',
  'consumer-mp:alipay': '2021007118617439',
  'merchant-mp:weixin': 'wxf7de3625991a6431'
};

const LOOPBACK_URL_RE = /https?:\/\/(?:127\.0\.0\.1|localhost)(?=[:/\s"'`]|$)/i;
const SCAN_EXT = ['.js', '.json', '.wxml', '.wxss', '.axml', '.acss'];

/**
 * 纯判定：给已收集好的材料，返回问题清单（空数组=绿）。
 *
 * @param {{hasMarker:boolean, marker:object|null, files:{rel:string,src:string}[], config:object|null, platform?:'weixin'|'alipay', newestSource?:{rel:string,mtimeMs:number}|null, sourceHash?:string|null}} input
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

  // 1b) 产物新鲜度：源码内容与构建时不一致 ⇒ 这是旧包（判据 4）。
  // release 标记必须带可解析 markedAt（无时间戳的新鲜度不可证，fail-closed，
  // 不因夹具没传 newestSource 就放行）。带 sourceHash 的新标记只比内容哈希：
  // mtime 被审计/预检触碰（内容未变）不判过期，内容改了但 mtime 被回拨也照样红。
  // 无 sourceHash 的旧标记退回 mtime 比较（1s 宽限吸收时间戳粒度/构建尾段 touch），
  // 重建一次即换带哈希的新标记。
  if (input.marker?.kind === 'release') {
    const markedMs = Date.parse(input.marker.markedAt || '');
    if (!Number.isFinite(markedMs)) {
      failures.push(
        '构建标记缺少可解析的 markedAt，无法确认产物新鲜度',
        `请跑 pnpm ${buildScript} 重新构建（它会写带时间的标记）后再验收/上传`
      );
    } else if (input.marker.sourceHash) {
      if (!input.sourceHash) {
        failures.push(
          '无法计算当前源码哈希，无法确认产物新鲜度',
          `请跑 pnpm ${buildScript} 重新构建后再验收/上传`
        );
      } else if (input.sourceHash !== input.marker.sourceHash) {
        failures.push(
          `产物已过期：源码内容与构建标记 ${input.marker.markedAt} 时的 sourceHash 不一致` +
            (input.newestSource ? `（最新源码 ${input.newestSource.rel}）` : ''),
          '目录里躺着的是旧包，拿它验收/上传验的不是当前代码',
          `请跑 pnpm ${buildScript} 重新构建后再验收/上传`
        );
      }
    } else if (input.newestSource && input.newestSource.mtimeMs > markedMs + 1000) {
      failures.push(
        `产物已过期：源码 ${input.newestSource.rel} 改于 ${new Date(input.newestSource.mtimeMs).toISOString()}，晚于构建标记 ${input.marker.markedAt}`,
        '目录里躺着的是旧包，拿它验收/上传验的不是当前代码',
        `请跑 pnpm ${buildScript} 重新构建后再验收/上传`
      );
    }
  }

  // 1c) 产物本身哈希（中危 60）：标记后产物被改/换包必须红；无 artifactHash
  // 的旧 release 标记不可证，重建换新标记。
  if (input.marker?.kind === 'release' && input.artifactHash !== undefined) {
    if (!input.marker.artifactHash) {
      failures.push('构建标记缺少 artifactHash，无法确认产物未被替换，请重新构建');
    } else if (!input.artifactHash || input.artifactHash !== input.marker.artifactHash) {
      failures.push('产物内容与构建标记 artifactHash 不一致（标记后产物被修改/替换），请重新构建');
    }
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
    } else if (input.expectedAppid && appid !== input.expectedAppid) {
      failures.push(`appid 与预期不一致：产物=${appid} 预期=${input.expectedAppid}（错包/测试号）`);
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

export const AGGREGATE_BUNDLES = [...DEFAULT_ROOTS];

/**
 * 聚合模式纯判定：在场产物集合 → 问题清单。
 * 全无 = CI 未构建，跳过（空清单）；有一份在场则三端必须齐全，缺一份即红
 * （只重建一端时另两端过期/缺失不得被聚合绿掩盖）。
 */
export function evaluateAggregate(presentRels, allRels = AGGREGATE_BUNDLES) {
  const present = new Set(presentRels || []);
  if (present.size === 0) return [];
  const missing = allRels.filter((rel) => !present.has(rel));
  if (!missing.length) return [];
  return [
    `聚合检查缺产物：${missing.join('、')}（在场 ${present.size}/${allRels.length}）`,
    '三端须同批构建后验收/上传：消费者 build:mp-weixin + build:mp-alipay、商户 build:mp-weixin',
    '缺失端可能是未构建或已被清理，其新鲜度不可证，不得以其余端全绿代替'
  ];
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

  const sourceFiles = collectSourceFiles(distDir);
  const newestSource = sourceFiles.reduce(
    (newest, f) => (!newest || f.mtimeMs > newest.mtimeMs ? f : newest),
    null
  );

  const pkgName = basename(resolve(distDir, '..', '..', '..'));
  return {
    hasMarker,
    marker,
    files,
    config,
    appJson,
    platform,
    newestSource,
    sourceHash: computeSourceHash(sourceFiles),
    artifactHash: computeArtifactHash(distDir),
    expectedAppid: EXPECTED_APPIDS[`${pkgName}:${platform}`] || null
  };
}

/**
 * 判据 4 的源码集合：本包 + 共享包源码。distDir 形如
 * <pkg>/dist/build/mp-weixin ⇒ pkg=上三级，仓根=再上两级（clients/<pkg>）。
 * 排除 *.test.*（不进产物，改测试不该逼重构建）与 node_modules。
 * 构建标记（mark-mp-build-kind）与本门禁共用同一集合定义，口径不得分叉。
 * 源码目录不存在（临时夹具目录）⇒ 空数组。
 *
 * @param {string} distDir 产物目录（绝对或相对 cwd 均可）
 * @returns {{rel:string, abs:string, mtimeMs:number}[]} 按 rel 排序
 */
export function collectSourceFiles(distDir) {
  const absDistDir = resolve(distDir);
  const platform = basename(absDistDir) === 'mp-alipay' ? 'alipay' : 'weixin';
  const pkgDir = resolve(absDistDir, '..', '..', '..');
  const repoRoot = resolve(pkgDir, '..', '..');
  const found = [];
  const consider = (p) => {
    try {
      const st = statSync(p);
      if (!st.isFile()) return;
      found.push({
        rel: p
          .slice(repoRoot.length + 1)
          .split('\\')
          .join('/'),
        abs: p,
        mtimeMs: st.mtimeMs
      });
    } catch {
      /* 不存在即跳过 */
    }
  };
  const walkSrc = (dir) => {
    let names;
    try {
      names = readdirSync(dir);
    } catch {
      return;
    }
    for (const name of names) {
      if (name === 'node_modules' || name === '__tests__') continue;
      const p = join(dir, name);
      let st;
      try {
        st = statSync(p);
      } catch {
        continue;
      }
      if (st.isDirectory()) walkSrc(p);
      else if (!/\.test\.[^.]+$/.test(name)) consider(p);
    }
  };
  walkSrc(join(pkgDir, 'src'));
  walkSrc(join(pkgDir, 'static'));
  consider(join(pkgDir, 'vite.config.ts'));
  consider(join(pkgDir, 'package.json'));
  consider(join(pkgDir, 'tsconfig.json'));
  consider(join(pkgDir, 'src', 'manifest.json'));
  // 中危 60：.env* 只做本地内容哈希（不打印内容）；根配置与 lockfile 变化
  // 同样使产物过期。
  try {
    for (const name of readdirSync(pkgDir)) {
      if (name.startsWith('.env')) consider(join(pkgDir, name));
    }
  } catch {
    /* 夹具目录无包根 */
  }
  consider(join(repoRoot, 'package.json'));
  consider(join(repoRoot, 'pnpm-lock.yaml'));
  consider(join(repoRoot, 'pnpm-workspace.yaml'));
  // 支付宝产物还受注入/清理脚本影响（appid、usePrivacyCheck、静态排除）：
  // 脚本改了而产物没重建，同样是旧包。微信端不看这两份，避免无关过期。
  if (platform === 'alipay') {
    consider(join(repoRoot, 'scripts', 'inject-alipay-mp-env.mjs'));
    consider(join(repoRoot, 'scripts', 'clean-alipay-mp-static-excludes.mjs'));
  }
  try {
    for (const name of readdirSync(join(repoRoot, 'packages'))) {
      walkSrc(join(repoRoot, 'packages', name, 'src'));
      // packages dist 陈旧同样进哈希：构建实际消费 dist 时源码新、dist 旧不得假绿
      walkSrc(join(repoRoot, 'packages', name, 'dist'));
      consider(join(repoRoot, 'packages', name, 'package.json'));
    }
  } catch {
    /* 无 packages/（夹具目录）即跳过 */
  }
  return found.sort((a, b) => (a.rel < b.rel ? -1 : a.rel > b.rel ? 1 : 0));
}

/**
 * 源码集合内容哈希：rel + 原始字节逐文件喂 sha256。只看内容不看 mtime——
 * 触碰时间戳不改变哈希，改内容（哪怕回拨 mtime）必改变。空集合回 null
 * （新鲜度不可证，调用方 fail-closed 或退回旧标记口径）。
 *
 * @param {{rel:string, abs?:string, content?:Buffer|string}[]} files
 * @returns {string|null}
 */
export function computeSourceHash(files) {
  if (!files || files.length === 0) return null;
  const hash = createHash('sha256');
  const sorted = [...files].sort((a, b) => (a.rel < b.rel ? -1 : a.rel > b.rel ? 1 : 0));
  for (const f of sorted) {
    hash.update(f.rel);
    hash.update('\0');
    hash.update(f.content !== undefined ? f.content : readFileSync(f.abs));
    hash.update('\0');
  }
  return hash.digest('hex');
}

/** 产物目录全文件内容哈希（中危 60）：标记时写入、门禁复算，防标记后换包。 */
export function computeArtifactHash(distDir) {
  const abs = resolve(distDir);
  const files = [];
  const walk = (dir) => {
    let names;
    try {
      names = readdirSync(dir);
    } catch {
      return;
    }
    for (const name of names) {
      const p = join(dir, name);
      let st;
      try {
        st = statSync(p);
      } catch {
        continue;
      }
      if (st.isDirectory()) walk(p);
      else
        files.push({
          rel: p
            .slice(abs.length + 1)
            .split('\\')
            .join('/'),
          abs: p
        });
    }
  };
  walk(abs);
  return computeSourceHash(files);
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

  // 聚合链：三端全无才跳过（CI 不构建）；有一份在场缺任何一份即红
  const present = DEFAULT_ROOTS.map((rel) => ({ rel, dir: join(ROOT, rel) })).filter((x) =>
    existsSync(x.dir)
  );
  if (present.length === 0) {
    console.log(`${TAG} OK：本机/CI 无小程序产物，跳过（构建时会由 build:mp-weixin 内联校验）`);
    return;
  }
  const aggregateFailures = evaluateAggregate(present.map((x) => x.rel));
  if (aggregateFailures.length) {
    console.error(`${TAG} FAIL：${aggregateFailures[0]}`);
    for (const line of aggregateFailures.slice(1)) console.error(`  ${line}`);
    process.exit(1);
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
