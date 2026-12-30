/**
 * S8③ couplingDebt 夹具共享库：沙箱 + 门禁 spawn。
 *
 * 用法：createSandbox() 拿沙箱句柄 → copy/copyTree 复制门禁扫描的真实文件 →
 * expectGreen(门禁, root) 跑基线 → write/copyTree 注入缺陷 → expectRed 断言红。
 *
 * 🔴 2026-12-30 gate-root-env-ban：门禁扫描根一律脚本相对固定仓根，
 * 不再接受环境变量改根（CI 可被改指假树假绿）。沙箱注入改走把门禁脚本
 * 本体复制到沙箱 scripts/ 下再 spawn 副本——副本的脚本相对仓根即沙箱根，
 * 判据与生产路径完全同口径。注意：被复制的门禁不得有相对模块 import
 * （单文件自包含），新增沙箱夹具时先核这一点。
 */
import { mkdtempSync, mkdirSync, copyFileSync, readdirSync, writeFileSync, rmSync } from 'node:fs';
import { join, dirname, resolve } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { runAsync } from './async-spawn.mjs';

const LIB_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');

/**
 * 新建全新沙箱目录（mkdtempSync）——准备阶段不删旧目录，避免累计删除撞
 * safe-delete 批量护栏；调用方登记返回值并在收尾 best-effort 清理。
 * @param {string} prefix 目录前缀
 * @param {string} [base] 父目录，默认 <repo>/.tmp
 */
export function makeSandbox(prefix, base = join(LIB_ROOT, '.tmp')) {
  mkdirSync(base, { recursive: true });
  return mkdtempSync(join(base, `${prefix}-`));
}

/** 收尾清理：逐个 best-effort rmSync，失败只 warn 残留路径，不改变已定版结果。 */
export function cleanupSandboxesBestEffort(dirs, tag) {
  for (const dir of dirs) {
    try {
      rmSync(dir, { recursive: true, force: true });
    } catch (e) {
      console.warn(
        `${tag} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
      );
    }
  }
}

export function createSandbox() {
  const root = mkdtempSync(join(tmpdir(), 'gate-sandbox-'));
  const api = {
    root,
    /** 复制单个真实文件（保持相对路径） */
    copy(rel) {
      const dst = join(root, rel);
      mkdirSync(dirname(dst), { recursive: true });
      copyFileSync(join(LIB_ROOT, rel), dst);
    },
    /** 递归复制目录（可按扩展名过滤；跳过 target/node_modules） */
    copyTree(rel, exts) {
      const walk = (srcDir, dstDir) => {
        let entries;
        try {
          entries = readdirSync(srcDir, { withFileTypes: true });
        } catch {
          return;
        }
        for (const e of entries) {
          const src = join(srcDir, e.name);
          const dst = join(dstDir, e.name);
          if (e.isDirectory()) {
            if (['target', 'node_modules', 'static', 'dist'].includes(e.name)) continue;
            walk(src, dst);
          } else if (!exts || exts.some((x) => e.name.endsWith(x))) {
            mkdirSync(dirname(dst), { recursive: true });
            copyFileSync(src, dst);
          }
        }
      };
      walk(join(LIB_ROOT, rel), join(root, rel));
    },
    /**
     * 按文件名自动寻径复制：在源码根（services/clients/scripts/packages/common/infra）里
     * 找到每个文件名的真实位置，按原相对路径复制。适合「门禁读几十个 java 文件」的
     * 夹具——免手工枚举路径（漏一个就基线红）。
     */
    copyByFilenames(
      names,
      searchRoots = ['services', 'clients', 'scripts', 'packages', 'common', 'infra']
    ) {
      const byName = new Map();
      for (const base of searchRoots) {
        const walk = (dir) => {
          let entries;
          try {
            entries = readdirSync(join(LIB_ROOT, base, dir), { withFileTypes: true });
          } catch {
            return;
          }
          for (const e of entries) {
            const relFromBase = dir ? `${dir}/${e.name}` : e.name;
            if (e.isDirectory()) {
              if (['target', 'node_modules', 'static', 'dist'].includes(e.name)) continue;
              walk(relFromBase);
            } else if (!byName.has(e.name)) {
              byName.set(e.name, `${base}/${relFromBase}`);
            }
          }
        };
        walk('');
      }
      const missing = [];
      for (const name of names) {
        const found = byName.get(name);
        if (!found) {
          missing.push(name);
          continue;
        }
        this.copy(found);
      }
      if (missing.length) throw new Error(`沙箱寻径失败，找不到：${missing.join(', ')}`);
    },
    write(rel, content) {
      const dst = join(root, rel);
      mkdirSync(dirname(dst), { recursive: true });
      writeFileSync(dst, content);
    }
  };
  return api;
}

export async function runGate(gateFile, root) {
  // 每次运行前把当前门禁本体复制进沙箱 scripts/（夹具可能已改过沙箱树，
  // 门禁副本必须与真实门禁逐字节一致，防沙箱里跑的是旧副本假绿/假红）
  const dst = join(root, 'scripts', gateFile);
  mkdirSync(dirname(dst), { recursive: true });
  copyFileSync(join(LIB_ROOT, 'scripts', gateFile), dst);
  return runAsync(process.execPath, [dst]);
}

/** 同 runGate，但可注入额外环境变量：用于钉住「旧改根 env 已失效」的负向回归。 */
export async function runGateWithEnv(gateFile, root, extraEnv) {
  const dst = join(root, 'scripts', gateFile);
  mkdirSync(dirname(dst), { recursive: true });
  copyFileSync(join(LIB_ROOT, 'scripts', gateFile), dst);
  return runAsync(process.execPath, [dst], { env: { ...process.env, ...extraEnv } });
}

/** 基线必须绿（沙箱复制的是当前真实文件） */
export async function expectGreen(gateFile, root) {
  const r = await runGate(gateFile, root);
  if (r.status !== 0) {
    throw new Error(
      `${gateFile} 沙箱基线应为绿，实际 exit=${r.status}：${(r.stderr || r.stdout || '').slice(-500)}`
    );
  }
}

/** 注入缺陷后必须红，且红因包含预期关键字（证明红的是注入的那条判据） */
export async function expectRed(gateFile, root, needle) {
  const r = await runGate(gateFile, root);
  if (r.status === 0) {
    throw new Error(`${gateFile} 注入缺陷后仍绿（判据失效）`);
  }
  const out = (r.stderr || '') + (r.stdout || '');
  if (needle && !out.includes(needle)) {
    throw new Error(`${gateFile} 红因未包含「${needle}」：${out.slice(-500)}`);
  }
}
