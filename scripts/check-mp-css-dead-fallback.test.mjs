#!/usr/bin/env node
/**
 * `check-mp-css-dead-fallback.mjs` 的负向用例（防恒真 / 恒假）。
 *
 *   node scripts/check-mp-css-dead-fallback.test.mjs
 */
import {
  BASELINES,
  classifyUsages,
  collectUsages,
  evaluateCounts,
  pageBlockDecls,
  parseDecls,
  stripCssComments,
  styleSegments,
  themeDecls
} from './check-mp-css-dead-fallback.mjs';

const TAG = '[check-mp-css-dead-fallback.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) themeDecls 只认 :root 块（块外声明不算全局令牌）
{
  const css = ':root {\n  --a: #111;\n}\n.dark {\n  --b: #222;\n}';
  const t = themeDecls(css);
  assert(t.has('--a') && t.get('--a') === '#111', ':root 内的令牌应解析出来');
  assert(!t.has('--b'), ':root 块外的声明不算全局令牌');
  assert(themeDecls('no root here').size === 0, '无 :root 必须返回空表（防恒真）');
}

// 2) pageBlockDecls：无 page 选择器必须返回空表；花括号配平
{
  assert(pageBlockDecls('no page selector here').size === 0, '无 page 块必须返回空表（防恒真）');
  const app = 'x\npage,\nuni-page-body {\n  --a: #fff;\n  .nested { --b: #000; }\n}\n';
  const p = pageBlockDecls(app);
  assert(p.has('--a') && p.has('--b'), 'page 块内（含嵌套块）声明都应解析');
}

// 3) styleSegments：.vue 只取 <style> 块 —— 脚本里的同名字符串不算样式用法
{
  const vue = [
    '<script setup>',
    "const s = 'var(--x, #fff)';",
    '</script>',
    '<style scoped>',
    '.a { color: var(--y, #000); }',
    '</style>'
  ].join('\n');
  const segs = styleSegments('a.vue', vue);
  assert(segs.length === 1, '应只切出 1 个 style 块');
  const tokens = collectUsages(segs[0].text).map((u) => u.token);
  assert(tokens.includes('--y') && !tokens.includes('--x'), '脚本里的 var() 不得被算作样式用法');
  assert(styleSegments('a.css', '.a{color:var(--z)}').length === 1, '.css 整文件算一个片段');
}

// 4) collectUsages：括号配平 + 嵌套兜底 + 无兜底
{
  const us = collectUsages('.a{color:var(--a, var(--b, #fff));background:var(--c)}');
  assert(us.length === 2, '应解析出 2 处 var()');
  assert(us[0].token === '--a' && us[0].fallback === 'var(--b, #fff)', '嵌套兜底应完整保留');
  assert(us[1].token === '--c' && us[1].fallback === null, '无兜底应记为 null');
}

// 5) classifyUsages：三条判据的方向
{
  const theme = parseDecls('--t: #111;');
  const page = parseDecls('--p: #222;');
  const anywhere = new Set(['--local']);
  const r = classifyUsages({
    usages: [
      { token: '--t', fallback: '#999' }, // R1 死兜底
      { token: '--t', fallback: null }, // 干净
      { token: '--p', fallback: '#222' }, // R2 对齐 ⇒ 干净
      { token: '--p', fallback: '#333' }, // R2 未对齐
      { token: '--local', fallback: '#444' }, // 组件局部声明 ⇒ 不算未声明
      { token: '--nope', fallback: '#555' }, // R3 未声明
      { token: '--nope2', fallback: null } // R3 未声明（无兜底也算）
    ],
    theme,
    page,
    anywhere
  });
  assert(r.dead.length === 1 && r.dead[0].token === '--t', 'theme 令牌带兜底必须判死兜底');
  assert(
    r.misaligned.length === 1 && r.misaligned[0].token === '--p',
    'page-only 兜底不等于声明值必须判未对齐'
  );
  assert(r.undeclared.length === 2, '未声明令牌必须判出（含无兜底形态）');
  assert(!r.undeclared.some((u) => u.token === '--local'), '组件局部声明的令牌不算未声明');
}

// 6) 判据方向（防恒假）：端到端跑一遍「有死兜底」必须判红、「干净」必须不判红
{
  const theme = parseDecls('--t: #111;');
  const page = parseDecls('--p: #222;');
  const anywhere = new Set(['--t', '--p']);
  const dirty = '.a{color:var(--t, #999)}';
  const clean = '.a{color:var(--t);background:var(--p, #222)}';
  const d = classifyUsages({ usages: collectUsages(dirty), theme, page, anywhere });
  assert(d.dead.length === 1, '有死兜底的样本必须判红');
  const c = classifyUsages({ usages: collectUsages(clean), theme, page, anywhere });
  assert(c.dead.length + c.misaligned.length + c.undeclared.length === 0, '干净样本不得误报');
}

// 7) evaluateCounts：棘轮双向（超基线红、低于基线也红、等于绿）
{
  assert(
    evaluateCounts(
      { dead: 1, misaligned: 0, undeclared: 0 },
      { dead: 0, misaligned: 0, undeclared: 0 }
    ).length === 1,
    '超基线必须红'
  );
  assert(
    evaluateCounts(
      { dead: 0, misaligned: 0, undeclared: 0 },
      { dead: 5, misaligned: 0, undeclared: 0 }
    ).length === 1,
    '低于基线必须红（改进须显式锁回）'
  );
  assert(
    evaluateCounts(
      { dead: 5, misaligned: 0, undeclared: 0 },
      { dead: 5, misaligned: 0, undeclared: 0 }
    ).length === 0,
    '等于基线必须绿'
  );
}

// 8) 基线自身：consumer-mp 必须零容忍（防止有人把存量塞进基线）
{
  assert(
    BASELINES['consumer-mp'].dead === 0 &&
      BASELINES['consumer-mp'].misaligned === 0 &&
      BASELINES['consumer-mp'].undeclared === 0,
    'consumer-mp 基线必须全 0（零容忍）'
  );
}

// 9) merchant-mp 基线是「存量冻结、只减不增」：三项必须是非负整数，且改动基线时
//    必须同批更新本断言（判据类改动必须同批动负向夹具 —— S8③）。
//    2026-12-13 CB-103 商家端度量统一批：dead 625→564、undeclared 12→10、misaligned 仍 3。
//    2026-12-13 CB-103 布局批：dead 552→481、undeclared 10→9、misaligned 仍 3。
//    2026-12-13 CB-103 首页顶栏批：dead 481→479（问候语去渐变时删掉两处死兜底）。
//    2026-12-13 CB-103 数字居中批：dead 479→471（钱包余额卡居中时清掉 8 处死兜底）。
//    2026-12-14 补货任务高亮块删除：dead 471→470（连同该块内一处已声明令牌的死兜底）。
//    2026-12-14 柜机页操作条并入搜索行：dead 470→469（.toolbar/.tool-* 整块删除带走 1 处）。
//    2026-12-14 R1 全量清理：dead 469→0、misaligned 3→0（theme 令牌已全部同步进 page 块，兜底恒不生效）。
//    2026-12-14 R3 收口：undeclared 9→0（orders 改 --card-bg/--card-border、settlement-detail 改
//    --color-warning/--warning-soft/--danger-soft，另 2 条 CSS 注释示例改由判据剔除）⇒ merchant 三项全 0。
{
  const m = BASELINES['merchant-mp'];
  assert(m, 'merchant-mp 基线必须存在');
  for (const key of ['dead', 'misaligned', 'undeclared']) {
    assert(Number.isInteger(m[key]) && m[key] >= 0, `merchant-mp.${key} 必须是非负整数`);
  }
  assert(
    m.dead === 0 && m.misaligned === 0 && m.undeclared === 0,
    `merchant-mp 基线应与门禁内冻结值一致（当前 ${JSON.stringify(m)}）；` +
      '改进后请同批更新门禁 BASELINES 与本断言'
  );
}

// 10) CSS 注释里的 var() 不算用法（2026-12-14 实测 9 条 R3 里 2 条是注释示例）
//     —— 防止「解释收口原因」被当成「又写回死兜底」而误报；注释去掉后行号必须不变。
{
  const withComment = [
    '.a {',
    '  /* 原写法 var(--color-fill, #f7f8fa) 已收口 */',
    '  color: var(--brand);',
    '}'
  ].join('\n');
  const us = collectUsages(withComment);
  assert(us.length === 1 && us[0].token === '--brand', '注释里的 var() 不得被算作样式用法');
  const t = classifyUsages({
    usages: us,
    theme: parseDecls('--brand: #0d9488;'),
    page: new Map(),
    anywhere: new Set(['--brand'])
  });
  assert(
    t.dead.length + t.misaligned.length + t.undeclared.length === 0,
    '注释里的未声明令牌示例不得触发 R3'
  );
  const lineOf = (src, needle) => src.slice(0, src.indexOf(needle)).split('\n').length;
  assert(
    lineOf(stripCssComments(withComment), 'color:') === lineOf(withComment, 'color:'),
    '剥注释用等长空白替换 ⇒ 行号必须不变'
  );
}

console.log(`${TAG} ${checks} 项断言通过`);
