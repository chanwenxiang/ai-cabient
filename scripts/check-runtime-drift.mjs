#!/usr/bin/env node
/**
 * 门禁：「已修复 ≠ 已部署」——比对**运行中的镜像**与当前 HEAD，发现运行态落后。
 *
 * 🔴 为什么需要（2026-12-01 实测）：
 *   D2 假表格审计抓出「余额退款页 userName/reviewerName 永远不显示」，一度被当成代码缺陷。
 *   实际是：修复提交 6b828dc7 在 11-28，而运行镜像 `ai-cabinet/trade-service:f3e0f864-ma407`
 *   构建于 **11-23**，容器只是 restart 过 ⇒ 跑的是 5 天前的代码。
 *   这类「你以为修好了、用户看到的还是旧的」比代码缺陷更难发现：源码、单测、CI 全绿。
 *
 * 判据（时间戳/哈希比对，不存在解释空间，不会腐化）：
 *   1. 取 HEAD 短 sha；
 *   2. 取所有 `ai-cabinet/*` 镜像的容器，从其 tag 里提取 commit sha；
 *   3. 相等 ⇒ ok；运行 sha 是 HEAD 祖先 ⇒ drift（可算出落后几个提交）；
 *      tag 里没有 sha（如 `:local`）⇒ unknown。
 *
 * 分级（关键设计，避免把人逼去绕过）：
 *   - drift 且落后区间含**后端/迁移**改动 ⇒ `error`（此时任何基于运行态的验证都不可信）
 *   - drift 但只改了文档/前端/脚本 ⇒ `warn`（前端由 dev server 直接读源码，不必重建镜像）
 *   - 默认**只 WARN 不阻断**；`--strict`（preflight --full 用）才把 error 变成 exit 1。
 *
 * 用法：
 *   node scripts/check-runtime-drift.mjs [--strict]
 * 退出码：0 = 通过（含 warn/skip，环境不可用时也返回 0，避免 preflight 被环境问题拦红）；1 = strict 下存在 error，或 git 不可用
 */
import { spawnSync } from 'node:child_process';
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
 * 核心判据（纯函数，供 sibling .test.mjs 直接调用）。
 * @param {{headSha:string, imageSha:string|null, commitsBehind:number, backendChanged:boolean}} p
 * @returns {{level:'ok'|'skip'|'warn'|'error', message:string}}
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

function sh(cmd, args) {
  const r = spawnSync(cmd, args, { cwd: ROOT, encoding: 'utf8', shell: false });
  return { ok: r.status === 0, out: (r.stdout || '').trim(), err: (r.stderr || '').trim() };
}

function main() {
  const strict = process.argv.includes('--strict');
  const head = sh('git', ['rev-parse', '--short=8', 'HEAD']);
  if (!head.ok) {
    console.error('[check-runtime-drift] 无法读取 HEAD —— git 环境异常，判红');
    process.exit(1);
  }
  const headSha = head.out;

  const ps = sh('docker', ['ps', '--format', '{{.Names}}\t{{.Image}}']);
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
      const anc = sh('git', ['merge-base', '--is-ancestor', row.sha, 'HEAD']);
      if (anc.ok) {
        const cnt = sh('git', ['rev-list', '--count', `${row.sha}..HEAD`]);
        commitsBehind = cnt.ok ? Number(cnt.out) : -1;
        const files = sh('git', ['diff', '--name-only', `${row.sha}..HEAD`]);
        backendChanged = files.ok && files.out.split(/\r?\n/).some(isBackendPath);
      }
    }
    const v = evaluateDrift({ headSha, imageSha: row.sha, commitsBehind, backendChanged });
    const icon = { ok: '✓', skip: '·', warn: '!', error: '✗' }[v.level];
    console.log(`${icon} ${row.name}  ${row.image}`);
    console.log(`    ${v.message}`);
    if (order[v.level] > order[worst]) worst = v.level;
  }

  if (worst === 'error' && strict) {
    console.error(
      '\n[check-runtime-drift] FAIL（strict）：运行态落后且含后端改动，先重建镜像再验证/推送'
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
  main();
}
