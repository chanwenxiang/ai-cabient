#!/usr/bin/env node
/**
 * 门禁：渠道账单下载 URL 必须先过 host 白名单校验再发请求（SSRF/签名头外泄）。
 *
 * 背景（2026-12-29 修复）：支付宝/微信账单 download_url 来自渠道响应，此前
 * 两侧 download() 对 scheme/host 零校验就直连——响应被篡改时可把带商户签名
 * 的 Authorization 头发往任意地址，并以服务端为跳板打内网。修法：
 *   - 支付宝：normalizeBillDownloadUrl 只放行 https + *.alipay.com
 *     （经典网关 http 形态仅 *.alipay.com 时升级 https，其它一律抛）；
 *   - 微信：只放行 https + *.weixin.qq.com，无 userinfo。
 *
 * 判据（剥注释；字符串只保留白名单字面量本身，其余抹掉防注释/文案假锚）：
 *   R1 AlipayOpenApiClient.download 必须先调 normalizeBillDownloadUrl 再发请求，
 *      且该方法含 ".alipay.com" 后缀判定、https 判定、getUserInfo 判定与 throw；
 *   R2 WeChatPayV3Client.download 必须含 ".weixin.qq.com" 后缀判定、https
 *      判定、getUserInfo 判定与 throw，且校验在发请求之前；
 *   R3 通用：payment/reconciliation 包内任何 download*(String…) 方法只要
 *      发出站请求（.uri(/openStream/getForObject/exchange(），请求前必须有
 *      URL 校验调用（normalize*Url(/require*Url(/OutboundUrlGuard./host 后缀判定）；
 *   R4 锚点下限：上述 download 方法至少 MIN_DOWNLOAD_METHODS 个，
 *      命名文件缺失/方法改名即红，不静默绿。
 *
 * 用法：node scripts/check-bill-download-url-allowlist.mjs
 * 负向夹具：scripts/check-bill-download-url-allowlist.test.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// 中危 66 同族清理（2026-12-30）：扫描根固定为仓根，不接受 GATE_ROOT
// 环境变量改根（CI 可被改指假树假绿）；夹具走 evaluate(root) 注入沙箱。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-bill-download-url-allowlist]';
const MIN_DOWNLOAD_METHODS = 2;
const ALIPAY_FILE =
  'services/trade-service/src/main/java/com/aicabinet/trade/payment/AlipayOpenApiClient.java';
const WECHAT_FILE =
  'services/trade-service/src/main/java/com/aicabinet/trade/payment/WeChatPayV3Client.java';
/** 白名单字面量是判据本体，保留；其它字符串内容抹掉。 */
const KEEP_LITERALS = new Set([
  '.alipay.com',
  '.weixin.qq.com',
  'https',
  'http',
  'alipay.com',
  'weixin.qq.com'
]);

export function maskCode(src) {
  const s = src.replace(/\r\n?/g, '\n');
  const out = s.split('');
  let state = 'code';
  let strStart = -1;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    const n = s[i + 1];
    if (state === 'code') {
      if (c === '/' && n === '/') {
        out[i] = out[i + 1] = ' ';
        state = 'line';
        i++;
      } else if (c === '/' && n === '*') {
        out[i] = out[i + 1] = ' ';
        state = 'block';
        i++;
      } else if (c === '"' && s.startsWith('"""', i)) {
        state = 'text';
        i += 2;
      } else if (c === '"') {
        state = 'string';
        strStart = i;
      } else if (c === "'") state = 'char';
    } else if (state === 'line') {
      if (c === '\n') state = 'code';
      else out[i] = ' ';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out[i] = out[i + 1] = ' ';
        state = 'code';
        i++;
      } else if (c !== '\n') out[i] = ' ';
    } else if (state === 'text') {
      if (c === '"' && s.startsWith('"""', i)) {
        state = 'code';
        i += 2;
      } else if (c !== '\n') out[i] = ' ';
    } else if (state === 'string') {
      if (c === '\\') {
        i++;
        continue;
      }
      if (c === '"' || c === '\n') {
        const literal = s.slice(strStart + 1, i);
        if (!KEEP_LITERALS.has(literal)) {
          for (let j = strStart + 1; j < i; j++) out[j] = ' ';
        }
        state = 'code';
      }
    } else {
      if (c === '\\') {
        out[i] = ' ';
        if (n && n !== '\n') {
          out[i + 1] = ' ';
          i++;
        }
      } else if (c === "'" || c === '\n') state = 'code';
      else out[i] = ' ';
    }
  }
  return out.join('');
}

function walkJava(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walkJava(p, out);
    else if (name.endsWith('.java') && p.replace(/\\/g, '/').includes('/src/main/java/'))
      out.push(p);
  }
  return out;
}

/** 取方法体：name 后首个 `{` 到配平 `}`。找不到返回 null。 */
export function methodBody(code, nameRe) {
  const m = nameRe.exec(code);
  if (!m) return null;
  const open = code.indexOf('{', m.index);
  if (open < 0) return null;
  let depth = 0;
  for (let i = open; i < code.length; i++) {
    if (code[i] === '{') depth++;
    else if (code[i] === '}') {
      depth--;
      if (depth === 0) return code.slice(open, i + 1);
    }
  }
  return null;
}

const FETCH_RE = /\.(?:uri|openStream|getForObject|getForEntity|exchange)\s*\(/;
const VALIDATE_RE =
  /\b(?:normalize\w*Url|require\w*Url|validate\w*Url|assert\w*Url)\s*\(|\bOutboundUrlGuard\s*\.|\.endsWith\s*\(\s*"\.[a-z0-9.-]+"\)/;

/** 校验条件取反：白名单锚点以正形态出现在 throw 分支条件里（合规反被拦、违规放行）。 */
function judgeInverted(rel, body, suffix, tag) {
  const problems = [];
  for (const m of body.matchAll(/\bif\s*\(/g)) {
    // 条件括号配平提取（复合条件含 endsWith()/getUserInfo() 嵌套括号）
    let depth = 0;
    let end = -1;
    for (let i = m.index + m[0].length - 1; i < body.length; i++) {
      if (body[i] === '(') depth++;
      else if (body[i] === ')' && --depth === 0) {
        end = i;
        break;
      }
    }
    if (end < 0) continue;
    const cond = body.slice(m.index + m[0].length, end);
    // then 分支：{…} 配平块或单语句；只看本分支是否 throw，不借后续 throw
    let j = end + 1;
    while (j < body.length && /\s/.test(body[j])) j++;
    let then;
    if (body[j] === '{') {
      let d = 0;
      let k = j;
      for (; k < body.length; k++) {
        if (body[k] === '{') d++;
        else if (body[k] === '}' && --d === 0) break;
      }
      then = body.slice(j, k + 1);
    } else {
      const semi = body.indexOf(';', j);
      then = body.slice(j, semi < 0 ? body.length : semi + 1);
    }
    if (!/\bthrow\b/.test(then)) continue;
    const anchors = [
      new RegExp(`\.endsWith\\s*\\(\\s*"${suffix.replace(/\./g, '\\.')}"\\)`),
      /"https"\.equals\s*\(/
    ];
    for (const re of anchors) {
      const hit = re.exec(cond);
      // 取反可写在接收者前（!host.endsWith）或锚点前（!"https".equals）：
      // 看锚点所在 &&/|| 分段内、锚点之前是否有 !
      const segmentBefore = hit
        ? cond
            .slice(0, hit.index)
            .split(/\|\||&&/)
            .pop()
        : '';
      if (hit && !segmentBefore.includes('!')) {
        problems.push(
          `${tag} ${rel}: 白名单校验条件取反（正形态锚点进 throw 分支）——合规地址被拦、违规地址放行`
        );
      }
    }
    if (/getUserInfo\s*\(\s*\)\s*==\s*null/.test(cond)) {
      problems.push(
        `${tag} ${rel}: userinfo 校验取反（== null 才 throw）——带 userinfo 的地址反被放行`
      );
    }
  }
  return problems;
}

function judgeNamed(rel, src, kind) {
  const problems = [];
  const code = maskCode(src);
  if (kind === 'alipay') {
    const download = methodBody(code, /\bbyte\[\]\s+download\s*\(\s*String\s+\w+\s*\)/);
    if (!download) {
      problems.push(`R1 ${rel}: 找不到 download(String) 方法——锚点漂移判红`);
    } else {
      // normalize 返回值被丢弃、仍用原 url 发请求 = 没校验（2026-12-30 语义夹具补）
      if (/^\s*normalizeBillDownloadUrl\s*\([^;]*\)\s*;/m.test(download)) {
        problems.push(
          `R1 ${rel}: normalizeBillDownloadUrl 返回值被丢弃——须用归一后的 URI 发请求，原 url 未校验`
        );
      }
      const normAt = download.search(/\bnormalizeBillDownloadUrl\s*\(/);
      const fetchAt = download.search(FETCH_RE);
      if (normAt < 0)
        problems.push(`R1 ${rel}: download 未调 normalizeBillDownloadUrl 校验下载地址`);
      else if (fetchAt >= 0 && normAt > fetchAt) {
        problems.push(`R1 ${rel}: normalizeBillDownloadUrl 在发请求之后——校验形同虚设`);
      }
    }
    const norm = methodBody(code, /\bnormalizeBillDownloadUrl\s*\(\s*String\s+\w+\s*\)/);
    if (!norm) {
      problems.push(`R1 ${rel}: 找不到 normalizeBillDownloadUrl 方法——白名单校验被删判红`);
    } else {
      if (!norm.includes('".alipay.com"'))
        problems.push(`R1 ${rel}: normalizeBillDownloadUrl 缺 *.alipay.com 后缀判定`);
      if (!/"https"/.test(norm))
        problems.push(`R1 ${rel}: normalizeBillDownloadUrl 缺 https scheme 判定`);
      if (!/getUserInfo\s*\(/.test(norm))
        problems.push(`R1 ${rel}: normalizeBillDownloadUrl 缺 userinfo 拒绝`);
      if (!/\bthrow\b/.test(norm))
        problems.push(`R1 ${rel}: normalizeBillDownloadUrl 无 throw——校验不拦截`);
      problems.push(...judgeInverted(rel, norm, '.alipay.com', 'R1'));
    }
  } else {
    const download = methodBody(code, /\bbyte\[\]\s+download\s*\(\s*String\s+\w+/);
    if (!download) {
      problems.push(`R2 ${rel}: 找不到 download(String…) 方法——锚点漂移判红`);
    } else {
      if (!download.includes('".weixin.qq.com"'))
        problems.push(`R2 ${rel}: download 缺 *.weixin.qq.com 后缀判定`);
      if (!/"https"/.test(download)) problems.push(`R2 ${rel}: download 缺 https scheme 判定`);
      if (!/getUserInfo\s*\(/.test(download)) problems.push(`R2 ${rel}: download 缺 userinfo 拒绝`);
      if (!/\bthrow\b/.test(download)) problems.push(`R2 ${rel}: download 无 throw——校验不拦截`);
      problems.push(...judgeInverted(rel, download, '.weixin.qq.com', 'R2'));
      const validateAt = download.search(/\.endsWith\s*\(\s*"\.weixin\.qq\.com"\)/);
      const fetchAt = download.search(FETCH_RE);
      if (validateAt >= 0 && fetchAt >= 0 && validateAt > fetchAt) {
        problems.push(`R2 ${rel}: host 白名单校验在发请求之后——带签名头已先外发`);
      }
    }
  }
  return problems;
}

/** R3 通用判据：payment/reconciliation 包内 download*(String…) 方法。 */
export function judgeGeneric(rel, src) {
  const problems = [];
  let methods = 0;
  const code = maskCode(src);
  const declRe = /\bdownload\w*\s*\(\s*String\s+\w+[^)]*\)\s*(?:throws[^{]+)?\{/g;
  for (const m of code.matchAll(declRe)) {
    // 跳过接口/抽象声明（无方法体时首个 { 属于别处）——以声明行含 ; 结尾粗判
    const body = methodBody(code.slice(m.index), /\bdownload\w*\s*\(/);
    if (!body) continue;
    methods++;
    const fetchAt = body.search(FETCH_RE);
    if (fetchAt < 0) continue;
    // normalize*Url 返回归一地址，裸调用丢弃返回值仍用原 url = 没校验
    if (/^\s*normalize\w*Url\s*\([^;]*\)\s*;/m.test(body)) {
      problems.push(`R3 ${rel}: normalize*Url 返回值被丢弃——须用归一后的地址发请求，原 url 未校验`);
    }
    const validateAt = body.search(VALIDATE_RE);
    if (validateAt < 0 || validateAt > fetchAt) {
      problems.push(
        `R3 ${rel}: download 方法发站外请求前无 URL 白名单校验（normalize*Url/require*Url/OutboundUrlGuard/host 后缀判定）`
      );
    }
  }
  return { methods, problems };
}

export function evaluate(root = ROOT) {
  const problems = [];
  for (const [rel, kind] of [
    [ALIPAY_FILE, 'alipay'],
    [WECHAT_FILE, 'wechat']
  ]) {
    const abs = join(root, rel);
    if (!existsSync(abs)) {
      problems.push(
        `${kind === 'alipay' ? 'R1' : 'R2'} ${rel} 不存在——锚点文件缺失 fail-closed 判红`
      );
      continue;
    }
    problems.push(...judgeNamed(rel, readFileSync(abs, 'utf8'), kind));
  }
  const files = walkJava(join(root, 'services')).filter((f) =>
    /\/(?:payment|reconciliation)\//.test(f.replace(/\\/g, '/'))
  );
  let methods = 0;
  for (const file of files) {
    const rel = relative(root, file).replace(/\\/g, '/');
    const r = judgeGeneric(rel, readFileSync(file, 'utf8'));
    methods += r.methods;
    problems.push(...r.problems);
  }
  if (methods < MIN_DOWNLOAD_METHODS) {
    problems.push(
      `R4 payment/reconciliation 包内 download(String…) 方法仅 ${methods} 个（下限 ${MIN_DOWNLOAD_METHODS}）——扫描面塌陷判红`
    );
  }
  return problems;
}

const invokedDirectly =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (invokedDirectly) {
  const problems = evaluate();
  if (problems.length) {
    console.error(`${TAG} FAIL：${problems.length} 项：`);
    for (const p of problems) console.error(`  - ${p}`);
    console.error(
      '  正解：下载前校验 https + 渠道 host 后缀白名单 + 无 userinfo，不合规抛错不回退。'
    );
    process.exit(1);
  }
  console.log(`${TAG} OK：支付宝/微信账单下载 URL 均先过 host 白名单再发请求`);
}
