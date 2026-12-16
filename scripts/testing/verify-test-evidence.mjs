#!/usr/bin/env node
/**
 * 测试证据机器校验（P0 前置，测试计划 §14.2）。
 *
 * 校验四张登记表：
 *   1. mainline-scene-registry.json：每条必须有处置状态；PASS 必须有截图 + 跨端断言；
 *      FAIL 必须挂 MA-xxx / TEST-xxx；BLOCKED / N/A 必须写原因。
 *   2. api-endpoint-registry.json：必须与当前代码采集结果全量对齐（缺/多都判红）；
 *      每条不得 UNPROCESSED；PASS 必须有 HTTP 状态 + 断言 + 证据。
 *   3. mp-page-inventory.json：必须覆盖 pages.json 全部页面；PASS 必须有截图。
 *   4. non-rest-registry.json：WS/Actuator/MQTT 每条必须有处置结论与证据口径。
 *
 * 任一缺口 exit 1，并逐行打印缺口。
 *
 * 用法：
 *   node scripts/testing/verify-test-evidence.mjs             # 校验 docs/testing 登记表
 *   node scripts/testing/verify-test-evidence.mjs --self-test # 跑五个方向的夹具自测
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { collectEndpoints } from './collect-api-endpoints.mjs';
import { collectAllPages } from './collect-mp-pages.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const TAG = '[verify-test-evidence]';
const DIR = join(ROOT, 'docs', 'testing');
const ALLOWED = new Set(['PASS', 'FAIL', 'BLOCKED', 'N/A', 'UNPROCESSED']);
const ISSUE_RE = /^(MA|TEST)-\d+$/;
const SCREENSHOT_RE = /\.(png|jpe?g|webp|gif)$/i;

function evidencePaths(evidence) {
  const arr = Array.isArray(evidence) ? evidence : evidence ? [evidence] : [];
  return arr
    .map((e) => (typeof e === 'string' ? e : e && typeof e === 'object' ? e.path : ''))
    .filter(Boolean);
}

function hasText(v) {
  return typeof v === 'string' ? v.trim().length > 0 : v != null;
}

/** 纯校验：返回缺口说明数组（空数组=通过）。 */
export function verifyEvidence({
  scenes,
  endpoints,
  pages,
  nonRest,
  currentEndpointKeys,
  currentPageKeys
}) {
  const gaps = [];

  // ── 1. 主线场景 ──
  const sceneList = scenes?.scenes;
  if (!Array.isArray(sceneList) || sceneList.length === 0) {
    gaps.push('mainline-scene-registry.json 缺少 scenes 或为空');
  } else {
    for (const s of sceneList) {
      const id = s.id || '(缺 id)';
      const status = s.status;
      if (!ALLOWED.has(status)) {
        gaps.push(`主线场景 ${id} 状态非法/缺失：${JSON.stringify(status)}`);
        continue;
      }
      if (status === 'UNPROCESSED') {
        gaps.push(`主线场景 ${id} 未处置（UNPROCESSED）`);
        continue;
      }
      const ev = evidencePaths(s.evidence);
      if (status === 'PASS') {
        if (!ev.some((p) => SCREENSHOT_RE.test(p))) {
          gaps.push(`主线场景 ${id} PASS 但缺少截图证据`);
        }
        if (!hasText(s.crossEnd)) {
          gaps.push(`主线场景 ${id} PASS 但缺少跨端断言（crossEnd）`);
        }
      } else if (status === 'FAIL') {
        if (!ISSUE_RE.test(String(s.issueRef || ''))) {
          gaps.push(`主线场景 ${id} FAIL 但未挂 MA-xxx/TEST-xxx：${JSON.stringify(s.issueRef)}`);
        }
      } else if (status === 'BLOCKED' || status === 'N/A') {
        if (!hasText(s.reason)) gaps.push(`主线场景 ${id} ${status} 但未写原因`);
      }
    }
  }

  // ── 2. 端点登记表 ──
  const epList = endpoints?.entries;
  if (!Array.isArray(epList)) {
    gaps.push('api-endpoint-registry.json 缺少 entries');
  } else {
    const regKeys = new Set(epList.map((e) => `${e.method} ${e.url}`));
    if (currentEndpointKeys) {
      for (const k of currentEndpointKeys) {
        if (!regKeys.has(k)) gaps.push(`端点登记表缺少当前代码端点：${k}`);
      }
      for (const k of regKeys) {
        if (!currentEndpointKeys.has(k)) gaps.push(`端点登记表有代码已不存在的端点：${k}`);
      }
    }
    for (const e of epList) {
      const id = e.id || `${e.method} ${e.url}`;
      const status = e.disposition;
      if (!ALLOWED.has(status)) {
        gaps.push(`端点 ${id}（${e.method} ${e.url}）处置非法/缺失：${JSON.stringify(status)}`);
        continue;
      }
      if (status === 'UNPROCESSED') {
        gaps.push(`端点 ${id}（${e.method} ${e.url}）未处置（UNPROCESSED）`);
        continue;
      }
      if (status === 'PASS') {
        if (e.httpStatus == null || e.httpStatus === '') {
          gaps.push(`端点 ${id} PASS 但缺少 HTTP 状态`);
        }
        if (!hasText(e.assertion)) gaps.push(`端点 ${id} PASS 但缺少断言`);
        if (evidencePaths(e.evidence).length === 0) gaps.push(`端点 ${id} PASS 但缺少证据`);
      } else if (status === 'FAIL') {
        if (!ISSUE_RE.test(String(e.issueRef || ''))) {
          gaps.push(`端点 ${id} FAIL 但未挂 MA-xxx/TEST-xxx`);
        }
      } else if (status === 'BLOCKED' || status === 'N/A') {
        if (!hasText(e.reason)) gaps.push(`端点 ${id} ${status} 但未写原因`);
      }
    }
  }

  // ── 3. 小程序页面清单 ──
  const pageList = pages?.entries;
  if (!Array.isArray(pageList)) {
    gaps.push('mp-page-inventory.json 缺少 entries');
  } else {
    const regKeys = new Set(pageList.map((p) => `${p.platform} ${p.path}`));
    if (currentPageKeys) {
      for (const k of currentPageKeys) {
        if (!regKeys.has(k)) gaps.push(`页面清单缺少 pages.json 页面：${k}`);
      }
      for (const k of regKeys) {
        if (!currentPageKeys.has(k)) gaps.push(`页面清单有 pages.json 已不存在的页面：${k}`);
      }
    }
    for (const p of pageList) {
      const id = `${p.platform} ${p.path}`;
      const status = p.status;
      if (!ALLOWED.has(status)) {
        gaps.push(`页面 ${id} 状态非法/缺失：${JSON.stringify(status)}`);
        continue;
      }
      if (status === 'UNPROCESSED') {
        gaps.push(`页面 ${id} 未处置（UNPROCESSED）`);
        continue;
      }
      if (status === 'PASS') {
        if (!hasText(p.screenshot)) gaps.push(`页面 ${id} PASS 但缺少截图`);
      } else if (status === 'FAIL') {
        if (!ISSUE_RE.test(String(p.issueRef || '')))
          gaps.push(`页面 ${id} FAIL 但未挂 MA-xxx/TEST-xxx`);
      } else if (status === 'BLOCKED' || status === 'N/A') {
        if (!hasText(p.reason)) gaps.push(`页面 ${id} ${status} 但未写原因`);
      }
    }
  }

  // ── 4. 非 REST 面 ──
  const nrList = nonRest?.entries;
  if (!Array.isArray(nrList) || nrList.length === 0) {
    gaps.push('non-rest-registry.json 缺少 entries 或为空');
  } else {
    for (const n of nrList) {
      const id = n.id || '(缺 id)';
      const status = n.status;
      if (!ALLOWED.has(status)) {
        gaps.push(`非 REST ${id} 状态非法/缺失：${JSON.stringify(status)}`);
        continue;
      }
      if (status === 'UNPROCESSED') {
        gaps.push(`非 REST ${id} 未处置（UNPROCESSED）`);
        continue;
      }
      if (status === 'PASS') {
        if (!hasText(n.assertion)) gaps.push(`非 REST ${id} PASS 但缺少断言`);
        if (evidencePaths(n.evidence).length === 0) gaps.push(`非 REST ${id} PASS 但缺少证据`);
      } else if (status === 'FAIL') {
        if (!ISSUE_RE.test(String(n.issueRef || ''))) {
          gaps.push(`非 REST ${id} FAIL 但未挂 MA-xxx/TEST-xxx`);
        }
      } else if (status === 'BLOCKED' || status === 'N/A') {
        if (!hasText(n.reason)) gaps.push(`非 REST ${id} ${status} 但未写原因`);
      }
    }
  }

  return gaps;
}

/** 五方向夹具自测。 */
export function selfTest() {
  const results = [];
  const baseScene = {
    id: 'A0-01',
    status: 'PASS',
    evidence: ['output/testing/run-1/mainline/A0-01-home.png'],
    crossEnd: '后台菜单与三端一致'
  };
  const baseEp = {
    id: 'EP-0001',
    method: 'GET',
    url: '/api/v2/ping',
    disposition: 'PASS',
    httpStatus: 200,
    assertion: 'code=0',
    evidence: 'output/testing/run-1/api/EP-0001.json'
  };
  const basePage = {
    platform: 'consumer-mp',
    path: 'pages/index/index',
    status: 'PASS',
    screenshot: 'output/testing/run-1/mp-consumer/index.png'
  };
  const baseNr = {
    id: 'WS-C1',
    status: 'PASS',
    assertion: '合法 token 握手成功',
    evidence: 'output/testing/run-1/mainline/WS-C1.log'
  };
  const green = () =>
    verifyEvidence({
      scenes: { scenes: [{ ...baseScene }] },
      endpoints: { entries: [{ ...baseEp }] },
      pages: { entries: [{ ...basePage }] },
      nonRest: { entries: [{ ...baseNr }] },
      currentEndpointKeys: new Set(['GET /api/v2/ping']),
      currentPageKeys: new Set(['consumer-mp pages/index/index'])
    });

  const cases = [
    {
      name: '1) 空处置（UNPROCESSED）必须判红',
      run: () => {
        const inputs = {
          scenes: { scenes: [{ ...baseScene }] },
          endpoints: { entries: [{ ...baseEp, disposition: 'UNPROCESSED' }] },
          pages: { entries: [{ ...basePage }] },
          nonRest: { entries: [{ ...baseNr }] },
          currentEndpointKeys: new Set(['GET /api/v2/ping']),
          currentPageKeys: new Set(['consumer-mp pages/index/index'])
        };
        const gaps = verifyEvidence(inputs);
        return gaps.some((g) => g.includes('EP-0001') && g.includes('UNPROCESSED'));
      }
    },
    {
      name: '2) PASS 无证据必须判红',
      run: () => {
        const gaps = verifyEvidence({
          scenes: { scenes: [{ ...baseScene, evidence: [], crossEnd: '' }] },
          endpoints: { entries: [{ ...baseEp }] },
          pages: { entries: [{ ...basePage }] },
          nonRest: { entries: [{ ...baseNr }] },
          currentEndpointKeys: new Set(['GET /api/v2/ping']),
          currentPageKeys: new Set(['consumer-mp pages/index/index'])
        });
        return (
          gaps.some((g) => g.includes('A0-01') && g.includes('缺少截图')) &&
          gaps.some((g) => g.includes('A0-01') && g.includes('跨端断言'))
        );
      }
    },
    {
      name: '3) 缺端点（当前代码有、登记表没有）必须判红',
      run: () => {
        const gaps = verifyEvidence({
          scenes: { scenes: [{ ...baseScene }] },
          endpoints: { entries: [{ ...baseEp }] },
          pages: { entries: [{ ...basePage }] },
          nonRest: { entries: [{ ...baseNr }] },
          currentEndpointKeys: new Set(['GET /api/v2/ping', 'POST /api/v2/new-endpoint']),
          currentPageKeys: new Set(['consumer-mp pages/index/index'])
        });
        return gaps.some(
          (g) => g.includes('缺少当前代码端点') && g.includes('/api/v2/new-endpoint')
        );
      }
    },
    {
      name: '4) BLOCKED 无原因必须判红',
      run: () => {
        const gaps = verifyEvidence({
          scenes: { scenes: [{ ...baseScene }] },
          endpoints: { entries: [{ ...baseEp }] },
          pages: { entries: [{ ...basePage }] },
          nonRest: { entries: [{ ...baseNr, status: 'BLOCKED', reason: '' }] },
          currentEndpointKeys: new Set(['GET /api/v2/ping']),
          currentPageKeys: new Set(['consumer-mp pages/index/index'])
        });
        return gaps.some((g) => g.includes('WS-C1') && g.includes('BLOCKED') && g.includes('原因'));
      }
    },
    {
      name: '5) 合法绿（全量对齐 + 证据齐全）必须通过',
      run: () => green().length === 0
    }
  ];

  for (const c of cases) {
    const ok = c.run();
    results.push({ name: c.name, ok });
    console.log(`${TAG} ${ok ? 'PASS' : 'FAIL'} ${c.name}`);
    if (!ok) process.exitCode = 1;
  }
  if (results.every((r) => r.ok)) console.log(`${TAG} self-test ALL PASS（5/5）`);
  return results;
}

function loadJson(file) {
  if (!existsSync(file)) {
    console.error(`${TAG} FAIL：缺少登记文件 ${file}`);
    process.exit(1);
  }
  return JSON.parse(readFileSync(file, 'utf8'));
}

function main() {
  const args = new Set(process.argv.slice(2));
  if (args.has('--self-test')) {
    selfTest();
    process.exit(process.exitCode || 0);
  }
  const dirIdx = process.argv.indexOf('--dir');
  const dir = dirIdx >= 0 ? resolve(process.argv[dirIdx + 1]) : DIR;
  const scenes = loadJson(join(dir, 'mainline-scene-registry.json'));
  const endpoints = loadJson(join(dir, 'api-endpoint-registry.json'));
  const pages = loadJson(join(dir, 'mp-page-inventory.json'));
  const nonRest = loadJson(join(dir, 'non-rest-registry.json'));
  const currentEndpointKeys = new Set(collectEndpoints(ROOT).map((e) => `${e.method} ${e.url}`));
  const currentPageKeys = new Set();
  for (const app of Object.values(collectAllPages(ROOT))) {
    for (const p of app.pages) currentPageKeys.add(`${app.platform} ${p.path}`);
  }
  const gaps = verifyEvidence({
    scenes,
    endpoints,
    pages,
    nonRest,
    currentEndpointKeys,
    currentPageKeys
  });
  if (gaps.length > 0) {
    for (const g of gaps.slice(0, 200)) console.error(`${TAG} GAP ${g}`);
    if (gaps.length > 200) console.error(`${TAG} ...共 ${gaps.length} 条缺口（仅显示前 200）`);
    console.error(`${TAG} FAIL：共 ${gaps.length} 条缺口`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：主线场景 ${scenes.scenes.length}、端点 ${endpoints.entries.length}、页面 ${pages.entries.length}、非 REST ${nonRest.entries.length} 全部已处置且证据齐全`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) main();
