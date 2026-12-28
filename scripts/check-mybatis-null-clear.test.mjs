#!/usr/bin/env node
/**
 * `check-mybatis-null-clear.mjs` 的首条负向夹具（S8③ 判据↔夹具同批）：
 * 对纯判据 violationsInLines 做内存 A/B 注入，不触碰真实源码树。
 *
 *   node scripts/check-mybatis-null-clear.test.mjs
 */
import { ALLOWLIST, violationsInLines } from './check-mybatis-null-clear.mjs';

const TAG = '[check-mybatis-null-clear.test]';
let checks = 0;
const assert = (cond, msg) => {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${msg}`);
};

const REL = 'services/trade-service/src/main/java/com/aicabinet/trade/payment/X.java';
const badLines = [
  'public void finalizeFailed(String msg) {',
  '    fresh.setFailureReason(null);',
  '    mapper.save(fresh);',
  '}'
];
const bad = violationsInLines(REL, badLines, new Map());
assert(bad.length === 1 && bad[0].includes('set(null) →'), 'set(null)+save 必须红');

// 显式清列缓解（lambdaUpdate().set(col,null) 在持久化后窗口内）必须绿
const mitigated = violationsInLines(
  REL,
  [
    ...badLines.slice(0, 3),
    '    lambdaUpdate().eq(X::getId, id).set(X::getFailureReason, null).update();',
    '}'
  ],
  new Map()
);
assert(mitigated.length === 0, 'wrapper 显式 set(col,null) 清列须绿');

// 已登记豁免的文件（WeChatProfitSharingService 的跨方法误报）不得红
const exemptRel =
  'services/trade-service/src/main/java/com/aicabinet/trade/payment/WeChatProfitSharingService.java';
assert(ALLOWLIST.has(exemptRel), '跨方法误报豁免须登记且带理由');
assert(violationsInLines(exemptRel, badLines, ALLOWLIST).length === 0, 'ALLOWLIST 内文件须绿');
assert(
  violationsInLines(exemptRel, badLines, new Map()).length === 1,
  '撤掉豁免后同一代码须红（证明豁免不是放宽判据）'
);

console.log(`${TAG} OK：${checks} 项断言全过`);
