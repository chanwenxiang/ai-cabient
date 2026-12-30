#!/usr/bin/env node
/**
 * `check-gate-test-coupling.mjs` 的负向用例（S8④ 自证）。
 *
 *   node scripts/check-gate-test-coupling.test.mjs
 */
import {
  evaluateCoupling,
  isSelfTestGateSource,
  isSubstantiveFixtureDiff
} from './check-gate-test-coupling.mjs';

const TAG = '[check-gate-test-coupling.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const REG = {
  fixtureMap: { 'check-ledger-evidence.mjs': 'scripts/devops/verify-ledger-evidence-gate.mjs' }
};

// 1) 改门禁 + 同批改 sibling test ⇒ 绿
{
  const p = evaluateCoupling(['scripts/check-foo.mjs', 'scripts/check-foo.test.mjs'], REG);
  assert(p.length === 0, `同批带 test 应绿：${p.join('|')}`);
}

// 2) 改门禁 + 同批改 fixtureMap 指向的验证脚本 ⇒ 绿
{
  const p = evaluateCoupling(
    ['scripts/check-ledger-evidence.mjs', 'scripts/devops/verify-ledger-evidence-gate.mjs'],
    REG
  );
  assert(p.length === 0, `fixtureMap 同批应绿：${p.join('|')}`);
}

// 3) 改门禁 + 没有任何夹具改动 ⇒ 红（S8③ 本体）
{
  const p = evaluateCoupling(['scripts/check-foo.mjs', 'services/x/Y.java'], REG);
  assert(p.length === 1, `判据改动无夹具须红，实际 ${p.length}`);
  assert(p[0].includes('S8③'), `红因要点名 S8③：${p[0]}`);
}

// 4) exempt 豁免不免除本条（没有夹具的门禁改判据=先补夹具）
{
  const p = evaluateCoupling(['scripts/check-compose-restart.mjs'], { fixtureMap: {} });
  assert(p.length === 1, `豁免不免除判据对账：${p.join('|')}`);
}

// 5) 只改 .test.mjs 自身 ⇒ 不算门禁判据改动，绿
{
  const p = evaluateCoupling(['scripts/check-foo.test.mjs'], REG);
  assert(p.length === 0, `仅改 test 应绿：${p.join('|')}`);
}

// 6) 非 scripts/ 的同名文件不误报（clients/ 下无门禁语义）
{
  const p = evaluateCoupling(['clients/admin/test/check-foo.mjs'], REG);
  assert(p.length === 0, `非 scripts 路径应忽略：${p.join('|')}`);
}

// 7) 子目录门禁（scripts/devops/check-x.mjs 形态预留）同样受管
{
  const p = evaluateCoupling(['scripts/devops/check-sub.mjs'], REG);
  assert(
    p.length === 1 && p[0].startsWith('scripts/devops/check-sub.mjs'),
    `子目录门禁应受管：${p.join('|')}`
  );
}

// 8) Windows 反斜杠路径归一后同样命中
{
  const p = evaluateCoupling(['scripts\\check-foo.mjs'], REG);
  assert(p.length === 1, `反斜杠应归一：${p.join('|')}`);
}

// 9) selfTest 形态门禁（夹具与判据同文件共存）：改判据=连夹具一起改，不算违规
{
  const p = evaluateCoupling(['scripts/check-image-tags.mjs'], REG, {
    selfTestGate: (base) => base === 'check-image-tags.mjs'
  });
  assert(p.length === 0, `selfTest 形态应豁免 diff 对账：${p.join('|')}`);
}

// 10) 登记在册的存量欠账（couplingDebt）放行本批改动
{
  const p = evaluateCoupling(['scripts/check-compose-restart.mjs'], REG, {
    debt: { 'check-compose-restart.mjs': 'b8b76dd3 欠第一条 .test.mjs' }
  });
  assert(p.length === 0, `debt 记账应放行：${p.join('|')}`);
}

// 11) debt 卫生：欠账门禁一旦补了 sibling test，条目必须销掉（全局校验，不看改动集）
{
  const p = evaluateCoupling([], REG, {
    debt: { 'check-foo.mjs': '欠账中' },
    testExists: (n) => n === 'check-foo.test.mjs'
  });
  assert(p.length === 1 && p[0].includes('销'), `debt 补夹具后须红催销账：${p.join('|')}`);
}

// 12) 自检开关两种拼法都识别（`--selftest` 形态不得被误判「无夹具」）
{
  const withHyphen =
    'function selfTest() {}\nif (process.argv.includes("--self-test")) return selfTest();';
  const noHyphen =
    'function selfTest() {}\nif (process.argv.includes("--selftest")) return selfTest();';
  assert(isSelfTestGateSource(withHyphen), '`--self-test` 拼法应识别');
  assert(isSelfTestGateSource(noHyphen), '`--selftest` 拼法应识别（VERIFY-EXT2 实测漏判形态）');
}

// 13) 只有函数没有开关 / 只在注释里出现 ⇒ 不算自检夹具（否则「改判据」可凭空豁免）
{
  assert(
    !isSelfTestGateSource('function selfTest() {}'),
    '只有 selfTest() 无自检开关不算夹具（否则豁免可凭空成立）'
  );
  assert(
    !isSelfTestGateSource('// 跑 --self-test 时执行\nfunction other() {}'),
    '注释里的自检开关不算（剥注释后须仍有开关）'
  );
}

// 14) 已删门禁（gateExists=false）+ 无夹具改动 ⇒ 绿（删除≠改判据，支付宝壳删除实测形态）
{
  const seen = [];
  const p = evaluateCoupling(['scripts/check-alipay-shell-gate.mjs'], REG, {
    gateExists: (gatePath, base) => {
      seen.push([gatePath, base]);
      return false;
    }
  });
  assert(p.length === 0, `已删门禁无夹具应绿：${p.join('|')}`);
  assert(
    seen.length === 1 &&
      seen[0][0] === 'scripts/check-alipay-shell-gate.mjs' &&
      seen[0][1] === 'check-alipay-shell-gate.mjs',
    `gateExists 应收到完整 gatePath 与 base：${JSON.stringify(seen)}`
  );
  const sub = evaluateCoupling(['scripts/devops/check-sub.mjs'], REG, {
    gateExists: (gatePath) => gatePath !== 'scripts/devops/check-sub.mjs'
  });
  assert(sub.length === 0, `子目录已删门禁应按完整路径豁免：${sub.join('|')}`);
}

// 15) 存续门禁（gateExists=true）+ 无夹具改动 ⇒ 仍红 S8③（删除豁免不放宽存续门禁）
{
  const p = evaluateCoupling(['scripts/check-foo.mjs'], REG, { gateExists: () => true });
  assert(p.length === 1 && p[0].includes('S8③'), `存续门禁无夹具仍须红 S8③：${p.join('|')}`);
}

// 16) 已删门禁 + sibling test 同批删除 ⇒ 绿
{
  const p = evaluateCoupling(
    ['scripts/check-alipay-shell-gate.mjs', 'scripts/check-alipay-shell-gate.test.mjs'],
    REG,
    { gateExists: () => false }
  );
  assert(p.length === 0, `门禁与 sibling test 同批删除应绿：${p.join('|')}`);
}

// 17) 中危 62：死 selfTest / 空改夹具 / fixtureMap 造假
{
  assert(
    !isSelfTestGateSource('function selfTest() {} const s="--self-test";'),
    '死 selfTest 无 argv 接线不算夹具'
  );
  assert(!isSubstantiveFixtureDiff('+// 只改注释\n+'), '只改注释不算实质夹具');
  assert(isSubstantiveFixtureDiff('+assert(x, "判红");'), '新增断言算实质夹具');
  const empty = evaluateCoupling(['scripts/check-foo.mjs', 'scripts/check-foo.test.mjs'], REG, {
    fixtureSubstantive: () => false
  });
  assert(empty.length === 1, '空改夹具须红');
  const fake = evaluateCoupling(
    ['scripts/check-ledger-evidence.mjs', 'scripts/devops/verify-ledger-evidence-gate.mjs'],
    REG,
    { fixtureExists: () => false }
  );
  assert(fake.length === 1 && fake[0].includes('不存在'), 'fixtureMap 造假须红');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
