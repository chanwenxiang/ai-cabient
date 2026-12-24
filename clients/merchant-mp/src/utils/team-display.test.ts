import { describe, expect, it } from 'vitest';
import {
  isInternalRoleKey,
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
    expect(teamMemberTitle('', '13800138001')).toBe('13800138001');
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
}); 
