#!/usr/bin/env node
/**
 * S8③ 配套夹具：check-tx-boundary-channel-call 的判据必须与负向用例同批。
 *
 * 这里用 sandbox 里的合成 Java 源码验证：
 *  ① 基线齐 ⇒ 绿；② 新增「事务内渠道调用」⇒ R1 红；
 *  ③ 修完方法但没摘基线 ⇒ R2 红；④ 扫描面塌陷 ⇒ R3 红；
 *  ⑤ 裸调用同类 helper（private/包内）展开后命中渠道 ⇒ R1 红，
 *     外部同名/事务外/无同文件定义/重载不匹配/递归/2 跳/afterCommit 延迟 ⇒ 不误报，
 *     冒充 afterCommit 的立即执行/注册器实参急切调渠道 ⇒ 仍红。
 * 同时验证注释/字符串遮蔽、字段类型识别、能力探测豁免这些解析细节。
 */
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync, existsSync as _existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { cleanupSandboxesBestEffort, makeSandbox } from './lib/gate-sandbox.mjs';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const TAG = '[check-tx-boundary-channel-call.test]';
// 每次运行建全新 mkdtemp 沙箱（准备阶段不 rmSync，避免批量护栏）；收尾 best-effort 清理
const SANDBOX = makeSandbox('tx-gate-fixture', join(ROOT, '.tmp'));
const SRC = join(SANDBOX, 'services', 'trade-service', 'src', 'main', 'java');
const BASELINE = join(SANDBOX, 'scripts', 'tx-boundary-channel-call-baseline.json');
const createdDirs = [SANDBOX];
mkdirSync(SRC, { recursive: true });
mkdirSync(join(SANDBOX, 'scripts'), { recursive: true });

function writeJava(name, methods, withChannel = true) {
  const body = methods
    .map(
      (m) => `
    @Transactional
    public void ${m}() {
        ${withChannel ? 'weChatPayClient.createServiceOrder("x");' : 'int unused = 1;'}
    }`
    )
    .join('\n');
  writeFileSync(
    join(SRC, name),
    `package com.aicabinet.trade.service;\npublic class ${name.replace('.java', '')} {\n` +
      `  private final com.x.WeChatPayClient weChatPayClient;\n${body}\n}\n`
  );
}

/** 裸调用夹具用原始类体（writeJava 只能生成直调形态，表达不了 helper 展开）。 */
function writeRaw(name, code) {
  writeFileSync(
    join(SRC, name),
    `package com.aicabinet.trade.service;\npublic class ${name.replace('.java', '')} {\n` +
      `  private final com.x.WeChatPayClient weChatPayClient;\n${code}\n}\n`
  );
}

const KEYS = Array.from(
  { length: 6 },
  (_, i) => `services/trade-service/src/main/java/Fixture${i}.java#run`
);
KEYS.forEach((_, i) => writeJava(`Fixture${i}.java`, ['run']));
// 上一轮 R1 注入可能留下带违规的 Intruder.java；先覆盖成干净版本，避免夹具依赖运行顺序。
writeJava('Intruder.java', ['quiet'], false);
// 裸调用夹具同理：旧版靠上一轮残留文件做「先清理」，现每次运行都是全新
// mkdtemp 沙箱，无需也不允许准备阶段 rmSync（safe-delete 批量护栏）。

// 100+ 个 @Transactional 方法：每个类补 20 个无渠道调用的空方法，满足扫描面下限。
writeJava(
  'FixtureLarge.java',
  Array.from({ length: 100 }, (_, i) => `quiet${i}`),
  false
);

function writeBaseline(keys) {
  writeFileSync(
    BASELINE,
    JSON.stringify({
      entries: keys.map((key) => ({ key, reason: 'fixture' }))
    })
  );
}

// 2026-12-30 gate-root-env-ban：沙箱根走 evaluate(root)/checkBaseline(offenders, root)
// 参数注入，不再用环境变量改门禁扫描根。
const gate = await import(
  pathToFileURL(join(ROOT, 'scripts', 'check-tx-boundary-channel-call.mjs')).href
);

// ── 解析层 ──
const masked = gate.maskComments('// a()\nString s = "b()";\nvoid c() { real(); }');
assert.ok(masked.split('\n')[0].trim() === '', '行注释未遮蔽');
assert.ok(!masked.includes('b()'), '字符串未遮蔽');
assert.ok(masked.includes('real()'), '真实代码被遮蔽');
assert.ok(
  gate.clientFieldNames('private final com.x.WeChatPayClient wx;').includes('wx'),
  '全限定字段名未识别'
);
assert.equal(
  gate.channelCalls('wx.isConfigured(); wx.fetch();', ['wx']).length,
  1,
  '能力探测未豁免'
);
// M-12：带参 get/resolve/uses 不是零参能力探测，必须计入（旧前缀过滤漏报）
assert.equal(
  gate.channelCalls('wx.getOrder(id); wx.resolveChannel(x); wx.usesGateway(y);', ['wx']).length,
  3,
  '带参 get/resolve/uses 被漏报'
);
assert.equal(
  gate.channelCalls('wx.isConfigured(); wx.hasSession(); wx.usesMock();', ['wx']).length,
  0,
  '零参能力探测被误报'
);
assert.deepEqual(gate.selfCalls('self.a(); this.b();'), ['a', 'b'], 'self 调用解析错误');
assert.deepEqual(
  gate.selfCalls(
    'submitIfPossible(ins); external.submitIfPossible(ins);',
    new Set(['submitIfPossible'])
  ),
  ['submitIfPossible'],
  '裸调用未识别或外部同名方法被误展开'
);
assert.ok(gate.methodBody('void a(){ if(x){} }', 7).includes('if(x)'), '大括号配对错误');

// ── R1：基线齐 ⇒ 绿 ──
writeBaseline(KEYS);
let r = gate.evaluate(SANDBOX);
assert.equal(r.txMethods > 100, true, `事务方法数不足：${r.txMethods}`);
assert.equal(r.channelMethods, 6, `命中数异常：${r.channelMethods}`);
assert.deepEqual(gate.checkBaseline(r.offenders, SANDBOX), [], '基线齐时不应报错');

// ── R1：新增事务内渠道调用（无基线） ⇒ 红 ──
writeJava('Intruder.java', ['run']);
r = gate.evaluate(SANDBOX);
const r1 = gate.checkBaseline(r.offenders, SANDBOX);
assert.ok(
  r1.some((e) => e.includes('Intruder.java#run') && e.includes('R1')),
  `新增违规未判红：${r1.join(' | ')}`
);

// ── R2：已修方法但基线没摘 ⇒ 红 ──
writeBaseline([...KEYS, 'services/trade-service/src/main/java/Gone.java#run']);
r = gate.evaluate(SANDBOX);
const r2 = gate.checkBaseline(r.offenders, SANDBOX);
assert.ok(
  r2.some((e) => e.includes('Gone.java#run') && e.includes('不再命中')),
  `陈旧基线未判红：${r2.join(' | ')}`
);

// ── R3：扫描面塌陷 ⇒ 红 ──
const r3 = gate.scanSanity(10, 1);
assert.equal(r3.length, 2, '扫描面塌陷未判红');

// ── 裸调用展开：负向（事务内裸调 private/包内 helper，helper 直调渠道 ⇒ 红）──
// 形态对齐 ProviderProfitSharingService.planForOrder → submitIfPossible(ins)
// → channelClient.submitProfitSharing(ins)：旧版 selfCalls 只认 self./this.，整条漏检。
writeRaw(
  'BareIntruder.java',
  `
    @Transactional
    public void planForOrder() {
        submitIfPossible(null);
    }
    private void submitIfPossible(Object ins) {
        weChatPayClient.submitProfitSharing(ins);
    }`
);
writeRaw(
  'BarePackage.java',
  `
    @Transactional
    public void plan() {
        submitPackage();
    }
    void submitPackage() {
        weChatPayClient.submitProfitSharing(null);
    }`
);
// ── 裸调用展开：正向（不该误报的形态）──
writeRaw(
  'BareQuiet.java',
  `
    @Transactional
    public void plan() {
        helper();
        external.submitIfPossible(null);
    }
    private void helper() {
        int unused = 1;
    }
    private void submitIfPossible(Object ins) {
        weChatPayClient.submitProfitSharing(ins);
    }`
);
writeRaw(
  'NonTxBare.java',
  `
    public void plan() {
        submitIfPossible(null);
    }
    private void submitIfPossible(Object ins) {
        weChatPayClient.submitProfitSharing(ins);
    }`
);
writeRaw(
  'ExternalBare.java',
  `
    @Transactional
    public void plan() {
        submitIfPossible(null);
    }`
);
writeRaw(
  'OverloadQuiet.java',
  `
    @Transactional
    public void plan() {
        submit(1);
    }
    private void submit(int a) {
        int unused = a;
    }
    private void submit(int a, int b) {
        weChatPayClient.submitProfitSharing(null);
    }`
);
writeRaw(
  'OverloadHit.java',
  `
    @Transactional
    public void plan() {
        submit(1, 2);
    }
    private void submit(int a) {
        int unused = a;
    }
    private void submit(int a, int b) {
        weChatPayClient.submitProfitSharing(null);
    }`
);
writeRaw(
  'RecursiveQuiet.java',
  `
    @Transactional
    public void plan() {
        plan();
        helper();
    }
    private void helper() {
        helper();
    }`
);
writeRaw(
  'TwoHop.java',
  `
    @Transactional
    public void plan() {
        first();
    }
    private void first() {
        second();
    }
    private void second() {
        weChatPayClient.submitProfitSharing(null);
    }`
);
// afterCommit 延迟收口（并行修复后的 Provider 形态）：提交后才调渠道，不误报。
writeRaw(
  'AfterCommitQuiet.java',
  `
    @Transactional
    public void plan() {
        scheduleAfterCommit(() -> submitIfPossible(null));
    }
    private void scheduleAfterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(null);
    }
    private void submitIfPossible(Object ins) {
        weChatPayClient.submitProfitSharing(ins);
    }`
);
writeRaw(
  'AnonAfterCommitQuiet.java',
  `
    @Transactional
    public void plan() {
        TransactionSynchronizationManager.registerSynchronization(new Object() {
            public void afterCommit() {
                submitIfPossible(null);
            }
        });
    }
    private void submitIfPossible(Object ins) {
        weChatPayClient.submitProfitSharing(ins);
    }`
);
// 冒充 afterCommit：同名方法体里没有同步注册、立即执行，仍须判红。
writeRaw(
  'FakeAfterCommit.java',
  `
    @Transactional
    public void plan() {
        scheduleAfterCommit(() -> submitIfPossible(null));
    }
    private void scheduleAfterCommit(Runnable action) {
        action.run();
    }
    private void submitIfPossible(Object ins) {
        weChatPayClient.submitProfitSharing(ins);
    }`
);
// 注册器实参里急切求值的渠道调用在事务内执行，仍须判红。
writeRaw(
  'EagerArgHit.java',
  `
    @Transactional
    public void plan() {
        scheduleAfterCommit(weChatPayClient.submitProfitSharing(null), () -> helper());
    }
    private void scheduleAfterCommit(Object eager, Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(null);
    }
    private void helper() {
        int unused = 1;
    }`
);

r = gate.evaluate(SANDBOX);
const offenderByKey = new Map(r.offenders.map((o) => [o.key, o]));
const bareKey = 'services/trade-service/src/main/java/BareIntruder.java#planForOrder';
assert.ok(
  offenderByKey.has(bareKey),
  `裸调用事务内渠道未被抓：${[...offenderByKey.keys()].join(' | ')}`
);
assert.ok(
  offenderByKey.get(bareKey).hops.includes('submitIfPossible') &&
    offenderByKey.get(bareKey).calls.some((c) => c.includes('submitProfitSharing')),
  `裸调用命中未标注 hop/渠道方法：${JSON.stringify(offenderByKey.get(bareKey))}`
);
assert.ok(
  offenderByKey.has('services/trade-service/src/main/java/BarePackage.java#plan'),
  '包内 helper 裸调用未被抓'
);
assert.ok(
  gate
    .checkBaseline(r.offenders, SANDBOX)
    .some((e) => e.includes('BareIntruder.java#planForOrder') && e.includes('R1')),
  '裸调用命中未走 R1 判红（无基线豁免时）'
);
for (const quiet of [
  'BareQuiet.java#plan', // 裸调无渠道 helper + 外部同名方法
  'NonTxBare.java#plan', // 事务外裸调有渠道 helper
  'ExternalBare.java#plan', // 同文件无定义（继承/静态导入）不展开
  'OverloadQuiet.java#plan', // 调的是无渠道重载
  'RecursiveQuiet.java#plan', // 自递归/互递归且无渠道，深度限制下不误报不死循环
  'TwoHop.java#plan', // 2 跳链超出 1 跳展开上限（已知盲区，锁住深度语义）
  'AfterCommitQuiet.java#plan', // scheduleAfterCommit lambda 提交后执行
  'AnonAfterCommitQuiet.java#plan' // 匿名同步 afterCommit 提交后执行
]) {
  assert.ok(
    !offenderByKey.has(`services/trade-service/src/main/java/${quiet}`),
    `正向夹具被误报：${quiet}`
  );
}
assert.ok(
  offenderByKey.has('services/trade-service/src/main/java/OverloadHit.java#plan'),
  '调有渠道重载（参数个数匹配）未被抓'
);
assert.ok(
  offenderByKey.has('services/trade-service/src/main/java/FakeAfterCommit.java#plan'),
  '冒充 afterCommit 的立即执行未被抓'
);
assert.ok(
  offenderByKey.has('services/trade-service/src/main/java/EagerArgHit.java#plan'),
  '注册器实参里急切调渠道未被抓'
);

console.log(
  '[check-tx-boundary-channel-call.test] OK：29 项断言全过（含 R1/R2/R3 与裸调用展开负向）'
);
cleanupSandboxesBestEffort(createdDirs, TAG);
