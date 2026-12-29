#!/usr/bin/env node
/**
 * `check-admin-data-row-guard.mjs` 负向夹具：合成正例绿、逐条注入违规红、
 * 真实仓面绿。   node scripts/check-admin-data-row-guard.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { problemsInSource } from './check-admin-data-row-guard.mjs';

const TAG = '[check-admin-data-row-guard.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const GOOD = `
public class AdminDataManageService {
  private static final Map<String, Set<String>> DERIVED_COLUMNS = Map.of();
  public Map<String, Object> rowDetail(String table, String id) {
    requireManaged(table);
    PkColumn pk = primaryKey(table);
    for (String col : columnTypes(table).keySet()) {
      if (derivedColumns(table).contains(col)) continue;
    }
    Map<String, Object> row = new LinkedHashMap<>();
    row.keySet().removeIf(col -> derivedColumns(table).contains(col));
    return row;
  }
  public void deleteRow(Long operatorId, String table, String id) {
    requireManaged(table);
    requireWritable(table);
    if (deleteProtectedTables().contains(table)) { throw new RuntimeException(); }
    PkColumn pk = primaryKey(table);
    jdbc.update("DELETE FROM t WHERE id = ?", id);
  }
  public int updateRow(Long operatorId, String table, String id, Map<String, Object> columns) {
    requireManaged(table);
    requireWritable(table);
    PkColumn pk = primaryKey(table);
    Map<String, Object> safe = validatedColumns(types, columns, excludedForWrite(table, pk.name()));
    return 1;
  }
  public int insertRow(Long operatorId, String table, Map<String, Object> columns) {
    requireManaged(table);
    requireWritable(table);
    Map<String, Object> safe = validatedColumns(types, columns, excludedForWrite(table, null));
    return 1;
  }
  private PkColumn primaryKey(String table) {
    java.util.List<PkColumn> pks = findPrimaryKeys(table);
    if (pks.isEmpty()) { throw new RuntimeException(); }
    if (pks.size() > 1) { throw new RuntimeException(); }
    return pks.get(0);
  }
  private static Set<String> excludedForWrite(String table, String pkColumn) {
    Set<String> out = new LinkedHashSet<>(derivedColumns(table));
    if (pkColumn != null) out.add(pkColumn);
    return out;
  }
}
`;

assert(problemsInSource(GOOD).length === 0, `合成正例应绿：${problemsInSource(GOOD)}`);
assert(problemsInSource(GOOD.replaceAll('\n', '\r\n')).length === 0, 'CRLF 正例应绿（入口归一）');
assert(problemsInSource('').length > 0, '空源码必须红（fail-closed）');
assert(problemsInSource('// 只有注释 requireWritable(table)').length > 0, '注释里的锚点不算数');

const mutations = [
  [
    '复合主键只按首列',
    GOOD.replace('findPrimaryKeys(table)', 'findPrimaryKey(table)'),
    /findPrimaryKeys/
  ],
  [
    '复合主键不抛错',
    GOOD.replace('if (pks.size() > 1) { throw new RuntimeException(); }', ''),
    /size\(\)>1/
  ],
  [
    'deleteRow 用首列定位',
    GOOD.replace(
      'PkColumn pk = primaryKey(table);\n    jdbc.update',
      'PkColumn pk = findPrimaryKey(table);\n    jdbc.update'
    ),
    /findPrimaryKey/
  ],
  [
    '删除未查写保护',
    GOOD.replace(
      'requireManaged(table);\n    requireWritable(table);\n    if (deleteProtectedTables()',
      'requireManaged(table);\n    if (deleteProtectedTables()'
    ),
    /requireWritable/
  ],
  [
    'rowDetail 回吐派生列',
    GOOD.replace('row.keySet().removeIf(col -> derivedColumns(table).contains(col));', ''),
    /派生列排除/
  ],
  [
    '写侧不排除派生列',
    GOOD.replace(
      'Set<String> out = new LinkedHashSet<>(derivedColumns(table));',
      'Set<String> out = new LinkedHashSet<>();'
    ),
    /excludedForWrite/
  ],
  [
    'updateRow 不经 excludedForWrite',
    GOOD.replace('excludedForWrite(table, pk.name())', 'Set.of(pk.name())'),
    /excludedForWrite/
  ]
];
for (const [name, mutated, expect] of mutations) {
  const problems = problemsInSource(mutated);
  assert(problems.length > 0, `注入「${name}」必须红`);
  assert(
    problems.some((p) => expect.test(p)),
    `注入「${name}」须因预期原因红，实际：${problems.join('；')}`
  );
}

// 真实仓面必须绿（现存违规不放宽：红了先修业务代码，不改门禁）。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const real = readFileSync(
  join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/AdminDataManageService.java'
  ),
  'utf8'
);
assert(real.length > 10000, '真实 AdminDataManageService 过小（扫描面塌陷）');
assert(problemsInSource(real).length === 0, `真实仓面应绿：${problemsInSource(real).join('；')}`);

console.log(`${TAG} OK：${checks} 项断言全过`);
