#!/usr/bin/env node
/**
 * 门禁：生产路径 compose 的 image 必须钉 digest，未钉的必须登记在
 * infra/image-digest-allowlist.json（逐条写理由），且清单只许缩小：
 *  - 新出现未钉 digest 又不在清单 → 红（防新增浮动镜像进生产路径）
 *  - 清单条目已不再出现（已钉版/已移除）→ 红（逼删过期豁免，防清单膨胀）
 *  - 清单条目缺 reason → 红
 * 与 check-compose-image-tags 分工：那个管「引用真实可拉取」，这个管「生产可复现」。
 * 真实 digest 必须来自实测拉取（docker buildx imagetools inspect），禁止编造。
 *
 * 用法：node scripts/check-compose-image-digests.mjs [--self-test]
 */
import { readFileSync, existsSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
export const PROD_COMPOSE_FILES = [
  // 生产链实际组合 = base + apps + production overlay；full 为测试服整栈。
  // 此前三者不在清单内，apps/full 的未钉镜像（python/alertmanager 等）全盲。
  'docker-compose.yml',
  'docker-compose.apps.yml',
  'docker-compose.full.yml',
  'docker-compose.production.yml',
  'docker-compose.prod-server.yml',
  'docker-compose.prod-managed.yml',
  'docker-compose.xxljob.yml',
  'docker-compose.observability.yml'
];
const ALLOWLIST = 'infra/image-digest-allowlist.json';

export function parseImages(src) {
  const out = [];
  src.split(/\r?\n/).forEach((raw, i) => {
    const m = raw.match(/^\s*image:\s*("([^"]*)"|'([^']*)'|([^\s#]+))/);
    if (!m) return;
    const ref = (m[2] ?? m[3] ?? m[4] ?? '').trim();
    if (ref) out.push({ line: i + 1, ref });
  });
  return out;
}

export function judgeDigests({ files, allowlist }) {
  const bad = [];
  const unpinned = new Map(); // ref -> [locations]
  let checked = 0;
  for (const { name, src } of files) {
    for (const { line, ref } of parseImages(src)) {
      checked++;
      if (/@sha256:[0-9a-f]{64}$/.test(ref)) continue;
      if (ref.includes('${')) continue; // 变量注入（自有镜像 IMAGE_TAG）不在本门禁范围
      if (!unpinned.has(ref)) unpinned.set(ref, []);
      unpinned.get(ref).push(`infra/${name}:${line}`);
    }
  }
  if (checked === 0)
    bad.push('生产路径 compose 未扫到任何 image 引用（文件被删/改名？fail-closed）');
  const allowed = new Map();
  for (const e of allowlist) {
    if (!e.image || !e.reason || !String(e.reason).trim()) {
      bad.push(`allowlist 条目缺 image/reason：${JSON.stringify(e)}`);
      continue;
    }
    allowed.set(e.image, e);
  }
  for (const [ref, locs] of unpinned) {
    if (!allowed.has(ref)) {
      bad.push(`未钉 digest 且未登记豁免：${ref}（${locs.join(', ')}）`);
    }
  }
  for (const ref of allowed.keys()) {
    if (!unpinned.has(ref)) {
      bad.push(`allowlist 过期条目（已钉版或已移除，请删除该豁免）：${ref}`);
    }
  }
  return { checked, unpinned: [...unpinned.keys()], bad };
}

function selfTest() {
  const pin = 'redis:7-alpine@sha256:' + 'a'.repeat(64);
  const cases = [
    [{ files: [{ name: 'a.yml', src: `image: ${pin}` }], allowlist: [] }, false],
    [{ files: [{ name: 'a.yml', src: 'image: mysql:8.0' }], allowlist: [] }, true],
    [
      {
        files: [{ name: 'a.yml', src: 'image: mysql:8.0' }],
        allowlist: [{ image: 'mysql:8.0', reason: '待实测 digest' }]
      },
      false
    ],
    [
      {
        files: [{ name: 'a.yml', src: `image: ${pin}` }],
        allowlist: [{ image: 'mysql:8.0', reason: '过期' }]
      },
      true
    ],
    [
      {
        files: [{ name: 'a.yml', src: 'image: mysql:8.0' }],
        allowlist: [{ image: 'mysql:8.0', reason: '' }]
      },
      true
    ],
    [{ files: [{ name: 'a.yml', src: 'services: {}' }], allowlist: [] }, true],
    [
      {
        files: [{ name: 'a.yml', src: 'image: ai-cabinet/trade:${IMAGE_TAG:-local}' }],
        allowlist: []
      },
      false
    ]
  ];
  let failed = 0;
  cases.forEach(([input, expectBad], i) => {
    const { bad } = judgeDigests(input);
    if (bad.length > 0 !== expectBad) {
      failed++;
      console.error(`  ✗ 用例${i + 1} ${expectBad ? '应红' : '应绿'}：${bad.join('; ')}`);
    }
  });
  if (failed) {
    console.error(`check-compose-image-digests --self-test: ${failed} 项失败`);
    process.exit(1);
  }
  console.log(`check-compose-image-digests --self-test: ${cases.length} 例全部判对`);
}

function main() {
  selfTest();
  const files = PROD_COMPOSE_FILES.filter((f) => existsSync(join(ROOT, 'infra', f))).map((f) => ({
    name: f,
    src: readFileSync(join(ROOT, 'infra', f), 'utf8')
  }));
  if (files.length < PROD_COMPOSE_FILES.length) {
    console.error('[check-compose-image-digests] 生产路径 compose 文件缺失，fail-closed');
    process.exit(1);
  }
  const allowlist = JSON.parse(readFileSync(join(ROOT, ALLOWLIST), 'utf8')).allowlist ?? [];
  const { checked, unpinned, bad } = judgeDigests({ files, allowlist });
  if (bad.length) {
    console.error('[check-compose-image-digests] FAIL:');
    for (const b of bad) console.error('  - ' + b);
    console.error(
      '修法：实测 digest 后钉版（docker buildx imagetools inspect <image>），或登记豁免并写理由。'
    );
    process.exit(1);
  }
  console.log(
    `[check-compose-image-digests] OK：${checked} 条生产路径镜像，${unpinned.length} 条未钉均已登记豁免`
  );
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  if (process.argv.includes('--self-test')) selfTest();
  else main();
}
