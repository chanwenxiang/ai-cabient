#!/usr/bin/env node
/**
 * `check-consumer-balance-display.mjs` 的负向用例（防恒真 / 恒假）。
 *
 *   node scripts/check-consumer-balance-display.test.mjs
 */
import {
  MIN_BALANCE_FILES,
  MIN_FILES,
  collectFiles,
  evaluate
} from './check-consumer-balance-display.mjs';

const TAG = '[check-consumer-balance-display.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const base = { minFiles: 1, minBalanceFiles: 1 };

// 1) R1：直读 balanceCents 必须报（§27 recharge 原型）
{
  const { problems } = evaluate({
    ...base,
    files: [{ file: 'recharge.vue', text: 'const y = fmtMoney(acc.balanceCents);' }]
  });
  assert(
    problems.some((p) => p.includes('R1') && p.includes('recharge.vue')),
    '直读 balanceCents 必须报 R1'
  );
}

// 2) R1：availableCents 不得被误判成 balanceCents
{
  const { problems } = evaluate({
    ...base,
    files: [
      {
        file: 'a.vue',
        text: 'const y = fmtMoney(availableCents(acc));\nconst f = fmtMoney(acc.frozenCents);'
      }
    ]
  });
  assert(!problems.some((p) => p.includes('R1')), 'availableCents / frozenCents 不得误报 R1');
}

// 3) R2：展示可用余额却无冻结口径必须报
{
  const { problems } = evaluate({
    ...base,
    files: [{ file: 'x.vue', text: 'const y = fmtMoney(availableCents(acc));' }]
  });
  assert(
    problems.some((p) => p.includes('R2')),
    '有可用余额却无冻结口径必须报 R2'
  );
}

// 4) R2：frozenCents / frozenYuan 任一形态都算给了冻结
{
  for (const frozen of ['acc.frozenCents', 'frozenYuan']) {
    const { problems } = evaluate({
      ...base,
      files: [{ file: 'x.vue', text: `const y = fmtMoney(availableCents(acc));\n${frozen};` }]
    });
    assert(!problems.some((p) => p.includes('R2')), `${frozen} 形态应算已给冻结`);
  }
}

// 5) evaluate：干净 + 锚点满足 → 不得报任何问题（防恒红）
{
  const { problems, stats } = evaluate({
    ...base,
    files: [
      { file: 'a.vue', text: 'fmtMoney(availableCents(acc));\nacc.frozenCents;' },
      { file: 'b.vue', text: 'const z = 1;' }
    ]
  });
  assert(problems.length === 0, `干净时不得报任何问题，实得 ${problems.join(' | ')}`);
  assert(stats.balanceFiles === 1, '应统计到 1 个余额展示点');
}

// 6) R3：扫描文件数不足必须报（防「路径写错 → 扫到 0 个 → 恒绿」）
{
  const { problems } = evaluate({
    files: [],
    minFiles: 25,
    minBalanceFiles: 1
  });
  assert(
    problems.some((p) => p.includes('R3')),
    '扫到 0 个文件必须报 R3 锚点'
  );
}

// 7) R3：余额展示点不足必须报（防「口径工具改名 → 命中 0 → 恒绿」）
{
  const { problems } = evaluate({
    files: [{ file: 'a.vue', text: 'const z = 1;' }],
    minFiles: 1,
    minBalanceFiles: 4
  });
  assert(
    problems.some((p) => p.includes('R3')),
    '命中 0 个余额展示点必须报 R3'
  );
}

// 8) collectFiles：真实扫描范围正确（pages + components，排除 .test.ts）
{
  const files = collectFiles('clients/consumer-mp').map((f) => f.replace(/\\/g, '/'));
  assert(files.length >= 25, `应扫到 ≥25 个文件，实测 ${files.length}`);
  assert(
    files.every((f) => !f.endsWith('.test.ts')),
    '.test.ts 必须被排除'
  );
  assert(
    files.some((f) => f.includes('/src/pages/')) &&
      files.some((f) => f.includes('/src/components/')),
    'pages 与 components 都必须在扫描范围'
  );
  assert(
    !files.some((f) => f.includes('/src/utils/')),
    'utils（工具层 account.ts）不得在扫描范围 —— 它是 availableCents 的定义处'
  );
}

// 9) 锚点常量不得被悄悄改小
{
  assert(MIN_FILES >= 25, `文件数锚点不得低于 25（实测 32），当前 ${MIN_FILES}`);
  assert(MIN_BALANCE_FILES >= 4, `余额展示点锚点不得低于 4（实测 5），当前 ${MIN_BALANCE_FILES}`);
}

console.log(`${TAG} OK：${checks} 项断言全过`);
