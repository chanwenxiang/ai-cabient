#!/usr/bin/env node
/**
 * 全量接口安全探测（P0 前置，测试计划 §11 / §14.2）。
 *
 * 按 `docs/testing/api-endpoint-registry.json` 逐端点探测，证据落盘
 * `output/testing/<runId>/api/<EP-id>.json`（时间、baseUrl、构建 SHA、请求/响应摘要、断言结果）。
 *
 * 安全默认：只探 GET（C2 未认证 + 可选 C1 带 token）；非 GET 端点默认跳过并在摘要里列出，
 * 需要时显式 `--include-non-get`（仍为未认证探测，不带 token 时不会触达业务写逻辑）。
 * 路径变量 `{xxx}` 替换为 `--placeholder`（默认 `__probe__`），避免误打真实 ID。
 *
 * 用法：
 *   node scripts/testing/run-api-sweep.mjs --base-url http://127.0.0.1:18080 --run-id 2026-12-16-local
 *   node scripts/testing/run-api-sweep.mjs --base-url https://host --run-id r1 --token <consumerToken>
 *   node scripts/testing/run-api-sweep.mjs --base-url ... --run-id r1 --only EP-0001,EP-0002
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const REGISTRY = join(ROOT, 'docs', 'testing', 'api-endpoint-registry.json');
const TAG = '[run-api-sweep]';

function gitSha() {
  try {
    return execFileSync('git', ['rev-parse', 'HEAD'], { cwd: ROOT, encoding: 'utf8' }).trim();
  } catch {
    return 'unknown';
  }
}

function arg(name, fallback = '') {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}

function hasFlag(name) {
  return process.argv.includes(`--${name}`);
}

function materialize(url, placeholder) {
  return url.replace(/\{[^}]+\}/g, placeholder).replace(/\/+/g, '/');
}

function leakCheck(text) {
  const patterns = [
    /org\.springframework\./,
    /java\.lang\.[A-Za-z]+Exception/,
    /PSQLException/,
    /SQLSyntaxErrorException/,
    /at [a-zA-Z0-9_.]+\([A-Za-z0-9_.]+\.java:\d+\)/
  ];
  return patterns.some((re) => re.test(text));
}

async function probe(url, { method, token, timeoutMs }) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  const started = Date.now();
  try {
    const headers = { Accept: 'application/json' };
    if (token) headers.Authorization = `Bearer ${token}`;
    const resp = await fetch(url, {
      method,
      headers,
      signal: controller.signal,
      redirect: 'manual'
    });
    const text = await resp.text().catch(() => '');
    return {
      ok: true,
      status: resp.status,
      durationMs: Date.now() - started,
      contentType: resp.headers.get('content-type') || '',
      bodySnippet: text.slice(0, 300),
      truncated: text.length > 300,
      leak: leakCheck(text)
    };
  } catch (e) {
    return {
      ok: false,
      error: e?.name === 'AbortError' ? `timeout(${timeoutMs}ms)` : String(e?.message || e),
      durationMs: Date.now() - started
    };
  } finally {
    clearTimeout(timer);
  }
}

async function main() {
  const baseUrl = arg('base-url').replace(/\/+$/, '');
  const runId = arg('run-id');
  if (!baseUrl || !runId) {
    console.error(
      `${TAG} 用法：--base-url <url> --run-id <id> [--token <bearer>] [--include-non-get] [--only EP-0001,...] [--placeholder __probe__] [--timeout 8000]`
    );
    process.exit(2);
  }
  if (!existsSync(REGISTRY)) {
    console.error(`${TAG} FAIL：缺少 ${REGISTRY}（先跑 collect-api-endpoints.mjs）`);
    process.exit(1);
  }
  const registry = JSON.parse(readFileSync(REGISTRY, 'utf8'));
  const includeNonGet = hasFlag('include-non-get');
  const only = new Set(arg('only').split(',').filter(Boolean));
  const placeholder = arg('placeholder', '__probe__');
  const timeoutMs = Number(arg('timeout', '8000')) || 8000;
  const token = arg('token', '') || process.env.TEST_AUTH_TOKEN || '';
  const outDir = join(ROOT, 'output', 'testing', runId, 'api');
  mkdirSync(outDir, { recursive: true });
  const sha = gitSha();

  const selected = [];
  const skipped = [];
  for (const ep of registry.entries) {
    if (only.size > 0 && !only.has(ep.id)) continue;
    if (ep.method !== 'GET' && !includeNonGet) {
      skipped.push(ep);
      continue;
    }
    selected.push(ep);
  }

  const leaks = [];
  const serverErrors = [];
  const transportErrors = [];
  for (const ep of selected) {
    const url = `${baseUrl}${materialize(ep.url, placeholder)}`;
    const cases = [];
    const unauth = await probe(url, { method: ep.method, token: '', timeoutMs });
    cases.push({ case: 'C2-UNAUTH', ...unauth });
    if (token) {
      const authed = await probe(url, { method: ep.method, token, timeoutMs });
      cases.push({ case: 'C1-AUTH', ...authed });
    }
    const evidence = {
      id: ep.id,
      method: ep.method,
      path: ep.url,
      url,
      service: ep.service,
      controller: ep.controller,
      category: ep.category,
      timestamp: new Date().toISOString(),
      baseUrl,
      gitSha: sha,
      cases
    };
    writeFileSync(join(outDir, `${ep.id}.json`), `${JSON.stringify(evidence, null, 2)}\n`, 'utf8');
    for (const c of cases) {
      if (!c.ok) transportErrors.push(`${ep.id} ${c.case} ${c.error}`);
      else {
        if (c.status >= 500) serverErrors.push(`${ep.id} ${c.case} HTTP ${c.status}`);
        if (c.leak) leaks.push(`${ep.id} ${c.case} 响应含堆栈/SQL 痕迹`);
      }
    }
  }

  const summary = {
    runId,
    baseUrl,
    gitSha: sha,
    timestamp: new Date().toISOString(),
    tokenProvided: Boolean(token),
    includeNonGet,
    probed: selected.length,
    skippedNonGet: skipped.length,
    serverErrors,
    transportErrors,
    leaks,
    skippedIds: skipped.map((e) => e.id)
  };
  writeFileSync(join(outDir, '_summary.json'), `${JSON.stringify(summary, null, 2)}\n`, 'utf8');
  console.log(
    `${TAG} 完成：探测 ${selected.length} 条（跳过非 GET ${skipped.length} 条），5xx=${serverErrors.length}，传输错误=${transportErrors.length}，泄漏=${leaks.length}；证据=${outDir}`
  );
  if (serverErrors.length || transportErrors.length || leaks.length) {
    for (const x of [...serverErrors, ...transportErrors, ...leaks].slice(0, 50)) {
      console.error(`${TAG} ISSUE ${x}`);
    }
    process.exit(1);
  }
}

main().catch((e) => {
  console.error(`${TAG} FAIL：${e?.stack || e}`);
  process.exit(1);
});
