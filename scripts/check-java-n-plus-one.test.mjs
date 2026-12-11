#!/usr/bin/env node
/**
 * `check-java-n-plus-one.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 *
 * 直接调门禁导出的 `scanSource`（门禁尾部有 main 守卫，import 不会扫真实树）。
 *
 *   node scripts/check-java-n-plus-one.test.mjs
 */
import { scanSource } from './check-java-n-plus-one.mjs';

const TAG = '[check-java-n-plus-one.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

function count(src) {
  return scanSource(src).length;
}

// 1) 增强 for 内单条查询 ⇒ 命中
assert(
  count('for (Item i : items) {\n  Asset a = repo.findById(i.getId());\n}') === 1,
  '增强 for 应命中'
);

// 2) forEach lambda 块内 ⇒ 命中
assert(
  count('items.forEach(it -> {\n  Asset a = repo.findById(it.getId());\n});') === 1,
  'forEach 应命中'
);

// 3) stream().map(...) 内 ⇒ 命中
assert(count('items.stream().map(it -> repo.findById(it.getId()));') === 1, 'stream.map 应命中');

// 4) 循环外 ⇒ 不命中
assert(
  count('Asset a = repo.findById(id);\nfor (Item i : items) { process(i); }') === 0,
  '循环外不应命中'
);

// 5) 注释里的调用 ⇒ 不命中
assert(
  count('for (Item i : items) {\n  // repo.findById(i.getId())\n  process(i);\n}') === 0,
  '注释内不应命中'
);

// 6) 字符串字面量里的调用 ⇒ 不命中
assert(count('for (Item i : items) {\n  log.info("findById test");\n}') === 0, '字符串内不应命中');

// 7) 无花括号的单语句 for 体 ⇒ 仍须命中
assert(count('for (Item i : items) repo.findById(i.getId());') === 1, '无花括号 for 体应命中');

// 8) 四种单条查询方法名都要认
for (const method of ['findById', 'findOne', 'getById', 'selectById']) {
  assert(
    count(`for (Item i : items) {\n  repo.${method}(i.getId());\n}`) === 1,
    `${method} 应命中`
  );
}

// 9) 嵌套循环里的命中只算一次，且行号指向真实调用行
{
  const hits = scanSource(
    ['for (A a : as) {', '  for (B b : bs) {', '    repo.findById(b.getId());', '  }', '}'].join(
      '\n'
    )
  );
  assert(hits.length === 1, `嵌套循环应只算 1 次，实际 ${hits.length}`);
  assert(hits[0].line === 3, `行号应为 3，实际 ${hits[0].line}`);
  assert(hits[0].method === 'findById', `方法名应为 findById，实际 ${hits[0].method}`);
}

// 10) 同一循环内两处调用 ⇒ 2 条命中
assert(
  count('for (Item i : items) {\n  repo.findById(i.getId());\n  repo.selectById(i.getId());\n}') ===
    2,
  '同一循环两处调用应计 2 条'
);

console.log(`${TAG} OK：${checks} 条断言通过`);
