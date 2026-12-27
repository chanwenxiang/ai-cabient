#!/usr/bin/env node
/**
 * 门禁：infra/gateway/nginx*.conf 三份网关配置在「共同职责」上必须同源。
 *
 * 成因（P2-r19-27，2026-11-12）：这三份配置是同一个网关的三副面孔——nginx.conf 走
 * host.docker.internal（开发直连宿主）、nginx.compose.conf 走容器 DNS、nginx-full.conf
 * 是生产实际加载的那份。它们各自演化过，结果同一类缺陷反复只修一份：
 *   - R19-4 / AU-190：WS 握手 token 在 query string 里（TTL 7 天），只有
 *     nginx.compose.conf 加了 `access_log ... ws_noargs` ⇒ 另外两份长期把长效设备
 *     凭证明文落进 access.log。nginx-full 上一轮补了，nginx.conf 一直漏到本次。
 *   - R15-M6：server 级 add_header 会被 location 内的 add_header 整组吞掉，三份都
 *     必须在带 Cache-Control 的 location 里逐处补齐。
 * 文件头注释（nginx.conf 第 7 行）本就写着「三份配置需同步补 zone + location」，
 * 但没有任何机器约束 —— 人写的注释拦不住下一次只改一份。
 *
 * 判据：
 *   ① 每份都有 `server_tokens off`（版本号不外泄，零成本）
 *   ② 每份都有 `gzip on`（传输压缩；缺了只是性能退化，但漏配往往意味着整段被删）
 *   ③ 每份在**第一个 location 之前**（即 server 级）都有四条安全头：
 *      X-Content-Type-Options / X-Frame-Options / Referrer-Policy / Permissions-Policy
 *   ④ `client_max_body_size` 三份取值一致（不一致 = 某份上传会 413，且极难定位）
 *   ⑤ `log_format ws_noargs` 定义体三份**逐字一致**（只比名字会放过格式漂移：
 *      比如有人把 $uri 改回 $request，token 就回来了）
 *   ⑥ 凡含 `location /websocket/device/` 的文件，该块内必须有 `access_log ... ws_noargs`；
 *      且不得有裸 `location /websocket/` 前缀透传（任意子路径穿透后端），非设备路径
 *      必须有 `location ^~ /websocket` 网关 404（JSON 口径）
 *   ⑦ `limit_req_zone` 的行集合三份一致（P2-23 的死 zone 就是因为只改一份）
 *   ⑧ 每份 server 级有 `absolute_redirect off`：根路径/`/admin` 的相对 302 若被
 *      容器内 $scheme=http 绝对化，公网 https 入口会先跳明文 http 再被宿主 301 回来
 *   ⑨ 每份 `= /actuator/info` 与 `^~ /actuator/` 均 return 403 JSON（非 nginx 默认
 *      HTML 错误页），且 `= /actuator/health` 仍 proxy_pass（探活保留）；宿主 conf 同封 info
 *   ⑩ trade-service application.yml 的 actuator exposure include 含 health、
 *      不含 info/*（服务层不暴露，网关漏配也不至于公网 200）
 *   ⑪ CSP 分阶段强制（2026-12-25）：三份网关都有 `= /api/csp-report` proxy +
 *      auth_ratelimit + `client_max_body_size 16k`（与 CspReportController 的
 *      16KB 硬上限同口径，缺了免登录端点继承 server 级 52m 灌大 body）；
 *      report-uri 落点缺了上报落根路径 302 全丢；宿主 conf server 级
 *      Report-Only 与 /admin/ 强制的策略串逐字同源、都带 report-uri，且含
 *      高德 script 放行与 media-src（原策略 enforce 会打坏大屏地图与外部录像）
 *   ⑫ 前端异常上报（V597）：三份网关都有 `= /api/client-errors` proxy +
 *      auth_ratelimit + `client_max_body_size 64k`（同 csp-report 不在 /api/v2/
 *      前缀下、网关无通用 /api/，缺 location 上报落根路径 302 全丢；64k 与
 *      ClientErrorReportController 的 body 硬上限同口径）
 *   ⑬ 凡含 `location /devops/grafana/` 或 `/devops/prometheus/`，块内必须有
 *      auth_basic + auth_basic_user_file（Grafana 匿名 Viewer 开着、Prometheus
 *      无鉴权，入口只靠网关 Basic；删掉即公网裸奔，2026-12-26 审查补钉）
 *   ⑭ admin assets 缓存按状态分流：每份有 `map $status $admin_assets_cache_control`
 *      且 default no-store、assets location 用该变量下发 Cache-Control；禁止
 *      `add_header Cache-Control "public, immutable" always`（404 也被强缓存一年）
 *   ⑮ 免登录面限流与真实 IP 还原：`/o/` 扫码落地页与 `= /actuator/health`
 *      都有 api_ratelimit（此前无限流可单 IP 刷爆）；三份都有 set_real_ip_from
 *      私网段 + real_ip_header X-Forwarded-For + recursive（缺了 limit_req 按
 *      宿主桥接 IP 全站共享计数、X-Real-IP 覆写成桥接 IP，后端 IP 限流退化
 *      共享配额可被打盲——nginx.conf 曾漏此段）。将邑设备面刻意不钉限流。
 *   ⑯ 静态 SPA 回落（nginx-full 的 `try_files ... /admin/index.html`）必须带
 *      文件型路径守卫：/admin/*.json|ico|txt|... 缺失时 404，不得回落成
 *      200 index.html 掩盖缺失文件（runtime-config.json 等，2026-12-27 实测）。
 *      proxy 型配置（nginx.conf/compose 转 Spring，AdminUiController 已按点号
 *      404）无此 try_files，不受本判据约束。
 *   ⑰ 路由/方法/跨源收敛（2026-12-27 未登录复测）：每份 server 级有
 *      merge_slashes on、COOP same-origin-allow-popups、TRACE/CONNECT 拒绝
 *      （if + @method_not_allowed JSON）、大小写变体 404 JSON 正则 location、
 *      ^~ /api/ 未匹配兜底 404 JSON（尾斜杠不做别名）；/api/v2/ 与 health
 *      location 内有双斜杠/%2f/%5c 非规范路径拦截（不进 Tomcat 默认错误页）；
 *      /admin/ no-store 面必须摘验证器（etag off 或 proxy_hide_header ETag），
 *      防 ETag/304 与 no-store 语义打架。宿主 conf 另钉全站最小强制 CSP
 *      （frame-ancestors 'self'; object-src 'none'）与 Report-Only 并存。
 *   ⑱ 接线复核（2026-12-27）：/api/v2/auth/ 更长前缀优先命中，须自带双斜杠/
 *      %2f/%5c 拦截（/api/v2/ 内的管不到它）；裸 =/internal 403 JSON 不落 302；
 *      assets location 补 COOP（add_header 吞 server 级头）；devops Basic 面
 *      须 limit_req（此前无限流可爆破共享口令）。宿主 conf：WS 设备面
 *      access_log 必须走无 args 格式（token 在 query，默认 combined 会落盘，
 *      容器层 ws_noargs 被宿主第一跳绕过）、client_max_body_size 与网关同
 *      52m、proxy_hide_header 摘容器层同名安全头（防双份下发）、3600s 读
 *      超时全文件仅 WS 专属 location 一处。
 *
 *
 * 用法：
 *   node scripts/check-nginx-gateway-parity.mjs             # 检查真实文件
 *   node scripts/check-nginx-gateway-parity.mjs --self-test # 负向自测
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const GATEWAY_DIR = join(ROOT, 'infra', 'gateway');
const FILES = ['nginx.conf', 'nginx.compose.conf', 'nginx-full.conf'];

const SECURITY_HEADERS = [
  'X-Content-Type-Options',
  'X-Frame-Options',
  'Referrer-Policy',
  'Permissions-Policy',
  'Cross-Origin-Opener-Policy'
];

/** 去掉注释行后按行返回（保留行号，便于报错指名） */
function stripComments(src) {
  return src.split(/\r?\n/).map((line, i) => ({
    line: i + 1,
    // 行内注释也剥掉：安全头/指令判据只看有效内容，避免注释里的示例写法假绿
    text: line.replace(/(^|\s)#.*$/, '')
  }));
}

/** 取 `location /xxx/ { ... }` 块的正文字符串（按大括号配平），返回 null 表示没有该 location */
function locationBlock(lines, key) {
  // key 是字面量（如 '= /actuator/info'、'^~ /actuator/'）：正则元字符必须转义，
  // 否则 ^~ 里的 ^ 会被当锚点、永远匹配不上（假红/假绿都源于此）
  const escaped = key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const startIdx = lines.findIndex((l) =>
    new RegExp(`^\\s*location\\s+${escaped}\\s*\\{`).test(l.text)
  );
  if (startIdx < 0) return null;
  let depth = 0;
  const body = [];
  for (let i = startIdx; i < lines.length; i += 1) {
    const t = lines[i].text;
    for (const ch of t) {
      if (ch === '{') depth += 1;
      else if (ch === '}') depth -= 1;
    }
    body.push(t);
    if (depth === 0 && i > startIdx) break;
  }
  return body.join('\n');
}

/** 第一条 location 之前的行 = server 级配置 */
function serverLevel(lines) {
  const idx = lines.findIndex((l) => /^\s*location\s/.test(l.text));
  return (idx < 0 ? lines : lines.slice(0, idx)).map((l) => l.text).join('\n');
}

function normalizedLogFormat(src) {
  const m = src.match(/log_format\s+ws_noargs\s+([\s\S]*?);/);
  if (!m) return null;
  // 空白归一：定义体允许换行缩进不同，但每个字符（含 $uri vs $request）必须一致
  return m[1].replace(/\s+/g, ' ').trim();
}

function limitZoneSet(lines) {
  return lines
    .map((l) => l.text.match(/limit_req_zone\s+(\S+)\s+zone=([A-Za-z0-9_]+):(\S+)\s+rate=(\S+);/))
    .filter(Boolean)
    .map((m) => `${m[2]}:${m[3]}:${m[4]}`)
    .sort();
}

function bodySizeOf(serverScope) {
  const m = serverScope.match(/client_max_body_size\s+(\S+);/);
  return m ? m[1] : null;
}

/**
 * 校验一组文件内容（{name, src}）→ { problems: string[], ok: boolean }
 * 抽成纯函数是为了让 --self-test 能直接喂构造文本。
 */
export function validate(sources, extras = {}) {
  const problems = [];
  const parsed = sources.map(({ name, src }) => {
    const lines = stripComments(src);
    return { name, src, lines };
  });

  const sizes = [];
  const zoneSets = [];
  const logFormats = [];

  for (const { name, src, lines } of parsed) {
    if (!/^\s*server_tokens\s+off\s*;/m.test(src)) {
      problems.push(`${name}: 缺 \`server_tokens off\` —— Server 头会暴露 nginx 版本号`);
    }
    if (!/^\s*gzip\s+on\s*;/m.test(src)) {
      problems.push(
        `${name}: 缺 \`gzip on\` —— 文本响应不压缩（若是有意关闭请在此门禁里写明理由）`
      );
    }

    const serverScope = serverLevel(lines);
    // ⑧ 相对 302 不得被容器内 http 绝对化（见文件头）；只认 server 级，
    // location 内写了不覆盖根路径 location 的继承问题排查成本更高
    if (!/^\s*absolute_redirect\s+off\s*;/m.test(serverScope)) {
      problems.push(
        `${name}: server 级缺 \`absolute_redirect off\` —— 根路径 302 会跳 http 明文再被宿主 301 回 https`
      );
    }
    // ⑨ actuator：info 与其余端点 403 JSON，health 保留 proxy
    for (const key of ['= /actuator/info', '^~ /actuator/']) {
      const body = locationBlock(lines, key);
      if (
        body === null ||
        !/return\s+403\s+'/.test(body) ||
        !/default_type\s+application\/json\s*;/.test(body)
      ) {
        problems.push(
          `${name}: 缺 \`location ${key}\` 的 403 JSON 封堵 —— actuator 指纹面会经网关外泄，或回落 nginx 默认 HTML 错误页`
        );
      }
    }
    const healthBody = locationBlock(lines, '= /actuator/health');
    if (healthBody === null || !/proxy_pass\s/.test(healthBody)) {
      problems.push(
        `${name}: \`location = /actuator/health\` 缺失或未 proxy_pass —— 外部探活会被误杀`
      );
    } else if (!/limit_req\s+zone=api_ratelimit\s/.test(healthBody)) {
      problems.push(
        `${name}: \`location = /actuator/health\` 缺 limit_req api_ratelimit —— 免登录探活无限流可被单 IP 刷爆`
      );
    }
    // ⑪ CSP 上报落点：不在 /api/v2/ 前缀下，缺 location 上报落根路径 302 全丢；
    // 免登录端点须带网关限流 + 16k body 上限（与后端 16KB 硬上限同口径）
    const cspBody = locationBlock(lines, '= /api/csp-report');
    if (cspBody === null || !/proxy_pass\s/.test(cspBody)) {
      problems.push(
        `${name}: \`location = /api/csp-report\` 缺失或未 proxy_pass —— CSP 违规上报全丢，观察期变盲`
      );
    } else {
      if (!/limit_req\s+zone=auth_ratelimit\s/.test(cspBody)) {
        problems.push(
          `${name}: \`location = /api/csp-report\` 缺 limit_req auth_ratelimit —— 免登录上报无网关限流`
        );
      }
      if (!/client_max_body_size\s+16k\s*;/.test(cspBody)) {
        problems.push(
          `${name}: \`location = /api/csp-report\` 缺 client_max_body_size 16k —— 与后端 16KB 硬上限脱节，继承 server 级大 body`
        );
      }
    }
    // ⑫ 前端异常上报落点：同 csp-report 不在 /api/v2/ 前缀下，缺 location 上报落根路径 302 全丢；
    // 免登录端点须带网关限流 + 64k body 上限（与后端硬上限同口径），且不得加 auth_basic 拦上报
    const clientErrBody = locationBlock(lines, '= /api/client-errors');
    if (clientErrBody === null || !/proxy_pass\s/.test(clientErrBody)) {
      problems.push(
        `${name}: \`location = /api/client-errors\` 缺失或未 proxy_pass —— 前端异常上报全丢`
      );
    } else {
      if (!/limit_req\s+zone=auth_ratelimit\s/.test(clientErrBody)) {
        problems.push(
          `${name}: \`location = /api/client-errors\` 缺 limit_req auth_ratelimit —— 免登录上报无网关限流`
        );
      }
      if (!/client_max_body_size\s+64k\s*;/.test(clientErrBody)) {
        problems.push(
          `${name}: \`location = /api/client-errors\` 缺 client_max_body_size 64k —— 与后端 64KB 硬上限脱节`
        );
      }
      if (/auth_basic\s/.test(clientErrBody)) {
        problems.push(
          `${name}: \`location = /api/client-errors\` 带 auth_basic —— 免登录上报（禁止带 token）会被网关拦死`
        );
      }
    }
    // ⑮ 扫码落地页限流 + 真实 IP 还原（见文件头；将邑设备面刻意不钉）
    const landingBody = locationBlock(lines, '/o/');
    if (landingBody === null || !/proxy_pass\s/.test(landingBody)) {
      problems.push(`${name}: 缺 \`location /o/\` proxy —— 扫码落地页无落点`);
    } else if (!/limit_req\s+zone=api_ratelimit\s/.test(landingBody)) {
      problems.push(
        `${name}: \`location /o/\` 缺 limit_req api_ratelimit —— 免登录落地页无限流可被单 IP 刷爆`
      );
    }
    const effective = lines.map((l) => l.text).join('\n');
    for (const cidr of ['127.0.0.1', '10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16']) {
      const escaped = cidr.replace(/\./g, '\\.').replace('/', '\\/');
      if (!new RegExp(`set_real_ip_from\\s+${escaped}\\s*;`).test(effective)) {
        problems.push(
          `${name}: 缺 \`set_real_ip_from ${cidr}\` —— 真实 IP 不还原，限流按桥接 IP 全站共享`
        );
      }
    }
    if (!/real_ip_header\s+X-Forwarded-For\s*;/.test(effective)) {
      problems.push(`${name}: 缺 \`real_ip_header X-Forwarded-For\` —— 真实 IP 不还原`);
    }
    if (!/real_ip_recursive\s+on\s*;/.test(effective)) {
      problems.push(`${name}: 缺 \`real_ip_recursive on\` —— XFF 伪造段不剥离，真实 IP 可被自填`);
    }
    for (const h of SECURITY_HEADERS) {
      // 只认 server 级：location 内出现不算（location 的 add_header 会整组覆盖继承）
      if (!new RegExp(`add_header\\s+${h}\\s+`).test(serverScope)) {
        problems.push(`${name}: server 级缺安全头 ${h} —— location 内补的不能顶替（继承会被吞）`);
      }
    }

    const size = bodySizeOf(serverScope);
    if (!size) problems.push(`${name}: server 级缺 client_max_body_size`);
    else sizes.push({ name, size });

    const lf = normalizedLogFormat(src);
    if (lf) logFormats.push({ name, lf });

    // ⑥ 设备 WS 只透传 /websocket/device/ 且必须有无 args 日志，否则 token 明文落盘；
    // 裸 /websocket/ 前缀透传 = 任意子路径穿透后端，非设备路径须网关 404 JSON
    const wsBody = locationBlock(lines, '/websocket/device/');
    if (locationBlock(lines, '/websocket/') !== null) {
      problems.push(
        `${name}: 有裸 location /websocket/ 前缀透传 —— 任意子路径穿透 jiangyi-gateway，应只透传 /websocket/device/`
      );
    }
    if (wsBody !== null) {
      if (!/access_log\s+\S+\s+ws_noargs\s*;/.test(wsBody)) {
        problems.push(
          `${name}: 有 location /websocket/device/ 但未覆盖 access_log ... ws_noargs —— ` +
            'WS 握手 token 在 query string 里，combined 格式会把它整条落进 access.log'
        );
      }
      if (!lf) {
        problems.push(`${name}: 有 location /websocket/device/ 但未定义 log_format ws_noargs`);
      }
      const ws404 = locationBlock(lines, '^~ /websocket');
      if (
        ws404 === null ||
        !/return\s+404\s+'/.test(ws404) ||
        !/default_type\s+application\/json\s*;/.test(ws404)
      ) {
        problems.push(
          `${name}: 缺 location ^~ /websocket 的 404 JSON —— 非设备 WS 路径会穿透后端或落根路径 302`
        );
      }
    }

    // ⑭ assets 缓存按状态分流：404/5xx 不得强缓存
    const text = lines.map((l) => l.text).join('\n');
    if (!/map\s+\$status\s+\$admin_assets_cache_control\s*\{/.test(text)) {
      problems.push(
        `${name}: 缺 map $status $admin_assets_cache_control —— assets 错误响应缓存无分流`
      );
    }
    if (!/default\s+"no-store"\s*;/.test(text)) {
      problems.push(`${name}: assets 缓存 map 缺 default no-store —— 404 会被强缓存`);
    }
    if (!/add_header\s+Cache-Control\s+\$admin_assets_cache_control\s+always\s*;/.test(text)) {
      problems.push(`${name}: assets location 未用 $admin_assets_cache_control 下发 Cache-Control`);
    }
    if (/add_header\s+Cache-Control\s+"public,\s*immutable"\s+always\s*;/.test(text)) {
      problems.push(
        `${name}: 仍有 add_header Cache-Control "public, immutable" always —— 404 也带强缓存，浏览器缓存一年`
      );
    }

    // ⑯ 静态 SPA 回落必须带文件型路径 404 守卫（见文件头）
    const adminSpaBody = locationBlock(lines, '/admin/');
    if (
      adminSpaBody !== null &&
      /try_files\s+[^;]*\/admin\/index\.html\s*;/.test(adminSpaBody) &&
      !/location\s+~\*\s+\^\/admin\/\.\*\\\.\(json\|/.test(text)
    ) {
      problems.push(
        `${name}: /admin/ 静态 SPA 回落缺文件型路径守卫（location ~* ^/admin/.*\\.(json|...) + try_files $uri =404）` +
          ' —— 缺失的 runtime-config.json/favicon.ico 会被回落成 200 index.html'
      );
    }

    // ⑰ 路由/方法收敛（见文件头）
    if (!/^\s*merge_slashes\s+on\s*;/m.test(serverScope)) {
      problems.push(`${name}: server 级缺 merge_slashes on —— 双斜杠路由口径不明`);
    }
    if (
      !/if\s+\(\$request_method\s+~\s+\^\(TRACE\|CONNECT\)\$\)/.test(text) ||
      !/location\s+@method_not_allowed\s*\{/.test(text)
    ) {
      problems.push(
        `${name}: 缺 TRACE/CONNECT 拒绝（if + @method_not_allowed JSON）—— 危险方法未在网关禁用`
      );
    }
    const apiFallback = locationBlock(lines, '^~ /api/');
    if (
      apiFallback === null ||
      !/return\s+404\s+'/.test(apiFallback) ||
      !/default_type\s+application\/json\s*;/.test(apiFallback)
    ) {
      problems.push(
        `${name}: 缺 location ^~ /api/ 兜底 404 JSON —— /api/* 未匹配（尾斜杠等）会落根路径 302 /admin/`
      );
    }
    if (
      !/location\s+~\s+"\^\/\(\?!api\(\/\|\$\)\|actuator\(\/\|\$\)\)\(\?i:api\|actuator\)/.test(
        text
      )
    ) {
      problems.push(
        `${name}: 缺大小写变体（/API/、/Actuator/）404 JSON 正则 location —— 大小写路由口径不一致`
      );
    }
    for (const key of ['/api/v2/', '= /actuator/health']) {
      const body = locationBlock(lines, key);
      if (body === null || !body.includes('%(2f|5c)')) {
        problems.push(
          `${name}: location ${key} 缺双斜杠/%2f/%5c 非规范路径拦截 —— 原始请求行进 Tomcat 默认错误页`
        );
      }
    }
    if (!(/etag\s+off\s*;/.test(text) || /proxy_hide_header\s+ETag\s*;/.test(text))) {
      problems.push(
        `${name}: /admin/ no-store 面未摘 ETag 验证器（etag off / proxy_hide_header ETag）—— 304 与 no-store 打架`
      );
    }

    // ⑱ auth 更长前缀自带非规范拦截 + 裸 /internal 封堵 + assets 补 COOP
    const authBody = locationBlock(lines, '/api/v2/auth/');
    if (authBody !== null && !authBody.includes('%(2f|5c)')) {
      problems.push(
        `${name}: location /api/v2/auth/ 缺双斜杠/%2f/%5c 非规范路径拦截 —— 更长前缀优先命中，/api/v2/ 内的拦截管不到它，非规范登录路径原样进 Tomcat`
      );
    }
    const internalBare = locationBlock(lines, '= /internal');
    if (
      internalBare === null ||
      !/return\s+403\s+'/.test(internalBare) ||
      !/default_type\s+application\/json\s*;/.test(internalBare)
    ) {
      problems.push(
        `${name}: 缺 location = /internal 的 403 JSON —— 裸 /internal 会落根路径 302 /admin/，与 /internal/ 口径不一致`
      );
    }
    const assetsBody = locationBlock(lines, '~* ^/admin/assets/');
    if (assetsBody !== null && !/add_header\s+Cross-Origin-Opener-Policy\s+/.test(assetsBody)) {
      problems.push(
        `${name}: assets location 缺 COOP —— location 内 add_header 吞掉 server 级头，assets 面无 COOP`
      );
    }

    // ⑬⑱ devops 监控入口必须带网关 Basic + 限流（见文件头）
    for (const key of ['/devops/grafana/', '/devops/prometheus/']) {
      const body = locationBlock(lines, key);
      if (body !== null && !/limit_req\s+zone=/.test(body)) {
        problems.push(
          `${name}: location ${key} 缺 limit_req —— Basic 共享口令面无限流，可单 IP 在线爆破`
        );
      }
      if (body !== null && !(/auth_basic\s/.test(body) && /auth_basic_user_file\s/.test(body))) {
        problems.push(
          `${name}: location ${key} 缺 auth_basic/auth_basic_user_file —— Grafana 匿名 Viewer/Prometheus 无鉴权，监控面公网裸奔`
        );
      }
    }

    const zones = limitZoneSet(lines);
    if (zones.length) zoneSets.push({ name, zones });
  }

  // 跨文件一致性
  const uniqSizes = [...new Set(sizes.map((s) => s.size))];
  if (uniqSizes.length > 1) {
    problems.push(
      `client_max_body_size 三份取值不一致：${sizes.map((s) => `${s.name}=${s.size}`).join('，')}` +
        ' —— 上传在某个入口会莫名 413'
    );
  }
  const uniqLog = [...new Set(logFormats.map((l) => l.lf))];
  if (uniqLog.length > 1) {
    problems.push(
      'log_format ws_noargs 定义体不一致（名字相同但格式漂移）：' +
        logFormats.map((l) => `${l.name}=«${l.lf}»`).join('，') +
        ' —— 若有人把 $uri 改回 $request，token 就重新落盘了'
    );
  }
  const uniqZones = [...new Set(zoneSets.map((z) => z.zones.join('|')))];
  if (uniqZones.length > 1) {
    problems.push(
      'limit_req_zone 集合不一致：' +
        zoneSets.map((z) => `${z.name}=[${z.zones.join(',')}]`).join('，') +
        ' —— 只改一份会造出定义无引用的死 zone，或引用未定义的 zone（nginx 起不来）'
    );
  }

  // ⑨ 宿主 TLS 层 conf（结构不同、不进 FILES 同源比对，只钉 info 封堵）
  if (extras.hostSrc != null) {
    const hostLines = stripComments(extras.hostSrc);
    const hostBody = locationBlock(hostLines, '= /actuator/info');
    if (
      hostBody === null ||
      !/return\s+403\s+'/.test(hostBody) ||
      !/default_type\s+application\/json\s*;/.test(hostBody)
    ) {
      problems.push(
        'host-nginx conf: 缺 `location = /actuator/info` 的 403 JSON 封堵 —— 公网入口未封 info 或回落 HTML 错误页'
      );
    }
    // ⑪ CSP 分阶段：server 级 Report-Only（其余路径观察）+ /admin/ 强制，策略串同源
    const hostText = hostLines.map((l) => l.text).join('\n');
    const reportOnly = hostText.match(
      /add_header\s+Content-Security-Policy-Report-Only\s+"([^"]+)"/
    )?.[1];
    const adminBody = locationBlock(hostLines, '/admin/');
    const enforced = adminBody?.match(/add_header\s+Content-Security-Policy\s+"([^"]+)"/)?.[1];
    if (!reportOnly) {
      problems.push(
        'host-nginx conf: 缺 server 级 Content-Security-Policy-Report-Only —— 非 admin 路径无 CSP 观察'
      );
    }
    if (!enforced) {
      problems.push(
        'host-nginx conf: /admin/ 缺强制 Content-Security-Policy —— admin 未进入强制阶段'
      );
    }
    if (reportOnly && enforced && reportOnly !== enforced) {
      problems.push(
        'host-nginx conf: Report-Only 与 /admin/ 强制的 CSP 策略串不一致 —— 两处漂移，观察口径与强制口径脱节'
      );
    }
    // ⑰ 宿主全站最小强制 CSP：与 Report-Only 并存，错误页/API HTML 不再裸奔
    const minimalEnforced = hostText.match(
      /add_header\s+Content-Security-Policy\s+"(frame-ancestors[^\"]*)"/
    )?.[1];
    if (
      !minimalEnforced ||
      !minimalEnforced.includes("frame-ancestors 'self'") ||
      !minimalEnforced.includes("object-src 'none'")
    ) {
      problems.push(
        "host-nginx conf: 缺全站最小强制 CSP（frame-ancestors 'self'; object-src 'none'）—— /admin/ 外只有 Report-Only"
      );
    }
    // ⑱ 宿主接线：WS 日志脱敏 / body 上限同口径 / 安全头去重 / 长超时收口
    const wsLogFormat = hostText.match(/log_format\s+cabinet_ws_noargs\s+([\s\S]*?);/)?.[1];
    if (!wsLogFormat || /\$request_uri|\$args|\$request\b/.test(wsLogFormat)) {
      problems.push(
        'host-nginx conf: 缺 cabinet_ws_noargs 无 args 日志格式（或格式含 $request_uri/$args）—— 设备 WS token 在 query，默认 combined 会把长效凭证明文落盘'
      );
    }
    if (!/access_log\s+\S+\s+cabinet_ws_noargs\s+if=/.test(hostText)) {
      problems.push(
        'host-nginx conf: 缺 access_log ... cabinet_ws_noargs if= —— WS 请求仍走默认 combined 落 token'
      );
    }
    if (!/client_max_body_size\s+52m\s*;/.test(hostText)) {
      problems.push(
        'host-nginx conf: client_max_body_size 不是 52m —— 与容器网关三份 conf 脱节，超限请求在容器层才 413'
      );
    }
    for (const h of [
      'X-Content-Type-Options',
      'X-Frame-Options',
      'Referrer-Policy',
      'Permissions-Policy',
      'Cross-Origin-Opener-Policy'
    ]) {
      if (!new RegExp(`proxy_hide_header\\s+${h}\\s*;`).test(hostText)) {
        problems.push(
          `host-nginx conf: 缺 proxy_hide_header ${h} —— 容器层与宿主层同名安全头双份下发`
        );
      }
    }
    const longTimeouts = hostText.match(/proxy_read_timeout\s+3600s\s*;/g) ?? [];
    if (longTimeouts.length !== 1 || !/location\s+\/websocket\/device\//.test(hostText)) {
      problems.push(
        'host-nginx conf: proxy_read_timeout 3600s 不是恰好一处（WS 专属 location）—— 普通 API/静态面慢连接长占宿主连接槽'
      );
    }
    for (const [label, policy] of [
      ['Report-Only', reportOnly],
      ['/admin/ 强制', enforced]
    ]) {
      if (!policy) continue;
      if (!policy.includes('report-uri /api/csp-report')) {
        problems.push(
          `host-nginx conf: ${label} CSP 缺 report-uri /api/csp-report —— 违规上报无落点`
        );
      }
      if (!/script-src[^;]*https:\/\/webapi\.amap\.com/.test(policy)) {
        problems.push(
          `host-nginx conf: ${label} CSP script-src 未放行 webapi.amap.com —— 大屏高德地图被拦`
        );
      }
      if (!/media-src[^;]*https:/.test(policy)) {
        problems.push(`host-nginx conf: ${label} CSP 缺 media-src https: —— 外部签名录像被拦`);
      }
    }
  }
  // ⑩ trade-service 服务层不暴露 info（网关只是第二道）
  if (extras.tradeYmlSrc != null) {
    const m = extras.tradeYmlSrc.match(/exposure:\s*\n\s*include:\s*([^\n#]+)/);
    if (!m) {
      problems.push(
        'trade application.yml: 未找到 management exposure include —— 判据失效须人工核（fail-loud）'
      );
    } else {
      const included = m[1]
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
      if (!included.includes('health')) {
        problems.push(
          `trade application.yml: actuator include=[${included}] 缺 health —— 探活会被误杀`
        );
      }
      if (included.includes('info') || included.includes('*')) {
        problems.push(
          `trade application.yml: actuator include=[${included}] 含 info/* —— 服务层暴露指纹面`
        );
      }
    }
  }

  return { problems, ok: problems.length === 0 };
}

// ── 自测 ────────────────────────────────────────────────────────────────
const BASE = `limit_req_zone $binary_remote_addr zone=api_ratelimit:10m rate=30r/s;
limit_req_zone $binary_remote_addr zone=auth_ratelimit:10m rate=5r/s;
set_real_ip_from 127.0.0.1;
set_real_ip_from 10.0.0.0/8;
set_real_ip_from 172.16.0.0/12;
set_real_ip_from 192.168.0.0/16;
real_ip_header X-Forwarded-For;
real_ip_recursive on;
log_format ws_noargs '$remote_addr [$time_local] '
                     '"$request_method $uri" $status';
map $status $admin_assets_cache_control {
    200     "public, max-age=31536000, immutable";
    default "no-store";
}

server {
    listen 80;
    client_max_body_size 20m;
    server_tokens off;
    absolute_redirect off;
    gzip on;
    add_header X-Content-Type-Options "nosniff" always;
    add_header X-Frame-Options "SAMEORIGIN" always;
    add_header Referrer-Policy "strict-origin-when-cross-origin" always;
    add_header Permissions-Policy "camera=(self), microphone=(), geolocation=(self)" always;
    add_header Cross-Origin-Opener-Policy "same-origin-allow-popups" always;
    merge_slashes on;
    error_page 405 = @method_not_allowed;
    if ($request_method ~ ^(TRACE|CONNECT)$) { return 405; }
    location @method_not_allowed {
        default_type application/json;
        return 405 '{"code":405,"message":"method not allowed"}';
    }
    location ~ "^/(?!api(/|$)|actuator(/|$))(?i:api|actuator)(/|$)" {
        default_type application/json;
        return 404 '{"code":404,"message":"not found"}';
    }
    location ^~ /api/ {
        default_type application/json;
        return 404 '{"code":404,"message":"not found"}';
    }
    location /api/v2/ {
        if ($request_uri ~* "^/[^?]*//|^/[^?]*%(2f|5c)") { return 404 '{"code":404,"message":"not found"}'; }
        proxy_pass http://x;
    }
    location /api/v2/auth/ {
        if ($request_uri ~* "^/[^?]*//|^/[^?]*%(2f|5c)") { return 404 '{"code":404,"message":"not found"}'; }
        proxy_pass http://x;
    }
    location = /internal {
        default_type application/json;
        return 403 '{"code":403,"message":"forbidden"}';
    }
    location = /admin/index.html {
        etag off;
        add_header Cache-Control "no-store" always;
        try_files $uri =404;
    }
    location ~* ^/admin/assets/ {
        add_header Cache-Control $admin_assets_cache_control always;
        add_header Cross-Origin-Opener-Policy "same-origin-allow-popups" always;
        try_files $uri =404;
    }
    location = /api/csp-report {
        limit_req zone=auth_ratelimit burst=20 nodelay;
        client_max_body_size 16k;
        proxy_pass http://x;
    }
    location /o/ {
        limit_req zone=api_ratelimit burst=50 nodelay;
        proxy_pass http://x;
    }
    location = /api/client-errors {
        limit_req zone=auth_ratelimit burst=20 nodelay;
        client_max_body_size 64k;
        proxy_pass http://x;
    }
    location = /actuator/health {
        if ($request_uri ~* "^/[^?]*//|^/[^?]*%(2f|5c)") { return 404 '{"code":404,"message":"not found"}'; }
        limit_req zone=api_ratelimit burst=50 nodelay;
        proxy_pass http://x;
    }
    location = /actuator/info {
        default_type application/json;
        return 403 '{"code":403,"message":"forbidden"}';
    }
    location ^~ /actuator/ {
        default_type application/json;
        return 403 '{"code":403,"message":"forbidden"}';
    }
    location /websocket/device/ {
        access_log /var/log/nginx/access.log ws_noargs;
        proxy_pass http://x$uri$is_args$args;
    }
    location ^~ /websocket {
        default_type application/json;
        return 404 '{"code":404,"message":"not found"}';
    }
}
`;
const HOST_CSP =
  "default-src 'self'; script-src 'self' https://webapi.amap.com; " +
  "media-src 'self' https:; report-uri /api/csp-report";
const HOST_OK =
  'log_format cabinet_ws_noargs \'$remote_addr "$request_method $uri" $status\';\n' +
  'server {\n' +
  '    client_max_body_size 52m;\n' +
  '    access_log /var/log/nginx/access.log cabinet_ws_noargs if=$cabinet_ws_device;\n' +
  '    proxy_hide_header X-Content-Type-Options;\n' +
  '    proxy_hide_header X-Frame-Options;\n' +
  '    proxy_hide_header Referrer-Policy;\n' +
  '    proxy_hide_header Permissions-Policy;\n' +
  '    proxy_hide_header Cross-Origin-Opener-Policy;\n' +
  '    location /websocket/device/ {\n        proxy_pass http://x;\n' +
  '        proxy_read_timeout 3600s;\n    }\n' +
  `    add_header Content-Security-Policy-Report-Only "${HOST_CSP}" always;\n` +
  "    add_header Content-Security-Policy \"frame-ancestors 'self'; object-src 'none'; base-uri 'self'\" always;\n" +
  '    location = /actuator/info {\n        default_type application/json;\n' +
  '        return 403 \'{"code":403,"message":"forbidden"}\';\n    }\n' +
  '    location /admin/ {\n        proxy_pass http://x;\n' +
  `        add_header Content-Security-Policy "${HOST_CSP}" always;\n    }\n}\n`;
const YML_OK =
  'management:\n  endpoints:\n    web:\n      exposure:\n        include: health,prometheus\n';

function selfTest() {
  const cases = [
    {
      desc: '三份完全一致 → 绿',
      srcs: [BASE, BASE, BASE],
      expect: true
    },
    {
      desc: '某份缺 server_tokens off → 红',
      srcs: [BASE, BASE.replace('    server_tokens off;\n', ''), BASE],
      expect: false
    },
    {
      desc: '某份缺 gzip on → 红',
      srcs: [BASE, BASE.replace('    gzip on;\n', ''), BASE],
      expect: false
    },
    {
      desc: '安全头只在 location 内、server 级缺失 → 红（继承会被吞）',
      srcs: [
        BASE.replace('    add_header X-Frame-Options "SAMEORIGIN" always;\n', '').replace(
          '    location /websocket/device/ {',
          '    location /websocket/device/ {\n        add_header X-Frame-Options "SAMEORIGIN" always;'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '有 /websocket/device/ 但没覆盖 access_log → 红（token 落盘）',
      srcs: [
        BASE.replace('        access_log /var/log/nginx/access.log ws_noargs;\n', ''),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: 'ws_noargs 格式漂移（$uri 改回 $request）→ 红',
      srcs: [
        BASE.replace('"$request_method $uri" $status', '"$request_method $request" $status'),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: 'client_max_body_size 不一致 → 红',
      srcs: [BASE, BASE.replace('client_max_body_size 20m', 'client_max_body_size 5m'), BASE],
      expect: false
    },
    {
      desc: '某份缺一个 ratelimit zone → 红',
      srcs: [
        BASE.replace('limit_req_zone $binary_remote_addr zone=auth_ratelimit:10m rate=5r/s;\n', ''),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '文件没有 /websocket/device/（开发直连版）→ 不要求 ws_noargs 覆盖，仍绿',
      srcs: [
        BASE.replace(/    location \/websocket\/device\/ \{[\s\S]*?\n    \}\n/, ''),
        BASE,
        BASE
      ],
      expect: true
    },
    {
      desc: '某份缺 absolute_redirect off → 红（根路径 302 跳明文）',
      srcs: [BASE.replace('    absolute_redirect off;\n', ''), BASE, BASE],
      expect: false
    },
    {
      desc: '某份 actuator/info 改成 proxy → 红',
      srcs: [
        BASE.replace(
          'location = /actuator/info {\n        default_type application/json;\n        return 403 \'{"code":403,"message":"forbidden"}\';',
          'location = /actuator/info {\n        proxy_pass http://x;'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '某份缺 ^~ /actuator/ 403 → 红（其余端点外泄）',
      srcs: [
        BASE.replace(
          '    location ^~ /actuator/ {\n        default_type application/json;\n        return 403 \'{"code":403,"message":"forbidden"}\';\n    }\n',
          ''
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '某份 health 不 proxy → 红（探活误杀）',
      srcs: [
        BASE.replace(
          'limit_req zone=api_ratelimit burst=50 nodelay;\n        proxy_pass http://x;\n    }\n    location = /actuator/info',
          'return 403;\n    }\n    location = /actuator/info'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '宿主 conf 未封 info → 红',
      srcs: [BASE, BASE, BASE],
      extras: {
        hostSrc: 'server {\n    location / { proxy_pass http://x; }\n}\n',
        tradeYmlSrc: YML_OK
      },
      expect: false
    },
    {
      desc: 'trade yml include 含 info → 红',
      srcs: [BASE, BASE, BASE],
      extras: {
        hostSrc: HOST_OK,
        tradeYmlSrc: YML_OK.replace('health,prometheus', 'health,info,prometheus')
      },
      expect: false
    },
    {
      desc: 'trade yml include 缺 health → 红',
      srcs: [BASE, BASE, BASE],
      extras: { hostSrc: HOST_OK, tradeYmlSrc: YML_OK.replace('health,prometheus', 'prometheus') },
      expect: false
    },
    {
      desc: '某份网关缺 /api/csp-report location → 红（上报全丢）',
      srcs: [
        BASE.replace(
          '    location = /api/csp-report {\n        limit_req zone=auth_ratelimit burst=20 nodelay;\n        client_max_body_size 16k;\n        proxy_pass http://x;\n    }\n',
          ''
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '某份网关缺 /api/client-errors location → 红（前端异常上报全丢）',
      srcs: [
        BASE.replace(
          '    location = /api/client-errors {\n        limit_req zone=auth_ratelimit burst=20 nodelay;\n        client_max_body_size 64k;\n        proxy_pass http://x;\n    }\n',
          ''
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '某份 /api/client-errors 缺 64k body 上限 → 红（与后端硬上限脱节）',
      srcs: [BASE.replace('        client_max_body_size 64k;\n', ''), BASE, BASE],
      expect: false
    },
    {
      desc: '某份 /api/csp-report 缺 16k body 上限 → 红（继承 server 级大 body）',
      srcs: [BASE.replace('        client_max_body_size 16k;\n', ''), BASE, BASE],
      expect: false
    },
    {
      desc: '某份 /o/ 缺 api 档限流 → 红（免登录落地页可刷爆）',
      srcs: [
        BASE.replace(
          '    location /o/ {\n        limit_req zone=api_ratelimit burst=50 nodelay;\n',
          '    location /o/ {\n'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '某份 health 缺 api 档限流 → 红（免登录探活可刷爆）',
      srcs: [
        BASE.replace(
          '        limit_req zone=api_ratelimit burst=50 nodelay;\n        proxy_pass http://x;\n    }\n    location = /actuator/info',
          '        proxy_pass http://x;\n    }\n    location = /actuator/info'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '某份缺 real_ip 还原 → 红（限流按桥接 IP 全站共享）',
      srcs: [BASE.replace('real_ip_recursive on;\n', ''), BASE, BASE],
      expect: false
    },
    {
      desc: '宿主 /admin/ 强制策略与 Report-Only 漂移 → 红',
      srcs: [BASE, BASE, BASE],
      extras: {
        hostSrc: HOST_OK.replace(
          `add_header Content-Security-Policy "${HOST_CSP}"`,
          'add_header Content-Security-Policy "default-src \'self\'"'
        ),
        tradeYmlSrc: YML_OK
      },
      expect: false
    },
    {
      desc: 'devops grafana location 缺 auth_basic → 红（监控面裸奔）',
      srcs: [
        BASE.replace(
          '    location /websocket/device/ {',
          '    location /devops/grafana/ {\n        proxy_pass http://x;\n    }\n    location /websocket/device/ {'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '宿主 CSP 缺 report-uri → 红（观察变盲）',
      srcs: [BASE, BASE, BASE],
      extras: {
        hostSrc: HOST_OK.replaceAll('; report-uri /api/csp-report', ''),
        tradeYmlSrc: YML_OK
      },
      expect: false
    },
    {
      desc: 'assets 回退 public,immutable always → 红（404 强缓存一年）',
      srcs: [
        BASE.replace(
          'add_header Cache-Control $admin_assets_cache_control always;',
          'add_header Cache-Control "public, immutable" always;'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: 'websocket 回退裸 /websocket/ 前缀透传 → 红（任意子路径穿透后端）',
      srcs: [BASE.replace('location /websocket/device/ {', 'location /websocket/ {'), BASE, BASE],
      expect: false
    },
    {
      desc: 'actuator 封堵回退裸 return 403（HTML 错误页）→ 红',
      srcs: [
        BASE.replace(
          'location = /actuator/info {\n        default_type application/json;\n        return 403 \'{"code":403,"message":"forbidden"}\';',
          'location = /actuator/info {\n        return 403;'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '静态 SPA 回落缺文件型守卫 → 红（缺失 json 回落 200 index）',
      srcs: [
        BASE.replace(
          '    location /websocket/device/ {',
          '    location /admin/ {\n        try_files $uri $uri/ /admin/index.html;\n    }\n' +
            '    location /websocket/device/' +
            ' {'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '静态 SPA 回落带文件型守卫 → 绿',
      srcs: [
        BASE.replace(
          '    location /websocket/device/ {',
          '    location ~* ^/admin/.*\\.(json|ico|txt)$ {\n        try_files $uri =404;\n    }\n' +
            '    location /admin/ {\n        try_files $uri $uri/ /admin/index.html;\n    }\n' +
            '    location /websocket/device/' +
            ' {'
        ),
        BASE,
        BASE
      ],
      expect: true
    },
    {
      desc: '某份缺 TRACE 拒绝 → 红',
      srcs: [BASE.replace('TRACE|CONNECT', 'TRACEONLY'), BASE, BASE],
      expect: false
    },
    {
      desc: '某份缺 api 兜底 404 → 红',
      srcs: [BASE.replace('location ^~ /api/', 'location ^~ /api-old/'), BASE, BASE],
      expect: false
    },
    {
      desc: '宿主缺全站最小强制 CSP → 红',
      srcs: [BASE, BASE, BASE],
      extras: { hostSrc: HOST_OK.replace('object-src', 'object-src-x'), tradeYmlSrc: YML_OK },
      expect: false
    },
    {
      desc: 'server 级缺 Permissions-Policy → 红',
      srcs: [
        BASE.replace(
          '    add_header Permissions-Policy "camera=(self), microphone=(), geolocation=(self)" always;\n',
          ''
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: 'auth location 缺非规范拦截 → 红（更长前缀绕过 /api/v2/ 拦截）',
      srcs: [
        BASE.replace(
          '    location /api/v2/auth/ {\n        if ($request_uri ~* "^/[^?]*//|^/[^?]*%(2f|5c)")',
          '    location /api/v2/auth/ {\n        if ($request_uri ~* "^/[^?]*//")'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: 'devops grafana 缺 limit_req → 红（Basic 面可爆破）',
      srcs: [
        BASE.replace(
          '    location /websocket/device/ {',
          '    location /devops/grafana/ {\n        auth_basic "x";\n' +
            '        auth_basic_user_file /etc/nginx/grafana.htpasswd;\n' +
            '        proxy_pass http://x;\n    }\n    location /websocket/device/ {'
        ),
        BASE,
        BASE
      ],
      expect: false
    },
    {
      desc: '宿主缺 WS 无 args 日志 → 红（token 经宿主 combined 落盘）',
      srcs: [BASE, BASE, BASE],
      extras: {
        hostSrc: HOST_OK.replace('cabinet_ws_noargs if=', 'combined if='),
        tradeYmlSrc: YML_OK
      },
      expect: false
    },
    {
      desc: '宿主 3600s 超时多于一处 → 红（慢连接长占）',
      srcs: [BASE, BASE, BASE],
      extras: {
        hostSrc: HOST_OK.replace(
          '    location /admin/ {',
          '    location / {\n        proxy_read_timeout 3600s;\n    }\n    location /admin/ {'
        ),
        tradeYmlSrc: YML_OK
      },
      expect: false
    }
  ];

  let failed = 0;
  for (const [i, c] of cases.entries()) {
    const names = FILES.slice(0, c.srcs.length);
    const r = validate(
      c.srcs.map((src, k) => ({ name: names[k], src })),
      c.extras ?? { hostSrc: HOST_OK, tradeYmlSrc: YML_OK }
    );
    const pass = r.ok === c.expect;
    console.log(`${pass ? 'ok  ' : 'FAIL'} 用例 ${i + 1}：${c.desc}`);
    if (!pass) {
      failed += 1;
      console.log(`      期望 ok=${c.expect}，实得 ok=${r.ok}`);
      r.problems.forEach((p) => console.log(`      · ${p}`));
    }
  }
  if (failed) {
    console.error(`\n自测失败 ${failed}/${cases.length}`);
    process.exit(1);
  }
  console.log(`\n自测通过 ${cases.length}/${cases.length}`);
}

// ── 主流程 ──────────────────────────────────────────────────────────────
const invokedDirectly =
  process.argv[1] &&
  import.meta.url === new URL(`file://${process.argv[1].replace(/\\/g, '/')}`).href;

if (invokedDirectly) {
  if (process.argv.includes('--self-test')) {
    selfTest();
  } else {
    const sources = FILES.map((name) => ({
      name,
      src: readFileSync(join(GATEWAY_DIR, name), 'utf8')
    }));
    const { problems, ok } = validate(sources, {
      hostSrc: readFileSync(join(GATEWAY_DIR, 'host-nginx-cabinet.easygovm.com.conf'), 'utf8'),
      tradeYmlSrc: readFileSync(
        join(ROOT, 'services', 'trade-service', 'src', 'main', 'resources', 'application.yml'),
        'utf8'
      )
    });
    const zones = sources
      .map((s) => `${s.name}=${limitZoneSet(stripComments(s.src)).length}`)
      .join(' ');
    console.log(`检查 infra/gateway/{${FILES.join(',')}}（zone 数 ${zones}）`);
    if (ok) {
      console.log(
        '网关配置同源检查通过：server_tokens / gzip / 安全头（含 Permissions-Policy）/ body_size / ws_noargs 与 websocket 收口 / zone / absolute_redirect / actuator JSON 封堵 / assets 缓存分流 / csp-report / client-errors 上报落点全部一致'
      );
    } else {
      console.error(`\n发现 ${problems.length} 处不一致：`);
      problems.forEach((p) => console.error(`  · ${p}`));
      process.exit(1);
    }
  }
}
