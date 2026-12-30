#!/usr/bin/env node
/**
 * 门禁：部署面 shell（CI / deploy-prod 工作流 + deploy-prod.sh）里，
 * 无界大输出生产者不得接「早退消费者」（grep -q / head / sed …q）。
 *
 * 背景（2026-12-28 PR #29 实证，2026-12-29 复盘）：deploy-prod.yml gate 步
 * `set -euo pipefail` 下用 `printf '%s\n' "$CHANGED" | grep -qE …` 判部署面；
 * 改动集 1063 个文件时 grep 命中即早退、printf 还在写 ⇒ SIGPIPE(141)，
 * pipefail 把整条管道判失败 ⇒ should_deploy 被误判为 false，部署被静默跳过。
 * 修法已落地（here-string `grep -qE … <<<"$CHANGED"` + case 匹配），但只有
 * 注释写着「禁 printf | grep -q」，没有任何门禁防回归——下一个人顺手写回
 * 同形态，CI 仍全绿，直到下一次大改动集部署被跳过才发现。
 *
 * 判据（刻意窄，避免误报有界小输出）：
 *   生产者（输出量无界、可能超过管道缓冲 ~64KiB）：
 *     - printf 且参数含变量展开（printf '%s\n' "$CHANGED" 一类清单/日志转储）
 *     - git log/show/diff/ls-files/ls-tree/rev-list/status
 *     - cat / docker logs / journalctl / grep -r|-R（递归扫文件）
 *   消费者（命中/取够即早退，关闭读端）：
 *     - grep 带 q 标志（-q / -qi / -qE …，含 --quiet）
 *     - head（任意 -n）
 *     - sed -n '…q'（带 q 命令的脚本）
 *   生产者与消费者在同一条管道里（中间可隔 sort/tr 等全量消费者）即红。
 *   正解：here-string（grep -q … <<<"$VAR"）、case 匹配、grep -c（全量读完）、
 *   sed -n '1,30p'（无 q，全量读完）都不命中——现仓写法即如此。
 *
 * 已知不判（有界小输出，写进判据只会逼人加豁免）：
 *   echo "$HDR" | grep -qi（响应头，远小于管道缓冲）、curl … | grep -q
 *   （单响应）、ls … | head（目录清单诊断行）。它们若将来变成大输出，
 *   本门禁看不见——诚实记账，不假装全覆盖。
 *
 * fail-closed：锚点文件缺失、任一锚点文件里找不到 pipefail、或全仓扫到的
 * 管道数低于下限（提取规则失效）一律红，绝不「没扫到 = 没问题」。
 *
 *   node scripts/check-deploy-pipefail-sigpipe.mjs
 * 夹具：scripts/check-deploy-pipefail-sigpipe.test.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const TAG = '[check-deploy-pipefail-sigpipe]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');

/** 必须在场且必须含 pipefail 的锚点（部署判定面）。 */
export const ANCHORS = [
  '.github/workflows/ci.yml',
  '.github/workflows/deploy-prod.yml',
  'scripts/deploy-prod.sh'
];
/** 全仓管道数下限：低于它说明提取规则失效（现仓实测远高于此）。 */
export const MIN_PIPELINES = 10;

const PRODUCER_RES = [
  { name: 'printf 变量转储', re: /\bprintf\b[^|]*\$/ },
  { name: 'git 大输出', re: /\bgit\s+(?:log|show|diff|ls-files|ls-tree|rev-list|status)\b/ },
  { name: 'cat', re: /(?:^|[\s;&(])cat\s/ },
  { name: 'docker logs', re: /\bdocker\s+(?:logs|compose\b[^|]*\blogs)\b/ },
  { name: 'journalctl', re: /\bjournalctl\b/ },
  { name: 'grep -r 递归', re: /\bgrep\s+-[A-Za-z]*[rR]/ },
  { name: 'find 大输出', re: /(?:^|[\s;&(])find\s/ }
];

function isEarlyExitConsumer(segment) {
  const s = segment.trim();
  // grep -q / -qi / -qE / --quiet（-c 是全量读完，不算早退）
  if (/\bgrep\s+(?:-[A-Za-z]*q[A-Za-z]*|--quiet)\b/.test(s)) return 'grep -q';
  // grep -m N / --max-count=N 命中够数即早退，同 grep -q
  if (/\bgrep\s+(?:-[A-Za-z]*m\s*\d|--max-count(?:=|\s+)\d)/.test(s)) return 'grep -m';
  // awk '…{exit}' 首行即退，同 head
  if (/\bawk\b[^|]*\bexit\b/.test(s)) return 'awk exit';
  if (/(?:^|[\s;&(])head(?:\s|$)/.test(s)) return 'head';
  // sed -n '1,30p' 全量读完放行；脚本里带 q 命令（'1,30q' / '/re/q'）才早退
  const sed = s.match(/\bsed\s+(?:-[A-Za-z]*n[A-Za-z]*\s+)?(['"])(.*?)\1/);
  if (sed && /(?:^|[;,/0-9])q(?:$|[;\s])/.test(sed[2])) return 'sed …q';
  return null;
}

function producerOf(segment) {
  for (const { name, re } of PRODUCER_RES) {
    if (re.test(segment)) return name;
  }
  return null;
}

/**
 * 把源码切成逻辑行：归一 CRLF、剥整行注释、合并行尾 `\` 续行。
 * 返回 [{line: 起始行号, text}]。行内注释不剥（`#` 可能在引号/正则里，
 * 误剥会把真违规切掉；整行注释已覆盖「注释里写着禁 printf | grep -q」形态）。
 */
export function logicalLines(src) {
  const out = [];
  let buf = null;
  let startLine = 0;
  const rawLines = String(src).replace(/\r\n?/g, '\n').split('\n');
  for (let i = 0; i < rawLines.length; i++) {
    const raw = rawLines[i];
    if (buf === null && /^\s*#/.test(raw)) continue;
    if (buf === null) {
      buf = raw;
      startLine = i + 1;
    } else {
      buf += ` ${raw.trim()}`;
    }
    if (/\\\s*$/.test(buf)) {
      buf = buf.replace(/\\\s*$/, '');
      continue;
    }
    out.push({ line: startLine, text: buf });
    buf = null;
  }
  if (buf !== null) out.push({ line: startLine, text: buf });
  return out;
}

/** 按管道符切段：`||` 不是管道，引号内的 `|` 不是管道。 */
export function splitPipeline(text) {
  const segments = [];
  let cur = '';
  let quote = null;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quote) {
      cur += ch;
      if (ch === quote && text[i - 1] !== '\\') quote = null;
      continue;
    }
    if (ch === "'" || ch === '"') {
      quote = ch;
      cur += ch;
      continue;
    }
    if (ch === '|') {
      if (text[i + 1] === '|') {
        cur += '||';
        i++;
        continue;
      }
      segments.push(cur);
      cur = '';
      continue;
    }
    cur += ch;
  }
  segments.push(cur);
  return segments;
}

/**
 * 纯判定：[{rel, src}] → {problems, pipelineCount}。
 * 任一逻辑行内，生产者段之后出现早退消费者段即红（逐处点名文件:行）。
 */
export function evaluate(files) {
  const problems = [];
  let pipelineCount = 0;
  for (const { rel, src } of files) {
    for (const { line, text } of logicalLines(src)) {
      const segments = splitPipeline(text);
      if (segments.length < 2) continue;
      pipelineCount++;
      let producer = null;
      for (const segment of segments) {
        const consumer = producer ? isEarlyExitConsumer(segment) : null;
        if (consumer) {
          problems.push(
            `${rel}:${line} ${producer} 接早退消费者 ${consumer}（pipefail 下生产者吃 SIGPIPE，` +
              `大输出时整条管道误判失败）——改 here-string / case / grep -c：${text.trim().slice(0, 160)}`
          );
          break;
        }
        producer = producer || producerOf(segment);
      }
    }
  }
  return { problems, pipelineCount };
}

function main() {
  const problems = [];
  const files = [];
  const workflowDir = join(ROOT, '.github/workflows');
  let workflowNames = [];
  try {
    workflowNames = readdirSync(workflowDir)
      .filter((n) => /\.ya?ml$/.test(n))
      .sort();
  } catch (e) {
    console.error(`${TAG} FAIL：读不到 .github/workflows（${e.message}），fail-closed`);
    process.exit(1);
  }
  const rels = [...workflowNames.map((n) => `.github/workflows/${n}`), 'scripts/deploy-prod.sh'];
  for (const rel of rels) {
    const abs = join(ROOT, rel);
    if (!existsSync(abs)) {
      problems.push(`${rel} 缺失（锚点文件不在场，无法判定，fail-closed）`);
      continue;
    }
    files.push({ rel, src: readFileSync(abs, 'utf8') });
  }
  for (const anchor of ANCHORS) {
    const hit = files.find((f) => f.rel === anchor);
    if (!hit) {
      if (!problems.some((p) => p.startsWith(anchor))) {
        problems.push(`${anchor} 未被扫到（锚点失效，fail-closed）`);
      }
    } else if (!/pipefail/.test(hit.src)) {
      problems.push(
        `${anchor} 里找不到 pipefail——部署判定面丢了 pipefail 或提取规则失效，fail-closed`
      );
    }
  }
  const { problems: pipeProblems, pipelineCount } = evaluate(files);
  problems.push(...pipeProblems);
  if (pipelineCount < MIN_PIPELINES) {
    problems.push(
      `只扫到 ${pipelineCount} 条管道（下限 ${MIN_PIPELINES}）——提取规则可能失效，fail-closed`
    );
  }
  if (problems.length) {
    console.error(`${TAG} FAIL：\n  ${problems.join('\n  ')}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${files.length} 个部署面文件、${pipelineCount} 条管道，无无界生产者接早退消费者`
  );
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
