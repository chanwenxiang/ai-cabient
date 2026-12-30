#!/usr/bin/env node
/**
 * `check-deploy-flyway-watermark.mjs` 的负向夹具：完整链绿、逐环删弱必红。
 *   node scripts/check-deploy-flyway-watermark.test.mjs
 */
import { ANCHORS, evaluate } from './check-deploy-flyway-watermark.mjs';

const TAG = '[check-deploy-flyway-watermark.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const GOOD = [
  'UNTRACKED_MIGRATIONS="$(git ls-files --others --exclude-standard -- \\',
  '  services/trade-service/src/main/resources/db/migration \\',
  '  services/trade-service/src/main/resources/db/seed || true)"',
  'if [ -n "$UNTRACKED_MIGRATIONS" ]; then',
  '  echo "存在未跟踪迁移"',
  '  exit 1',
  'fi',
  'FLYWAY_EXPECTED="$(git ls-tree -r --name-only HEAD -- \\',
  '    services/trade-service/src/main/resources/db/migration \\',
  '    services/trade-service/src/main/resources/db/seed \\',
  "  | sed -n 's|.*/V\\([0-9][0-9.]*\\)__.*|\\1|p' | sort -t. -k1,1n | tail -1)\"",
  '[ -n "$FLYWAY_EXPECTED" ] || { echo "未找到迁移"; exit 1; }',
  'ssh host bash -s -- "$PROD_DIR" "$SHA" "$FLYWAY_EXPECTED" << \'REMOTE3\'',
  'DIR="$1"; SHA="$2"; FLYWAY_EXPECTED="$3"',
  'FLYWAY_HEAD=$($C exec -T postgres sh -c \'psql -At -c "select version, success from flyway_schema_history where version is not null order by installed_rank desc limit 1"\')',
  'FLYWAY_FAILED=$($C exec -T postgres sh -c \'psql -At -c "select count(*) from flyway_schema_history where success = false"\')',
  '[ -n "$FLYWAY_HEAD" ] || { echo "无版本记录"; exit 1; }',
  '[ "$FLYWAY_FAILED" = "0" ] || { echo "有失败记录"; exit 1; }',
  'FLYWAY_HEAD_VERSION="${FLYWAY_HEAD%%|*}"',
  '[ "$FLYWAY_HEAD_VERSION" = "$FLYWAY_EXPECTED" ] || {',
  '  echo "水位不一致"',
  '  exit 1',
  '}',
  'FLYWAY_RECENT=$($C exec -T postgres sh -c \'psql -At -c "select version, success, installed_on from flyway_schema_history where version is not null order by installed_rank desc limit 10"\')',
  '[ -n "$FLYWAY_RECENT" ] || { echo "回查为空"; exit 1; }',
  '{',
  '  echo "flyway_recent_version_success_installed_on:"',
  '  printf \'%s\\n\' "$FLYWAY_RECENT"',
  '} > "$DIR/.deploy-evidence.txt"',
  '{ echo "---"; cat "$DIR/.deploy-evidence.txt"; } >> "$DIR/.deploy-evidence-history.txt"',
  'REMOTE3'
].join('\n');

assert(evaluate(GOOD).length === 0, `完整链必须绿，实际：${evaluate(GOOD).join('; ')}`);
assert(ANCHORS.length >= 10, '锚点数下限（防夹具与门禁一起缩水）');

// 逐环删弱：每种删法都必须红且点名对应锚点
const mutations = [
  ['untracked-guard', GOOD.replace('git ls-files --others', 'git ls-files')],
  [
    'expected-from-head',
    GOOD.replace('git ls-tree -r --name-only HEAD', 'git ls-tree -r --name-only origin/dev')
  ],
  [
    'expected-nonempty',
    GOOD.replace('[ -n "$FLYWAY_EXPECTED" ] || { echo "未找到迁移"; exit 1; }', ':')
  ],
  ['expected-passed-remote', GOOD.replace('"$SHA" "$FLYWAY_EXPECTED"', '"$SHA"')],
  ['failed-query', GOOD.replace('where success = false', 'where success = true')],
  ['failed-zero', GOOD.replace('[ "$FLYWAY_FAILED" = "0" ]', '[ "$FLYWAY_FAILED" != "999" ]')],
  [
    'watermark-equal',
    GOOD.replace('[ "$FLYWAY_HEAD_VERSION" = "$FLYWAY_EXPECTED" ]', '[ -n "$FLYWAY_HEAD_VERSION" ]')
  ],
  [
    'recent-per-version-query',
    GOOD.replace('select version, success, installed_on', 'select version, success')
  ],
  ['recent-nonempty', GOOD.replace('[ -n "$FLYWAY_RECENT" ]', '[ -n "$FLYWAY_HEAD" ]')],
  [
    'evidence-history-append',
    GOOD.replace('>> "$DIR/.deploy-evidence-history.txt"', '> "$DIR/.deploy-evidence-history.txt"')
  ],
  // 2026-12-30 语义补：此前未逐环覆盖的 4 个锚点
  [
    'untracked-abort',
    GOOD.replace(
      'if [ -n "$UNTRACKED_MIGRATIONS" ]; then\n  echo "存在未跟踪迁移"\n  exit 1\nfi',
      'if [ -n "$UNTRACKED_MIGRATIONS" ]; then\n  echo "存在未跟踪迁移"\nfi'
    )
  ],
  [
    'head-query',
    GOOD.replace('order by installed_rank desc limit 1', 'order by installed_rank asc limit 1')
  ],
  ['head-nonempty', GOOD.replace('[ -n "$FLYWAY_HEAD" ] || { echo "无版本记录"; exit 1; }', ':')],
  [
    'recent-in-evidence',
    GOOD.replace('flyway_recent_version_success_installed_on:', 'flyway_recent:')
  ]
];
for (const [id, mutated] of mutations) {
  const problems = evaluate(mutated);
  assert(
    problems.some((p) => p.includes(id)),
    `删弱 ${id} 必须红并点名，实际：${problems.join('; ') || '(绿)'}`
  );
}

// 顺序语义（2026-12-30 补）：锚点都在但顺序反了必须红
{
  const lines = GOOD.split('\n');
  const sshAt = lines.findIndex((l) => l.includes('bash -s --'));
  const expectedAt = lines.findIndex((l) => l.startsWith('FLYWAY_EXPECTED='));
  const swapped = [...lines];
  const [sshLine] = swapped.splice(sshAt, 1);
  swapped.splice(expectedAt, 0, sshLine);
  assert(
    evaluate(swapped.join('\n')).some((p) => p.includes('顺序错误')),
    'ssh 传参在期望水位计算之前必须红'
  );
}
assert(
  evaluate(
    GOOD.replace(
      '[ "$FLYWAY_HEAD_VERSION" = "$FLYWAY_EXPECTED" ]',
      '[ "$FLYWAY_HEAD_VERSION" = "$FLYWAY_EXPECTED" ] || true; [ "$FLYWAY_HEAD_VERSION" = "$FLYWAY_EXPECTED" ]'
    )
  ).length === 0,
  '水位比对锚点形态不变时不误红（顺序补例的对照组）'
);

// 注释冒充不得过关：把整条链注释掉 ⇒ 全锚点缺失必红
const commented = GOOD.split('\n')
  .map((l) => `# ${l}`)
  .join('\n');
assert(evaluate(commented).length >= ANCHORS.length, '全注释的链必须红（注释字样不算数）');

// CRLF 源码与 LF 同判
assert(evaluate(GOOD.replace(/\n/g, '\r\n')).length === 0, 'CRLF 完整链必须绿');

// 空源码 fail-closed
assert(evaluate('').length >= ANCHORS.length, '空源码必须红');

console.log(`${TAG} OK：${checks} 项断言全过`);
