#!/usr/bin/env node
/**
 * check-ops-coverage 自测：全部用**合成输入**（不读真实树），保证 `node scripts/check-ops-coverage.test.mjs`
 * 能独立跑、全绿退出 0。覆盖：
 *   ① 全部覆盖 → 绿
 *   ② 有状态服务未进备份脚本 → 红且点名服务
 *   ③ 后端服务无抓取 job → 红且点名服务
 *   ④ 豁免生效 → 绿
 *   ⑤ 豁免条目漂移（compose 里已无该服务）→ 红
 *   ⑥ 豁免缺 why → 红
 *   ⑦ 豁免已无需生效（服务其实已覆盖）→ 红
 *   ⑧ 判据窄：无 volumes 的有状态名服务 / `es` 子串不误判 → 绿
 *   ⑨ 解析失败（内联服务声明、services 下无服务）→ parseCompose 报错（main 侧 fail-closed）
 *   ⑩ 记号匹配：`gateway` 不被 `jiangyi-gateway` 冒充覆盖 → 红
 */
import { isBackendService, isStatefulService, judge, parseCompose } from './check-ops-coverage.mjs';

let failed = 0;
const check = (name, ok, detail = '') => {
  if (ok) {
    console.log(`  ✓ ${name}`);
  } else {
    failed++;
    console.error(`  ✗ ${name}${detail ? ` —— ${detail}` : ''}`);
  }
};

const BASE_COMPOSE = `services:
  postgres:
    image: postgres:16-alpine
    volumes:
      - pgdata:/var/lib/postgresql/data
  redis:
    image: redis:7-alpine
    volumes: ["redisdata:/data"]
  minio-init:
    image: minio/mc
  trade-service:
    image: ai-cabinet/trade-service:local
    volumes:
      - trade-logs:/app/logs
  device-service:
    image: ai-cabinet/device-service:local
  jiangyi-gateway:
    image: ai-cabinet/jiangyi-gateway:local
`;

const BACKUP_TEXT = `
PG_CONTAINER="\${PG_CONTAINER:-ai-cabinet-postgres-1}"
REDIS_CONTAINER="\${REDIS_CONTAINER:-ai-cabinet-redis-1}"
`;

const PROM_TEXT = `scrape_configs:
  - job_name: trade-service
    dns_sd_configs:
      - names: ["trade-service"]
  - job_name: device-service
    static_configs:
      - targets:
          - device-service:8081
  - job_name: jiangyi-gateway
    static_configs:
      - targets:
          - jiangyi-gateway:8083
`;

const svcOf = (text, file = 'case.yml') => parseCompose(text, file).services;
const run = (
  services,
  { backupText = BACKUP_TEXT, prometheusText = PROM_TEXT, exemptions = {} } = {}
) => judge({ services, backupText, prometheusText, exemptions });

// ① 全部覆盖 → 绿
{
  const r = run(svcOf(BASE_COMPOSE));
  check(
    '① 全部覆盖 → 绿',
    r.ok === true && r.violations.length === 0,
    JSON.stringify(r.violations)
  );
  check(
    '① 统计：有状态 2（postgres/redis）、后端 3（trade/device/jiangyi）',
    r.stats.stateful === 2 && r.stats.backend === 3,
    JSON.stringify(r.stats)
  );
}

// ② 有状态服务未进备份脚本 → 红且点名服务
{
  const compose = `${BASE_COMPOSE}  minio:
    image: minio/minio
    volumes:
      - miniodata:/data
`;
  const r = run(svcOf(compose));
  const hit = r.violations.find((v) => v.kind === 'backup' && v.service === 'minio');
  check(
    '② 有状态服务未进备份 → 红且点名 minio',
    r.ok === false && !!hit && hit.message.includes('minio'),
    JSON.stringify(r.violations)
  );
  // container_name 命中也算覆盖
  const withContainer = `${BASE_COMPOSE}  minio:
    image: minio/minio
    container_name: aicab-minio-box
    volumes:
      - miniodata:/data
`;
  const r2 = run(svcOf(withContainer), {
    backupText: `${BACKUP_TEXT}\ndocker inspect aicab-minio-box\n`
  });
  check(
    '② 对照：container_name 出现在备份脚本 → 绿',
    r2.ok === true,
    JSON.stringify(r2.violations)
  );
}

// ③ 后端服务无抓取 job → 红且点名服务
{
  const compose = `${BASE_COMPOSE}  trade-lb:
    image: haproxy:2.9-alpine
    volumes:
      - ./gateway/trade-lb.cfg:/usr/local/etc/haproxy/haproxy.cfg:ro
`;
  const r = run(svcOf(compose));
  const hit = r.violations.find((v) => v.kind === 'scrape' && v.service === 'trade-lb');
  check(
    '③ 后端服务无抓取 → 红且点名 trade-lb',
    r.ok === false && !!hit && hit.message.includes('trade-lb'),
    JSON.stringify(r.violations)
  );
}

// ④ 豁免生效 → 绿
{
  const compose = `${BASE_COMPOSE}  trade-lb:
    image: haproxy:2.9-alpine
    volumes:
      - ./gateway/trade-lb.cfg:/usr/local/etc/haproxy/haproxy.cfg:ro
`;
  const r = run(svcOf(compose), {
    exemptions: { scrape: { 'trade-lb': { why: 'HAProxy，无 actuator 端点' } } }
  });
  check('④ 豁免生效 → 绿', r.ok === true && r.exempted.length === 1, JSON.stringify(r.violations));
}

// ⑤ 豁免条目漂移 → 红
{
  const r = run(svcOf(BASE_COMPOSE), {
    exemptions: { scrape: { 'ghost-service': { why: '历史上存在过' } } }
  });
  const hit = r.violations.find((v) => v.kind === 'exemption' && v.service === 'ghost-service');
  check(
    '⑤ 豁免条目漂移 → 红',
    r.ok === false && !!hit && hit.message.includes('漂移'),
    JSON.stringify(r.violations)
  );
}

// ⑥ 豁免缺 why → 红
{
  const compose = `${BASE_COMPOSE}  trade-lb:
    image: haproxy:2.9-alpine
`;
  const r = run(svcOf(compose), { exemptions: { scrape: { 'trade-lb': {} } } });
  const hit = r.violations.find((v) => v.kind === 'exemption' && v.service === 'trade-lb');
  check(
    '⑥ 豁免缺 why → 红',
    r.ok === false && !!hit && hit.message.includes('why'),
    JSON.stringify(r.violations)
  );
}

// ⑦ 豁免已无需生效 → 红（防陈旧豁免掩盖后续回归）
{
  const r = run(svcOf(BASE_COMPOSE), {
    exemptions: { scrape: { 'trade-service': { why: '曾经没有抓取' } } }
  });
  const hit = r.violations.find((v) => v.kind === 'exemption' && v.service === 'trade-service');
  check(
    '⑦ 豁免已无需生效 → 红',
    r.ok === false && !!hit && hit.message.includes('已无需生效'),
    JSON.stringify(r.violations)
  );
}

// ⑧ 判据窄：无 volumes 的有状态名服务 / `es` 子串不误判
{
  const compose = `services:
  minio-init:
    image: minio/mc
  images-helper:
    image: nginx:alpine
    volumes:
      - ./conf:/etc/nginx/conf.d:ro
  services-mock:
    image: python:3.12-slim
    volumes:
      - ./mock.py:/app/mock.py:ro
`;
  const services = svcOf(compose);
  const r = run(services, { backupText: '', prometheusText: '' });
  check(
    '⑧ 判据窄：无 volumes 的 minio-init / images / services 子串均不判有状态',
    r.stats.stateful === 0 && r.stats.backend === 0 && r.ok === true,
    JSON.stringify({ stats: r.stats, violations: r.violations })
  );
  check(
    '⑧ isStatefulService / isBackendService 逐条核对',
    services.every((s) => !isStatefulService(s) && !isBackendService(s)),
    JSON.stringify(services)
  );
}

// ⑨ 解析失败 → parseCompose 报错（main 侧 fail-closed 判红）
{
  const inline = parseCompose('services:\n  foo: {image: nginx}\n', 'inline.yml');
  check('⑨ 内联服务声明 → 解析报错', inline.errors.length > 0, JSON.stringify(inline));
  const empty = parseCompose('services:\nvolumes:\n  a:\n', 'empty.yml');
  check(
    '⑨ services 下无服务 → 解析报错',
    empty.errors.length > 0 && empty.services.length === 0,
    JSON.stringify(empty)
  );
  const plain = parseCompose('scrape_configs:\n  - job_name: x\n', 'not-compose.yml');
  check(
    '⑨ 非 compose（无 services:）→ 不算 compose 文件',
    plain.sawServicesKey === false && plain.errors.length === 0
  );
}

// ⑩ 记号匹配：`gateway` 不被 `jiangyi-gateway` 冒充覆盖
{
  const compose = `${BASE_COMPOSE}  gateway:
    image: nginx:alpine
    volumes:
      - ./gateway/nginx.conf:/etc/nginx/conf.d/default.conf:ro
`;
  const r = run(svcOf(compose));
  const hit = r.violations.find((v) => v.kind === 'scrape' && v.service === 'gateway');
  check(
    '⑩ gateway 不被 jiangyi-gateway 冒充覆盖 → 红',
    r.ok === false && !!hit,
    JSON.stringify(r.violations)
  );
}

if (failed) {
  console.error(`check-ops-coverage 自测：${failed} 项失败`);
  process.exit(1);
}
console.log('check-ops-coverage 自测：10 组用例（①~⑩）全部符合预期');
