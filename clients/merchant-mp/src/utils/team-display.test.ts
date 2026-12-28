import { describe, expect, it } from 'vitest';
import {
  isInternalRoleKey,
  isTeamInviteReconciledSuccess,
  maskTeamPhone,
  merchantRoleLabelFromPerms,
  teamMemberTitle,
  teamRoleLabel,
  teamStatusLabel
} from './team-display';

describe('team-display', () => {
  it('never surfaces English role keys', () => {
    expect(teamRoleLabel('merchant', 'merchant')).toBe('商户管理员');
    expect(teamRoleLabel('merchant_store_manager')).toBe('店长');
    expect(teamRoleLabel('merchant_finance')).toBe('财务');
    expect(teamRoleLabel('merchant_staff', 'merchant_staff')).toBe('店员');
    expect(teamRoleLabel('unknown_role_xyz')).toBe('成员');
    expect(isInternalRoleKey('merchant_store_manager')).toBe(true);
  });

  it('keeps Chinese role names from catalog', () => {
    expect(teamRoleLabel('merchant_staff', '店员')).toBe('店员');
  });

  it('maps status and titles in Chinese', () => {
    expect(teamStatusLabel('INACTIVE')).toBe('已停用');
    expect(teamStatusLabel('ACTIVE')).toBe('启用中');
    expect(teamMemberTitle('运营超管', '13900000001')).toBe('运营超管');
    // 无显示名时标题回退脱敏手机号，不铺明文
    expect(teamMemberTitle('', '13800138001')).toBe('138****8001');
  });

  it('手机号脱敏：11 位留首3尾4，其它长号留首尾，短号整段打码', () => {
    expect(maskTeamPhone('13800138001')).toBe('138****8001');
    expect(maskTeamPhone('138****8001')).toBe('138****8001');
    expect(maskTeamPhone('075512345678')).toBe('07****78');
    expect(maskTeamPhone('12345')).toBe('***');
    expect(maskTeamPhone('')).toBe('');
    expect(maskTeamPhone(null)).toBe('');
    expect(maskTeamPhone(undefined)).toBe('');
  });

  it('按权限面推导当前角色名，无权限信息不瞎标', () => {
    const has =
      (...perms: string[]) =>
      (p: string) =>
        perms.includes(p);
    expect(merchantRoleLabelFromPerms(has('merchant:users:list'), true)).toBe('商户管理员');
    expect(merchantRoleLabelFromPerms(has('merchant:wallet:view'), true)).toBe('财务');
    expect(merchantRoleLabelFromPerms(has('merchant:pricing:view'), true)).toBe('店长');
    expect(merchantRoleLabelFromPerms(has('merchant:replenishment:view'), true)).toBe('补货员');
    expect(merchantRoleLabelFromPerms(has(), false)).toBe('');
  });

  it('客服角色有中文名，不回落成员', () => {
    expect(teamRoleLabel('merchant_service')).toBe('客服');
  });

  it('邀请对账：明确驳回不误报，未知结果按脱敏号计数增加才算已建', () => {
    // 后端列表对他人只下发脱敏号；显示名空白时后端默认「商户成员」
    const created = {
      phoneNumber: '138****8001',
      displayName: '商户成员',
      roleKey: 'merchant_staff',
      status: 'ACTIVE'
    };
    const base = {
      phoneNumber: '13800138001',
      roleKey: 'merchant_staff',
      before: [] as (typeof created)[],
      after: [created]
    };
    // 409 已注册等明确驳回：成员已在列表也绝不算本次邀请成功（临时密码未设置）
    expect(isTeamInviteReconciledSuccess({ ...base, outcomeUnknown: false })).toBe(false);
    // 超时/5xx 结果未知且新成员出现：真建号，临时密码已生效
    expect(isTeamInviteReconciledSuccess({ ...base, outcomeUnknown: true })).toBe(true);
    // 邀请前已有同判据成员、邀请后没增加：存量成员不冒充本次建号
    expect(
      isTeamInviteReconciledSuccess({ ...base, outcomeUnknown: true, before: [created] })
    ).toBe(false);
    // 同脱敏号存量成员在场、本次真建号后计数 1→2：仍能识别
    expect(
      isTeamInviteReconciledSuccess({
        ...base,
        outcomeUnknown: true,
        before: [created],
        after: [created, created]
      })
    ).toBe(true);
    // 角色/显示名/状态任一不符：不是本次邀请建的号
    expect(
      isTeamInviteReconciledSuccess({
        ...base,
        outcomeUnknown: true,
        after: [{ ...created, roleKey: 'merchant_finance' }]
      })
    ).toBe(false);
    expect(
      isTeamInviteReconciledSuccess({
        ...base,
        outcomeUnknown: true,
        displayName: '小王',
        after: [created]
      })
    ).toBe(false);
    expect(
      isTeamInviteReconciledSuccess({
        ...base,
        outcomeUnknown: true,
        after: [{ ...created, status: 'INACTIVE' }]
      })
    ).toBe(false);
    // 本人明文号在列表里（self 不脱敏）也能归一比对
    expect(
      isTeamInviteReconciledSuccess({
        ...base,
        outcomeUnknown: true,
        after: [{ ...created, phoneNumber: '13800138001' }]
      })
    ).toBe(true);
  });
});
