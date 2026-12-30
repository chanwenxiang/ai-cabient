#!/usr/bin/env node
/**
 * `check-tx-remote-call.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 *
 * 直接调门禁导出的纯函数，不扫真实树（门禁尾部有 main 守卫，import 不会触发 run）。
 * 覆盖 2026-12-11 审阅修掉的两处假绿（MA-589）：
 *   ① Client 字段调用必须认 lowerCamelCase 方法名；
 *   ② 方法体以 if/try 开头时仍要扫到后半段远程调用；
 * 以及基线棘轮 R2（修完不摘豁免也红）与扫描面下限 R3。
 *
 *   node scripts/check-tx-remote-call.test.mjs
 */
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  checkBaseline,
  checkOneFile,
  propagateServiceCallers,
  scanSanity
} from './check-tx-remote-call.mjs';

const TAG = '[check-tx-remote-call.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const dir = mkdtempSync(join(tmpdir(), 'tx-remote-call-'));
function fixture(name, lines) {
  const p = join(dir, name);
  writeFileSync(p, lines.join('\n'));
  return p;
}

try {
  // 1) Client 字段 + 小写方法名 ⇒ 必须命中（旧判据要求首字母大写，恒 0 命中）
  {
    const r = checkOneFile(
      fixture('Lower.java', [
        'class Lower {',
        '  private final IdentityVerifyClient identityVerifyClient;',
        '  @Transactional',
        '  public void verify() {',
        '    identityVerifyClient.verify("张三", "110101");',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 1, `小写方法名应命中 1 处，实际 ${r.offenders.length}`);
    assert(
      r.offenders[0].calls.some((c) => c.call.includes('identityVerifyClient.verify()')),
      `命中项应带字段调用名：${JSON.stringify(r.offenders[0].calls)}`
    );
  }

  // 2) 方法体以 if 开头 ⇒ 仍须扫到后半段（旧判据只扫内层块）
  {
    const r = checkOneFile(
      fixture('Nested.java', [
        'class Nested {',
        '  private final WxPayClient wxPayClient;',
        '  @Transactional',
        '  public void settle(boolean x) {',
        '    if (x) {',
        '      log.info("x");',
        '    }',
        '    wxPayClient.chargeOrder(1L, 100);',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 1, `if 开头方法体应命中 1 处，实际 ${r.offenders.length}`);
  }

  // 3) isXxx 能力探测不是远程调用 ⇒ 不命中
  {
    const r = checkOneFile(
      fixture('Probe.java', [
        'class Probe {',
        '  private final WxPayClient wxPayClient;',
        '  @Transactional',
        '  public boolean ready() {',
        '    return wxPayClient.isConfigured();',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 0, `能力探测不应命中，实际 ${r.offenders.length}`);
  }

  // 3b) 跨方法盲区：事务方法调用「本身直连远程的事务 Service 方法」必须被传递命中；
  //     非事务调用方不受牵连（对齐 SessionOpenService → PayScoreService 形态）
  {
    const files = [
      {
        rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/PayScoreService.java',
        content: [
          'class PayScoreService {',
          '  private final WxPayClient wxPayClient;',
          '  @Transactional',
          '  public void openServiceOrderForShopping(Long id) {',
          '    wxPayClient.chargeOrder(id, 1);',
          '  }',
          '}'
        ].join('\n')
      },
      {
        rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/SessionOpenService.java',
        content: [
          'class SessionOpenService {',
          '  private final PayScoreService payScoreService;',
          '  @Transactional',
          '  public void persistConsumerOpeningSession(Long id) {',
          '    payScoreService.openServiceOrderForShopping(id);',
          '  }',
          '}'
        ].join('\n')
      },
      {
        rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/PlainCaller.java',
        content: [
          'class PlainCaller {',
          '  private final PayScoreService payScoreService;',
          '  public void notTransactional(Long id) {',
          '    payScoreService.openServiceOrderForShopping(id);',
          '  }',
          '}'
        ].join('\n')
      }
    ];
    const extra = propagateServiceCallers(files);
    assert(
      extra.length === 1 &&
        extra[0].key.endsWith('SessionOpenService.java#persistConsumerOpeningSession'),
      `跨方法远程调用应命中 1 处，实际 ${JSON.stringify(extra.map((e) => e.key))}`
    );
    assert(
      extra[0].calls.some((c) => c.call === 'payScoreService.openServiceOrderForShopping()'),
      '命中明细应带跨方法调用名'
    );
  }

  // 4) 非 @Transactional 方法不在判据内
  {
    const r = checkOneFile(
      fixture('Plain.java', [
        'class Plain {',
        '  private final WxPayClient wxPayClient;',
        '  public void notTx() {',
        '    wxPayClient.chargeOrder(1L, 100);',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 0, `非事务方法不应命中，实际 ${r.offenders.length}`);
  }

  // 5) 同一事务方法内两次远程调用 ⇒ 仍是 1 处违规（调用明细 2 条）
  {
    const r = checkOneFile(
      fixture('Twice.java', [
        'class Twice {',
        '  private final WxPayClient wxPayClient;',
        '  private final AdClient adClient;',
        '  @Transactional',
        '  public void run() {',
        '    wxPayClient.chargeOrder(1L, 100);',
        '    adClient.syncNow();',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 1, `应合并为 1 处违规，实际 ${r.offenders.length}`);
    assert(
      r.offenders[0].calls.length === 2,
      `应记录 2 条调用，实际 ${r.offenders[0].calls.length}`
    );
  }

  // 5.1) 带 throws 子句的事务方法同样要扫（旧正则要求 `)` 后直接 `{`，整段漏扫）
  {
    const r = checkOneFile(
      fixture('Throws.java', [
        'class Throws {',
        '  private final WxPayClient wxPayClient;',
        '  @Transactional',
        '  public void run() throws java.io.IOException {',
        '    wxPayClient.chargeOrder(1L, 100);',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 1, `throws 方法应命中 1 处，实际 ${r.offenders.length}`);
  }

  // 5.2) 带参的 getXxx 是真实远程调用；只有零参能力探测才豁免
  {
    const r = checkOneFile(
      fixture('GetterWithArg.java', [
        'class GetterWithArg {',
        '  private final WeChatMiniAppClient weChatMiniAppClient;',
        '  @Transactional',
        '  public String phone(String code) {',
        '    return weChatMiniAppClient.getPhoneNumber(code);',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 1, `getPhoneNumber(code) 应命中，实际 ${r.offenders.length}`);
  }

  // 5.3) RestTemplate 的零参 getter 是本地能力探测 ⇒ 不命中；带参调用 ⇒ 命中
  {
    const r = checkOneFile(
      fixture('RestGetter.java', [
        'class RestGetter {',
        '  private final RestTemplate restTemplate;',
        '  @Transactional',
        '  public void run() {',
        '    restTemplate.getMessageConverters();',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 0, `零参 getter 不应命中，实际 ${r.offenders.length}`);
  }
  {
    const r = checkOneFile(
      fixture('RestCall.java', [
        'class RestCall {',
        '  private final RestTemplate restTemplate;',
        '  @Transactional',
        '  public void run() {',
        '    restTemplate.exchange("http://x", HttpMethod.POST, null, String.class);',
        '  }',
        '}'
      ])
    );
    assert(r.offenders.length === 1, `restTemplate.exchange 应命中，实际 ${r.offenders.length}`);
  }

  // 6) 基线 R1：未豁免的新增命中 ⇒ 红
  {
    const offenders = [
      {
        key: 'a/A.java#m',
        rel: 'a/A.java',
        method: 'm',
        line: 1,
        calls: [{ kind: 'client-field', call: 'c.x()' }]
      }
    ];
    const errors = checkBaseline(offenders, { entries: [] });
    assert(
      errors.length === 1 && errors[0].startsWith('R1'),
      `未豁免命中应判 R1：${errors.join('|')}`
    );
  }

  // 7) 基线 R2：豁免项仍真实命中 ⇒ 绿；修完未摘豁免 ⇒ 红
  {
    const live = [
      {
        key: 'a/A.java#m',
        rel: 'a/A.java',
        method: 'm',
        line: 1,
        calls: [{ kind: 'client-field', call: 'c.x()' }]
      }
    ];
    const green = checkBaseline(live, { entries: [{ key: 'a/A.java#m', reason: '排期 F7' }] });
    assert(green.length === 0, `豁免命中应绿：${green.join('|')}`);
    const stale = checkBaseline([], { entries: [{ key: 'a/A.java#m', reason: '排期 F7' }] });
    assert(stale.length === 1 && stale[0].startsWith('R2'), `失效豁免应判 R2：${stale.join('|')}`);
  }

  // 8) 基线条目缺 key/reason ⇒ 红（防「空豁免」偷偷放行）
  {
    const errors = checkBaseline([], { entries: [{ key: 'a/A.java#m' }] });
    assert(
      errors.some((e) => e.includes('缺 key 或 reason')),
      `缺 reason 应判红：${errors.join('|')}`
    );
  }

  // 9) 扫描面下限 R3：塌陷即红，真实量级则绿
  {
    const collapsed = scanSanity({ files: 10, txMethods: 10, clientFieldCount: 0 });
    assert(collapsed.length === 3, `三项塌陷应报 3 条，实际 ${collapsed.length}`);
    const healthy = scanSanity({ files: 994, txMethods: 1172, clientFieldCount: 20 });
    assert(healthy.length === 0, `正常量级不应红：${healthy.join('|')}`);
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
