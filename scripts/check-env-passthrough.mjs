#!/usr/bin/env node
/**
 * 门禁：env 透传清单防漂移。
 *  infra/docker-compose*.yml 里手写 ${VAR} 透传上百处，漏透传/改名多次实锤。
 *  本脚本把全部 compose 的变量引用生成清单 infra/env-passthrough-manifest.json，
 *  门禁模式校验：① 清单与 compose 现况一致（改了 compose 必须 --write 重新生成并同批提交）
 *  ② production compose 的 :? 必填变量必须登记在 infra/.env.production.example（只查键名）
 * 用法：
 *   node scripts/check-env-passthrough.mjs           # 门禁
 *   node scripts/check-env-passthrough.mjs --write   # 重新生成清单
 *   node scripts/check-env-passthrough.mjs --self-test
 */
import { readFileSync, writeFileSync, readdirSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const MANIFEST = 'infra/env-passthrough-manifest.json';

/** 解析 compose 文本的 ${VAR} / ${VAR:-default} / ${VAR:?msg} 引用（跳过注释行、$$ 转义） */
export function parseVarRefs(src) {
  const out = new Map(); // name -> Set(kind)
  for (const raw of src.split(/\r?\n/)) {
    const line = raw.trim();
    if (line.startsWith('#')) continue;
    const cleaned = raw.replace(/\$\$/g, '');
    for (const m of cleaned.matchAll(/\$\{([A-Z_][A-Z0-9_]*)(:?[-?+])?/g)) {
      const kind = m[2]?.includes('?') ? 'required' : m[2] ? 'default' : 'plain';
      if (!out.has(m[1])) out.set(m[1], new Set());
      out.get(m[1]).add(kind);
    }
  }
  return out;
}

export function buildManifest(files) {
  const vars = {};
  for (const { name, src } of files) {
    for (const [varName, kinds] of parseVarRefs(src)) {
      vars[varName] ??= { kinds: new Set(), files: new Set() };
      kinds.forEach((k) => vars[varName].kinds.add(k));
      vars[varName].files.add(name);
    }
  }
  const sorted = {};
  for (const k of Object.keys(vars).sort()) {
    sorted[k] = { kinds: [...vars[k].kinds].sort(), files: [...vars[k].files].sort() };
  }
  return { generatedBy: 'scripts/check-env-passthrough.mjs --write', vars: sorted };
}

export function judgePassthrough({ files, manifest, templateKeys }) {
  const bad = [];
  const fresh = buildManifest(files);
  if (Object.keys(fresh.vars).length < 50) {
    bad.push(
      `compose 变量引用仅 ${Object.keys(fresh.vars).length} 个（疑似扫描失效，fail-closed）`
    );
  }
  if (JSON.stringify(fresh.vars) !== JSON.stringify(manifest?.vars ?? {})) {
    const a = new Set(Object.keys(fresh.vars));
    const b = new Set(Object.keys(manifest?.vars ?? {}));
    const added = [...a].filter((k) => !b.has(k));
    const removed = [...b].filter((k) => !a.has(k));
    const changed = [...a].filter(
      (k) => b.has(k) && JSON.stringify(fresh.vars[k]) !== JSON.stringify(manifest.vars[k])
    );
    bad.push(
      `env 透传清单与 compose 现况不一致（新增:${added.join(',') || '-'} 删除:${removed.join(',') || '-'} 变更:${changed.join(',') || '-'}）；跑 --write 重新生成并同批提交`
    );
  }
  const prod = files.find((f) => f.name === 'docker-compose.production.yml');
  if (!prod) {
    bad.push('缺 docker-compose.production.yml（fail-closed）');
  } else {
    for (const [varName, kinds] of parseVarRefs(prod.src)) {
      if (kinds.has('required') && !templateKeys.has(varName)) {
        bad.push(`生产必填变量 ${varName} 未登记 infra/.env.production.example`);
      }
    }
  }
  return bad;
}

function loadFiles() {
  return readdirSync(join(ROOT, 'infra'))
    .filter((f) => /^docker-compose.*\.ya?ml$/.test(f))
    .sort()
    .map((f) => ({ name: f, src: readFileSync(join(ROOT, 'infra', f), 'utf8') }));
}

function templateKeys() {
  const p = join(ROOT, 'infra/.env.production.example');
  if (!existsSync(p)) return new Set();
  return new Set(
    readFileSync(p, 'utf8')
      .split(/\r?\n/)
      .map((l) => l.match(/^([A-Z_][A-Z0-9_]*)=/)?.[1])
      .filter(Boolean)
  );
}

function selfTest() {
  const files = [
    {
      name: 'docker-compose.production.yml',
      src: 'a: ${REQ:?need}\nb: ${OPT:-x}\n# ${COMMENTED}\nc: $$NOT_VAR'
    },
    { name: 'docker-compose.yml', src: 'd: ${PLAIN}' }
  ];
  const manifest = buildManifest(files);
  const cases = [
    [{ files, manifest, templateKeys: new Set(['REQ']) }, true], // 变量数<50 锚点必红
    [
      {
        files: [
          files[0],
          {
            name: 'docker-compose.yml',
            src: Array.from({ length: 60 }, (_, i) => `v${i}: \${V${i}:-x}`).join('\n')
          }
        ],
        manifest: null,
        templateKeys: new Set(['REQ'])
      },
      true // 清单不一致
    ]
  ];
  // 合规对照：60+ 变量、清单新鲜、必填已登记
  const big = [
    files[0],
    {
      name: 'docker-compose.yml',
      src: Array.from({ length: 60 }, (_, i) => `v${i}: \${V${i}:-x}`).join('\n')
    }
  ];
  cases.push([{ files: big, manifest: buildManifest(big), templateKeys: new Set(['REQ']) }, false]);
  cases.push([{ files: big, manifest: buildManifest(big), templateKeys: new Set() }, true]); // 必填未登记
  let failed = 0;
  cases.forEach(([input, expectBad], i) => {
    const bad = judgePassthrough(input);
    if (bad.length > 0 !== expectBad) {
      failed++;
      console.error(`  ✗ 用例${i + 1} ${expectBad ? '应红' : '应绿'}：${bad.join('; ')}`);
    }
  });
  if (failed) {
    console.error(`check-env-passthrough --self-test: ${failed} 项失败`);
    process.exit(1);
  }
  console.log(`check-env-passthrough --self-test: ${cases.length} 例全部判对`);
}

function main() {
  if (process.argv.includes('--self-test')) return selfTest();
  const files = loadFiles();
  if (process.argv.includes('--write')) {
    writeFileSync(join(ROOT, MANIFEST), JSON.stringify(buildManifest(files), null, 2) + '\n');
    console.log(`已生成 ${MANIFEST}`);
    return;
  }
  selfTest();
  const manifest = existsSync(join(ROOT, MANIFEST))
    ? JSON.parse(readFileSync(join(ROOT, MANIFEST), 'utf8'))
    : null;
  const bad = judgePassthrough({ files, manifest, templateKeys: templateKeys() });
  if (bad.length) {
    console.error('[check-env-passthrough] FAIL:');
    for (const b of bad) console.error('  - ' + b);
    process.exit(1);
  }
  console.log(
    `[check-env-passthrough] OK：${Object.keys(manifest.vars).length} 个透传变量清单一致，生产必填均已登记模板`
  );
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) main();
