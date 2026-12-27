#!/usr/bin/env node
/**
 * 门禁：工作区里不得留有**未跟踪的源码文件** —— 防「误扫入未提交代码」。
 *
 * 背景（刚刚真实发生）：一次 `git add clients/` 把上一会话遗留在工作区、从未提交的
 * `clients/admin-vue/src/utils/cabinet-qr-poster.ts`（479 行）+ `DeviceDetailView` 改动
 * 一起扫进了提交并差点上线；它还把 admin 包顶超体积预算。
 *
 * 判据：`git ls-files --others --exclude-standard` 取未跟踪文件，过滤掉
 *   - 忽略目录：.tmp/ .trae/ .lingxi/ .cursor/ node_modules/ dist/ .idea/ .vscode/
 *   - 纯非源码（图片/字体/日志/.DS_Store 等）——靠下面的源码扩展名白名单天然排除；
 * 剩余的源码文件（.java .kt .ts .tsx .vue .js .mjs .cjs .sql .sh .ps1 .yml .yaml .xml .json
 * .md .conf .css .html——后四类 2026-12-27 补：根目录审查报告 .md、网关 .conf、
 * 小程序 .page.css 此前不在白名单，未跟踪也恒绿；编辑器 tmp 残留 ~*.tmp/*.TMP 同判红）
 * ⇒ **判红并列出清单**，提示「确认要提交就 git add；不提交就加 .gitignore 或移出工作区」。
 *
 * 逃生阀：环境变量 `ALLOW_UNTRACKED=1`（只认精确值 1）时降级为**警告并退出 0**，
 * 且必须在输出里显式打印「已按 ALLOW_UNTRACKED=1 放行 N 个文件」。
 *
 * fail-closed：git 不可用 / 取数失败 ⇒ 红，绝不把「git 挂了」当成「工作区干净」。
 *
 * 负向验证：`node scripts/check-untracked-sources.test.mjs`（临时 git 仓库，不碰真实树）。
 *
 *   node scripts/check-untracked-sources.mjs
 */
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gitAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-untracked-sources]';

export const SOURCE_EXTENSIONS = [
  '.java',
  '.kt',
  '.ts',
  '.tsx',
  '.vue',
  '.js',
  '.mjs',
  '.cjs',
  '.sql',
  '.sh',
  '.ps1',
  '.yml',
  '.yaml',
  '.xml',
  '.json',
  '.md',
  '.conf',
  '.css',
  '.html'
];

export const IGNORED_DIRS = [
  '.tmp',
  '.trae',
  '.lingxi',
  '.cursor',
  'node_modules',
  'dist',
  'target',
  '.idea',
  '.vscode'
];

/** 路径任一段命中忽略目录 ⇒ true（git 输出恒用 `/` 分隔，这里同时兜住 `\`）。 */
export function isIgnoredPath(p) {
  const segments = p.replace(/\\/g, '/').split('/').filter(Boolean);
  return segments.some((s) => IGNORED_DIRS.includes(s));
}

/**
 * 扩展名在源码白名单里 ⇒ true（图片/字体/日志/.DS_Store 等天然为 false）。
 * 编辑器 tmp 残留（~Foo.vue.A1B2.tmp、Foo.vue~RF123.TMP）同样判红：
 * 它们是源码副本，留着会被 git add <目录> 扫入或掩盖真文件状态。
 */
export function isTmpResidual(p) {
  const lower = p.replace(/\\/g, '/').toLowerCase();
  const base = lower.split('/').pop() ?? '';
  return base.startsWith('~') || lower.endsWith('.tmp');
}

export function isSourceFile(p) {
  const lower = p.replace(/\\/g, '/').toLowerCase();
  if (isTmpResidual(p)) return true;
  return SOURCE_EXTENSIONS.some((ext) => lower.endsWith(ext));
}

/**
 * 纯判据：files = 未跟踪文件清单（git 原始输出）。
 * 返回 { status: 'green'|'red'|'warn', hits, scanned }。
 */
export function judge(files, { allowUntracked = false } = {}) {
  if (!Array.isArray(files)) {
    return { status: 'red', hits: [], scanned: 0, reason: '未跟踪文件清单不可用（fail-closed）' };
  }
  const hits = [];
  for (const raw of files) {
    const p = String(raw ?? '').trim();
    if (!p) continue;
    if (isIgnoredPath(p)) continue;
    if (!isSourceFile(p)) continue;
    hits.push(p);
  }
  const status = hits.length === 0 ? 'green' : allowUntracked ? 'warn' : 'red';
  return { status, hits, scanned: files.length };
}

const isCli =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isCli) await main();

async function main() {
  // -z：NUL 分隔且**不加引号**，中文/空格路径不会被 git 转义
  const listed = await gitAsync(['ls-files', '--others', '--exclude-standard', '-z'], {
    cwd: ROOT
  });
  if (!listed.ok) {
    console.error(
      `${TAG} FAIL：git 不可用或取数失败（fail-closed，不当作「工作区干净」）：${listed.out}`
    );
    process.exit(1);
  }
  const files = listed.out.split('\0').filter(Boolean);
  // *.tmp/*.TMP 在 .gitignore 里 ⇒ --exclude-standard 永远列不到编辑器 tmp
  // 残留，judge 里的 tmp 判据是死代码（2026-12-27 接线复核）。补扫 ignored
  // 清单，只取 tmp 残留并入（其余 ignored 文件如 runtime-config.json 不判）。
  const ignored = await gitAsync(
    ['ls-files', '--others', '--ignored', '--exclude-standard', '-z'],
    { cwd: ROOT }
  );
  if (!ignored.ok) {
    console.error(`${TAG} FAIL：git ignored 清单取数失败（fail-closed）：${ignored.out}`);
    process.exit(1);
  }
  for (const p of ignored.out.split('\0').filter(Boolean)) {
    if (isTmpResidual(p) && !isIgnoredPath(p)) files.push(p);
  }
  const allowUntracked = process.env.ALLOW_UNTRACKED === '1';
  const r = judge(files, { allowUntracked });
  if (r.status === 'green') {
    console.log(
      `${TAG} OK：未跟踪文件 ${files.length} 个，其中源码 0 个（忽略目录与非源码已过滤）`
    );
    return;
  }
  const list = r.hits.map((p) => `  - ${p}`).join('\n');
  if (r.status === 'warn') {
    console.log(`${TAG} WARN：已按 ALLOW_UNTRACKED=1 放行 ${r.hits.length} 个文件：\n${list}`);
    return;
  }
  console.error(
    `${TAG} FAIL：发现 ${r.hits.length} 个未跟踪的源码文件（从未提交过，别被「git add <目录>」顺手扫进提交）：\n${list}\n` +
      '  确认要提交就 git add；不提交就加 .gitignore 或移出工作区。'
  );
  process.exit(1);
}
