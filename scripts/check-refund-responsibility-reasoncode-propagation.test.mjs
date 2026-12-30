#!/usr/bin/env node
/** 配套夹具：退款责任方/reasonCode 传播门禁 B1-B4/S1-S3 负向验证。 */
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const BOX = join(ROOT, '.tmp', 'refund-propagation-fixture');
const SVC = 'services/trade-service/src/main/java/com/aicabinet/trade/service';

const batch = `class BatchRefundService {
  Object create(Validated validated, Batch hit) {
    if (!java.util.Objects.equals(validated.responsibilityParty(),
            hit.getResponsibilityParty())
        || !java.util.Objects.equals(validated.reasonCode(), hit.getReasonCode())) {
      throw new IllegalStateException("same key different params");
    }
    Batch batch = new Batch();
    batch.setReason(validated.reason());
    batch.setResponsibilityParty(validated.responsibilityParty());
    batch.setReasonCode(validated.reasonCode());
    return refundOne(batch.getOrderId(), batch.getResponsibilityParty(), batch.getReasonCode());
  }
  private static String normalizeReasonCode(String raw) {
    return RefundReasonCode.parse(raw)
        .map(RefundReasonCode::name)
        .orElseThrow(() -> new IllegalArgumentException("unknown reasonCode"));
  }
}`;
const settle = `class SettlementPartialRefundService {
  Object refund(String orderId, int cents,
                String responsibilityParty,
                String reasonCode) {
    assertReplayMatches(orderId, responsibilityParty, reasonCode);
    return doRefund(orderId, cents);
  }
  void assertReplayMatches(String orderId, String responsibilityParty, String reasonCode) {
    Ctx ctx = load(orderId);
    if (responsibilityParty != null && ctx.responsibilityParty() != null
        && !responsibilityParty.trim().equalsIgnoreCase(ctx.responsibilityParty().trim())) {
      throw new IllegalStateException("replay must not rewrite responsibility");
    }
    if (reasonCode != null && ctx.reasonCode() != null
        && !reasonCode.trim().equalsIgnoreCase(ctx.reasonCode().trim())) {
      throw new IllegalStateException("replay must not rewrite reasonCode");
    }
  }
  void afterRefund(Order order, int full, String responsibilityParty) {
    revenueSplitService.adjustSplitAfterPartialRefund(order, full, responsibilityParty);
  }
}`;

const write = (rel, body) => {
  const p = join(BOX, rel);
  mkdirSync(dirname(p), { recursive: true });
  writeFileSync(p, body);
};
const BATCH = `${SVC}/BatchRefundService.java`;
const SETTLE = `${SVC}/SettlementPartialRefundService.java`;
write(BATCH, batch);
write(SETTLE, settle);

const gate = await import(
  pathToFileURL(join(ROOT, 'scripts', 'check-refund-responsibility-reasoncode-propagation.mjs'))
    .href
);
assert.deepEqual(gate.evaluate(BOX), [], '基线应绿');

// B1 落库丢 reasonCode
write(BATCH, batch.replace('    batch.setReasonCode(validated.reasonCode());\n', ''));
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B1')),
  'B1 未判红'
);
write(BATCH, batch);

// B2 重放不比对责任方
write(
  BATCH,
  batch.replace(
    `    if (!java.util.Objects.equals(validated.responsibilityParty(),
            hit.getResponsibilityParty())
        || !java.util.Objects.equals(validated.reasonCode(), hit.getReasonCode())) {`,
    `    if (!java.util.Objects.equals(validated.reasonCode(), hit.getReasonCode())) {`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B2')),
  'B2 未判红'
);
write(BATCH, batch);

// B3 逐单透传丢 reasonCode
write(
  BATCH,
  batch.replace(
    'refundOne(batch.getOrderId(), batch.getResponsibilityParty(), batch.getReasonCode())',
    'refundOne(batch.getOrderId(), batch.getResponsibilityParty(), null)'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B3')),
  'B3 未判红'
);
write(BATCH, batch);

// B4 未知码不抛（静默落库）
write(
  BATCH,
  batch.replace(
    '.orElseThrow(() -> new IllegalArgumentException("unknown reasonCode"))',
    '.orElse(null)'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B4')),
  'B4 未判红'
);
write(BATCH, batch);

// S2 单笔重放不比对 reasonCode
write(
  SETTLE,
  settle.replace(
    `    if (reasonCode != null && ctx.reasonCode() != null
        && !reasonCode.trim().equalsIgnoreCase(ctx.reasonCode().trim())) {
      throw new IllegalStateException("replay must not rewrite reasonCode");
    }
`,
    ''
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('S2')),
  'S2 未判红'
);
write(SETTLE, settle);

// S3 成本归属下游不带责任方
write(
  SETTLE,
  settle.replace(
    'adjustSplitAfterPartialRefund(order, full, responsibilityParty)',
    'adjustSplitAfterPartialRefund(order, full, null)'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('S3')),
  'S3 未判红'
);
write(SETTLE, settle);

// 注释假锚：setReasonCode 只在注释里仍须红
write(
  BATCH,
  batch.replace(
    '    batch.setReasonCode(validated.reasonCode());',
    '    // batch.setReasonCode(validated.reasonCode());'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B1')),
  '注释假锚骗过门禁'
);
write(BATCH, batch);
assert.deepEqual(gate.evaluate(BOX), [], '恢复后应绿');

// B1 setter 传 null：锚点在场但字段未落库（2026-12-30 语义补）
write(
  BATCH,
  batch
    .replace(
      'batch.setResponsibilityParty(validated.responsibilityParty());',
      'batch.setResponsibilityParty(null);'
    )
    .replace('batch.setReasonCode(validated.reasonCode());', 'batch.setReasonCode(null);')
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B1') && e.includes('null')),
  'B1 setter 传 null 未判红'
);
write(BATCH, batch);

// B2 比对未取反：同参进 throw、异参放行
write(
  BATCH,
  batch
    .replace(
      'if (!java.util.Objects.equals(validated.responsibilityParty(),',
      'if (java.util.Objects.equals(validated.responsibilityParty(),'
    )
    .replace(
      '|| !java.util.Objects.equals(validated.reasonCode(), hit.getReasonCode()))',
      '|| java.util.Objects.equals(validated.reasonCode(), hit.getReasonCode()))'
    )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('B2') && e.includes('取反')),
  'B2 比对未取反未判红'
);
write(BATCH, batch);

// S2 比对未取反
write(
  SETTLE,
  settle.replace(
    '&& !responsibilityParty.trim().equalsIgnoreCase(ctx.responsibilityParty().trim())',
    '&& responsibilityParty.trim().equalsIgnoreCase(ctx.responsibilityParty().trim())'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('S2') && e.includes('取反')),
  'S2 比对未取反未判红'
);
write(SETTLE, settle);
assert.deepEqual(gate.evaluate(BOX), [], '语义补例恢复后应绿');

// R0 空根 fail-closed
assert.ok(gate.evaluate(join(BOX, 'no-such-root')).length > 0, '空根未判红');

console.log(
  '[check-refund-responsibility-reasoncode-propagation.test] OK：13 项断言全过（B1-B4/S2/S3/取反与 null 语义/注释假锚/空根）'
);
