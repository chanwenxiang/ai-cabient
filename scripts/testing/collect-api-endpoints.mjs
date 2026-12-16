#!/usr/bin/env node
/**
 * 全量端点采集（P0 前置，测试计划 §11 / §14.2 / §17）。
 *
 * 从 `services/<模块>/src/main/java` 下全部 `*Controller.java` 按**方法级注解**展开：
 *   - 类级 `@RequestMapping` 只作前缀分组；
 *   - `@GetMapping/@PostMapping/@PutMapping/@DeleteMapping/@PatchMapping` 逐个展开，
 *     支持数组写法 `@PostMapping({"/a", "/b"})`；
 *   - 多路径逐条产出 URL（不是只算类级根路径）。
 *
 * 产出 `docs/testing/api-endpoint-registry.json`：
 *   - 已有登记文件的 `disposition/httpStatus/assertion/evidence/issueRef/reason` 按 `METHOD URL` 合并保留；
 *   - 新增端点一律 `disposition: "UNPROCESSED"`（必须有人处置，不能空着）。
 *
 * 用法：
 *   node scripts/testing/collect-api-endpoints.mjs              # 生成/合并登记表
 *   node scripts/testing/collect-api-endpoints.mjs --check      # 只校验现状与登记表是否对齐（不写盘）
 */
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
export const DEFAULT_OUT = 'docs/testing/api-endpoint-registry.json';

const HTTP_MAPPING_RE = /@(Get|Post|Put|Delete|Patch)Mapping\b/g;

/** 等长空格替换注释（保行号）。 */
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

function readParenArgs(src, start) {
  let i = start;
  while (i < src.length && /\s/.test(src[i])) i++;
  if (src[i] !== '(') return { arg: null, end: start };
  let depth = 0;
  let inStr = null;
  let out = '';
  for (; i < src.length; i++) {
    const c = src[i];
    if (inStr) {
      out += c;
      if (c === '\\') {
        if (i + 1 < src.length) out += src[++i];
        continue;
      }
      if (c === inStr) inStr = null;
      continue;
    }
    if (c === '"' || c === "'") {
      inStr = c;
      out += c;
      continue;
    }
    if (c === '(') {
      depth++;
      if (depth === 1) continue;
    }
    if (c === ')') {
      depth--;
      if (depth === 0) return { arg: out, end: i + 1 };
    }
    out += c;
  }
  return { arg: out, end: i };
}

/** 从注解括号内容里取路径字面量（仅取位置参数或 value/path 属性，忽略 produces 等属性）。 */
export function extractPathsFromAnnotationArg(arg) {
  if (arg == null) return [''];
  const trimmed = arg.trim();
  if (!trimmed) return [''];
  let valueExpr = null;
  if (trimmed.startsWith('"') || trimmed.startsWith('{')) {
    // 位置参数：可能是 "x" 或 {"/a","/b"}
    if (trimmed.startsWith('{')) {
      const close = trimmed.indexOf('}');
      valueExpr = close >= 0 ? trimmed.slice(0, close + 1) : trimmed;
    } else {
      const m = trimmed.match(/^"(?:\\.|[^"\\])*"/);
      valueExpr = m ? m[0] : trimmed;
    }
  } else {
    const named = trimmed.match(/(?:^|,|\s)(?:value|path)\s*=\s*(\{[^}]*\}|"(?:\\.|[^"\\])*")/);
    if (named) valueExpr = named[1];
  }
  if (valueExpr == null) return [''];
  const lits = [...valueExpr.matchAll(/"((?:\\.|[^"\\])*)"/g)].map((m) => m[1]);
  if (lits.length === 0) return [''];
  return lits;
}

function joinUrl(prefix, sub) {
  const p = (prefix || '').replace(/\/+$/, '');
  const s = (sub || '').replace(/^\/+/, '');
  let out = `/${[p, s].filter(Boolean).join('/')}`;
  out = out.replace(/\/+/g, '/');
  if (out.length > 1 && out.endsWith('/')) out = out.slice(0, -1);
  return out;
}

export function classify(url) {
  if (url.startsWith('/api/v2/dev')) return 'dev-mock';
  if (url.startsWith('/api/v2/ops')) return 'ops';
  if (url.startsWith('/api/v2/merchant')) return 'merchant';
  if (url.startsWith('/internal')) return 'internal';
  if (url.startsWith('/jiangyi')) return 'jiangyi-compat';
  if (/callback|\/notify(\b|\/|$)/i.test(url)) return 'callback';
  if (url.startsWith('/api/v2')) return 'consumer';
  return 'public';
}

/** 解析一个 Controller 源文件 → [{method,url,controller,file}]（file 由调用方补）。 */
export function parseControllerSource(src, controllerName = '') {
  const clean = maskComments(src);
  const classPos = clean.search(/\bclass\s+[A-Za-z_$][\w$]*/);
  const header = classPos >= 0 ? clean.slice(0, classPos) : clean;
  let classPrefixes = [''];
  const classReq = header.match(/@RequestMapping\b/g) || [];
  if (classReq.length > 0) {
    const idx = header.lastIndexOf('@RequestMapping');
    const { arg } = readParenArgs(header, idx + '@RequestMapping'.length);
    classPrefixes = extractPathsFromAnnotationArg(arg);
  }
  const results = [];
  const re = new RegExp(HTTP_MAPPING_RE.source, 'g');
  let m;
  while ((m = re.exec(clean)) !== null) {
    const method = m[1].toUpperCase();
    const { arg, end } = readParenArgs(clean, m.index + m[0].length);
    const subs = extractPathsFromAnnotationArg(arg);
    for (const prefix of classPrefixes) {
      for (const sub of subs) {
        results.push({ method, url: joinUrl(prefix, sub), controller: controllerName });
      }
    }
    re.lastIndex = Math.max(re.lastIndex, end);
  }
  return results;
}

function walkControllers(root) {
  const out = [];
  for (const svcEnt of readdirSync(join(root, 'services'), { withFileTypes: true })) {
    if (!svcEnt.isDirectory()) continue;
    const mainJava = join(root, 'services', svcEnt.name, 'src', 'main', 'java');
    if (!existsSync(mainJava)) continue;
    const walk = (dir) => {
      for (const e of readdirSync(dir, { withFileTypes: true })) {
        const full = join(dir, e.name);
        if (e.isDirectory()) walk(full);
        else if (e.name.endsWith('Controller.java')) out.push({ service: svcEnt.name, full });
      }
    };
    walk(mainJava);
  }
  return out;
}

/** 扫描仓库 services 下全部 Controller，返回去重后的端点清单。 */
export function collectEndpoints(root = ROOT) {
  const files = walkControllers(root);
  const map = new Map();
  for (const { service, full } of files) {
    const src = readFileSync(full, 'utf8');
    const controller = full
      .split(/[\\/]/)
      .pop()
      .replace(/\.java$/, '');
    for (const ep of parseControllerSource(src, controller)) {
      const key = `${ep.method} ${ep.url}`;
      if (!map.has(key)) {
        map.set(key, {
          method: ep.method,
          url: ep.url,
          service,
          controller: ep.controller,
          file: relative(root, full).replace(/\\/g, '/'),
          category: classify(ep.url)
        });
      }
    }
  }
  return [...map.values()].sort(
    (a, b) =>
      a.service.localeCompare(b.service) ||
      a.url.localeCompare(b.url) ||
      a.method.localeCompare(b.method)
  );
}

function gitSha(root) {
  try {
    return execFileSync('git', ['rev-parse', 'HEAD'], { cwd: root, encoding: 'utf8' }).trim();
  } catch {
    return 'unknown';
  }
}

function buildRegistry(collected, existing, root) {
  const prevByKey = new Map((existing?.entries || []).map((e) => [`${e.method} ${e.url}`, e]));
  let nextId =
    Math.max(
      0,
      ...(existing?.entries || []).map((e) => Number(String(e.id).replace(/\D/g, '')) || 0)
    ) + 1;
  const entries = collected.map((ep) => {
    const key = `${ep.method} ${ep.url}`;
    const prev = prevByKey.get(key);
    return {
      id: prev?.id || `EP-${String(nextId++).padStart(4, '0')}`,
      method: ep.method,
      url: ep.url,
      service: ep.service,
      controller: ep.controller,
      file: ep.file,
      category: ep.category,
      disposition: prev?.disposition || 'UNPROCESSED',
      httpStatus: prev?.httpStatus ?? null,
      assertion: prev?.assertion ?? null,
      evidence: prev?.evidence ?? null,
      issueRef: prev?.issueRef ?? null,
      reason: prev?.reason ?? null
    };
  });
  const byService = {};
  const byCategory = {};
  for (const e of entries) {
    byService[e.service] = (byService[e.service] || 0) + 1;
    byCategory[e.category] = (byCategory[e.category] || 0) + 1;
  }
  return {
    meta: {
      generatedAt: new Date().toISOString(),
      gitSha: gitSha(root),
      source: 'services/**/*Controller.java 方法级注解展开',
      totalUrls: entries.length,
      byService,
      byCategory
    },
    entries
  };
}

function main() {
  const args = process.argv.slice(2);
  const check = args.includes('--check');
  const outIdx = args.indexOf('--out');
  const outRel = outIdx >= 0 ? args[outIdx + 1] : DEFAULT_OUT;
  const outAbs = resolve(ROOT, outRel);
  const collected = collectEndpoints(ROOT);
  if (collected.length === 0) {
    console.error('[collect-api-endpoints] FAIL：未解析到任何端点（解析器漂移）');
    process.exit(1);
  }
  const existing = existsSync(outAbs) ? JSON.parse(readFileSync(outAbs, 'utf8')) : null;
  const registry = buildRegistry(collected, existing, ROOT);
  if (check) {
    const prevKeys = new Set((existing?.entries || []).map((e) => `${e.method} ${e.url}`));
    const curKeys = new Set(collected.map((e) => `${e.method} ${e.url}`));
    const missing = [...curKeys].filter((k) => !prevKeys.has(k));
    const stale = [...prevKeys].filter((k) => !curKeys.has(k));
    if (missing.length || stale.length) {
      for (const k of missing) console.error(`[collect-api-endpoints] FAIL 登记表缺端点：${k}`);
      for (const k of stale)
        console.error(`[collect-api-endpoints] FAIL 登记表有代码已不存在的端点：${k}`);
      process.exit(1);
    }
    console.log(`[collect-api-endpoints] OK：登记表与当前代码对齐（${curKeys.size} URL）`);
    return;
  }
  if (!existing) mkdirSync(dirname(outAbs), { recursive: true });
  writeFileSync(outAbs, `${JSON.stringify(registry, null, 2)}\n`, 'utf8');
  console.log(
    `[collect-api-endpoints] 写入 ${outRel}：${registry.meta.totalUrls} URL（${Object.entries(
      registry.meta.byService
    )
      .map(([k, v]) => `${k}=${v}`)
      .join(', ')}）`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) main();
