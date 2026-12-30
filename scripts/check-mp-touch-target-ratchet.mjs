/**
 * 触控热区棘轮门禁（mp 两端，微信规范热区约 7–9mm ⇒ 项目口径 88rpx）。
 *
 * 为什么静态：运行时量尺寸要微信开发者工具实例（9420/9421），pre-push 与 CI 都不该依赖它。
 * 判据：模板里可点 ⇒ 该**元素**在 CSS 里的「可证热区」短边必须 ≥ 88rpx。
 *   可证热区 = 显式 width/min-width（或 width:100%）+ 显式 height/min-height + 伪元素负 inset 的按边扩展。
 *   🔴 2026-12-14 判据从「按类」升级为「按元素」：同一标签上的 class 是叠加的，
 *      `.kpi-card.dispute` 的 `.dispute`、`:class="categoryFilter"` 的变量名、`.app-link-chevron`
 *      这类共享装饰类自身不写尺寸，逐类判会各记一条假「不可验」（首扫 251 里 89 条是这类）。
 *      `mergeElementSize` 按元素合并：每轴取最小可算值（修饰类真写小仍判红）、热区扩展取最大。
 *   🔴 2026-11-06 MA-157 收口第四处盲区：**样式只在 `<style scoped src="./x.page.css">` 或 @import 里**
 *      的页面（17 个）此前整页不进判据——`collectCssFor` 现在按引用者目录展开外置样式链，
 *      自检覆盖「src 指向 40rpx ⇒ undersized / 88rpx ⇒ 合规 / @import 链同抓 / 缺文件不崩」。
 *   🔴 2026-11-04 MA-159 修掉三处「恒放行」：
 *     ① 旧版要求「显式宽**且**显式高」否则直接 return false ⇒ `.aux-link`（padding 撑开）与
 *        `.app-btn--sm`（有高无宽）永远算不出来、也永远不判；现在**单边可证就判**，
 *        两边都算不出的归入 `unverifiable` 一档照样要让基线兜着。
 *     ② 旧版 `inset` 只取第一个值 ⇒ `inset: -28rpx 0` 被当成四向 28rpx（横向虚增 56rpx，假绿）。
 *        现在按 CSS 简写 1–4 值展开到四边，并接受无单位零。
 *     ③ 旧版 `if (size && …)` 让「类在别处定义 / 只有 padding」的类直接跳过；另外同一个标签
 *        同时写 `class` 与 `:class` 时只取第一个 ⇒ 模板字符串拼的 `app-btn--${size}` 整串丢失。
 *        现在两个属性都收，模板字符串留下的前缀按 `前缀*` 让该前缀下所有类都可点。
 *
 * 两条棘轮都只减不增（基线是脚本内显式常量，不是清单长度）。加豁免要逐条写理由（EXEMPT）。
 *
 * 自检：`--selftest` 用合成样式验判据（88 边界、单边可证、padding/满宽、inset 1–4 值展开、动态前缀）。
 * 打印：`--print` 列当前两档清单（`--all` 打全量）。
 * 复用：`parseClassSizes` / `collectClickableClasses` / `violationKind` / `expandInsetShorthand`
 * 已导出且 import 无副作用（main 只在本文件被直接执行时跑），审计复核可直接拿它解析真实文件。
 */
import { mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, relative, resolve } from 'node:path';

const ROOT = process.cwd();
const MIN_TOUCH_RPX = 88;
/**
 * 存量小热区基线（只减不增）。2026-11-03 首扫登记 5 处并已清零；
 * 2026-11-04 修完 MA-159 的三处盲区后重扫，判据变严 ⇒ **8 处可证不达标**，逐条都在 `--print` 里：
 *   consumer coupons .coupon-pick 高 48 / index .category-chip 52 / messages .subscribe-btn 64 /
 *   points .redeem-btn 60；merchant ReplenishLinesSection .scan-line 52 / mine .menu-cell 84；
 *   shared-uni app-button .app-btn--text 64、privacy-consent-modal .privacy-btn 80。
 * 2026-11-04 同一轮把这 8 处按「热区/视觉分离」修完（视觉尺寸不动、纵向热区扩到 88rpx、
 * 横向补 min-width: 88rpx 让判据可证）⇒ 本档归 0，改为「硬禁新增」。
 * 另一档 `UNVERIFIABLE_BASELINE` 是「量不出热区的可点类」（旧版当合规放行的那批），
 * 不是都算 bug，而是没证据说达标；随页面改到就补显式尺寸/满宽，把基线往下调。
 * 219→217（2026-11-06 MA-157）：merchant-mp orders/settlements 两页 `.aux-link` 补
 * `min-width: 88rpx` + `min-height: 32rpx`（与伪元素纵向 56rpx 合计 88）后两条边都可证 ⇒ 出档。
 * 217→303（2026-11-06 用户拍板「按推荐」收口盲区）：`collectCssFor` 现在会展开
 * `<style scoped src="./x.page.css">` 与 `@import`（此前 17 个页面**整页不进判据**）⇒
 * 一次性多看见 87 条不可验（另 4 条 undersized 已同批修到 92rpx，现为 0）。
 * 🔴 这是「判据变严后的重定基线」，不是放宽：收口前这 87 条是**静默排除**（更糟）；
 * 从此以后这 17 页与内联样式页同权，新增可点目标必须能算出热区。
 * 303→302→300（2026-11-06 MA-162）：第一刀 disputes `.reply-btn`；第二刀 prep-list `.tool-link` 与
 * self-replenish `.hint`；第三刀 orders `.filter-reset`（受上游 aux-link 热区与下方导出按钮夹击，
 * 只能向上/右扩，且必须 border-box + 固定 width——min-width 撑的是内容盒，会左移撞热区）；
 * 第四刀 pricing `.history-btn`（宽已达标、只补高度）⇒ 299→298。
 */
/**
 * 两条棘轮（都只减不增，2026-11-04 MA-159 之后分成两档）：
 *  - TOUCH_BASELINE：确定的小热区（可证的边 < 88rpx）。
 *  - TOUCH_UNVERIFIABLE_BASELINE：量不出热区的可点类（旧版把它们当合规静默放行）。
 *    这一档不是「都是 bug」，而是「没证据说它达标」——修法统一是补显式尺寸/满宽声明，让它可证。
 */
const TOUCH_BASELINE_DEFAULT = 0;
// 285→280（2026-11-10 上午）：warehouse-stocktake 重排后 4 个旧「不可验」类转为可验——
// save-btn→line-save / photo-add-btn→photo-add（min-height 88rpx / 160×160）、
// load-more 补满宽+min-height 88rpx、mode-opt→seg-item（min 276×88）；st-card 并入带尺寸的 .card。
// 280→279（2026-11-10 下午）：parseClassSizes 剥 CSS 注释修复「注释 ::after 字样毒化选择器解析」
// ——orders.vue .aux-export 假不可验转可验，连带纠正 HomeCartBar/HomeLanding/device-ad-banner 10 条同族误报。
// 279→278（2026-11-10 傍晚）：HEAD 实测即 278（补货页重排前后均 278，降 1 来自更早已提交改动，非本次）；
// replenishment 重排本身净效应为 0（删 hero-secondary 容器，clear-pill 仍有显式尺寸，新增 aux-pill 显式 88×88 可验）。
// 273→270（2026-11-20）：实名入口归位商户端，consumer-mp 删除 pages/realname（2 个 input + 提交按钮族的不可验项）；
// 新增的 merchant-mp 实名页只用 app-button / 带 min-height 88rpx 的 input，未引入新的不可验项。
// 270→269（2026-11-26）：HomeLanding 的券包入口与错误关闭按钮补足 88rpx 热区，不可验项各减 1。
// 269→267（2026-11-27 #54）：HomeCartBar 购物车主操作、再次开门与求助按钮补足可测热区。
// 267→266（2026-12-03 支付宝端）：首页「我的」改圆底人形图标后做热区/视觉分离——
// 外层 .landing-mine-hit 显式 88×88 可验，内层 76rpx 纯视觉不可点 ⇒ 不可验项 -1。
// 266→265（2026-12-08）：订单页底部「故障报修/帮助与客服」两个大 pill 按钮改为
// 首页同款一行小字辅助链接（用户拍板），pill 形态的两个不可验项随 DOM 删除消失。
// 265→263（2026-12-09）：d62a685d 订单详情删冗余客服双行入口 + 操作按钮区解耦客服配置——
// 「客服电话: xxx」行与「在线客服」按钮两个不可验项随 DOM 删除消失（门禁实测 263）。
// 261→260（2026-12-13 CB-103 图标批）：商家端柜机列表星标从字符「★」换成 <image> 后，
// 原 `.star`（靠字号撑宽、无显式尺寸）不再被算作可点类 —— 该不可验项随 DOM 变化消失。显式下调。
// 260→259（2026-12-13 CB-103 布局批）：消息中心行从全局 .wx-cell（只有 padding）换成
// 本页 .msg-row 并补 `width:100% + min-height:88rpx`（两轴可证）⇒ 该不可验项出档。显式下调。
// 259→258（2026-12-14 用户反馈「补货任务底色不同」）：「我的 → 现场作业」删掉 `.menu-cell.highlight`
// 整块后，该高亮态类不再出现在模板里 ⇒ 该不可验项随之消失。显式下调。
// 258→254（2026-12-14 用户「协议页面也要改」）：协议页删掉「相关条款」整块（4 个切换胶囊 + 帮助中心
// 文字链，共 5 个可点 text；其中 1 个原本就带 min-width 可验）⇒ 不可验项净减 4。显式下调。
// 254→251（2026-12-14 用户「两个页签要占一行」）：意见反馈页自绘 2 个胶囊页签改 app-underline-tabs
// （等分格 + 显式 88rpx 高，两轴可证）⇒ 这 2 个不可验项出档，另 1 项随旧样式一并消失。显式下调。
// 251→162（2026-12-14 判据升级为「按元素」）：旧判据把一个标签上的 class 拆成多个可点候选，
// 修饰类（`.kpi-card.dispute` 的 `.dispute`）、`:class="categoryFilter"` 这类变量名、
// 共享装饰类（`.app-link-chevron`）自身不写尺寸就被记成「不可验」⇒ 89 条是假阳性。
// 现在按元素合并全部 class 的尺寸（每轴取最小、热区扩展取最大）后再判，实测 162。
// 首批补热区（2026-12-14，商户端）：工作台 / 柜机 / 待办 / 我的 / 订单 / 争议 / 公告 / 确认弹窗 / 半屏面板
// 补显式两轴或伪元素扩展 ⇒ 162→134。
// 134→132（2026-12-14 用户拍板）：备货单两枚「最新在前 / 最早在前」合成一枚「排序：… ⇅」切换按钮，
// 两个不可验项随 DOM 合并消失。显式锁回。
// 132→44（2026-12-14 用户「继续清消费者端」）：消费者端全部可点目标补齐显式两轴 / 伪元素热区
// （首页 / 我的 / 登录 / 订单 / 订单详情 / 结果 / 充值 / 帮助 / 余额 / 会员 / 营销 / 消息 / 积分 /
//  实名 / 报修 / 反馈 / 争议 / 公告 + 首页目录/抽屉/申诉弹层等组件）⇒ 消费者端 0 条。
// 44→0（2026-12-14 用户「然后继续清」）：商户端组件与业务页（备货/钱包/账单/结算/拆账/盘点/团队/
// 视频/设备详情/定价/采购/补货/巡检/登录等）+ shared-uni（错误态/隐私弹窗/页签/导航返回）补齐
// 显式两轴或伪元素热区；最后 4 条是 app-button 宿主类（.login-submit/.app-btn-flex）与整行
// role=button（.line-row）及带 ::after 的 chip（.aux-link）⇒ 全端不可验清零。显式锁到 0。
const TOUCH_UNVERIFIABLE_BASELINE_DEFAULT = 0;

/**
 * E-R3-4：基线环境变量收紧。旧写法 `Number(env || 默认)` 有两个洞：
 *   ① env='abc' ⇒ NaN ⇒ 大于/小于比较恒 false ⇒ **静默绿**（棘轮整体失效，审计实测）；
 *   ② env 设大数 ⇒ 自由抬顶 ⇒「只减不增」被环境变量绕过。
 * 现在：env 存在但不是有限非负数 ⇒ 直接 FAIL（`${name} 非法`）；
 *       env 值高于脚本内基线 ⇒ FAIL（环境变量抬顶被禁止）；合法且 ≤ 基线才放行
 *      （允许下调 —— 下调后按普通棘轮判定照常跑，实测数多于新基线自然红）。
 * 空串/纯空白视同未设置（与旧 `||` 语义一致）。校验放 main() 内：import 本文件（审计复核）无副作用。
 */
function resolveBaseline(name, fallback) {
  const raw = process.env[name];
  if (raw === undefined || raw.trim() === '') return fallback;
  const n = Number(raw);
  if (!Number.isFinite(n) || n < 0) {
    console.error(
      `[check-mp-touch-target-ratchet] FAIL: 环境变量 ${name} 非法（"${raw}" 不是有限非负数）—— 拒绝按 NaN 静默绿`
    );
    process.exit(1);
  }
  if (n > fallback) {
    console.error(
      `[check-mp-touch-target-ratchet] FAIL: 环境变量 ${name}=${n} 高于脚本内基线 ${fallback} —— ` +
        '环境变量抬顶被禁止（基线只减不增，只允许下调）'
    );
    process.exit(1);
  }
  return n;
}

/** 逐条豁免：file + class + 原因（新增必须写清为什么允许小于 88rpx） */
const EXEMPT = [];

const SCOPES = [
  'clients/consumer-mp/src',
  'clients/merchant-mp/src',
  // MA-156：组件内部尺寸变体（如 app-button sm/compact 72rpx）此前是扫描盲区
  'packages/shared-uni/src/components'
];

function walk(dir, out = []) {
  if (!statExists(dir)) return out;
  for (const name of readdirSync(dir)) {
    if (name === 'node_modules' || name === 'dist' || name.startsWith('.')) continue;
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (/\.(vue|css|scss)$/.test(p)) out.push(p);
  }
  return out;
}

function statExists(p) {
  try {
    return statSync(p).isDirectory();
  } catch {
    return false;
  }
}

const CSS_VALUE_RE = /(?<![-\w])(width|height|min-width|min-height)\s*:\s*([0-9.]+)rpx/g;
/** 满宽（width:100% / left:0;right:0）⇒ 横向可证达标，不必知道具体 rpx */
const FULL_WIDTH_RE = /(?<![-\w])width\s*:\s*100%/;
/**
 * inset 简写要按 1–4 个值展开到四边（MA-159 实测缺陷：旧版只取第一个值，
 * `inset: -28rpx 0` 被当成四向 28rpx ⇒ 横向虚增 56rpx，哪天补了显式宽高就会假绿）。
 */
const INSET_RE =
  /(?:^|[;\s])inset\s*:\s*((?:-?[0-9.]+rpx|-?(?:0+\.0*|0))(?:\s+(?:-?[0-9.]+rpx|-?(?:0+\.0*|0))){0,3})/;

/** CSS 简写 1–4 值 ⇒ [top, right, bottom, left]（负值=向外扩，正值=向内缩，缩的不算热区） */
export function expandInsetShorthand(value) {
  const nums = value
    .trim()
    .split(/\s+/)
    .map((v) => {
      // rpx 值或无单位零（`inset: -28rpx 0` 里的 0 就是无单位，MA-159 实测必须吃下）
      const m = /^(-?[0-9.]+)(rpx)?$/.exec(v);
      if (!m) return NaN;
      const n = Number(m[1]);
      return m[2] || n === 0 ? n : NaN;
    });
  if (nums.some((n) => !Number.isFinite(n))) return null;
  if (nums.length === 1) return [nums[0], nums[0], nums[0], nums[0]];
  if (nums.length === 2) return [nums[0], nums[1], nums[0], nums[1]];
  if (nums.length === 3) return [nums[0], nums[1], nums[2], nums[1]];
  if (nums.length === 4) return nums;
  return null;
}

/**
 * 从样式文本抽 class ⇒ { width, height, minWidth, minHeight, hitV, hitH, fullWidth }
 * hitV / hitH = 伪元素负 inset 在纵/横两向的**合计**扩展量（有效热区 = 尺寸 + hit）。
 */
export function parseClassSizes(cssText) {
  const sizes = new Map();
  const touch = (name) => {
    const existing = sizes.get(name);
    if (existing) return existing;
    const created = {};
    sizes.set(name, created);
    return created;
  };
  // 🔴 先剥 CSS 注释（2026-11-10 实证缺陷）：注释不参与规则结构，但注释里出现「::after」「{」「,」
  // 等字样会毒化下面的块切分/伪元素判定—— orders.vue 在注释里写了「::after 与 .aux-link 同配方」，
  // 下一规则的 sel 里含这段注释 ⇒ pseudo 误匹配注释中的 ::after ⇒ head 截断后无类 ⇒
  // 整条主规则的 min-width/min-height 被静默丢弃（假「不可验」）。反向同理：注释里的
  // 「.a { width: 88rpx }」示例会注入假尺寸（假可验）。剥注释双向修复；等长替换保行号的
  // maskComments 只用于模板，这里无需行号、直接删。
  const clean = cssText.replace(/\/\*[\s\S]*?\*\//g, '');
  // 按规则块切：`sel { decls }`
  const blockRe = /([^{}]+)\{([^{}]*)\}/g;
  let m;
  while ((m = blockRe.exec(clean))) {
    const decls = m[2];
    for (const rawSel of m[1].split(',')) {
      const sel = rawSel.trim();
      if (!sel || sel.startsWith('@')) continue;
      const pseudo = sel.match(/::(after|before)\b/);
      // 只认「最后一个复合选择器」上的类：`.a .b` 的声明是给 .b 的，不该记到 .a 头上
      const head = pseudo ? sel.slice(0, pseudo.index) : sel;
      const lastCompound = head
        .split(/[\s>+~]+/)
        .filter(Boolean)
        .pop();
      const cls = lastCompound ? lastCompound.match(/\.[A-Za-z][\w-]*/g) : null;
      if (!cls) continue;
      if (pseudo) {
        // 伪元素只有在「绝对定位 + 负 inset」时才是热区扩展，否则是装饰（图形/圆点）
        if (!/position\s*:\s*absolute/.test(decls)) continue;
        const ins = decls.match(INSET_RE);
        if (!ins) continue;
        const sides = expandInsetShorthand(ins[1]);
        if (!sides) continue;
        // 正值是向内缩（装饰定位），不产生热区；负值按边分别累计
        const [t, r, b, l] = sides.map((v) => (v < 0 ? -v : 0));
        const hitV = t + b;
        const hitH = l + r;
        if (hitV === 0 && hitH === 0) continue;
        for (const c of cls) {
          const rec = touch(c.slice(1));
          rec.hitV = Math.max(rec.hitV || 0, hitV);
          rec.hitH = Math.max(rec.hitH || 0, hitH);
        }
        continue;
      }
      for (const c of cls) {
        const rec = touch(c.slice(1));
        if (FULL_WIDTH_RE.test(decls)) rec.fullWidth = true;
        let v;
        CSS_VALUE_RE.lastIndex = 0;
        while ((v = CSS_VALUE_RE.exec(decls))) {
          const [, prop, rawn] = v;
          const px = Number(rawn);
          if (!Number.isFinite(px)) continue;
          if (prop === 'width') rec.width = px;
          else if (prop === 'height') rec.height = px;
          else if (prop === 'min-width') rec.minWidth = px;
          else rec.minHeight = px;
        }
      }
    }
  }
  return sizes;
}

/** 模板里可点元素用到的 class 集合（@click 或 role="button"） */
/**
 * 取一个 .vue 的「全部样式文本」：内联 `<style>` 块 + `<style src="…">` 外置文件 + `@import` 链。
 *
 * 🔴 2026-11-06（MA-157 收口）：旧实现只读内联块，而 mp 侧有 17 个页面写
 * `<style scoped src="./x.page.css">`（这是项目标准写法，另见 check-vue-style-src-inline）⇒
 * 这些页面的可点类**一条都不进判据**（既不判小热区也不进不可验）。
 * 外部文件按「引用者所在目录」解析；深度 ≤ 5 且去环。文件不存在时静默跳过——
 * 真缺失会让构建先失败，本门禁不替构建报错。
 */
export function collectCssFor(file, text) {
  const seen = new Set();
  const expandImports = (css, baseDir, depth) => {
    let out = '';
    for (const m of css.matchAll(/@import\s+(?:url\()?["']([^"']+)["']\)?/g)) {
      out += '\n' + load(resolve(baseDir, m[1]), depth);
    }
    return out;
  };
  const load = (p, depth) => {
    if (depth > 5 || seen.has(p)) return '';
    seen.add(p);
    let css;
    try {
      css = readFileSync(p, 'utf8');
    } catch {
      return '';
    }
    return css + expandImports(css, dirname(p), depth + 1);
  };
  let css = [...text.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/gi)].map((x) => x[1]).join('\n');
  for (const m of text.matchAll(/<style[^>]*\bsrc\s*=\s*"([^"]+)"[^>]*>/gi)) {
    css += '\n' + load(resolve(dirname(file), m[1]), 0);
  }
  return css + expandImports(css, dirname(file), 1);
}

export function collectClickableClasses(tpl) {
  const out = new Set();
  // R5-E3：picker/navigator 也是真实点按目标（渲染为可点单元格），此前整类静默排除
  const tagRe = /<(view|text|button|image|a|label|checkbox|switch|picker|navigator)[^>]*>/gi;
  let m;
  while ((m = tagRe.exec(tpl))) {
    const tag = m[0];
    if (!/@click|@tap|role\s*=\s*"button"/.test(tag)) continue;
    // 🔴 同一个标签可能同时有 class 与 :class（app-button.vue 就是 `class="app-btn"` +
    // `:class="[...]"`），只取第一个会把模板字符串那串整个丢掉。
    const attrs = [...tag.matchAll(/\s:?class\s*=\s*"([^"]*)"/g)].map((x) => x[1]);
    if (!attrs.length) continue;
    for (const raw of attrs) {
      // 分隔符包含模板字符串的 `${` / `}`，否则 `app-btn--${size}` 会被切出 `app-btn--$`
      for (const c of raw.split(/[\s`'"${}]+/)) {
        // 模板字符串（`app-btn--${size}`）只会留下前缀 ⇒ 记成 `前缀*`，让该前缀下所有类都可点；
        // 否则 `.app-btn--sm` 这类真正的小热区永远进不了判据（MA-159 实测盲区）。
        if (/^[A-Za-z][\w-]*-+$/.test(c)) out.add(`${c}*`);
        else if (/^[A-Za-z][\w-]*$/.test(c)) out.add(c);
      }
    }
  }
  return out;
}

/**
 * 模板里**每个可点元素**的 class 列表（2026-12-14 判据升级，见文件头）。
 * 与 `collectClickableClasses` 的区别：不摊平，保留「同标签 → 同一组 class」的归属。
 */
export function collectClickableElements(tpl) {
  const out = [];
  const tagRe = /<(view|text|button|image|a|label|checkbox|switch|picker|navigator)[^>]*>/gi;
  let m;
  while ((m = tagRe.exec(tpl))) {
    const tag = m[0];
    if (!/@click|@tap|role\s*=\s*"button"/.test(tag)) continue;
    const attrs = [...tag.matchAll(/\s:?class\s*=\s*"([^"]*)"/g)].map((x) => x[1]);
    if (!attrs.length) continue;
    const classes = [];
    for (const raw of attrs) {
      for (const c of raw.split(/[\s`'"${}]+/)) {
        if (/^[A-Za-z][\w-]*-+$/.test(c)) classes.push(`${c}*`);
        else if (/^[A-Za-z][\w-]*$/.test(c)) classes.push(c);
      }
    }
    if (classes.length) out.push(classes);
  }
  return out;
}

/**
 * 元素级热区：同一标签上的 class 是**叠加**的（`.kpi-card.dispute` 的尺寸由 `.kpi-card` 给），
 * 逐类判会把修饰类/变量名/共享装饰类全记成「不可验」。
 * 合并规则：每个轴取「最小可算值」（修饰类真把元素写小照样判红），热区扩展取最大。
 * `前缀*` 是动态类（`app-btn--${size}`）⇒ 展开成该前缀下所有 CSS 类一起合并。
 */
export function mergeElementSize(sizes, classes) {
  let width;
  let height;
  let fullWidth = false;
  let hitV = 0;
  let hitH = 0;
  const apply = (s) => {
    const w = s.width ?? s.minWidth;
    if (typeof w === 'number') width = width === undefined ? w : Math.min(width, w);
    const h = s.height ?? s.minHeight;
    if (typeof h === 'number') height = height === undefined ? h : Math.min(height, h);
    if (s.fullWidth) fullWidth = true;
    hitV = Math.max(hitV, s.hitV || 0);
    hitH = Math.max(hitH, s.hitH || 0);
  };
  for (const cls of classes) {
    if (cls.endsWith('*')) {
      const p = cls.slice(0, -1);
      for (const [name, s] of sizes) if (name.startsWith(p)) apply(s);
      continue;
    }
    apply(effectiveSize(sizes, cls));
  }
  return { width, height, fullWidth, hitV, hitH };
}

/**
 * 判据分三档（MA-159：旧版要求「显式宽且显式高」，否则直接 return false ⇒
 * `.aux-link`（padding 撑开，无量可算）与 `.app-btn--sm`（有高无宽）**恒放行**）：
 *  - 'undersized'   ：任一可证的边 < 88rpx ⇒ 确定的小热区。
 *  - 'unverifiable' ：至少有一条边算不出来（无显式尺寸且非满宽）⇒ 不能当它合规。
 *  - null           ：两条边都可证且都达标。
 * 修法统一是「补显式尺寸或热区分离」，让判据能算得出。
 */
export function violationKind(size) {
  const hitV = size.hitV || 0;
  const hitH = size.hitH || 0;
  const h0 = size.height ?? size.minHeight;
  const w0 = size.width ?? size.minWidth;
  const h = typeof h0 === 'number' ? h0 + hitV : undefined;
  const w = typeof w0 === 'number' ? w0 + hitH : size.fullWidth ? Infinity : undefined;
  if (typeof h === 'number' && h < MIN_TOUCH_RPX) return 'undersized';
  if (typeof w === 'number' && w < MIN_TOUCH_RPX) return 'undersized';
  if (typeof h !== 'number' || typeof w !== 'number') return 'unverifiable';
  return null;
}

/**
 * 生效尺寸：BEM 修饰符 `x--y` 与基类 `x` 同时挂在元素上时，CSS 是**叠加**的。
 * 解析器按类各记一条（不做级联），会把 `.app-btn--sm` 判成「横向量不出」——假「不可验」。
 * 这里按命名约定把基类当默认值、修饰符自身声明的值优先（因此修饰符写小了照样判红）。
 */
export function effectiveSize(sizes, cls) {
  const own = sizes.get(cls) || {};
  const i = cls.indexOf('--');
  if (i <= 0) return own;
  const base = sizes.get(cls.slice(0, i));
  return base ? { ...base, ...own } : own;
}

function selfTest() {
  const cases = [
    { css: '.a{width:72rpx;height:72rpx}', cls: 'a', want: 'undersized', why: '72×72 明显小于 88' },
    { css: '.a{width:88rpx;height:88rpx}', cls: 'a', want: null, why: '正好 88 合规（边界）' },
    {
      css: '.a{width:40rpx}',
      cls: 'a',
      want: 'undersized',
      why: '只写宽也判得出：40rpx 宽必不达标（旧版在此 return false 放行）'
    },
    {
      css: '.a{height:72rpx}',
      cls: 'a',
      want: 'undersized',
      why: '有高无宽同样判：72rpx 高已不达标（= .app-btn--sm 真实形态）'
    },
    {
      css: '.a{padding:12rpx}',
      cls: 'a',
      want: 'unverifiable',
      why: 'padding 撑开、两向都量不出 ⇒ 不再静默放行（= .aux-link 真实形态）'
    },
    {
      css: '.a{padding:8rpx 16rpx}\n.a::after{content:"";position:absolute;inset:-28rpx 0}',
      cls: 'a',
      want: 'unverifiable',
      why: '纵向扩到可证但横向仍无量 ⇒ unverifiable，不许当合规'
    },
    { css: '.a{width:200rpx;min-height:88rpx}', cls: 'a', want: null, why: 'min-height 达标' },
    {
      css: '.a{width:200rpx;height:96rpx}',
      cls: 'a',
      want: null,
      why: '宽条 + 高达标'
    },
    {
      css: '.a{width:100%}',
      cls: 'a',
      want: 'unverifiable',
      why: '满宽可证横向，但高度无量 ⇒ 仍不可验'
    },
    {
      css: '.a{width:44rpx;height:44rpx}\n.a::after{content:"";position:absolute;inset:-22rpx}',
      cls: 'a',
      want: null,
      why: '单值 inset 四向扩 22 ⇒ 44+44=88（.stepper-btn 惯用法）'
    },
    {
      css: '.a{width:44rpx;height:44rpx}\n.a::after{content:"";position:absolute;inset:4rpx}',
      cls: 'a',
      want: 'undersized',
      why: '正 inset 是内缩不是热区 ⇒ 仍判违规'
    },
    {
      css: '.a{width:44rpx;height:44rpx}\n.a::after{content:"";width:10rpx;height:10rpx}',
      cls: 'a',
      want: 'undersized',
      why: '非绝对定位的伪元素是装饰 ⇒ 仍判违规'
    },
    {
      css: '.a{width:32rpx;height:32rpx}\n.a-hit{width:88rpx;height:88rpx}',
      cls: 'a-hit',
      want: null,
      why: '热区/视觉分离：外层达标'
    },
    {
      css: '.a{width:200rpx;height:88rpx}\n.a .b{width:64rpx;height:6rpx}',
      cls: 'a',
      want: null,
      why: '后代选择器的声明不该记到父类（曾误伤 tool-item）'
    },
    {
      css: '.a{width:200rpx;height:88rpx}\n.a.is-x::after{width:64rpx;height:6rpx}',
      cls: 'a',
      want: null,
      why: '装饰性伪元素不污染基类尺寸'
    },
    {
      css: '.app-btn{min-height:88rpx;min-width:88rpx}\n.app-btn--sm{height:72rpx}\n.app-btn--sm::after{content:"";position:absolute;inset:-8rpx}',
      cls: 'app-btn--sm',
      want: null,
      why: 'BEM 修饰符继承基类：88 宽 + (72+16) 高 ⇒ 达标（旧版按类各记 ⇒ 假不可验）'
    },
    {
      css: '.app-btn{min-height:88rpx;min-width:88rpx}\n.app-btn--bad{height:40rpx}',
      cls: 'app-btn--bad',
      want: 'undersized',
      why: '修饰符自己写小了仍判红：继承只补默认值，不掩盖覆盖'
    },
    {
      css: '/* 说明里提到 ::after 与 .a 同配方 */\n.a{min-width:88rpx;min-height:32rpx}\n.a::after{content:"";position:absolute;inset:-28rpx 0}',
      cls: 'a',
      want: null,
      why: 'CSS 注释里的「::after」字样不毒化下一规则的解析（orders.vue .aux-export 实证：旧版把主规则 sel 截断成无类文本，min-* 被静默丢弃 ⇒ 假不可验）'
    },
    {
      css: '/* 示例：.fake{width:88rpx;height:88rpx} */\n.a{padding:12rpx}',
      cls: 'fake',
      want: 'unverifiable',
      why: '注释里的示例规则不注入假尺寸（旧版会把 .fake 当真实规则解析 ⇒ 假可验）'
    }
  ];
  let bad = 0;
  for (const c of cases) {
    const got = violationKind(effectiveSize(parseClassSizes(c.css), c.cls));
    const ok = got === c.want;
    if (!ok) bad++;
    console.log(`  [${ok ? 'ok' : 'BAD'}] ${c.why} ⇒ ${got}`);
  }
  // 2026-12-14 元素级合并：同一个标签上的 class 是叠加的，逐类判会把修饰类/变量名记成假「不可验」
  const elCases = [
    {
      css: '.card{min-width:88rpx;min-height:88rpx}\n.link{color:red}',
      classes: ['card', 'link'],
      want: null,
      why: '修饰类自身没尺寸，尺寸由同标签的 .card 给 ⇒ 不该记不可验'
    },
    {
      css: '.chip{min-width:88rpx;min-height:88rpx}\n.sm{height:40rpx}',
      classes: ['chip', 'sm'],
      want: 'undersized',
      why: '修饰类真把元素写小仍判红（每轴取最小可算值）'
    },
    {
      css: '.row{padding:12rpx}',
      classes: ['row', 'active'],
      want: 'unverifiable',
      why: '整组 class 都没有显式尺寸时仍算不可验（不因合并而放行）'
    },
    {
      css: '.app-btn{min-width:88rpx;min-height:88rpx}\n.app-btn--sm{height:72rpx}',
      classes: ['app-btn--*'],
      want: 'undersized',
      why: '动态前缀（app-btn--${size}）展开后照样参与合并判定'
    }
  ];
  for (const c of elCases) {
    const got = violationKind(mergeElementSize(parseClassSizes(c.css), c.classes));
    const ok = got === c.want;
    if (!ok) bad++;
    console.log(`  [${ok ? 'ok' : 'BAD'}] 元素级 ${c.why} ⇒ ${got}`);
  }
  // inset 简写按边展开（MA-159 第二个缺陷：旧版只取首值 ⇒ -28rpx 0 被当成四向 28）
  const insetCases = [
    { v: '-28rpx 0', want: [56, 0], why: '两值：纵向 28×2、横向 0' },
    { v: '-10rpx -20rpx', want: [20, 40], why: '两值反向：纵向 10×2、横向 20×2' },
    { v: '-4rpx -8rpx -12rpx -16rpx', want: [16, 24], why: '四值：上下 4+12、左右 16+8' },
    { v: '-6rpx', want: [12, 12], why: '单值四向' },
    { v: '4rpx', want: [0, 0], why: '正值不加分' }
  ];
  for (const c of insetCases) {
    const css = `.a{width:10rpx;height:10rpx}\n.a::after{content:"";position:absolute;inset:${c.v}}`;
    const rec = parseClassSizes(css).get('a') || {};
    const got = [rec.hitV || 0, rec.hitH || 0];
    const ok = got[0] === c.want[0] && got[1] === c.want[1];
    if (!ok) bad++;
    console.log(`  [${ok ? 'ok' : 'BAD'}] inset 展开 ${c.why} ⇒ hitV=${got[0]} hitH=${got[1]}`);
  }
  const clickable = collectClickableClasses('<view class="a b" @click="x">');
  console.log(`  [${clickable.has('a') && clickable.has('b') ? 'ok' : 'BAD'}] 模板可点 class 抽取`);
  const dyn = collectClickableClasses('<button :class="`app-btn--${size}`" @click="x">');
  const dynOk = dyn.has('app-btn--*');
  console.log(
    `  [${dynOk ? 'ok' : 'BAD'}] 模板字符串类名按前缀采集（app-btn--* ⇒ app-btn--sm 才会被判）`
  );
  // 外置样式必须被展开（MA-157 收口判据）：`<style src>` 与 @import 两条链都要能算出尺寸
  const tmp = mkdtempSync(join(tmpdir(), 'touch-ratchet-'));
  const srcCases = [];
  try {
    writeFileSync(join(tmp, 'small.page.css'), '.btn{width:40rpx;height:40rpx}');
    writeFileSync(join(tmp, 'ok.page.css'), '.btn{width:88rpx;height:88rpx}');
    writeFileSync(join(tmp, 'imported.css'), '.btn{width:40rpx;height:40rpx}');
    writeFileSync(
      join(tmp, 'chain.page.css'),
      '@import "./imported.css";\n.ok{width:88rpx;height:88rpx}'
    );
    const vue = (src) =>
      `<template><view class="btn" @click="x"></view></template>\n<style scoped src="${src}"></style>`;
    const kindOf = (css, cls) => violationKind(effectiveSize(parseClassSizes(css), cls));
    srcCases.push([
      '<style src> 指向 40rpx ⇒ undersized',
      kindOf(collectCssFor(join(tmp, 'a.vue'), vue('./small.page.css')), 'btn') === 'undersized'
    ]);
    srcCases.push([
      '<style src> 指向 88rpx ⇒ 合规',
      kindOf(collectCssFor(join(tmp, 'b.vue'), vue('./ok.page.css')), 'btn') === null
    ]);
    srcCases.push([
      '@import 链里的 40rpx 同样被抓到',
      kindOf(collectCssFor(join(tmp, 'c.vue'), vue('./chain.page.css')), 'btn') === 'undersized'
    ]);
    srcCases.push([
      'src 文件缺失不崩、返回空样式',
      collectCssFor(join(tmp, 'd.vue'), vue('./nope.css')).trim() === ''
    ]);
  } finally {
    try {
      rmSync(tmp, { recursive: true, force: true });
    } catch (e) {
      console.warn(
        `[check-mp-touch-target-ratchet] WARN 沙箱清理失败（best-effort，不改变已定版结果）：${tmp}（${e?.message ?? e}）`
      );
    }
  }
  for (const [why, ok] of srcCases) {
    if (!ok) bad++;
    console.log(`  [${ok ? 'ok' : 'BAD'}] ${why}`);
  }
  if (bad || !clickable.has('a') || !dynOk) {
    console.error('[selftest] FAIL');
    process.exit(1);
  }
  console.log('[selftest] 判据用例通过');
}

function main() {
  if (process.argv.includes('--selftest')) return selfTest();
  const BASELINE = resolveBaseline('TOUCH_BASELINE', TOUCH_BASELINE_DEFAULT);
  const UNVERIFIABLE_BASELINE = resolveBaseline(
    'TOUCH_UNVERIFIABLE_BASELINE',
    TOUCH_UNVERIFIABLE_BASELINE_DEFAULT
  );
  const files = SCOPES.flatMap((s) => walk(join(ROOT, s)));
  const undersized = new Map();
  const unverifiable = new Map();
  for (const f of files) {
    // 2026-12-14：判据按「元素」而不是「类」——.css 文件没有模板，直接跳过
    if (/\.css$/.test(f)) continue;
    const text = readFileSync(f, 'utf8');
    const cssText = collectCssFor(f, text);
    if (!cssText.trim()) continue;
    const sizes = parseClassSizes(cssText);
    const rel = relative(ROOT, f).replaceAll('\\', '/');
    for (const classes of collectClickableElements(text)) {
      const size = mergeElementSize(sizes, classes);
      const kind = violationKind(size);
      if (!kind) continue;
      if (EXEMPT.some((e) => e.file === rel && classes.includes(e.class))) continue;
      const label = classes.join('.');
      const row = { file: rel, class: label, ...size };
      (kind === 'undersized' ? undersized : unverifiable).set(`${rel}#${label}`, row);
    }
  }
  const uRows = [...undersized.values()].sort((a, b) => a.file.localeCompare(b.file));
  const vRows = [...unverifiable.values()].sort((a, b) => a.file.localeCompare(b.file));
  const fmt = (r) =>
    `  - ${r.file} .${r.class} 宽=${r.width ?? r.minWidth ?? (r.fullWidth ? '100%' : '未写')}` +
    ` 高=${r.height ?? r.minHeight ?? '未写'} 伪元素扩 纵${r.hitV || 0}/横${r.hitH || 0}rpx`;

  const showAll = process.argv.includes('--all');
  if (process.argv.includes('--print')) {
    console.log(`小热区（可证不达标）${uRows.length} 处（基线 ${BASELINE}）：`);
    for (const r of showAll ? uRows : uRows.slice(0, 15)) console.log(fmt(r));
    console.log(`\n量不出热区的可点类 ${vRows.length} 处（基线 ${UNVERIFIABLE_BASELINE}）：`);
    for (const r of showAll ? vRows : vRows.slice(0, 15)) console.log(fmt(r));
  }
  const problems = [];
  if (uRows.length > BASELINE) {
    problems.push(
      `小热区 ${uRows.length} > 基线 ${BASELINE}（只减不增）：\n` +
        uRows.slice(0, 10).map(fmt).join('\n')
    );
  } else if (uRows.length < BASELINE) {
    problems.push(
      `小热区实测 ${uRows.length} < 基线 ${BASELINE}：请把 BASELINE 下调到 ${uRows.length}。`
    );
  }
  if (vRows.length > UNVERIFIABLE_BASELINE) {
    problems.push(
      `量不出热区的可点类 ${vRows.length} > 基线 ${UNVERIFIABLE_BASELINE}：新增的可点目标必须能算出热区` +
        `（写显式 width/height 或 min-*，或满宽 width:100%），不能靠「判据看不见」过关：\n` +
        vRows.slice(0, 10).map(fmt).join('\n')
    );
  } else if (vRows.length < UNVERIFIABLE_BASELINE) {
    problems.push(
      `不可验实测 ${vRows.length} < 基线 ${UNVERIFIABLE_BASELINE}：请把 TOUCH_UNVERIFIABLE_BASELINE 下调到 ${vRows.length}。`
    );
  }
  if (problems.length) {
    console.error(
      `[check-mp-touch-target-ratchet] FAIL（阈值 ${MIN_TOUCH_RPX}rpx，扫 ${files.length} 文件）：\n` +
        problems.map((p) => `• ${p}`).join('\n') +
        `\n  修法：可点元素短边提到 ${MIN_TOUCH_RPX}rpx；视觉要小就用「热区/视觉分离」` +
        `（外层 hit 容器 + 负 inset，参考 shared-uni help-tip）；` +
        `横向靠内容撑开的链接请补 min-width 或改满宽块级。`
    );
    process.exit(1);
  }
  console.log(
    `[check-mp-touch-target-ratchet] OK：小热区 ${uRows.length}/${BASELINE}、不可验 ${vRows.length}/${UNVERIFIABLE_BASELINE}` +
      `（阈值 ${MIN_TOUCH_RPX}rpx，扫 ${files.length} 文件）`
  );
}

// 只有直接执行才跑 main：被 import（测试 / 审计复核）时不能有副作用
const invokedDirectly = (process.argv[1] || '')
  .replaceAll('\\', '/')
  .endsWith('check-mp-touch-target-ratchet.mjs');
if (invokedDirectly) main();
