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
  ]
];
for (const [id, mutated] of mutations) {
  const problems = evaluate(mutated);
  assert(
    problems.some((p) => p.includes(id)),
    `删弱 ${id} 必须红并点名，实际：${problems.join('; ') || '(绿)'}`
  );
}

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
