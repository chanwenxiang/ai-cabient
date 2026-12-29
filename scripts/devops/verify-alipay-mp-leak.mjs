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
import { mkdirSync, writeFileSync, rmSync, existsSync, readFileSync, readdirSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { runAsync } from '../lib/async-spawn.mjs';
import { checkLeak } from '../check-alipay-mp-leak.mjs';

const ROOT = resolve(import.meta.dirname, '..', '..');
const GATE_REL = 'scripts/check-alipay-mp-leak.mjs';
const SANDBOX = resolve(ROOT, '.tmp', `alipay-mp-leak-${process.pid}`);

function mk(rel, content) {
  const p = join(SANDBOX, rel);
  mkdirSync(dirname(p), { recursive: true });
  writeFileSync(p, content, 'utf8');
  return p;
}

/** 构造一个「干净」的最小产物树：8 个无泄漏 axml + 无泄漏 app.json。 */
function buildCleanTree() {
  if (existsSync(SANDBOX)) rmSync(SANDBOX, { recursive: true, force: true });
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
  // 源码脚本面基线：条件编译裁掉的微信文案、守卫死分支、注释均不得误报红
  mk(
    'src/guarded.ts',
    `// 微信注释不判\nconst a=isMpAlipay?'其他渠道':'微信';\n` +
      `// #ifndef MP-ALIPAY\nconst b='微信支付分';\n// #endif\n` +
      `const c=platform!=='alipay'?'微信免密':'支付宝免密';\n`
  );
}

/** 读取沙箱当前产物树的 axml 内容 + app.json。 */
function sandboxAxmls() {
  const axmls = [];
  const jsFiles = [];
  const jsonFiles = [];
  const sourceFiles = [];
  (function walk(dir) {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.endsWith('.axml')) {
        axmls.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      } else if (e.name.endsWith('.js')) {
        jsFiles.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      } else if (e.name.endsWith('.json') && e.name !== 'app.json') {
        jsonFiles.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      } else if (e.name.endsWith('.vue') || e.name.endsWith('.ts')) {
        sourceFiles.push({ rel: basename(p), text: readFileSync(p, 'utf8') });
      }
    }
  })(SANDBOX);
  const appJsonPath = join(SANDBOX, 'app.json');
  return {
    axmls,
    jsFiles,
    jsonFiles,
    sourceFiles,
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

// 清理沙箱
if (existsSync(SANDBOX)) rmSync(SANDBOX, { recursive: true, force: true });

if (failed > 0) {
  console.error(`\nverify-alipay-mp-leak: ${failed} 项失败`);
  process.exit(1);
}
console.log(
  `\nverify-alipay-mp-leak: ${INJECTS.length} 负向 + 基线绿 + 主入口严格档 全过，沙箱已清`
);
