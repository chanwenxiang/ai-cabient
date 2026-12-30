#!/usr/bin/env node
/**
 * `check-gate-root-env-ban.mjs` 负向夹具：环境变量改根各形态必须红、
 * 注释/字符串里的字样不误报、扫描面塌陷 fail-closed。
 *   node scripts/check-gate-root-env-ban.test.mjs
 */
import { evaluate, MIN_GATE_FILES } from './check-gate-root-env-ban.mjs';

const TAG = '[check-gate-root-env-ban.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const LOW = { minFiles: 1 };
const judge = (src) => evaluate({ 'scripts/check-x.mjs': src }, LOW);

// 正例：固定仓根绿
assert(
  judge("const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');").length === 0,
  '固定仓根必须绿'
);
// 负例：GATE_ROOT 三形态必须红并点名
assert(
  judge('const ROOT = process.env.GATE_ROOT ? resolve(process.env.GATE_ROOT) : REPO;').some((p) =>
    p.includes('GATE_ROOT')
  ),
  'process.env.GATE_ROOT 改根必须红'
);
assert(
  judge("const ROOT = resolve(process.env['GATE_ROOT'] || '..');").some((p) =>
    p.includes('GATE_ROOT')
  ),
  "process.env['GATE_ROOT'] 改根必须红"
);
assert(
  judge('const ROOT = process.env.SCAN_ROOT || REPO;').some((p) => p.includes('SCAN_ROOT')),
  'process.env.*_ROOT 改根必须红（换个名字也不行）'
);
// 注释/字符串里的字样不算违规（中危 66 注释本身就写着 GATE_ROOT）
assert(
  judge('// 不接受 GATE_ROOT 环境变量改根\nconst ROOT = REPO;').length === 0,
  '注释里的 GATE_ROOT 不应红'
);
assert(
  judge('const MSG = "process.env.GATE_ROOT 已禁用";\nconst ROOT = REPO;').length === 0,
  '字符串里的字样不应红'
);
// 注释里的方括号举例不算违规（2026-12-30 元门禁自咬：自己的注释写着
// 方括号形态，raw 扫描把自己判红；掩注释后绿，真代码方括号仍红见上）
assert(
  judge("// 方括号形态 process.env['GATE_ROOT'] 同样禁用\nconst ROOT = REPO;").length === 0,
  '注释里的方括号形态举例不应红'
);
assert(
  judge("/* process.env['SCAN_ROOT'] */\nconst ROOT = REPO;").length === 0,
  '块注释里的方括号形态举例不应红'
);
// 非 ROOT 环境变量不误报
assert(judge('const CI = process.env.CI;').length === 0, 'process.env.CI 不应红');
// fail-closed：扫描面塌陷必须红
assert(evaluate({}).length > 0, '零文件必须红（fail-closed）');
assert(
  evaluate({ 'scripts/check-x.mjs': 'const ROOT = REPO;' }).some((p) =>
    p.includes(String(MIN_GATE_FILES))
  ),
  '默认锚点下单文件必须红（防扫描面缩水假绿）'
);

console.log(`${TAG} OK：${checks} 项断言全过`);
