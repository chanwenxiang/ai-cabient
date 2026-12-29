#!/usr/bin/env node
/**
 * `check-deploy-compose-chain.mjs` 的负向夹具（S8③：改判据必须同批带能红的用例）。
 *
 * 第 6 条是本仓最容易复发的形态：文件头**注释**里写着 `compose build trade-service`，
 * 不剥注释就做位置比对 ⇒ 顺序判据恒假（我自己 2026-11-13 就先踩了这个，夹具把它钉死）。
 *
 *   node scripts/check-deploy-compose-chain.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { evaluate } from './check-deploy-compose-chain.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-deploy-compose-chain.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const TRACKED = new Set([
  'infra/docker-compose.yml',
  'infra/docker-compose.apps.yml',
  'infra/docker-compose.xxljob.yml'
]);
const existsAll = () => true;
const real = readFileSync(resolve(ROOT, 'scripts/deploy-prod.sh'), 'utf8');
// 真实脚本引用 4 个 overlay，全部已入库（AU-185 那次就是把 prod-server overlay 留在服务器上
// 没提交才立的门禁）。这里模拟 `git ls-files` 的结果，而不是硬编码名单——硬编码会在
// 有人新增 overlay 时让夹具假红（假红也是红，但归错因浪费一轮）。
const REAL_TRACKED = new Set([
  ...new Set([...real.matchAll(/-f\s+(infra\/[\w.-]+\.yml)/g)].map((m) => m[1]))
]);

// 1) 真实现网脚本 ⇒ 零问题
{
  assert(
    REAL_TRACKED.size >= 4,
    `夹具前提：应从真实脚本解析出 >=4 个 overlay，实际 ${REAL_TRACKED.size}`
  );
  const p = evaluate(real, REAL_TRACKED, existsAll);
  assert(p.length === 0, `真实 deploy-prod.sh 应判完整：${p.join(' | ')}`);
}

// 2) -f 引用的文件不在盘上 ⇒ 红
{
  const p = evaluate(real, TRACKED, (ref) => ref !== 'infra/docker-compose.apps.yml');
  assert(
    p.some((x) => x.includes('infra/docker-compose.apps.yml') && x.includes('missing on disk')),
    `缺文件必须红：${p.join(' | ')}`
  );
}

// 3) 盘上有但未跟踪（CI 干净克隆会炸）⇒ 红
{
  const p = evaluate(real, new Set(['infra/docker-compose.yml']), existsAll);
  assert(
    p.some((x) => x.includes('NOT tracked in git')),
    `未跟踪文件不得算满足链：${p.join(' | ')}`
  );
}

// 4) 提取器失效（一个 -f 都没有）⇒ 必须红，不能"零引用=零问题"假绿
{
  const p = evaluate('echo hi\n$C build trade-service', TRACKED, existsAll);
  assert(
    p.some((x) => x.includes('extraction rule may be stale')),
    `无 -f 引用必须红：${p.join(' | ')}`
  );
}

// 5) 摘掉漂移对账调用 ⇒ 红（这一步被后人"顺手精简"掉是真实风险）
{
  const noDrift = real.replace('scripts/flyway-drift-check.mjs', 'scripts/__removed__.mjs');
  assert(noDrift !== real, '夹具前提：真实脚本里必须含 flyway-drift-check 调用');
  const p = evaluate(noDrift, TRACKED, existsAll);
  assert(
    p.some((x) => x.includes('不再调用')),
    `漂移对账被摘除必须红：${p.join(' | ')}`
  );
}

// 6) 漂移对账挪到 build 之后 ⇒ 红（顺序才是这条判据的意义）
{
  const driftLine = 'node scripts/flyway-drift-check.mjs --applied-file "$APPLIED_TMP"';
  const reordered = real.replace(driftLine, 'true').concat('\n' + driftLine + '\n');
  const p = evaluate(reordered, TRACKED, existsAll);
  assert(
    p.some((x) => x.includes('之前')),
    `漂移对账排在 build 之后必须红：${p.join(' | ')}`
  );
}

// 7) 关键回归钉：只有**注释**里出现 "build trade-service"、代码里漂移对账在前 ⇒ 必须绿。
//    曾经的实现直接 indexOf(整份脚本)，会被文件头流程注释抢先把 buildAt 提前 ⇒ 恒判顺序错。
{
  const script = [
    '#!/usr/bin/env bash',
    '#   4. 服务器现场 compose build trade-service → up -d   ← 注释，不是执行位置',
    'C="docker compose -f infra/docker-compose.yml -f infra/docker-compose.apps.yml -f infra/docker-compose.xxljob.yml"',
    'node scripts/flyway-drift-check.mjs --applied-file "$APPLIED_TMP"',
    '$C build trade-service',
    // D 项：XXL 排期种子同步（验收 #2 后合成脚本也必须带，否则判据会误伤本夹具）
    '$C exec -T xxl-job-mysql mysql --default-character-set=utf8mb4 xxl_job < infra/xxl-job/seed_aicabinet_jobs.sql'
  ].join('\n');
  const p = evaluate(script, TRACKED, existsAll);
  assert(p.length === 0, `注释不得参与顺序比对（真实脚本头就有这行注释）：${p.join(' | ')}`);
}

// 8) F7：生产链摘掉 xxljob overlay ⇒ 红（--profile apps 下调度中心根本不启动）
{
  const noXxl = real.replace(/ -f infra\/docker-compose\.xxljob\.yml/g, '');
  assert(noXxl !== real, '夹具前提：真实脚本应含 xxljob overlay');
  const p = evaluate(noXxl, REAL_TRACKED, existsAll);
  assert(
    p.some((x) => x.includes('xxljob')),
    `摘掉 xxljob overlay 必须红：${p.join(' | ')}`
  );
}

// 9) C 项：xxljob overlay 里的服务必须**真被 up**。
//    2026-12-01 预发环境实测的形态：`-f docker-compose.xxljob.yml` 在链里、profile 也对，
//    但 up 语句从来只列 prometheus/alertmanager/trade/device/jiangyi/lb —— 两个容器
//    `docker ps -a` 里根本不存在。F7 只查文件在链中，这条形态一路绿灯。
{
  const xxljobYaml = readFileSync(resolve(ROOT, 'infra/docker-compose.xxljob.yml'), 'utf8');
  const p = evaluate(real, REAL_TRACKED, existsAll, xxljobYaml);
  assert(p.length === 0, `真实脚本 + 真实 overlay 应判完整：${p.join(' | ')}`);

  // 9a) 摘掉两条 up ⇒ 红，且两个服务各自精确命中（不能靠一条报错蒙混）
  const noUp = real
    .replace(/^.*up -d --no-deps xxl-job-mysql[^\n]*$/m, '')
    .replace(/^.*up -d --no-deps xxl-job-admin[^\n]*$/m, '');
  assert(noUp !== real, '夹具前提：真实脚本应含两条 xxl-job up');
  const p2 = evaluate(noUp, REAL_TRACKED, existsAll, xxljobYaml);
  assert(
    p2.some((x) => x.includes('"xxl-job-mysql"')),
    `缺 mysql up 必须红：${p2.join(' | ')}`
  );
  assert(
    p2.some((x) => x.includes('"xxl-job-admin"')),
    `缺 admin up 必须红：${p2.join(' | ')}`
  );

  // 9b) 只 up admin 且带 --no-deps ⇒ mysql 仍红（--no-deps 不启动依赖）
  const onlyAdminNoDeps = [
    'C="docker compose -f infra/docker-compose.yml -f infra/docker-compose.apps.yml -f infra/docker-compose.xxljob.yml"',
    'node scripts/flyway-drift-check.mjs',
    '$C build trade-service',
    '$C up -d --no-deps xxl-job-admin',
    '$C exec -T xxl-job-mysql mysql --default-character-set=utf8mb4 xxl_job < infra/xxl-job/seed_aicabinet_jobs.sql'
  ].join('\n');
  const p3 = evaluate(onlyAdminNoDeps, TRACKED, existsAll, xxljobYaml);
  assert(
    p3.some((x) => x.includes('"xxl-job-mysql"')),
    `--no-deps 不带起依赖，mysql 必须红：${p3.join(' | ')}`
  );
  assert(
    !p3.some((x) => x.includes('"xxl-job-admin"')),
    `admin 已被 up，不应再报：${p3.join(' | ')}`
  );

  // 9c) 不带 --no-deps 只 up admin ⇒ 绿（依赖闭包覆盖 mysql，判据不能死板到误伤这种写法）
  //     2026-12-17：xxljob overlay 现含 trade-service 的 depends_on 局部覆写（A1，等待 admin healthy），
  //     真实 deploy-prod.sh 会单独滚动启动 trade-service，因此夹具补上该 up，避免把局部覆写误判成漏服务。
  const onlyAdminWithDeps = `${onlyAdminNoDeps.replace('--no-deps ', '')}\n$C up -d --no-deps trade-service`;
  const p4 = evaluate(onlyAdminWithDeps, TRACKED, existsAll, xxljobYaml);
  assert(p4.length === 0, `不带 --no-deps 时依赖闭包应覆盖 mysql：${p4.join(' | ')}`);

  // 9d) overlay 解析不出服务 ⇒ 必须红（解析失效时不能静默恒绿）
  const p5 = evaluate(real, REAL_TRACKED, existsAll, 'version: "3"\n');
  assert(
    p5.some((x) => x.includes('解析不出任何顶层服务')),
    `解析失效必须自我暴露：${p5.join(' | ')}`
  );
}

// 10) D 项：XXL 排期种子同步（2026-12-29 验收 #2：seed 只在数据卷首次初始化跑，
//     存量调度库没重跑 ⇒ 147-158 号新排期永不存在，商户P0事件告警补报 /
//     微信支付分查单对账让位无触发、从未执行）。
{
  // 10a) 摘掉种子同步 ⇒ 红
  const noSeed = real.replaceAll('seed_aicabinet_jobs.sql', 'seed_removed.sql');
  assert(noSeed !== real, '夹具前提：真实脚本应含 seed_aicabinet_jobs.sql 同步');
  const p = evaluate(noSeed, REAL_TRACKED, existsAll);
  assert(
    p.some((x) => x.includes('不再同步') && x.includes('seed_aicabinet_jobs.sql')),
    `摘掉 XXL 排期种子同步必须红：${p.join(' | ')}`
  );

  // 10b) 同步在、但丢了 utf8mb4 客户端字符集 ⇒ 红（P2-94 job_desc 双重编码）
  const noCharset = real.replaceAll('--default-character-set=utf8mb4', '');
  assert(noCharset !== real, '夹具前提：真实脚本应含 --default-character-set=utf8mb4');
  const p2 = evaluate(noCharset, REAL_TRACKED, existsAll);
  assert(
    p2.some((x) => x.includes('utf8mb4')),
    `种子同步缺 utf8mb4 字符集必须红：${p2.join(' | ')}`
  );

  // 10c) 种子同步挪到 xxl-job-mysql up 之前 ⇒ 红（库没起来同步必失败）
  const seedBeforeUp = [
    'C="docker compose -f infra/docker-compose.yml -f infra/docker-compose.apps.yml -f infra/docker-compose.xxljob.yml"',
    'node scripts/flyway-drift-check.mjs',
    '$C build trade-service',
    '$C exec -T xxl-job-mysql mysql --default-character-set=utf8mb4 xxl_job < infra/xxl-job/seed_aicabinet_jobs.sql',
    '$C up -d --no-deps xxl-job-mysql'
  ].join('\n');
  const p3 = evaluate(seedBeforeUp, TRACKED, existsAll);
  assert(
    p3.some((x) => x.includes('种子同步必须在 xxl-job-mysql up 之后')),
    `种子同步排在调度库 up 之前必须红：${p3.join(' | ')}`
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
