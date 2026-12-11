#!/usr/bin/env node
/**
 * `check-mp-public-config-cache.mjs` 的负向用例（防恒真 / 恒假）。
 *
 *   node scripts/check-mp-public-config-cache.test.mjs
 */
import {
  collectFiles,
  evaluate,
  findDirectCalls,
  stripComments
} from './check-mp-public-config-cache.mjs';

const TAG = '[check-mp-public-config-cache.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 真直打必须命中（两种调用形态）
{
  const src = 'const cfg = await consumerApi.consumerPublicConfig();';
  assert(findDirectCalls(src, 'consumerPublicConfig').length === 1, '方法调用形态必须命中');
  assert(findDirectCalls(src, 'merchantPublicConfig').length === 0, '不同 api 名不得误命中');
  assert(
    findDirectCalls('consumerPublicConfig()', 'consumerPublicConfig').length === 1,
    '裸调用形态必须命中'
  );
}

// 2) 单行注释里的调用不得命中（§23 留痕注释正是这个形态）
{
  const src = '// 原先每次 onShow 直打 consumerPublicConfig()；\nconst x = 1;';
  assert(
    findDirectCalls(stripComments(src), 'consumerPublicConfig').length === 0,
    '单行注释里的调用不得命中'
  );
}

// 3) 块注释（跨行）不得命中，且剥注释必须保持行数（否则报错行号漂移）
{
  const src = '/*\n * 且每次 bootstrap 都直打 `consumerPublicConfig()`。\n */\nconst y = 2;';
  const stripped = stripComments(src);
  assert(findDirectCalls(stripped, 'consumerPublicConfig').length === 0, '块注释里的调用不得命中');
  assert(
    stripped.split('\n').length === src.split('\n').length,
    '剥注释必须保持行数（否则 R1 报的行号会漂）'
  );
}

// 4) vue 模板注释不得命中
{
  const src = '<template>\n  <!-- consumerPublicConfig() 历史遗留 -->\n  <view />\n</template>';
  assert(
    findDirectCalls(stripComments(src), 'consumerPublicConfig').length === 0,
    '模板注释里的调用不得命中'
  );
}

// 5) 字符串里的 // 不得被当成注释起点（URL 场景）—— 且 URL 之后的真调用必须仍被抓到
{
  const src = "const u = 'https://example.com'; consumerPublicConfig();";
  const stripped = stripComments(src);
  assert(stripped.includes('example.com'), '字符串里的 // 不得把整行当注释抹掉');
  assert(
    findDirectCalls(stripped, 'consumerPublicConfig').length === 1,
    'URL 之后的真调用必须仍被抓到'
  );
}

// 6) collectFiles：排除 .test.ts（测试里的 not.toContain 字面量不得被当成真调用）
{
  const files = collectFiles('clients/consumer-mp').map((f) => f.replace(/\\/g, '/'));
  assert(files.length >= 25, `consumer-mp 应扫到 ≥25 个文件，实测 ${files.length}`);
  assert(
    files.every((f) => !f.endsWith('.test.ts')),
    '.test.ts 必须被排除'
  );
  assert(
    files.some((f) => f.includes('/src/pages/')) &&
      files.some((f) => f.includes('/src/components/')),
    'pages 与 components 都必须在扫描范围'
  );
}

// 7) evaluate：R1 命中必须报
{
  const problems = evaluate({
    targets: [{ app: 'consumer-mp', api: 'consumerPublicConfig', cacheLayer: 'x', minFiles: 1 }],
    filesByApp: {
      'consumer-mp': [{ file: 'a.vue', hits: [{ line: 3, text: 'consumerPublicConfig()' }] }]
    },
    cacheLayerOk: { 'consumer-mp': true }
  });
  assert(
    problems.some((p) => p.includes('R1')),
    '有命中时必须报 R1'
  );
}

// 8) evaluate：干净 + 锚点满足 + 缓存层在位 → 不得报任何问题（防恒红）
{
  const problems = evaluate({
    targets: [{ app: 'consumer-mp', api: 'consumerPublicConfig', cacheLayer: 'x', minFiles: 1 }],
    filesByApp: { 'consumer-mp': [{ file: 'a.vue', hits: [] }] },
    cacheLayerOk: { 'consumer-mp': true }
  });
  assert(problems.length === 0, '干净时不得报任何问题（防恒红）');
}

// 9) evaluate：R2 锚点不足必须报（防「路径写错 → 扫到 0 个 → 恒绿」）
{
  const problems = evaluate({
    targets: [{ app: 'consumer-mp', api: 'consumerPublicConfig', cacheLayer: 'x', minFiles: 25 }],
    filesByApp: { 'consumer-mp': [] },
    cacheLayerOk: { 'consumer-mp': true }
  });
  assert(
    problems.some((p) => p.includes('R2')),
    '扫到 0 个文件必须报 R2 锚点'
  );
}

// 10) evaluate：R3 缓存层缺失必须报（防「判据失去意义仍绿」）
{
  const problems = evaluate({
    targets: [{ app: 'consumer-mp', api: 'consumerPublicConfig', cacheLayer: 'x', minFiles: 1 }],
    filesByApp: { 'consumer-mp': [{ file: 'a.vue', hits: [] }] },
    cacheLayerOk: { 'consumer-mp': false }
  });
  assert(
    problems.some((p) => p.includes('R3')),
    '缓存层缺失必须报 R3'
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
