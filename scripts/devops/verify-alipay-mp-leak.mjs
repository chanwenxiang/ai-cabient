/**
 * check-alipay-mp-leak 门禁的负向验证（铁律 75：门禁判据必须能红）。
 *
 * 三态同 verify-alipay-shell-gate：⓪ 基线绿 → ① 逐条注入真违规（每条单独挣红）
 * → ② 还原绿 → ③ 主入口严格档 + 沙箱已删。全程只写沙箱副本，不碰真实 dist 产物。
 *
 * 因为 mp-alipay 产物是 gitignore 的（CI 不构建、本机才可能有），负向验证**不依赖
 * 真实产物**：用沙箱目录构造最小产物树，喂给 checkLeak 纯函数 + 主入口严格档。
 * 锚点失配 = 抛错（探针与判据脱钩必须重新对准）。
 *
 * 用法：node scripts/devops/verify-alipay-mp-leak.mjs
 */
import { mkdirSync, writeFileSync, existsSync, readFileSync, readdirSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { runAsync } from '../lib/async-spawn.mjs';
import { checkLeak } from '../check-alipay-mp-leak.mjs';
import { cleanupSandboxesBestEffort, makeSandbox } from '../lib/gate-sandbox.mjs';

const ROOT = resolve(import.meta.dirname, '..', '..');
const GATE_REL = 'scripts/check-alipay-mp-leak.mjs';
let SANDBOX = '';
const createdDirs = [];

function mk(rel, content) {
  const p = join(SANDBOX, rel);
  mkdirSync(dirname(p), { recursive: true });
  writeFileSync(p, content, 'utf8');
  return p;
}

/** 构造一个「干净」的最小产物树：8 个无泄漏 axml + 无泄漏 app.json。 */
function buildCleanTree({ sourceMode = 'all' } = {}) {
  SANDBOX = makeSandbox('alipay-mp-leak', join(ROOT, '.tmp'));
  createdDirs.push(SANDBOX);
  mkdirSync(SANDBOX, { recursive: true });
  mk('app.json', JSON.stringify({ pages: ['pages/index/index'], window: {} }));
  for (let i = 0; i < 8; i += 1) {
    mk(`pages/p${i}/p${i}.axml`, `<view class="page">支付宝端内容 ${i}</view>\n`);
  }
  // A8 豁免边界基线：字典条目 + 平台守卫死分支不得误报红
  mk(
    'common/vendor.js',
    `const DICT={pay_channel:{WECHAT:'微信',PAYSCORE:'微信支付分'}};` +
      `const label=isMpAlipay?'免密支付':'微信支付分';\n`
  );
  // A-8 基线：干净的页面级 defaultTitle 不得误报红
  mk('pages/p0/p0.json', JSON.stringify({ defaultTitle: '订单' }));
  mk('pages.json', JSON.stringify({ pages: [{ style: { navigationBarTitleText: '订单' } }] }));
  // 源码面塌陷注入：建全新沙箱但不摆源码根（等价于旧版删除 src/packages/clients）
  if (sourceMode === 'none') return;
  if (sourceMode === 'one') {
    mk('src/clean-a.ts', `export const a = '免密支付';\n`);
    return;
  }
  // 源码脚本面基线：条件编译裁掉的微信文案、守卫死分支、注释均不得误报红
  // shared-dict 字典条目基线：条目本体不判（渲染收口另查）
  mk(
    'packages/shared-dict/src/index.ts',
    `export const DICT={pay_channel:{WECHAT:'微信',PAYSCORE:'微信支付分'}};\n`
  );
  // 模板面基线：条件编译裁掉的微信模板 + 守卫行不得误报红
  mk(
    'src/guarded.vue',
    `<template><!-- #ifndef MP-ALIPAY --><view>微信支付分</view><!-- #endif -->` +
      `<view v-if="isMpWeixin">微信</view><view>免密支付</view></template>` +
      `<script setup>const x=1;</script>\n`
  );
  // 收口基线：pay-channel-label 精确路径直调渠道字典不判（中性化在该文件内）；
  // 其他文件直渲染仍由「源码字典直渲染」注入挣红，同名文件别处不豁免。
  mk(
    'clients/consumer-mp/src/utils/pay-channel-label.ts',
    `export const label = displayLabel('pay_channel', 'ALIPAY', '未知渠道');\n`
  );
  mk(
    'src/guarded.ts',
    `// 微信注释不判\nconst a=isMpAlipay?'其他渠道':'微信';\n` +
      `// #ifndef MP-ALIPAY\nconst b='微信支付分';\n// #endif\n` +
      `const c=platform!=='alipay'?'微信免密':'支付宝免密';\n`
  );
  // 源码面最小文件数锚（MIN_SOURCE_FILES=8）基线：干净树源码文件须达锚，
  // 否则基线绿会被「扫描面塌陷」判据误红。现有 4 个 + 以下 4 个 = 8。
  mk('src/clean-a.ts', `export const a = '免密支付';\n`);
  mk('src/clean-b.ts', `export const b = '支付宝';\n`);
  mk(
    'src/clean-c.vue',
    `<template><view>免密支付</view></template><script setup>const x=1;</script>\n`
  );
  mk('packages/shared-uni/src/clean.ts', `export const c = '其他渠道';\n`);
}

/** 读取沙箱当前产物树的 axml 内容 + app.json。 */
function sandboxAxmls() {
  const axmls = [];
  const jsFiles = [];
  const jsonFiles = [];
  const sourceFiles = [];
  const titleFiles = [];
  (function walk(dir) {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.endsWith('.axml')) {
        axmls.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      } else if (e.name.endsWith('.js')) {
        jsFiles.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      } else if (e.name === 'pages.json') {
        // 必须排在通用 .json 之前：旧顺序把 pages.json 吞进 jsonFiles，
        // titleFiles 恒空、checkTitleLeak 从未被自测覆盖，标题注入只报
        // 「页面标题（defaultTitle）泄漏」与 expect「页面标题泄漏」失配。
        titleFiles.push({ rel: 'pages.json', text: readFileSync(p, 'utf8') });
      } else if (e.name.endsWith('.json') && e.name !== 'app.json') {
        jsonFiles.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      } else if (e.name.endsWith('.vue') || e.name.endsWith('.ts')) {
        sourceFiles.push({
          rel: relative(SANDBOX, p).replaceAll('\\', '/'),
          text: readFileSync(p, 'utf8')
        });
      }
    }
  })(SANDBOX);
  const appJsonPath = join(SANDBOX, 'app.json');
  return {
    axmls,
    jsFiles,
    jsonFiles,
    sourceFiles,
    titleFiles,
    appJson: existsSync(appJsonPath) ? readFileSync(appJsonPath, 'utf8') : null,
    hasDist: true
  };
}

async function runGate() {
  const r = await runAsync(process.execPath, [resolve(ROOT, GATE_REL), SANDBOX], { cwd: ROOT });
  if (r.spawnError) throw new Error(`门禁子进程起不来（${r.spawnError}）`);
  return { code: r.status, out: `${r.stdout}${r.stderr}` };
}

const INJECTS = [
  {
    name: 'axml 模板泄漏「微信」',
    inject: () => {
      writeFileSync(
        join(SANDBOX, 'pages', 'p0', 'p0.axml'),
        `<view>请开通微信支付分</view>\n`,
        'utf8'
      );
    },
    expect: '微信'
  },
  {
    name: 'axml 模板泄漏「支付分」',
    inject: () => {
      writeFileSync(
        join(SANDBOX, 'pages', 'p1', 'p1.axml'),
        `<text>开通支付分免密</text>\n`,
        'utf8'
      );
    },
    expect: '支付分'
  },
  {
    name: 'axml 模板泄漏「服务号」',
    inject: () => {
      writeFileSync(
        join(SANDBOX, 'pages', 'p2', 'p2.axml'),
        `<text>绑定服务号通知</text>\n`,
        'utf8'
      );
    },
    expect: '服务号'
  },
  {
    name: 'axml 模板泄漏「不做支付宝」历史死文案',
    inject: () => {
      writeFileSync(
        join(SANDBOX, 'pages', 'p3', 'p3.axml'),
        `<text>当前版本不做支付宝</text>\n`,
        'utf8'
      );
    },
    expect: '不做支付宝'
  },
  {
    name: '产物 JS 无条件泄漏「微信原路退回」',
    inject: () => {
      mk('pages/p0/p0.js', `const hint = '退款渠道：微信原路退回';\n`);
    },
    expect: '微信原路退回'
  },
  {
    name: '源码字典直渲染 pay_channel',
    inject: () => {
      mk('src/bad.vue', `<script>displayLabel('pay_channel', ch, '')</script>\n`);
    },
    expect: 'pay_channel'
  },
  {
    name: '中危65 Unicode 转义泄漏',
    inject: () => {
      mk('src/bad-escape.ts', "export const label='\\u5fae\\u4fe1支付';\n");
    },
    expect: '微信'
  },
  {
    name: '中危65 字符串拼接泄漏',
    inject: () => {
      mk('src/bad-concat.ts', "export const label='微'+'信支付';\n");
    },
    expect: '微信'
  },
  {
    name: '中危65 alias 直渲染 pay_channel',
    inject: () => {
      mk(
        'src/bad-alias.ts',
        "import { displayLabel as dl } from 'x'; export const l=dl('pay_channel', ch, '');\n"
      );
    },
    expect: 'pay_channel'
  },
  {
    name: '页面 json defaultTitle 泄漏「微信支付分」（A-8）',
    inject: () => {
      mk('pages/p1/p1.json', JSON.stringify({ defaultTitle: '开通微信支付分' }));
    },
    expect: 'defaultTitle'
  },
  {
    name: '产物 JS 无关守卫提及不豁免（A-8 旧 400 字符窗口假豁免）',
    inject: () => {
      mk(
        'pages/p0/p0.js',
        `let isMpAlipay=false;isMpAlipay=true;const hint='可开通微信支付分先享后付';\n`
      );
    },
    expect: '微信支付分'
  },
  {
    name: '产物 JS 守卫活分支不豁免（A-8 isMpAlipay 时正渲染）',
    inject: () => {
      mk('pages/p0/p0.js', `const hint=isMpAlipay?'微信支付分':'免密支付';\n`);
    },
    expect: '微信支付分'
  },
  {
    name: '源码脚本普通「微信」动态文案（无条件返回）',
    inject: () => {
      mk(
        'src/account.ts',
        `export function channelLabel(c){return c==='WECHAT'?'微信':'支付宝';}\n`
      );
    },
    expect: '脚本泄漏'
  },
  {
    name: '源码 .vue script 区微信文案未条件编译排除',
    inject: () => {
      mk(
        'src/authorization.vue',
        `<script setup>const m='请在微信中完成确认';</script><template><view>说明</view></template>\n`
      );
    },
    expect: '脚本泄漏'
  },
  {
    name: '源码模板面泄漏「微信支付分」（CI 无产物也判）',
    inject: () => {
      mk(
        'src/bad-template.vue',
        `<template><view>请开通微信支付分</view></template><script setup>const x=1;</script>\n`
      );
    },
    expect: '模板泄漏'
  },
  {
    name: 'shared 包源码脚本泄漏「微信」（shared 纳入扫描）',
    inject: () => {
      mk('packages/shared-uni/src/bad.ts', `export const hint='请在微信中完成确认';\n`);
    },
    expect: '脚本泄漏'
  },
  {
    name: 'pay-channel-label 不再整文件豁免',
    inject: () => {
      mk('src/utils/pay-channel-label.ts', `export const label='微信支付';\n`);
    },
    expect: '脚本泄漏'
  },
  {
    name: '守卫冒充：isMpWeixin 假分支活泄漏（方向敏感）',
    inject: () => {
      mk('src/bad-guard.ts', `export const label = isMpWeixin ? '支付宝' : '微信支付';\n`);
    },
    expect: '脚本泄漏'
  },
  {
    name: '守卫冒充：模板 v-if 含 || 照样渲染',
    inject: () => {
      mk(
        'src/bad-vif.vue',
        `<template><view v-if="!isMpAlipay || true">微信支付</view></template><script setup>const x=1;</script>\n`
      );
    },
    expect: '模板泄漏'
  },
  {
    name: 'pages.json 标题泄漏竞品字样（CI 无产物也判）',
    inject: () => {
      mk(
        'pages.json',
        JSON.stringify({ pages: [{ style: { navigationBarTitleText: '微信支付分' } }] })
      );
    },
    expect: '页面标题泄漏'
  },
  {
    name: '源码面零文件 fail-closed',
    inject: () => {
      // 重建一个不含任何源码根的全新沙箱（等价旧版删 src/packages/clients）
      buildCleanTree({ sourceMode: 'none' });
    },
    expect: '扫描文件过少'
  },
  {
    name: '源码面扫描面塌陷（仅剩 1 个文件）fail-closed',
    inject: () => {
      buildCleanTree({ sourceMode: 'one' });
    },
    expect: '扫描文件过少'
  },
  {
    name: 'app.json 标题泄漏竞品字样',
    inject: () => {
      writeFileSync(
        join(SANDBOX, 'app.json'),
        JSON.stringify({
          pages: ['pages/index/index'],
          window: { navigationBarTitleText: '微信支付分' }
        }),
        'utf8'
      );
    },
    expect: 'app.json'
  }
];

let failed = 0;
for (const inj of INJECTS) {
  buildCleanTree();
  inj.inject();
  const problems = checkLeak(sandboxAxmls());
  if (problems.length === 0) {
    console.error(`✗ 负向「${inj.name}」未挣红：注入「${inj.expect}」后 checkLeak 仍返回空`);
    failed += 1;
  } else if (!problems.some((p) => p.includes(inj.expect))) {
    console.error(
      `✗ 负向「${inj.name}」判据失配：报错未含「${inj.expect}」\n  ${problems.join('\n  ')}`
    );
    failed += 1;
  } else {
    console.log(`✓ 负向「${inj.name}」挣红`);
  }
}

// ② 基线绿（还原后）
buildCleanTree();
const cleanProblems = checkLeak(sandboxAxmls());
if (cleanProblems.length !== 0) {
  console.error(`✗ 基线绿失败：干净树被误判红\n  ${cleanProblems.join('\n  ')}`);
  failed += 1;
} else {
  console.log('✓ 基线绿（干净产物零命中）');
}

// ③ 主入口严格档（显式传产物路径）
buildCleanTree();
const r = await runGate();
if (r.code !== 0) {
  console.error(`✗ 主入口严格档失败（干净树 exit ${r.code}）\n${r.out}`);
  failed += 1;
} else {
  console.log('✓ 主入口严格档通过');
}

// 清理沙箱（best-effort：逐个清理，失败只告警残留路径，不改变已定版的 failed 计数与退出码）
cleanupSandboxesBestEffort(createdDirs, '[verify-alipay-mp-leak]');
for (const dir of createdDirs) {
  if (existsSync(dir)) console.warn(`[verify-alipay-mp-leak] WARN 沙箱残留未删除：${dir}`);
}

if (failed > 0) {
  console.error(`\nverify-alipay-mp-leak: ${failed} 项失败`);
  process.exit(1);
}
console.log(
  `\nverify-alipay-mp-leak: ${INJECTS.length} 负向 + 基线绿 + 主入口严格档 全过，${existsSync(SANDBOX) ? '沙箱残留（见 WARN）' : '沙箱已清'}`
);
