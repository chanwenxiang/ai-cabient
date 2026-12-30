#!/usr/bin/env node
/**
 * `check-flyway-version-uniqueness.mjs` 的负向夹具。
 *   node scripts/check-flyway-version-uniqueness.test.mjs
 */
import { evaluate, normalizeVersion } from './check-flyway-version-uniqueness.mjs';

const TAG = '[check-flyway-version-uniqueness.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const judge = (migration, seed = []) =>
  evaluate([
    { dir: 'db/migration', names: migration },
    { dir: 'db/seed', names: seed }
  ]);

// 归一语义
assert(normalizeVersion('663') === '663', '663 归一');
assert(normalizeVersion('0663') === '663', '前导零归一');
assert(normalizeVersion('663.0') === '663', '尾零段归一');
assert(normalizeVersion('663_1') === '663.1', '下划线分隔归一');
assert(normalizeVersion('abc') === null, '非数字版本号解析失败');

// 正常面绿：含 R__ 种子与非 sql 文件
const ok = judge(['V656__a.sql', 'V657__b.sql', 'V662__c.sql'], ['R__seed_demo.sql', 'README.md']);
assert(ok.problems.length === 0, `无重号必须绿：${ok.problems.join('; ')}`);
assert(ok.versionedCount === 3 && ok.maxVersion === '662', '计数与最高号');

// 同批并行撞号（2026-12-29 形态）：两个新文件同号必须红
assert(
  judge(['V663__batch_a.sql', 'V663__batch_b.sql']).problems.some((p) => p.includes('V663 重复')),
  '同目录同号必须红'
);
// 跨 locations 撞号：seed 里的 V 与 migration 同号（safety 门禁扫不到 seed）
assert(
  judge(['V663__a.sql'], ['V663__seed_fix.sql']).problems.length === 1,
  '跨 migration/seed 同号必须红'
);
// 前导零 / 尾零伪装同号（字符串比对看不见，Flyway 语义同号）
assert(judge(['V663__a.sql', 'V0663__b.sql']).problems.length === 1, 'V663 与 V0663 必须红');
assert(judge(['V663__a.sql', 'V663.0__b.sql']).problems.length === 1, 'V663 与 V663.0 必须红');
// 解析不出的 V 文件 fail-closed，不放行
assert(judge(['V__no_version.sql']).problems.length === 1, 'V__ 无版本号必须红');
assert(judge(['V663_no_double_underscore.sql']).problems.length === 1, '缺双下划线的 V 文件必须红');
// 语义补（2026-12-30）：R__ 同描述跨 locations、小写 v、V663.1 与 V663_1
assert(
  judge(['R__seed_view.sql'], ['R__seed_view.sql']).problems.some((p) => p.includes('可重复迁移')),
  'R__ 同描述跨 migration/seed 必须红'
);
assert(judge(['v663__a.sql', 'V663__b.sql']).problems.length === 1, '小写 v663 与 V663 必须红');
assert(judge(['V663.1__a.sql', 'V663_1__b.sql']).problems.length === 1, 'V663.1 与 V663_1 必须红');

// 空面：计数 0（主程序据下限 fail-closed）
assert(judge([]).versionedCount === 0, '空目录计数应为 0');

console.log(`${TAG} OK：${checks} 项断言全过`);
