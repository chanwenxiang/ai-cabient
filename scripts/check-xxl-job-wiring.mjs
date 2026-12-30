#!/usr/bin/env node
/**
 * XXL-JOB「托管任务」接线一致性门禁。
 *
 * 背景（第十轮 P0）：内置 @Scheduled 会对 `XxlJobManagedTasks` 清单里的任务
 * **无条件让位**给 XXL-JOB（见 ScheduledTaskService.shouldYieldToXxlJob）。于是这条
 * 链路上任何一处漂移，都会让任务**永久且静默地停跑**：内置调度不再兜底，业务表
 * last_run_at 只是停止推进，没有任何报错，测试也覆盖不到（测试不跑 docker）。
 * 实测曾发生：`XXL_JOB_ADMIN_ADDRESSES` 多带 `/xxl-job-admin` 前缀 → 执行器注册
 * 吃 404 → `xxl_job_registry` 为空 → 11 个任务（对账/分账/佣金/保证金/自动解锁…）
 * 100% 派发 "Address Router Fail"，停跑约 19 小时无人发现。
 *
 * 代码侧可静态校验的契约：
 *
 *   XxlJobManagedTasks.KEYS              （Java：哪些任务必须让位）
 *        ↕ 每个 key 必须有具名 handler
 *   ScheduledTaskXxlJobHandler           （@XxlJob("xxxJob") → runKey("<taskKey>")）
 *        ↕ 每个具名 handler 必须被排期
 *   infra/xxl-job/seed_aicabinet_jobs.sql（executor_handler 列）
 *        ↕ schedule_conf 必须与 ScheduleZones.XXL_CRON_BY_TASK 逐条一致
 *
 * 业务定时任务**全量托管**（2026-09-16 起，生产多实例）后新增四条硬校验：
 *   - 每个托管 key 必须在 ScheduleZones.XXL_CRON_BY_TASK 有 cron，且与种子的 schedule_conf
 *     **逐条相同**。两处手工维护必然漂移，而超期看护阈值是按调度周期推的 —— cron 漂移会
 *     连带把看护阈值带偏。
 *   - 每个托管 key 必须在 ScheduledTaskRegistry 注册，否则调度中心派发进来后
 *     registry.get(key) 为空 → handleFail「任务未注册」→ 任务照停。
 *   - **cron 必须静态可解析**：6 段 Quartz，且「日」/「周」二者只能有一个是 `?`。
 *     「两处一致」只保证不漂移，**不保证调度器解析得了** —— 实测 `ops-fee-bill-monthly`
 *     曾写成 7 段 `0 30 1 1 * * ?`（日=1 与周=* 同时限定），XXL `storeExpressionVals` 抛错、
 *     `refreshNextValidTime` 失败，该 job 永不触发，而当时 3.1~3.9 全部通过。
 *   - 托管任务的「最大静默时长」必须覆盖（见下）。
 *
 * 另外校验两处曾真实引发故障/掩盖故障的漂移：
 *   - xxl-job-admin 3.x 的 context-path 是 "/"，执行器侧 `XXL_JOB_ADMIN_ADDRESSES`
 *     的路径部分必须与之一致（多一段前缀 = 注册 404 = 全部托管任务停跑）。
 *   - 超期看护暴露的 Gauge 必须有 Prometheus 规则消费，否则「指标告警」这一路是假的
 *     （实证：tasks_scheduled_execution_seconds_count{outcome="ERROR"} 长期有值却无人报警）。
 *
 *   node scripts/check-xxl-job-wiring.mjs
 */
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根
// （CI 可被改指假树假绿）；夹具把门禁复制进沙箱 scripts/ 后 spawn。
const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-xxl-job-wiring]';

const MANAGED_TASKS_FILE = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'java',
  'com',
  'aicabinet',
  'trade',
  'service',
  'XxlJobManagedTasks.java'
);
const HANDLER_FILE = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'java',
  'com',
  'aicabinet',
  'trade',
  'service',
  'ScheduledTaskXxlJobHandler.java'
);
const SEED_FILE = join(root, 'infra', 'xxl-job', 'seed_aicabinet_jobs.sql');
const INFRA_DIR = join(root, 'infra');

function read(file, label) {
  try {
    return readFileSync(file, 'utf8');
  } catch (error) {
    fail(`无法读取 ${label}`, [file, String(error.message)]);
  }
  return '';
}

function fail(message, details = []) {
  console.error(`${TAG} FAIL: ${message}`);
  for (const line of details) if (line) console.error(`  ${line}`);
  process.exit(1);
}

/**
 * 剥掉整行 Java 注释后再做文本检索。
 *
 * 纯文本检索会把**被注释掉的代码**也算作「存在」，于是「把一段接线注释掉」或「注释里举例写了
 * 一个 taskKey」都会骗过门禁。负向验证实测确认过这种假绿（`// Gauge.builder("…"` 仍被当成已暴露指标）。
 * 只处理行首注释（`//`、`/*`、javadoc 的 `*`）：本脚本的锚点都是行首结构的声明，尾随注释不构成风险。
 */
function stripJavaComments(source) {
  return source
    .split('\n')
    .filter((line) => {
      const trimmed = line.trim();
      return !trimmed.startsWith('//') && !trimmed.startsWith('*') && !trimmed.startsWith('/*');
    })
    .join('\n');
}

/** 读 Java 源码并剥离注释行 —— 所有 Java 侧解析一律走这里，避免「注释掉的代码算数」。 */
function readJava(file, label) {
  return stripJavaComments(read(file, label));
}

/** 归一化 URL/context-path 的路径部分：无路径、空、尾部斜杠都视为 "/"。 */
function normalizePath(value) {
  if (!value) return '/';
  const trimmed = value.trim().replace(/\/+$/, '');
  if (!trimmed || trimmed === '/') return '/';
  return trimmed.startsWith('/') ? trimmed : `/${trimmed}`;
}

/** 取 URL 的路径部分（scheme://host:port[/path]）。非法 URL 返回 null。 */
function urlPath(url) {
  const match = url.trim().match(/^[a-z][a-z0-9+.-]*:\/\/[^/]+(\/.*)?$/i);
  if (!match) return null;
  return normalizePath(match[1] || '/');
}

// ── 1. Java 清单：哪些任务必须让位 ────────────────────────────────────────────
const managedSource = readJava(MANAGED_TASKS_FILE, 'XxlJobManagedTasks.java');
const keysAnchor = managedSource.indexOf('KEYS = Set.of(');
if (keysAnchor < 0) {
  fail('XxlJobManagedTasks.java 中找不到 KEYS = Set.of( 锚点，门禁已失效，请同步本脚本');
}
const keysEnd = managedSource.indexOf(');', keysAnchor);
if (keysEnd < 0) fail('XxlJobManagedTasks.java 的 KEYS 声明无法解析');
const managedKeys = [
  ...managedSource.slice(keysAnchor, keysEnd).matchAll(/"([a-z0-9][a-z0-9-]*)"/g)
].map((m) => m[1]);
if (managedKeys.length === 0) fail('XxlJobManagedTasks.KEYS 未解析出任何 taskKey，门禁已失效');

// ── 2. Handler：@XxlJob("xxxJob") → runKey("<taskKey>") ──────────────────────
const handlerSource = readJava(HANDLER_FILE, 'ScheduledTaskXxlJobHandler.java');
const pairPattern =
  /@XxlJob\("([A-Za-z0-9_$]+)"\)\s*public\s+void\s+[A-Za-z0-9_$]+\(\)\s*\{\s*runKey\("([a-z0-9][a-z0-9-]*)"\)/g;
const pairs = [...handlerSource.matchAll(pairPattern)].map((m) => ({
  handler: m[1],
  taskKey: m[2]
}));
if (pairs.length === 0) {
  fail('ScheduledTaskXxlJobHandler.java 未解析出任何「@XxlJob + runKey(字面量)」配对，门禁已失效');
}
const namedHandlers = new Set(pairs.map((p) => p.handler));
const keyToHandlers = new Map();
for (const { handler, taskKey } of pairs) {
  if (!keyToHandlers.has(taskKey)) keyToHandlers.set(taskKey, []);
  keyToHandlers.get(taskKey).push(handler);
}

// ── 3. 种子：executor_handler 列 ─────────────────────────────────────────────
// 行结构固定为 ` 'handler', '', 'SERIAL_EXECUTION', ...`，故以 SERIAL_EXECUTION 为锚，
// 取该行第一个引号字面量。避免依赖 handler 命名后缀（不强制叫 *Job）。
const seedSource = read(SEED_FILE, 'seed_aicabinet_jobs.sql');
const seededHandlers = new Set();
for (const line of seedSource.split('\n')) {
  if (!line.includes('SERIAL_EXECUTION')) continue;
  const match = line.match(/'([^']+)'/);
  if (match) seededHandlers.add(match[1]);
}
if (seededHandlers.size === 0) {
  fail('seed_aicabinet_jobs.sql 未解析出任何 executor_handler，门禁已失效');
}

const problems = [];

// 3.1 托管但无具名 handler：通用 runScheduledTask 不算（种子不会自动带 JobParam）
const noHandler = managedKeys.filter((key) => !keyToHandlers.has(key));
if (noHandler.length) {
  problems.push(
    `托管任务缺少具名 @XxlJob handler（只有通用 runScheduledTask 不够）：${noHandler.join(', ')}`
  );
}

// 3.2 具名 handler 未排期 → 永远不会有触发
const unscheduled = [...namedHandlers].filter((h) => !seededHandlers.has(h)).sort();
if (unscheduled.length) {
  problems.push(`@XxlJob handler 未在 seed_aicabinet_jobs.sql 排期：${unscheduled.join(', ')}`);
}

// 3.3 种子引用了不存在的 handler → 派发报 job handler not found
const dangling = [...seededHandlers].filter((h) => !namedHandlers.has(h)).sort();
if (dangling.length) {
  problems.push(`种子排期了不存在的 handler：${dangling.join(', ')}`);
}

// 3.4 具名 handler 指向未托管 key → 运行时会被 runKey 拒绝（handleFail）
const unmanaged = [...new Set(pairs.map((p) => p.taskKey))]
  .filter((key) => !managedKeys.includes(key))
  .sort();
if (unmanaged.length) {
  problems.push(
    `@XxlJob handler 指向未在 XxlJobManagedTasks.KEYS 登记的 taskKey：${unmanaged.join(', ')}`
  );
}

// 3.5 每个托管任务必须有「最大静默时长」阈值 —— 超期看护靠它判定停跑，
//     缺条目会让该任务被静默跳过，看护等于不存在。
const zonesFile = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'java',
  'com',
  'aicabinet',
  'trade',
  'support',
  'ScheduleZones.java'
);
const zonesSource = readJava(zonesFile, 'ScheduleZones.java');
const maxSilenceAnchor = zonesSource.indexOf('MAX_SILENCE_BY_TASK = Map.ofEntries(');
if (maxSilenceAnchor < 0) {
  fail('ScheduleZones.java 中找不到 MAX_SILENCE_BY_TASK 锚点，门禁已失效，请同步本脚本');
}
const maxSilenceEnd = zonesSource.indexOf(');', maxSilenceAnchor);
if (maxSilenceEnd < 0) fail('ScheduleZones.java 的 MAX_SILENCE_BY_TASK 声明无法解析');
const watchKeys = [
  ...zonesSource.slice(maxSilenceAnchor, maxSilenceEnd).matchAll(/Map\.entry\("([a-z0-9-]+)"/g)
].map((m) => m[1]);
if (watchKeys.length === 0) fail('MAX_SILENCE_BY_TASK 未解析出任何条目，门禁已失效');

const unwatched = managedKeys.filter((key) => !watchKeys.includes(key));
if (unwatched.length) {
  problems.push(
    `托管任务缺少超期看护阈值（ScheduleZones.MAX_SILENCE_BY_TASK）：${unwatched.join(', ')}` +
      ` —— 缺条目时看护会静默跳过该任务，停跑无人发现`
  );
}

// 3.6 看护者自己不能进托管清单：它一旦让位，就会跟着被看护的对象一起停跑
const MONITOR_KEY = 'scheduled-task-stale-monitor';
if (managedKeys.includes(MONITOR_KEY)) {
  problems.push(
    `${MONITOR_KEY} 不应出现在 XxlJobManagedTasks.KEYS 中：看护任务必须由 Spring 常驻执行，` +
      `否则调度中心出故障时它与被看护任务同时停跑`
  );
}

// 3.7 看护/自检暴露的指标必须有告警规则消费 ——「指标存在但无人消费」等于没有告警。
//     实证：`tasks_scheduled_execution_seconds_count{...GrowthLogArchiveScheduler,
//     error="UnsupportedTemporalTypeException",outcome="ERROR"}` 长期为 1，
//     而 alert_rules.yml 里无任何规则引用该指标族 —— 任务 100% 失败却零告警。
//     同理，看护自己新加的 Gauge 若没人消费，三路可见性里那条「指标告警」就是假的。
//
//     ⚠️ 扫描范围必须覆盖**每一个**暴露指标的装置，不能只看超期看护：
//     新增 XxlJobWiringSelfCheck 后若漏扫，删掉它的告警规则不会被任何门禁拦住。
//     故此处按「已知装置清单」逐个扫描，任一装置解析不出指标即判门禁失效（防止装置被静默移除）。
const alertRulesSource = read(
  join(root, 'infra', 'prometheus', 'alert_rules.yml'),
  'alert_rules.yml'
);
const GAUGE_SOURCES = [
  {
    label: 'ScheduledTaskStaleMonitor.java',
    path: join(
      root,
      'services',
      'trade-service',
      'src',
      'main',
      'java',
      'com',
      'aicabinet',
      'trade',
      'service',
      'ScheduledTaskStaleMonitor.java'
    )
  },
  {
    label: 'XxlJobWiringSelfCheck.java',
    path: join(
      root,
      'services',
      'trade-service',
      'src',
      'main',
      'java',
      'com',
      'aicabinet',
      'trade',
      'config',
      'XxlJobWiringSelfCheck.java'
    )
  },
  {
    // 非 XXL 装置也登记在此：规则 3.7 的语义是「**任何**暴露指标的启动期自检都必须有人消费」。
    // 漏登记 ⇒ 删掉它的告警规则不会被任何门禁拦住（这正是 3.7 注释警告的形态）。
    label: 'SchedulingPoolCapacitySelfCheck.java',
    path: join(
      root,
      'services',
      'trade-service',
      'src',
      'main',
      'java',
      'com',
      'aicabinet',
      'trade',
      'config',
      'SchedulingPoolCapacitySelfCheck.java'
    )
  }
];
// Micrometer 的 "a.b.c" 落到 Prometheus 是 "a_b_c"（已用 /actuator/prometheus 实测核对）。
//
// ⚠️ 指标名允许写成**常量的引用**（`Gauge.builder(GAUGE_NAME, …)`）—— 那是合法且更常见的写法。
// 早期只匹配字符串字面量 `Gauge.builder("a.b.c"`，于是把「指标名抽成常量」这种纯重构判成
// 「门禁已失效」（2026-09-18 实跑假红）。故这里两级解析：字面量 → 同文件内的 `String NAME = "…"`。
// 解析不出来的常量不会被静默跳过，而是列进 unresolved 显式报错（假绿比假红更危险）。
const monitorGauges = [];
for (const source of GAUGE_SOURCES) {
  const sourceCode = readJava(source.path, source.label);
  const unresolved = new Set();
  const gauges = [
    ...new Set(
      [...sourceCode.matchAll(/Gauge\.builder\((?:"([a-z0-9.]+)"|([A-Za-z_][A-Za-z0-9_]*))/g)]
        .map((m) => {
          if (m[1]) return m[1].replace(/\./g, '_');
          const constName = m[2];
          // 常量声明必须锚定到 `"…";` 结尾：否则 `"a.b.c" + ".ok";` 会被截成前缀 `a_b_c`，
          // 而下面的消费检查（子串/词边界）对前缀同样成立 ⇒ **静默假绿**。
          // 解析不出即视为 unresolved 显式报错，绝不猜。
          const hit = sourceCode.match(
            new RegExp(`String\\s+${constName}\\s*=\\s*"([a-z0-9.]+)"\\s*;`)
          );
          if (!hit) {
            unresolved.add(constName);
            return null;
          }
          return hit[1].replace(/\./g, '_');
        })
        .filter(Boolean)
    )
  ];
  if (unresolved.size) {
    fail(
      `${source.label} 里的 Gauge 指标名引用了解析不出的常量：${[...unresolved].join(', ')} —— ` +
        `请把常量声明写成同文件内的 String NAME = "a.b.c" 形态，或在本脚本补解析规则（勿静默跳过）`
    );
  }
  if (gauges.length === 0) {
    fail(`${source.label} 未解析出任何 Gauge 指标名（该装置应至少暴露一个），门禁已失效`);
  }
  monitorGauges.push(...gauges);
}
// 逐任务静默秒数是给看板/排障用的，不配告警规则：每个任务的阈值不同（20 分钟~26 小时），
// 想写成 PromQL 就必须把阈值在 YAML 里复制一份 → 两处漂移。超期判据只在 Java 侧维护，
// 告警走聚合值 aicabinet_scheduled_task_stale_count。豁免必须显式列出，不允许静默通过。
const DASHBOARD_ONLY_GAUGES = new Set(['aicabinet_scheduled_task_silence_seconds']);
// 消费检查用**词边界**而非 `includes` 子串：子串会把「前缀被别处提及」也算作已消费
// （`aicabinet_xxl_job_wiring` 是 `aicabinet_xxl_job_wiring_ok` 的子串）。下划线是词字符，
// 所以 `\b…\b` 不会跨过 `_` 匹配 —— 正是这里需要的严格性。
const unalerted = monitorGauges.filter(
  (g) => !DASHBOARD_ONLY_GAUGES.has(g) && !new RegExp(`\\b${g}\\b`).test(alertRulesSource)
);
if (unalerted.length) {
  problems.push(
    `指标已暴露但 infra/prometheus/alert_rules.yml 无任何规则消费：${unalerted.join(', ')}` +
      ` —— 指标只是被采集，不会产生告警`
  );
}

// 3.8 托管任务的 cron 必须在两处一致：ScheduleZones.XXL_CRON_BY_TASK（Java）与
//     seed_aicabinet_jobs.sql 的 schedule_conf（真正生效的那份）。两处手工维护必然漂移，
//     而超期看护阈值是按调度周期推出来的 —— 频率漂移会把看护阈值一起带偏（漏报或误报）。
const cronAnchor = zonesSource.indexOf('XXL_CRON_BY_TASK = Map.ofEntries(');
if (cronAnchor < 0) {
  fail('ScheduleZones.java 中找不到 XXL_CRON_BY_TASK 锚点，门禁已失效，请同步本脚本');
}
const cronEnd = zonesSource.indexOf(');', cronAnchor);
if (cronEnd < 0) fail('ScheduleZones.java 的 XXL_CRON_BY_TASK 声明无法解析');
const declaredCrons = new Map(
  [
    ...zonesSource.slice(cronAnchor, cronEnd).matchAll(/Map\.entry\("([a-z0-9-]+)",\s*"([^"]+)"\)/g)
  ].map((m) => [m[1], m[2]])
);
if (declaredCrons.size === 0) fail('XXL_CRON_BY_TASK 未解析出任何条目，门禁已失效');

const noCron = managedKeys.filter((key) => !declaredCrons.has(key));
if (noCron.length) {
  problems.push(
    `托管任务缺少 XXL cron 约定（ScheduleZones.XXL_CRON_BY_TASK）：${noCron.join(', ')}`
  );
}

const orphanCron = [...declaredCrons.keys()].filter((key) => !managedKeys.includes(key)).sort();
if (orphanCron.length) {
  problems.push(`XXL_CRON_BY_TASK 存在非托管条目（僵尸约定）：${orphanCron.join(', ')}`);
}

// 每条种子元组的 (handler → schedule_conf)；handler 反查 taskKey 后与 Java 侧逐条比对。
// 元组跨三行，故用 [\s\S]*? 非贪婪跨行匹配。
const seedTupleRe =
  /\(\d+,\s*\d+,\s*'[^']*',[\s\S]*?'CRON',\s*'([^']+)',[\s\S]*?'([A-Za-z0-9_$]+)',\s*''/g;
const seedCronByHandler = new Map();
for (const m of seedSource.matchAll(seedTupleRe)) seedCronByHandler.set(m[2], m[1]);
if (seedCronByHandler.size === 0) {
  fail('未能从 seed_aicabinet_jobs.sql 解析出 (handler, cron) 元组，门禁已失效，请同步本脚本');
}

const cronMismatch = [];
for (const { handler, taskKey } of pairs) {
  const seedCron = seedCronByHandler.get(handler);
  const javaCron = declaredCrons.get(taskKey);
  if (seedCron && javaCron && seedCron !== javaCron) {
    cronMismatch.push(`${taskKey}：seed="${seedCron}" ≠ Java="${javaCron}"`);
  }
}
if (cronMismatch.length) {
  problems.push(
    `cron 两处不一致（ScheduleZones.XXL_CRON_BY_TASK ↔ seed_aicabinet_jobs.sql）：\n    - ` +
      cronMismatch.join('\n    - ')
  );
}

// 3.8.5 种子行的 **主键 id 必须唯一**、且每个 handler 只出现一次。
//   为什么单独验：整份种子是**一条**多行 INSERT + `ON DUPLICATE KEY UPDATE`，两行撞同一个 id 时
//   MySQL 不报错——第二行把第一行**就地覆盖**（handler/desc/cron 全换成后一行的值），于是前一个
//   job 在调度中心永不存在。实证（2026-10-26 G8-38）：id=133 同时给了「争议超时自动免单」
//   （disputeAutoWaiveJob）与「平台资金日检」（platformFundDailyJob），活库 xxl_job_info 只有
//   platformFundDailyJob，37 条种子实落 36 条 ⇒ dispute-auto-waive 在 XXL 档下**永不触发**
//   （`XXL_JOB_ENABLED=true` 时 Spring 侧让位），而运营台台账显示它 enabled=true、3.1~3.9 全绿。
const seedIdTupleRe =
  /\((\d+),\s*\d+,\s*'[^']*',[\s\S]*?'CRON',\s*'([^']+)',[\s\S]*?'([A-Za-z0-9_$]+)',\s*''/g;
const seedRows = [...seedSource.matchAll(seedIdTupleRe)].map((m) => ({
  id: m[1],
  handler: m[3]
}));
if (seedRows.length === 0) {
  fail('未能从 seed_aicabinet_jobs.sql 解析出 (id, handler) 元组，门禁已失效，请同步本脚本');
}
const idSeen = new Map();
for (const row of seedRows) idSeen.set(row.id, [...(idSeen.get(row.id) ?? []), row.handler]);
const dupIds = [...idSeen.entries()].filter(([, handlers]) => handlers.length > 1);
if (dupIds.length) {
  problems.push(
    `seed_aicabinet_jobs.sql 主键 id 撞号（多行 INSERT + ON DUPLICATE ⇒ 后者静默覆盖前者，排期根本进不了调度中心）：\n    - ` +
      dupIds.map(([id, handlers]) => `id=${id} → ${handlers.join(' / ')}`).join('\n    - ')
  );
}
const handlerSeen = new Map();
for (const row of seedRows) handlerSeen.set(row.handler, (handlerSeen.get(row.handler) ?? 0) + 1);
const dupHandlers = [...handlerSeen.entries()].filter(([, n]) => n > 1);
if (dupHandlers.length) {
  problems.push(
    `seed_aicabinet_jobs.sql 里同一 executor_handler 排了多行：${dupHandlers
      .map(([h, n]) => `${h}×${n}`)
      .join(', ')}`
  );
}
if (seedRows.length !== namedHandlers.size) {
  problems.push(
    `种子行数 ${seedRows.length} ≠ 代码具名 handler 数 ${namedHandlers.size}` +
      `（撞号或多排一行都会让调度中心与实际不一致）`
  );
}

// 3.9 托管任务必须已在 ScheduledTaskRegistry 注册 —— 否则调度中心派发到执行器后
//     registry.get(key) 为空，runKey 直接 handleFail「任务未注册」，任务照停（且只在
//     调度台报失败，业务侧毫无痕迹）。
const registrySource = readJava(
  join(
    root,
    'services',
    'trade-service',
    'src',
    'main',
    'java',
    'com',
    'aicabinet',
    'trade',
    'service',
    'ScheduledTaskRegistry.java'
  ),
  'ScheduledTaskRegistry.java'
);
const registryKeys = new Set(
  [...registrySource.matchAll(/register\(\s*"([^"]+)"/g)].map((m) => m[1])
);
if (registryKeys.size === 0) {
  fail('ScheduledTaskRegistry.java 未解析出任何 register 调用，门禁已失效，请同步本脚本');
}
const notRegistered = managedKeys.filter((key) => !registryKeys.has(key));
if (notRegistered.length) {
  problems.push(
    `托管任务未在 ScheduledTaskRegistry 注册（XXL 触发会 handleFail「任务未注册」）：${notRegistered.join(', ')}`
  );
}

// 3.10 XXL cron 必须能被调度中心**真正解析** —— 「两处一致」只保证不漂移，不保证能执行。
//      XXL 的 CronExpression 是 Quartz 语义：6 段（秒 分 时 日 月 周），且
//      **「日」(dom) 与「周」(dow) 必须且只能有一个写 `?`**。两个都写（如 7 段
//      `0 30 1 1 * * ?`）会在 storeExpressionVals 直接抛错 —— admin 日志出现
//      `refreshNextValidTime error for job: jobId=…`，该 job 永远算不出下次触发时间，
//      表现与「没接线」完全一样：让位给了调度中心，调度中心却永远不派发。
//      实测 jobId=119（ops-fee-bill-monthly）曾因此完全停摆，而当时 3.1~3.9 全部通过。
const cronShapeProblems = [];
for (const [key, cron] of declaredCrons) {
  const parts = cron.trim().split(/\s+/);
  if (parts.length !== 6) {
    cronShapeProblems.push(
      `${key}：「${cron}」是 ${parts.length} 段，XXL 只接受 6 段（秒 分 时 日 月 周）`
    );
    continue;
  }
  const dom = parts[3];
  const dow = parts[5];
  if ((dom === '?') + (dow === '?') !== 1) {
    cronShapeProblems.push(
      `${key}：「${cron}」的「日」=${dom}、「周」=${dow} —— 两者必须且只能有一个写 ?，` +
        `否则 XXL CronExpression 拒绝解析，该 job 永不触发`
    );
  }
}
if (cronShapeProblems.length) {
  problems.push(
    `XXL cron 静态可解析性校验未通过（能通过一致性校验但调度器解析不了）：\n    - ` +
      cronShapeProblems.join('\n    - ')
  );
}

// 3.11 执行器 appname 必须与调度中心「执行器管理」里登记的 app_name 一致。
//      调度中心按 `xxl_job_info.job_group` → `xxl_job_group.app_name` 定位执行器：
//      注册时只要 accessToken 对得上就会成功（admin **不会**校验这个 appname 是否已有登记组），
//      但派发时找不到执行器组 → 任务停跑，表现与「没接线」完全一样（让位已生效、调度台之外
//      毫无痕迹）。这正是「两处都写对了不构成保障」的场景 —— 配置交给外部组件消费时，
//      判据必须多一步「那个组件能不能吃」。
const seedGroupName = (() => {
  const match = seedSource.match(
    /INSERT\s+INTO\s+`xxl_job_group`[\s\S]*?VALUES\s*\(\s*\d+\s*,\s*'([^']+)'/
  );
  return match ? match[1] : null;
})();
if (!seedGroupName) {
  fail('未从 seed_aicabinet_jobs.sql 解析出 xxl_job_group.app_name，门禁已失效，请同步本脚本');
}

const composeFiles = readdirSync(INFRA_DIR).filter((f) => /^docker-compose.*\.ya?ml$/.test(f));
if (composeFiles.length === 0) fail('infra/ 下未找到任何 docker-compose 文件，门禁已失效');

const APPNAME_SOURCES = [
  ...composeFiles.map((f) => ({ label: `infra/${f}`, path: join(INFRA_DIR, f) })),
  {
    label: 'services/trade-service/src/main/resources/application.yml',
    path: join(root, 'services', 'trade-service', 'src', 'main', 'resources', 'application.yml')
  }
];
const appnameDefaults = [];
for (const source of APPNAME_SOURCES) {
  const sourceText = read(source.path, source.label);
  // 直接匹配 `${XXL_JOB_EXECUTOR_APPNAME:默认值}` 本身，覆盖两种声明形态：
  //   compose 的 `XXL_JOB_EXECUTOR_APPNAME: ${XXL_JOB_EXECUTOR_APPNAME:-trade-service}`
  //   与 application.yml 的 `appname: ${XXL_JOB_EXECUTOR_APPNAME:trade-service}`。
  // 后者的变量名只出现在 ${} 内部 —— 早期写成 `KEY[^\n]*?\$\{VAR:默认\}` 只认前一种形态，
  // application.yml 的默认值被整条漏掉（负向验证时暴露），故改为锚定 ${} 本身。
  for (const match of sourceText.matchAll(/\$\{XXL_JOB_EXECUTOR_APPNAME:(-?)([^}]*)\}/g)) {
    appnameDefaults.push({ label: source.label, value: match[2].trim() });
  }
}
if (appnameDefaults.length === 0) {
  fail('未找到任何 XXL_JOB_EXECUTOR_APPNAME 默认值，门禁已失效，请同步本脚本');
}
for (const { label, value } of appnameDefaults) {
  if (value !== seedGroupName) {
    problems.push(
      `${label}: XXL_JOB_EXECUTOR_APPNAME 默认值为 "${value}"，` +
        `而 seed_aicabinet_jobs.sql 的 xxl_job_group.app_name 是 "${seedGroupName}"` +
        `（注册能成功，但调度中心找不到该执行器组 → 派发失败 → 托管任务全停，与「没接线」表现一致）`
    );
  }
}

// 3.12 种子行的 `executor_timeout` 禁止为 0（R19-22，2026-11-12）。
//      XXL-JOB 把 0 解释为**永不超时**，而阻塞策略是 SERIAL_EXECUTION ⇒ 一个悬挂的任务
//      （死锁 / 等外部回调 / 线程被占死）会让该 job 永久卡死：之后每次触发都排在同一个执行器后面，
//      调度中心侧没有任何报错，现象只有「这个任务再也没跑过」，运营台台账还显示 enabled=true。
//      这类「配置看起来生效、实际永久停摆」的形态与 3.10（cron 解析不了）、3.11（执行器组找不到）
//      同源：都是**外部组件按自己的语义消费我们的配置**，我们没有跟着它的语义校验。
//
//      上限也验：timeout 远大于调度周期时，一次悬挂会吃掉后面几十次触发（SERIAL_EXECUTION
//      不排队补跑），故要求 timeout ≤ 6×周期（日及以上周期不设上限）。
const EXECUTOR_TIMEOUT_TUPLE_RE =
  /\((\d+),\s*\d+,\s*'([^']*)',[\s\S]*?'CRON',\s*'([^']+)',[\s\S]*?'([A-Za-z0-9_$]+)',\s*'',\s*'SERIAL_EXECUTION',\s*(\d+),/g;

/** cron（Quartz 6 段）→ 周期秒数；无法判定周期时返回 null（日/月/固定时刻任务）。 */
function cronIntervalSeconds(cron) {
  const parts = cron.trim().split(/\s+/);
  if (parts.length !== 6) return null;
  const [sec, min, hour] = parts;
  const stepOf = (field) => {
    const m = field.match(/^(?:\d+|\*)\/(\d+)$/);
    return m ? Number(m[1]) : null;
  };
  if (stepOf(sec) != null) return stepOf(sec);
  if (sec !== '0') return null;
  if (stepOf(min) != null) return stepOf(min) * 60;
  if (min !== '0' && !/^\d+$/.test(min)) return null;
  if (min === '0' && stepOf(hour) != null) return stepOf(hour) * 3600;
  return null;
}

const timeoutProblems = [];
let timeoutRows = 0;
for (const m of seedSource.matchAll(EXECUTOR_TIMEOUT_TUPLE_RE)) {
  const [, id, desc, cron, handler, rawTimeout] = m;
  timeoutRows++;
  const timeout = Number(rawTimeout);
  if (!Number.isFinite(timeout) || timeout <= 0) {
    timeoutProblems.push(
      `id=${id} ${handler}（${desc}）：executor_timeout=${rawTimeout} —— XXL 语义是「永不超时」，` +
        `配合 SERIAL_EXECUTION 会让悬挂任务永久占住该 job（后续触发全部丢弃，调度中心无报错）`
    );
    continue;
  }
  const interval = cronIntervalSeconds(cron);
  if (interval != null && timeout > interval * 6) {
    timeoutProblems.push(
      `id=${id} ${handler}（${desc}）：executor_timeout=${timeout}s 超过调度周期 ${interval}s 的 6 倍 —— ` +
        `一次悬挂会吃掉后续多轮触发（SERIAL_EXECUTION 不补跑）`
    );
  }
}
if (timeoutRows === 0) {
  fail('未能从 seed_aicabinet_jobs.sql 解析出 executor_timeout 元组，门禁已失效，请同步本脚本');
}
if (timeoutProblems.length) {
  problems.push(
    `XXL 任务超时配置不合格（0=永不超时，悬挂即永久停摆）：\n    - ` +
      timeoutProblems.join('\n    - ')
  );
}

// ── 4. 执行器地址 与 调度中心 context-path 必须一致 ──────────────────────────
const declaredPaths = new Set();
const addressDefaults = [];
let adminImageSeen = false;

for (const file of composeFiles) {
  const source = read(join(INFRA_DIR, file), 'utf8');
  if (/image:\s*\S*xxl-job-admin/.test(source)) adminImageSeen = true;
  for (const match of source.matchAll(/PARAMS:\s*"([^"]*)"/g)) {
    const ctx = match[1].match(/--server\.servlet\.context-path=(\S+)/);
    declaredPaths.add(normalizePath(ctx ? ctx[1] : '/'));
  }
  for (const match of source.matchAll(/XXL_JOB_ADMIN_ADDRESSES:\s*\$\{[^:}]+:-([^}]*)\}/g)) {
    addressDefaults.push({ file, default: match[1].trim() });
  }
}

if (!adminImageSeen) fail('infra/ 下未找到 xxl-job-admin 服务定义，门禁已失效');
// —— P2-94（2026-12-04）：seed 头注释给出的升级命令必须带 --default-character-set=utf8mb4 ——
// 容器内 LANG 常为 C/POSIX ⇒ mysql 客户端默认按 latin1 发送，而服务端列是 utf8mb4，
// 于是 UTF-8 字节被逐字节当 latin1 字符存下去 = double-encode mojibake。
// 活库实测：40 条业务 job 有 39 条 job_desc 首字节落在 C3 段（HEX=C3A6C593C2AA…），
// 「未付订单自动取消」8 个字变成 CHAR_LENGTH=24（正好 3 倍）。本文件本身是正确 UTF-8，
// 问题只在导入时的客户端连接字符集 —— 所以这条判据钉在「注释里的命令示例」上，
// 防止有人照着缺参数的示例重跑、把乱码再写一遍。
const seedImportCmds = seedSource
  .split('\n')
  .filter((l) => /^\s*--/.test(l) && /\bmysql\b/.test(l) && /<|source\b/.test(l));
if (seedImportCmds.length === 0) {
  fail('seed_aicabinet_jobs.sql 头注释里找不到 mysql 导入命令示例，本规则已失效，请同步本脚本');
}
for (const line of seedImportCmds) {
  if (!/--default-character-set=utf8mb4/.test(line)) {
    problems.push(
      `seed_aicabinet_jobs.sql 头注释的导入命令缺 --default-character-set=utf8mb4：` +
        `${line.trim()}（P2-94：照此重跑会把 job_desc 写成 double-encode 乱码）`
    );
  }
}

if (addressDefaults.length === 0) fail('未找到任何 XXL_JOB_ADMIN_ADDRESSES 默认值，门禁已失效');
if (declaredPaths.size === 0) fail('无法判定 xxl-job-admin 的 context-path，门禁已失效');

for (const { file, default: fallback } of addressDefaults) {
  const path = urlPath(fallback);
  if (path === null) {
    problems.push(`${file}: XXL_JOB_ADMIN_ADDRESSES 默认值不是合法 URL：${fallback}`);
    continue;
  }
  if (!declaredPaths.has(path)) {
    problems.push(
      `${file}: XXL_JOB_ADMIN_ADDRESSES 默认值路径为 ${path}，` +
        `而 xxl-job-admin 声明的 context-path 是 ${[...declaredPaths].join(' / ')}` +
        `（多/少前缀会让执行器注册 404 → 注册表为空 → 所有托管任务派发 Address Router Fail）`
    );
  }
}

// ── 4.1 A1（2026-12-17）：调度中心就绪探测 + trade 必须等它就绪 ───────────────
// 全栈冷启动时 trade 曾在 admin 监听前就完成启动（apps 栈 trade 对 admin 原本无依赖）。
// 约定：xxl-job-admin 带 healthcheck（根路径 2xx/3xx 即就绪）；xxljob overlay 里
// trade-service 对 xxl-job-admin 声明 condition: service_healthy（与 base 的
// postgres/minio-init/redpanda 依赖以映射形式合并）；full 栈同口径。
function composeServiceBlock(yaml, service) {
  const lines = yaml.split(/\r?\n/);
  const start = lines.findIndex((l) => new RegExp(`^ {2}${service}:\\s*$`).test(l));
  if (start < 0) return null;
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i++) {
    if (/^ {2}[A-Za-z0-9._-]+:\s*$/.test(lines[i]) || /^[A-Za-z]/.test(lines[i])) {
      end = i;
      break;
    }
  }
  return lines.slice(start, end).join('\n');
}
const DEPENDS_HEALTHY =
  /xxl-job-admin:\s*(?:\{\s*condition:\s*service_healthy\s*\}|[\s\S]*?\n\s+condition:\s*service_healthy)/;
for (const [file, label] of [
  ['docker-compose.xxljob.yml', '生产叠加层'],
  ['docker-compose.full.yml', '本地 full 栈']
]) {
  const yaml = read(join(INFRA_DIR, file), file);
  const admin = composeServiceBlock(yaml, 'xxl-job-admin');
  if (!admin) {
    fail(`${file} 中找不到 xxl-job-admin 服务定义（A1 判据锚点失效）`);
  }
  if (!/^ {4}healthcheck:\s*$/m.test(admin)) {
    problems.push(
      `${file}（${label}）：xxl-job-admin 缺 healthcheck —— trade 的 service_healthy 依赖无法成立，` +
        '全栈冷启动时 trade 可能在 admin 就绪前就错过注册窗口'
    );
  }
  const trade = composeServiceBlock(yaml, 'trade-service');
  if (!trade) {
    problems.push(
      `${file}（${label}）：缺 trade-service 段（A1：需声明 depends_on xxl-job-admin 的 service_healthy）`
    );
  } else if (!DEPENDS_HEALTHY.test(trade)) {
    problems.push(
      `${file}（${label}）：trade-service 未声明 depends_on xxl-job-admin condition: service_healthy` +
        '（A1：admin 未监听时不应启动 trade，避免白等一个 30s 注册周期）'
    );
  }
}

if (problems.length) {
  fail(
    'XXL-JOB 托管任务接线不一致 —— 受影响任务会「让位给调度中心但调度中心接不到」，永久静默停跑',
    problems.map((p) => `- ${p}`)
  );
}

console.log(
  `${TAG} OK（托管任务 ${managedKeys.length} 个，具名 handler ${namedHandlers.size} 个，` +
    `种子 ${seededHandlers.size} 条，cron 约定 ${declaredCrons.size} 条与种子逐条一致且均为 6 段 Quartz 可解析形态，` +
    `看护阈值 ${watchKeys.length} 条，` +
    `指标 ${monitorGauges.length} 个（告警消费 ${monitorGauges.length - DASHBOARD_ONLY_GAUGES.size} 个、` +
    `看板豁免 ${DASHBOARD_ONLY_GAUGES.size} 个），` +
    `执行器 appname "${seedGroupName}"（${appnameDefaults.length} 处声明均一致），` +
    `地址默认值 ${addressDefaults.length} 处，` +
    `admin context-path ${[...declaredPaths].join('/')}）`
);
