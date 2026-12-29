#!/usr/bin/env node
/**
 * 支付宝小程序 appid **构建期注入点**（与 `inject-miniapp-env.mjs` 同思路）。
 *
 * A-4（2026-12-29 用户确认）：`2021007118617439` 是消费者真实端 mp-alipay 的
 * appid（公开标识、非密钥），已写入 `src/manifest.json` 的 mp-alipay.appid；
 * 已弃用壳 `clients/alipay-mp-shell` 历史上共用同一 appid，壳不用了，真实端
 * release 覆盖壳线上版本为预期，**不再要求 ACK、不得再被同 appid 误拦**。
 *
 * 做法：改构建产物 `dist/{build,dev}/mp-alipay/mini.project.json`（已被 .gitignore 忽略）。
 * 环境变量未配时回落已确认 appid（不再发 touristappid 游客包，也不因缺 secret
 * 拦 release）；release 若 env 显式配了**其它** appid 则 fail-closed，防误填
 * 网页应用/壳外账号发布到错误小程序。
 *
 * 环境变量（优先级从高到低，缺省回落已确认 appid）：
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

/** 消费者真实端 mp-alipay 已确认 appid（2026-12-29 用户确认；公开标识，非密钥）。 */
const CONFIRMED_CONSUMER_ALIPAY_APPID = '2021007118617439';

/**
 * A-4：壳（clients/alipay-mp-shell）已弃用且不用了，壳残留 app_id 与真实端
 * 相同是历史共用；用户已确认该 appid 归真实端，release 直接放行（覆盖壳为
 * 预期），不再要求 ALIPAY_SHELL_DEPRECATED_ACK。反之 release 显式配了其它
 * appid 必须 fail-closed，防误填网页应用 appid 发布到错误账号。
 */
function assertReleaseAppId(appId) {
  if (mode !== 'release') return;
  if (appId === CONFIRMED_CONSUMER_ALIPAY_APPID) {
    console.log(
      '[inject-alipay-mp-env] appid 已确认归消费者真实端；已弃用壳同 appid 不再拦截，发布覆盖壳为预期。'
    );
    return;
  }
  console.error(
    `[inject-alipay-mp-env] release appid 与已确认消费者真实端 appid 不一致：${appId || '(空)'}。\n` +
      '  请核对 MP_ALIPAY_APPID_CONSUMER / MP_ALIPAY_APPID，勿填网页应用或其它小程序 appid；\n' +
      '  不配则自动回落已确认 appid。'
  );
  process.exit(1);
}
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
// touristappid 是 uni 在 appid 为空时写的游客占位值，误填进 env 时不得当真 appid 注入；
// 未配 env 时回落已确认真实端 appid（公开标识），release 不再因缺 secret 被拦。
const appId = rawAppId && rawAppId !== 'touristappid' ? rawAppId : CONFIRMED_CONSUMER_ALIPAY_APPID;
assertReleaseAppId(appId); // A-4：已确认 appid 直接放行，异值 release fail-closed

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

// appId 恒非空：env 未配/误填 touristappid 时已回落已确认真实端 appid。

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
