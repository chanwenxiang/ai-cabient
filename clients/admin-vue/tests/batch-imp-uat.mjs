/**
 * UAT batch: IMP-012/028/048/026/transit-copy/015/016/020/001/011/014 (recent UX batch)
 * Run: cd clients/consumer-mp && node ../admin-vue/tests/batch-imp-uat.mjs
 */
import { chromium } from 'playwright';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { captchaFromRedis } from '../../../scripts/lib/redis-captcha.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ADMIN = (process.env.ADMIN_URL || 'http://localhost/admin').replace(/\/$/, '');
const CHANNEL = process.env.PW_CHANNEL || 'chrome';
const HEADED = process.env.PW_HEADED === '1';
const OUT = path.resolve(__dirname, '../output/playwright/batch-imp');
const OPS_PHONE = '13900000001';
const OPS_PASSWORD = '123456';

fs.mkdirSync(OUT, { recursive: true });

const results = [];

function record(id, name, status, detail, evidence) {
  results.push({ id, name, status, detail, evidence, at: new Date().toISOString() });
  const mark = status === 'PASS' ? '✓' : status === 'FAIL' ? '✗' : '○';
  console.log(`${mark} ${id} ${name} — ${String(detail).slice(0, 280)}`);
}

async function shot(page, name) {
  const file = path.join(OUT, `${name}.png`);
  try {
    await page.screenshot({ path: file, fullPage: false });
    return file;
  } catch {
    return null;
  }
}

// 图形验证码读取见顶部 import 的共享模块：它在设了 REDIS_HOST 时走 TCP 直连。
// 原内联版硬编码 `docker exec ai-cabinet-redis-1` —— CI 里没有该容器，必然 exit 2。

async function waitPageCaptchaId(page, timeoutMs = 8000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const id = await page
      .locator('button.captcha-img-btn[data-captcha-id]')
      .first()
      .getAttribute('data-captcha-id');
    if (id) return id;
    await page.waitForTimeout(200);
  }
  throw new Error('captcha not loaded');
}

async function captchaForPage(page) {
  for (let attempt = 0; attempt < 4; attempt++) {
    try {
      const capId = await waitPageCaptchaId(page, 5000);
      return { captchaId: capId, captchaCode: (await captchaFromRedis(capId)).toUpperCase() };
    } catch {
      await page
        .locator('button.captcha-img-btn')
        .first()
        .click({ force: true })
        .catch(() => {});
      await page.waitForTimeout(800);
    }
  }
  throw new Error('unable to resolve captcha');
}

async function fillElInput(page, placeholder, value) {
  const input = page.locator(`.el-input input[placeholder="${placeholder}"]`).first();
  await input.click();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(value, { delay: 15 });
}

async function loginAdmin(page) {
  await page.goto(`${ADMIN}/login`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1000);
  const cap = await captchaForPage(page);
  await fillElInput(page, '请输入11位手机号…', OPS_PHONE);
  await fillElInput(page, '请输入登录密码…', OPS_PASSWORD);
  await fillElInput(page, '图形验证码…', cap.captchaCode);
  await page.locator('button.submit-btn, button:has-text("登录")').first().click();
  await page.waitForTimeout(2500);
  let token = await page.evaluate(
    () =>
      sessionStorage.getItem('admin_token') ||
      localStorage.getItem('admin_cookie_auth') ||
      localStorage.getItem('admin_token')
  );
  if (!token) {
    const cap2 = await captchaForPage(page);
    await fillElInput(page, '图形验证码…', cap2.captchaCode);
    await page.locator('button.submit-btn, button:has-text("登录")').first().click();
    await page.waitForTimeout(2500);
    token = await page.evaluate(
      () =>
        sessionStorage.getItem('admin_token') ||
        localStorage.getItem('admin_cookie_auth') ||
        localStorage.getItem('admin_token')
    );
  }
  return !!token || !page.url().includes('/login');
}

async function main() {
  const browser = await chromium.launch({ channel: CHANNEL, headless: !HEADED });
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  let pass = 0;
  let fail = 0;

  try {
    const loggedIn = await loginAdmin(page);
    const eLogin = await shot(page, '00-login');
    record(
      'B-00',
      '超管登录',
      loggedIn ? 'PASS' : 'FAIL',
      loggedIn ? page.url() : 'login failed',
      eLogin
    );
    loggedIn ? pass++ : fail++;
    if (!loggedIn) throw new Error('login failed');

    // IMP-012 + transit-copy（仓储拆分后：/warehouse 重定向进子页，分组切换器已被子页模式取代）
    await page.goto(`${ADMIN}/warehouse?tab=transit`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2500);
    const wh = await page.evaluate(() => ({
      tabs: [...document.querySelectorAll('.el-tabs__item')].map((t) => t.innerText.trim()),
      desc: document.querySelector('[data-testid="warehouse-tab-desc"]')?.innerText || '',
      hint: document.querySelector('[data-testid="transit-flow-hint"]')?.innerText || '',
      pageHint: document.querySelector('.page-card-head .hint')?.innerText || '',
      sidebarItems: [...document.querySelectorAll('.sidebar .el-menu-item')]
        .map((item) => item.innerText.trim())
        .filter((label) =>
          [
            '仓库与库位',
            '采购与供应商',
            '待索赔台账',
            '仓库近效期预警',
            '月结单台账',
            '仓库存与盘点',
            '供应商对账单',
            '领货与调拨'
          ].includes(label)
        ),
      topSiblingNavCount: document.querySelectorAll('[data-testid="warehouse-sibling-nav"]').length,
      overdueLabel:
        document.querySelector('[data-testid="transit-overdue-only"]')?.closest('label')
          ?.innerText || ''
    }));
    // 2026-10-03 transit 页去重：不渲染通用 desc（专属 transit-flow-hint 承载全部语义，避免同屏双提示）
    // 2026-10-29 铁律 80 / CB-074：仓→柜是自提自送，用户面不再出现「在途/发运/签收」，
    //   tab 改叫「已领未上柜」；2026-11-24 用户订正导航只保留左侧仓储菜单。
    const whOk =
      wh.tabs.includes('仓间调拨') &&
      wh.tabs.includes('出库单') &&
      wh.tabs.includes('已领未上柜') &&
      !wh.tabs.some((t) => /在途|发运|签收/.test(t)) &&
      wh.desc === '' &&
      /未上柜|柜机|补货|回仓/.test(wh.hint) &&
      /仓→柜|未上柜/.test(wh.pageHint) &&
      wh.sidebarItems.includes('仓库存与盘点') &&
      wh.topSiblingNavCount === 0;
    const eWh = await shot(page, '01-warehouse-transit');
    record('B-01', '仓库分组+领货上柜文案', whOk ? 'PASS' : 'FAIL', JSON.stringify(wh), eWh);
    whOk ? pass++ : fail++;

    // IMP-028 fund bill keyword
    await page.goto(`${ADMIN}/fund-bills`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2000);
    await page
      .locator('[data-testid="fund-keyword"] input, [data-testid="fund-keyword"]')
      .first()
      .fill('139');
    await page.getByRole('button', { name: '查询' }).click();
    await page.waitForTimeout(2000);
    const fund = await page.evaluate(() => ({
      hint: document.querySelector('.search-result-hint')?.innerText || '',
      total: document.querySelector('.el-pagination__total')?.innerText || '',
      pager: document.body.innerText.match(/共\s*\d+\s*条/)?.[0] || ''
    }));
    const fundOk = /关键词「139」/.test(fund.hint) && /共\s*\d+\s*条/.test(fund.hint);
    const eFund = await shot(page, '02-fund-keyword');
    record('B-02', '资金账单关键词反馈', fundOk ? 'PASS' : 'FAIL', JSON.stringify(fund), eFund);
    fundOk ? pass++ : fail++;

    // IMP-026 order amount diff — prefer seeded UAT row (member discount)
    await page.goto(`${ADMIN}/orders`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2500);
    const orderScan = await page.evaluate(async () => {
      const rows = [...document.querySelectorAll('.el-table__body tr')];
      const withDiscount = rows.find((r) => /原\s*¥|含会员/.test(r.innerText));
      const targets = withDiscount
        ? [withDiscount, ...rows.filter((r) => r !== withDiscount)]
        : rows.slice(0, 12);
      const clickDetail = (row) => {
        const btn = [...row.querySelectorAll('button, .el-link')].find((b) =>
          /详情/.test(b.textContent || '')
        );
        if (btn) btn.click();
        else row.dispatchEvent(new MouseEvent('click', { bubbles: true }));
      };
      for (const row of targets.slice(0, 8)) {
        clickDetail(row);
        await new Promise((r) => setTimeout(r, 1200));
        const diffEl = document.querySelector('.amount-diff');
        const label = document.body.innerText.includes('差额说明');
        if (label && diffEl?.innerText) {
          return {
            opened: true,
            diff: true,
            diffText: diffEl.innerText,
            rowHint: row.innerText.slice(0, 100)
          };
        }
        document.querySelector('.el-drawer__close-btn, .drawer-close')?.click();
        await new Promise((r) => setTimeout(r, 400));
      }
      if (targets[0]) {
        clickDetail(targets[0]);
        await new Promise((r) => setTimeout(r, 1200));
      }
      return {
        opened: !!document.querySelector('.el-drawer, .resizable-drawer'),
        diff: !!document.querySelector('.amount-diff')?.innerText,
        diffText: document.querySelector('.amount-diff')?.innerText || '',
        rowHint: targets[0]?.innerText?.slice(0, 100) || ''
      };
    });
    const orderOk = orderScan.diff;
    const eOrder = await shot(page, '03-order-diff');
    record(
      'B-03',
      '订单详情差额说明',
      orderOk ? 'PASS' : orderScan.opened ? 'SKIP' : 'FAIL',
      JSON.stringify(orderScan),
      eOrder
    );
    if (orderOk) pass++;
    else if (!orderScan.opened) fail++;

    // IMP-048 narrow viewport hint
    await page.setViewportSize({ width: 1100, height: 800 });
    await page.goto(`${ADMIN}/orders`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1500);
    const narrow = await page.evaluate(() => ({
      hint: document.querySelector('.narrow-viewport-hint')?.innerText || '',
      width: window.innerWidth
    }));
    const narrowOk = narrow.width < 1280 && /1280|较窄|拥挤/.test(narrow.hint);
    const eNarrow = await shot(page, '04-narrow-hint');
    record('B-04', '窄视口验收提示', narrowOk ? 'PASS' : 'FAIL', JSON.stringify(narrow), eNarrow);
    narrowOk ? pass++ : fail++;

    // IMP-027 全局搜索触发器。
    // 🔴 原判据找 `.global-search input`（三条回退链），但设计早已改为 button 触发器
    //    （GlobalSearch.vue 顶部注释：只读 el-input 的 click 穿透在部分环境点不开弹层）；
    //    真正的 el-input 现在只在 el-dialog 内，而 dialog 是 append-to-body + destroy-on-close
    //    ⇒ 面板未打开时**不在 DOM** ⇒ 原判据恒假（`readonly: null`）。
    //    新判据＝触发器存在 + 它是可点的 button(aria-haspopup=dialog) + 触发器区域**没有**可直接
    //    输入的 input。最后一条保留了「只读」的原意，也让判据有区分力（若退回 input 触发器会红）。
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(`${ADMIN}/fund-bills`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1500);
    const gs = await page.evaluate(() => {
      const root = document.querySelector('.global-search');
      const trigger = root
        ? root.querySelector('button.search-trigger, [aria-haspopup="dialog"]')
        : null;
      return {
        hasRoot: !!root,
        tag: trigger ? trigger.tagName : null,
        haspopup: trigger ? trigger.getAttribute('aria-haspopup') : null,
        strayInput: root ? !!root.querySelector('input') : null
      };
    });
    const gsOk = !!gs.hasRoot && gs.tag === 'BUTTON' && gs.haspopup === 'dialog' && !gs.strayInput;
    record('B-05', '全局搜索只读触发器', gsOk ? 'PASS' : 'FAIL', JSON.stringify(gs), null);
    gsOk ? pass++ : fail++;

    // IMP-015/016 采购审批节点列 + 非当前节点不展示通过/驳回
    await page.goto(`${ADMIN}/warehouse?tab=purchase`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(3000);
    const po = await page.evaluate(() => {
      const headers = [...document.querySelectorAll('.el-table__header th')].map((t) =>
        (t.textContent || '').trim()
      );
      const hasNodeCol = headers.some((h) => h.includes('审批节点'));
      const rows = [...document.querySelectorAll('.el-table__body tr')];
      const pendingRows = rows
        .filter((row) => /待审批/.test(row.innerText || ''))
        .map((row) => {
          const approveBtn = [...row.querySelectorAll('button, .el-link')].find((b) =>
            /^(通过|驳回)$/.test((b.textContent || '').trim())
          );
          return {
            hasApprove: !!approveBtn,
            hasWaitOther: (row.innerText || '').includes('待他人处理'),
            snippet: (row.innerText || '').slice(0, 180)
          };
        });
      return { hasNodeCol, pendingRows, rowCount: rows.length };
    });
    const ePo = await shot(page, '06-purchase-approval');
    if (!po.hasNodeCol) {
      record('B-06', '采购审批节点与按钮隔离', 'FAIL', '缺少审批节点列', ePo);
      fail++;
    } else if (!po.pendingRows.length) {
      record('B-06', '采购审批节点与按钮隔离', 'SKIP', '当前无待审批采购单', ePo);
    } else {
      const bad = po.pendingRows.find((r) => r.hasApprove && r.hasWaitOther);
      const ok = !bad;
      record(
        'B-06',
        '采购审批节点与按钮隔离',
        ok ? 'PASS' : 'FAIL',
        JSON.stringify(po.pendingRows[0]),
        ePo
      );
      ok ? pass++ : fail++;
    }

    // IMP-020 补货规划对话框设备名不得乱码（???????）
    await page.goto(`${ADMIN}/replenishment`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2500);
    await page.locator('button:has-text("规划补货路线")').first().click({ timeout: 8000 });
    await page.waitForSelector('[data-testid="plan-route-dialog"]', { timeout: 8000 });
    await page.waitForTimeout(1500);
    const plan = await page.evaluate(() => {
      const opt =
        document.querySelector('[data-testid="plan-device-option-100001"]') ||
        [...document.querySelectorAll('.plan-device-option')].find((el) =>
          (el.textContent || '').includes('100001')
        );
      const text = (opt?.textContent || '').replace(/\s+/g, ' ').trim();
      return {
        found: !!opt,
        text,
        hasGarbled: /\?{3,}/.test(text) || /\uFFFD/.test(text),
        hasZh: /[\u4e00-\u9fff]/.test(text)
      };
    });
    const ePlan = await shot(page, '07-plan-device-name');
    if (!plan.found) {
      record('B-07', '补货规划设备名编码', 'SKIP', '规划对话框无 100001 设备选项', ePlan);
    } else {
      const planOk = !plan.hasGarbled && plan.hasZh;
      record('B-07', '补货规划设备名编码', planOk ? 'PASS' : 'FAIL', JSON.stringify(plan), ePlan);
      planOk ? pass++ : fail++;
    }

    // IMP-001 hash/index.html 入口应落到干净 path（或登录 redirect）
    await page.goto(`${ADMIN}/index.html#/warehouse`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1500);
    const hashUrl = page.url();
    const hashOk =
      !/\/index\.html/i.test(new URL(hashUrl).pathname) &&
      (/\/warehouse/.test(hashUrl) || /redirect=.*warehouse/.test(hashUrl));
    const eHash = await shot(page, '08-hash-redirect');
    record('B-08', 'index.html# 路由兼容', hashOk ? 'PASS' : 'FAIL', hashUrl, eHash);
    hashOk ? pass++ : fail++;

    // IMP-011 待审批行不展示「打印收货单」；IMP-014 驳回确认含单号
    await page.goto(`${ADMIN}/warehouse?tab=purchase`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2800);
    const pending = await page.evaluate(() => {
      const row = [...document.querySelectorAll('.el-table__body tr')].find((r) =>
        /待审批/.test(r.innerText || '')
      );
      if (!row) return { found: false };
      const actions = [...row.querySelectorAll('button, .el-button, .el-link')].map((b) =>
        (b.textContent || '').trim()
      );
      return {
        found: true,
        actions,
        hasPrint: actions.some((t) => /打印收货单/.test(t)),
        hasReject: actions.some((t) => t === '驳回'),
        snippet: (row.innerText || '').replace(/\s+/g, ' ').slice(0, 160)
      };
    });
    const e011 = await shot(page, '09-pending-no-print');
    if (!pending.found) {
      record('B-09', '待审批隐藏打印收货单', 'SKIP', '无待审批行', e011);
    } else {
      const ok011 = !pending.hasPrint;
      record(
        'B-09',
        '待审批隐藏打印收货单',
        ok011 ? 'PASS' : 'FAIL',
        JSON.stringify(pending),
        e011
      );
      ok011 ? pass++ : fail++;
    }

    if (pending.found && pending.hasReject) {
      await page
        .locator('.el-table__body tr')
        .filter({ hasText: '待审批' })
        .first()
        .getByRole('button', { name: '驳回' })
        .click();
      await page.waitForTimeout(800);
      const box = await page.evaluate(() => {
        const msg = document.querySelector('.el-message-box');
        const text = (msg?.innerText || '').replace(/\s+/g, ' ').trim();
        return { open: !!msg, text };
      });
      const e014 = await shot(page, '10-reject-confirm');
      // 原判据第二条 `/PO-|采购单\s*\d+/` 里 `PO-` **单独**即可命中 ⇒ 任何 PO- 开头的串都通过。
      // 收紧为「一段完整的 PO- 单号」，不恒真；也**不写死成 PO-UAT-B06** —— 本分支由超管触发，
      // 被点的行不保证是 UAT 种子那单（否则会在别的数据下假红）。
      const ok014 =
        box.open &&
        /确认驳回采购单/.test(box.text) &&
        /(?<![\w-])PO-[A-Z0-9-]{3,}(?![\w-])/i.test(box.text);
      record('B-10', '驳回确认含单号', ok014 ? 'PASS' : 'FAIL', JSON.stringify(box), e014);
      ok014 ? pass++ : fail++;
      await page
        .locator('.el-message-box__btns button')
        .filter({ hasText: /取消/ })
        .click()
        .catch(() => {});
      await page.keyboard.press('Escape').catch(() => {});
      await page.waitForTimeout(400);
    } else {
      // 超管非当前节点无驳回：切财务账号验收 IMP-014
      await page.evaluate(() => {
        try {
          localStorage.clear();
          sessionStorage.clear();
        } catch {
          /* ignore */
        }
      });
      await page.context().clearCookies();
      await page.goto(`${ADMIN}/login`, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(900);
      const capF = await captchaForPage(page);
      await fillElInput(page, '请输入11位手机号…', '13900000002');
      await fillElInput(page, '请输入登录密码…', OPS_PASSWORD);
      await fillElInput(page, '图形验证码…', capF.captchaCode);
      await page.locator('button.submit-btn, button:has-text("登录")').first().click();
      await page.waitForTimeout(2500);
      await page.goto(`${ADMIN}/warehouse?tab=purchase`, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(2800);
      // 同 role-regression-uat：`hasText: '…'` 是**子串**匹配 ⇒ `PO-UAT-B06-INJECTED` 会被误配。
      // 🔴 但这里**不能用词边界正则**：`hasText` 匹配的是 cell 的 `textContent`，而它是
      //    无空白分隔的连写（`2PO-UAT-B06演示饮品供应商…`）⇒ `(?<![\w-])` 因前面是 `2` 而失败。
      //    实测：换成环视正则后 filter count 由 2 变 0，B-10 直接退化成 SKIP（断言覆盖面缩小）。
      //    正解＝用**单元格精确匹配**定位行（`td` 的 textContent 就是单号本身）。
      const rejectBtn = page
        .locator('.el-table__body tr')
        .filter({ has: page.locator('td', { hasText: /^\s*PO-UAT-B06\s*$/ }) })
        .getByRole('button', { name: '驳回' });
      if (await rejectBtn.count()) {
        await rejectBtn.first().click();
        await page.waitForTimeout(800);
        const box = await page.evaluate(() => {
          const msg = document.querySelector('.el-message-box');
          const text = (msg?.innerText || '').replace(/\s+/g, ' ').trim();
          return { open: !!msg, text };
        });
        const e014 = await shot(page, '10-reject-confirm');
        // 🔴 原判据第二条 `/PO-UAT-B06|采购单/` 的 `|采购单` 是**恒真兜底**：确认框文案本身
        //    就是「确认驳回采购单 …」⇒ 不含单号也通过，与用例名「驳回确认**含单号**」矛盾。
        //    去掉兜底 + 词边界，让判据名副其实。
        const ok014 =
          box.open &&
          /确认驳回采购单/.test(box.text) &&
          /(?<![\w-])PO-UAT-B06(?![\w-])/.test(box.text);
        record('B-10', '驳回确认含单号', ok014 ? 'PASS' : 'FAIL', JSON.stringify(box), e014);
        ok014 ? pass++ : fail++;
        await page
          .locator('.el-message-box__btns button')
          .filter({ hasText: /取消/ })
          .click()
          .catch(() => {});
        await page.keyboard.press('Escape').catch(() => {});
      } else {
        record('B-10', '驳回确认含单号', 'SKIP', '财务账号未见 PO-UAT-B06 驳回', null);
      }
    }
  } catch (e) {
    console.error(e);
    record('B-ERR', '运行异常', 'FAIL', e.message, null);
    fail++;
  } finally {
    await browser.close();
  }

  const summary = { pass, fail, total: pass + fail };
  fs.writeFileSync(path.join(OUT, 'report.json'), JSON.stringify({ summary, results }, null, 2));
  console.log('\n=== BATCH IMP UAT ===');
  console.log(JSON.stringify(summary));
  process.exit(fail > 0 ? 1 : 0);
}

main();
