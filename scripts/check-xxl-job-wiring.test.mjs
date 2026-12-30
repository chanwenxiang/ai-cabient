#!/usr/bin/env node
/**
 * `check-xxl-job-wiring.mjs` 负向用例（S8③ 销账）：seed cron 日/周同时限定 ⇒ 红（规则 3.10）。
 *
 *   node scripts/check-xxl-job-wiring.test.mjs
 */
import { writeFileSync, readFileSync } from 'node:fs';
import { createSandbox, expectGreen, expectRed, runGateWithEnv } from './lib/gate-sandbox.mjs';

const TAG = '[check-xxl-job-wiring.test]';
const GATE_INPUTS = [
  'XxlJobManagedTasks.java',
  'ScheduledTaskXxlJobHandler.java',
  'ScheduledTaskRegistry.java',
  'ScheduledTaskStaleMonitor.java',
  'SchedulingPoolCapacitySelfCheck.java',
  'XxlJobWiringSelfCheck.java',
  'ScheduleZones.java'
];
let checks = 0;
try {
  const sb = createSandbox();
  sb.copyByFilenames(GATE_INPUTS);
  sb.copyTree('infra', ['.yml', '.yaml', '.sql']);
  sb.copy('services/trade-service/src/main/resources/application.yml');
  await expectGreen('check-xxl-job-wiring.mjs', sb.root);
  checks++;

  // 注入：cron「日」与「周」同时限定（Quartz 直接拒绝 ⇒ job 永不触发，规则 3.10）
  const seed = sb.root + '/infra/xxl-job/seed_aicabinet_jobs.sql';
  const seedOriginal = readFileSync(seed, 'utf8');
  let src = seedOriginal;
  if (!src.includes("'0 0/15 * * * ?'")) throw new Error('锚点缺失：0 0/15 * * * ?（快照过期）');
  src = src.replace("'0 0/15 * * * ?'", "'0 0/15 1 * 1 ?'");
  writeFileSync(seed, src);
  await expectRed('check-xxl-job-wiring.mjs', sb.root, '接线不一致');
  checks++;

  // 2026-12-30 gate-root-env-ban 负向：旧 GATE_ROOT 指空树不得把违规洗绿
  const envR = await runGateWithEnv('check-xxl-job-wiring.mjs', sb.root, {
    GATE_ROOT: sb.root + '/__decoy_missing__'
  });
  if (envR.status !== 1 || !(envR.stderr || '').includes('接线不一致')) {
    throw new Error(
      `旧 GATE_ROOT 不得改扫描根（应仍红并报接线不一致）：exit=${envR.status} ${envR.stderr || ''}`
    );
  }
  checks++;

  // 注入：头注释的 mysql 导入命令缺 --default-character-set=utf8mb4（P2-94）
  // 成因：容器内 LANG 常为 C/POSIX ⇒ 客户端按 latin1 发送、服务端列是 utf8mb4 ⇒
  // 每个 UTF-8 字节被当 latin1 字符存一遍 = double-encode 乱码（活库实测 39/40 条 job_desc 中招）。
  // 先恢复上一步注入的 cron，再单变量验证这条判据（否则两处缺陷混在一起、红因不可归）。
  let src2 = readFileSync(seed, 'utf8').replace("'0 0/15 1 * 1 ?'", "'0 0/15 * * * ?'");
  src2 = src2.replace(/--default-character-set=utf8mb4\s*/g, '');
  writeFileSync(seed, src2);
  await expectRed('check-xxl-job-wiring.mjs', sb.root, 'utf8mb4');
  checks++;

  // 恢复 seed 后再做 A1（2026-12-17）compose 判据的负向验证，保证每次只注入一个变量。
  writeFileSync(seed, seedOriginal);

  // 注入：xxljob overlay 里 admin 去掉 healthcheck ⇒ trade 的 service_healthy 依赖不成立
  const overlay = sb.root + '/infra/docker-compose.xxljob.yml';
  const overlayOriginal = readFileSync(overlay, 'utf8');
  const overlayBroken = overlayOriginal.replace(
    /(  xxl-job-admin:[\s\S]*?)    healthcheck:\r?\n[\s\S]*?(    ports:)/,
    '$1$2'
  );
  if (overlayBroken === overlayOriginal) {
    throw new Error('锚点缺失：docker-compose.xxljob.yml admin healthcheck（快照过期）');
  }
  writeFileSync(overlay, overlayBroken);
  await expectRed('check-xxl-job-wiring.mjs', sb.root, 'xxl-job-admin 缺 healthcheck');
  checks++;
  writeFileSync(overlay, overlayOriginal);

  // 注入：full 栈 trade 对 admin 退回 service_started ⇒ A1 判据必须红
  const full = sb.root + '/infra/docker-compose.full.yml';
  const fullOriginal = readFileSync(full, 'utf8');
  const fullBroken = fullOriginal.replace(
    'xxl-job-admin: { condition: service_healthy }',
    'xxl-job-admin: { condition: service_started }'
  );
  if (fullBroken === fullOriginal) {
    throw new Error('锚点缺失：docker-compose.full.yml trade depends_on xxl-job-admin');
  }
  writeFileSync(full, fullBroken);
  await expectRed('check-xxl-job-wiring.mjs', sb.root, '未声明 depends_on xxl-job-admin');
  checks++;
} finally {
  /* 沙箱留给系统清理 */
}
console.log(`${TAG} OK：${checks} 项断言全过`);
