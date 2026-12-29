import { describe, expect, it } from 'vitest';
import userList from './users/UserListView.vue?raw';
import userAnalysis from './growth/UserAnalysisView.vue?raw';
import supplierRecon from './warehouse/SupplierReconciliationView.vue?raw';
import claimLedger from './warehouse/WriteOffClaimLedgerView.vue?raw';
import footfall from './analytics/FootfallView.vue?raw';
import taskActions from '../composables/replenishment/useReplenishmentTaskActions.ts?raw';
import routePlanning from '../composables/replenishment/useReplenishmentRoutePlanning.ts?raw';

/**
 * 2026-12-27 后台剩余面静态回归钉：用户余额脱敏/幂等、召回 requestId、
 * 供应商对账旧单失效、索赔台账权限与假空、客流占比口径、补货重复下发守卫。
 */
describe('用户余额脱敏与调整幂等', () => {
  it('手机号展示与导出脱敏，关键词不进 URL', () => {
    expect(userList).toContain('maskPhoneDisplay(p)');
    // 2026-12-29：导出列定义抽到 utils/user-list-export.ts（列序由 user-list-export.test.ts 逐列钉），
    // 页面列头用全角括号「手机号（脱敏）」；此处钉页面展示口径 + 页面仍引用新常量（不再内联旧表头）。
    expect(userList).toContain('手机号（脱敏）');
    expect(userList).toContain('USER_LIST_EXPORT_HEADERS');
    expect(userList).toContain('禁止写入 URL');
    expect(userList).not.toContain('query.keyword = keyword.value.trim()');
  });
  it('余额/实名/等级缺失不假报，改载荷换幂等键且防重入', () => {
    expect(userList).toContain('当前余额未统计');
    expect(userList).toContain('adjustAttemptFingerprint');
    expect(userList).toContain('adjustSubmitting.value) return');
    expect(userList).toContain('verifyingUserIds');
  });
});

describe('沉睡召回幂等与确认', () => {
  it('发送 requestId、换券换键、二次确认、券表失败可重试', () => {
    expect(userAnalysis).toContain('requestId: recallRequestId.value');
    expect(userAnalysis).toContain('@change="newRecallRequestId"');
    expect(userAnalysis).toContain('沉睡召回二次确认');
    expect(userAnalysis).toContain('couponDefsFailed');
    expect(userAnalysis).toContain('recalling.value || couponDefsFailed.value');
  });
});

describe('供应商对账旧单失效', () => {
  it('换选择清旧结果，导出校验选择一致，未来月份拦截', () => {
    expect(supplierRecon).toContain('invalidateResult');
    expect(supplierRecon).toContain('当前选择已变更');
    expect(supplierRecon).toContain('对账月份不能是未来月份');
    expect(supplierRecon).toContain('generateSeq');
  });
});

describe('待索赔台账权限与假空', () => {
  it('无权限不自动加载，汇总/货损失败不显暂无，原因脱敏', () => {
    expect(claimLedger).toContain('autoLoad: false');
    expect(claimLedger).toContain('summaryLoaded');
    expect(claimLedger).toContain('lossQueryLabel');
    expect(claimLedger).toContain('maskFreeTextDisplay(row.reason)');
  });
});

describe('客流口径', () => {
  it('占比标注 TOP20 内，KPI 缺失显未统计', () => {
    expect(footfall).toContain('TOP20内营收占比');
    expect(footfall).toContain('totalOpens ??');
    expect(footfall).toContain('转化率可能超过100%');
  });
});

describe('补货重复下发守卫', () => {
  it('确认框阶段在途守卫，负责人手机号脱敏，创建防重入', () => {
    expect(taskActions).toContain('confirming.value');
    expect(taskActions).toContain('openRestockDoorInner');
    expect(routePlanning).toContain('maskPhoneDisplay(op.phoneNumber)');
    expect(routePlanning).toContain('if (planSaving.value) return');
    expect(routePlanning).toContain('出库单状态查询失败');
  });
});
