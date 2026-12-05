#!/usr/bin/env node
/**
 * `check-xxl-job-wiring.mjs` 负向用例（S8③ 销账）：seed cron 日/周同时限定 ⇒ 红（规则 3.10）。
 *
 *   node scripts/check-xxl-job-wiring.test.mjs
 */
import { writeFileSync, readFileSync } from 'node:fs';
import { createSandbox, expectGreen, expectRed } from './lib/gate-sandbox.mjs';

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
  let src = readFileSync(seed, 'utf8');
  if (!src.includes("'0 0/15 * * * ?'")) throw new Error('锚点缺失：0 0/15 * * * ?（快照过期）');
  src = src.replace("'0 0/15 * * * ?'", "'0 0/15 1 * 1 ?'");
  writeFileSync(seed, src);
  await expectRed('check-xxl-job-wiring.mjs', sb.root, '接线不一致');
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
} finally {
  /* 沙箱留给系统清理 */
}
console.log(`${TAG} OK：${checks} 项断言全过`);
