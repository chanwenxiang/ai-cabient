/**
 * 负向验证：`check-mp-pull-refresh` 必须对 tabBar 常驻页缺 onShow / 缺下拉且未豁免、
 * 声明下拉缺 handler 或不停表、tabBar 解析为空 均判红，正常页判绿。
 * Run: node scripts/check-mp-pull-refresh.test.mjs
 *
 * 沙箱纪律：在 `.tmp/` 下建临时目录并复制门禁本体（ROOT 随脚本位置推导），
 * 不往真实树写探针；收尾断言门禁脚本逐字节未变并清理沙箱。
 */
import { runAsync } from './lib/async-spawn.mjs';
import { cleanupSandboxesBestEffort, makeSandbox } from './lib/gate-sandbox.mjs';
import { createHash } from 'node:crypto';
import { cpSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-mp-pull-refresh.test]';
const GATE = 'scripts/check-mp-pull-refresh.mjs';
let SANDBOX = '';
const createdDirs = [];

let failures = 0;
function check(name, cond, extra = '') {
  if (cond) console.log(`  ok   ${name}`);
  else {
    failures++;
    console.error(`  RED  ${name}${extra ? ` —— ${extra}` : ''}`);
  }
}

const goodVue = (extra = '') => `<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app';
onShow(() => {});
async function refresh() { try { await load(); } finally { uni.stopPullDownRefresh(); } }
onPullDownRefresh(refresh);
${extra}
</script>
`;

function writeFixture({ merchantMe = {}, consumerIndex = {} } = {}) {
  SANDBOX = makeSandbox('gate-selftest-mp-pull', join(ROOT, '.tmp'));
  createdDirs.push(SANDBOX);
  mkdirSync(join(SANDBOX, 'scripts'), { recursive: true });
  cpSync(join(ROOT, GATE), join(SANDBOX, GATE));

  const merchantDir = join(SANDBOX, 'clients', 'merchant-mp', 'src');
  const consumerDir = join(SANDBOX, 'clients', 'consumer-mp', 'src');
  mkdirSync(join(merchantDir, 'pages', 'home'), { recursive: true });
  mkdirSync(join(merchantDir, 'pages', 'me'), { recursive: true });
  mkdirSync(join(consumerDir, 'pages', 'index'), { recursive: true });

  const merchantPages = [
    { path: 'pages/home/home', style: { enablePullDownRefresh: true } },
    {
      path: 'pages/me/me',
      style:
        merchantMe.pull === false
          ? { enablePullDownRefresh: false }
          : { enablePullDownRefresh: true }
    }
  ];
  writeFileSync(
    join(merchantDir, 'pages.json'),
    JSON.stringify({
      pages: merchantPages,
      tabBar: merchantMe.noTab
        ? undefined
        : { list: [{ pagePath: 'pages/home/home' }, { pagePath: 'pages/me/me' }] }
    }),
    'utf8'
  );
  writeFileSync(join(merchantDir, 'pages', 'home', 'home.vue'), goodVue(), 'utf8');
  writeFileSync(join(merchantDir, 'pages', 'me', 'me.vue'), merchantMe.vue ?? goodVue(), 'utf8');

  writeFileSync(
    join(consumerDir, 'pages.json'),
    JSON.stringify({
      pages: [{ path: 'pages/index/index', style: { disableScroll: true } }],
      tabBar: { list: [{ pagePath: 'pages/index/index' }] }
    }),
    'utf8'
  );
  writeFileSync(
    join(consumerDir, 'pages', 'index', 'index.vue'),
    consumerIndex.vue ?? `<!-- exempt: disableScroll 首页，靠 onShow 静默重拉 -->\n${goodVue()}`,
    'utf8'
  );
}

async function runGate() {
  return runAsync(process.execPath, [join(SANDBOX, GATE)], { cwd: SANDBOX });
}

const gateBefore = createHash('sha256')
  .update(readFileSync(join(ROOT, GATE)))
  .digest('hex');

try {
  writeFixture();
  const green = await runGate();
  check('基线下（含豁免首页）应判绿', green.status === 0, green.stderr);

  writeFixture({
    merchantMe: {
      vue: `<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app';
async function refresh() { try { await load(); } finally { uni.stopPullDownRefresh(); } }
onPullDownRefresh(refresh);
</script>
`
    }
  });
  let r = await runGate();
  check(
    'tabBar 常驻页缺 onShow ⇒ 红',
    r.status === 1 && r.stderr.includes('没有注册 onShow'),
    r.stderr.slice(0, 200)
  );

  writeFixture({ merchantMe: { pull: false } });
  r = await runGate();
  check(
    'tabBar 常驻页未声明下拉且不在豁免表 ⇒ 红',
    r.status === 1 && r.stderr.includes('未声明 enablePullDownRefresh'),
    r.stderr.slice(0, 200)
  );

  writeFixture({
    merchantMe: {
      vue: `<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app';
onShow(() => {});
onPullDownRefresh(() => {});
</script>
`
    }
  });
  r = await runGate();
  check(
    '声明下拉但从未 stopPullDownRefresh ⇒ 红',
    r.status === 1 && r.stderr.includes('从未调用 stopPullDownRefresh'),
    r.stderr.slice(0, 200)
  );

  writeFixture({ merchantMe: { noTab: true } });
  r = await runGate();
  check(
    'tabBar 解析为空（结构漂移）⇒ 红',
    r.status === 1 && r.stderr.includes('解析到 0 个 tabBar'),
    r.stderr.slice(0, 200)
  );

  check('沙箱存在且门禁逐字节未变', existsSync(SANDBOX));
  const gateAfter = createHash('sha256')
    .update(readFileSync(join(ROOT, GATE)))
    .digest('hex');
  check('门禁源码未被测试改写', gateAfter === gateBefore);
} finally {
  cleanupSandboxesBestEffort(createdDirs, TAG);
}

if (failures > 0) {
  console.error(`${TAG} FAIL：${failures} 项失败`);
  process.exit(1);
}
console.log(`${TAG} OK：全部断言通过`);
