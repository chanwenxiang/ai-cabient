#!/usr/bin/env node
/** 配套夹具：资金守卫可选注入 fail-closed 门禁 R1/R2/R3 负向验证。 */
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const BOX = join(ROOT, '.tmp', 'money-guard-optional-fixture');
const SVC = 'services/trade-service/src/main/java/com/aicabinet/trade/service';

const lineWithdraw = `class LineWithdrawService {
  private PlatformFundService platformFundService;
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setPlatformFundService(PlatformFundService platformFundService) {
    this.platformFundService = platformFundService;
  }
  Object executePayout(long requestId) {
    if (platformFundService == null) {
      audit("BLOCKED");
      return dto(requestId);
    }
    return platformFundService.gateLinePayout("WECHAT", 100L, requestId);
  }
}`;
const csMoney = `class CsRefundService {
  private CsMoneyGuardService csMoneyGuardService;
  @Autowired(required = false)
  public void setCsMoneyGuardService(CsMoneyGuardService csMoneyGuardService) {
    this.csMoneyGuardService = csMoneyGuardService;
  }
  void refund(long operatorId) {
    if (csMoneyGuardService == null) {
      throw new IllegalStateException("guard missing");
    }
    csMoneyGuardService.requireCsMoneyAllowed(operatorId);
  }
}`;

const write = (rel, body) => {
  const p = join(BOX, rel);
  mkdirSync(dirname(p), { recursive: true });
  writeFileSync(p, body);
};
const LINE = `${SVC}/LineWithdrawService.java`;
const CS = `${SVC}/CsRefundService.java`;
write(LINE, lineWithdraw);
write(CS, csMoney);

const gate = await import(
  pathToFileURL(join(ROOT, 'scripts', 'check-money-guard-optional-injection-fail-closed.mjs')).href
);
assert.deepEqual(gate.evaluate(BOX), [], '基线应绿');

// R2 skip 形态：if (field != null) { field.gate() } 无 else
write(
  LINE,
  lineWithdraw.replace(
    `    if (platformFundService == null) {
      audit("BLOCKED");
      return dto(requestId);
    }
    return platformFundService.gateLinePayout("WECHAT", 100L, requestId);`,
    `    if (platformFundService != null) {
      return platformFundService.gateLinePayout("WECHAT", 100L, requestId);
    }
    return dto(requestId);`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 skip 形态未判红'
);
write(LINE, lineWithdraw);

// R2 短路跳过
write(
  CS,
  csMoney.replace(
    `    if (csMoneyGuardService == null) {
      throw new IllegalStateException("guard missing");
    }
    csMoneyGuardService.requireCsMoneyAllowed(operatorId);`,
    `    boolean ok = csMoneyGuardService != null && csMoneyGuardService.check(operatorId);`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 短路跳过未判红'
);
write(CS, csMoney);

// R2 三元 fail-open
write(
  CS,
  csMoney.replace(
    `    if (csMoneyGuardService == null) {
      throw new IllegalStateException("guard missing");
    }
    csMoneyGuardService.requireCsMoneyAllowed(operatorId);`,
    `    boolean ok = csMoneyGuardService == null ? true : csMoneyGuardService.check(operatorId);`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 三元 fail-open 未判红'
);
write(CS, csMoney);

// R3 死守卫：声明后从不调用
write(CS, csMoney.replace('csMoneyGuardService.requireCsMoneyAllowed(operatorId);', ''));
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R3')),
  'R3 死守卫未判红'
);
write(CS, csMoney);

// 注释/字符串里的假锚不算数：== null 拦截只写在注释里仍须红
write(
  LINE,
  lineWithdraw.replace(
    `    if (platformFundService == null) {
      audit("BLOCKED");
      return dto(requestId);
    }
    return platformFundService.gateLinePayout("WECHAT", 100L, requestId);`,
    `    // if (platformFundService == null) return dto(requestId);
    String fake = "platformFundService == null";
    if (platformFundService != null) {
      return platformFundService.gateLinePayout("WECHAT", 100L, requestId);
    }
    return dto(requestId);`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  '注释假锚骗过门禁'
);
write(LINE, lineWithdraw);

// R1 锚点下限：只剩一处声明（另一文件改成构造器必注入）须红——判据失效不假绿
write(CS, 'class CsRefundService { private final CsMoneyGuardService g; }');
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R1')),
  'R1 锚点下限未判红'
);
write(CS, csMoney);
assert.deepEqual(gate.evaluate(BOX), [], '恢复后应绿');

// 合法清理形态：== null 已拦截后，!= null 包裹 release/markExecuted 不判红
write(
  CS,
  csMoney.replace(
    '    csMoneyGuardService.requireCsMoneyAllowed(operatorId);',
    `    csMoneyGuardService.requireCsMoneyAllowed(operatorId);
    if (csMoneyGuardService != null) {
      csMoneyGuardService.release(permit);
    }`
  )
);
assert.deepEqual(gate.evaluate(BOX), [], '清理类 != null 包裹误红');
write(CS, csMoney);

// R2 或短路 fail-open：guard == null || guard.check()（2026-12-30 语义补）
write(
  CS,
  csMoney.replace(
    `    if (csMoneyGuardService == null) {
      throw new IllegalStateException("guard missing");
    }
    csMoneyGuardService.requireCsMoneyAllowed(operatorId);`,
    `    boolean ok = csMoneyGuardService == null || csMoneyGuardService.check(operatorId);`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 或短路 fail-open 未判红'
);
write(CS, csMoney);

// R2 缺失 return true 放行
write(
  CS,
  csMoney.replace(
    `  void refund(long operatorId) {
    if (csMoneyGuardService == null) {
      throw new IllegalStateException("guard missing");
    }
    csMoneyGuardService.requireCsMoneyAllowed(operatorId);
  }`,
    `  boolean refund(long operatorId) {
    if (csMoneyGuardService == null) return true;
    return csMoneyGuardService.check(operatorId);
  }`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 缺失 return true 未判红'
);
write(CS, csMoney);

// R2 else return true 不是拦截
write(
  CS,
  csMoney.replace(
    `  void refund(long operatorId) {
    if (csMoneyGuardService == null) {
      throw new IllegalStateException("guard missing");
    }
    csMoneyGuardService.requireCsMoneyAllowed(operatorId);
  }`,
    `  boolean refund(long operatorId) {
    if (csMoneyGuardService != null) {
      return csMoneyGuardService.check(operatorId);
    } else {
      return true;
    }
  }`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 else return true 未判红'
);
write(CS, csMoney);
assert.deepEqual(gate.evaluate(BOX), [], '语义补例恢复后应绿');

// 空扫描面 fail-closed
assert.ok(gate.evaluate(join(BOX, 'no-such-root')).length > 0, '空扫描面未判红');

console.log(
  '[check-money-guard-optional-injection-fail-closed.test] OK：13 项断言全过（R1/R2 六形态/R3/注释假锚/空面）'
);
