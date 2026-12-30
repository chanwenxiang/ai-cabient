#!/usr/bin/env node
/**
 * `check-alipay-mp-wiring.mjs` 的负向夹具（铁律 4：新门禁必须证明「能红」）。
 *
 * 做法：先读**真实源码**构造一份本该通过的输入，再逐项破坏，断言每种破坏都被点名。
 * 不用手写假源码——假源码容易和真实结构漂移，验证会变成自欺。
 *
 * 覆盖：
 *  ① 支付宝静默登录缺失 / 用 res.code 取值 ⇒ 红；
 *  ② 小程序内支付缺 payScene / tradePay ⇒ 红；
 *  ③ 后端缺 PAY_SCENE_MINI_APP / JSAPI_PAY / buyer_id ⇒ 红；
 *  ④ 落地页先判 H5 后判小程序 ⇒ 红；
 *  ⑤ 目标文件缺失 ⇒ 防空转红；
 *  ⑥ 注释里写正确做法、代码没改 ⇒ 仍红（maskComments 生效）；
 *  ⑦ 字符串字面量不被抹掉（'MINI_APP' 能命中）；
 *  ⑧ 构建链删 leak/scoped 内嵌、CI 删 alipay 编译门 ⇒ 红。
 *
 *   node scripts/check-alipay-mp-wiring.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkWiring, maskComments } from './check-alipay-mp-wiring.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-alipay-mp-wiring.test]';
let checks = 0;

function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

function read(rel) {
  return readFileSync(join(ROOT, rel), 'utf8');
}

function baseSources() {
  const consumer = 'clients/consumer-mp';
  return {
    ciYml: read('.github/workflows/ci.yml'),
    manifest: read(`${consumer}/src/manifest.json`),
    pkg: read(`${consumer}/package.json`),
    consumerApi: read(`${consumer}/src/utils/consumer-api.ts`),
    recharge: read(`${consumer}/src/utils/recharge.ts`),
    paymentService: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/PaymentService.java'
    ),
    alipayClient: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayPayClient.java'
    ),
    landing: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/api/CabinetOpenLandingController.java'
    ),
    qrcode: read('packages/shared-uni/src/qrcode.ts'),
    indexPage: read(`${consumer}/src/pages/index/index.vue`),
    entryOptions: read(`${consumer}/src/utils/entry-options.ts`),
    cleanScript: read('scripts/clean-alipay-mp-static-excludes.mjs'),
    injectScript: read('scripts/inject-alipay-mp-env.mjs'),
    privacyModal: read('packages/shared-uni/src/components/privacy-consent-modal.vue')
  };
}

function expectFail(sources, fragment, label) {
  const failures = checkWiring(sources);
  assert(
    failures.some((f) => f.includes(fragment)),
    `${label} 应当失败并包含「${fragment}」，实际：${JSON.stringify(failures)}`
  );
}

// —— 0. 基线必须通过 ——
{
  const failures = checkWiring(baseSources());
  assert(failures.length === 0, `真实源码应通过，实际失败：${JSON.stringify(failures)}`);
}

// —— ① 静默登录 ——
{
  const s = baseSources();
  s.consumerApi = s.consumerApi.replace(/getAuthCode\s*\(/g, 'getAuthCodeX(');
  expectFail(s, 'my.getAuthCode', '删掉 getAuthCode 调用');
}
{
  const s = baseSources();
  // 模拟历史写法：支付宝分支按 res.code 取值
  s.consumerApi = 'function f(){ my.getAuthCode({ success(res){ return res.code; } }); }';
  expectFail(s, 'authCode 字段', '支付宝返回按 code 取值');
}
{
  const s = baseSources();
  s.consumerApi = s.consumerApi.replace(/consumerAlipayLogin\(/g, 'wxLoginOnly(');
  expectFail(s, 'consumerAlipayLogin', 'authCode 没有落地到支付宝登录');
}

// —— ② 小程序内支付 ——
{
  const s = baseSources();
  s.recharge = s.recharge.replace(/invokeAlipayTradePay/g, 'invokeWxRequestPayment');
  expectFail(s, 'invokeAlipayTradePay', '小程序收银台调用缺失');
}
{
  const s = baseSources();
  s.recharge = s.recharge.replace(/'MINI_APP'/g, "'H5'").replace(/"MINI_APP"/g, '"H5"');
  expectFail(s, 'MINI_APP', 'payScene 退化成 H5 口径');
}

// —— ③ 后端 ——
{
  const s = baseSources();
  s.paymentService = s.paymentService.replace(/PAY_SCENE_MINI_APP/g, 'PAY_SCENE_H5');
  expectFail(s, 'PAY_SCENE_MINI_APP', '后端丢掉小程序场景常量');
}
{
  const s = baseSources();
  s.alipayClient = s.alipayClient.replace(/JSAPI_PAY/g, 'QUICK_WAP_WAY');
  expectFail(s, 'JSAPI_PAY', '下单产品码退回 wap');
}
{
  const s = baseSources();
  s.alipayClient = s.alipayClient.replace(/buyer_id/g, 'buyer_x');
  expectFail(s, 'buyer_id', 'trade.create 缺 buyer_id');
}

// —— ④ 落地页顺序 ——
{
  const s = baseSources();
  s.landing = `
    if (ALIPAY.equals(channel)) {
      if (!qrProperties.hasConsumerH5()) { return alipayUnavailablePage(id); }
      if (alipayMiniProperties.isConfigured()) { return alipayMiniOpenPage(id, appId); }
    }`;
  expectFail(s, '先判 H5', '落地页先 H5 后小程序');
}

// —— ⑤ 防空转 ——
{
  const s = baseSources();
  s.landing = null;
  expectFail(s, '目标文件缺失', '落地页文件缺失');
}

// —— ⑥ 注释不算数 ——
{
  const s = baseSources();
  s.recharge = `// invokeAlipayTradePay(tradeNo); payScene 'MINI_APP'\nfunction noop() {}`;
  expectFail(s, 'invokeAlipayTradePay', '只在注释里写正确做法（必须仍红）');
}

// —— ⑧ 启动参数：微信 q / 支付宝 qrCode ——
{
  const s = baseSources();
  // 历史写法：只认微信的 q（支付宝 qrCode 恒取不到 ⇒ 停在首页）
  s.qrcode = s.qrcode.replace(/options\.q\s*\|\|\s*options\.qrCode/g, 'options.q');
  expectFail(s, '一起解析', '只认微信 q、不认支付宝 qrCode');
}
{
  const s = baseSources();
  s.qrcode = s.qrcode.replace(/options\.qrCode\s*\?\s*'ALIPAY'/g, "''");
  expectFail(s, "channel 'ALIPAY'", 'qrCode 分支没有兜底 ALIPAY 渠道');
}
{
  const s = baseSources();
  s.qrcode = s.qrcode.replace(/options\.q\b/g, 'options.qq');
  expectFail(s, '微信启动参数 q', '连微信 q 都不认了');
}
{
  const s = baseSources();
  s.entryOptions = s.entryOptions.replace(/getLaunchOptionsSync/g, 'noopLaunchOptions');
  expectFail(s, 'getLaunchOptionsSync', '首页没做启动参数兜底（支付宝码值不进 onLoad）');
}

// —— ⑦ 字符串字面量保留 ——
{
  const masked = maskComments(`const a = 'MINI_APP'; // 'MINI_APP'\nconst b = "x";`);
  assert(masked.includes("'MINI_APP'"), '字符串字面量被误抹：判据会永远红');
  assert(masked.split("'MINI_APP'").length - 1 === 1, '注释里的字面量未被抹掉');
  assert(masked.split('\n').length === 2, '抹注释必须保留行数');
}

// —— ⑧ CI 门禁接线 ——
{
  const s = baseSources();
  const pkg = JSON.parse(s.pkg);
  pkg.scripts['build:mp-alipay'] = pkg.scripts['build:mp-alipay'].replace(
    / && node \.\.\/\.\.\/scripts\/check-alipay-mp-leak\.mjs dist\/build\/mp-alipay/,
    ''
  );
  s.pkg = JSON.stringify(pkg);
  expectFail(s, '未内嵌 check-alipay-mp-leak', 'release 构建删 leak 内嵌');
}
{
  const s = baseSources();
  const pkg = JSON.parse(s.pkg);
  pkg.scripts['build:mp-alipay:dev'] = pkg.scripts['build:mp-alipay:dev'].replace(
    / && node \.\.\/\.\.\/scripts\/check-mp-scoped-hash\.mjs dist\/build\/mp-alipay/,
    ''
  );
  s.pkg = JSON.stringify(pkg);
  expectFail(s, '未内嵌 check-mp-scoped-hash', 'dev 构建删 scoped-hash 内嵌');
}
{
  const s = baseSources();
  s.ciYml = s.ciYml.replace(/run build:mp-alipay:dev/g, 'run build:h5');
  expectFail(s, '未无条件跑 build:mp-alipay:dev', 'CI 删 alipay 编译门');
}
{
  const s = baseSources();
  s.ciYml = null;
  expectFail(s, '目标文件缺失', 'ci.yml 缺失防空转');
}

// —— ⑨ 2026-12-28 mp-alipay 差异面：隐私开关 / 分享图 / 6004 ——
{
  const s = baseSources();
  const manifest = JSON.parse(s.manifest);
  delete manifest['mp-alipay'].usePrivacyCheck;
  s.manifest = JSON.stringify(manifest);
  expectFail(s, 'usePrivacyCheck', 'manifest 删支付宝隐私开关');
}
{
  const s = baseSources();
  s.cleanScript = s.cleanScript.replace(
    "const EXCLUDES = ['static/payscore'];",
    "const EXCLUDES = ['static/payscore', 'static/share-card.jpg'];"
  );
  expectFail(s, 'share-card', 'clean 脚本再删分享兜底图');
}
{
  const s = baseSources();
  s.recharge = s.recharge.replace(/'6004'/g, "'600X'");
  expectFail(s, '6004', 'tradePay 丢 6004 结果未知分类');
}

// —— ⑩ A-4 已确认 appid / 壳 ACK 不得回潮 ——
{
  const s = baseSources();
  const manifest = JSON.parse(s.manifest);
  manifest['mp-alipay'].appid = '';
  s.manifest = JSON.stringify(manifest);
  expectFail(s, '已确认消费者真实端 appid', 'manifest mp-alipay.appid 清空');
}
{
  const s = baseSources();
  s.injectScript = s.injectScript.replace(
    "CONFIRMED_CONSUMER_ALIPAY_APPID = '2021007118617439'",
    "CONFIRMED_CONSUMER_ALIPAY_APPID = ''"
  );
  expectFail(s, '已确认真实端 appid 回落常量', '注入脚本丢已确认 appid 回落');
}
{
  const s = baseSources();
  s.injectScript += '\nconst ack = process.env.ALIPAY_SHELL_DEPRECATED_ACK;\n';
  expectFail(s, '仍以壳 ACK 环境变量拦 release', '壳 ACK 拦截回潮');
}

// —— ⑪ 子串假绿收紧（2026-12-29）：字符串/仅定义/echo/if:false 不算接线 ——
{
  const s = baseSources();
  s.consumerApi =
    "export function consumerAlipayLogin(c) { return c; } const tip = 'consumerAlipayLogin( getAuthCode( res.authCode';";
  expectFail(s, 'consumerAlipayLogin', '仅定义+字符串提及冒充登录落地');
}
{
  const s = baseSources();
  s.recharge =
    "export function invokeAlipayTradePay(n) {} const tip = 'invokeAlipayTradePay( tradePay({ MINI_APP 6004';";
  expectFail(s, 'invokeAlipayTradePay', '仅定义+字符串提及冒充收银台');
}
{
  const s = baseSources();
  s.recharge = s.recharge.replace(/code === '6004'/, "code === '600X' /* '6004' */");
  expectFail(s, '6004', '6004 只在注释里');
}
{
  const s = baseSources();
  s.paymentService = 'class P { static final String PAY_SCENE_MINI_APP = "MINI_APP"; }';
  expectFail(s, 'PAY_SCENE_MINI_APP', '仅常量定义无场景判定');
}
{
  const s = baseSources();
  s.alipayClient = 'class C { String x = "JSAPI_PAY buyer_id"; }';
  expectFail(s, 'JSAPI_PAY', 'JSAPI_PAY/buyer_id 只在无关字符串');
}
{
  const s = baseSources();
  s.ciYml = s.ciYml.replace(
    'run: pnpm --filter @aicabinet/consumer-mp run build:mp-alipay:dev',
    'run: echo run build:mp-alipay:dev'
  );
  expectFail(s, '未无条件跑 build:mp-alipay:dev', 'CI echo 冒充编译门');
}
{
  const s = baseSources();
  s.ciYml = s.ciYml.replace(
    '- name: Consumer MP alipay build (compile gate)',
    '- name: Consumer MP alipay build (compile gate)\n        if: false'
  );
  expectFail(s, '未无条件跑 build:mp-alipay:dev', 'CI 步骤 if:false 关掉编译门');
}
{
  const s = baseSources();
  s.entryOptions = "const tip = 'getLaunchOptionsSync()';";
  s.indexPage = 'readEntryOptions();';
  expectFail(s, 'getLaunchOptionsSync', '启动参数只在字符串里');
}

// —— ⑫ 支付宝隐私同意官方按钮（2026-12-30 实测：普通按钮弹窗关不掉） ——
{
  const s = baseSources();
  // 只破坏 MP-ALIPAY 块：把官方按钮退回普通 @click 按钮（微信块保持完好也不算数）
  s.privacyModal = s.privacyModal.replace(
    /(#ifdef MP-ALIPAY[\s\S]*?)open-type="agreePrivacyAuthorization"/,
    '$1type="button"'
  );
  expectFail(s, '官方隐私同意按钮', '支付宝同意按钮退回普通按钮');
}
{
  const s = baseSources();
  s.privacyModal = s.privacyModal.replace(
    /(#ifdef MP-ALIPAY[\s\S]*?)@agreeprivacyauthorization/,
    '$1@agree-removed'
  );
  expectFail(s, '官方隐私同意按钮', '支付宝同意事件解绑');
}
{
  const s = baseSources();
  s.privacyModal = null;
  expectFail(s, '目标文件缺失', '隐私弹窗组件缺失防空转');
}

// —— ⑨ 2026-12-30 支付宝隐私同意必须是官方按钮（负向：删任一官方形态必须判红） ——
{
  const s = baseSources();
  s.privacyModal = s.privacyModal.replace(/open-type="agreePrivacyAuthorization"/g, '');
  expectFail(s, 'open-type=agreePrivacyAuthorization', '删掉官方同意按钮 open-type');
  assert(
    checkWiring(s).some((f) => f.includes('open-type=agreePrivacyAuthorization')),
    '删掉 open-type=agreePrivacyAuthorization 必须判红且点名官方按钮'
  );
}
{
  const s = baseSources();
  s.privacyModal = s.privacyModal.replace(/@agreeprivacyauthorization/g, '');
  expectFail(s, 'open-type=agreePrivacyAuthorization', '删掉 @agreeprivacyauthorization 回调');
  assert(
    checkWiring(s).some((f) => f.includes('@agreeprivacyauthorization')),
    '删掉 @agreeprivacyauthorization 必须判红且点名事件'
  );
}

console.log(`✅ ${TAG} 通过（${checks} 条断言）`);
