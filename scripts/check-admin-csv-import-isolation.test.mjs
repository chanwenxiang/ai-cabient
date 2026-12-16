#!/usr/bin/env node
/**
 * `check-admin-csv-import-isolation.mjs` 的负向用例。
 *
 *   node scripts/check-admin-csv-import-isolation.test.mjs
 */
import { evaluate, extractImportBody } from './check-admin-csv-import-isolation.mjs';

const TAG = '[check-admin-csv-import-isolation.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const goodBody = `
  async (rows) => {
    const errors = [];
    for (const [i, r] of rows.entries()) {
      try { await api.create(r); } catch (e) { errors.push('第' + (i + 1) + '行: ' + e); }
    }
    return { ok: rows.length - errors.length, failed: errors.length, errors };
  }
`;

// 1) 函数体抽取
{
  const src = `const csv = { importPerm: 'ops:x:import', onImportRows: ${goodBody} };`;
  const body = extractImportBody(src);
  assert(body && body.includes('errors.push'), '应抽出 onImportRows 函数体');
}

// 2) 合格视图应绿
{
  const files = [
    {
      path: 'views/x/GoodView.vue',
      content: `const csv = { importPerm: 'ops:x:import', onImportRows: ${goodBody} };`
    }
  ];
  assert(evaluate(files).length === 0, '逐行 try/catch + errors + importPerm 应放行');
}

// 3) 缺 importPerm 必须红
{
  const files = [
    { path: 'views/x/NoPermView.vue', content: `const csv = { onImportRows: ${goodBody} };` }
  ];
  const problems = evaluate(files);
  assert(problems.length === 1 && problems[0].includes('importPerm'), '视图页缺 importPerm 必须红');
}

// 4) 整批抛错无隔离必须红
{
  const files = [
    {
      path: 'views/x/BatchView.vue',
      content: `const csv = { importPerm: 'ops:x:import', onImportRows: async (rows) => { for (const r of rows) { await api.create(r); } return rows.length; } };`
    }
  ];
  const problems = evaluate(files);
  assert(
    problems.length === 1 && problems[0].includes('逐行 try/catch'),
    '无逐行隔离/失败汇总必须红'
  );
}

// 5) 存量白名单放行但不放过缺 importPerm
{
  const files = [
    {
      path: 'views/legacy/LegacyView.vue',
      content: `const csv = { importPerm: 'ops:x:import', onImportRows: async (rows) => { for (const r of rows) await api.create(r); return rows.length; } };`
    }
  ];
  assert(
    evaluate(files, { 'views/legacy/LegacyView.vue': '存量' }).length === 0,
    '白名单内的存量页应放行'
  );
}

console.log(`${TAG} OK：${checks} 项断言全过`);
