#!/usr/bin/env node
/**
 * 门禁：间距令牌棘轮（MA-511 ①）。
 *
 * 判据：源码里 padding / margin / gap 系列声明中，**恰好落在间距阶上**的裸 px/rpx
 * 字面量只减不增。admin 阶 = --space-1..8（4/8/12/16/20/24/32/40px），
 * mp 阶 = --gap-xs/sm/md/lg（8/16/24/32rpx，定义在 shared-uni/theme.css 与两端 App.vue）。
 *
 * 覆盖范围：clients/admin-vue/src、clients/consumer-mp/src、clients/merchant-mp/src、
 * packages/shared-uni/src。只扫样式声明，不扫自定义属性声明、注释、其它属性的数值。
 * 基线 scripts/ui-spacing-ratchet-baseline.json；只许下调，不许上调。
 *
 *   node scripts/check-ui-spacing-ratchet.mjs
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-ui-spacing-ratchet]';
const SCOPES = {
  admin: {
    dirs: ['clients/admin-vue/src'],
    units: new Set([4, 8, 12, 16, 20, 24, 32, 40]),
    unit: 'px'
  },
  mp: {
    dirs: ['clients/consumer-mp/src', 'clients/merchant-mp/src', 'packages/shared-uni/src'],
    units: new Set([8, 16, 24, 32]),
    unit: 'rpx'
  }
};
const DECL =
  /(^|[;{\n])(\s*)((?:padding|margin|gap|row-gap|column-gap)(?:-(?:top|bottom|left|right|inline|block))?\s*:\s*)([^;]+)(;)/gm;

export function maskComments(text) {
  const out = text.split('');
  let i = 0;
  while (i < text.length - 1) {
    if (text[i] === '/' && text[i + 1] === '*') {
      let j = i;
      while (j < text.length - 1 && !(text[j] === '*' && text[j + 1] === '/')) j++;
      for (let k = i; k <= Math.min(j + 1, text.length - 1); k++) out[k] = ' ';
      i = j + 2;
    } else if (text[i] === '/' && text[i + 1] === '/') {
      let j = i;
      while (j < text.length && text[j] !== '\n') j++;
      for (let k = i; k < j; k++) out[k] = ' ';
      i = j;
    } else i++;
  }
  return out.join('');
}

export function countScope(scope, dirs = SCOPES[scope].dirs) {
  const cfg = SCOPES[scope];
  let total = 0;
  for (const rel of dirs) {
    const base = join(ROOT, rel);
    const walk = (dir) => {
      for (const e of readdirSync(dir, { withFileTypes: true })) {
        const p = join(dir, e.name);
        if (e.isDirectory()) walk(p);
        else if (/\.(css|vue|scss)$/.test(e.name)) {
          const src = maskComments(readFileSync(p, 'utf8'));
          for (const m of src.matchAll(DECL)) {
            for (const hit of m[4].matchAll(
              new RegExp(`\\b(\\d+(?:\\.\\d+)?)${cfg.unit}\\b`, 'g')
            )) {
              if (cfg.units.has(Number(hit[1]))) total++;
            }
          }
        }
      }
    };
    walk(base);
  }
  return total;
}

export function ratchetProblems(counts, baseline) {
  const problems = [];
  for (const scope of Object.keys(SCOPES)) {
    const now = counts[scope];
    const max = baseline[scope];
    if (typeof max !== 'number') {
      problems.push(`${scope} 基线缺失`);
    } else if (now > max) {
      problems.push(
        `${scope} 裸间距 ${now} > 基线 ${max}（新增 ${now - max} 处，必须改用令牌并下调基线）`
      );
    }
  }
  return problems;
}

if (process.argv.includes('--selftest')) {
  const ok =
    ratchetProblems({ admin: 5, mp: 4 }, { admin: 5, mp: 4 }).length === 0 &&
    ratchetProblems({ admin: 6, mp: 4 }, { admin: 5, mp: 4 }).length === 1 &&
    ratchetProblems({ admin: 5, mp: 5 }, { admin: 5, mp: 4 }).length === 1 &&
    ratchetProblems({ admin: 5, mp: 4 }, { admin: 5 }).length === 1;
  console.log(`${TAG} selftest ${ok ? 'OK' : 'FAIL'}：4 项断言`);
  process.exit(ok ? 0 : 1);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const baseline = JSON.parse(
    readFileSync(join(ROOT, 'scripts/ui-spacing-ratchet-baseline.json'), 'utf8')
  );
  const counts = { admin: countScope('admin'), mp: countScope('mp') };
  const problems = ratchetProblems(counts, baseline);
  if (problems.length) {
    console.error(`${TAG} FAIL`);
    for (const p of problems) console.error(`  ${p}`);
    process.exit(1);
  }
  const reducible = Object.keys(SCOPES).filter((s) => counts[s] < baseline[s]);
  console.log(
    `${TAG} OK：admin 裸间距 ${counts.admin}/${baseline.admin}，mp ${counts.mp}/${baseline.mp}` +
      (reducible.length ? `（${reducible.join('/')} 已下降，可下调基线）` : '')
  );
}
