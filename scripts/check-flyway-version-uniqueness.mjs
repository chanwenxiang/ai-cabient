#!/usr/bin/env node
/**
 * 门禁：Flyway 版本号在 migration + seed 两个 locations 合并后仍唯一
 * （按 Flyway 语义归一：V0663 = V663、V663.0 = V663、V663_1 = V663.1）。
 *
 * 背景（2026-12-29 并行批次实证）：多个批次同日各取迁移号 V656–V662，
 * 靠人工协调才没撞号。现有覆盖有两处缝：
 *   - check-migration-safety 只扫 db/migration 一个目录、按文件名字符串
 *     比对（V0663 与 V663 被当两个号），且 seed 目录里的 V 文件不在面内；
 *     而 Flyway locations 同时含 migration+seed（deploy 期望水位同源），
 *     跨目录同号 / 前导零同号都会在启动时以 duplicate version 拒服，
 *     且 flyway-drift-check 的 byVersion Map 会把同号后写覆盖先写，
 *     部署前漂移对账也看不见。
 *   - check-migration-number-order 只比「新号 > 基线最大号」，同批两个
 *     新文件同号（都大于基线）它不判。
 * 本门禁补这一格：全量枚举两目录、归一后查重，不依赖 git 基线，
 * 因此进聚合链也不恒真（与基线 diff 门禁性质不同）。
 *
 * fail-closed：任一目录读不到、版本化文件数低于下限（枚举失效）、
 * 或出现解析不出版本号的 V*.sql，一律红。
 * R__ 可重复迁移不占版本号，放行；非 .sql 文件（如 README）不判。
 *
 *   node scripts/check-flyway-version-uniqueness.mjs
 * 夹具：scripts/check-flyway-version-uniqueness.test.mjs
 */
import { readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const TAG = '[check-flyway-version-uniqueness]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const MIGRATION_DIRS = [
  'services/trade-service/src/main/resources/db/migration',
  'services/trade-service/src/main/resources/db/seed'
];
/** 版本化迁移数下限：现仓 600+，低于此说明枚举面失效。 */
export const MIN_VERSIONED = 400;

/**
 * Flyway 版本归一：`.` 与 `_` 都是分隔符，逐段去前导零，
 * 尾部零段去掉（663.0 = 663）。解析不出返回 null。
 */
export function normalizeVersion(raw) {
  if (!/^[\d._]+$/.test(raw)) return null;
  const parts = raw
    .split(/[._]+/)
    .filter(Boolean)
    .map((p) => String(Number(p)));
  if (!parts.length || parts.some((p) => p === 'NaN')) return null;
  while (parts.length > 1 && parts[parts.length - 1] === '0') parts.pop();
  return parts.join('.');
}

/**
 * 纯判定：[{dir, names}] → {problems, versionedCount, maxVersion}。
 * 同归一号出现于 ≥2 个文件（同目录或跨目录）即红，逐个点名；
 * V 开头 .sql 解析不出版本号即红（fail-closed，不猜）。
 */
export function evaluate(dirs) {
  const problems = [];
  const byVersion = new Map();
  const byRepeatable = new Map();
  let versionedCount = 0;
  for (const { dir, names } of dirs) {
    for (const name of names) {
      if (!/\.sql$/i.test(name)) continue;
      if (/^R__/.test(name)) {
        // R__ 同描述跨 locations 重复，Flyway 同样拒服（duplicate repeatable）
        const desc = name
          .replace(/^R__/, '')
          .replace(/\.sql$/i, '')
          .toLowerCase();
        const list = byRepeatable.get(desc) || [];
        list.push(`${dir}/${name}`);
        byRepeatable.set(desc, list);
        continue;
      }
      const m = name.match(/^V([\d._]+)__.+\.sql$/i);
      if (!m) {
        problems.push(
          `${dir}/${name}：V 开头的 .sql 解析不出版本号（命名应为 V<数字>__描述.sql），fail-closed`
        );
        continue;
      }
      const version = normalizeVersion(m[1]);
      if (!version) {
        problems.push(`${dir}/${name}：版本号 ${m[1]} 无法归一，fail-closed`);
        continue;
      }
      versionedCount++;
      const list = byVersion.get(version) || [];
      list.push(`${dir}/${name}`);
      byVersion.set(version, list);
    }
  }
  for (const [desc, list] of byRepeatable) {
    if (list.length > 1) {
      problems.push(
        `Flyway 可重复迁移 R__${desc} 重复（${list.length} 个文件，合并 locations 后启动即拒服）：\n    ${list.join('\n    ')}`
      );
    }
  }
  for (const [version, list] of byVersion) {
    if (list.length > 1) {
      problems.push(
        `Flyway 版本 V${version} 重复（${list.length} 个文件，合并 locations 后启动即 duplicate version 拒服）：\n    ${list.join('\n    ')}`
      );
    }
  }
  let maxVersion = null;
  for (const v of byVersion.keys()) {
    if (maxVersion === null) {
      maxVersion = v;
      continue;
    }
    const pa = v.split('.').map(Number);
    const pb = maxVersion.split('.').map(Number);
    for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
      const d = (pa[i] ?? 0) - (pb[i] ?? 0);
      if (d > 0) maxVersion = v;
      if (d !== 0) break;
    }
  }
  return { problems, versionedCount, maxVersion };
}

function main() {
  const dirs = [];
  for (const rel of MIGRATION_DIRS) {
    let names;
    try {
      names = readdirSync(join(ROOT, rel));
    } catch (e) {
      console.error(`${TAG} FAIL：读不到 ${rel}（${e.message}），fail-closed`);
      process.exit(1);
    }
    dirs.push({ dir: rel, names });
  }
  const { problems, versionedCount, maxVersion } = evaluate(dirs);
  if (versionedCount < MIN_VERSIONED) {
    problems.push(
      `只枚举到 ${versionedCount} 个版本化迁移（下限 ${MIN_VERSIONED}）——枚举面失效，fail-closed`
    );
  }
  if (problems.length) {
    console.error(`${TAG} FAIL：\n  ${problems.join('\n  ')}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：migration+seed 合并 ${versionedCount} 个版本化迁移无重号，最高 V${maxVersion}`
  );
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
