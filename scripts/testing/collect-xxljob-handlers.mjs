#!/usr/bin/env node
/**
 * XXL-JOB 定时任务清单采集（P0 前置，测试计划 §12.1 / §17）。
 *
 * 产出 `docs/testing/xxljob-handlers.json`：
 *   - handlers：源码里所有 `@XxlJob("name")` 具名 handler（名称/类/方法/文件/是否已在排期种子注册）；
 *   - seedJobs：`infra/xxl-job/seed_aicabinet_jobs.sql` 里排期的 job（id/描述/cron/handler）；
 *   - managedTasks：`XxlJobManagedTasks.KEYS` 托管任务 key 与 `ScheduleZones.XXL_CRON_BY_TASK` 的 cron，
 *     含「是否有具名 handler / 是否已注册调度种子」。
 *
 * 用法：node scripts/testing/collect-xxljob-handlers.mjs
 */
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const OUT = join(ROOT, 'docs', 'testing', 'xxljob-handlers.json');
const TAG = '[collect-xxljob-handlers]';

function walkJava(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const e of readdirSync(dir, { withFileTypes: true })) {
    if (['target', 'node_modules', '.git'].includes(e.name)) continue;
    const full = join(dir, e.name);
    if (e.isDirectory()) walkJava(full, out);
    else if (e.name.endsWith('.java')) out.push(full);
  }
  return out;
}

function maskComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

export function extractXxlHandlers(files) {
  const handlers = [];
  for (const full of files) {
    const raw = readFileSync(full, 'utf8');
    const src = maskComments(raw);
    const classMatch = src.match(/\bclass\s+([A-Za-z_$][\w$]*)/);
    const className = classMatch
      ? classMatch[1]
      : full
          .split(/[\\/]/)
          .pop()
          .replace(/\.java$/, '');
    const re = /@XxlJob\s*\(\s*"([^"]+)"\s*\)/g;
    let m;
    while ((m = re.exec(src)) !== null) {
      const after = src.slice(m.index + m[0].length);
      const methodMatch = after.match(/\bpublic\s+[\w<>\[\],\s?]+\s+([A-Za-z_$][\w$]*)\s*\(/);
      handlers.push({
        jobName: m[1],
        className,
        methodName: methodMatch ? methodMatch[1] : null,
        file: full.replace(ROOT, '').replace(/\\/g, '/').replace(/^\//, '')
      });
    }
  }
  return handlers.sort((a, b) => a.jobName.localeCompare(b.jobName));
}

export function parseSeedJobs(sql) {
  const jobs = [];
  const valuesIdx = sql.indexOf('VALUES');
  if (valuesIdx < 0) return jobs;
  const body = sql.slice(valuesIdx + 'VALUES'.length);
  // 逐行聚合每个 `(id, 10, ...` 行块（每行以 `),` 或 `);` 收尾）
  const lines = body.split(/\r?\n/);
  const blocks = [];
  let cur = null;
  for (const line of lines) {
    const start = line.match(/^\s*\(\s*(\d+)\s*,\s*10\s*,/);
    if (start) {
      if (cur) blocks.push(cur);
      cur = line;
    } else if (cur) {
      cur += `\n${line}`;
    }
    if (cur && /\)\s*[,;]\s*$/.test(line.trim())) {
      blocks.push(cur);
      cur = null;
    }
  }
  if (cur) blocks.push(cur);
  for (const b of blocks) {
    const id = (b.match(/^\s*\(\s*(\d+)/) || [])[1];
    const descMatch = b.match(/^\s*\(\s*\d+\s*,\s*10\s*,\s*'([^']*)'/);
    const cronMatch = b.match(/'CRON'\s*,\s*'([^']+)'/);
    const handlerMatch = b.match(/'FAILOVER'\s*,\s*\n?\s*'([^']+)'/);
    if (id && handlerMatch) {
      jobs.push({
        id: Number(id),
        desc: descMatch ? descMatch[1] : '',
        cron: cronMatch ? cronMatch[1] : '',
        handler: handlerMatch[1]
      });
    }
  }
  return jobs.sort((a, b) => a.id - b.id);
}

function extractManaged() {
  const managedFile = join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/XxlJobManagedTasks.java'
  );
  const zonesFile = join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/support/ScheduleZones.java'
  );
  const keys = [];
  if (existsSync(managedFile)) {
    const src = readFileSync(managedFile, 'utf8');
    const block = src.match(/KEYS\s*=\s*Set\.of\(([\s\S]*?)\);/);
    if (block) {
      for (const m of block[1].matchAll(/"([^"]+)"/g)) keys.push(m[1]);
    }
  }
  const cronByKey = {};
  if (existsSync(zonesFile)) {
    const src = readFileSync(zonesFile, 'utf8');
    for (const m of src.matchAll(/Map\.entry\(\s*"([^"]+)"\s*,\s*"([^"]+)"\s*\)/g)) {
      cronByKey[m[1]] = m[2];
    }
  }
  return { keys: [...new Set(keys)], cronByKey };
}

function main() {
  const javaFiles = walkJava(join(ROOT, 'services'));
  const handlers = extractXxlHandlers(javaFiles);
  const seedPath = join(ROOT, 'infra/xxl-job/seed_aicabinet_jobs.sql');
  if (!existsSync(seedPath)) {
    console.error(`${TAG} FAIL：缺少 infra/xxl-job/seed_aicabinet_jobs.sql`);
    process.exit(1);
  }
  const seedJobs = parseSeedJobs(readFileSync(seedPath, 'utf8'));
  if (handlers.length === 0 || seedJobs.length === 0) {
    console.error(
      `${TAG} FAIL：解析结果为空（handlers=${handlers.length}, seedJobs=${seedJobs.length}）——解析器漂移`
    );
    process.exit(1);
  }
  const handlerNames = new Set(handlers.map((h) => h.jobName));
  const enrichedHandlers = handlers.map((h) => {
    const seed = seedJobs.find((j) => j.handler === h.jobName);
    return { ...h, registeredInSeed: Boolean(seed), seedCron: seed?.cron || null };
  });
  const { keys, cronByKey } = extractManaged();
  const managedTasks = keys.map((key) => {
    const named = handlers.find((h) => h.jobName.includes('runScheduledTask') || false);
    const registered = seedJobs.some((j) => j.handler === 'runScheduledTask');
    return {
      taskKey: key,
      cron: cronByKey[key] || null,
      hasCron: Boolean(cronByKey[key]),
      namedHandler: named?.jobName || null,
      registeredInSeed: registered
    };
  });
  const out = {
    meta: {
      generatedAt: new Date().toISOString(),
      gitSha: (() => {
        try {
          return execFileSync('git', ['rev-parse', 'HEAD'], { cwd: ROOT, encoding: 'utf8' }).trim();
        } catch {
          return 'unknown';
        }
      })(),
      source:
        '@XxlJob 注解 + infra/xxl-job/seed_aicabinet_jobs.sql + ScheduleZones.XXL_CRON_BY_TASK',
      namedHandlerCount: enrichedHandlers.length,
      seedJobCount: seedJobs.length,
      managedTaskCount: managedTasks.length,
      handlersNotRegisteredInSeed: enrichedHandlers
        .filter((h) => !h.registeredInSeed)
        .map((h) => h.jobName),
      seedHandlersWithoutCode: seedJobs
        .filter((j) => j.handler !== 'runScheduledTask' && !handlerNames.has(j.handler))
        .map((j) => j.handler),
      managedTasksWithoutCron: managedTasks.filter((t) => !t.hasCron).map((t) => t.taskKey)
    },
    handlers: enrichedHandlers,
    seedJobs,
    managedTasks
  };
  writeFileSync(OUT, `${JSON.stringify(out, null, 2)}\n`, 'utf8');
  console.log(
    `${TAG} 写入 docs/testing/xxljob-handlers.json：@XxlJob ${handlers.length} 个、seed job ${seedJobs.length} 条、托管任务 ${managedTasks.length} 个`
  );
  if (
    out.meta.handlersNotRegisteredInSeed.length ||
    out.meta.seedHandlersWithoutCode.length ||
    out.meta.managedTasksWithoutCron.length
  ) {
    console.log(`${TAG} 注意：`, JSON.stringify(out.meta, null, 2));
  }
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) main();
