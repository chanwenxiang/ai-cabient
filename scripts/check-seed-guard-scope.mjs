#!/usr/bin/env node
/**
 * 门禁：V497 承诺的「清演示数据不得触碰业务配置表」。
 *
 * 背景（§05#31，2026-12-06）：V497 注释里写了「门禁 check:seed-guard-scope 钉住」，
 * 但该脚本当时并不存在——注释引用了幻影门禁。本文件补上这个承诺。
 *
 * 背景（V497）：member_level_rule 是业务配置表（会员等级规则），V344 曾把它当演示数据
 * 清掉导致会员价折扣与升级体系整体失效；V497 按 V79/V99 原口径逐字回填。
 * 「清演示数据」的脚本/迁移再碰这张表就是重演。
 *
 * 判据：db/migration 与 db/seed 下的 SQL，同一文件内若同时出现
 *   a) 「清演示数据」类语义标记（演示 / demo / 清理演示），
 *   b) DELETE / TRUNCATE 语句命中业务配置表（目前：member_level_rule），
 * 则 FAIL。新增业务配置表时在 CONFIG_TABLES 里登记。
 *
 *   node scripts/check-seed-guard-scope.mjs
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-seed-guard-scope]';
const DIRS = [
  'services/trade-service/src/main/resources/db/migration',
  'services/trade-service/src/main/resources/db/seed'
];
/** 业务配置表：清演示数据的脚本不得 DELETE/TRUNCATE。 */
const CONFIG_TABLES = ['member_level_rule'];
/** 豁免：V344 是 2026-10-24 那次「误清演示数据」事故的**修复本体**（把 V79/V99 演示种子
 *  收进 seed_env 守卫时清掉了 member_level_rule），它的 DELETE 是当时的既定动作；
 *  V497 已按原口径回填。防线是防**后续**脚本再犯，不追溯历史修复。 */
const EXEMPT_FILES = ['V344__production_demo_seed_guard.sql'];
const DEMO_MARKER = /清(理)?演示|删除演示|演示数据|demo[_-]?data/i;

const problems = [];

for (const dir of DIRS) {
  const files = readdirSync(join(ROOT, dir)).filter(
    (f) => f.endsWith('.sql') && !EXEMPT_FILES.includes(f)
  );
  for (const file of files) {
    const text = readFileSync(join(ROOT, dir, file), 'utf8');
    if (!DEMO_MARKER.test(text)) continue;
    for (const table of CONFIG_TABLES) {
      // 🔴 DELETE 分支必须带 FROM 后的 \s+：'(DELETE\s+FROM)member_level_rule' 会把
      //  「DELETE FROM member_level_rule」漏掉（FROM 与表名间有空格）——自测夹具抓出来的。
      const hit = text.match(
        new RegExp(`(DELETE\\s+FROM\\s+|TRUNCATE\\s+(TABLE\\s+)?)${table}\\b`, 'i')
      );
      if (hit) {
        problems.push(
          `${dir}/${file}: 「清演示数据」脚本命中业务配置表 ${table}（${hit[0]}）——见 V344 事故与 V497 回填`
        );
      }
    }
  }
}

if (problems.length) {
  console.error(`${TAG} FAIL`);
  for (const p of problems) console.error(`${TAG}   ${p}`);
  process.exit(1);
}
console.log(`${TAG} OK：清演示数据脚本未触碰业务配置表（${CONFIG_TABLES.join(', ')}）`);
