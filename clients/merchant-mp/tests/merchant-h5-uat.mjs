/**
 * Merchant mini-program H5 — real browser UAT (Playwright)
 * Run: node tests/merchant-h5-uat.mjs
 * Requires: npm run dev:h5 (http://127.0.0.1:3001) + gateway/trade up
 *
 * Env overrides:
 *   MERCHANT_H5_URL    base URL (default http://127.0.0.1:3001)
 *   MERCHANT_PHONE     登录手机号（默认 13800138001）
 *   MERCHANT_PASSWORD  登录密码（默认 123456，若演示账号密码被重置请用环境变量覆盖）
 *   MERCHANT_DEMO_ORDER_ID  含购物录像的订单号（可选；未设则 UAT 自动从 API 探测）
 *   PW_CHANNEL         browser channel (default "chrome" = 系统 Chrome；可改 "chromium")
 *   PW_HEADED=1        有头模式，便于人工观察
 *
 * 说明：与消费者端 UAT 共用同一套交互策略（真实鼠标点击 + 键盘输入 + 路径导航），
 * 覆盖登录、工作台、Tab、经营工具、深层页面、退出登录、网络容错与控制台扫描。
 */
import { chromium } from 'playwright';
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const BASE = process.env.MERCHANT_H5_URL || 'http://127.0.0.1:3001';
const CHANNEL = process.env.PW_CHANNEL || 'chrome';
const HEADED = process.env.PW_HEADED === '1';
const OUT = path.resolve(__dirname, '../output/playwright');
const DEMO_PHONE = process.env.MERCHANT_PHONE || '13800138001';
const DEMO_PASSWORD = process.env.MERCHANT_PASSWORD || '123456';
/**
 * 含录像订单的**提示值**（仅作为探测首选，探测不到会自动遍历订单列表）。
 * 原默认 `1788233752744411094` 早就是死常量（全仓 Flyway 种子 0 命中、库里 0 行），
 * 留着只会误导；默认留空，需要时用 MERCHANT_DEMO_ORDER_ID 指定。
 */
const DEMO_ORDER_WITH_VIDEO = process.env.MERCHANT_DEMO_ORDER_ID || '';
/**
 * 演示柜机号（仅 M-10c 柜机详情用）。**默认留空 ⇒ 运行时从本商户柜机列表自动发现**。
 *
 * 历史坑：这里曾写死 `CAB-001`。它是 `V2__user_order_sku.sql:56` 播下的演示柜，生产侧
 * **早已删除**；硬编码在 CI 上碰巧能过，只因 `V15__merchant_revenue_split.sql:37` 会把
 * 无主柜机批量绑给 `MCH-DEFAULT`。而在被重建过的库里它是**孤儿空壳**
 * （实测 `device_info`：`CAB-001 | NULL merchant_id | 0 订单`）⇒ 商户端 `/settings` 403
 * ⇒ 页面「无权限执行此操作」，用例随环境红绿随机。
 * 仅当需要固定跑某台柜机时才用 `MERCHANT_DEVICE_ID` 覆盖。
 */
const DEMO_DEVICE_ID = process.env.MERCHANT_DEVICE_ID || '';
/**
 * 已结案争议工单号。**默认留空**，由用例从「本商家可见的争议列表」里探测一条 RESOLVED 工单。
 *
 * 原实现硬编码 `1788252219672817302`，演示库重建后该单号 0 行命中（`select count(*) from
 * dispute_ticket where ticket_id=...` = 0）→ 详情抽屉打不开 → 用例恒红，
 * 却一直计入 `UAT_MAX_FAIL_MERCHANT` 基线，白占一个失败额度。
 * 仅当需要固定某条工单时才用环境变量覆盖。
 */
const DEMO_DISPUTE_TICKET_BILLED = process.env.DEMO_DISPUTE_TICKET_BILLED || '';
/**
 * 已知失败基线（ratchet）：用例级失败数 ≤ 该值不算回归，超出则 exit 1。
 * 目的是让 CI 抓住「整轮崩溃」与「新增失败」；已知缺陷修复后请下调此值。
 */
const UAT_MAX_FAIL = Number(process.env.UAT_MAX_FAIL ?? 0);

fs.mkdirSync(OUT, { recursive: true });

const results = [];

function record(id, name, category, status, detail, evidence) {
  let normalized = status;
  if (status === true) normalized = 'PASS';
  else if (status === false) normalized = 'FAIL';
  results.push({
    id,
    name,
    category,
    status: normalized,
    detail,
    evidence,
    at: new Date().toISOString()
  });
  const mark = normalized === 'PASS' ? '✓' : normalized === 'FAIL' ? '✗' : '○';
  console.log(`${mark} [${category}] ${id} ${name} — ${String(detail).slice(0, 240)}`);
}

async function shot(page, name) {
  const file = path.join(OUT, `${name}.png`);
  try {
    await page.screenshot({ path: file });
    return file;
  } catch {
    return null;
  }
}

async function bodyText(page) {
  return page.evaluate(() => document.body?.innerText || '');
}

async function waitText(page, substr, timeout = 10000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    const t = await bodyText(page);
    if (t.includes(substr)) return t;
    await page.waitForTimeout(250);
  }
  return bodyText(page);
}

/** 真实鼠标点击：文本长度升序 → 元素类型（button 优先）→ 叶子优先；避开底部 Tab 误触 */
async function clickByText(page, text, { exact = false, timeout = 6000 } = {}) {
  const deadline = Date.now() + timeout;
  const tabBarGuardPx = 72;
  while (Date.now() < deadline) {
    const target = await page.evaluate(
      ({ text, exact, tabBarGuardPx }) => {
        const nodes = [
          ...document.querySelectorAll(
            'uni-text, uni-view, uni-button, button, span, div, a, text, view'
          )
        ];
        const tagRank = (t) => {
          if (t === 'UNI-BUTTON' || t === 'BUTTON') return 0;
          if (t === 'A') return 1;
          if (t === 'UNI-TEXT' || t === 'TEXT' || t === 'SPAN') return 2;
          return 3;
        };
        const clickableAncestor = (el) => {
          const selectors = '.ops-card, .quick-item, [role="button"], uni-button, button, a';
          return el.closest?.(selectors) || el;
        };
        const hits = nodes
          .map((e, i) => {
            const t = (e.innerText || e.textContent || '').trim();
            return {
              i,
              len: t.length,
              rank: tagRank(e.tagName),
              kids: e.children.length,
              match: exact ? t === text : t.includes(text)
            };
          })
          .filter((h) => h.match && h.len > 0)
          .sort((a, b) => a.len - b.len || a.rank - b.rank || a.kids - b.kids);
        if (!hits.length) return null;
        const el = clickableAncestor(nodes[hits[0].i]);
        el.scrollIntoView({ block: 'center', inline: 'nearest' });
        const r = el.getBoundingClientRect();
        if (r.width <= 0 || r.height <= 0) {
          el.click();
          return { clicked: true };
        }
        let y = r.top + r.height / 2;
        const maxY = window.innerHeight - tabBarGuardPx;
        if (y > maxY) y = Math.max(r.top + 8, maxY - 8);
        return { x: r.left + r.width / 2, y, scrolled: true };
      },
      { text, exact, tabBarGuardPx }
    );
    if (target === null) {
      await page.waitForTimeout(300);
      continue;
    }
    if (target.scrolled) await page.waitForTimeout(350);
    if (target.clicked) return true;
    await page.mouse.click(target.x, target.y);
    return true;
  }
  return false;
}

async function clickByTestId(page, testId) {
  const target = await page.evaluate((id) => {
    const el = document.querySelector(`[data-testid="${id}"]`);
    if (!el) return null;
    const r = el.getBoundingClientRect();
    if (r.width > 0 && r.height > 0) return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
    el.click();
    return { clicked: true };
  }, testId);
  if (target === null) return false;
  if (target.clicked) return true;
  await page.mouse.click(target.x, target.y);
  return true;
}

/**
 * 按 placeholder 文本定位 uni-input，真实键盘输入。
 * 注意：部分 uni-app H5 版本在键入时内部 ref 会滞后（DOM 值正确但提交值被截断），
 * 实测键入后需等待 uni-app 消化事件队列（约 500ms）；值已正确时直接跳过输入。
 */
async function fillPlaceholder(page, placeholder, value) {
  const uni = page
    .locator('uni-input')
    .filter({ has: page.locator('.uni-input-placeholder', { hasText: placeholder }) })
    .first();
  if ((await uni.count()) === 0) {
    const inputs = page.locator('uni-input input');
    const n = await inputs.count();
    for (let i = 0; i < n; i++) {
      if ((await inputs.nth(i).inputValue()) === value) return true;
    }
    return false;
  }
  const input = uni.locator('input').first();
  if ((await input.inputValue()) === value) return true;
  // 点击外层 uni-input（部分页面内层 input 高度为 0，点击外层同样能聚焦）
  await uni.click();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(value, { delay: 30 });
  // 等待 uni-app 完成内部 ref 同步，避免提交值被截断（竞态）
  await page.waitForTimeout(500);
  return (await input.inputValue()) === value;
}

/** 清空当前页面所有 uni-input 输入框（登录页仅手机号+密码，适配开发预填场景） */
async function clearInputs(page) {
  const inputs = page.locator('uni-input input');
  const n = await inputs.count();
  for (let i = 0; i < n; i++) {
    await inputs.nth(i).click();
    await page.keyboard.press('ControlOrMeta+a');
    await page.keyboard.press('Backspace');
  }
  return n;
}

/**
 * 首屏隐私同意弹窗（[data-testid=privacy-consent-dialog]）是覆盖整页的模态遮罩，
 * 会拦截全部指针事件。不先关掉它，登录表单完全无法点击 —— 旧版脚本正是在
 * 「清空输入框」这一步 15s 超时，导致整套 UAT 中断（仅 1/19 条用例有机会执行）。
 */
async function dismissPrivacyConsent(page) {
  const dialog = page.locator('[data-testid="privacy-consent-dialog"]');
  if ((await dialog.count()) === 0) return false;
  if (
    !(await dialog
      .first()
      .isVisible()
      .catch(() => false))
  )
    return false;
  await page
    .evaluate(() => {
      const d = document.querySelector('[data-testid="privacy-consent-dialog"]');
      if (!d) return;
      const btn = [...d.querySelectorAll('uni-button, button, uni-view, uni-text, span, div')].find(
        (e) => (e.innerText || '').trim() === '同意并继续'
      );
      if (btn) btn.click();
    })
    .catch(() => {});
  await page.waitForTimeout(700);
  if (
    !(await dialog
      .first()
      .isVisible()
      .catch(() => false))
  )
    return true;
  // 兜底：直接落同意标记并重载（存储键与 packages/shared-uni/src/privacy-consent.ts 一致）
  await page.evaluate(() => localStorage.setItem('aicabinet_privacy_consent_v1', '1'));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1200);
  return true;
}

/** uni-app history 路由：直接访问页面路径 */
/**
 * 从**本商户自己的**柜机列表里发现一台柜机（M-10c 用）。
 *
 * 为什么不写死：见 `DEMO_DEVICE_ID` 注释（CAB-001 是已删除的演示柜，硬编码会让用例
 * 随环境红绿随机）。商家柜机接口 `/api/v2/merchant/devices` 不带参数即返回本商户全量
 * （`clients/merchant-mp/src/utils/merchant-api.ts:387`），按登录态过滤，正是"我能不能看"的判据。
 * 返回 `''` 表示该商户名下确实没有柜机 —— 此时用例应 SKIP，而不是借别的柜机硬撑。
 */
async function discoverMerchantDevice(page) {
  const ids = await page.evaluate(async () => {
    try {
      const r = await fetch('/api/v2/merchant/devices', { credentials: 'same-origin' });
      const j = await r.json();
      const d = j?.data;
      const arr = Array.isArray(d) ? d : d?.items || d?.content || [];
      return arr.map((x) => x.deviceId || x.device_id).filter(Boolean);
    } catch {
      return [];
    }
  });
  return ids[0] || '';
}

async function gotoPath(page, pathname, wait = 1500) {
  await page.goto(BASE + pathname, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(wait);
  await dismissPrivacyConsent(page);
}

/** 点击 uni.showModal 主按钮 */
async function clickModalPrimary(page, fallbackText) {
  const target = await page.evaluate(() => {
    const el =
      document.querySelector('.uni-modal__btn_primary') ||
      [...document.querySelectorAll('.uni-modal .uni-modal__btn')].pop();
    if (!el) return null;
    const r = el.getBoundingClientRect();
    if (r.width > 0 && r.height > 0) return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
    el.click();
    return { clicked: true };
  });
  if (target === null) return fallbackText ? clickByText(page, fallbackText) : false;
  if (target.clicked) return true;
  await page.mouse.click(target.x, target.y);
  return true;
}

async function main() {
  try {
    const probe = await fetch(BASE + '/');
    if (!probe.ok) throw new Error(`HTTP ${probe.status}`);
  } catch (e) {
    console.error(`无法访问 ${BASE}，请先启动 dev:h5 与后端网关：${e.message}`);
    process.exit(2);
  }

  const browser = await chromium.launch({ headless: !HEADED, channel: CHANNEL });
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
    locale: 'zh-CN'
  });
  const page = await context.newPage();
  page.setDefaultTimeout(15000);

  const consoleErrors = [];
  const failedRequests = [];
  const http4xx = [];
  const withdrawPosts = [];
  let aborting = false;
  page.on('console', (msg) => {
    if (msg.type() === 'error') consoleErrors.push(String(msg.text()));
  });
  page.on('pageerror', (e) => consoleErrors.push(String(e.message || e)));
  page.on('requestfailed', (req) => {
    failedRequests.push({ url: req.url(), error: req.failure()?.errorText, intentional: aborting });
  });
  page.on('response', (res) => {
    if (res.status() >= 400) http4xx.push(`${res.status()} ${res.url().replace(BASE, '')}`);
  });
  page.on('request', (req) => {
    if (req.url().includes('/withdraw') && req.method() === 'POST')
      withdrawPosts.push(req.postData());
  });

  try {
    // —— M-01 登录页 ——
    await gotoPath(page, '/');
    let text = await bodyText(page);
    const loginPage = text.includes('手机号') && text.includes('密码') && text.includes('登录');
    const e1 = await shot(page, '01-login');
    record(
      'M-01',
      '登录页渲染',
      '功能',
      loginPage ? 'PASS' : 'FAIL',
      loginPage ? '表单可见' : text.slice(0, 200),
      e1
    );

    // —— M-02 空提交 ——
    await clearInputs(page);
    await clickByTestId(page, 'login-submit');
    await page.waitForTimeout(1000);
    text = await bodyText(page);
    const emptyLogin = /请输入|错误|失败/.test(text) && text.includes('登录');
    const e2 = await shot(page, '02-login-empty');
    record(
      'M-02',
      '空手机号/空密码提交',
      '边界',
      emptyLogin ? 'PASS' : 'FAIL',
      `仍留在登录页或有错误提示: ${text.slice(-120)}`,
      e2
    );

    // —— M-03 非法手机号/错误密码 ——
    await clearInputs(page);
    await fillPlaceholder(page, '请输入11位手机号…', '123');
    await fillPlaceholder(page, '请输入登录密码…', 'wrong');
    await clickByTestId(page, 'login-submit');
    await page.waitForTimeout(1500);
    text = await bodyText(page);
    const badLogin = /失败|错误|无效|不正确|请输入|手机号/.test(text) && text.includes('登录');
    const e3 = await shot(page, '03-login-invalid');
    record(
      'M-03',
      '非法手机号/错误密码',
      '异常',
      badLogin ? 'PASS' : 'FAIL',
      badLogin ? '展示友好错误' : text.slice(-150),
      e3
    );

    // —— M-04 正常登录 ——
    await clearInputs(page);
    await fillPlaceholder(page, '请输入11位手机号…', DEMO_PHONE);
    await fillPlaceholder(page, '请输入登录密码…', DEMO_PASSWORD);
    await clickByTestId(page, 'login-submit');
    await page.waitForTimeout(3500);
    text = await bodyText(page);
    const token = await page.evaluate(
      () =>
        localStorage.getItem('merchant_token') || localStorage.getItem('merchant_cookie_auth') || ''
    );
    const e4 = await shot(page, '04-login-success');
    record(
      'M-04',
      `密码登录 ${DEMO_PHONE}`,
      '功能',
      !!token,
      token ? 'token 已写入' : `无 token: ${text.slice(0, 200)}`,
      e4
    );

    // —— M-05 工作台 ——
    await page.waitForTimeout(1200);
    text = await bodyText(page);
    const homeOk = text.includes('扫码到柜') && (text.includes('你好') || text.includes('工作台'));
    const e5 = await shot(page, '05-home');
    record(
      'M-05',
      '工作台首页',
      '功能',
      homeOk ? 'PASS' : 'FAIL',
      text.split('\n').slice(0, 14).join(' | '),
      e5
    );

    // —— M-06/07/08 Tab：柜机 / 待办 / 我的 ——
    await clickByText(page, '柜机', { exact: true });
    await page.waitForTimeout(2000);
    text = await bodyText(page);
    const devicesOk = /柜机|暂无|在线|离线|停售/.test(text);
    const e6 = await shot(page, '06-devices');
    record(
      'M-06',
      '柜机列表',
      '功能',
      devicesOk ? 'PASS' : 'FAIL',
      text.split('\n').slice(0, 12).join(' | '),
      e6
    );

    await clickByText(page, '待办', { exact: true });
    await page.waitForTimeout(2000);
    text = await bodyText(page);
    const alertsOk = /待办|审核|离线|库存|临期|暂无/.test(text);
    const e7 = await shot(page, '07-alerts');
    record(
      'M-07',
      '待办页',
      '功能',
      alertsOk ? 'PASS' : 'FAIL',
      text.split('\n').slice(0, 12).join(' | '),
      e7
    );

    await clickByText(page, '我的', { exact: true });
    await page.waitForTimeout(1500);
    text = await bodyText(page);
    const mineOk = text.includes('退出登录');
    const e8 = await shot(page, '08-mine');
    record(
      'M-08',
      '我的页',
      '功能',
      mineOk ? 'PASS' : 'FAIL',
      text.split('\n').slice(0, 14).join(' | '),
      e8
    );

    // 要货/定价/结算/争议已从工作台挪到「我的」；无权限则不展示入口（禁止当失败）
    const morePages = [
      { label: '补货任务', key: 'replenishment', marker: /补货任务|待处理|扫码找柜/, from: 'home' },
      { label: '要货申请', key: 'request', marker: /发起要货|我的申请|要货/, from: 'mine' },
      { label: '点位定价', key: 'pricing', marker: /点位定价|全部柜机|基准/, from: 'mine' },
      { label: '结算对账', key: 'settlements', marker: /结算对账|区间营收|商户所得/, from: 'mine' },
      { label: '争议处理', key: 'disputes', marker: /争议处理|待处理|暂无待处理/, from: 'mine' },
      { label: '经营分析', key: 'business', marker: /经营分析|经营毛利|营收/, from: 'mine' }
    ];
    for (const p of morePages) {
      await gotoPath(page, p.from === 'mine' ? '/pages/mine/mine' : '/pages/home/home');
      await page.waitForTimeout(800);
      let ok = await clickByText(page, p.label, { exact: true });
      if (!ok && p.from !== 'mine') {
        await gotoPath(page, '/pages/mine/mine');
        await page.waitForTimeout(800);
        ok = await clickByText(page, p.label, { exact: true });
      }
      await page.waitForTimeout(2000);
      text = await bodyText(page);
      const markerOk = p.marker.test(text);
      if (!ok) {
        record(
          'M-09-' + p.key,
          `进入 ${p.label}`,
          '功能',
          'SKIP',
          '当前账号无此入口（无权限不展示）',
          await shot(page, `09-${p.key}`)
        );
        continue;
      }
      record(
        'M-09-' + p.key,
        `进入 ${p.label}`,
        '功能',
        markerOk ? 'PASS' : 'FAIL',
        text.split('\n').filter(Boolean).slice(0, 6).join(' | '),
        await shot(page, `09-${p.key}`)
      );
    }

    // —— M-09b 补货任务详情抽屉（只读）——
    // 🔴 旧判据 `document.querySelector('.sheet')` 是**恒假**选择器：AppSheet 重构后
    // 真类名是 `.app-sheet`/`.app-sheet-mask`（components/AppSheet.vue），全仓没有 `sheet` 类
    // （唯一来源是 App.vue 里一条遗留死规则 `.sheet .app-btn`）。于是只要页面上有任务卡片，
    // 本用例**必红**；而环境里恰好没卡片时它走 SKIP，把缺陷藏了很久。
    // 关闭动作用的 `.mask` 同样是死选择器 ⇒ 抽屉从来没被真正关掉。
    // 现改为断言：真实抽屉可见 + 标题非空 + 内容确实是**被点那张卡**的柜机。
    await gotoPath(page, '/pages/replenishment/replenishment');
    const taskCards = await page.evaluate(() => document.querySelectorAll('.task-card').length);
    if (taskCards > 0) {
      const clickedCode = await page.evaluate(() => {
        const c = document.querySelector('.task-card');
        const code = (c?.querySelector('.device-code')?.innerText || '').trim();
        if (c) c.click();
        return code;
      });
      await page.waitForTimeout(2200);
      const sheet = await page.evaluate(() => {
        const vis = (el) => {
          if (!el) return false;
          const st = getComputedStyle(el);
          return st.display !== 'none' && el.offsetHeight > 0;
        };
        const mask = document.querySelector('[data-testid="app-sheet"]');
        const panel = document.querySelector('.app-sheet');
        return {
          visible: vis(mask) && vis(panel),
          title: (panel?.querySelector('.sheet-title')?.innerText || '').trim(),
          body: (panel?.innerText || '').slice(0, 300)
        };
      });
      const e9b = await shot(page, '09b-replenishment-detail');
      // 内容与卡片绑定：抽屉里必须出现被点那张卡的柜机号（防止「随便开了个抽屉」也算过）
      const contentBound = !clickedCode || sheet.body.includes(clickedCode);
      const sheetOk = sheet.visible && sheet.title.length > 0 && contentBound;
      record(
        'M-09b',
        '补货任务详情抽屉',
        '功能',
        sheetOk ? 'PASS' : 'FAIL',
        `visible=${sheet.visible} title=${JSON.stringify(sheet.title)} 卡片柜机=${clickedCode || '(空)'} 内容匹配=${contentBound}`,
        e9b
      );
      // 用真实遮罩关闭（旧代码点的 `.mask` 不存在，关不掉）
      await page.evaluate(() => {
        const el = document.querySelector('.app-sheet-mask');
        if (el) el.click();
      });
      await page.waitForTimeout(600);
      const closedAfter = !(await page.evaluate(() => !!document.querySelector('.app-sheet')));
      if (!closedAfter) {
        record(
          'M-09c',
          '补货详情抽屉可关闭（点遮罩）',
          'UX',
          'FAIL',
          '点 .app-sheet-mask 后抽屉仍在（closeDetail 未被触发）',
          await shot(page, '09c-replenish-sheet-close')
        );
      } else {
        record('M-09c', '补货详情抽屉可关闭（点遮罩）', 'UX', 'PASS', '遮罩点击已关闭抽屉', null);
      }
    } else {
      record('M-09b', '补货任务详情抽屉', '功能', 'SKIP', '当前无补货任务', null);
      record('M-09c', '补货详情抽屉可关闭（点遮罩）', 'UX', 'SKIP', '当前无补货任务', null);
    }

    // —— M-10 深层导航（2026-12-27 入口去重后：orders/wallet 只在工作台快捷格，其余在「我的」）——
    const minePages = [
      {
        label: '柜机订单',
        key: 'orders',
        from: '/pages/home/home',
        marker: /柜机订单|暂无柜机订单|已支付/
      },
      { label: '团队成员', key: 'team', marker: /团队成员|邀请成员/ },
      { label: '商户钱包', key: 'wallet', from: '/pages/home/home', marker: /商户钱包|可用余额/ },
      { label: '分账明细', key: 'splits', marker: /分账明细|暂无分账异常/ },
      { label: '线长钱包', key: 'line-wallet', marker: /线长钱包|可用余额/ },
      { label: '通知公告', key: 'announcements', marker: /通知公告|暂无平台公告/ }
    ];
    for (const p of minePages) {
      await gotoPath(page, p.from || '/pages/mine/mine');
      const ok = await clickByText(page, p.label, { exact: true });
      await page.waitForTimeout(2000);
      text = await bodyText(page);
      const markerOk = p.marker.test(text);
      record(
        'M-10-' + p.key,
        `进入 ${p.label}`,
        '功能',
        ok && markerOk ? 'PASS' : 'FAIL',
        ok ? text.split('\n').filter(Boolean).slice(0, 6).join(' | ') : '找不到入口',
        await shot(page, `10-${p.key}`)
      );
    }

    // —— M-10e 提现表单校验（客户端拦截，不发请求）——
    await gotoPath(page, '/pages/wallet/wallet');
    await waitText(page, '申请提现', 10000);
    await fillPlaceholder(page, '提现金额（元）', '0');
    await clickByText(page, '申请提现', { exact: true });
    await page.waitForTimeout(800);
    const postsAfterZero = withdrawPosts.length;
    await fillPlaceholder(page, '提现金额（元）', '999999');
    await clickByText(page, '申请提现', { exact: true });
    await page.waitForTimeout(800);
    const postsAfterOver = withdrawPosts.length;
    const e10w = await shot(page, '10w-withdraw-validate');
    record(
      'M-10e',
      '提现表单校验',
      '功能',
      postsAfterZero === 0 && postsAfterOver === 0 ? 'PASS' : 'FAIL',
      `zero请求=${postsAfterZero} over请求=${postsAfterOver}（客户端应拦截，不发提现请求）`,
      e10w
    );

    // —— M-10b 订单详情 ——
    await gotoPath(page, '/pages/orders/orders');
    // 列表行真类名是 `.wx-cell`（clients/merchant-mp/src/pages/orders/orders.vue 的
    // `<view v-for … class="wx-cell">`）。`.card` 是 2026-11 商户端 UI 重设计**之前**的旧类名：
    // 重设计后订单页模板里已无任何元素带 `card`（只剩 `.card-header/.card-main…` 子元素和
    // `.card` 死 CSS 规则）。而 check-uat-selectors 的可用类名集合是**全端源码并集**，其它页面
    // 仍有 `.card` ⇒ 门禁照旧放行，选择器却在订单页恒取不到元素。
    // 后果：种子补上 UAT 订单后（接口返回 2 条）本用例由 SKIP 翻成 FAIL——假红，白占
    // UAT_MAX_FAIL_MERCHANT=0 的额度。现在只认真类名，不留旧名回退链（回退链会重新掩盖失效）。
    // 等列表「落定」：卡片出现 **或** 空态出现（两者都说明请求已返回）。
    // 原来只靠固定 sleep，CI 上 API 冷启动时会踩空 → 误报 FAIL。
    await page
      .waitForFunction(
        () =>
          !!document.querySelector('.page-body .wx-cell') ||
          !!document.querySelector('.empty-state'),
        null,
        { timeout: 15000 }
      )
      .catch(() => {});
    await page.waitForTimeout(300);

    const orderCardCount = await page.evaluate(
      () => document.querySelectorAll('.page-body .wx-cell').length
    );
    text = await bodyText(page);

    if (orderCardCount === 0) {
      // 「0 张卡片」有两种完全相反的含义，必须分清再下结论：
      //   (a) 环境本来就没有订单 → 前置不满足，应记 SKIP；
      //   (b) 接口有订单、列表却没渲染 → **真缺陷**，应记 FAIL。
      // 只判 FAIL 会把 (a) 误当缺陷（CI 全新种子就是这情况）；只判 SKIP 又会把 (b) 藏起来。
      // 所以这里直连接口取一条独立事实来区分二者。
      const apiOrderCount = await page.evaluate(async () => {
        const token =
          localStorage.getItem('merchant_token') || sessionStorage.getItem('merchant_token');
        const headers = token ? { Authorization: 'Bearer ' + token } : {};
        try {
          const r = await fetch('/api/v2/merchant/orders?page=0&size=5', {
            headers,
            credentials: 'same-origin'
          });
          if (!r.ok) return -1;
          const j = await r.json();
          const items = j?.data?.items || j?.data?.content || [];
          return Array.isArray(items) ? items.length : -1;
        } catch {
          return -1;
        }
      });
      const e10dEmpty = await shot(page, '10d-order-detail');
      const observed = text.split('\n').filter(Boolean).slice(0, 8).join(' | ');
      const apiBroken = apiOrderCount > 0;
      record(
        'M-10b',
        '订单详情',
        '功能',
        apiBroken ? 'FAIL' : 'SKIP',
        (apiBroken
          ? `接口有 ${apiOrderCount} 条订单但列表渲染 0 张卡片（疑似列表渲染缺陷）— `
          : `前置不满足：环境无订单（接口返回 ${apiOrderCount} 条），无法验证详情页 — `) +
          `列表 0 张卡片；页面文案：${observed}`,
        e10dEmpty
      );
    } else {
      const clickedOrder = await page.evaluate(() => {
        // `.order-card` 是更早的旧类名、`.card` 是 UI 重设计前的旧类名，两者在订单页都已无
        // 任何元素使用；保留在回退链里只会掩盖选择器失效。真值来源：orders.vue 列表行 `.wx-cell`。
        const card = document.querySelector('.page-body .wx-cell');
        if (!card) return false;
        card.click();
        return true;
      });
      await page.waitForTimeout(2000);
      text = await bodyText(page);
      const orderDetailOk = clickedOrder && /订单详情|支付信息|商品清单|支付方式/.test(text);
      const e10d = await shot(page, '10d-order-detail');
      record(
        'M-10b',
        '订单详情',
        '功能',
        orderDetailOk ? 'PASS' : 'FAIL',
        `cards=${orderCardCount} | ${text.split('\n').slice(0, 10).join(' | ')}`,
        e10d
      );
    }

    // —— M-10v 订单购物视频（Bearer 鉴权拉流，禁止假地址冒充通过）——
    const videoOrderHint = DEMO_ORDER_WITH_VIDEO;
    const videoOrderId = await page.evaluate(
      async ({ hint, merchantDevice }) => {
        // 同 TC-IMP-032：merchant_cookie_auth 是标记不是 JWT，不能拼进 Authorization。
        // 旧实现发 `Bearer 1` → 服务端短路 Cookie 鉴权 → 401 → 三条 M-14 里的 401 就是它，
        // 视频订单也永远探测不到（M-10v 长期 SKIP）。
        const token =
          localStorage.getItem('merchant_token') || sessionStorage.getItem('merchant_token');
        const authHeaders = token ? { Authorization: 'Bearer ' + token } : {};
        const probe = async (oid) => {
          if (!oid) return false;
          try {
            const r = await fetch(`/api/v2/merchant/orders/${encodeURIComponent(oid)}/video`, {
              headers: authHeaders,
              credentials: 'same-origin'
            });
            if (!r.ok) return false;
            const buf = await r.arrayBuffer();
            // 过短或非 MP4 ftyp 的「假成功」会在 video 里报 MEDIA_ERR_SRC_NOT_SUPPORTED
            if (buf.byteLength < 1024) return false;
            const u8 = new Uint8Array(buf);
            if (String.fromCharCode(...u8.slice(4, 8)) !== 'ftyp') return false;
            // 🔴 只看容器不看编码不够：设备模拟器产出的会话录像编码是 **mp4v**（MPEG-4 Part 2），
            // 容器合法而 Chromium 解不了 ⇒ 探测「通过」、用例却在 readyState 处变红，
            // 把环境问题误报成产品缺陷。要求编码属于浏览器可解集合。
            return [
              [0x61, 0x76, 0x63, 0x31], // avc1
              [0x61, 0x76, 0x63, 0x33], // avc3
              [0x68, 0x76, 0x63, 0x31], // hvc1
              [0x68, 0x65, 0x76, 0x31], // hev1
              [0x76, 0x70, 0x30, 0x39], // vp09
              [0x76, 0x70, 0x30, 0x38], // vp08
              [0x61, 0x76, 0x30, 0x31] // av01
            ].some((cc) => {
              for (let i = 0; i + 4 <= u8.length; i += 1) {
                if (
                  u8[i] === cc[0] &&
                  u8[i + 1] === cc[1] &&
                  u8[i + 2] === cc[2] &&
                  u8[i + 3] === cc[3]
                ) {
                  return true;
                }
              }
              return false;
            });
          } catch {
            return false;
          }
        };
        if (hint && (await probe(hint))) return hint;
        try {
          // 🔴 这里原来写死 `deviceId=CAB-001`：CAB-001 是迁移播种出来的**孤儿空壳**
          // （无 merchant_id、0 订单），按它过滤 ⇒ 列表恒为空 ⇒ M-10v 永久 SKIP，
          // 看不出「没数据」还是「探测写错了」。商家接口的 deviceId 本就**可选**
          // （clients/merchant-mp/src/utils/merchant-api.ts:715），改用与页面默认一致的不带过滤，
          // 需要时用 MERCHANT_DEVICE_ID 覆盖。
          const listRes = await fetch(
            `/api/v2/merchant/orders?page=0&size=50${merchantDevice ? `&deviceId=${encodeURIComponent(merchantDevice)}` : ''}`,
            {
              headers: authHeaders,
              credentials: 'same-origin'
            }
          );
          const listJson = await listRes.json();
          const data = listJson?.data;
          const list = data?.items || data?.content || [];
          for (const row of list) {
            const oid = String(row.orderId || '');
            if (await probe(oid)) return oid;
          }
        } catch {
          /* fall through */
        }
        return '';
      },
      { hint: videoOrderHint, merchantDevice: process.env.MERCHANT_DEVICE_ID || '' }
    );

    if (!videoOrderId) {
      record(
        'M-10v',
        '订单购物视频',
        '功能',
        'SKIP',
        '未找到含录像的订单（将邑柜走 JIANGYI 台账分片 CB-030；EDGE 会话需手工写 shopping_session.video_uri，旧 seed 脚本已随云识别链退役删除）',
        null
      );
    } else {
      await gotoPath(
        page,
        `/pages/order-detail/order-detail?orderId=${encodeURIComponent(videoOrderId)}`
      );
      await page.waitForTimeout(2000);
      const hasVideoBtn = (await bodyText(page)).includes('查看购物视频');
      const clickedVideo =
        hasVideoBtn && (await clickByText(page, '查看购物视频', { exact: true }));
      // 等 video 元数据/可播放；MIME 修正后通常 readyState>=2
      const deadline = Date.now() + 10000;
      let videoState = null;
      while (Date.now() < deadline) {
        videoState = await page.evaluate(() => {
          const v = document.querySelector('video');
          if (!v) {
            return {
              hasVideo: false,
              readyState: 0,
              errCode: null,
              failedUi: /视频加载失败|缺少视频地址|缺少订单号/.test(document.body?.innerText || '')
            };
          }
          return {
            hasVideo: true,
            readyState: v.readyState,
            errCode: v.error ? v.error.code : null,
            currentSrc: v.currentSrc || v.src || '',
            failedUi: /视频加载失败/.test(document.body?.innerText || '')
          };
        });
        if (
          videoState.hasVideo &&
          !videoState.failedUi &&
          videoState.errCode == null &&
          Number(videoState.readyState) >= 2
        ) {
          break;
        }
        await page.waitForTimeout(400);
      }
      text = await bodyText(page);
      const videoOk =
        clickedVideo &&
        videoState.hasVideo &&
        !videoState.failedUi &&
        videoState.errCode == null &&
        Number(videoState.readyState) >= 2;
      const e10v = await shot(page, '10v-order-video');
      record(
        'M-10v',
        '订单购物视频',
        '功能',
        videoOk ? 'PASS' : 'FAIL',
        videoOk
          ? `orderId=${videoOrderId} readyState=${videoState.readyState} src=${String(videoState.currentSrc).slice(0, 80)}`
          : `orderId=${videoOrderId} btn=${hasVideoBtn} click=${clickedVideo} state=${JSON.stringify(videoState)} body=${text
              .split('\n')
              .slice(0, 6)
              .join(' | ')}`,
        e10v
      );
    }

    // —— M-10c 柜机详情 ——
    // 🔴 原实现写死 `?id=CAB-001`，而 CAB-001 是**已删除的演示柜**（`V2__user_order_sku.sql:56`
    // 播的种，生产侧早已删除）。硬编码之所以在 CI 上碰巧能过，是因为 `V15__merchant_revenue_split.sql:37`
    // 有一条 `UPDATE device_info SET merchant_id='MCH-DEFAULT' WHERE merchant_id IS NULL` ——
    // 全新库里 CAB-001 会被绑给默认商户；但任何**被重建过**的库里它是孤儿空壳
    // （实测 merchant_id=NULL、0 订单）⇒ 商户端 `/api/v2/merchant/devices/CAB-001/settings` 403
    // ⇒ 页面显示「无权限执行此操作」。用例于是随环境红绿随机，判据完全失真。
    // 改为从**本商户自己的柜机列表**发现（同 M-10v 的策略）；需要固定时用 MERCHANT_DEVICE_ID。
    const deviceId = DEMO_DEVICE_ID || (await discoverMerchantDevice(page));
    if (!deviceId) {
      record(
        'M-10c',
        '柜机详情',
        '功能',
        'SKIP',
        '本商户名下没有柜机（/api/v2/merchant/devices 返回空），无法进入详情页',
        null
      );
    } else {
      await gotoPath(page, `/pages/device-detail/device-detail?id=${encodeURIComponent(deviceId)}`);
      await page.waitForTimeout(900);
      // 旧判据 `/测试柜|CAB-001|货道|柜机设置|在线|离线/` 是**弱断言**：这些词在页头/壳里就有，
      // 「无权限」「加载中」也照样命中。改判该页专属内容：标题（柜机名）非空、
      // 状态行里出现的正是**本次导航的柜机号**、且既无权限错误块也无加载失败态。
      const devDetail = await page.evaluate((wantId) => {
        const vis = (el) => {
          if (!el) return false;
          const st = getComputedStyle(el);
          return st.display !== 'none' && el.offsetHeight > 0;
        };
        const tx = (sel) =>
          (document.querySelector(sel)?.innerText || '').replace(/\s+/g, ' ').trim();
        const title = tx('.page-body .card .title');
        const statusRow = tx('.page-body .card .meta-status-row');
        const err = [...document.querySelectorAll('.page-body .err')].filter(vis).length;
        const errorState = vis(document.querySelector('.page-body .error-state'));
        const idShown = statusRow.includes(wantId);
        return {
          ok: title.length > 0 && idShown && err === 0 && !errorState,
          title,
          statusRow,
          idShown,
          err,
          errorState,
          detail: `title=${JSON.stringify(title)} 状态行含柜机号=${idShown} err=${err} errorState=${errorState}`
        };
      }, deviceId);
      text = await bodyText(page);
      const e10e = await shot(page, '10e-device-detail');
      record(
        'M-10c',
        '柜机详情',
        '功能',
        devDetail.ok ? 'PASS' : 'FAIL',
        `device=${deviceId}（${DEMO_DEVICE_ID ? 'env 指定' : '自动发现'}） ${devDetail.detail} | ${text.split('\n').slice(0, 8).join(' | ')}`,
        e10e
      );
    }

    // —— M-10d 争议详情抽屉 ——
    await gotoPath(page, '/pages/disputes/disputes');
    await page.waitForTimeout(1500);
    text = await bodyText(page);
    // 争议列表行真类名是 `.wx-cell`（merchant-mp/src/pages/disputes/disputes.vue 的
    // `<view v-for … class="wx-cell">`）；`.card` 是 UI 重设计前的旧类名，该页只有
    // `.card-head/.card-title…` 这类子元素，`.card` 本身已无元素 ⇒ 旧判据恒判「无争议卡」，
    // 于是这条用例在有数据的库上也永远 SKIP（结构性假绿）。只认真类名。
    const hasDisputeCard = await page.evaluate(() => {
      const cards = document.querySelectorAll('.wx-cell');
      for (const card of cards) {
        const t = (card.textContent || '').trim();
        if (t && !/暂无待处理争议|用户申诉/.test(t)) return true;
      }
      return false;
    });
    if (!hasDisputeCard || text.includes('暂无待处理争议')) {
      record('M-10d', '争议详情抽屉', '功能', 'SKIP', '当前无待处理争议单', null);
    } else {
      const clickedDispute = await page.evaluate(() => {
        const cards = document.querySelectorAll('.wx-cell');
        for (const card of cards) {
          const t = (card.textContent || '').trim();
          if (t && !/暂无待处理争议|用户申诉/.test(t)) {
            card.click();
            return true;
          }
        }
        return false;
      });
      await page.waitForTimeout(1800);
      const drawerVisible = await page.evaluate(() => !!document.querySelector('.app-sheet'));
      const e10f = await shot(page, '10f-dispute-drawer');
      record(
        'M-10d',
        '争议详情抽屉',
        '功能',
        clickedDispute && drawerVisible ? 'PASS' : 'FAIL',
        `click=${clickedDispute} drawer=${drawerVisible} body=${(await bodyText(page)).split('\n').slice(0, 8).join(' | ')}`,
        e10f
      );
      await page.evaluate(() => {
        const el = document.querySelector('.app-sheet-mask');
        if (el) el.click();
      });
      await page.waitForTimeout(500);
    }

    // —— TC-IMP-032 已结案争议文案 ——
    // 无显式指定时，从本商家可见的争议列表里探测一条 RESOLVED 工单（避免硬编码单号随演示库重建失效）
    // 注意：商家 H5 同样走 HttpOnly Cookie 鉴权（src/utils/merchant-api.ts:26-28），
    // localStorage 里只有 `merchant_cookie_auth='1'` 标记、**没有 JWT**。
    // 旧实现把它当 token 拼成 `Bearer 1` → 服务端判为非法令牌并短路掉 Cookie 鉴权 → 401 →
    // 探测恒返回空 → 详情抽屉永远打不开，用例恒红并占用基线额度。只在真有 token 时才带该头。
    const resolvedTicketId =
      DEMO_DISPUTE_TICKET_BILLED ||
      (await page.evaluate(async () => {
        try {
          const token =
            localStorage.getItem('merchant_token') ||
            sessionStorage.getItem('merchant_token') ||
            '';
          const res = await fetch('/api/v2/merchant/disputes?page=0&size=50', {
            headers: token ? { Authorization: 'Bearer ' + token } : {},
            credentials: 'same-origin'
          });
          if (!res.ok) return '';
          const json = await res.json();
          const items = json?.data?.items || json?.data?.content || [];
          const hit = items.find((t) =>
            /^(RESOLVED|CLOSED)$/.test(String(t.status || '').toUpperCase())
          );
          return hit ? String(hit.ticketId) : '';
        } catch {
          return '';
        }
      }));
    await gotoPath(
      page,
      resolvedTicketId
        ? `/pages/disputes/disputes?ticketId=${encodeURIComponent(resolvedTicketId)}`
        : '/pages/disputes/disputes'
    );
    const imp32Deadline = Date.now() + 12000;
    let imp32Drawer = false;
    while (Date.now() < imp32Deadline) {
      imp32Drawer = await page.evaluate(() => !!document.querySelector('.app-sheet'));
      if (imp32Drawer) break;
      await page.waitForTimeout(400);
    }
    text = await bodyText(page);
    // 断言必须**只看抽屉内容**。抽屉是覆盖层，`bodyText(page)` 会把背后的工单列表一起吃进来，
    // 而列表里「待审核」那条的合法文案正是"本次暂未扣款" → 旧写法 `!/暂未扣款/.test(整页文本)`
    // 恒为假，于是抽屉明明正确渲染了「已结案：未产生扣款」，用例还是红。
    // 这是「断言范围过大」导致的假红，与选择器失效同源。
    const sheetText = await page.evaluate(() => {
      const el = document.querySelector('.app-sheet');
      return el ? el.innerText || '' : '';
    });
    const imp32Ok = imp32Drawer && /已结案：/.test(sheetText) && !/暂未扣款/.test(sheetText);
    const e32 = await shot(page, '32-dispute-resolved-copy');
    // 探测不到 RESOLVED 工单时记 SKIP：那是「本商家没有已结案工单」这一环境事实，
    // 不是「已结案文案坏了」。否则这条用例会以结构上不可能 PASS 的方式长占基线额度。
    record(
      'TC-IMP-032',
      '已结案争议文案',
      'UX',
      resolvedTicketId ? (imp32Ok ? 'PASS' : 'FAIL') : 'SKIP',
      resolvedTicketId
        ? imp32Ok
          ? `抽屉展示已结案摘要，无暂未扣款（ticket=${resolvedTicketId}）`
          : `drawer=${imp32Drawer} sheet=${sheetText.split('\n').filter(Boolean).slice(0, 8).join(' | ')}`
        : '本商家可见争议里没有 RESOLVED/CLOSED 工单（/api/v2/merchant/disputes 探测为空）→ 无已结案文案可验',
      e32
    );
    await page.evaluate(() => {
      const el = document.querySelector('.app-sheet-mask');
      if (el) el.click();
    });
    await page.waitForTimeout(500);

    // —— M-11 网络容错：工作台 API 全断 ——
    aborting = true;
    await context.route('**/api/v2/**', (route) => route.abort('failed'));
    await gotoPath(page, '/pages/home/home', 2000);
    await page.waitForTimeout(2500);
    text = await bodyText(page);
    const degraded = /扫码到柜|你好|工作台|重试|网络/.test(text) && text.length > 20;
    const e11 = await shot(page, '11-network-fail');
    record(
      'M-11',
      'API 中断时工作台容错',
      '异常',
      degraded ? 'PASS' : 'FAIL',
      `页面仍可渲染/有容错: ${text.split('\n').slice(0, 8).join(' | ')}`,
      e11
    );
    await context.unroute('**/api/v2/**');
    aborting = false;

    // —— M-12 未登录访问工作台 → 跳登录 ——
    await page.evaluate(() => {
      const keys = [];
      for (let i = 0; i < localStorage.length; i++) keys.push(localStorage.key(i));
      keys.forEach((k) => {
        if (k && k.includes('merchant')) localStorage.removeItem(k);
      });
    });
    await gotoPath(page, '/pages/home/home', 1800);
    text = await bodyText(page);
    const redirectLogin = text.includes('手机号') && text.includes('登录');
    const e12 = await shot(page, '12-unauth-redirect');
    record(
      'M-12',
      '未登录访问工作台重定向登录',
      '安全',
      redirectLogin ? 'PASS' : 'FAIL',
      text.split('\n').slice(0, 6).join(' | '),
      e12
    );

    // —— M-13 退出登录 ——
    await fillPlaceholder(page, '请输入11位手机号…', DEMO_PHONE);
    await fillPlaceholder(page, '请输入登录密码…', DEMO_PASSWORD);
    await clickByTestId(page, 'login-submit');
    await page.waitForTimeout(3000);
    await gotoPath(page, '/pages/mine/mine');
    await clickByText(page, '退出登录', { exact: true });
    await page.waitForTimeout(800);
    await clickModalPrimary(page, '退出');
    await page.waitForTimeout(2000);
    text = await bodyText(page);
    const loggedOut = text.includes('手机号') && text.includes('登录');
    const e13 = await shot(page, '13-logout');
    record(
      'M-13',
      '退出登录',
      '功能',
      loggedOut ? 'PASS' : 'FAIL',
      text.split('\n').slice(0, 6).join(' | '),
      e13
    );

    // —— M-14/15 控制台与网络错误 ——
    const serious = consoleErrors.filter(
      (e) =>
        !/favicon|DevTools|ResizeObserver|ERR_TIMED_OUT|ERR_ABORTED|ERR_FAILED|Failed to load resource/i.test(
          e
        )
    );
    record(
      'M-14',
      '浏览器控制台严重错误',
      '质量',
      serious.length === 0 ? 'PASS' : 'FAIL',
      serious.length === 0
        ? `无严重 console.error；http4xx=${http4xx.length} ${http4xx.slice(0, 3).join(' , ')}`
        : serious.slice(0, 5).join(' || '),
      null
    );
    record(
      'M-15',
      '失败网络请求（非主动 abort）',
      '质量',
      'INFO',
      `failed=${failedRequests.filter((r) => !r.intentional).length}; sample=${JSON.stringify(failedRequests.filter((r) => !r.intentional).slice(0, 3))}`,
      null
    );
  } catch (err) {
    record(
      'M-RUNNER',
      'UAT 执行异常',
      '质量',
      'FAIL',
      String(err?.stack || err),
      await shot(page, '99-crash').catch(() => null)
    );
  } finally {
    const summary = {
      base: BASE,
      total: results.length,
      pass: results.filter((r) => r.status === 'PASS').length,
      fail: results.filter((r) => r.status === 'FAIL').length,
      skip: results.filter((r) => r.status === 'SKIP').length,
      info: results.filter((r) => r.status === 'INFO').length,
      results
    };
    const reportPath = path.join(OUT, 'uat-report.json');
    fs.writeFileSync(reportPath, JSON.stringify(summary, null, 2), 'utf8');
    const md = [
      '# Merchant H5 UAT Report',
      '',
      `- Base: ${BASE}`,
      `- Pass: ${summary.pass} / Fail: ${summary.fail} / Skip: ${summary.skip} / Info: ${summary.info}`,
      '',
      '| ID | Category | Status | Name | Detail |',
      '|----|----------|--------|------|--------|',
      ...results.map(
        (r) =>
          `| ${r.id} | ${r.category} | ${r.status} | ${r.name} | ${(r.detail || '').replace(/\|/g, '/').slice(0, 120)} |`
      ),
      ''
    ].join('\n');
    fs.writeFileSync(path.join(OUT, 'uat-report.md'), md, 'utf8');
    console.log('\n=== SUMMARY ===');
    console.log(
      JSON.stringify(
        {
          pass: summary.pass,
          fail: summary.fail,
          skip: summary.skip,
          info: summary.info,
          report: reportPath
        },
        null,
        2
      )
    );
    await browser.close();
    if (summary.fail > UAT_MAX_FAIL) {
      console.error(`\n[uat] 失败 ${summary.fail} 条，超出基线 ${UAT_MAX_FAIL}`);
    }
    process.exit(summary.fail > UAT_MAX_FAIL ? 1 : 0);
  }
}

main();
