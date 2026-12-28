#!/usr/bin/env node
/**
 * 支付宝小程序 appid **构建期注入点**（与 `inject-miniapp-env.mjs` 同思路）。
 *
 * 为什么不能写进 `src/manifest.json`：
 *   - appid 是账号资产，不该硬编码进仓库（消费者微信端当年就吃过这个亏：
 *     `project.config.json` 里躺着一个假 appid，校验脚本分辨不出来 ⇒「校验」假绿）；
 *   - manifest 里的 mp-alipay.appid 留空时，uni 会把产物写成支付宝的
 *     **touristappid**（游客模式：能编译、能模拟器预览，但**不能真机预览/上传**）。
 *     这个值不会报错，只会让人误以为「构建成功 = 可发布」。
 *
 * 做法：只改构建产物 `dist/{build,dev}/mp-alipay/mini.project.json`（已被 .gitignore 忽略），
 * 不动源码。release 缺 appid 直接 exit 1 —— 宁可在 CI 红，也不要发出一个游客包。
 *
 * 环境变量（优先级从高到低）：
 *   MP_ALIPAY_APPID_CONSUMER / MP_ALIPAY_APPID
 *
 * 用法（clients/consumer-mp 下）：
 *   node ../../scripts/inject-alipay-mp-env.mjs --mode release
 *   node ../../scripts/inject-alipay-mp-env.mjs --mode dev
 */
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';

const modeArgIndex = process.argv.indexOf('--mode');
const mode = modeArgIndex >= 0 ? String(process.argv[modeArgIndex + 1] || '').trim() : '';
if (mode !== 'release' && mode !== 'dev') {
  console.error(
    '[inject-alipay-mp-env] 用法：node scripts/inject-alipay-mp-env.mjs --mode release|dev'
  );
  process.exit(2);
}

const trim = (v) => (typeof v === 'string' ? v.trim() : '');

/** 与 validate-miniapp-env.mjs 同口径：允许把 appid 放在客户端 env 文件里（不进前端产物）。 */
function readEnvFile(file) {
  const out = {};
  if (!existsSync(file)) return out;
  for (const rawLine of readFileSync(file, 'utf8').split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    out[line.slice(0, eq).trim()] = line
      .slice(eq + 1)
      .trim()
      .replace(/^['"]|['"]$/g, '');
  }
  return out;
}

const packageDir = process.cwd();
// 按 mode 隔离 env 文件：release 只读 production（development 里有 appid 也不能
// 冒充 release appid 静默注入）；dev 先 development、缺失才回落 production
// （单 appid 部署的真机 dev 包仍可用，但优先级不被 production 覆盖）。
const devEnvFiles = [
  join(packageDir, '.env.development'),
  join(packageDir, '.env.development.local')
];
const prodEnvFiles = [
  join(packageDir, '.env.production'),
  join(packageDir, '.env.production.local')
];
const envFiles = mode === 'release' ? prodEnvFiles : [...prodEnvFiles, ...devEnvFiles];
const fileEnv = Object.assign({}, ...envFiles.map(readEnvFile));

const rawAppId =
  trim(process.env.MP_ALIPAY_APPID_CONSUMER) ||
  trim(process.env.MP_ALIPAY_APPID) ||
  trim(fileEnv.MP_ALIPAY_APPID_CONSUMER) ||
  trim(fileEnv.MP_ALIPAY_APPID);
// touristappid 是 uni 在 appid 为空时写的游客占位值，误填进 env 时不得当真 appid 注入
const appId = rawAppId === 'touristappid' ? '' : rawAppId;

// uni 的 `build` 恒写 dist/build（`--mode development` 也不改目录），`uni -p` watch 写 dist/dev。
// 两种都扫：以实际存在的那份为准，避免「构建成功、注入找不到文件」。
// release 只认 dist/build：残留的 dist/dev 旧产物不得满足 release 注入
// （否则没跑 release 构建、只注入旧 dev 包也会全绿）。dev 两种都扫。
const candidates = (mode === 'release' ? ['build'] : ['build', 'dev']).map((kind) =>
  join(process.cwd(), 'dist', kind, 'mp-alipay', 'mini.project.json')
);
const existing = candidates.filter((p) => existsSync(p));
if (existing.length === 0) {
  console.error(
    `[inject-alipay-mp-env] 未找到产物 mini.project.json（先跑 uni build -p mp-alipay）：\n  ${candidates.join('\n  ')}`
  );
  process.exit(2);
}

if (!appId) {
  if (mode === 'release') {
    console.error(
      '[inject-alipay-mp-env] 缺少 MP_ALIPAY_APPID（或 MP_ALIPAY_APPID_CONSUMER）。\n' +
        '  release 包不能带 touristappid —— 支付宝开发者工具无法真机预览/上传。\n' +
        '  请在客户端环境文件里配消费者支付宝小程序 appid 后重跑。'
    );
    process.exit(1);
  }
  // dev 无 appid 不直接退出：仍要做下面的 format 2 归一化与 usePrivacyCheck 注入，
  // 否则 dev 产物用支付宝开发者工具打开仍会踩 format 1 的 TypeError（见下注释）。
  console.warn(
    '[inject-alipay-mp-env] dev 模式未配 appid：保留 touristappid（模拟器可用，真机不可用）'
  );
}

for (const file of existing) {
  const raw = readFileSync(file, 'utf8');
  let project;
  try {
    project = JSON.parse(raw);
  } catch {
    console.error(`[inject-alipay-mp-env] mini.project.json 不是合法 JSON：${file}`);
    process.exit(1);
  }
  const before = String(project.appid || project.app_id || '');
  const projectName = String(project.projectname || project.projectName || '').trim();
  // 输出合法的 format 2 配置：uni 默认生成的是 format 1 结构（无 format / compileType），
  // 支付宝开发者工具打开后会自动迁移为 format 2，并把 appid/projectname 挪进 unknownConfig；
  // 而 3.10.15 的项目类型识别读取顶层 compileType/comileType（mini 分支拼写为 comileType），
  // 缺少时项目页在 metadata.projectDetail 上抛 TypeError（Cannot read properties of undefined (reading 'category')）。
  const legacyCompile = {
    component2: project.component2 !== false,
    enableNodeModuleBabelTransform: project.enableNodeModuleBabelTransform !== false
  };
  delete project.component2;
  delete project.enableAppxNg;
  delete project.enableNodeModuleBabelTransform;
  project.format = 2;
  project.compileType = 'mini';
  project.comileType = 'mini';
  project.compileOptions = { ...legacyCompile, ...(project.compileOptions || {}) };
  if (appId) {
    project.appid = appId;
    project.app_id = appId;
  }
  // release 包与 mp-weixin 同口径：合法域名校验必须开启。uni 生成的
  // mini.project.json 可能带 setting.urlCheck=false（开发期默认），此前注入
  // 只写 appid、check-mp-release-bundle 对支付宝又不查 urlCheck ⇒ release
  // 包带着关校验的项目配置也全绿。dev 模式不强制（本地调试要连局域网后端）。
  if (mode === 'release') {
    project.setting = { ...(project.setting || {}), urlCheck: true };
  }
  if (projectName) {
    project.projectname = projectName;
    project.projectName = projectName;
  }
  writeFileSync(file, `${JSON.stringify(project, null, 2)}\n`, 'utf8');
  console.log(
    `[inject-alipay-mp-env] ${file}: appid ${before || '(空)'} -> ${appId || before || '(空)'} ` +
      '(format 2 归一化完成)'
  );
  // 支付宝隐私功能开关在产物 app.json 的 usePrivacyCheck（官方《隐私协议开发指南》：
  // 不配置或 false 则隐私功能不启用，getPrivacySetting/onNeedPrivacyAuthorization
  // 整套接入在真机上从不生效）。manifest 已声明，此处对产物兜底注入，不依赖 uni
  // 是否透传该字段（2026-12-28 mp-alipay 差异面审查）。
  const appJsonFile = join(dirname(file), 'app.json');
  if (!existsSync(appJsonFile)) {
    const msg = `[inject-alipay-mp-env] 未找到产物 app.json，无法注入 usePrivacyCheck：${appJsonFile}`;
    if (mode === 'release') {
      console.error(msg);
      process.exit(1);
    }
    console.warn(msg);
    continue;
  }
  let appJson;
  try {
    appJson = JSON.parse(readFileSync(appJsonFile, 'utf8'));
  } catch {
    console.error(`[inject-alipay-mp-env] app.json 不是合法 JSON：${appJsonFile}`);
    process.exit(1);
  }
  if (appJson.usePrivacyCheck !== true) {
    appJson.usePrivacyCheck = true;
    writeFileSync(appJsonFile, `${JSON.stringify(appJson, null, 2)}\n`, 'utf8');
    console.log(`[inject-alipay-mp-env] ${appJsonFile}: usePrivacyCheck -> true`);
  }
}
