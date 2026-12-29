#!/usr/bin/env node
/**
 * 门禁：消费者**支付宝小程序**接线完整性（mp-alipay）。
 *
 * 背景（2026-11-19）：柜门码回退普通二维码后，支付宝里扫码必须能进小程序并完成
 * 「登录 → 充值 → 开门」。这条链路横跨四个文件、六个环节，任意一处退回微信口径
 * 都**不会报错**，只会在支付宝真机上表现为「停在登录页」或「收银台没反应」：
 *
 *   ① manifest 缺 mp-alipay 节点 / 构建脚本缺 appid 注入 ⇒ 产物 appid= touristappid
 *      （能编译、能模拟器预览，真机不能用）；
 *   ② 静默登录仍只写 MP-WEIXIN 分支 ⇒ 扫码进来永远未登录（ensureConsumerAuth 落回
 *      `#ifndef MP-WEIXIN` 的 return false）；
 *   ③ 支付宝 authCode 按 `res.code` 取 ⇒ 恒 undefined（支付宝原生字段是 authCode）；
 *   ④ 充值仍走 wap 表单 ⇒ 小程序里被客户端拦截，用户只看到白屏；
 *   ⑤ 后端没有 trade.create / 缺 buyer_id ⇒ 小程序支付无法调起；
 *   ⑥ 落地页 ALIPAY 分支先跳 H5 ⇒ 支付宝用户被挡在小程序门外。
 *
 * 判据（全部对**去注释后的源码**执行——注释里写满正确做法但代码没改，是最常见的
 * 假绿，铁律 84 ①）：
 *   1. manifest.json 有 mp-alipay 节点；package.json 的 build:mp-alipay 含 appid 注入脚本；
 *   2. consumer-api.ts 含支付宝静默登录：getAuthCode + authCode 字段 + consumerAlipayLogin；
 *   3. recharge.ts 含 invokeAlipayTradePay + my.tradePay + payScene 'MINI_APP'；
 *   4. 后端 PaymentService 含 PAY_SCENE_MINI_APP 且调用 createMiniPay；
 *   5. 后端 AlipayPayClient 的 mini 支付带 product_code=JSAPI_PAY 与 buyer_id；
 *   6. 落地页 ALIPAY 分支里 `alipayMiniProperties.isConfigured()` 必须出现在
 *      `hasConsumerH5()` 之前（先小程序、后 H5 兜底）；
 *   7. 启动参数同时认微信 `q` 与支付宝 `qrCode`（两个字段不同名，且 qrCode 分支要兜底 ALIPAY）；
 *   8. 首页必须用 `uni.getLaunchOptionsSync()` 兜底取启动参数（支付宝的码值**不进**页面 onLoad）；
 *   9. 防空转：任一目标文件缺失 ⇒ 红（改名/移目录时不许静默绿）；
 *  14. A-4：manifest mp-alipay.appid 与注入脚本已确认 appid 一致
 *      （2026-12-29 用户确认归真实端；已弃用壳同 appid 不得再拦 release）；
 *  10. CI 门禁：build:mp-alipay 与 build:mp-alipay:dev 都内嵌产物级
 *      check-alipay-mp-leak + check-mp-scoped-hash（带 dist/build/mp-alipay 路径，
 *      严格档），且 ci.yml mini-programs 无条件跑 build:mp-alipay:dev 编译门
 *      （失败即红）+ secrets 齐备时跑 build:mp-alipay release 门——否则
 *      mp-alipay 产物过期/编译坏了无人发现，聚合链 leak 门禁无产物恒 SKIP。
 *
 * 用法：node scripts/check-alipay-mp-wiring.mjs
 * 负向验证：scripts/check-alipay-mp-wiring.test.mjs（内存夹具，不起仓库文件）
 */
import { existsSync, readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const repoRoot = join(dirname(fileURLToPath(import.meta.url)), '..');

/**
 * 抹掉注释（等长空格，保留行号）。字符串内容保留——判据里的 'MINI_APP'、JSAPI_PAY
 * 等字面量就在字符串里，抹掉会让门禁永远红。
 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  let state = 'code';
  while (i < src.length) {
    const c = src[i];
    const d = src[i + 1];
    if (state === 'code') {
      if (c === '/' && d === '/') {
        state = 'line';
        out += '  ';
        i += 2;
        continue;
      }
      if (c === '/' && d === '*') {
        state = 'block';
        out += '  ';
        i += 2;
        continue;
      }
      if (c === '"') state = 'str2';
      else if (c === "'") state = 'str1';
      else if (c === '`') state = 'tpl';
      out += c;
      i += 1;
      continue;
    }
    if (state === 'line') {
      if (c === '\n') {
        state = 'code';
        out += '\n';
      } else {
        out += ' ';
      }
      i += 1;
      continue;
    }
    if (state === 'block') {
      if (c === '*' && d === '/') {
        state = 'code';
        out += '  ';
        i += 2;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    if (c === '\\') {
      out += c + (d || '');
      i += 2;
      continue;
    }
    if (
      (state === 'str1' && c === "'") ||
      (state === 'str2' && c === '"') ||
      (state === 'tpl' && c === '`')
    ) {
      state = 'code';
    }
    out += c;
    i += 1;
  }
  return out;
}

/**
 * 纯判据：入参是**已读取**的源码字符串（manifest/pkg 为原文 JSON 文本）。
 * 返回失败原因数组（空 = 通过）。抽出来是为了负向验证能喂夹具，不必改仓库文件。
 */
export function checkWiring(sources) {
  const failures = [];
  const fail = (msg) => failures.push(msg);

  const missing = [];
  const manifestSrc = sources.manifest;
  const pkgSrc = sources.pkg;
  if (typeof manifestSrc !== 'string') missing.push('src/manifest.json');
  if (typeof pkgSrc !== 'string') missing.push('package.json');
  for (const rel of [
    'ciYml',
    'consumerApi',
    'recharge',
    'paymentService',
    'alipayClient',
    'landing',
    'qrcode',
    'indexPage',
    'entryOptions',
    'cleanScript',
    'injectScript'
  ]) {
    if (typeof sources[rel] !== 'string') missing.push(rel);
  }
  if (missing.length > 0) {
    return [`目标文件缺失：${missing.join(', ')}（门禁防空转：移走/改名必须同步改本门禁）`];
  }

  // 1) manifest / 构建脚本
  let manifest = null;
  try {
    manifest = JSON.parse(manifestSrc);
  } catch {
    fail('manifest.json 不是合法 JSON');
  }
  if (manifest && !manifest['mp-alipay']) {
    fail('manifest.json 缺 "mp-alipay" 节点：支付宝编译会退回默认值，产物不可用');
  }
  // 11) 支付宝隐私功能开关（2026-12-28）：app.json usePrivacyCheck 不为 true 时
  // 隐私功能整体不启用，getPrivacySetting/onNeedPrivacyAuthorization 接入全是摆设。
  // 14) A-4 已确认 appid：manifest 与注入回落值必须同为真实端 appid，
  // 且注入脚本不得再以 ACK 环境变量拦同 appid release（壳已弃用不用）。
  const CONFIRMED_ALIPAY_APPID = '2021007118617439';
  if (manifest && manifest['mp-alipay']?.appid !== CONFIRMED_ALIPAY_APPID) {
    fail(
      'manifest.json mp-alipay.appid 不是已确认消费者真实端 appid（A-4）：dev/watch 与产物会落 touristappid 或错误账号'
    );
  }
  const injectScript = maskComments(sources.injectScript);
  if (!injectScript.includes(`CONFIRMED_CONSUMER_ALIPAY_APPID = '${CONFIRMED_ALIPAY_APPID}'`)) {
    fail(
      'inject-alipay-mp-env 缺已确认真实端 appid 回落常量（A-4）：缺 env 时 release 又会被拦/发游客包'
    );
  }
  if (/process\.env\.(ALIPAY_SHELL_DEPRECATED_ACK|ALLOW_SHARED_ALIPAY_APPID)/.test(injectScript)) {
    fail(
      'inject-alipay-mp-env 仍以壳 ACK 环境变量拦 release（A-4）：壳已弃用、appid 已确认归真实端'
    );
  }
  if (manifest && manifest['mp-alipay']?.usePrivacyCheck !== true) {
    fail(
      'manifest.json mp-alipay 缺 usePrivacyCheck=true：支付宝隐私功能不启用，隐私弹窗链路真机不生效'
    );
  }
  // 12) 分享兜底图双端共用，clean 脚本不得再删（2026-12-28：曾误删致支付宝分享卡图 404）
  const cleanScript = maskComments(sources.cleanScript);
  // 不只查 EXCLUDES 字面量：push/spread/拼接同样能把 share-card 送进删除表。
  if (cleanScript.includes('share-card')) {
    fail('clean-alipay-mp-static-excludes 把 share-card 列入删除表：支付宝分享兜底图会被删');
  }
  let pkg = null;
  try {
    pkg = JSON.parse(pkgSrc);
  } catch {
    fail('package.json 不是合法 JSON');
  }
  const alipayBuild = String(pkg?.scripts?.['build:mp-alipay'] || '');
  if (!alipayBuild) {
    fail('package.json 缺 scripts.build:mp-alipay');
  } else if (!alipayBuild.includes('inject-alipay-mp-env.mjs')) {
    fail('build:mp-alipay 未接 appid 注入（产物会带 touristappid，真机不可用）');
  }
  // 10) 构建链内嵌产物门禁 + CI 编译门（删任一环都必须红，不许静默退回「没人构建」）
  const alipayDevBuild = String(pkg?.scripts?.['build:mp-alipay:dev'] || '');
  for (const [label, script] of [
    ['build:mp-alipay', alipayBuild],
    ['build:mp-alipay:dev', alipayDevBuild]
  ]) {
    if (/\|\|\s*true\b/.test(script)) {
      fail(`${label} 含 || true：构建链任一环失败都会被吞掉，门禁假绿`);
    }
    if (!/check-alipay-mp-leak\.mjs\s+dist\/build\/mp-alipay/.test(script)) {
      fail(
        `${label} 未内嵌 check-alipay-mp-leak（带 dist/build/mp-alipay 路径）：竞品字样泄漏只能靠聚合链无产物 SKIP 假绿`
      );
    }
    if (!/check-mp-scoped-hash\.mjs\s+dist\/build\/mp-alipay/.test(script)) {
      fail(
        `${label} 未内嵌 check-mp-scoped-hash（带 dist/build/mp-alipay 路径）：axml/acss 哈希错位无人发现`
      );
    }
  }
  // YAML 注释行不算接线：把步骤注释掉后子串仍在，旧判据照样绿。
  const ciYml = sources.ciYml
    .split(/\r?\n/)
    .filter((line) => !line.trimStart().startsWith('#'))
    .join('\n');
  if (!ciYml.includes('Consumer MP alipay build (compile gate)')) {
    fail('ci.yml 缺 Consumer MP alipay build (compile gate) 步骤：mp-alipay 编译坏了 CI 不红');
  }
  if (!/run build:mp-alipay:dev\b/.test(ciYml)) {
    fail('ci.yml 未无条件跑 build:mp-alipay:dev：mp-alipay 产物过期无人发现');
  }
  if (!ciYml.includes('Consumer MP alipay release build (release gate)')) {
    fail('ci.yml 缺 Consumer MP alipay release build (release gate) 步骤');
  }
  if (!/run build:mp-alipay(?!:dev)\b/.test(ciYml)) {
    fail('ci.yml 未在 secrets 齐备时跑 build:mp-alipay release 构建');
  }

  const api = maskComments(sources.consumerApi);
  if (!/\bgetAuthCode\s*\(/.test(api)) {
    fail('consumer-api.ts 未调用 my.getAuthCode：支付宝端无法静默登录');
  }
  if (!/getAuthCode[\s\S]{0,400}?authCode/.test(api)) {
    fail('getAuthCode 的返回未按 authCode 字段取值（支付宝原生字段是 authCode，不是 code）');
  }
  if (!api.includes('consumerAlipayLogin(')) {
    fail('consumer-api.ts 未调用 consumerAlipayLogin：authCode 换了也没落地');
  }

  const recharge = maskComments(sources.recharge);
  if (!recharge.includes('invokeAlipayTradePay')) {
    fail('recharge.ts 缺 invokeAlipayTradePay：小程序内无法拉起支付宝收银台');
  }
  if (!recharge.includes('tradePay')) {
    fail('recharge.ts 未调用 my.tradePay');
  }
  if (!recharge.includes("'MINI_APP'") && !recharge.includes('"MINI_APP"')) {
    fail('recharge.ts 未声明 payScene MINI_APP：服务端会返回 wap 表单，小程序里必然白屏');
  }
  // 13) tradePay 6004=处理结果未知（有可能已成功），必须归 pending 走轮询（2026-12-28）
  if (!recharge.includes("'6004'") && !recharge.includes('"6004"')) {
    fail('recharge.ts 未处理 tradePay resultCode 6004（结果未知）：会被当失败、丢掉到账轮询兜底');
  }

  const paymentService = maskComments(sources.paymentService);
  if (!paymentService.includes('PAY_SCENE_MINI_APP')) {
    fail('PaymentService 缺 PAY_SCENE_MINI_APP：payScene 传了也没人认');
  }
  if (!paymentService.includes('createMiniPay(')) {
    fail('PaymentService 未调用 createMiniPay：小程序场景落不到 trade.create');
  }

  const alipayClient = maskComments(sources.alipayClient);
  if (!alipayClient.includes('JSAPI_PAY')) {
    fail(
      'AlipayPayClient 的 createMiniPay 未带 product_code=JSAPI_PAY（会按 wap 处理并报交易类型不符）'
    );
  }
  if (!alipayClient.includes('buyer_id')) {
    fail('AlipayPayClient 的 createMiniPay 未传 buyer_id：trade.create 必失败');
  }

  const landing = maskComments(sources.landing);
  const miniIdx = landing.indexOf('alipayMiniProperties.isConfigured()');
  const h5Idx = landing.indexOf('hasConsumerH5()');
  if (miniIdx < 0) {
    fail('落地页未判断支付宝小程序配置：支付宝扫码仍会落到「请用微信扫码」页');
  } else if (h5Idx >= 0 && h5Idx < miniIdx) {
    fail('落地页先判 H5 再判小程序：支付宝用户会被 H5 截走（顺序须为先小程序）');
  }

  // 7) 启动参数：微信 q / 支付宝 qrCode 是两个字段，只认 q 会「扫进来但停在首页」
  const qrcode = maskComments(sources.qrcode);
  if (!/options\.q\b/.test(qrcode)) {
    fail('qrcode.ts 未解析微信启动参数 q：微信扫普通链接进小程序会丢柜机号');
  }
  if (!/options\.q\s*\|\|\s*options\.qrCode/.test(qrcode)) {
    fail('qrcode.ts 未把微信 q 与支付宝 qrCode 一起解析：支付宝扫码进小程序会停在首页、开不了门');
  }
  if (!/options\.qrCode\s*\?\s*'ALIPAY'/.test(qrcode)) {
    fail("qrcode.ts 的 qrCode 分支未兜底 channel 'ALIPAY'：entryChannel 记账会落空");
  }

  // 8) 支付宝码值不进页面 onLoad，必须用启动参数兜底（可内联，也可经 entry-options 工具读取）
  const indexPage = maskComments(sources.indexPage);
  const entryOptions = maskComments(sources.entryOptions || '');
  const hasLaunchFallback =
    indexPage.includes('getLaunchOptionsSync') ||
    (indexPage.includes('readEntryOptions') && entryOptions.includes('getLaunchOptionsSync'));
  if (!hasLaunchFallback) {
    fail(
      'index.vue 未用 getLaunchOptionsSync 兜底：支付宝「关联普通链接二维码」的码值只在 App 启动参数里，页面 onLoad 拿不到'
    );
  }

  return failures;
}

function readSource(relPath) {
  const abs = join(repoRoot, relPath);
  return existsSync(abs) ? readFileSync(abs, 'utf8') : null;
}

function main() {
  const consumer = 'clients/consumer-mp';
  const failures = checkWiring({
    ciYml: readSource('.github/workflows/ci.yml'),
    manifest: readSource(`${consumer}/src/manifest.json`),
    pkg: readSource(`${consumer}/package.json`),
    consumerApi: readSource(`${consumer}/src/utils/consumer-api.ts`),
    recharge: readSource(`${consumer}/src/utils/recharge.ts`),
    paymentService: readSource(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/PaymentService.java'
    ),
    alipayClient: readSource(
      'services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayPayClient.java'
    ),
    landing: readSource(
      'services/trade-service/src/main/java/com/aicabinet/trade/api/CabinetOpenLandingController.java'
    ),
    qrcode: readSource('packages/shared-uni/src/qrcode.ts'),
    indexPage: readSource(`${consumer}/src/pages/index/index.vue`),
    entryOptions: readSource(`${consumer}/src/utils/entry-options.ts`),
    cleanScript: readSource('scripts/clean-alipay-mp-static-excludes.mjs'),
    injectScript: readSource('scripts/inject-alipay-mp-env.mjs')
  });

  if (failures.length > 0) {
    console.error('❌ 支付宝小程序接线门禁未通过：');
    for (const f of failures) console.error(`  - ${f}`);
    process.exit(1);
  }
  console.log(
    '✅ 支付宝小程序接线门禁通过（登录 / 支付 / 落地页 / 构建注入 / 扫码传参 / CI 编译门）'
  );
}

// 被测试 import 时不执行主流程
if (process.argv[1] && process.argv[1].endsWith('check-alipay-mp-wiring.mjs')) {
  main();
}
