#!/usr/bin/env node
/**
 * 门禁：商户端 clearSession 必须清干净跨账号状态（尤其组织筛选）。
 *
 * 背景（2026-12-15 审查 P1-4）：共用手机换账号/登出后 `merchant_org_filter` 没清，
 * 新账号首屏按上一账号组织收窄，列表全空。
 *
 * 判据：解析 merchant-api.ts 中 `export function clearSession()` 方法体，必须包含：
 *   TOKEN_KEY、USER_KEY、COOKIE_AUTH_KEY、'merchant_me'、clearDictOverrides()、
 *   clearPreferredDeviceId()、setOrgFilter('')（或显式 removeStorageSync('merchant_org_filter')）。
 *
 *   node scripts/check-merchant-clear-session.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-merchant-clear-session]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TARGET = 'clients/merchant-mp/src/utils/merchant-api.ts';

const REQUIRED = [
  { name: 'TOKEN_KEY', test: /\bTOKEN_KEY\b/ },
  { name: 'USER_KEY', test: /\bUSER_KEY\b/ },
  { name: 'COOKIE_AUTH_KEY', test: /\bCOOKIE_AUTH_KEY\b/ },
  { name: "'merchant_me'", test: /['"]merchant_me['"]/ },
  { name: 'clearDictOverrides()', test: /\bclearDictOverrides\s*\(/ },
  { name: 'clearPreferredDeviceId()', test: /\bclearPreferredDeviceId\s*\(/ },
  {
    name: "组织筛选清理（setOrgFilter('') 或 removeStorageSync('merchant_org_filter')）",
    test: /\bsetOrgFilter\s*\(\s*['"]{2}\s*\)|removeStorageSync\s*\(\s*['"]merchant_org_filter['"]\s*\)/
  }
];

/** 抽取 clearSession 函数体（花括号匹配，忽略字符串字面量里的花括号干扰极小）。 */
export function extractClearSessionBody(src) {
  const clean = src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
  const m = /\bexport\s+function\s+clearSession\s*\([^)]*\)\s*(?::[^{]+)?\{/.exec(clean);
  if (!m) return null;
  const open = clean.indexOf('{', m.index);
  let depth = 0;
  for (let i = open; i < clean.length; i++) {
    if (clean[i] === '{') depth++;
    else if (clean[i] === '}') {
      depth--;
      if (depth === 0) return clean.slice(open + 1, i);
    }
  }
  return null;
}

/** 纯判定：返回缺失项名称列表。 */
export function evaluateClearSession(src) {
  const body = extractClearSessionBody(src);
  if (!body) return ['clearSession 函数找不到（解析器漂移）'];
  return REQUIRED.filter((r) => !r.test.test(body)).map((r) => r.name);
}

function run() {
  const src = readFileSync(join(ROOT, TARGET), 'utf8');
  const missing = evaluateClearSession(src);
  if (missing.length) {
    console.error(`${TAG} FAIL：${TARGET} clearSession 缺少清理项：`);
    for (const m of missing) console.error(`  - ${m}`);
    console.error('换账号/登出会残留上一账号状态（组织筛选尤其会导致首屏列表为空）');
    process.exit(1);
  }
  console.log(
    `${TAG} OK：clearSession 已清理 token/用户/字典/常驻柜/组织筛选（${REQUIRED.length} 项齐备）`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
