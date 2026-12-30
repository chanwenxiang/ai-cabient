#!/usr/bin/env node
/**
 * `check-replenishment-checkin-contract.mjs` 负向用例（S8③ 销账）：
 * isFulfillableStatus 退化成黑名单写法 ⇒ 红（R20 批A 规则 10 的缺陷本体）。
 *
 *   node scripts/check-replenishment-checkin-contract.test.mjs
 */
import { writeFileSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { createSandbox, expectGreen, expectRed, runGateWithEnv } from './lib/gate-sandbox.mjs';

const TAG = '[check-replenishment-checkin-contract.test]';
/** 门禁读取的全部文件名（从其常量段抄录；路径由沙箱按名自动寻径） */
const GATE_INPUTS = [
  'ReplenishmentService.java',
  'ReplenishmentTimeoutScheduler.java',
  'V562__system_config_defaults_backfill.sql',
  'DeviceValidationService.java',
  'DeviceLocationSupport.java',
  'MerchantInventoryPortalService.java',
  'MerchantDevicePortalService.java',
  'MerchantWorkbenchQueryService.java',
  'OpsWorkbenchQueryService.java',
  'OpsDeviceAdminService.java',
  'MerchantReplenishmentService.java',
  'SettlementConfirmDisputeService.java',
  'DisputeService.java',
  'MerchantPrepPreviewGroupDto.java',
  'ReplenishmentTaskDto.java',
  'ReplenishmentTaskMapper.java',
  'ApiMessages.java',
  'e2e-replenishment.ps1',
  'e2e-checkin-contract.ps1',
  'e2e-lib.ps1',
  'prep-generate.vue',
  'prep-list.vue',
  'self-replenish-submit.ts'
];
let checks = 0;
try {
  const sb = createSandbox();
  sb.copyByFilenames(GATE_INPUTS);
  await expectGreen('check-replenishment-checkin-contract.mjs', sb.root);
  checks++;

  // 注入：白名单退化成「只排 COMPLETED」的黑名单（P2-1 缺陷本体，CANCELLED 复活）
  const svcFile = findCopied(sb.root, 'ReplenishmentService.java');
  let src = readFileSync(svcFile, 'utf8');
  const anchor =
    'return STATUS_PENDING.equals(status) || STATUS_IN_PROGRESS.equals(status) || PLANNED.equals(status);';
  if (!src.includes(anchor)) throw new Error('锚点缺失：isFulfillableStatus 白名单体（快照过期）');
  src = src.replace(anchor, 'return !STATUS_COMPLETED.equals(status);');
  writeFileSync(svcFile, src);
  await expectRed('check-replenishment-checkin-contract.mjs', sb.root, '黑名单写法');
  checks++;

  // 2026-12-30 gate-root-env-ban 负向：旧 GATE_ROOT 指空树不得把违规洗绿
  const envR = await runGateWithEnv('check-replenishment-checkin-contract.mjs', sb.root, {
    GATE_ROOT: sb.root + '/__decoy_missing__'
  });
  if (envR.status !== 1 || !(envR.stderr || '').includes('黑名单写法')) {
    throw new Error(
      `旧 GATE_ROOT 不得改扫描根（应仍红并报黑名单写法）：exit=${envR.status} ${envR.stderr || ''}`
    );
  }
  checks++;

  // 2026-12-14 CB-104：prep-list 已迁移到「生成=DRAFT 备货单、锁定才建任务」；
  // 若页面又直接调 selfInitiateReplenishment（绕过锁定），必须红。
  const sb2 = createSandbox();
  sb2.copyByFilenames(GATE_INPUTS);
  const prepFile = findCopied(sb2.root, 'prep-list.vue');
  const prepSrc = readFileSync(prepFile, 'utf8');
  const prepAnchor = 'async function submit() {';
  if (!prepSrc.includes(prepAnchor)) throw new Error('锚点缺失：prep-list submit（快照过期）');
  writeFileSync(
    prepFile,
    prepSrc.replace(prepAnchor, `${prepAnchor}\n  void merchantApi.selfInitiateReplenishment({});`)
  );
  await expectRed(
    'check-replenishment-checkin-contract.mjs',
    sb2.root,
    'selfInitiateReplenishment'
  );
  checks++;
} finally {
  /* 沙箱留给系统清理 */
}

/** 在沙箱里按文件名定位已复制的文件路径 */
function findCopied(root, name) {
  const walk = (dir) => {
    for (const e of readdirSync(dir)) {
      const p = join(dir, e);
      let st;
      try {
        st = statSync(p);
      } catch {
        continue;
      }
      if (st.isDirectory()) {
        const found = walk(p);
        if (found) return found;
      } else if (e === name) {
        return p;
      }
    }
    return null;
  };
  const found = walk(root);
  if (!found) throw new Error(`沙箱里找不到 ${name}`);
  return found;
}

console.log(`${TAG} OK：${checks} 项断言全过`);
