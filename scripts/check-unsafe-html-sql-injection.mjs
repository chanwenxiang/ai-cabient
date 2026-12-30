#!/usr/bin/env node
/**
 * 门禁（第13轮新增）：前端 HTML 注入 sink + 后端 SQL 注入形态，一律 fail-closed。
 *
 * 背景：此前无 XSS/注入专项门禁，eslint 甚至把 vue/no-v-html 关掉（同轮已改 error）。
 * 公告/帮助等富文本面实测走纯文本插值；真正的 HTML 面是 ECharts tooltip、
 * 地图 InfoWindow/bindPopup、OAuth 自渲染页——前两处靠 escapeHtml 约定，
 * 无门禁时约定必漂。本门禁钉住「不许新增裸 sink」+ 两处既有转义锚点。
 *
 * 判据：
 *  前端（clients/*\/src、packages/*\/src 的 .vue/.ts/.js，排除 *.test.*）：
 *    v-html / innerHTML|outerHTML 赋值 / insertAdjacentHTML / document.write /
 *    dangerouslyUseHTMLString:true / <rich-text nodes / <mp-html / <u-parse /
 *    eval( / new Function(
 *  后端（services/*\/src/main/java 的 .java + resources mapper .xml）：
 *    MyBatis ${...} 字符串替换（注解与 XML 皆禁，参数一律 #{}）；
 *    createNativeQuery/createQuery 字符串拼接。
 *  锚点（防约定漂移，缺失即红）：
 *    admin echarts.ts 的 donut tooltip formatter 必须经 escapeChartHtml；
 *    BigScreenView 的 popupHtml 必须经 escapeHtml。
 *  fail-closed：前端/后端扫描文件数低于下限即红（目录改名/扫描面塌陷不假绿）。
 *
 * 豁免：ALLOWLIST 逐条登记 {file, pattern, reason}，只许缩小不许整批放行；
 * 新增豁免必须写明为何该 sink 的输入不可被用户控制。
 *
 * 用法：node scripts/check-unsafe-html-sql-injection.mjs
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根
// （CI 可被改指假树假绿），也不再依赖 cwd；负向夹具把门禁复制进沙箱
// scripts/ 后 spawn（与 check-admin-label-no-identifier 同口径）。
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-unsafe-html-sql-injection]';

/** 逐条豁免：file 为仓库相对路径，pattern 为该行须命中的正则源，reason 必填。 */
const ALLOWLIST = [
  {
    file: 'clients/admin-vue/src/views/skus/JiangyiMultiShelfDialog.vue',
    pattern: 'dangerouslyUseHTMLString',
    reason:
      'ElMessageBox 多行下架清单需保留 <div>/<li> 排版；全部动态片段（deviceName / skippedSummary）逐项经 escapeHtml，其余为静态骨架（第13轮复核）'
  },
  {
    file: 'clients/admin-vue/src/views/system/AlertRuleView.vue',
    pattern: 'dangerouslyUseHTMLString',
    reason:
      'ElMessageBox 多行探测结果需保留逐行排版；lines 的 channel/detail 均经 escapeHtml 转义，仅静态 <div> 骨架（第13轮复核）'
  },
  {
    file: 'services/trade-service/src/main/resources/mapper/CabinetMonthlyPnlMapper.xml',
    pattern: '\\$\\{alias\\}',
    reason:
      '${alias} 不是用户输入：全部 9 处 <include refid="pnlDeviceFilter"> 均以 <property name="alias" value="o|s|b|w|t|d"/> 传入静态单字母表别名（MyBatis 片段参数），设备集合本身仍走 <foreach> #{item} 绑定'
  }
];

const FRONTEND_RULES = [
  { id: 'v-html', re: /\bv-html\s*=/ },
  { id: 'innerHTML-assign', re: /\.(?:innerHTML|outerHTML)\s*\+?=(?!=)/ },
  { id: 'insertAdjacentHTML', re: /\.insertAdjacentHTML\s*\(/ },
  { id: 'document.write', re: /\bdocument\.write(?:ln)?\s*\(/ },
  { id: 'dangerouslyUseHTMLString', re: /dangerouslyUseHTMLString\s*:\s*true/ },
  { id: 'rich-text-nodes', re: /<rich-text\b[^>]*\bnodes\s*=/ },
  { id: 'mp-html', re: /<(?:mp-html|u-parse)\b/ },
  { id: 'eval', re: /(?:^|[^\w.])eval\s*\(/ },
  { id: 'new-Function', re: /\bnew\s+Function\s*\(/ }
];

// MyBatis ${} 是字符串直拼进 SQL 的注入形态；本仓 mapper 实测全走 #{}。
// Java 侧 ${} 同时是 Spring @Value 占位符的合法形态，故 Java 只判
// 「${} 与 SQL 关键字同行」；mapper XML 内无合法 ${} 用途，整文件严判。
const BACKEND_JAVA_RULES = [
  {
    id: 'mybatis-dollar-brace',
    re: /(?=.*\$\{[^}]+\})(?=.*\b(?:SELECT|INSERT|UPDATE|DELETE|FROM|WHERE|ORDER\s+BY)\b)/i
  },
  { id: 'native-query-concat', re: /\bcreate(?:Native)?Query\s*\([^)]*\+/ }
];
const BACKEND_XML_RULES = [{ id: 'mybatis-dollar-brace', re: /\$\{[^}]+\}/ }];

function walk(dir, extRe, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    if (ent.isDirectory()) {
      if (/^(node_modules|dist|target|output)$/.test(ent.name)) continue;
      walk(path.join(dir, ent.name), extRe, acc);
    } else if (extRe.test(ent.name)) {
      acc.push(path.join(dir, ent.name));
    }
  }
  return acc;
}

function subDirs(base) {
  if (!fs.existsSync(base)) return [];
  return fs
    .readdirSync(base, { withFileTypes: true })
    .filter((e) => e.isDirectory())
    .map((e) => path.join(base, e.name));
}

function isAllowlisted(rel, lineText) {
  return ALLOWLIST.some((a) => a.file === rel && a.reason && new RegExp(a.pattern).test(lineText));
}

function scanFiles(files, rules, hits) {
  for (const abs of files) {
    const rel = path.relative(ROOT, abs).replace(/\\/g, '/');
    const src = fs.readFileSync(abs, 'utf8').replace(/\r\n/g, '\n');
    const lines = src.split('\n');
    lines.forEach((lineText, i) => {
      for (const rule of rules) {
        if (rule.re.test(lineText) && !isAllowlisted(rel, lineText)) {
          hits.push(`${rel}:${i + 1} [${rule.id}] ${lineText.trim().slice(0, 160)}`);
        }
      }
    });
  }
}

const hits = [];
const problems = [];

// ---- 前端 ----
const frontendFiles = [];
for (const base of ['clients', 'packages']) {
  for (const dir of subDirs(path.join(ROOT, base))) {
    frontendFiles.push(
      ...walk(path.join(dir, 'src'), /\.(vue|ts|js)$/).filter((f) => !/\.test\.(ts|js)$/.test(f))
    );
  }
}
scanFiles(frontendFiles, FRONTEND_RULES, hits);
if (frontendFiles.length < 100) {
  problems.push(`前端扫描面塌陷：仅 ${frontendFiles.length} 个文件（下限 100），拒绝假绿`);
}

// ---- 后端 ----
const backendJavaFiles = [];
const backendXmlFiles = [];
for (const dir of subDirs(path.join(ROOT, 'services'))) {
  backendJavaFiles.push(...walk(path.join(dir, 'src/main/java'), /\.java$/));
  // common 等嵌套模块：services/common/common-core/src/main/java
  for (const nested of subDirs(dir)) {
    backendJavaFiles.push(...walk(path.join(nested, 'src/main/java'), /\.java$/));
  }
  backendXmlFiles.push(
    ...walk(path.join(dir, 'src/main/resources'), /\.xml$/).filter((f) => /mapper/i.test(f))
  );
}
const backendFiles = [...backendJavaFiles, ...backendXmlFiles];
scanFiles(backendJavaFiles, BACKEND_JAVA_RULES, hits);
scanFiles(backendXmlFiles, BACKEND_XML_RULES, hits);
if (backendFiles.length < 100) {
  problems.push(`后端扫描面塌陷：仅 ${backendFiles.length} 个文件（下限 100），拒绝假绿`);
}

// ---- 既有转义锚点（恒查，不接受环境变量跳过：跳锚点与改根同为假绿口子；
// 沙箱夹具在沙箱内摆同路径锚点文件，判据同口径） ----
{
  const anchors = [
    {
      file: 'clients/admin-vue/src/utils/echarts.ts',
      must: /escapeChartHtml\(q\.name/,
      why: 'donut tooltip formatter 必须转义类目标签（ECharts tooltip 是 HTML 面）'
    },
    {
      file: 'clients/admin-vue/src/views/dashboard/BigScreenView.vue',
      must: /escapeHtml\(m\.p\.deviceName/,
      why: '地图 popupHtml 必须转义设备名（InfoWindow/bindPopup 是 HTML 面）'
    }
  ];
  for (const a of anchors) {
    const abs = path.join(ROOT, a.file);
    if (!fs.existsSync(abs) || !a.must.test(fs.readFileSync(abs, 'utf8'))) {
      problems.push(`转义锚点缺失 ${a.file}：${a.why}`);
    }
  }
}

if (hits.length || problems.length) {
  console.error(`${TAG} FAIL：`);
  for (const p of problems) console.error(`  - ${p}`);
  for (const h of hits) console.error(`  - ${h}`);
  console.error(
    '  修复：前端改纯文本插值/escapeHtml 后拼串；后端参数改 #{} 绑定。' +
      '确属不可控输入的 sink 逐条登记 ALLOWLIST 并写明理由。'
  );
  process.exit(1);
}
console.log(
  `${TAG} OK：前端 ${frontendFiles.length} 文件无 HTML sink，后端 ${backendFiles.length} 文件无 \${}/原生查询拼接，转义锚点在位`
);
