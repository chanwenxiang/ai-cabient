import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 小程序竞态/串单回归钉（商户端）：在途锁定、代际守卫、fail-closed。 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const wallet = read('../components/WalletPage.vue');
const purchase = read('../pages/purchase/purchase.vue');
const prep = read('../pages/prep-generate/prep-generate.vue');
const disputes = read('../pages/disputes/disputes.vue');
const team = read('../pages/team/team.vue');
const deviceDetail = read('../pages/device-detail/device-detail.vue');
const pricing = read('../pages/pricing/pricing.vue');

describe('P1 商户钱包提现锁定', () => {
  it('入口同步守卫+置位，内层才走 await', () => {
    const entry = wallet.slice(wallet.indexOf('async function submitWithdraw()'));
    expect(entry.indexOf('if (submitting.value) return;')).toBeLessThan(
      entry.indexOf('await submitWithdrawInner()')
    );
    expect(wallet).toContain('async function submitWithdrawInner()');
  });
  it('在途/未知/在途单锁定金额与 picker，切换不清幂等键', () => {
    expect(wallet).toContain('withdrawInputsLocked');
    expect(wallet).toContain(':disabled="withdrawInputsLocked"');
    expect(wallet).toContain('if (withdrawInputsLocked.value) return;');
    expect(wallet).toContain('withdrawUnknownLocked');
    expect(wallet).toContain('上一笔提现结果尚未确认');
  });
  it('未知失败锁定意图，改意图拒绝生成新键', () => {
    expect(wallet).toContain('pendingMerchantId');
    expect(wallet).toContain('pendingPayoutAccountId');
    expect(wallet).toContain('确认前不能改金额或账户另提');
    expect(wallet).toContain('isUnknownRetry');
  });
});

describe('P2 采购收货批次修正快照', () => {
  it('服务端已落值/无未提交修正时快照重置，不假有变更', () => {
    expect(purchase).toContain('serverCaughtUp');
    expect(purchase).toContain('!prevEdited || serverCaughtUp');
  });
  it('收货成功推进已提交行快照', () => {
    expect(purchase).toContain('成功即把已提交行快照推进到提交值');
  });
});

describe('P2 备货组织范围 fail-closed', () => {
  it('设备表失败禁生成+明示，不再 fail-open', () => {
    expect(prep).toContain('orgScopeUnknown');
    expect(prep).toContain('已禁止生成备货单以免串组织');
    expect(prep).not.toContain('fail-open，不把整页静默清空');
  });
  it('loadPreview 代际守卫且刷新保留勾选', () => {
    expect(prep).toContain('previewSeq');
    expect(prep).toContain('prevChecked');
  });
});

describe('P2 商户争议串单', () => {
  it('认领/结案捕获 ticketId，回调比对后才合并/关抽屉', () => {
    expect(disputes).toContain('detail.value?.ticketId === ticketId');
    expect(disputes).toContain('detail.value?.ticketId === handledTicketId');
    expect(disputes).toContain('resolveFromDetailInner');
  });
  it('在途锁定关闭/切单，深链打开带代际守卫', () => {
    expect(disputes).toContain('function closeDetail()');
    expect(disputes).toContain('当前工单处理中');
    expect(disputes).toContain('handlePendingTicketId(seq)');
    expect(disputes).toContain('seq !== loadSeq');
  });
});

describe('P2 团队角色 fail-closed', () => {
  it('默认角色不含商户管理员，未加载禁用邀请/改角色', () => {
    expect(team).not.toContain("{ roleKey: 'merchant', roleName: '商户管理员' }");
    expect(team).toContain('rolesLoaded');
    expect(team).toContain(':disabled="!rolesLoaded"');
    expect(team).toContain('角色列表未加载成功');
  });
  it('保存中锁定弹层关闭/切换，回调按捕获 userId', () => {
    expect(team).toContain('function closeInvite()');
    expect(team).toContain('function closeManage()');
    expect(team).toContain('保存中，请等待完成后再关闭');
    expect(team).toContain('manageUser.value?.userId === userId');
  });
});

describe('P2 柜机详情动销复位', () => {
  it('velocityLoaded 每轮/失败复位，只由本代成功置 true', () => {
    expect(deviceDetail).toContain('velocityLoaded.value = vel.ok');
    expect(deviceDetail).not.toContain('velocityLoaded.value = true');
  });
});

describe('P2 定价草稿与历史', () => {
  it('切柜前 flush，失败阻止切换；非法草稿明示保留', () => {
    expect(pricing).toContain('已阻止切换柜机');
    expect(pricing).toContain('条价格草稿未保存');
    expect(pricing).toContain('Promise<boolean>');
  });
  it('刷新保留未保存草稿，历史带代际+柜机快照校验', () => {
    expect(pricing).toContain('未保存草稿');
    expect(pricing).toContain('historySeq');
    expect(pricing).toContain('deviceIdSnapshot');
    expect(pricing).toContain('function closeHistory()');
  });
});
