#!/usr/bin/env node
/**
 * 门禁：运维覆盖（防 MA-636 / MA-637）
 *
 * MA-636：生产备份长期只覆盖 PostgreSQL —— xxl-job MySQL、MinIO、Redis、生产配置与密钥全都没有备份
 *         （已由 scripts/backup-auxiliary.sh 补齐）。
 * MA-637：Prometheus 抓取盲区 —— device-service 双副本用静态单目标（只解析到其中一个，副本挂掉
 *         up==0 永不出现）、jiangyi-gateway（柜机 WS 唯一入口）完全没有抓取
 *         （已在 infra/monitoring/prometheus.compose.yml 补齐）。
 *
 * 根因是同一件事：新增有状态 / 后端服务时，没人记得把它加进备份脚本与抓取配置。本门禁把它变成判据：
 *   ① 备份覆盖：每个「有状态服务」必须被某个 scripts/backup-*.sh 引用；
 *   ② 抓取覆盖：每个「后端服务」必须在 infra/monitoring/prometheus.compose.yml 里被独立点名。
 *
 * 判据（刻意窄，宁可漏报不误报）
 * ----------------------------
 * 有状态服务 = 服务声明里带 `volumes:`（具名卷或 bind 挂载）**且** 服务名/镜像名命中
 *   postgres|mysql|mariadb|redis|minio|elasticsearch|es|mongodb|emqx|kafka|xxl（按记号边界匹配，
 *   所以 `es` 不会命中 images / services，`postgres` 也不会被子串重复命中）。
 *   备份覆盖 = scripts/backup-*.sh 全文里出现 服务名 / container_name / 镜像仓库名 任一。
 *   ⚠️ 这里用**子串**匹配：脚本里写的是带 project 前缀的容器名（ai-cabinet-postgres-1），
 *   按记号边界会必然漏命中。
 * 后端服务 = 服务名含 service / gateway / trade / device / jiangyi 记号，或镜像名含 java-service。
 *   抓取覆盖 = prometheus.compose.yml 里该服务名以**独立记号**出现（job_name / names: / targets: 均可）。
 *   ⚠️ 这里用**记号**匹配：`gateway` 不会被 `jiangyi-gateway` 冒充覆盖。
 * 只要求「被引用」，不校验备份语义是否正确（那是备份脚本自己的自测职责）。
 *
 * 豁免 scripts/ops-coverage-exemptions.json：{ "backup": {服务名: {why}}, "scrape": {服务名: {why}} }
 *   · why 必填 —— 豁免是有意的决定，必须写清理由；
 *   · 登记的服务名必须仍存在于 compose（条目漂移即判红）；
 *   · 登记了但该服务当前已不缺口的条目同样判红（防陈旧豁免掩盖后续回归）。
 *
 * fail-closed：infra/ 读不到、找不到任何含 services: 的 compose、任一文件解析失败、
 *   scripts/backup-*.sh 一个都没有、prometheus.compose.yml 读不到、豁免表缺失或解析失败 —— 一律判红。
 *
 * 用法：
 *   node scripts/check-ops-coverage.mjs          # 扫真实树
 *   node scripts/check-ops-coverage.mjs --list   # 打印有状态 / 后端服务清单
 *   node scripts/check-ops-coverage.test.mjs     # 纯合成输入自测（不依赖真实树）
 */
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-ops-coverage]';
const PROMETHEUS_FILE = 'infra/monitoring/prometheus.compose.yml';
const EXEMPTION_FILE = 'scripts/ops-coverage-exemptions.json';

/** 有状态特征（记号边界）。 */
const STATEFUL_FEATURE =
  /(?<![A-Za-z0-9_])(?:postgres|mysql|mariadb|redis|minio|elasticsearch|es|mongodb|emqx|kafka|xxl)(?![A-Za-z0-9_])/i;
/** 后端服务特征（记号边界）。 */
const BACKEND_FEATURE =
  /(?<![A-Za-z0-9_])(?:service|gateway|trade|device|jiangyi)(?![A-Za-z0-9_])/i;
const JAVA_SERVICE_IMAGE = /java-service/i;

const escapeRe = (s) => String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** 服务名在 prometheus 配置里是否以独立记号出现（`gateway` 不被 `jiangyi-gateway` 冒充）。 */
export function nameTokenRe(name) {
  return new RegExp(`(?<![A-Za-z0-9_.-])${escapeRe(name)}(?![A-Za-z0-9_.-])`);
}

function scalarValue(rest) {
  const t = String(rest ?? '').trim();
  if (!t) return '';
  if (t[0] === '"' || t[0] === "'") {
    const end = t.indexOf(t[0], 1);
    return end > 0 ? t.slice(1, end) : t.slice(1);
  }
  return t.replace(/\s+#.*$/, '').trim();
}

/** 镜像引用 → 仓库名（去掉 digest 与 tag），供备份脚本命中用。 */
export function imageRepo(image) {
  if (!image) return '';
  const ref = String(image).split('@')[0];
  const slash = ref.lastIndexOf('/');
  const colon = ref.lastIndexOf(':');
  return (colon > slash ? ref.slice(0, colon) : ref).trim();
}

/**
 * 缩进法解析 compose（不引 YAML 依赖，同 check-compose-stop-grace 的做法）：
 * 顶层 `services:` 之后，2 空格缩进是服务名、4 空格缩进是服务属性。
 * 遇到顶层键即结束 services 段。解析不出结构一律记 errors（fail-closed）。
 */
export function parseCompose(src, file = '') {
  const lines = String(src ?? '').split(/\r?\n/);
  const services = [];
  const errors = [];
  let inServices = false;
  let sawServicesKey = false;
  let current = null;

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (/^services:\s*(?:#.*)?$/.test(line)) {
      inServices = true;
      sawServicesKey = true;
      current = null;
      continue;
    }
    if (!inServices) continue;
    if (/^---\s*$/.test(line)) {
      errors.push(`${file}:${i + 1} services 段内出现多文档分隔符 ---，本解析器不支持`);
      break;
    }
    if (/^[A-Za-z_]/.test(line)) {
      inServices = false;
      current = null;
      continue;
    }
    if (!line.trim() || /^\s*#/.test(line)) continue;

    const svc = /^ {2}([A-Za-z0-9_.-]+):\s*(?:#.*)?$/.exec(line);
    if (svc) {
      current = {
        name: svc[1],
        file,
        line: i + 1,
        image: null,
        containerName: null,
        hasVolumes: false
      };
      services.push(current);
      continue;
    }
    const inline = /^ {2}([A-Za-z0-9_.-]+):\s*\S/.exec(line);
    if (inline) {
      errors.push(`${file}:${i + 1} 服务声明写成内联形态（${line.trim()}），本解析器不支持`);
      continue;
    }
    if (!current) continue;
    const prop = /^ {4}([A-Za-z0-9_.-]+):(?:\s+(.*))?$/.exec(line);
    if (!prop) continue;
    const value = scalarValue(prop[2]);
    if (prop[1] === 'image') current.image = value || null;
    else if (prop[1] === 'container_name') current.containerName = value || null;
    else if (prop[1] === 'volumes') current.hasVolumes = true;
  }

  if (sawServicesKey && services.length === 0) {
    errors.push(`${file} 声明了 services: 却一个服务都没解析出来（缩进或结构变了）`);
  }
  return { sawServicesKey, services, errors };
}

export function isStatefulService(svc) {
  if (!svc || !svc.hasVolumes) return false;
  return STATEFUL_FEATURE.test([svc.name, svc.image].filter(Boolean).join(' '));
}

export function isBackendService(svc) {
  if (!svc) return false;
  if (svc.image && JAVA_SERVICE_IMAGE.test(svc.image)) return true;
  return BACKEND_FEATURE.test(svc.name || '');
}

/**
 * 纯判据。输入：解析后的服务清单 + 备份脚本全文 + prometheus 配置全文 + 豁免表。
 * 返回 { ok, violations, exempted, stats }。
 */
export function judge({
  services = [],
  backupText = '',
  prometheusText = '',
  exemptions = {}
} = {}) {
  const stateful = new Map();
  const backend = new Map();
  const allNames = new Set();
  for (const svc of services) {
    if (!svc || typeof svc.name !== 'string' || !svc.name) continue;
    allNames.add(svc.name);
    if (isStatefulService(svc)) {
      if (!stateful.has(svc.name)) stateful.set(svc.name, []);
      stateful.get(svc.name).push(svc);
    }
    if (isBackendService(svc)) {
      if (!backend.has(svc.name)) backend.set(svc.name, []);
      backend.get(svc.name).push(svc);
    }
  }

  const backupLower = String(backupText ?? '').toLowerCase();
  const promSrc = String(prometheusText ?? '');
  const gaps = { backup: [], scrape: [] };

  for (const [name, decls] of stateful) {
    const candidates = new Set();
    for (const d of decls) {
      if (d.name) candidates.add(d.name);
      if (d.containerName) candidates.add(d.containerName);
      const repo = imageRepo(d.image);
      if (repo) candidates.add(repo);
    }
    const hit = [...candidates].find((c) => c && backupLower.includes(String(c).toLowerCase()));
    if (!hit) {
      gaps.backup.push({
        name,
        files: decls.map((d) => d.file).filter(Boolean),
        candidates: [...candidates]
      });
    }
  }
  for (const [name, decls] of backend) {
    if (!nameTokenRe(name).test(promSrc)) {
      gaps.scrape.push({ name, files: decls.map((d) => d.file).filter(Boolean) });
    }
  }

  const exempted = [];
  const violations = [];
  for (const kind of ['backup', 'scrape']) {
    const table = exemptions && typeof exemptions === 'object' ? exemptions[kind] : undefined;
    if (table === undefined || table === null) continue;
    if (typeof table !== 'object' || Array.isArray(table)) {
      violations.push({
        kind: 'exemption',
        service: null,
        message: `豁免表 "${kind}" 必须是「服务名 → { why }」对象`
      });
      continue;
    }
    const gapNames = new Set(gaps[kind].map((g) => g.name));
    for (const [name, entry] of Object.entries(table)) {
      const why = entry && typeof entry.why === 'string' ? entry.why.trim() : '';
      if (!why) {
        violations.push({
          kind: 'exemption',
          service: name,
          message: `豁免 ${kind}.${name} 缺 why（豁免是有意的决定，必须写清理由）`
        });
        continue;
      }
      if (!allNames.has(name)) {
        violations.push({
          kind: 'exemption',
          service: name,
          message: `豁免 ${kind}.${name} 条目漂移：compose 里已没有该服务`
        });
        continue;
      }
      if (!gapNames.has(name)) {
        violations.push({
          kind: 'exemption',
          service: name,
          message: `豁免 ${kind}.${name} 已无需生效：该服务当前没有 ${kind} 缺口，请删除登记`
        });
        continue;
      }
      exempted.push({ kind, service: name, why });
    }
  }

  for (const kind of ['backup', 'scrape']) {
    const exemptNames = new Set(exempted.filter((e) => e.kind === kind).map((e) => e.service));
    for (const gap of gaps[kind]) {
      if (exemptNames.has(gap.name)) continue;
      violations.push({
        kind,
        service: gap.name,
        files: gap.files,
        candidates: gap.candidates,
        message:
          kind === 'backup'
            ? `有状态服务 ${gap.name}（声明于 ${gap.files.join(' / ') || '未知文件'}）没有任何 scripts/backup-*.sh 引用它（试过：${(gap.candidates || []).join('、')}）`
            : `后端服务 ${gap.name}（声明于 ${gap.files.join(' / ') || '未知文件'}）在 ${PROMETHEUS_FILE} 里没有以独立记号出现（job_name / names: / targets: 均未命中）`
      });
    }
  }

  return {
    ok: violations.length === 0,
    violations,
    exempted,
    stats: {
      stateful: stateful.size,
      backend: backend.size,
      gapBackup: gaps.backup.length,
      gapScrape: gaps.scrape.length
    }
  };
}

const isCli =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));

/** infra/ 递归（跳过隐藏目录与 node_modules）+ 仓库根的 docker-compose*.yml。 */
function listCandidateFiles() {
  const out = [];
  const infra = join(ROOT, 'infra');
  let top;
  try {
    top = readdirSync(infra, { withFileTypes: true });
  } catch (e) {
    throw new Error(`读不到 infra/ 目录：${e.message}`);
  }
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      if (entry.name.startsWith('.') || entry.name === 'node_modules') continue;
      const abs = join(dir, entry.name);
      if (entry.isDirectory()) walk(abs);
      else if (/\.ya?ml$/i.test(entry.name)) out.push(relative(ROOT, abs).split('\\').join('/'));
    }
  };
  walk(infra);
  for (const entry of top) {
    if (entry.isFile() && /^docker-compose.*\.ya?ml$/i.test(entry.name)) {
      out.push(relative(ROOT, join(infra, entry.name)).split('\\').join('/'));
    }
  }
  for (const entry of readdirSync(ROOT, { withFileTypes: true })) {
    if (entry.isFile() && /^docker-compose.*\.ya?ml$/i.test(entry.name)) out.push(entry.name);
  }
  return [...new Set(out)].sort();
}

function readText(rel, what) {
  try {
    return readFileSync(join(ROOT, rel), 'utf8');
  } catch (e) {
    throw new Error(`读不到${what} ${rel}：${e.message}`);
  }
}

function main() {
  const list = process.argv.includes('--list');
  const fail = (msg) => {
    console.error(`${TAG} FAIL: ${msg}`);
    process.exit(1);
  };

  let candidates;
  try {
    candidates = listCandidateFiles();
  } catch (e) {
    fail(e.message);
  }

  const services = [];
  const parseErrors = [];
  const composeFiles = [];
  for (const rel of candidates) {
    let src;
    try {
      src = readText(rel, ' compose 文件');
    } catch (e) {
      fail(e.message);
    }
    const parsed = parseCompose(src, rel);
    if (!parsed.sawServicesKey) continue; // 不是 compose（prometheus / alertmanager 配置等）
    composeFiles.push(rel);
    parseErrors.push(...parsed.errors);
    services.push(...parsed.services);
  }
  if (composeFiles.length === 0)
    fail('infra/ 下没找到任何含顶层 services: 的 compose 文件（fail-closed）');
  if (parseErrors.length) fail(`compose 解析失败：\n  - ${parseErrors.join('\n  - ')}`);

  let backupScripts;
  try {
    backupScripts = readdirSync(join(ROOT, 'scripts'))
      .filter((f) => /^backup-.*\.sh$/.test(f))
      .sort();
  } catch (e) {
    fail(`读不到 scripts/ 目录：${e.message}`);
  }
  if (backupScripts.length === 0)
    fail('scripts/ 下没有任何 backup-*.sh —— 无法判断备份覆盖（fail-closed）');
  let backupText;
  try {
    backupText = backupScripts
      .map((f) => `### ${f}\n${readText(`scripts/${f}`, '备份脚本')}`)
      .join('\n');
  } catch (e) {
    fail(e.message);
  }

  let prometheusText;
  try {
    prometheusText = readText(PROMETHEUS_FILE, '抓取配置');
  } catch (e) {
    fail(e.message);
  }

  let exemptions;
  try {
    exemptions = JSON.parse(readText(EXEMPTION_FILE, '豁免表'));
  } catch (e) {
    fail(`豁免表 ${EXEMPTION_FILE} 缺失或解析失败：${e.message}（fail-closed）`);
  }

  const result = judge({ services, backupText, prometheusText, exemptions });

  if (list) {
    const byName = new Map();
    for (const svc of services) {
      if (!svc || !svc.name) continue;
      if (!byName.has(svc.name)) byName.set(svc.name, new Set());
      if (svc.file) byName.get(svc.name).add(svc.file);
    }
    const dump = (title, pred) => {
      const names = [...byName.keys()].filter((n) => services.some((s) => s.name === n && pred(s)));
      console.log(`${title}（${names.length}）`);
      for (const n of names) console.log(`  - ${n}  ← ${[...byName.get(n)].join(' / ')}`);
    };
    dump('有状态服务（需进备份脚本）', isStatefulService);
    dump('后端服务（需进 Prometheus 抓取）', isBackendService);
    console.log(`compose 文件（${composeFiles.length}）：${composeFiles.join(' / ')}`);
    return;
  }

  if (!result.ok) {
    console.error(`${TAG} FAIL：运维覆盖有 ${result.violations.length} 处缺口 / 豁免问题：`);
    for (const v of result.violations) console.error(`  - [${v.kind}] ${v.message}`);
    console.error(
      '  修法：把该服务加进 scripts/backup-*.sh（或 infra/monitoring/prometheus.compose.yml 的 job_name/names/targets）；' +
        `确属有意不覆盖则在 ${EXEMPTION_FILE} 登记并写清 why（条目漂移或已无需生效也要删登记）。`
    );
    process.exit(1);
  }

  console.log(
    `${TAG} OK：扫描 ${composeFiles.length} 个 compose 文件、${result.stats.stateful} 个有状态服务（全部被备份脚本引用）、` +
      `${result.stats.backend} 个后端服务（全部有抓取目标）` +
      (result.exempted.length
        ? `；按登记豁免 ${result.exempted.length} 条：${result.exempted.map((e) => `${e.kind}:${e.service}`).join('、')}`
        : '')
  );
}

if (isCli) main();
