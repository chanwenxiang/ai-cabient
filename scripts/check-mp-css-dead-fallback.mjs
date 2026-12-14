#!/usr/bin/env node
/**
 * 门禁：小程序端样式里的「死兜底」与「未声明令牌引用」（2026-12-10 消费者端审查 §18/§19 立项）。
 *
 * 🔴 缺陷类（修的是这一类，不是这一处）：
 *   样式里大量 `var(--token, #字面量)` 兜底，但令牌在 theme.css `:root`（H5 生效）与各端
 *   App.vue 的 `page, uni-page-body {}`（小程序端生效）**都已声明** ⇒ 兜底永不生效，
 *   却会随时间与声明值静默漂移（2026-12-10 实测 consumer-mp：475 处带兜底里 327 处与
 *   theme 值不一致、292 处与 page 块值不一致）。读代码的人会把死字面量当成真实取值。
 *   另一类：`var(--未声明令牌, #字面量)` —— 令牌根本不存在，兜底是**生效**的，
 *   等于把颜色写死在页面里却伪装成令牌（实测 9 处，已收编为真令牌）。
 *
 * 判据（三条）：
 *   R1 死兜底：token ∈ theme.css `:root` ⇒ 禁止 `var(--token, …)`（双端都确定已声明）
 *   R2 page-only 令牌：token ∈ 该端 App.vue page 块 且 ∉ theme.css ⇒ 兜底必须等于 page 块值
 *      （H5 端 page 选择器可能不命中，兜底是生效的 —— 不能删，但也不许漂移）
 *   R3 未声明引用：token ∉ (theme ∪ 该端 page 块 ∪ 该端任意文件声明过的令牌) ⇒ 禁止
 *      （组件局部声明算「已声明」：CSS 自定义属性沿 DOM 继承，父级声明对子组件可见）
 *
 * 棘轮：consumer-mp 零容忍（基线全 0）；merchant-mp 存量冻结为基线（只减不增），
 *   超基线 FAIL，**低于基线同样 FAIL**（改进必须显式锁回基线，与 check-ui-barehex-ratchet 同惯例）。
 *
 *   node scripts/check-mp-css-dead-fallback.mjs [--print]
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-mp-css-dead-fallback]';
const PRINT_ONLY = process.argv.includes('--print');

/**
 * 基线：consumer-mp 零容忍（2026-12-10 已清零）；merchant-mp 存量冻结（2026-12-10 实测锁入，
 * 只减不增 —— 后续逐批令牌化后请显式下调，低于基线同样会红，防止棘轮静默漂移）。
 */
export const BASELINES = {
  'consumer-mp': { dead: 0, misaligned: 0, undeclared: 0 },
  // 2026-12-13（CB-103 商家端度量统一批）：删各页 .card 覆写 + 裸圆角/px 收敛后实测
  // dead 625→564、undeclared 12→10（bills 页的 --line-light 等未声明令牌改用 --color-border-subtle），
  // misaligned 仍 3。属「存量已减少」，显式锁回新实测值。
  // 2026-12-13（CB-103 图标批）：星标/角标/箭头从字符图标换成套图与 app-icon 后，
  // 随之删掉的 `var(--text-subtle, …)` / `var(--warning, …)` / `var(--brand-soft, …)` 死兜底 5 处
  // ⇒ dead 564→559，再次显式锁回。
  // 2026-12-13（CB-103 打磨批）：订单状态标签 / 告警四卡 / 结算三格收口到语义令牌，
  // 去掉 7 处 `var(--token, #hex)` 死兜底 ⇒ dead 559→552。
  // 2026-12-13（CB-103 布局批）：消息中心按日卡化、经营分析 hero/商品行重排、税号/补货配置/
  // 微信提醒/临时补货/采购入库的选择器改键值行时，重写或删掉的样式块带走了 71 处死兜底
  // ⇒ dead 552→481；柜机详情两处未声明令牌（--color-fill / --bg-secondary）改用已声明令牌
  // ⇒ undeclared 10→9。属「存量已减少」，显式锁回新实测值。
  // 2026-12-13（CB-103 首页顶栏批）：问候语去掉品牌渐变改透明底 + 深色字时，
  // 随之删掉 `var(--page-gutter, var(--gap-md))` / `var(--font-size-xs, 22rpx)` 两处死兜底
  // ⇒ dead 481→479，再次显式锁回。
  // 2026-12-13（CB-103 数字居中批）：钱包余额卡改居中时顺手清掉该卡的 8 处死兜底
  // ⇒ dead 479→471，再次显式锁回。
  // 2026-12-14（用户反馈「补货任务底色不同」）：「我的 → 现场作业」删掉 `.menu-cell.highlight`
  // 整块（连同 `var(--color-border-subtle, #f1f5f9)` 这处已声明令牌的死兜底）⇒ dead 471→470。
  // 2026-12-14（首屏压条批）：柜机页把「扫码到柜 / 补货任务」独立操作条并入搜索行，
  // `.toolbar` / `.tool-*` 整块删除时带走 1 处死兜底（`.quick-act` 新增的几处与之相抵）⇒ dead 470→469。
  // 2026-12-14（用户「按处理顺序去修」第 2 项）：R1 全量清理——theme :root 令牌已逐字补进两端
  // App.vue page 块（实测 merchant「theme 独有」令牌 = 0），兜底恒不生效 ⇒ 469 处全部改成
  // `var(--token)`；R2 未对齐 3 处按 page 块值对齐 ⇒ dead 0、misaligned 0（undeclared 仍 9，见下条）。
  // R3 未声明令牌 9→0（2026-12-14）：①orders.vue 的 `--surface-subtle/--border-subtle`（全仓未声明、
  // 兜底生效）改用 `--card-bg`/`--card-border`（后者同值 #e2e8f0）；②settlement-detail 的
  // `--color-warn/--color-warn-soft/--color-neg-soft` 改用既有 `--color-warning/--warning-soft/
  // --danger-soft`（与同族 settlements.vue 一致）；③另 2 条是 CSS 注释里的示例写法被旧解析器
  // 当成真实用法（App.vue 的 `var(--x)`、device-detail 的 `var(--color-fill, #f7f8fa)`），
  // 现由 `stripCssComments` 剔除（等长空白替换、行号不变）。显式锁到 0。
  'merchant-mp': { dead: 0, misaligned: 0, undeclared: 0 }
};

export function parseDecls(text) {
  const map = new Map();
  for (const m of text.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;}\n]+)/g)) map.set(m[1], m[2].trim());
  return map;
}

/** theme.css 的 `:root { … }` 块内声明（`:root` 在 WXSS 不命中，但 H5 生效）。 */
export function themeDecls(themeCss) {
  const start = themeCss.indexOf(':root {');
  if (start < 0) return new Map();
  const end = themeCss.indexOf('\n}', start);
  if (end < 0) return new Map();
  return parseDecls(themeCss.slice(start, end));
}

/** App.vue 的 `page, uni-page-body { … }` 块内声明（花括号配平；无选择器必须返回空表）。 */
export function pageBlockDecls(appVue) {
  const sel = appVue.indexOf('page,');
  if (sel < 0) return new Map();
  const open = appVue.indexOf('{', sel);
  if (open < 0) return new Map();
  let depth = 0;
  let end = open;
  for (let k = open; k < appVue.length; k++) {
    if (appVue[k] === '{') depth++;
    else if (appVue[k] === '}') {
      depth--;
      if (depth === 0) {
        end = k;
        break;
      }
    }
  }
  return parseDecls(appVue.slice(open, end));
}

/**
 * 只取样式片段：`.css` 整文件；`.vue` 只取 `<style>` 块 ——
 * 脚本 / 模板里出现的同名字符串（如注释、JS 字符串）不算样式用法。
 */
export function styleSegments(file, src) {
  if (file.endsWith('.css')) return [{ text: src, offset: 0 }];
  const segs = [];
  const re = /<style[^>]*>/g;
  let m;
  while ((m = re.exec(src))) {
    const start = m.index + m[0].length;
    const end = src.indexOf('</style>', start);
    if (end < 0) continue;
    segs.push({ text: src.slice(start, end), offset: start });
  }
  return segs;
}

/**
 * 去掉 CSS 注释（用等长空白替换，保留换行 ⇒ 行号不变）。
 * 🔴 2026-12-14：注释里常引用「原写法 var(--color-fill, #f7f8fa)」来解释收口原因，
 * 旧实现把它当真实用法 ⇒ 未声明令牌假阳性（实测 9 条里 2 条是注释示例）。
 */
export function stripCssComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
}

/** 逐个解析 `var(...)`（括号配平，支持嵌套兜底），返回 { token, fallback, index }。 */
export function collectUsages(seg) {
  const out = [];
  seg = stripCssComments(seg);
  let i = 0;
  while (i < seg.length) {
    const at = seg.indexOf('var(', i);
    if (at < 0) break;
    let depth = 0;
    let end = -1;
    for (let k = at + 3; k < seg.length; k++) {
      if (seg[k] === '(') depth++;
      else if (seg[k] === ')') {
        depth--;
        if (depth === 0) {
          end = k;
          break;
        }
      }
    }
    if (end < 0) break;
    const inner = seg.slice(at + 4, end);
    const tm = inner.match(/^\s*(--[a-z0-9-]+)\s*/);
    if (tm) {
      const rest = inner.slice(tm[0].length);
      const hasFb = rest.trimStart().startsWith(',');
      out.push({
        token: tm[1],
        fallback: hasFb ? rest.slice(rest.indexOf(',') + 1).trim() : null,
        index: at
      });
    }
    i = end + 1;
  }
  return out;
}

/** 三条判据分类。anywhere = 该端任意文件里声明过的令牌（含组件局部声明）。 */
export function classifyUsages({ usages, theme, page, anywhere }) {
  const dead = [];
  const misaligned = [];
  const undeclared = [];
  for (const u of usages) {
    if (theme.has(u.token)) {
      if (u.fallback !== null) dead.push(u);
      continue;
    }
    if (page.has(u.token)) {
      if (u.fallback !== null && u.fallback !== page.get(u.token)) misaligned.push(u);
      continue;
    }
    if (!anywhere.has(u.token)) undeclared.push(u);
  }
  return { dead, misaligned, undeclared };
}

/** 棘轮：超基线 FAIL；低于基线同样 FAIL（改进须显式锁回）。 */
export function evaluateCounts(counts, baseline) {
  const problems = [];
  for (const key of ['dead', 'misaligned', 'undeclared']) {
    const now = counts[key];
    const base = baseline[key];
    if (now > base) problems.push(`${key} 超基线：${now} > ${base}`);
    else if (now < base) problems.push(`${key} 低于基线：${now} < ${base}（改进须显式锁回基线）`);
  }
  return problems;
}

function walk(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(vue|css)$/.test(name)) out.push(p);
  }
  return out;
}

function scanApp(appDir) {
  const files = walk(appDir);
  const anywhere = new Set();
  const sources = new Map();
  for (const f of files) {
    const src = readFileSync(f, 'utf8');
    sources.set(f, src);
    for (const t of parseDecls(src).keys()) anywhere.add(t);
  }
  const usages = [];
  for (const [file, src] of sources) {
    for (const seg of styleSegments(file, src)) {
      const baseLine = src.slice(0, seg.offset).split('\n').length;
      for (const u of collectUsages(seg.text)) {
        const line = baseLine + seg.text.slice(0, u.index).split('\n').length - 1;
        usages.push({ ...u, file, line });
      }
    }
  }
  return { usages, anywhere };
}

function main() {
  const theme = themeDecls(readFileSync(join(root, 'packages/shared-uni/src/theme.css'), 'utf8'));
  const apps = [
    { name: 'consumer-mp', dir: 'clients/consumer-mp/src' },
    { name: 'merchant-mp', dir: 'clients/merchant-mp/src' }
  ];
  const problems = [];
  const report = [];
  for (const app of apps) {
    const appDir = join(root, app.dir);
    const page = pageBlockDecls(readFileSync(join(appDir, 'App.vue'), 'utf8'));
    const { usages, anywhere } = scanApp(appDir);
    const { dead, misaligned, undeclared } = classifyUsages({ usages, theme, page, anywhere });
    const counts = {
      dead: dead.length,
      misaligned: misaligned.length,
      undeclared: undeclared.length
    };
    report.push({ app: app.name, counts });
    if (PRINT_ONLY) continue;
    const baseline = BASELINES[app.name];
    for (const p of evaluateCounts(counts, baseline)) problems.push(`${app.name}: ${p}`);
    const show = (list, label) => {
      for (const u of list.slice(0, 12)) {
        problems.push(
          `  ${label} ${u.file.replace(root + '\\', '').replace(/\\/g, '/')}:${u.line}  ` +
            `var(${u.token}${u.fallback === null ? '' : ', ' + u.fallback})`
        );
      }
      if (list.length > 12) problems.push(`  ${label} …共 ${list.length} 处`);
    };
    if (counts.dead > baseline.dead) show(dead, 'R1 死兜底');
    if (counts.misaligned > baseline.misaligned) show(misaligned, 'R2 page-only 兜底未对齐');
    if (counts.undeclared > baseline.undeclared) show(undeclared, 'R3 未声明令牌');
  }

  if (PRINT_ONLY) {
    console.log(`${TAG} --print：`);
    for (const r of report) console.log(`  ${r.app}: ${JSON.stringify(r.counts)}`);
    return;
  }
  if (problems.length) {
    console.error(
      `${TAG} FAIL：样式里存在死兜底 / 未对齐兜底 / 未声明令牌引用（令牌已全局声明时兜底恒不生效，`
    );
    console.error('  会与声明值静默漂移并误导读者；未声明令牌则是把颜色写死却伪装成令牌）：');
    for (const p of problems) console.error('  - ' + p);
    console.error(
      '  修法：R1 删掉兜底写成 var(--token)；R2 把兜底改成该端 App.vue page 块的声明值；'
    );
    console.error(
      '        R3 把令牌补进 theme.css :root + 两端 App.vue page 块，或改用已存在的语义令牌。'
    );
    process.exit(1);
  }
  console.log(
    `${TAG} OK：` +
      report
        .map(
          (r) =>
            `${r.app} 死兜底 ${r.counts.dead} / 未对齐 ${r.counts.misaligned} / 未声明 ${r.counts.undeclared}`
        )
        .join('；')
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
