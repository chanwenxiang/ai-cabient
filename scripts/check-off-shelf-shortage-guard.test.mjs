#!/usr/bin/env node
/**
 * check-off-shelf-shortage-guard 负向/正向夹具测试。
 * 运行：node scripts/check-off-shelf-shortage-guard.test.mjs
 */
import assert from 'node:assert/strict';
import {
  EXEMPTIONS,
  MIN_JAVA_FILES,
  MIN_MATCHED_METHODS,
  evaluateSources,
  formatReport,
  scanRepository
} from './check-off-shelf-shortage-guard.mjs';

const REL =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/SampleStockService.java';

let passed = 0;
function test(name, fn) {
  fn();
  passed++;
  console.log(`ok - ${name}`);
}

function wrapMethod(methodName, body) {
  return `
package com.aicabinet.trade.service;
public class SampleStockService {
    private int helper() { return 1; }
    public void ${methodName}(java.util.List<DeviceSkuInventory> rows, SkuCatalog sku) {
${body}
    }
}
`;
}

test('负向 1：SkuOnShelf + 缺货判定方法无下架原语 ⇒ 判红', () => {
  const src = wrapMethod(
    'listLowStock',
    `if (!SkuOnShelf.isOnShelf(sku)) return;
     int level = SkuStockLevel.of(0, 2);
     if (lowStockOnly) markShortage(level);`
  );
  const r = evaluateSources([{ relPath: REL, content: src }]);
  assert.equal(r.violations.length, 1);
  assert.match(r.violations[0], /SampleStockService#listLowStock/);
});

test('负向 2：同文件别的方法有 isOffShelf 不能给违规方法兜底（切片级粒度）', () => {
  const src = `
package com.aicabinet.trade.service;
public class SampleStockService {
    public boolean otherMethod(DeviceSkuInventory row) { return row.isOffShelf(); }
    public void slowMovers(SkuCatalog sku) {
        if (sku == null || !SkuOnShelf.isOnShelf(sku)) { return; }
        classifySlowMover(sku);
    }
}
`;
  const r = evaluateSources([{ relPath: REL, content: src }]);
  assert.equal(r.violations.length, 1);
  assert.match(r.violations[0], /#slowMovers/);
});

test('负向 3：注释里写 isOffShelf / findOffShelfSkuIds 不算数（maskComments 干扰文本落在被测切片内）', () => {
  const src = wrapMethod(
    'skuShortageRow',
    `// row.isOffShelf() findOffShelfSkuIds( offShelfKeys
     /* if (inv.isOffShelf()) continue; */
     if (!SkuOnShelf.isOnShelf(sku)) return;
     checkShortage(sku);`
  );
  const r = evaluateSources([{ relPath: REL, content: src }]);
  assert.equal(r.violations.length, 1);
});

test('正向 1：方法内 isOffShelf 跳过下架行 ⇒ 通过', () => {
  const src = wrapMethod(
    'doorCabinetStockStats',
    `for (var inv : rows) {
        if (!SkuOnShelf.isOnShelf(sku) || inv.isOffShelf()) continue;
        SkuStockLevel.of(inv.getQuantity(), 1);
     }`
  );
  const r = evaluateSources([{ relPath: REL, content: src }]);
  assert.deepEqual(r.violations, []);
});

test('正向 2：offShelfKeys / findOffShelfRowsByDeviceIds 键集剔除 ⇒ 通过', () => {
  const src = wrapMethod(
    'listInventory',
    `Set<String> offShelfKeys = load(inventoryRepository.findOffShelfRowsByDeviceIds(ids));
     if (SkuOnShelf.isOnShelf(sku) && lowStockOnly && !offShelfKeys.contains(k)) add(row);`
  );
  const r = evaluateSources([{ relPath: REL, content: src }]);
  assert.deepEqual(r.violations, []);
});

test('豁免棘轮：豁免方法已带下架原语 ⇒ 报豁免陈旧；未命中判据 ⇒ 也报陈旧', () => {
  const customEx = new Map([['SampleStockService#estimateStockoutLoss', '测试豁免理由']]);
  const withPrimitive = wrapMethod(
    'estimateStockoutLoss',
    `if (SkuOnShelf.isOnShelf(sku) && !row.isOffShelf()) countStockoutLoss(sku);`
  );
  const r1 = evaluateSources([{ relPath: REL, content: withPrimitive }], customEx);
  assert.equal(r1.staleExemptions.length, 1);

  const unrelated = wrapMethod('otherBiz', `return;`);
  const r2 = evaluateSources([{ relPath: REL, content: unrelated }], customEx);
  assert.equal(r2.staleExemptions.length, 1);
});

test('真实仓库：全量扫描通过且满足扫描面/命中数下限，豁免带非空理由', () => {
  const r = scanRepository();
  assert.equal(r.scannedFiles >= MIN_JAVA_FILES, true, `scannedFiles=${r.scannedFiles}`);
  assert.equal(r.matchedMethods >= MIN_MATCHED_METHODS, true, `matchedMethods=${r.matchedMethods}`);
  assert.deepEqual(formatReport(r), []);
  for (const reason of EXEMPTIONS.values()) {
    assert.ok(typeof reason === 'string' && reason.trim().length >= 10);
  }
});

console.log(`check-off-shelf-shortage-guard.test.mjs: ${passed} passed`);
