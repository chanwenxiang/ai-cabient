#!/usr/bin/env node
/**
 * 门禁：jiangyi-gateway → trade 内部接口路径契约。
 *
 * 背景（2026-12-15 MA-654）：旧学习链 §12B.8 退场时删掉了 trade 的
 * `POST /internal/v1/jiangyi/gather-finish-notify`，但网关 `TradeInternalClient`
 * 与 `GatherNotifyController` 仍保留转发，异常被吞后照样回 202 ⇒ 断链长期无人发现。
 *
 * 判据：网关客户端源码中出现的每个 `/internal/...` 字符串路径，必须在 trade-service
 * 控制器映射中找到同模板端点（路径变量归一成 `{}`，忽略 query 串）。
 * 任一悬空路径判红。
 *
 *   node scripts/check-gateway-internal-path-contract.mjs
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-gateway-internal-path-contract]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TRADE_MAIN = 'services/trade-service/src/main/java';
const GATEWAY_CLIENT =
  'services/jiangyi-gateway/src/main/java/com/aicabinet/jiangyi/client/TradeInternalClient.java';

function stripComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

function normalizePath(raw) {
  let p = raw.split('?')[0].trim();
  p = p.replace(/\{[^}]+\}/g, '{}');
  p = p.replace(/\/+/g, '/');
  if (p.length > 1 && p.endsWith('/')) p = p.slice(0, -1);
  return p;
}

/** 从网关客户端源码提取 `/internal/...` 调用路径。 */
export function extractGatewayInternalPaths(src) {
  const clean = stripComments(src);
  const out = new Set();
  for (const m of clean.matchAll(/["'](\/internal\/[^"']+)["']/g)) {
    out.add(normalizePath(m[1]));
  }
  return [...out].sort();
}

/** 从 trade 控制器源码收集映射路径（类级 @RequestMapping + 方法级映射）。 */
export function extractTradeMappings(src) {
  const clean = stripComments(src);
  const paths = new Set();
  const classPrefix = (clean.match(/@RequestMapping\s*\(\s*(?:value\s*=\s*)?["']([^"']+)["']/) ||
    [])[1];
  if (!classPrefix) return [];
  const annRe = /@(Get|Post|Put|Delete|Patch)Mapping(?:\s*\(([^)]*)\))?/g;
  for (const m of clean.matchAll(annRe)) {
    const arg = m[2] ?? '';
    const lit = arg.match(/["']([^"']*)["']/);
    // 裸注解（@PostMapping 无参）= 直接挂在类级前缀上（如 OpsAlertInternalController）
    const sub = lit ? lit[1] : '';
    paths.add(normalizePath((classPrefix + sub).replace(/\/+/g, '/')));
  }
  // 方法级 @RequestMapping（少见但合法）
  for (const m of clean.matchAll(/@RequestMapping\s*\(([^)]*)\)/g)) {
    const arg = m[1];
    if (/\bclass\b/.test(arg)) continue;
    if (!/method\s*=|RequestMethod\./.test(arg)) continue;
    const lit = arg.match(/["']([^"']*)["']/);
    if (!lit) continue;
    paths.add(normalizePath((classPrefix + lit[1]).replace(/\/+/g, '/')));
  }
  return [...paths];
}

/** 纯判定：调用方路径必须在 trade 映射集合内。 */
export function evaluate(callerPaths, tradePaths) {
  const known = new Set(tradePaths.map(normalizePath));
  return callerPaths
    .map(normalizePath)
    .filter((p) => !known.has(p))
    .sort()
    .map(
      (p) =>
        `网关转发路径在 trade 侧无对应端点：${p} —— 断链（gateway 调用会 404 被吞）；` +
        `请补回 trade 端点或删除网关残留`
    );
}

function walkJava(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, ent.name);
    if (ent.isDirectory()) {
      if (['node_modules', 'target'].includes(ent.name)) continue;
      walkJava(p, out);
    } else if (ent.name.endsWith('.java')) out.push(p);
  }
  return out;
}

function run() {
  const gatewayPath = join(ROOT, GATEWAY_CLIENT);
  if (!existsSync(gatewayPath)) {
    console.error(`${TAG} FAIL：找不到 ${GATEWAY_CLIENT}`);
    process.exit(1);
  }
  const callerPaths = extractGatewayInternalPaths(readFileSync(gatewayPath, 'utf8'));
  if (callerPaths.length === 0) {
    console.error(`${TAG} FAIL：网关客户端解析出 0 条 /internal 路径（解析器漂移）`);
    process.exit(1);
  }
  const tradePaths = walkJava(join(ROOT, TRADE_MAIN))
    .filter((f) => {
      const src = readFileSync(f, 'utf8');
      return src.includes('/internal/');
    })
    .flatMap((f) => extractTradeMappings(readFileSync(f, 'utf8')));
  if (tradePaths.length === 0) {
    console.error(`${TAG} FAIL：trade 控制器解析出 0 条映射（解析器漂移）`);
    process.exit(1);
  }
  const problems = evaluate(callerPaths, tradePaths);
  if (problems.length) {
    for (const p of problems) console.error(`${TAG} FAIL ${p}`);
    console.error(`${TAG} 共 ${problems.length} 条悬空内部路径（${relative(ROOT, gatewayPath)}）`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：网关 ${callerPaths.length} 条内部调用路径全部命中 trade 控制器映射（共 ${tradePaths.length} 条）`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
