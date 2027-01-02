import assert from 'node:assert/strict';
import {
  evaluateOrderExtraRefundGuard,
  loadOrderCorrectionSources
} from './check-order-extra-refund-guard.mjs';
import { extractMethod } from './check-payout-inflight-guard.mjs';

const cases = [];
function test(name, fn) {
  cases.push({ name, fn });
}

const base = loadOrderCorrectionSources();
const clone = () => ({ ...base });

function replaceInMethod(src, methodName, from, to) {
  const m = extractMethod(src, methodName);
  assert.ok(m, `fixture method ${methodName} must exist`);
  const braceStart = src.indexOf('{', m.index);
  const body = src.slice(braceStart, braceStart + m.rawBody.length);
  assert.ok(body.includes(from), `fixture ${methodName} must contain ${from}`);
  return (
    src.slice(0, braceStart) + body.replace(from, to) + src.slice(braceStart + m.rawBody.length)
  );
}

test('真实仓库 ④ 源码基线通过（0 违规）', () => {
  assert.deepEqual(evaluateOrderExtraRefundGuard(base), []);
});

test('注入：上限再扣 sumSucceededExtraRefund 双扣项判红', () => {
  const bad = clone();
  bad.serviceSrc = bad.serviceSrc.replace(
    'remainingToRefund > netBefore',
    'remainingToRefund > netBefore - correctionMapper.sumSucceededExtraRefund(normalizedOrderId)'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('sumSucceededExtraRefund')),
    JSON.stringify(problems)
  );
});

test('注入：去掉剩余校验 remainingToRefund（拆腿重试卡死）判红', () => {
  const bad = clone();
  // 全局改名将判据关键字移除（等效于恢复「原额直接与净额比较」的旧卡死写法）
  bad.serviceSrc = bad.serviceSrc.split('remainingToRefund').join('amountCents');
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('remainingToRefund')),
    JSON.stringify(problems)
  );
});

test('注入：成功判定恢复订单级 delta 误判（移除本键流水判定）判红', () => {
  const bad = clone();
  // 把 extraRefund 方法体内所有本键流水合计调用替换掉（等效恢复订单级 delta 误判写法）
  const m = extractMethod(bad.serviceSrc, 'extraRefund');
  assert.ok(m, 'fixture extraRefund must exist');
  const braceStart = bad.serviceSrc.indexOf('{', m.index);
  const body = bad.serviceSrc.slice(braceStart, braceStart + m.rawBody.length);
  bad.serviceSrc =
    bad.serviceSrc.slice(0, braceStart) +
    body.split('completedRefundCentsForIntent(refundIdemKey)').join('0L /* delta-based */') +
    bad.serviceSrc.slice(braceStart + m.rawBody.length);
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('completedRefundCentsForIntent')),
    JSON.stringify(problems)
  );
});

test('注入：extraRefund 去掉超管角色硬校验判红', () => {
  const bad = clone();
  bad.serviceSrc = replaceInMethod(
    bad.serviceSrc,
    'extraRefund',
    'permissionService.requireSuperAdmin(operatorId);',
    '// permissionService.requireSuperAdmin(operatorId);'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('requireSuperAdmin')),
    JSON.stringify(problems)
  );
});

test('注入：closeOrder 已 CANCELLED 改回对账放行（同号重试标成功）判红', () => {
  const bad = clone();
  bad.serviceSrc = replaceInMethod(
    bad.serviceSrc,
    'closeOrder',
    'if ("CANCELLED".equals(freshStatus)) {',
    'if (false) {'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('一律 409 明示') || p.includes('不得标 SUCCEEDED')),
    JSON.stringify(problems)
  );
});

test('注入：closeOrder 去掉附带拉黑未执行拦截判红', () => {
  const bad = clone();
  // 全局改名移除判据关键字（等效删除「拉黑未执行 ⇒ 不记成功」分支）
  bad.serviceSrc = bad.serviceSrc.split('blacklistExecuted').join('blacklistRequested');
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('附带拉黑未执行')),
    JSON.stringify(problems)
  );
});

test('注入：addBlacklist 恢复直接覆盖到期日（缩短既有封禁）判红', () => {
  const bad = clone();
  // 等效恢复旧写法：删除取 max 比较块（关键字全部改名移除）
  bad.riskControlSrc = bad.riskControlSrc
    .split('effectiveExpiresAt')
    .join('expiresAtRaw')
    .split('existing.getExpiresAt()')
    .join('prevExpiresAt');
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('取 max') || p.includes('existing.getExpiresAt()')),
    JSON.stringify(problems)
  );
});

test('注入：去掉在途未决阻断 countUnresolvedRefunds 判红', () => {
  const bad = clone();
  bad.serviceSrc = replaceInMethod(
    bad.serviceSrc,
    'extraRefund',
    'long unresolvedCount = countUnresolvedRefunds(normalizedOrderId);',
    'long unresolvedCount = 0L;'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('countUnresolvedRefunds')),
    JSON.stringify(problems)
  );
});

test('注入：渠道退款改回随机幂等键或随机 requestNo 判红', () => {
  const bad = clone();
  bad.serviceSrc = replaceInMethod(
    bad.serviceSrc,
    'extraRefund',
    'String refundIdemKey = extraRefundIdemKey(normalizedOrderId, requestNo);',
    'String refundIdemKey = "CORR:" + UUID.randomUUID();'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('禁止用 UUID 随机')),
    JSON.stringify(problems)
  );

  const bad2 = clone();
  bad2.serviceSrc = replaceInMethod(
    bad2.serviceSrc,
    'extraRefund',
    'refundIdemKey + ":RM" + remainingToRefund);',
    'refundIdemKey + ":RM" + UUID.randomUUID());'
  );
  const problems2 = evaluateOrderExtraRefundGuard(bad2);
  assert.ok(
    problems2.some((p) => p.includes('UUID 随机') || p.includes('refundIdemKey')),
    JSON.stringify(problems2)
  );
});

test('注入：催缴不看 notified() 导致冷却跳过假成功判红', () => {
  const bad = clone();
  bad.serviceSrc = replaceInMethod(
    bad.serviceSrc,
    'remindUnpaid',
    'if (result == null || !result.notified()) {',
    'if (false) {'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('.notified()')),
    JSON.stringify(problems)
  );
});

test('注入：关单绕过 UnpaidOrderService.cancel 直接 setStatus 判红', () => {
  const bad = clone();
  bad.serviceSrc = replaceInMethod(
    bad.serviceSrc,
    'closeOrder',
    'unpaidOrderService.cancel(operatorId, normalizedOrderId,',
    'order.setStatus("CANCELLED"); unpaidOrderService.cancel(operatorId, normalizedOrderId,'
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('禁止绕过')),
    JSON.stringify(problems)
  );
});

test('注入：额外退款权限码误授非 admin 角色判红', () => {
  const bad = clone();
  bad.migrationSql = bad.migrationSql.replace(
    "WHERE r.role_key = 'admin'",
    "WHERE r.role_key IN ('admin', 'finance_ops')"
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes("role_key = 'admin'")),
    JSON.stringify(problems)
  );
});

test('fail-closed：extraRefund 方法改名判红（防删实现留空壳）', () => {
  const bad = clone();
  bad.serviceSrc = bad.serviceSrc.replace(
    'public MerchantOrderCorrectionDto extraRefund(',
    'public MerchantOrderCorrectionDto extraRefundRenamed('
  );
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('找不到方法 extraRefund')),
    JSON.stringify(problems)
  );
});

test('注入：前端路由删掉 order-corrections 或页面写裸 <el-table> 判红', () => {
  const bad = clone();
  bad.adminRouterSrc = bad.adminRouterSrc.replace(
    "path: 'order-corrections'",
    "path: 'order-corrections-gone'"
  );
  let problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('order-corrections 路由')),
    JSON.stringify(problems)
  );

  const bad2 = clone();
  bad2.adminViewSrc = bad2.adminViewSrc.replace('<CrudTable', '<el-table');
  problems = evaluateOrderExtraRefundGuard(bad2);
  assert.ok(
    problems.some((p) => p.includes('CrudTable')),
    JSON.stringify(problems)
  );
});

test('注入：去掉异常订单处理入口跳 /exceptions 判红', () => {
  const bad = clone();
  bad.adminViewSrc = bad.adminViewSrc.replace("path: '/exceptions'", "path: '/nowhere'");
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('/exceptions')),
    JSON.stringify(problems)
  );
});

test('注入：复审⑦ V685 给额外退款码追加授权其他角色判红', () => {
  const bad = clone();
  bad.migrationSql =
    bad.migrationSql +
    [
      '',
      'INSERT INTO ops_role_permission (role_id, permission_id)',
      "SELECT (SELECT role_id FROM ops_role WHERE role_key='merchant_staff' LIMIT 1),",
      "       (SELECT permission_id FROM ops_permission WHERE perm_code='ops:order-correction:refund' LIMIT 1);",
      ''
    ].join('\n');
  const problems = evaluateOrderExtraRefundGuard(bad);
  assert.ok(
    problems.some((x) => x.includes("role_key = 'admin'")),
    JSON.stringify(problems)
  );
});

let passed = 0;
for (const { name, fn } of cases) {
  fn();
  passed++;
  console.log(`  ok ${passed} - ${name}`);
}
console.log(`[check-order-extra-refund-guard.test] ${passed}/${cases.length} 通过`);
