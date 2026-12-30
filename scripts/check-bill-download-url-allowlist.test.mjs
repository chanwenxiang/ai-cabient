#!/usr/bin/env node
/** 配套夹具：账单下载 URL 白名单门禁 R1/R2/R3/R4 负向验证。 */
import assert from 'node:assert/strict';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const BOX = join(ROOT, '.tmp', 'bill-download-url-fixture');
const PAY = 'services/trade-service/src/main/java/com/aicabinet/trade/payment';

const alipay = `class AlipayOpenApiClient {
  static java.net.URI normalizeBillDownloadUrl(String url) {
    java.net.URI uri = java.net.URI.create(url);
    String scheme = uri.getScheme();
    String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
    if (host.isEmpty() || uri.getUserInfo() != null) {
      throw new IllegalStateException("must be https without userinfo");
    }
    boolean alipayHost = host.equals("alipay.com") || host.endsWith(".alipay.com");
    if ("https".equals(scheme) && alipayHost) {
      return uri;
    }
    throw new IllegalStateException("must be https on alipay host");
  }
  public byte[] download(String url) {
    java.net.URI uri = normalizeBillDownloadUrl(url);
    return restClient.get().uri(uri).retrieve().body(byte[].class);
  }
}`;
const wechat = `class WeChatPayV3Client {
  public byte[] download(String url, String hashType, String hashValue) {
    java.net.URI uri = java.net.URI.create(url);
    String scheme = uri.getScheme();
    String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
    if (!"https".equals(scheme) || !host.endsWith(".weixin.qq.com")
        || uri.getUserInfo() != null) {
      throw new IllegalStateException("must be https on weixin host without userinfo");
    }
    return downloadRestClient.get().uri(uri).retrieve().body(byte[].class);
  }
}`;

const write = (rel, body) => {
  const p = join(BOX, rel);
  mkdirSync(dirname(p), { recursive: true });
  writeFileSync(p, body);
};
const ALI = `${PAY}/AlipayOpenApiClient.java`;
const WX = `${PAY}/WeChatPayV3Client.java`;
write(ALI, alipay);
write(WX, wechat);

const gate = await import(
  pathToFileURL(join(ROOT, 'scripts', 'check-bill-download-url-allowlist.mjs')).href
);
assert.deepEqual(gate.evaluate(BOX), [], '基线应绿');

// R1 download 不调 normalize
write(
  ALI,
  alipay.replace(
    'java.net.URI uri = normalizeBillDownloadUrl(url);',
    'java.net.URI uri = java.net.URI.create(url);'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R1')),
  'R1 未调校验未判红'
);
write(ALI, alipay);

// R1 白名单后缀被改宽（任意 .com）
write(ALI, alipay.replace('host.endsWith(".alipay.com")', 'host.endsWith(".com")'));
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R1')),
  'R1 后缀改宽未判红'
);
write(ALI, alipay);

// R2 微信去掉 host 校验（只剩 https）
write(WX, wechat.replace(' || !host.endsWith(".weixin.qq.com")', ''));
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 缺 host 校验未判红'
);
write(WX, wechat);

// R2 校验后置：先发请求再校验
write(
  WX,
  wechat.replace(
    `    if (!"https".equals(scheme) || !host.endsWith(".weixin.qq.com")
        || uri.getUserInfo() != null) {
      throw new IllegalStateException("must be https on weixin host without userinfo");
    }
    return downloadRestClient.get().uri(uri).retrieve().body(byte[].class);`,
    `    byte[] data = downloadRestClient.get().uri(uri).retrieve().body(byte[].class);
    if (!"https".equals(scheme) || !host.endsWith(".weixin.qq.com")
        || uri.getUserInfo() != null) {
      throw new IllegalStateException("must be https on weixin host without userinfo");
    }
    return data;`
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  'R2 校验后置未判红'
);
write(WX, wechat);

// R3 新增无校验 download 方法（同包新文件）
const EXTRA = `${PAY}/ExtraBillClient.java`;
write(
  EXTRA,
  `class ExtraBillClient {
  public byte[] downloadBill(String url) {
    return restClient.get().uri(url).retrieve().body(byte[].class);
  }
}`
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R3')),
  'R3 无校验下载未判红'
);
write(EXTRA, 'class ExtraBillClient {}');
assert.deepEqual(gate.evaluate(BOX), [], '恢复后应绿');

// 注释假锚：白名单只写在注释里仍须红
write(
  WX,
  wechat.replace(
    '!host.endsWith(".weixin.qq.com")',
    'host.isEmpty() /* !host.endsWith(".weixin.qq.com") */'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2')),
  '注释假锚骗过门禁'
);
write(WX, wechat);

// R1 normalize 返回值被丢弃、仍用原 url 发请求（2026-12-30 语义补）
write(
  ALI,
  alipay.replace(
    'java.net.URI uri = normalizeBillDownloadUrl(url);',
    'normalizeBillDownloadUrl(url);\n    java.net.URI uri = java.net.URI.create(url);'
  )
);
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R1') && e.includes('丢弃')),
  'R1 normalize 返回值丢弃未判红'
);
write(ALI, alipay);

// R2 host 校验取反：合规 host 进 throw 分支、违规放行
write(WX, wechat.replace('!host.endsWith(".weixin.qq.com")', 'host.endsWith(".weixin.qq.com")'));
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2') && e.includes('取反')),
  'R2 host 校验取反未判红'
);
write(WX, wechat);

// R2 userinfo 校验取反：无 userinfo 才 throw
write(WX, wechat.replace('uri.getUserInfo() != null', 'uri.getUserInfo() == null'));
assert.ok(
  gate.evaluate(BOX).some((e) => e.includes('R2') && e.includes('取反')),
  'R2 userinfo 校验取反未判红'
);
write(WX, wechat);
assert.deepEqual(gate.evaluate(BOX), [], '语义补例恢复后应绿');

// R4/R0 空根 fail-closed
assert.ok(gate.evaluate(join(BOX, 'no-such-root')).length > 0, '空根未判红');

console.log(
  '[check-bill-download-url-allowlist.test] OK：12 项断言全过（R1 三形态/R2 四形态/R3/注释假锚/空根）'
);
