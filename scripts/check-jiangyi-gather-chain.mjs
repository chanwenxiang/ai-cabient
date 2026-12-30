#!/usr/bin/env node
/**
 * 门禁：将邑采集链红线（D8-06 / §14.2 P0 前置）。
 *
 * 判据（任一退化即红）：
 *   ① `services/` 源码（去注释后）零 `deleteBatchNoNew` 命中——该厂商接口会清批次标记，
 *      全仓禁止由我方代码自动调用（`scripts/jiangyi-gather-r5.mjs` 是需 `--yes` 的人工工具，不在 services 内）。
 *   ② 出向登记册 `scripts/jiangyi-outbound-registry.json` 中 `deleteBatchNoNew` 必须登记，
 *      且状态不得为 `implemented`（防「先接了再改状态」绕过 ①）。
 *   ③ `gather-finish-notify` 回调链不得悬空：若 `services/` 出现该路径，trade-service 控制器
 *      必须有同路径映射（防 2026-12-15 MA-654 同型「转发到不存在的端点、异常被吞仍回 202」回归）。
 *
 * 用法：node scripts/check-jiangyi-gather-chain.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const DEFAULT_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-jiangyi-gather-chain]';
const FORBIDDEN = 'deleteBatchNoNew';
const GATHER_FINISH_PATH = '/internal/v1/jiangyi/gather-finish-notify';
const REGISTRY_REL = 'scripts/jiangyi-outbound-registry.json';

const SCAN_EXTS = ['.java', '.kt', '.xml', '.yml', '.yaml', '.properties', '.conf', '.sql'];

/** 等长空格替换注释（保行号）；覆盖行注释与块注释。 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  while (i < src.length) {
    if (src.startsWith('//', i)) {
      while (i < src.length && src[i] !== '\n') {
        out += ' ';
        i++;
      }
    } else if (src.startsWith('/*', i)) {
      out += '  ';
      i += 2;
      while (i < src.length && !src.startsWith('*/', i)) {
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) {
        out += '  ';
        i += 2;
      }
    } else {
      out += src[i];
      i++;
    }
  }
  return out;
}

/** XML/YAML 注释遮蔽（`<!-- -->` 与行首 `#`）。 */
export function maskXmlYamlComments(src) {
  return src
    .replace(/<!--[\s\S]*?-->/g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/^[ \t]*#.*$/gm, (m) => m.replace(/[^\n]/g, ' '));
}

function stripForExt(src, ext) {
  return ext === '.xml' || ext === '.yml' || ext === '.yaml' || ext === '.properties'
    ? maskXmlYamlComments(maskComments(src))
    : maskComments(src);
}

function walk(root, rel, out = []) {
  const dir = join(root, rel);
  if (!existsSync(dir)) return out;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    if (['target', 'node_modules', '.git', 'dist'].includes(ent.name)) continue;
    const r = rel ? `${rel}/${ent.name}` : ent.name;
    if (ent.isDirectory()) walk(root, r, out);
    else if (SCAN_EXTS.some((e) => ent.name.endsWith(e))) out.push(r);
  }
  return out;
}

function lineOf(text, index) {
  return text.slice(0, index).split('\n').length;
}

/** 在已去注释源码里定位禁用标识（返回 1-based 行号）。 */
export function findForbiddenHits(src, ext) {
  const clean = stripForExt(src, ext);
  const hits = [];
  let idx = 0;
  while ((idx = clean.indexOf(FORBIDDEN, idx)) !== -1) {
    hits.push(lineOf(clean, idx));
    idx += FORBIDDEN.length;
  }
  return hits;
}

/** 从 trade 控制器源码收集映射路径（类级前缀 + 方法级注解字面量）。 */
export function extractRoutes(src) {
  const clean = maskComments(src);
  const classMatch = clean.match(
    /@RequestMapping\s*\(\s*(?:value\s*=\s*|path\s*=\s*)?["']([^"']+)["']/
  );
  if (!classMatch) return [];
  const prefix = classMatch[1];
  const routes = [];
  const annRe = /@(Get|Post|Put|Delete|Patch)Mapping(?:\s*\(([^)]*)\))?/g;
  for (const m of clean.matchAll(annRe)) {
    const arg = m[2] ?? '';
    const quoted = [...arg.matchAll(/["']([^"']*)["']/g)].map((x) => x[1]);
    const subs = quoted.length ? quoted : [''];
    for (const sub of subs) {
      const full = `${prefix}${sub}`.replace(/\/+/g, '/');
      routes.push(full.length > 1 && full.endsWith('/') ? full.slice(0, -1) : full);
    }
  }
  return routes;
}

/**
 * 纯判定：给定扫描到源文件与登记册，输出违规说明列表。
 * @param {{rel:string, text:string}[]} sources
 * @param {object|null} registry
 */
export function evaluate(sources, registry) {
  const problems = [];
  const forbiddenHits = [];
  const finishNotifyFiles = [];
  const tradeRoutes = new Set();

  for (const { rel, text } of sources) {
    const ext = rel.slice(rel.lastIndexOf('.'));
    for (const line of findForbiddenHits(text, ext)) {
      forbiddenHits.push(`${rel}:${line}`);
    }
    if (stripForExt(text, ext).includes('gather-finish-notify')) {
      finishNotifyFiles.push(rel);
    }
    if (rel.includes('services/trade-service/') && rel.endsWith('.java')) {
      for (const r of extractRoutes(text)) tradeRoutes.add(r);
    }
  }

  for (const loc of forbiddenHits) {
    problems.push(
      `禁止调用厂商 deleteBatchNoNew（清批次标记）却在 services/ 命中：${loc} —— 该接口只允许人工 --yes 工具，禁止自动化代码调用`
    );
  }

  const registryOk =
    registry &&
    Array.isArray(registry.entries) &&
    registry.entries.some((e) => typeof e.path === 'string' && e.path.endsWith(`/${FORBIDDEN}`));
  if (!registryOk) {
    problems.push(
      `出向登记册 ${REGISTRY_REL} 缺少 /${FORBIDDEN} 条目（登记册丢失或路径改名，红线失去对账锚点）`
    );
  } else {
    const entry = registry.entries.find(
      (e) => typeof e.path === 'string' && e.path.endsWith(`/${FORBIDDEN}`)
    );
    if (entry.status === 'implemented') {
      problems.push(
        `登记册把 /${FORBIDDEN} 标成 implemented —— 该接口禁止接入，状态必须保持 absent/vendor-side`
      );
    }
  }

  if (finishNotifyFiles.length > 0 && !tradeRoutes.has(GATHER_FINISH_PATH)) {
    problems.push(
      `发现 gather-finish-notify 引用（${finishNotifyFiles.join(', ')}），但 trade-service 控制器无 ${GATHER_FINISH_PATH} 映射 —— 悬空转发/断链（MA-654 同型）`
    );
  }

  return problems;
}

function loadSources(root) {
  const servicesDir = join(root, 'services');
  if (!existsSync(servicesDir)) {
    console.error(`${TAG} FAIL：找不到 services/ 目录（fail-closed）`);
    process.exit(1);
  }
  return walk(root, 'services').map((rel) => ({
    rel,
    text: readFileSync(join(root, rel), 'utf8')
  }));
}

function run() {
  // 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根；
  // 夹具把门禁复制进沙箱 scripts/ 后 spawn，DEFAULT_ROOT 即沙箱根。
  const root = DEFAULT_ROOT;
  const sources = loadSources(root);
  if (sources.length === 0) {
    console.error(`${TAG} FAIL：services/ 扫描到 0 个源文件（解析器漂移，fail-closed）`);
    process.exit(1);
  }
  const registryPath = join(root, REGISTRY_REL);
  if (!existsSync(registryPath)) {
    console.error(`${TAG} FAIL：找不到 ${REGISTRY_REL}（fail-closed）`);
    process.exit(1);
  }
  const registry = JSON.parse(readFileSync(registryPath, 'utf8'));
  const problems = evaluate(sources, registry);
  if (problems.length > 0) {
    for (const p of problems) console.error(`${TAG} FAIL ${p}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：services/ ${sources.length} 个源文件零 deleteBatchNoNew 调用点；登记册状态与 gather-finish-notify 链一致（${relative(root, join(registryPath))}）`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
