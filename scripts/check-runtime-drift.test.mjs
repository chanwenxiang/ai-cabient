#!/usr/bin/env node
/**
 * `check-runtime-drift.mjs` 的负向夹具。
 *
 * 判据本体从被测脚本 import —— 测试与生产用同一份实现，不抄第二份。
 * 每条用例只改一个变量，其余保持合规，避免「多处同时变」让断言变成空断言。
 *
 *   node scripts/check-runtime-drift.test.mjs
 */
import {
  evaluateDrift,
  evaluateFlywayDrift,
  isBackendPath,
  parseImageSha
} from './check-runtime-drift.mjs';

const TAG = '[check-runtime-drift.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// ── 1) 镜像 tag 里的 sha 提取 ────────────────────────────────────────────
assert(
  parseImageSha('ai-cabinet/trade-service:f3e0f864-ma407') === 'f3e0f864',
  '带后缀的 tag 应提取出 f3e0f864'
);
assert(parseImageSha('ai-cabinet/trade-service:local') === null, ':local 无 sha 应返回 null');
assert(parseImageSha('ai-cabinet/trade-service') === null, '无 tag 应返回 null');
assert(parseImageSha('ai-cabinet/trade-service:caa56919') === 'caa56919', '纯 sha tag 应原样提取');

// ── 2) 相同 ⇒ ok（先证明判据不是恒红） ──────────────────────────────────
{
  const v = evaluateDrift({
    headSha: 'caa56919',
    imageSha: 'caa56919',
    commitsBehind: 0,
    backendChanged: false
  });
  assert(v.level === 'ok', `同 sha 应为 ok，实际 ${v.level}：${v.message}`);
}

// ── 3) 落后 + 含后端改动 ⇒ error（这是本门禁的核心价值） ─────────────────
{
  const v = evaluateDrift({
    headSha: 'caa56919',
    imageSha: 'f3e0f864',
    commitsBehind: 12,
    backendChanged: true
  });
  assert(v.level === 'error', `后端落后应为 error，实际 ${v.level}`);
  assert(/先重建镜像/.test(v.message), `error 必须给出处置，实际：${v.message}`);
  assert(/12 个提交/.test(v.message), `必须报出落后数量，实际：${v.message}`);
}

// ── 4) 落后但只改前端/文档 ⇒ warn（不能逼着每改一行就重建镜像） ──────────
{
  const v = evaluateDrift({
    headSha: 'caa56919',
    imageSha: 'f3e0f864',
    commitsBehind: 5,
    backendChanged: false
  });
  assert(v.level === 'warn', `仅前端落后应为 warn，实际 ${v.level}`);
  assert(!/不可信/.test(v.message), `warn 不应说「不可信」，实际：${v.message}`);
}

// ── 5) 无法判定 ⇒ skip / warn，绝不 ok（防假绿） ─────────────────────────
{
  const noSha = evaluateDrift({
    headSha: 'caa56919',
    imageSha: null,
    commitsBehind: -1,
    backendChanged: true
  });
  assert(noSha.level === 'skip', `无 sha 应为 skip，实际 ${noSha.level}`);
  const incomparable = evaluateDrift({
    headSha: 'caa56919',
    imageSha: 'f3e0f864',
    commitsBehind: -1,
    backendChanged: false
  });
  assert(incomparable.level === 'warn', `不可比应为 warn，实际 ${incomparable.level}`);
  const sameCount = evaluateDrift({
    headSha: 'caa56919',
    imageSha: 'f3e0f864',
    commitsBehind: 0,
    backendChanged: false
  });
  assert(sameCount.level === 'warn', `落后数为 0 但 sha 不同应为 warn，实际 ${sameCount.level}`);
}

// ── 6) 后端路径判定：只认真正需要重建镜像的改动 ─────────────────────────
assert(isBackendPath('services/trade-service/src/main/java/X.java'), 'java 应算后端');
assert(
  isBackendPath('services/trade-service/src/main/resources/db/migration/V1__x.sql'),
  '迁移应算后端'
);
assert(isBackendPath('infra/docker/trade-service.Dockerfile'), 'Dockerfile 应算后端');
assert(!isBackendPath('clients/admin-vue/src/views/X.vue'), '前端 vue 不算后端');
assert(!isBackendPath('docs/PROJECT_KNOWLEDGE.md'), '文档不算后端');
assert(!isBackendPath('scripts/check-x.mjs'), '脚本不算后端');

// ── 7) 数据库 schema 滞后（2026-12-01 误删风控列的事故固化）──────────────
{
  const ok = evaluateFlywayDrift({ codeMax: 539, dbMax: 539 });
  assert(ok.level === 'ok', `schema 持平应为 ok，实际 ${ok.level}`);
  const lag = evaluateFlywayDrift({ codeMax: 523, dbMax: 522 });
  assert(lag.level === 'error', `schema 滞后应为 error，实际 ${lag.level}`);
  assert(/V523/.test(lag.message) && /V522/.test(lag.message), `必须报出版本号：${lag.message}`);
  const skip = evaluateFlywayDrift({ codeMax: null, dbMax: null });
  assert(skip.level === 'skip', `读不到版本应 skip，实际 ${skip.level}`);
}

console.log(`${TAG} OK：${checks} 项断言全过`);
