#!/usr/bin/env node
/**
 * 门禁：小程序页面/组件**不得直打公开配置接口**，必须走进程内缓存层（2026-12-10 消费者端审查 §23 立项）。
 *
 * 🔴 缺陷类（修的是这一类，不是这一处）：
 *   2026-12-10 §23 实测 consumer-mp 有 **7 处**页面每次 onShow 直打 `consumerPublicConfig()`
 *   （recharge / login(H5) / messages / mine / index / open-prep-drawer / result）。
 *   危害有二：① 每页各自多打一次请求（同一份开关被重复拉取）；
 *   ② 公开配置失败时整页挂 —— `messages` 的 `Promise.all` 曾因公开配置失败而整页失败。
 *   修法统一为 `loadConsumerFlags()`（进程内缓存，命中零请求；失败回空表 ⇒ 各 resolve* 回落默认）。
 *
 *   「不直打」原先只靠 6 个分散单测各自 `not.toContain('consumerApi.consumerPublicConfig(')`
 *   守护 —— **新页面没有单测就等于没守**（修实例不修模式，第 8 处只是时间问题），
 *   故固化成一道全局判据。
 *
 * 判据：
 *   R1 扫描 `clients/{consumer,merchant}-mp/src/{pages,components}` 递归下的 .vue / .ts
 *      （排除 .test.ts），
 *      剥注释后出现 `consumerPublicConfig(` / `merchantPublicConfig(` 即红。
 *      合法调用点只有两个，都在 utils 下、天然不在扫描范围：
 *        · `utils/consumer-api.ts` / `utils/merchant-api.ts` —— API 定义
 *        · `utils/feature-flags.ts` / `utils/merchant-config.ts` —— 缓存层实现
 *   R2 锚点下限：各端扫描到的文件数必须 ≥ 下限（防「路径写错 → 解析出 0 条 → 恒绿」）。
 *   R3 缓存层必须真实存在且确实调用了该公开配置接口（防「缓存层被删 → 判据失去意义仍绿」）。
 *
 * 零容忍（双端 2026-12-10 实测均已为 0），不做棘轮。
 *
 *   node scripts/check-mp-public-config-cache.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-mp-public-config-cache]';

/** 扫描目标：api 名 / 缓存层路径 / 文件数锚点下限（2026-12-10 实测：consumer 32 / merchant 47）。 */
export const TARGETS = [
  {
    app: 'consumer-mp',
    api: 'consumerPublicConfig',
    cacheLayer: 'clients/consumer-mp/src/utils/feature-flags.ts',
    minFiles: 25
  },
  {
    app: 'merchant-mp',
    api: 'merchantPublicConfig',
    cacheLayer: 'clients/merchant-mp/src/utils/merchant-config.ts',
    minFiles: 35
  }
];

const SCAN_DIRS = ['pages', 'components'];
const SCAN_EXT = ['.vue', '.ts'];

/** 单行注释剥离：跟踪引号状态，避免把字符串里的 `//`（如 URL）误判成注释起点。 */
function stripLineComment(line) {
  let inS = false;
  let inD = false;
  let inT = false;
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (c === '\\') {
      i++;
      continue;
    }
    if (!inD && !inT && c === "'") inS = !inS;
    else if (!inS && !inT && c === '"') inD = !inD;
    else if (!inS && !inD && c === '`') inT = !inT;
    else if (!inS && !inD && !inT && c === '/' && line[i + 1] === '/') return line.slice(0, i);
  }
  return line;
}

/**
 * 剥 JS 块注释 / 单行注释 / vue 模板注释。
 * 块注释与模板注释替换为**等行数空格**，保证报错行号不漂。
 */
export function stripComments(text) {
  const blank = (m) => m.replace(/[^\n]/g, ' ');
  let out = text.replace(/\/\*[\s\S]*?\*\//g, blank);
  out = out.replace(/<!--[\s\S]*?-->/g, blank);
  return out.split('\n').map(stripLineComment).join('\n');
}

/** 在（已剥注释的）文本里找对 api 的直接调用，返回命中行（含行号，便于定位）。 */
export function findDirectCalls(text, api) {
  const re = new RegExp(`\\b${api}\\s*\\(`);
  const hits = [];
  const lines = text.split('\n');
  for (let i = 0; i < lines.length; i++) {
    if (re.test(lines[i])) hits.push({ line: i + 1, text: lines[i].trim() });
  }
  return hits;
}

/** 递归收集某端 `src/{pages,components}` 下待扫文件（排除 .test.ts）。 */
export function collectFiles(appRoot) {
  const out = [];
  const walk = (dir) => {
    if (!existsSync(dir)) return;
    for (const f of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, f.name);
      if (f.isDirectory()) walk(p);
      else if (SCAN_EXT.some((e) => f.name.endsWith(e)) && !f.name.endsWith('.test.ts'))
        out.push(p);
    }
  };
  for (const d of SCAN_DIRS) walk(join(appRoot, 'src', d));
  return out;
}

/** 纯判定：给已收集好的材料，返回问题清单（空数组 = 绿）。 */
export function evaluate({ targets, filesByApp, cacheLayerOk }) {
  const problems = [];
  for (const t of targets) {
    const files = filesByApp[t.app] || [];
    if (files.length < t.minFiles) {
      problems.push(
        `R2 锚点：${t.app} 只扫到 ${files.length} 个文件（< 下限 ${t.minFiles}）—— 扫描路径可能已失效`
      );
    }
    if (!cacheLayerOk[t.app]) {
      problems.push(
        `R3 缓存层：${t.cacheLayer} 不存在或未调用 ${t.api}() —— 判据失去意义（缓存层被删/改名）`
      );
    }
    for (const { file, hits } of files) {
      for (const h of hits) {
        problems.push(`R1 直打：${file}:${h.line} ${h.text}`);
      }
    }
  }
  return problems;
}

function main() {
  const filesByApp = {};
  const cacheLayerOk = {};
  for (const t of TARGETS) {
    filesByApp[t.app] = collectFiles(join(root, 'clients', t.app)).map((f) => ({
      file: relative(root, f).replace(/\\/g, '/'),
      hits: findDirectCalls(stripComments(readFileSync(f, 'utf8')), t.api)
    }));
    const layer = join(root, t.cacheLayer);
    cacheLayerOk[t.app] =
      existsSync(layer) &&
      new RegExp(`\\b${t.api}\\s*\\(`).test(stripComments(readFileSync(layer, 'utf8')));
  }

  const problems = evaluate({ targets: TARGETS, filesByApp, cacheLayerOk });
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  ${problems.join('\n  ')}\n`);
    process.exit(1);
  }
  const c = filesByApp['consumer-mp'].length;
  const m = filesByApp['merchant-mp'].length;
  console.log(
    `${TAG} OK：双端 pages+components 共 ${c + m} 个文件零直打公开配置` +
      `（consumer-mp ${c} / merchant-mp ${m}），缓存层均在位`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
