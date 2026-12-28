import { describe, expect, it } from 'vitest';
import roleSource from './RoleManageView.vue?raw';
import deptSource from './DepartmentManageView.vue?raw';
import operatorSource from './OperatorManageView.vue?raw';
import menuSource from './MenuManageView.vue?raw';

/**
 * 角色/部门加载门控（2026-12-27）：分配类弹窗此前只有 loading 布尔，
 * 加载中/失败时勾选为空（或模式回 ALL）且保存可点，一次保存即整表覆盖：
 * 角色权限 PUT []、部门成员 PUT []、商户范围清空、货柜范围放宽成全部。
 * 四态（loading / ready / failed / ready 且真空）必须分开，写操作 fail-closed。
 */
describe('rbac load gating', () => {
  it('role permission drawer blocks save until tree and grants are ready', () => {
    expect(roleSource).toContain("permLoadState = ref<'idle' | 'loading' | 'ready' | 'failed'>");
    expect(roleSource).toContain("permLoadState !== 'ready'");
    expect(roleSource).toContain("permLoadState.value = 'failed'");
    expect(roleSource).toContain('权限加载失败');
    expect(roleSource).toContain('重新加载');
    // 真空只在 ready 时展示，失败不得伪装成暂无权限树
    expect(roleSource).toContain('v-else-if="permLoadState === \'ready\'"');
    // 保存处理器本身也要守卫，不能只靠按钮 disabled
    expect(roleSource).toContain("if (permLoadState.value !== 'ready' || loadingPerms.value)");
    expect(roleSource).toContain("auth.hasPerm('ops:rbac:role:perm')");
    // 打开时现拉权限树且有竞态守卫，旧响应不得盖新角色
    expect(roleSource).toContain("permLoadSeq.begin('openPerms')");
    expect(roleSource).toContain("permLoadSeq.isCurrent(seq, 'openPerms')");
  });

  it('department members block save until members and operators are ready', () => {
    expect(deptSource).toContain("memberLoadState = ref<'idle' | 'loading' | 'ready' | 'failed'>");
    expect(deptSource).toContain(':disabled="memberLoadState !== \'ready\'"');
    expect(deptSource).toContain("memberLoadState.value = 'failed'");
    expect(deptSource).toContain('部门成员加载失败');
    expect(deptSource).toContain("if (memberLoadState.value !== 'ready')");
    expect(deptSource).toContain("memberLoadSeq.isCurrent(seq, 'openMembers')");
    // 可选账号加载失败必须上抛，不得吞成空列表
    expect(deptSource).not.toContain('operatorLoading');
    // 部门列表未就绪时上级选项不全：新增/保存/批量均 fail-closed
    expect(deptSource).toContain('crud.loading || crud.loadFailed');
    expect(deptSource).toContain("auth.hasPerm('ops:dept:edit')");
  });

  it('operator aux data distinguishes loading, failed and truly empty', () => {
    expect(operatorSource).toContain("rolesLoadState = ref<AuxLoadState>('loading')");
    expect(operatorSource).toContain("deptsLoadState = ref<AuxLoadState>('loading')");
    expect(operatorSource).toContain("rolesLoadState.value = 'failed'");
    expect(operatorSource).toContain("deptsLoadState.value = 'failed'");
    expect(operatorSource).toContain('角色列表加载失败');
    expect(operatorSource).toContain('部门列表加载失败');
    // 真空角色只在 ready 时展示
    expect(operatorSource).toContain("rolesLoadState === 'ready' && !activeRoles.length");
    expect(operatorSource).toContain('暂无可分配角色');
    // 新建等角色就绪、改部门等部门就绪；分配角色保存处理器守卫
    expect(operatorSource).toContain('formSaveBlocked');
    expect(operatorSource).toContain("if (rolesLoadState.value !== 'ready')");
    // CSV 导入依赖角色映射，未就绪不得静默建成无角色账号，未知角色不得静默丢弃
    expect(operatorSource).toContain('未知角色');
  });

  it('merchant and device scope block save on failure, not only while loading', () => {
    expect(operatorSource).toContain("merchantScopeState.value = 'failed'");
    expect(operatorSource).toContain("deviceScopeState.value = 'failed'");
    expect(operatorSource).toContain("merchantScopeState !== 'ready'");
    expect(operatorSource).toContain("deviceScopeState !== 'ready'");
    expect(operatorSource).toContain(
      "if (merchantScopeState.value !== 'ready' || merchantScopeLoading.value)"
    );
    expect(operatorSource).toContain(
      "if (deviceScopeState.value !== 'ready' || deviceScopeLoading.value)"
    );
    // 无设备列表权限不得以默认 ALL 保存放宽范围
    expect(operatorSource).toContain('当前账号无设备列表权限，无法配置柜机范围');
    // 商户目录失败不得静默伪装成暂无商户
    expect(operatorSource).toContain('商户目录加载失败');
    // 范围弹窗竞态守卫：旧账号响应不得盖新账号
    expect(operatorSource).toContain("loadSeq.isCurrent(seq, 'openMerchants')");
    expect(operatorSource).toContain("loadSeq.isCurrent(seq, 'openDevices')");
  });

  it('system manage subset A wiring guards', () => {
    expect(roleSource).toContain('rbacPermissionsIncludeInactive');
    expect(menuSource).toContain('ops:rbac:assign');
    expect(operatorSource).toContain('phoneSmsCode');
    expect(operatorSource).toContain("auth.hasPerm('ops:admin')");
    expect(deptSource).toContain('rbacOperatorsPage(p, 100)');
  });
});
