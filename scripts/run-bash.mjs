#!/usr/bin/env node
/**
 * 跨平台 bash 包装：门禁的 .sh 脚本（check-prod-env-secrets / backup-offsite-oss）需要 bash。
 *
 * 🔴 2026-12-10：Windows 上 `bash` 会解析到 `C:\windows\system32\bash.exe`（WSL 的 bash），
 * 而 WSL 的唯一发行版若是 `docker-desktop`（Docker Desktop 的内部精简发行版，**没有 /bin/bash**），
 * 就会报 `execvpe(/bin/bash) failed` ⇒ 门禁恒红，与脚本本身无关。
 * 实测本机 WSL 2.6.2 只有 docker-desktop 一个发行版，两条门禁因此长期红。
 *
 * 选 bash 的顺序：
 *   1. 环境变量 `AICABINET_BASH`（显式指定，最高优先）
 *   2. Windows：从 `git` 可执行文件反推 Git for Windows 根目录，取 `bin/bash.exe`
 *      （Git Bash 是 msys2 bash，能跑本仓 .sh；已实测两个门禁脚本 --self-test 通过）
 *   3. 兜底：PATH 里的 `bash`（Linux/macOS/CI 的正常情况，行为不变）
 *
 * 不硬编码本机路径：Git 装在 `D:\devTools\Git` 还是 `C:\Program Files\Git` 都靠 `where git` 反推。
 *
 * 用法：node scripts/run-bash.mjs <script.sh> [args...]
 */
import { spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';

const argv = process.argv.slice(2);
if (argv.length === 0) {
  console.error('[run-bash] 用法：node scripts/run-bash.mjs <script.sh> [args...]');
  process.exit(2);
}

/** 用 where/which 找可执行文件（不引第三方依赖）。 */
function which(cmd) {
  const probe = process.platform === 'win32' ? 'where' : 'which';
  const r = spawnSync(probe, [cmd], { encoding: 'utf8' });
  if (r.status !== 0 || !r.stdout) return null;
  return (
    r.stdout
      .split(/\r?\n/)
      .map((s) => s.trim())
      .find(Boolean) || null
  );
}

function resolveBash() {
  const explicit = process.env.AICABINET_BASH;
  if (explicit) {
    if (!existsSync(explicit)) {
      console.error(`[run-bash] AICABINET_BASH 指向的文件不存在：${explicit}`);
      process.exit(2);
    }
    return explicit;
  }

  if (process.platform === 'win32') {
    const git = which('git');
    if (git) {
      // git.exe 在 <GitRoot>/cmd/git.exe 或 <GitRoot>/bin/git.exe
      const gitRoot = dirname(dirname(git));
      for (const rel of [join('bin', 'bash.exe'), join('usr', 'bin', 'bash.exe')]) {
        const p = join(gitRoot, rel);
        if (existsSync(p)) return p;
      }
    }
    for (const p of [
      'C:\\Program Files\\Git\\bin\\bash.exe',
      'C:\\Program Files (x86)\\Git\\bin\\bash.exe'
    ]) {
      if (existsSync(p)) return p;
    }
  }

  return 'bash';
}

const bash = resolveBash();
const r = spawnSync(bash, argv, { stdio: 'inherit' });
if (r.error) {
  console.error(`[run-bash] 无法启动 ${bash}：${r.error.message}`);
  process.exit(127);
}
process.exit(r.status ?? 1);
