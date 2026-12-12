#!/usr/bin/env node
/**
 * 门禁：导出端点必须同时具备「列表/查询类」权限码 —— 防 MA-624 复发。
 *
 * 背景（MA-624，2026-12-12）：
 *   `OpsRiskController` 的 CSV 导出原先只 `requirePermission(operatorId, "ops:risk:export")`，
 *   不查列表码 ⇒ 单授导出码的角色可绕过 `ops:risk:list` / `ops:risk:blacklist` 导出**全平台**数据
 *   （导出是列表的超集：不翻页、不计数、直接落盘）。已改为双码
 *   （`@RequiresPermissions(value={...}, logical=AND)` + service 层两次 `requirePermission`）。
 *
 * 判红条件（刻意窄）：
 *   扫描 controller 的**导出端点**（public 方法 + 方法级映射注解，且方法名或映射路径含 `export`）；
 *   收集该端点的权限码集合 =
 *     · 方法上的 `@RequiresPermissions` 值（单值 / 多值数组 / 带 `logical` 都认）
 *     · 方法体及其调用的本文件方法（递归到本文件内）里的 `requirePermission(..., "<code>")` 字面量
 *   然后：
 *     ① 登记在 `scripts/export-perm-pairing.json` 的端点：声明的 `listCodes` 必须**逐个**出现在
 *        权限集合里（缺一个即红）；
 *     ② 没登记的端点：判红并提示「未登记应配对的列表码」（fail-closed），除非它在 `exemptions`
 *        里带 why（例如导出的是与列表无关的独立资源）；
 *     ③ 登记条目（pairings 与 exemptions）必须仍存在于源码（条目漂移即失效并判红）。
 *
 * 登记表形状（顶层键含 `::` 的是配对条目；`exemptions` 是保留键）：
 *   {
 *     "<相对路径>::<方法名>": { "listCodes": ["ops:risk:list"], "why": "…" },
 *     "exemptions": { "<相对路径>::<方法名>": { "why": "…" } }
 *   }
 *
 * fail-closed：登记表缺失 / 解析失败 / 形状不对 / 读不到源文件 / 解析退化（花括号不配平、
 *   解析出 0 个方法）/ 扫描面塌陷（controller 数、导出端点数低于锚点）⇒ 一律判红。
 *
 * 自测：`node scripts/check-export-perm-pairing.test.mjs`（合成夹具，正反两向）。
 *
 *   node scripts/check-export-perm-pairing.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  collectControllers,
  mappingLiterals,
  parseJavaFile
} from './check-scope-gate-coverage.mjs';

const TAG = '[check-export-perm-pairing]';

const ROOT = process.env.EXPORT_PERM_ROOT
  ? resolve(process.env.EXPORT_PERM_ROOT)
  : resolve(dirname(fileURLToPath(import.meta.url)), '..');
const REGISTRY_FILE = process.env.EXPORT_PERM_PAIRING_FILE
  ? resolve(process.env.EXPORT_PERM_PAIRING_FILE)
  : join(ROOT, 'scripts', 'export-perm-pairing.json');

const EXPORT_RE = /export/i;

/** 是否导出端点：方法名或方法级映射路径含 `export`（且确有映射注解）。 */
export function isExportEndpoint(method) {
  if (!mappingLiterals(method.annotations).length) return false;
  if (EXPORT_RE.test(method.name)) return true;
  return mappingLiterals(method.annotations).some((p) => EXPORT_RE.test(p));
}

/** 方法上 `@RequiresPermissions` 的权限码（单值/多值数组都认；`logical` 只是属性，不产生码）。 */
export function annotationCodes(method) {
  const out = [];
  for (const a of method.annotations || []) {
    if (a.name !== 'RequiresPermissions' || !a.args) continue;
    for (const m of a.args.matchAll(/"([^"]+)"/g)) out.push(m[1]);
  }
  return out;
}

/** 方法体里的 `requirePermission(..., "<code>")` 字面量（配平取实参，字符串用未抹版）。 */
export function requirePermissionCodes(body, bodyFully) {
  const out = [];
  for (const m of bodyFully.matchAll(/\brequirePermission\s*\(/g)) {
    const open = m.index + m[0].length - 1;
    let depth = 0;
    let close = -1;
    for (let i = open; i < bodyFully.length; i += 1) {
      const c = bodyFully[i];
      if (c === '(') depth += 1;
      else if (c === ')') {
        depth -= 1;
        if (depth === 0) {
          close = i;
          break;
        }
      }
    }
    if (close < 0) continue;
    for (const s of body.slice(open + 1, close).matchAll(/"([^"]+)"/g)) out.push(s[1]);
  }
  return out;
}

/** 端点权限码集合 = 注解码 ∪ 方法体（及其递归调用的本文件方法）里的 requirePermission 字面量。 */
export function collectPermissionCodes(method, byName, visited = new Set()) {
  if (visited.has(method)) return [];
  visited.add(method);
  const codes = [
    ...annotationCodes(method),
    ...requirePermissionCodes(method.body, method.bodyFully)
  ];
  // 只跟进**无限定**调用：`x.foo(...)` 是别的对象的方法，不能因为本文件恰好有同名方法就算进来
  // （否则会把别人的权限码凭空算进本端点，导出配对判据就假绿了）
  for (const m of method.bodyFully.matchAll(/(?<![.\w$])([A-Za-z_$][\w$]*)\s*\(/g)) {
    const callee = byName.get(m[1]);
    if (callee) codes.push(...collectPermissionCodes(callee, byName, visited));
  }
  return codes;
}

/** 登记表形状校验（fail-closed：形状不对就红）。 */
export function parseRegistry(raw) {
  const problems = [];
  const pairings = {};
  const exemptions = {};
  if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) {
    return { pairings, exemptions, problems: ['登记表必须是 JSON 对象'] };
  }
  for (const [key, entry] of Object.entries(raw)) {
    if (key === 'exemptions') {
      if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) {
        problems.push('exemptions 必须是对象');
        continue;
      }
      for (const [ek, ev] of Object.entries(entry)) {
        if (!ek.includes('::')) {
          problems.push(`exemptions 键格式错误（应为 "<相对路径>::<方法名>"）：${ek}`);
          continue;
        }
        if (ev === null || typeof ev !== 'object' || Array.isArray(ev)) {
          problems.push(`exemptions 条目 ${ek} 必须是对象`);
          continue;
        }
        if (typeof ev.why !== 'string' || ev.why.trim() === '') {
          problems.push(`exemptions 条目 ${ek} 缺 why（必须写清为什么可以不配对列表码）`);
          continue;
        }
        exemptions[ek] = ev;
      }
      continue;
    }
    if (!key.includes('::')) {
      problems.push(`登记表键格式错误（应为 "<相对路径>::<方法名>"，或保留键 exemptions）：${key}`);
      continue;
    }
    if (entry === null || typeof entry !== 'object' || Array.isArray(entry)) {
      problems.push(`登记条目 ${key} 必须是对象`);
      continue;
    }
    if (typeof entry.why !== 'string' || entry.why.trim() === '') {
      problems.push(`登记条目 ${key} 缺 why（必须写清理由）`);
      continue;
    }
    const listCodes = entry.listCodes;
    if (
      !Array.isArray(listCodes) ||
      listCodes.length === 0 ||
      listCodes.some((c) => typeof c !== 'string' || c.trim() === '')
    ) {
      problems.push(`登记条目 ${key} 的 listCodes 必须是非空字符串数组`);
      continue;
    }
    pairings[key] = { listCodes, why: entry.why };
  }
  for (const key of Object.keys(pairings)) {
    if (exemptions[key]) {
      problems.push(`登记冲突：${key} 同时出现在配对登记表与 exemptions 里`);
    }
  }
  return { pairings, exemptions, problems };
}

/**
 * 纯判据：喂 [{ path, source }] + 登记表原文，返回 { ok, problems, hints, stats }。
 * 夹具直接调它，不碰真实树。
 */
export function judgeExportPairing({ files, registry }) {
  const { pairings, exemptions, problems: registryProblems } = parseRegistry(registry);
  const problems = [...registryProblems];
  const hints = [];
  const stats = { controllers: 0, exportEndpoints: 0, registered: 0, exempted: 0 };
  const seenKeys = new Set();

  for (const file of files) {
    stats.controllers += 1;
    let parsed;
    try {
      parsed = parseJavaFile(file.source);
    } catch (e) {
      problems.push(`${file.path}: 解析失败（${e.message}）——fail-closed`);
      continue;
    }
    if (!parsed.balanced) {
      problems.push(`${file.path}: 花括号不配平，解析失败——fail-closed`);
      continue;
    }
    if (parsed.methods.length === 0) {
      problems.push(`${file.path}: 一个方法都没解析出来——解析退化（fail-closed）`);
      continue;
    }
    const byName = new Map();
    for (const m of parsed.methods) {
      if (!byName.has(m.name)) byName.set(m.name, m);
    }
    for (const m of parsed.methods) {
      if (m.visibility !== 'public') continue;
      if (!isExportEndpoint(m)) continue;
      stats.exportEndpoints += 1;
      const key = `${file.path}::${m.name}`;
      seenKeys.add(key);
      const codes = [...new Set(collectPermissionCodes(m, byName))];
      const codeText = codes.length ? codes.join(', ') : '（空）';

      if (exemptions[key]) {
        stats.exempted += 1;
        hints.push(`提示：${key} 按 exemptions 登记放行 —— ${exemptions[key].why}`);
        continue;
      }
      const pairing = pairings[key];
      if (!pairing) {
        problems.push(
          `${file.path}:${m.line}  ${m.name}  导出端点未登记应配对的列表码（权限集合：${codeText}）——` +
            `在 scripts/export-perm-pairing.json 登记 listCodes，或在 exemptions 里带 why 说明`
        );
        continue;
      }
      stats.registered += 1;
      const missing = pairing.listCodes.filter((c) => !codes.includes(c));
      if (missing.length) {
        problems.push(
          `${file.path}:${m.line}  ${m.name}  导出端点缺列表码 [${missing.join(', ')}]` +
            `（权限集合：${codeText}；登记要求：${pairing.listCodes.join(', ')}）`
        );
      }
    }
  }

  for (const key of [...Object.keys(pairings), ...Object.keys(exemptions)]) {
    if (!seenKeys.has(key)) {
      problems.push(
        `登记条目漂移：${key} 在源码里已不是导出端点（文件/方法被删、改名或不再是导出）——请同步删除该登记`
      );
    }
  }

  if (stats.exportEndpoints === 0) {
    problems.push('一个导出端点都没扫到——解析器退化或扫描面错了（fail-closed）');
  }

  return { ok: problems.length === 0, problems, hints, stats };
}

/* ----------------------------- CLI ----------------------------- */

function main() {
  const { files, problems: collectProblems } = collectControllers(ROOT);
  const problems = [...collectProblems];

  let registry;
  if (!existsSync(REGISTRY_FILE)) {
    problems.push(`找不到登记表 ${relative(ROOT, REGISTRY_FILE).replace(/\\/g, '/')}——fail-closed`);
    registry = {};
  } else {
    try {
      registry = JSON.parse(readFileSync(REGISTRY_FILE, 'utf8'));
    } catch (e) {
      problems.push(`登记表解析失败（${e.message}）——fail-closed`);
      registry = {};
    }
  }

  const verdict = judgeExportPairing({ files, registry });
  problems.push(...verdict.problems);

  const minControllers = Number(process.env.EXPORT_PERM_MIN_CONTROLLERS || 30);
  const minEndpoints = Number(process.env.EXPORT_PERM_MIN_ENDPOINTS || 5);
  if (files.length < minControllers) {
    problems.push(
      `只扫到 ${files.length} 个 controller（锚点 ${minControllers}）——扫描面塌了，零命中不可信`
    );
  }
  if (verdict.stats.exportEndpoints < minEndpoints) {
    problems.push(
      `只扫到 ${verdict.stats.exportEndpoints} 个导出端点（锚点 ${minEndpoints}）——解析器退化，零命中不可信`
    );
  }

  for (const h of verdict.hints) console.log(`${TAG} ${h}`);
  if (problems.length) {
    console.error(
      `${TAG} FAIL：${problems.length} 处导出权限配对缺失/异常（扫描 ${verdict.stats.controllers} 个 controller / ` +
        `${verdict.stats.exportEndpoints} 个导出端点；${verdict.stats.registered} 个已登记配对，` +
        `${verdict.stats.exempted} 个按登记豁免）：`
    );
    for (const p of problems) console.error(`  - ${p}`);
    console.error(
      '\n修法：导出端点必须同时具备导出码与列表码（`@RequiresPermissions(value={导出码, 列表码}, logical=AND)`，' +
        'service 层再各 requirePermission 一次）；新增导出端点要在 scripts/export-perm-pairing.json 里登记 listCodes。'
    );
    process.exit(1);
  }
  console.log(
    `${TAG} OK：扫描 ${verdict.stats.controllers} 个 controller / ${verdict.stats.exportEndpoints} 个导出端点；` +
      `${verdict.stats.registered} 个已登记并核对列表码，${verdict.stats.exempted} 个按登记豁免`
  );
}

const isCli =
  process.argv[1] !== undefined &&
  resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isCli) main();
