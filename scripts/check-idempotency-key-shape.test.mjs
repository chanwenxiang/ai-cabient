/**
 * 防绕过自测：`check-idempotency-key-shape` 必须**会红**（明文拼接 / 未登记工厂 / 登记漂移）
 * 且**不假红**（定长构造、显式截断、注释与字符串里的旧写法、同名透传）。
 * Run: node scripts/check-idempotency-key-shape.test.mjs
 *
 * 为什么必须有这个文件：MA-616 的教训是「键长度不可控 ⇒ 每天必失败且零告警」，
 * 而判据一旦退化成「看不见」，门禁只会安静地绿。所以红路径与防假红路径都要钉住。
 *
 * 沙箱纪律：红路径全部用内存夹具喂纯判据 `judge(sites, sourceOf)`，**不往真实树写探针**；
 * 最后一条才读真实登记表 + 真实源文件，用来钉住「当前树绿」。
 */
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { judge, loadRegistry, maskSource } from './check-idempotency-key-shape.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-idempotency-key-shape.test]';
const FILE = 'services/trade-service/src/main/java/com/aicabinet/trade/service/Demo.java';

let failures = 0;
function check(name, cond, extra = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failures++;
    console.error(`  RED  ${name}${extra ? ` —— ${extra}` : ''}`);
  }
}

const site = (over = {}) => ({
  file: FILE,
  identifier: 'clientMsgId',
  allowed: ['buildClientMsgId('],
  why: '自测夹具',
  ...over
});

/** 用内存夹具跑判据。 */
function run(source, over) {
  const s = site(over);
  return judge([s], (f) => (f === s.file ? { ok: true, source } : { ok: false, error: 'ENOENT' }));
}

const GOOD = `package com.aicabinet.trade.service;

public class Demo {
    static String buildClientMsgId(String merchantId, String channel, String openId, String bizId) {
        String seed = String.join("|", merchantId, channel, openId, bizId);
        String id = "mdr:" + bizId + ":" + sha256Hex(seed).substring(0, 32);
        return id.length() <= 64 ? id : id.substring(0, 64);
    }

    void deliver(Report report, String channel, String openId, Long userId) {
        // CB-100：幂等键带 openid、不带 user_id
        String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());
        saveLog(userId, report, channel, clientMsgId, "SENT");
    }

    private void saveLog(Long userId, Report report, String channel, String clientMsgId, String status) {
        NotificationLog entry = new NotificationLog();
        entry.setClientMsgId(clientMsgId);
        repository.insert(entry);
    }
}
`;

// ── ① 合规构造绿 ─────────────────────────────────────────────────────────
{
  const r = run(GOOD);
  check('合规构造（buildClientMsgId + setter 透传）⇒ 绿', r.ok, JSON.stringify(r.problems));
  check(
    '合规构造：赋值点被数到（声明 1 + setter 1）',
    r.checked[0]?.assignments === 2,
    String(r.checked[0]?.assignments)
  );
}

// ── ② 明文拼接红，且指出文件与标识符 ─────────────────────────────────────
{
  const bad = GOOD.replace(
    'String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());',
    'String clientMsgId = "merchant-daily-report:" + report.merchantId() + ":" + openId + ":" + report.bizId();'
  );
  const r = run(bad);
  check('MA-616 明文拼接 ⇒ 红', !r.ok);
  const p = r.problems[0] || {};
  check('红信息指出文件', p.file === FILE, p.file);
  check('红信息指出标识符', p.identifier === 'clientMsgId', p.identifier);
  check('红信息指出行号', p.line > 0, String(p.line));
  check('红信息说明是明文拼接', /明文拼接/.test(p.reason || ''), p.reason);
}

// ── ③ 登记漂移红 ─────────────────────────────────────────────────────────
{
  const r = run(`package com.aicabinet.trade.service;
public class Demo {
    void f() { log.info("no key here"); }
}
`);
  check(
    '文件里找不到任何赋值点 ⇒ 红（登记漂移）',
    !r.ok && /登记漂移/.test(r.problems[0]?.reason || ''),
    JSON.stringify(r.problems)
  );
}

// ── ④ 未登记的工厂方法红 / 显式截断绿 ────────────────────────────────────
{
  const r = run(
    GOOD.replace(
      'String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());',
      'String clientMsgId = makeClientMsgId(report, openId);'
    )
  );
  check(
    '未登记的工厂方法 ⇒ 红',
    !r.ok && /未登记的工厂方法/.test(r.problems[0]?.reason || ''),
    JSON.stringify(r.problems)
  );

  const ok = run(
    GOOD.replace(
      'String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());',
      'String clientMsgId = sha256Hex(seed).substring(0, 32);'
    )
  );
  check('显式截断（sha256 + substring）⇒ 绿', ok.ok, JSON.stringify(ok.problems));
}

// ── ⑤ 防假红：注释 / 字符串里的旧写法不算赋值 ────────────────────────────
{
  const src = `package com.aicabinet.trade.service;
public class Demo {
    /**
     * 旧键 {@code "merchant-daily-report:" + merchantId + ":" + openId} 曾超 varchar(64)。
     */
    void f(String merchantId, String openId) {
        // String clientMsgId = "merchant-daily-report:" + merchantId + ":" + openId;
        log.info("clientMsgId={}", "merchant-daily-report:" + merchantId);
        String clientMsgId = buildClientMsgId(merchantId, "WECHAT_OFFICIAL", openId, "2026-12-12");
        entry.setClientMsgId(clientMsgId);
    }
}
`;
  const r = run(src);
  check('注释与字符串里的明文拼接不误报 ⇒ 绿', r.ok, JSON.stringify(r.problems));
  check(
    'maskSource 把注释/字面量内容换成空格且长度不变',
    maskSource(src).length === src.length && !maskSource(src).includes('merchant-daily-report:" +')
  );
}

// ── ⑥ setter 直接拼 ⇒ 红；`+=` 累加 ⇒ 红 ────────────────────────────────
{
  const r = run(
    GOOD.replace(
      'entry.setClientMsgId(clientMsgId);',
      'entry.setClientMsgId("mdr:" + merchantId + ":" + openId);'
    )
  );
  check(
    'setter 实参明文拼接 ⇒ 红',
    !r.ok && /明文拼接/.test(r.problems[0]?.reason || ''),
    JSON.stringify(r.problems)
  );

  const acc = run(
    GOOD.replace(
      'entry.setClientMsgId(clientMsgId);',
      'clientMsgId += ":" + openId;\n        entry.setClientMsgId(clientMsgId);'
    )
  );
  check(
    '`+=` 累加拼接 ⇒ 红',
    !acc.ok && /累加拼接/.test(acc.problems[0]?.reason || ''),
    JSON.stringify(acc.problems)
  );
}

// ── ⑦ 三元：登记构造 + 透传绿；任一支明文拼接红 ─────────────────────────
{
  const ok = run(
    GOOD.replace(
      'String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());',
      'String clientMsgId = flag ? buildClientMsgId(a, b, c, d) : requestedClientMsgId;'
    )
  );
  check('三元：登记构造 + 变量透传 ⇒ 绿', ok.ok, JSON.stringify(ok.problems));

  const bad = run(
    GOOD.replace(
      'String clientMsgId = buildClientMsgId(report.merchantId(), channel, openId, report.bizId());',
      'String clientMsgId = flag ? buildClientMsgId(a, b, c, d) : "x:" + requestedClientMsgId;'
    )
  );
  check('三元：任一分支明文拼接 ⇒ 红', !bad.ok, JSON.stringify(bad.problems));
}

// ── ⑧ fail-closed：读不到文件 / 登记表不合法 / 登记表空 ──────────────────
{
  const r = judge([site()], () => ({ ok: false, error: 'ENOENT' }));
  check(
    '读不到源文件 ⇒ 红（fail-closed）',
    !r.ok && /读不到源文件/.test(r.problems[0]?.reason || ''),
    JSON.stringify(r.problems)
  );

  const r2 = judge([site({ allowed: [] })], () => ({ ok: true, source: GOOD }));
  check(
    'allowed 为空 ⇒ 红（登记条目不合法）',
    !r2.ok && /不合法/.test(r2.problems[0]?.reason || ''),
    JSON.stringify(r2.problems)
  );

  const r3 = judge([site({ identifier: 'client-msg-id' })], () => ({ ok: true, source: GOOD }));
  check('identifier 非合法 Java 标识符 ⇒ 红', !r3.ok, JSON.stringify(r3.problems));

  const r4 = judge([site({ file: 'clients/admin-vue/src/utils/x.ts' })], () => ({
    ok: true,
    source: GOOD
  }));
  check('登记非 .java 文件 ⇒ 红（判据只管后端构造）', !r4.ok, JSON.stringify(r4.problems));

  const r5 = judge([], () => ({ ok: true, source: GOOD }));
  check('登记表为空 ⇒ 红（不允许静默放行）', !r5.ok, JSON.stringify(r5.problems));

  const r6 = judge([site()], () => ({
    ok: true,
    source: 'String clientMsgId = buildClientMsgId(a'
  }));
  check('语句未闭合、右值边界取不到 ⇒ 红（fail-closed）', !r6.ok, JSON.stringify(r6.problems));
}

// ── ⑨ 真实登记表 + 真实源文件 ⇒ 当前树绿 ────────────────────────────────
{
  const reg = loadRegistry(join(ROOT, 'scripts', 'idempotency-key-sites.json'));
  check(
    '真实登记表可读且非空',
    reg.ok && reg.sites.length >= 1,
    reg.error || String(reg.sites?.length)
  );
  if (reg.ok) {
    const r = judge(reg.sites, (file) => {
      try {
        return { ok: true, source: readFileSync(resolve(ROOT, file), 'utf8') };
      } catch (e) {
        return { ok: false, error: e.code || e.message };
      }
    });
    check(
      '当前树：登记的每个 site 都找得到赋值点',
      r.checked.length === reg.sites.length,
      JSON.stringify(r.problems)
    );
    check('当前树：全部受控（绿）', r.ok, JSON.stringify(r.problems, null, 2));
  }
}

// ── ⑩ loadRegistry：缺文件 / 非法 JSON / 空 sites ⇒ 不 ok ───────────────
{
  const dir = join(ROOT, '.tmp', `gate-selftest-idem-${process.pid}`);
  try {
    mkdirSync(dir, { recursive: true });
    check('登记表文件不存在 ⇒ 不 ok', loadRegistry(join(dir, 'missing.json')).ok === false);
    const badJson = join(dir, 'bad.json');
    writeFileSync(badJson, '{ "sites": [', 'utf8');
    check('登记表非法 JSON ⇒ 不 ok', loadRegistry(badJson).ok === false);
    const empty = join(dir, 'empty.json');
    writeFileSync(empty, '{"sites":[]}', 'utf8');
    check('登记表 sites 为空 ⇒ 不 ok', loadRegistry(empty).ok === false);
    const noSites = join(dir, 'no-sites.json');
    writeFileSync(noSites, '{"foo":1}', 'utf8');
    check('登记表缺 sites ⇒ 不 ok', loadRegistry(noSites).ok === false);
  } finally {
    try {
      rmSync(dir, { recursive: true, force: true });
    } catch (e) {
      console.warn(
        `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
      );
    }
  }
}

if (failures) {
  console.error(`${TAG} FAIL：${failures} 条用例未通过`);
  process.exit(1);
}
console.log(`${TAG} OK：全部用例通过`);
