#!/usr/bin/env node
/**
 * `check-deploy-pipefail-sigpipe.mjs` 的负向夹具。
 *   node scripts/check-deploy-pipefail-sigpipe.test.mjs
 */
import { evaluate, logicalLines, splitPipeline } from './check-deploy-pipefail-sigpipe.mjs';

const TAG = '[check-deploy-pipefail-sigpipe.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const judge = (src) => evaluate([{ rel: 'fixture.yml', src }]).problems;

// 1) 原事故形态必须红：printf 变量清单 | grep -q（2026-12-28 PR #29）
assert(
  judge("set -euo pipefail\nprintf '%s\\n' \"$CHANGED\" | grep -qE '^(services/)'").length === 1,
  'printf "$CHANGED" | grep -q 必须红'
);
assert(
  judge('printf \'%s\' "$MSG" | grep -qi skip').length === 1,
  'printf "$MSG" | grep -qi 必须红'
);
// 中间隔全量消费者（sort）也救不了：早退在管道尾，生产者照样吃 SIGPIPE
assert(
  judge('git show --name-only --format= HEAD | sort -u | head -30').length === 1,
  'git show | sort | head 必须红'
);
assert(judge('cat "$LOG" | grep -q ERROR').length === 1, 'cat | grep -q 必须红');
assert(judge("docker logs app 2>&1 | sed -n '1,50q'").length === 1, 'docker logs | sed …q 必须红');
assert(judge('grep -r pattern src | head -5').length === 1, 'grep -r | head 必须红');
// 续行拼接后仍要判到（deploy-prod.sh 里管道常折行）
assert(
  judge('printf \'%s\\n\' "$CHANGED" \\\n  | grep -q services').length === 1,
  '续行 printf | grep -q 必须红'
);

// 2) 现仓正解必须绿
assert(judge('grep -qE \'^(services/)\' <<<"$CHANGED"').length === 0, 'here-string grep -q 必须绿');
assert(
  judge('echo "文件数：$(printf \'%s\\n\' "$CHANGED" | grep -c . || true)"').length === 0,
  'printf | grep -c（全量读完）必须绿'
);
assert(
  judge("printf '%s\\n' \"$CHANGED\" | sed -n '1,30p'").length === 0,
  'printf | sed -n 1,30p（无 q）必须绿'
);
assert(judge('case "$MSG" in *\'[skip-deploy]\'*) SKIP=1 ;; esac').length === 0, 'case 匹配必须绿');
// 有界小输出刻意不判（判据边界，见门禁头注）
assert(
  judge('echo "$PUB_HDR" | grep -qi \'^strict-transport-security:\'').length === 0,
  'echo 响应头 | grep -qi 必须绿（有界）'
);
assert(
  judge('curl -fsS http://127.0.0.1:9090/rules | grep -q ScheduledTask').length === 0,
  'curl | grep -q 必须绿（有界）'
);
assert(
  judge('ls -1 target/surefire-reports | head -5 || true').length === 0,
  'ls | head 必须绿（有界诊断行）'
);

// 3) 注释与引号不得误判：注释里写着禁令本身、正则里的 | 不是管道
assert(
  judge('# 禁 printf | grep -q / head：pipefail 下会吃 SIGPIPE\nset -euo pipefail').length === 0,
  '整行注释里的禁令字样必须绿'
);
assert(
  judge('grep -qE \'^(services/|infra/)\' <<<"$CHANGED"').length === 0,
  '引号内正则的 | 不是管道，必须绿'
);
assert(splitPipeline('a || b | c').length === 2, '|| 不是管道符');
assert(
  logicalLines('a \\\r\n  | grep -q x\r\n# comment\r\nb').length === 2,
  'CRLF 归一 + 续行合并 + 整行注释剥离'
);

// 3b) 语义补（2026-12-30）：grep -m / awk exit 早退、find 大输出生产者
assert(judge('git log --oneline | grep -m 1 fix').length === 1, 'git log | grep -m 1 必须红');
assert(judge("git log --oneline | awk 'NR==1{exit}'").length === 1, 'git log | awk exit 必须红');
assert(judge('find services -name "*.java" | head -5').length === 1, 'find | head 必须红');

// 4) 管道计数锚点：扫不到管道时计数为 0（主程序据此 fail-closed）
assert(evaluate([{ rel: 'x.yml', src: 'name: x\n' }]).pipelineCount === 0, '无管道计数应为 0');

console.log(`${TAG} OK：${checks} 项断言全过`);
