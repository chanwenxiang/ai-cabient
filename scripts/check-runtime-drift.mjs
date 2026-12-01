#!/usr/bin/env node
/**
 * 门禁：「已修复 ≠ 已部署」——比对**运行中的镜像**与当前 HEAD，发现运行态落后；
 * 同时核对**数据库 schema**（迁移写在代码里、没跑到库，同样是运行态失真）。
 *
 * 🔴 为什么需要（2026-12-01 两起实测）：
 *   ① D2 假表格审计抓出「余额退款页 userName/reviewerName 永远不显示」，一度被当成
 *      代码缺陷。实际是修复提交 6b828dc7 在 11-28，而运行镜像
 *      `ai-cabinet/trade-service:f3e0f864-ma407` 构建于 **11-23**，容器只是 restart 过。
 *      实跑时落后 HEAD **256 个提交**。
 *   ② 同日审计 `risk_event` 时查到「没有 disposition_operator_id 列」，据此删掉了后台
 *      「操作人」列。实际是 **V523 迁移写在代码里但旧镜像没执行它**，重建镜像后该列
 *      就有了且服务代码真的在写入。当日已 revert（e19faebf）。
 *   两起同源：源码、单测、CI 全绿，但「运行态」落后 ⇒ 基于运行态的判断全部失真。
 *
 * 判据（哈希/版本比对，不存在解释空间，不会腐化）：
 *   代码滞后：运行镜像 tag 里的 commit sha vs HEAD；是祖先 ⇒ 可算落后数。
 *   schema 滞后：migration 目录最高 V 号 vs flyway_schema_history 最高版本。
 *
 * 分级（关键设计，避免把人逼去绕过）：
 *   - 滞后且区间含**后端/迁移**改动 ⇒ `error`（此时任何基于运行态的验证都不可信）
 *   - 滞后但只改了前端/文档/脚本 ⇒ `warn`（前端 dev server 直接读源码，不必重建）
 *   - 默认**只 WARN 不阻断**；`--strict`（preflight --full 用）才把 error 变成 exit 1。
 *
 * 用法：
 *   node scripts/check-runtime-drift.mjs [--strict]
 * 退出码：0 = 通过（含 warn/skip，环境不可用时也返回 0，避免 preflight 被环境问题拦红）；
 *         1 = strict 下存在 error，或 git 不可用。
 */
import { runAsync } from './lib/async-spawn.mjs';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = process.cwd();

/** 从镜像 tag 里取 commit sha：`ai-cabinet/trade-service:f3e0f864-ma407` → `f3e0f864` */
export function parseImageSha(imageRef) {
  if (!imageRef) return null;
  const tagPart = imageRef.includes(':') ? imageRef.slice(imageRef.lastIndexOf(':') + 1) : '';
  const m = /(?:^|[^0-9a-f])([0-9a-f]{7,40})(?:[^0-9a-f]|$)/i.exec(tagPart);
  return m ? m[1].toLowerCase() : null;
}

/**
 * 代码滞后判据（纯函数，供 sibling .test.mjs 直接调用）。
 * @param {{headSha:string, imageSha:string|null, commitsBehind:number, backendChanged:boolean}} p
 */
export function evaluateDrift({ headSha, imageSha, commitsBehind, backendChanged }) {
  if (!imageSha) {
    return {
      level: 'skip',
      message: '镜像 tag 里没有 commit sha（如 :local），无法判定运行态是否落后 —— 跳过'
    };
  }
  if (imageSha === headSha || (headSha.startsWith(imageSha) && imageSha.length >= 7)) {
    return { level: 'ok', message: `运行镜像与 HEAD 一致（${imageSha}）` };
  }
  if (commitsBehind < 0) {
    return {
      level: 'warn',
      message: `运行镜像 ${imageSha} 与 HEAD ${headSha} 无可比关系（可能镜像来自别的分支），无法算落后数`
    };
  }
  if (commitsBehind === 0) {
    return {
      level: 'warn',
      message: `运行镜像 ${imageSha} 与 HEAD ${headSha} 不同但无落后提交 —— 可能是未提交改动后重建过镜像`
    };
  }
  const detail = `运行镜像 ${imageSha} 落后 HEAD ${headSha} 共 ${commitsBehind} 个提交`;
  if (backendChanged) {
    return {
      level: 'error',
      message: `${detail}，且区间内含后端/迁移改动 ⇒ 基于运行态的验证（接口、页面数据、e2e）全部不可信，必须先重建镜像`
    };
  }
  return {
    level: 'warn',
    message: `${detail}（仅前端/文档/脚本改动，dev server 直接读源码，一般无需重建）`
  };
}

/**
 * 数据库 schema 滞后判据（纯函数）。
 *
 * 🔴 2026-12-01 实测事故②：审计 `risk_event` 时查到「没有 disposition_operator_id 列」，
 *   据此删掉了后台「操作人」列。实际是**旧镜像的 DB**：V523 迁移写在代码里但尚未执行，
 *   重建镜像后该列就有了，且服务代码真的在写入。当日已 revert（e19faebf）。
 */
export function evaluateFlywayDrift({ codeMax, dbMax }) {
  if (codeMax == null || dbMax == null) {
    return {
      level: 'skip',
      message: '无法读取迁移版本（代码目录或 flyway_schema_history 缺失），跳过 schema 核对'
    };
  }
  if (codeMax <= dbMax) {
    return { level: 'ok', message: `库 schema 已是最新（代码最高 V${codeMax}，库最高 V${dbMax}）` };
  }
  return {
    level: 'error',
    message:
      `库 schema 滞后：代码有 V${codeMax}，库只执行到 V${dbMax}（差 ${codeMax - dbMax} 版）` +
      ' ⇒ 现在查表结构得到的结论不可信（本次误删风控列即此原因），先重启服务让 Flyway 追平'
  };
}

/** 后端判定：services/**\/*.java、db/migration、db/seed、pom.xml、compose/dockerfile */
export function isBackendPath(p) {
  return (
    /^services\/.*\.(java|xml|sql)$/.test(p) ||
    /^services\/.*\/db\/(migration|seed)\//.test(p) ||
    /^services\/.*pom\.xml$/.test(p) ||
    /^pom\.xml$/.test(p) ||
    /^infra\/docker\//.test(p)
  );
}

// 🔴 必须走异步子进程（check-gate-runtime-hygiene 判据）：WorkBuddy 垫片下同步 spawn
// EBUSY 会把「没跑」记成「全红」。runAsync 的 status 永不为 null，与原 sh 判据等价。
async function sh(cmd, args) {
  const r = await runAsync(cmd, args, { cwd: ROOT });
  return { ok: r.status === 0, out: (r.stdout || '').trim(), err: (r.stderr || '').trim() };
}

async function main() {
  const strict = process.argv.includes('--strict');
  const head = await sh('git', ['rev-parse', '--short=8', 'HEAD']);
  if (!head.ok) {
    console.error('[check-runtime-drift] 无法读取 HEAD —— git 环境异常，判红');
    process.exit(1);
  }
  const headSha = head.out;

  const ps = await sh('docker', ['ps', '--format', '{{.Names}}\t{{.Image}}']);
  if (!ps.ok) {
    console.log('[check-runtime-drift] SKIP：docker 不可用，无法核对运行态');
    process.exit(0);
  }

  const rows = ps.out
    .split(/\r?\n/)
    .map((l) => l.split('\t'))
    .filter(([name, image]) => name && image && image.startsWith('ai-cabinet/'))
    .map(([name, image]) => ({ name, image, sha: parseImageSha(image) }));

  if (!rows.length) {
    console.log('[check-runtime-drift] SKIP：没有以 ai-cabinet/ 镜像运行的容器');
    process.exit(0);
  }

  let worst = 'ok';
  const order = { ok: 0, skip: 1, warn: 2, error: 3 };

  for (const row of rows) {
    let commitsBehind = -1;
    let backendChanged = false;
    if (row.sha && row.sha !== headSha) {
      const anc = await sh('git', ['merge-base', '--is-ancestor', row.sha, 'HEAD']);
      if (anc.ok) {
        const cnt = await sh('git', ['rev-list', '--count', `${row.sha}..HEAD`]);
        commitsBehind = cnt.ok ? Number(cnt.out) : -1;
        const files = await sh('git', ['diff', '--name-only', `${row.sha}..HEAD`]);
        backendChanged = files.ok && files.out.split(/\r?\n/).some(isBackendPath);
      }
    }
    const v = evaluateDrift({ headSha, imageSha: row.sha, commitsBehind, backendChanged });
    const icon = { ok: '✓', skip: '·', warn: '!', error: '✗' }[v.level];
    console.log(`${icon} ${row.name}  ${row.image}`);
    console.log(`    ${v.message}`);
    if (order[v.level] > order[worst]) worst = v.level;
  }

  // ── 数据库 schema 滞后（与代码滞后同源：迁移写在代码里、没跑到库）──
  const migDir = path.join(ROOT, 'services/trade-service/src/main/resources/db/migration');
  let codeMax = null;
  if (fs.existsSync(migDir)) {
    const versions = fs
      .readdirSync(migDir)
      .map((f) => /^V(\d+)__/.exec(f)?.[1])
      .filter(Boolean)
      .map(Number);
    if (versions.length) codeMax = Math.max(...versions);
  }
  let dbMax = null;
  const q = await sh('docker', [
    'exec',
    '-i',
    'ai-cabinet-postgres-1',
    'psql',
    '-U',
    'aicabinet',
    '-d',
    'aicabinet',
    '-tA',
    '-c',
    "SELECT max(version::int) FROM flyway_schema_history WHERE version ~ '^[0-9]+$'"
  ]);
  if (q.ok && q.out) dbMax = Number(q.out);
  const fv = evaluateFlywayDrift({ codeMax, dbMax });
  console.log(`\n${fv.level === 'ok' ? '✓' : fv.level === 'error' ? '✗' : '·'} 数据库 schema`);
  console.log(`    ${fv.message}`);
  if (order[fv.level] > order[worst]) worst = fv.level;

  if (worst === 'error' && strict) {
    console.error(
      '\n[check-runtime-drift] FAIL（strict）：运行态落后（代码或 schema），先重建镜像再验证/推送'
    );
    console.error(
      '  重建：cd infra && IMAGE_TAG=$(git rev-parse --short=8 HEAD) docker compose \\'
    );
    console.error(
      '        -f docker-compose.full.yml -f docker-compose.win-ports.yml up -d --build trade-service'
    );
    process.exit(1);
  }
  if (worst === 'error') {
    console.log(
      '\n[check-runtime-drift] WARN：运行态落后（非 strict，不阻断）。验证后端行为前请先重建镜像。'
    );
  } else {
    console.log('\n[check-runtime-drift] OK');
  }
  process.exit(0);
}

if (
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(fileURLToPath(import.meta.url))
) {
  main().catch((e) => {
    console.error('[check-runtime-drift] 异常退出：', e?.stack || e);
    process.exit(1);
  });
}
