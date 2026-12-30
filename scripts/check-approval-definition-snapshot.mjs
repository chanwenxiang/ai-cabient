#!/usr/bin/env node
/**
 * 门禁：审批定义热改不得改变在途单流程——发起时全量快照不变量
 * （2026-12-29 外部审查 8-3 修复批落门禁）。
 *
 * 缺陷类：审批定义（节点增删/重排、指派、会签、金额门槛、禁自审开关）
 * 热改后，在途实例若推进时重读现行定义，会按新流程走、甚至跳过复核节点。
 * 正解形态（ApprovalWorkflowService）：
 *  - 发起/重提/重开时 encodeDefinitionSnapshot(def, nodes) 全量快照落
 *    approval_instance.definition_snapshot_json（实体字段 + set + 显式
 *    lambdaUpdate set 三处形态，防 updateById 忽略 null/旧值残留）；
 *  - 在途推进 nodesForInstance / 禁自审 isNoSelfApprovalEnabled 优先读
 *    snapshotOf(instance)，无快照存量单才回退现行定义；快照损坏
 *    （bizType 不一致 / 节点为空）抛错 fail-loud，绝不静默回退；
 *  - updateDefinition 对无快照存量在途单保留 fail-closed 拦截
 *    （countPendingWithoutSnapshotByDefId 判定须在改定义落库之前）。
 *
 * 范围刻意窄：只钉 ApprovalWorkflowService + ApprovalInstance 最小锚点，
 * 不判金额/分级口径（资金类另有门禁与单测）。注释与字符串先掩掉再匹配。
 *
 * fail-closed：文件缺失 / 过小 / 锚点找不到 / 判据不成立 ⇒ 红。
 *
 *   node scripts/check-approval-definition-snapshot.mjs
 *   node scripts/check-approval-definition-snapshot.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-approval-definition-snapshot]';
export const FILES = {
  service:
    'services/trade-service/src/main/java/com/aicabinet/trade/service/ApprovalWorkflowService.java',
  instance: 'services/trade-service/src/main/java/com/aicabinet/trade/domain/ApprovalInstance.java'
};
const MIN_BYTES = { service: 20000, instance: 500 };

/** CRLF 归一 + 掩掉注释与字符串/字符字面量（保长度与换行）。 */
export function stripCommentsAndStrings(raw) {
  const src = String(raw).replace(/\r\n?/g, '\n');
  let out = '';
  let state = 'code';
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    const n = src[i + 1] || '';
    if (state === 'code') {
      if (c === '/' && n === '/') {
        out += '  ';
        i++;
        state = 'line';
      } else if (c === '/' && n === '*') {
        out += '  ';
        i++;
        state = 'block';
      } else if (c === '"' && src.slice(i, i + 3) === '"""') {
        out += '   ';
        i += 2;
        state = 'text';
      } else if (c === '"') {
        out += ' ';
        state = 'str';
      } else if (c === "'") {
        out += ' ';
        state = 'char';
      } else out += c;
    } else if (state === 'line') {
      out += c === '\n' ? '\n' : ' ';
      if (c === '\n') state = 'code';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out += '  ';
        i++;
        state = 'code';
      } else out += c === '\n' ? '\n' : ' ';
    } else if (state === 'text') {
      if (src.slice(i, i + 3) === '"""') {
        out += '   ';
        i += 2;
        state = 'code';
      } else out += c === '\n' ? '\n' : ' ';
    } else {
      const end = state === 'str' ? '"' : "'";
      if (c === '\\') {
        out += '  ';
        i++;
      } else if (c === end || c === '\n') {
        out += c === '\n' ? '\n' : ' ';
        state = 'code';
      } else out += ' ';
    }
  }
  return out;
}

/** 取签名正则命中的方法体（大括号配平，入参须已掩注释/字符串）；找不到返回 null。 */
export function methodBody(src, signatureRe) {
  const m = signatureRe.exec(src);
  if (!m) return null;
  const open = src.indexOf('{', m.index);
  if (open < 0) return null;
  let depth = 0;
  for (let i = open; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}' && --depth === 0) return src.slice(open, i + 1);
  }
  return null;
}

function count(re, s) {
  return (s.match(re) || []).length;
}

/**
 * 顶层方法体切分（类体深度 1 的 `{` 块）：全文件计数可被一个死代码
 * helper 凑满（子串假绿），故 encode/set 须落在不同方法体里。
 */
export function topLevelMethodBodies(src) {
  const bodies = [];
  let depth = 0;
  let start = -1;
  for (let i = 0; i < src.length; i++) {
    if (src[i] === '{') {
      if (depth === 1) start = i;
      depth++;
    } else if (src[i] === '}') {
      depth--;
      if (depth === 1 && start >= 0) {
        bodies.push(src.slice(start, i + 1));
        start = -1;
      }
    }
  }
  return bodies;
}

function bodiesContaining(bodies, re) {
  return bodies.filter((b) => re.test(b)).length;
}

/** 纯判据：入参 {service, instance} 原文，返回违规列表（空 = 绿）。 */
export function problemsInSources({ service, instance } = {}) {
  const problems = [];
  for (const [k, v] of Object.entries({ service, instance })) {
    if (!v || !String(v).trim()) problems.push(`${k} 源码为空（扫描面塌陷，fail-closed）`);
  }
  if (problems.length) return problems;
  const svc = stripCommentsAndStrings(service);
  const inst = stripCommentsAndStrings(instance);

  if (!/\bString\s+definitionSnapshotJson\s*;/.test(inst)) {
    problems.push('ApprovalInstance 缺 String definitionSnapshotJson 字段（快照无落点）');
  }

  // 发起/重提/重开三路落快照：encode ≥2（start + restartAfterApproved）、
  // setDefinitionSnapshotJson ≥3（重提/新建/重开）、显式 lambdaUpdate set ≥2。
  const methodBodies = topLevelMethodBodies(svc);
  if (methodBodies.length < 4) {
    problems.push(`顶层方法体只切出 ${methodBodies.length} 个（结构已变，门禁失去判别力）`);
  }
  const encodes = count(/\bencodeDefinitionSnapshot\s*\(\s*def\s*,\s*nodes\s*\)/g, svc);
  const encodeBodies = bodiesContaining(
    methodBodies,
    /\bencodeDefinitionSnapshot\s*\(\s*def\s*,\s*nodes\s*\)/
  );
  if (encodes < 2 || encodeBodies < 2) {
    problems.push(
      `encodeDefinitionSnapshot(def, nodes) ${encodes} 处/${encodeBodies} 个方法体` +
        '（须 ≥2 处且落在 ≥2 个方法：发起 + 重开，死代码单点凑数不算）'
    );
  }
  const setters = count(/\.setDefinitionSnapshotJson\s*\(\s*definitionSnapshotJson\s*\)/g, svc);
  const setterBodies = bodiesContaining(
    methodBodies,
    /\.setDefinitionSnapshotJson\s*\(\s*definitionSnapshotJson\s*\)/
  );
  if (setters < 3 || setterBodies < 2) {
    problems.push(
      `setDefinitionSnapshotJson(definitionSnapshotJson) ${setters} 处/${setterBodies} 个方法体` +
        '（须 ≥3 处且落在 ≥2 个方法：新建/重提/重开）'
    );
  }
  const explicitSets = count(
    /\.set\(\s*ApprovalInstance::getDefinitionSnapshotJson\s*,\s*definitionSnapshotJson\s*\)/g,
    svc
  );
  const explicitBodies = bodiesContaining(
    methodBodies,
    /\.set\(\s*ApprovalInstance::getDefinitionSnapshotJson\s*,\s*definitionSnapshotJson\s*\)/
  );
  if (explicitSets < 2 || explicitBodies < 2) {
    problems.push(
      `显式 .set(ApprovalInstance::getDefinitionSnapshotJson, …) ${explicitSets} 处/${explicitBodies} 个方法体` +
        '（须 ≥2 处且落在 ≥2 个方法：重提/重开防 updateById 旧快照残留）'
    );
  }

  // 入口锚定：发起（start*）与重开（restartAfterApproved）方法体内必须各自
  // encode 落快照——全文件计数可被死代码 helper 凑满（子串假绿）。
  for (const [entry, re] of Object.entries({
    // start 有委托壳重载（4 参 → 5 参实现）：锚点必须落带 amountCents 的实现重载，
    // 锚到委托壳会把「真落快照」误判为不落；无金额重载时回退通用 start 锚（合成夹具形态）。
    start: /\bpublic\s+void\s+start\s*\([^)]*Long\s+amountCents\s*\)/,
    restartAfterApproved: /\brestartAfterApproved\s*\(/
  })) {
    const body =
      methodBody(svc, re) ??
      (entry === 'start'
        ? methodBody(svc, /(?:public|private|protected)[^{;]*\bstart\w*\s*\(/)
        : null);
    if (!body) {
      problems.push(`找不到入口方法锚点 ${entry}（结构已变，门禁失去判别力）`);
    } else if (!/\bencodeDefinitionSnapshot\s*\(\s*def\s*,\s*nodes\s*\)/.test(body)) {
      problems.push(`${entry} 方法体内未 encodeDefinitionSnapshot(def, nodes)（该入口不落快照）`);
    }
  }

  const snapshotOf = methodBody(
    svc,
    /\bDefinitionSnapshot\s+snapshotOf\s*\(\s*ApprovalInstance\s+\w+\s*\)/
  );
  const nodesForInstance = methodBody(
    svc,
    /\bList<ApprovalNode>\s+nodesForInstance\s*\(\s*ApprovalInstance\s+\w+\s*\)/
  );
  const noSelf = methodBody(
    svc,
    /\bboolean\s+isNoSelfApprovalEnabled\s*\(\s*ApprovalInstance\s+\w+\s*\)/
  );
  const updateDefinition = methodBody(svc, /\bApprovalDefinitionDto\s+updateDefinition\s*\(/);
  for (const [name, body] of Object.entries({
    snapshotOf,
    nodesForInstance,
    isNoSelfApprovalEnabled: noSelf,
    updateDefinition
  })) {
    if (!body) problems.push(`找不到方法锚点 ${name}（结构已变，门禁失去判别力）`);
  }
  if (problems.length) return problems;

  // snapshotOf：无快照返回 null（存量兼容）；有快照解码且 bizType 不一致抛错。
  if (!/\bdecodeDefinitionSnapshot\s*\(/.test(snapshotOf)) {
    problems.push('snapshotOf 未 decodeDefinitionSnapshot（快照未被真正读取）');
  }
  if (!/getBizType\(\)/.test(snapshotOf) || !/\bthrow\b/.test(snapshotOf)) {
    problems.push('snapshotOf 缺 bizType 一致性校验抛错（损坏快照可能被静默使用）');
  }
  if (!/\breturn\s+snapshot\s*;/.test(snapshotOf)) {
    problems.push('snapshotOf 未 return snapshot（解码了却不回传，在途推进拿不到快照）');
  }

  // nodesForInstance：先读快照、快照节点为空抛错、回退现行节点只在无快照分支。
  const iSnap = nodesForInstance.search(/\bsnapshotOf\s*\(/);
  const iLive = nodesForInstance.search(/\bfindByDefIdOrderBySeqAsc\s*\(/);
  if (iSnap < 0) problems.push('nodesForInstance 未读 snapshotOf（在途推进重读现行定义）');
  if (!/\breturn\s+snapshot\.nodes\(\)\s*;/.test(nodesForInstance)) {
    problems.push('nodesForInstance 未 return snapshot.nodes()（在途节点计划不是快照）');
  }
  if (!/snapshot\.nodes\(\)[^}]*\bthrow\b/s.test(nodesForInstance)) {
    problems.push('nodesForInstance 缺快照节点为空抛错（损坏快照可能静默回退现行定义）');
  }
  if (iLive >= 0 && iSnap >= 0 && iLive < iSnap) {
    problems.push('nodesForInstance 在读快照前先查现行节点（回退分支顺序漂移）');
  }
  // 现行节点 return 必须落在 snapshot==null 回退分支内；无条件先 return 现行
  // 会让后面的 return snapshot.nodes() 成死代码（锚点在场不执行）
  const iNullCheck = nodesForInstance.search(/\bsnapshot\s*==\s*null\b/);
  const iLiveReturn = nodesForInstance.search(/\breturn\s+\w+\.findByDefIdOrderBySeqAsc\s*\(/);
  if (iLiveReturn >= 0 && (iNullCheck < 0 || iLiveReturn < iNullCheck)) {
    problems.push(
      'nodesForInstance 无条件先 return 现行节点（快照分支成死代码，在途推进重读现行定义）'
    );
  }

  // 禁自审：快照优先，现行定义只作无快照回退。
  const iNoSelfSnap = noSelf.search(/\bsnapshotOf\s*\(/);
  const iNoSelfLive = noSelf.search(/\bdefinitionRepository\.selectById\s*\(/);
  if (iNoSelfSnap < 0 || !/snapshot\.noSelfApproval\(\)/.test(noSelf)) {
    problems.push(
      'isNoSelfApprovalEnabled 未优先读 snapshot.noSelfApproval()（热改开关影响在途单）'
    );
  }
  if (iNoSelfLive >= 0 && iNoSelfSnap >= 0 && iNoSelfLive < iNoSelfSnap) {
    problems.push('isNoSelfApprovalEnabled 先读现行定义后读快照（优先级漂移）');
  }

  // updateDefinition：无快照在途判定与拦截须在改定义落库（updateById/replaceNodes）之前。
  const iLegacy = updateDefinition.search(/\bcountPendingWithoutSnapshotByDefId\s*\(/);
  const iGuard = updateDefinition.search(/\blegacyInFlight\s*>\s*0/);
  const iPersist = updateDefinition.search(
    /\bdefinitionRepository\.updateById\s*\(|\breplaceNodes\s*\(/
  );
  if (iLegacy < 0) {
    problems.push(
      'updateDefinition 未查 countPendingWithoutSnapshotByDefId（无快照在途单热改无拦截）'
    );
  }
  if (iGuard < 0) {
    problems.push('updateDefinition 缺 legacyInFlight > 0 拦截分支');
  } else if (
    !/\bthrow\b/.test(updateDefinition.slice(iGuard, iPersist >= 0 ? iPersist : undefined))
  ) {
    problems.push('updateDefinition 的 legacyInFlight > 0 分支无 throw（判定了不拦截，等于没拦）');
  }
  if (
    iPersist >= 0 &&
    ((iLegacy >= 0 && iLegacy > iPersist) || (iGuard >= 0 && iGuard > iPersist))
  ) {
    problems.push('updateDefinition 的无快照在途拦截出现在改定义落库之后（等于没拦）');
  }
  return problems;
}

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

function main() {
  const sources = {};
  for (const [k, rel] of Object.entries(FILES)) {
    const file = join(ROOT, rel);
    if (!existsSync(file)) fail(`找不到 ${rel}（扫描面塌陷，fail-closed）`);
    sources[k] = readFileSync(file, 'utf8');
    if (Buffer.byteLength(sources[k], 'utf8') < MIN_BYTES[k]) {
      fail(`${rel} 过小（疑似截断/占位，fail-closed）`);
    }
  }
  const problems = problemsInSources(sources);
  if (problems.length) fail(`${problems.length} 处违规：\n  - ${problems.join('\n  - ')}`);
  console.log(`${TAG} OK：发起快照落库 / 在途读快照 / 无快照在途热改拦截锚点齐全`);
}

if (import.meta.url === pathToFileURL(process.argv[1] || '').href) {
  main();
}
