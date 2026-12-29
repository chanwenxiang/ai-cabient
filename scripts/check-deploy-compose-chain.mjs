#!/usr/bin/env node
/**
 * Gate (AU-185): every compose file referenced by `scripts/deploy-prod.sh` must exist
 * in the repo.
 *
 * Background: deploy-prod.sh:103 used to reference `infra/docker-compose.prod-server.yml`
 * which never existed in git history - it lived only on the production server. That made
 * the production compose chain un-reviewable and unreproducible (audit A3/AU-185).
 * Decision (user approved 2026-10-19): commit the overlay (it is pure topology, secrets
 * live in infra/.env.production) and guard the chain with this gate so a missing `-f`
 * target can never regress.
 *
 * Extraction: any `-f infra/<name>.yml` token in deploy-prod.sh (single-quoted word
 * list, one -f per file). The script is read from the WORKING TREE (so pre-push
 * negative verification can inject a bogus -f and see the gate fail), while existence
 * of each target is checked on disk AND via `git ls-files` (index): a local untracked
 * file must not satisfy the chain - CI clones are clean, where worktree == HEAD, so
 * the two readings are equivalent in CI.
 *
 * Negative verification (iron rule 4): stage `-f infra/does-not-exist.yml` in
 * deploy-prod.sh => gate must FAIL; `git checkout HEAD --` => green.
 *
 *   node scripts/check-deploy-compose-chain.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gitAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-deploy-compose-chain]';
const DEPLOY_SH = 'scripts/deploy-prod.sh';

/**
 * 解析 compose 文件里 `services:` 下的顶层服务名与 depends_on 依赖。
 * 只认 2 空格缩进的 `name:`（顶层服务）；depends_on 支持映射写法
 * （`depends_on:` 后紧跟 6 空格缩进的依赖名），这是本仓 overlay 的唯一写法。
 * 列表写法（`- name`）也一并吃进来，避免将来改写后判据静默失效。
 */
export function parseComposeServices(yaml) {
  const services = new Map();
  let inServices = false;
  let current = null;
  let inDepends = false;
  for (const raw of yaml.split(/\r?\n/)) {
    const line = raw.replace(/\s+$/, '');
    if (/^services:\s*$/.test(line)) {
      inServices = true;
      current = null;
      continue;
    }
    // 顶层其它键（networks/volumes…）结束 services 段
    if (/^[A-Za-z]/.test(line)) {
      inServices = false;
      current = null;
      inDepends = false;
      continue;
    }
    if (!inServices) continue;
    const svc = line.match(/^ {2}([A-Za-z0-9._-]+):\s*$/);
    if (svc) {
      current = svc[1];
      services.set(current, { dependsOn: [] });
      inDepends = false;
      continue;
    }
    if (!current) continue;
    if (/^ {4}depends_on:\s*$/.test(line)) {
      inDepends = true;
      continue;
    }
    if (inDepends) {
      const mapForm = line.match(/^ {6}([A-Za-z0-9._-]+):/);
      const listForm = line.match(/^ {6}-\s*([A-Za-z0-9._-]+)\s*$/);
      const hit = mapForm || listForm;
      if (hit) {
        services.get(current).dependsOn.push(hit[1]);
        continue;
      }
      inDepends = false;
    }
  }
  return services;
}

/**
 * 抽出 deploy-prod.sh 里所有 `up -d …` 的目标服务名与是否带 --no-deps。
 * 先按管道截断（`… xxl-job-mysql 2>&1 | tail -3` 里的 tail/| 不是服务名），
 * 再丢掉选项（`-` 开头）、`--scale svc=2` 这类含 `=` 的参数、以及
 * `"${C[@]}"` 这类变量拼写（含 `$`/`"`/`{`/`}`），只留纯服务名。
 */
export function parseUpTargets(script) {
  const code = script
    .split(/\r?\n/)
    .filter((l) => !/^\s*#/.test(l))
    .join('\n');
  const plan = [];
  for (const m of code.matchAll(/\bup\s+-d\b([^\n]*)/g)) {
    const raw = m[1];
    const head = raw.split('|')[0].replace(/\d?>&\d/g, '');
    const targets = head
      .split(/[\s\\]+/)
      .filter((t) => t && !t.startsWith('-') && !t.includes('=') && !/[$"{}()&;<>]/.test(t));
    if (targets.length === 0) continue;
    plan.push({ targets, noDeps: /--no-deps\b/.test(raw) });
  }
  return plan;
}

/** 依赖闭包：从 roots 出发，沿 depends_on 展开（含 roots 自身）。 */
function dependencyClosure(services, roots) {
  const out = new Set();
  const stack = [...roots];
  while (stack.length) {
    const n = stack.pop();
    if (!n || out.has(n)) continue;
    out.add(n);
    for (const d of services.get(n)?.dependsOn ?? []) stack.push(d);
  }
  return out;
}

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

/**
 * 纯判据（供 sibling 夹具喂源码，S8③）：
 *  A. compose 链：每个 `-f infra/x.yml` 必须既在盘上又被 git 跟踪（AU-185 原判据）；
 *  B. Flyway 漂移对账必须是构建**之前**的一步（2026-11-13 补）：部署链此前没有 repair 环节，
 *     已应用迁移被带理由豁免改写后，目标库 checksum 落后 ⇒ 容器起来即 Validate failed。
 *     只要求"调用过"是不够的——放在 `compose build` 之后等于白跑十几分钟才发现，
 *     所以这里比对两个索引位置。
 *  C. **链里的服务必须真被 up**（2026-12-01 补）：F7 原本只校验
 *     `-f infra/docker-compose.xxljob.yml` 在链中，可 2026-12-01 在预发环境实测发现
 *     `xxl-job-mysql` / `xxl-job-admin` **容器从未创建过**（`docker ps -a` 为空）——文件在链里、
 *     profile 也对，但 deploy-prod.sh 的 up 语句只列了 prometheus/alertmanager/trade/device/
 *     jiangyi/lb，调度中心从来没被启动。判据与 F7 的意图（"换机重建后任务停摆"）脱钩，
 *     所以绿灯放行了一个「生产开着 XXL_JOB_ENABLED 就会全量停跑」的形态。
 *     C 项解析 xxljob.yml 的顶层服务与该文件的 depends_on，要求每个服务要么被某条
 *     `up -d` 直接列出，要么在某条**不带 --no-deps** 的 up 的依赖闭包内
 *     （带 --no-deps 时不带起依赖，必须显式列出）。
 *  D. **XXL 排期种子必须每次部署同步到存量调度库**（2026-12-29 验收 #2 补）：
 *     seed 只挂 `docker-entrypoint-initdb.d`，仅数据卷首次初始化执行；存量库新增
 *     排期（2026-12-24 A3 的 id 147-158）不重跑就永不存在，而 XXL_JOB_ENABLED=true
 *     时内置 `@Scheduled` 无条件让位 ⇒ 商户P0事件告警补报 / 微信支付分查单对账
 *     两个 5 分钟任务从未执行、超期看护报 NEVER_RUN 紧急。判据：代码（剥注释后）
 *     必须引用 seed 文件、带 `--default-character-set=utf8mb4`（P2-94 防 job_desc
 *     双重编码），且同步位置在 xxl-job-mysql up 之后。
 */
export function evaluate(script, trackedSet, existsFn, xxljobYaml) {
  const problems = [];
  // 🔴 比对位置前必须剥掉整行注释：deploy-prod.sh 的文件头流程说明里就写着
  // `compose build trade-service`，不剥的话 indexOf 先命中注释 ⇒ 顺序判据恒假（本仓
  // check-docker-tests-guarded 头注警告过同一形态：整份文件搜关键词是恒真的）。
  const code = script
    .split(/\r?\n/)
    .filter((l) => !/^\s*#/.test(l))
    .join('\n');
  const refs = [...new Set([...code.matchAll(/-f\s+(infra\/[\w.-]+\.yml)/g)].map((m) => m[1]))];
  if (refs.length === 0) {
    problems.push('references no "-f infra/*.yml" compose chain - extraction rule may be stale');
  }
  // F7：生产链必须叠加 xxljob overlay。production.yml 里的 xxl-job 服务带
  // profiles:["xxljob"]，只用 --profile apps 时它们根本不会启动 ⇒ 换机重建后 38 个任务停摆。
  if (!refs.includes('infra/docker-compose.xxljob.yml')) {
    problems.push(
      'compose 链缺 -f infra/docker-compose.xxljob.yml —— 生产只起 apps profile，xxl-job 调度中心不会启动'
    );
  }
  for (const ref of refs) {
    if (!existsFn(ref)) problems.push(`${ref}: missing on disk`);
    else if (!trackedSet.has(ref))
      problems.push(`${ref}: exists locally but NOT tracked in git (CI clone would break)`);
  }
  const driftAt = code.indexOf('flyway-drift-check.mjs');
  const buildAt = code.indexOf('build trade-service');
  if (driftAt < 0) {
    problems.push(
      'deploy-prod.sh 不再调用 scripts/flyway-drift-check.mjs —— 目标库 checksum 漂移会一路跑到容器起不来'
    );
  } else if (buildAt >= 0 && driftAt > buildAt) {
    problems.push(
      'flyway-drift-check 必须在 `compose build trade-service` 之前（红=中止部署，别让构建白跑）'
    );
  }
  // C. 链里的服务必须真被 up（见头注；2026-12-01 预发环境实测 xxl-job 容器从未创建）
  if (typeof xxljobYaml === 'string') {
    const services = parseComposeServices(xxljobYaml);
    if (services.size === 0) {
      // 解析失败必须红：否则 C 项恒绿，等于没测（本仓「判据与被判对象脱钩」同族）
      problems.push(
        'infra/docker-compose.xxljob.yml 解析不出任何顶层服务 —— 解析规则失效，C 项判据形同虚设'
      );
    } else {
      const plan = parseUpTargets(script);
      const covered = new Set();
      for (const { targets, noDeps } of plan) {
        for (const n of noDeps ? targets : dependencyClosure(services, targets)) covered.add(n);
      }
      for (const name of services.keys()) {
        if (!covered.has(name)) {
          problems.push(
            `infra/docker-compose.xxljob.yml 的服务 "${name}" 从未被 deploy-prod.sh 的 up 语句启动` +
              '（XXL_JOB_ENABLED=true 时调度中心缺失 ⇒ 托管任务全部让位停跑）'
          );
        }
      }
    }
  }
  // D. XXL 排期种子同步（见头注；验收 #2：新托管任务排期没落存量库 ⇒ 让位无触发）
  const seedAt = code.indexOf('seed_aicabinet_jobs.sql');
  const mysqlUpAt = code.indexOf('up -d --no-deps xxl-job-mysql');
  if (seedAt < 0) {
    problems.push(
      'deploy-prod.sh 不再同步 infra/xxl-job/seed_aicabinet_jobs.sql 到存量 XXL 调度库 —— ' +
        'seed 只挂 docker-entrypoint-initdb.d（数据卷首次初始化才跑），新增托管任务排期永不落库，' +
        '@Scheduled 让位后永不触发（验收 #2：merchant-incident-alert-retry / payscore-order-reconcile 从未执行）'
    );
  } else {
    if (mysqlUpAt >= 0 && seedAt < mysqlUpAt) {
      problems.push('XXL 排期种子同步必须在 xxl-job-mysql up 之后（调度库没起来同步必失败）');
    }
    if (!code.includes('--default-character-set=utf8mb4')) {
      problems.push(
        'XXL 排期种子同步缺 --default-character-set=utf8mb4 —— mysql 客户端默认 latin1 ' +
          '会把 job_desc 写成双重编码乱码（P2-94）'
      );
    }
  }
  return problems;
}

async function main() {
  let script;
  try {
    script = readFileSync(resolve(ROOT, DEPLOY_SH), 'utf8');
  } catch (e) {
    fail(`cannot read ${DEPLOY_SH}: ${e.message}`);
  }
  const listed = await gitAsync(['ls-files', '--', 'infra/'], { cwd: ROOT });
  if (!listed.ok) fail(`git ls-files failed: ${listed.out}`);
  const tracked = new Set(
    listed.out
      .split(/\r?\n/)
      .map((s) => s.trim())
      .filter(Boolean)
  );
  // C 项的输入：读不到就给 undefined（A 项已对「文件缺失」报红，避免重复噪音）
  let xxljobYaml;
  try {
    xxljobYaml = readFileSync(resolve(ROOT, 'infra/docker-compose.xxljob.yml'), 'utf8');
  } catch {
    xxljobYaml = undefined;
  }
  const problems = evaluate(script, tracked, (ref) => existsSync(resolve(ROOT, ref)), xxljobYaml);
  if (problems.length > 0) {
    fail(
      `deploy-prod.sh 部署链不完整 (AU-185 / 漂移对账):\n  ${problems.join('\n  ')}\n` +
        '补齐文件、修 -f 引用，或把 flyway-drift-check 挪到 build 之前。'
    );
  }
  console.log(
    `${TAG} OK：compose 链完整、Flyway 漂移对账在 build 之前、xxljob overlay 内服务均被 up、XXL 排期种子每次部署同步`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  await main();
}
