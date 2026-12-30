#!/usr/bin/env node
/**
 * `check-java-batch-query-safety.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 *
 * 直接调门禁导出的 `checkOneFile` / `scanFloorError`，不扫真实树（门禁尾部有 main 守卫）。
 * 覆盖 2026-12-11 审阅修掉的两处假绿（MA-590）：
 *   ① `Collectors.toMap` 两参数判据必须认 prettier 折行写法；
 *   ② 扫描面塌陷（目录缺失/改名）必须判红，不能「0 文件 0 隐患 = OK」。
 *
 *   node scripts/check-java-batch-query-safety.test.mjs
 */
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { checkOneFile, scanFloorError } from './check-java-batch-query-safety.mjs';

const TAG = '[check-java-batch-query-safety.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const dir = mkdtempSync(join(tmpdir(), 'batch-query-safety-'));
function fixture(name, lines) {
  const p = join(dir, name);
  writeFileSync(p, lines.join('\n'));
  return p;
}

try {
  // 1) 批量查询空分支 `return Map.of();` ⇒ R1
  {
    const hits = checkOneFile(
      fixture('EmptyMap.java', [
        'package com.example.service;',
        'public class Svc {',
        '  public Map<String, Device> prefetch(Collection<String> ids) {',
        '    if (ids.isEmpty()) {',
        '      return Map.of();',
        '    }',
        '    return repo.findByIdIn(ids).stream().collect(Collectors.toMap(Device::getId, d -> d, (a, b) -> a));',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 1 && hits[0].rule === 'R1', `应命中 1 条 R1：${JSON.stringify(hits)}`);
  }

  // 2) prettier 折行的两参数 toMap ⇒ R2（旧正则排除空白，整类漏判）
  {
    const hits = checkOneFile(
      fixture('FoldedToMap.java', [
        'package com.example.service;',
        'public class Svc {',
        '  public Map<String, Sku> index(List<Sku> rows) {',
        '    return rows.stream()',
        '        .collect(',
        '            Collectors.toMap(',
        '                Sku::getSkuId,',
        '                s -> s',
        '            )',
        '        );',
        '  }',
        '}'
      ])
    );
    assert(
      hits.length === 1 && hits[0].rule === 'R2',
      `折行两参数应命中 R2：${JSON.stringify(hits)}`
    );
  }

  // 3) 三参数 toMap（合并函数里逗号不算顶层）⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('ThreeArgs.java', [
        'package com.example.service;',
        'public class Svc {',
        '  public Map<String, Sku> index(List<Sku> rows) {',
        '    return rows.stream().collect(Collectors.toMap(Sku::getId, s -> s, (a, b) -> a));',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 0, `三参数不应命中：${JSON.stringify(hits)}`);
  }

  // 4) 四参数（合并函数 + HashMap factory）⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('FourArgs.java', [
        'package com.example.service;',
        'public class Svc {',
        '  public Map<String, Sku> index(List<Sku> rows) {',
        '    return rows.stream().collect(',
        '        Collectors.toMap(Sku::getId, s -> s, (a, b) -> a, HashMap::new)',
        '    );',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 0, `四参数不应命中：${JSON.stringify(hits)}`);
  }

  // 5) 空分支用可变 HashMap ⇒ 不命中（正确修法不能被误报）
  {
    const hits = checkOneFile(
      fixture('MutableEmpty.java', [
        'package com.example.service;',
        'public class Svc {',
        '  public Map<String, Device> prefetch(Collection<String> ids) {',
        '    if (ids.isEmpty()) {',
        '      return new HashMap<>();',
        '    }',
        '    return repo.findByIdIn(ids).stream().collect(Collectors.toMap(Device::getId, d -> d, (a, b) -> a));',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 0, `可变空 Map 不应命中：${JSON.stringify(hits)}`);
  }

  // 6) 注释里的示例代码不算违规（maskComments 必须生效）
  {
    const hits = checkOneFile(
      fixture('Commented.java', [
        'package com.example.service;',
        'public class Svc {',
        '  // 反例：return Map.of();',
        '  /* .collect(Collectors.toMap(A::a, b -> b)) */',
        '  public Map<String, Sku> index(List<Sku> rows) {',
        '    return new HashMap<>();',
        '  }',
        '}'
      ])
    );
    assert(hits.length === 0, `注释内示例不应命中：${JSON.stringify(hits)}`);
  }

  // 7) 扫描面下限：低于阈值必须报错，真实量级不报
  {
    assert(scanFloorError(10) !== null, '10 个文件应判扫描面塌陷');
    assert(scanFloorError(994) === null, '994 个文件不应判红');
  }
} finally {
  try {
    rmSync(dir, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
    );
  }
}

console.log(`${TAG} OK：${checks} 条断言通过`);
