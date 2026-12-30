#!/usr/bin/env node
/**
 * check-jiangyi-gather-chain 负向夹具：
 *   1) 真实仓基线必须绿；
 *   2) 沙箱注入 deleteBatchNoNew 调用点必须红；
 *   3) 还原后必须绿且零残留（断言注入文本不存在）；
 *   4) 登记册把 deleteBatchNoNew 标成 implemented 必须红；
 *   5) gather-finish-notify 悬空转发必须红，trade 补回端点后转绿。
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createSandbox, expectGreen, expectRed, runGateWithEnv } from './lib/gate-sandbox.mjs';

const GATE = 'check-jiangyi-gather-chain.mjs';
const GATE_TAG = '[check-jiangyi-gather-chain]';

function assert(cond, msg) {
  if (!cond) {
    console.error(`[test:jiangyi-gather-chain] FAIL: ${msg}`);
    process.exit(1);
  }
  console.log(`[test:jiangyi-gather-chain] PASS: ${msg}`);
}

const sb = createSandbox();
const SAFE_JAVA = 'services/trade-service/src/main/java/com/aicabinet/trade/demo/SafeDemo.java';
const GATEWAY_JAVA =
  'services/jiangyi-gateway/src/main/java/com/aicabinet/jiangyi/api/ProbeNotify.java';

sb.copy('scripts/jiangyi-outbound-registry.json');
sb.write(
  SAFE_JAVA,
  `package demo;
// 注释里提到 deleteBatchNoNew 不应判红
public class SafeDemo {
    public void ok() {
        doSomething("deleteBatchNo"); // 部分名不是禁用词
    }
}
`
);

// 1) 基线（仅注释提及禁用词）必须绿
await expectGreen(GATE, sb.root);
assert(true, '沙箱基线（禁用词只在注释里）为绿');

// 2) 注入调用点必须红
sb.write(
  SAFE_JAVA,
  `package demo;
public class SafeDemo {
    public void bad() {
        client.post("/merchant/selfhelpGatherProduct/deleteBatchNoNew", payload);
    }
}
`
);
await expectRed(GATE, sb.root, 'deleteBatchNoNew');
assert(true, '注入 deleteBatchNoNew 调用点后门禁 exit 1');

// 2b) 2026-12-30 gate-root-env-ban 负向：旧 GATE_ROOT 指空树不得把违规洗绿
const envProbe = await runGateWithEnv(GATE, sb.root, {
  GATE_ROOT: join(sb.root, '__decoy_missing__')
});
if (
  envProbe.status !== 1 ||
  !/deleteBatchNoNew/.test(`${envProbe.stderr || ''}${envProbe.stdout || ''}`)
) {
  throw new Error(
    `旧 GATE_ROOT 不得改扫描根（应仍红并点名 deleteBatchNoNew）：exit=${envProbe.status}`
  );
}
assert(true, '旧 GATE_ROOT 改根无效：仍红并点名 deleteBatchNoNew');

// 3) 还原后必须绿且零残留
sb.write(SAFE_JAVA, 'package demo;\npublic class SafeDemo { public void ok() {} }\n');
await expectGreen(GATE, sb.root);
const residue = readFileSync(join(sb.root, SAFE_JAVA), 'utf8').includes('deleteBatchNoNew');
assert(!residue, '还原后注入文本零残留');

// 4) 登记册标 implemented 必须红
const regPath = join(sb.root, 'scripts/jiangyi-outbound-registry.json');
const origReg = readFileSync(regPath, 'utf8');
const reg = JSON.parse(origReg);
const target = reg.entries.find((e) => e.path.endsWith('/deleteBatchNoNew'));
target.status = 'implemented';
writeFileSync(regPath, JSON.stringify(reg));
await expectRed(GATE, sb.root, 'implemented');
assert(true, '登记册把 deleteBatchNoNew 标 implemented 必须红');
writeFileSync(regPath, origReg);
await expectGreen(GATE, sb.root);

// 5) gather-finish-notify 悬空转发必须红；trade 补回端点后转绿
sb.write(
  GATEWAY_JAVA,
  `package demo;
public class ProbeNotify {
    void notify(String body) { client.post("/internal/v1/jiangyi/gather-finish-notify", body); }
}
`
);
await expectRed(GATE, sb.root, 'gather-finish-notify');
assert(true, 'gather-finish-notify 悬空转发必须红');
sb.write(
  'services/trade-service/src/main/java/com/aicabinet/trade/api/JiangyiProbeController.java',
  `package demo;
@RestController
@RequestMapping("/internal/v1/jiangyi")
public class JiangyiProbeController {
    @PostMapping("/gather-finish-notify")
    public void notifyDone() {}
}
`
);
await expectGreen(GATE, sb.root);

const gateSrc = readFileSync(join(process.cwd(), 'scripts', GATE), 'utf8');
assert(gateSrc.includes(GATE_TAG), '门禁源码存在且带 TAG');

console.log('[test:jiangyi-gather-chain] ALL PASS');
