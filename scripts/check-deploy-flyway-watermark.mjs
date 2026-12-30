#!/usr/bin/env node
/**
 * 门禁：deploy-prod.sh 的 Flyway 期望水位校验链不得被删弱。
 *
 * 背景（2026-12-29 验收补）：此前部署 [6/7] 只探 HTTP，Flyway 是否真跑到
 * 新水位无人校验——新迁移没应用（或库超前于代码）时部署照样报成功，事后
 * 也回答不了「V657–V659 应用了没」。同日补齐的链路：
 *   ① 未跟踪迁移守卫：新写未 git add 的 V*.sql 不进 git archive，部署会
 *      静默漏跑还报干净 ⇒ 部署前枚举未跟踪 migration/seed，非空即中止；
 *   ② 期望水位从 HEAD 树（git ls-tree，非工作树）按 migration+seed 两
 *      locations 取最高 V 号，取不到即 fail-closed 中止；
 *   ③ 期望值经 ssh 参数传到远端验证段，远端回查 flyway_schema_history
 *      最新版本+success 与失败数：无记录 / 最新未成功 / 有失败记录 /
 *      库中水位 ≠ 期望水位，任一即硬失败。
 * 这条链全在 deploy-prod.sh 一份 shell 里，没有任何静态门禁防删弱：
 * check-deploy-compose-chain 只判 compose 链、漂移对账位置、XXL 种子同步，
 * 不看水位。谁重构部署脚本时顺手删掉水位比对，CI 仍全绿。
 *
 * 判据：剥整行注释后逐锚点匹配（注释里的字样不算数），并校验顺序
 * （期望计算在 ssh 传参之前、远端查询在水位比对之前）。
 * 任一锚点缺失即红（fail-closed：锚点失效 ≠ 链路完好）。
 *
 *   node scripts/check-deploy-flyway-watermark.mjs
 * 夹具：scripts/check-deploy-flyway-watermark.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const TAG = '[check-deploy-flyway-watermark]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const DEPLOY_SH = 'scripts/deploy-prod.sh';

/**
 * 锚点清单：[id, 说明, 正则]。正则只钉语义骨架（变量名/表名/比较关系），
 * 不钉文案与排版，正常重构不应误红；删掉任一环必红。
 */
export const ANCHORS = [
  [
    'untracked-guard',
    '未跟踪迁移守卫（git ls-files --others 枚举 migration+seed）',
    /git\s+ls-files\s+--others[\s\S]{0,300}?db\/migration[\s\S]{0,200}?db\/seed/
  ],
  [
    'untracked-abort',
    '未跟踪迁移非空即中止（exit 1）',
    /\[ -n "\$UNTRACKED_MIGRATIONS" \](?:(?!\bfi\b)[\s\S]){0,200}?exit 1/
  ],
  [
    'expected-from-head',
    '期望水位从 HEAD 树取（git ls-tree HEAD + migration/seed 两 locations）',
    /FLYWAY_EXPECTED="\$\(git\s+ls-tree[\s\S]{0,200}?\bHEAD\b[\s\S]{0,300}?db\/migration[\s\S]{0,200}?db\/seed/
  ],
  [
    'expected-nonempty',
    '期望水位取不到即 fail-closed 中止',
    /\[ -n "\$FLYWAY_EXPECTED" \] \|\| \{[^}]*exit 1/
  ],
  [
    'expected-passed-remote',
    '期望水位经 ssh 参数传远端（"$FLYWAY_EXPECTED"）且远端以 $3 接收',
    /bash -s -- [^\n]*"\$FLYWAY_EXPECTED"[\s\S]{0,400}?FLYWAY_EXPECTED="\$3"/
  ],
  [
    'head-query',
    '远端回查 flyway_schema_history 最新 version+success',
    /FLYWAY_HEAD=\$\([\s\S]{0,400}?from flyway_schema_history where version is not null order by installed_rank desc limit 1/
  ],
  [
    'failed-query',
    '远端回查失败记录数（success = false）',
    /FLYWAY_FAILED=\$\([\s\S]{0,400}?from flyway_schema_history where success = false/
  ],
  [
    'head-nonempty',
    '库中无版本记录即 fail-closed 中止',
    /\[ -n "\$FLYWAY_HEAD" \] \|\| \{[^}]*exit 1/
  ],
  ['failed-zero', '存在失败记录即硬失败', /\[ "\$FLYWAY_FAILED" = "0" \] \|\| \{[^}]*exit 1/],
  [
    'watermark-equal',
    '库中水位与期望水位严格相等比对，不等即 exit 1',
    /\[ "\$FLYWAY_HEAD_VERSION" = "\$FLYWAY_EXPECTED" \] \|\| \{[^}]*exit 1/
  ],
  [
    'recent-per-version-query',
    '逐版本回查最近 10 条 version/success/installed_on（只验水位答不了中间版本应用与否）',
    /FLYWAY_RECENT=\$\([\s\S]{0,400}?select version, success, installed_on from flyway_schema_history[\s\S]{0,200}?order by installed_rank desc limit 10/
  ],
  [
    'recent-nonempty',
    '逐版本回查为空即 fail-closed 中止',
    /\[ -n "\$FLYWAY_RECENT" \] \|\| \{[^}]*exit 1/
  ],
  [
    'recent-in-evidence',
    '逐版本记录落部署证据文件',
    /flyway_recent_version_success_installed_on:[\s\S]{0,200}?FLYWAY_RECENT[\s\S]{0,400}?\.deploy-evidence\.txt/
  ],
  [
    'evidence-history-append',
    '部署证据追加历史文件（单份证据会被下一次部署覆盖）',
    />> "\$DIR\/\.deploy-evidence-history\.txt"/
  ]
];

/** 剥整行注释 + 归一 CRLF：注释里的锚点字样不得冒充链路存在。 */
export function stripComments(src) {
  return String(src)
    .replace(/\r\n?/g, '\n')
    .split('\n')
    .filter((l) => !/^\s*#/.test(l))
    .join('\n');
}

/**
 * 纯判定：deploy-prod.sh 源码 → 问题清单（空=绿）。
 * 锚点逐个点名；另校验两处顺序（算期望→传参、查询→比对）。
 */
export function evaluate(src) {
  const code = stripComments(src);
  const problems = [];
  const at = new Map();
  for (const [id, label, re] of ANCHORS) {
    const m = code.match(re);
    if (!m) {
      problems.push(`缺锚点 ${id}：${label}——水位校验链被删弱或锚点失效（fail-closed）`);
    } else {
      at.set(id, m.index);
    }
  }
  if (at.has('expected-from-head') && at.has('expected-passed-remote')) {
    if (at.get('expected-from-head') > at.get('expected-passed-remote')) {
      problems.push('顺序错误：期望水位计算必须在 ssh 传参之前');
    }
  }
  if (at.has('head-query') && at.has('watermark-equal')) {
    if (at.get('head-query') > at.get('watermark-equal')) {
      problems.push('顺序错误：远端水位查询必须在水位比对之前');
    }
  }
  if (at.has('untracked-guard') && at.has('expected-from-head')) {
    if (at.get('untracked-guard') > at.get('expected-from-head')) {
      problems.push('顺序错误：未跟踪迁移守卫必须在期望水位计算/打包之前');
    }
  }
  return problems;
}

function main() {
  let src;
  try {
    src = readFileSync(join(ROOT, DEPLOY_SH), 'utf8');
  } catch (e) {
    console.error(`${TAG} FAIL：读不到 ${DEPLOY_SH}（${e.message}），fail-closed`);
    process.exit(1);
  }
  const problems = evaluate(src);
  if (problems.length) {
    console.error(`${TAG} FAIL：\n  ${problems.join('\n  ')}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：未跟踪迁移守卫 + 期望水位（HEAD 两 locations）+ 远端水位/失败数严格比对链完整`
  );
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
