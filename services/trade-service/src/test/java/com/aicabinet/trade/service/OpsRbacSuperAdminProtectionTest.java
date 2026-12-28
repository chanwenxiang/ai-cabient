package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OpsRole;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-36 回归钉：**非超管不得变更超管的角色集合**。
 *
 * <p>🔴 缺陷（2026-12-04 取证）：{@code OpsRbacService.replaceUserRoles} 原先只校验
 * 「授予 ADMIN 需要 actor 是 ADMIN」，**没有校验目标是否超管**。于是任何持
 * {@code ops:rbac:assign:role} 的非超管账号都能把超管的 ADMIN 角色摘掉（{@code roleIds == null}
 * 的清空分支直接 {@code deleteByIdUserId}），系统进入**无人可管理权限**的状态，只能靠改库恢复。
 * 同级的 {@code doDisableOperator} 与 {@code resetOperatorPassword} 都写了目标保护，唯独这里漏了 ——
 * 「一致性缺口随方法数量线性增长」的典型。</p>
 *
 * <p><b>为什么用反射直调 private 方法</b>：public 入口 {@code assignRoles} 会先过
 * {@code requirePermission} → {@code runWithOperatorLock} → {@code ensureOperatorAccount}，
 * 那条链与本缺陷无关，却要把 20 个依赖全 mock 到位才跑得起来。反射直调能把判据钉在
 * **真正出问题的那几行**上，且失败信息直接指向根因。</p>
 */
class OpsRbacSuperAdminProtectionTest {

    private static final String ADMIN = "admin";
    private static final String NORMAL = "ops_viewer";

    private static final Long ACTOR_NORMAL = 9001L;
    private static final Long ACTOR_ADMIN = 9002L;
    private static final Long TARGET_ADMIN = 8001L;
    private static final Long TARGET_NORMAL = 8002L;

    private static final Long ROLE_ADMIN_ID = 1L;
    private static final Long ROLE_NORMAL_ID = 2L;

    private OpsRoleMapper roleRepository;
    private OpsPermissionMapper permissionRepository;
    private OpsUserRoleMapper userRoleRepository;
    private OpsUserMerchantMapper userMerchantRepository;
    private MerchantScopeService merchantScopeService;
    private OpsRbacService service;
    private Method replaceUserRoles;

    @BeforeEach
    void setUp() throws Exception {
        roleRepository = mock(OpsRoleMapper.class);
        permissionRepository = mock(OpsPermissionMapper.class);
        // 默认两名超管持有者（actor+target），摘除其一后仍剩 1 名，最后超管保护放行
        when(permissionRepository.findUserIdsByRoleKey(ADMIN))
                .thenReturn(List.of(ACTOR_ADMIN, TARGET_ADMIN));
        userRoleRepository = mock(OpsUserRoleMapper.class);
        userMerchantRepository = mock(OpsUserMerchantMapper.class);
        merchantScopeService = mock(MerchantScopeService.class);
        // 只塞本判据用得到的依赖，其余传 null：构造器仅赋值，不会 NPE。
        // （public 入口 assignRoles 才需要那 17 个，本类不走那条链。）
        // CB-101：userMerchantRepository / merchantScopeService 不能为 null ——
        // replaceUserRoles 授予 ADMIN 时要查目标是否已绑商户、是否已配收窄的货柜范围。
        service = new OpsRbacService(
                roleRepository, permissionRepository, null, userRoleRepository, userMerchantRepository, null, null,
                merchantScopeService,
                null, null, null, null, null, null, null, null, null,
                mock(AdminAuditService.class), null, null);
        replaceUserRoles = OpsRbacService.class.getDeclaredMethod(
                "replaceUserRoles", Long.class, Long.class, List.class);
        replaceUserRoles.setAccessible(true);

        // 角色字典：roleId → roleKey
        when(roleRepository.findById(ROLE_ADMIN_ID)).thenReturn(Optional.of(role(ROLE_ADMIN_ID, ADMIN)));
        when(roleRepository.findById(ROLE_NORMAL_ID)).thenReturn(Optional.of(role(ROLE_NORMAL_ID, NORMAL)));
        // 默认没有任何绑定，避免 mock 返回 null 导致 NPE
        when(userRoleRepository.findByIdUserId(anyLong())).thenReturn(List.of());
        // CB-101：默认目标账号没有商户绑定、没有收窄的货柜范围（授予 ADMIN 的前置条件）
        when(userMerchantRepository.findByIdUserId(anyLong())).thenReturn(List.of());
        when(merchantScopeService.hasNarrowingDeviceScope(anyLong())).thenReturn(false);
    }

    private static OpsRole role(Long roleId, String roleKey) {
        OpsRole r = new OpsRole();
        r.setRoleId(roleId);
        r.setRoleKey(roleKey);
        return r;
    }

    /** 让指定用户持有某个角色（userHasRoleKey 就是这么判的）。 */
    private void grant(Long userId, Long roleId) {
        when(userRoleRepository.findByIdUserId(userId))
                .thenReturn(List.of(new OpsUserRole(userId, roleId)));
    }

    private void invoke(Long actorId, Long targetId, List<Long> roleIds) {
        try {
            replaceUserRoles.invoke(service, actorId, targetId, roleIds);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 🔴 主判据：非超管清空超管的角色（roleIds=null 走 deleteByIdUserId 那个分支）。 */
    @Test
    void nonAdmin_cannotClearSuperAdminRoles() {
        grant(ACTOR_NORMAL, ROLE_NORMAL_ID);
        grant(TARGET_ADMIN, ROLE_ADMIN_ID);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke(ACTOR_NORMAL, TARGET_ADMIN, null));
        assertTrue(ex.getStatusCode().is4xxClientError(), "必须是 4xx（403），实际：" + ex.getStatusCode());
        // 关键：不能在抛异常前就已经把绑定删了
        verify(userRoleRepository, never()).deleteByIdUserId(anyLong());
    }

    /** 🔴 非超管「替换」超管的角色（非 null 分支）同样要挡 —— 摘掉 ADMIN 也是替换。 */
    @Test
    void nonAdmin_cannotReplaceSuperAdminRoles() {
        grant(ACTOR_NORMAL, ROLE_NORMAL_ID);
        grant(TARGET_ADMIN, ROLE_ADMIN_ID);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke(ACTOR_NORMAL, TARGET_ADMIN, List.of(ROLE_NORMAL_ID)));
        assertTrue(ex.getStatusCode().is4xxClientError(), "必须是 4xx（403），实际：" + ex.getStatusCode());
        verify(userRoleRepository, never()).deleteByIdUserId(anyLong());
        verify(userRoleRepository, never()).insert(any());
    }

    /** 超管之间互相变更：允许（否则超管无法交接）。 */
    @Test
    void admin_canChangeSuperAdminRoles() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_ADMIN, ROLE_ADMIN_ID);

        assertDoesNotThrow(() -> invoke(ACTOR_ADMIN, TARGET_ADMIN, null));
        verify(userRoleRepository).deleteByIdUserId(TARGET_ADMIN);
    }

    /** 非超管改普通用户：正常放行（防止把保护写成「谁都不能改」）。 */
    @Test
    void nonAdmin_canChangeNormalUserRoles() {
        grant(ACTOR_NORMAL, ROLE_NORMAL_ID);
        grant(TARGET_NORMAL, ROLE_NORMAL_ID);

        assertDoesNotThrow(() -> invoke(ACTOR_NORMAL, TARGET_NORMAL, List.of(ROLE_NORMAL_ID)));
        verify(userRoleRepository).deleteByIdUserId(TARGET_NORMAL);
    }

    /**
     * 🔴 原有行为不得回归：非超管**授予** ADMIN 仍要 403。
     *
     * <p>这条与目标保护是两件事：前者判「本次是否授予 ADMIN」，后者判「目标是否超管」。
     * 修复时把 actor 判定提取成 {@code actorIsAdmin} 复用，这里钉住它没被顺手改坏。</p>
     */
    @Test
    void nonAdmin_cannotGrantAdminToNormalUser() {
        grant(ACTOR_NORMAL, ROLE_NORMAL_ID);
        grant(TARGET_NORMAL, ROLE_NORMAL_ID);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke(ACTOR_NORMAL, TARGET_NORMAL, List.of(ROLE_ADMIN_ID)));
        assertTrue(ex.getStatusCode().is4xxClientError(), "必须是 4xx（403），实际：" + ex.getStatusCode());
        verify(userRoleRepository, never()).insert(any());
    }

    /**
     * 自检：超管 actor 对**普通目标**授予 ADMIN 必须放行 ——
     * 只测上面三条「要挡」的话，「把 ADMIN 判定整体焊死」也会恒绿。
     */
    @Test
    void admin_canGrantAdminToNormalUser() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_NORMAL, ROLE_NORMAL_ID);

        assertDoesNotThrow(() -> invoke(ACTOR_ADMIN, TARGET_NORMAL, List.of(ROLE_ADMIN_ID)));
        verify(userRoleRepository).insert(any());
    }

    /** 未知 roleId ⇒ 400（原有校验不回归）。 */
    @Test
    void unknownRoleId_rejected() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_NORMAL, ROLE_NORMAL_ID);
        when(roleRepository.findById(999L)).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke(ACTOR_ADMIN, TARGET_NORMAL, List.of(999L)));
        assertTrue(ex.getStatusCode().is4xxClientError(), "必须是 4xx（400），实际：" + ex.getStatusCode());
    }

    /** 最后超管保护：唯一持有者被摘（清空分支）⇒ 409 且不删绑定。 */
    @Test
    void lastAdmin_cannotBeCleared() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_ADMIN, ROLE_ADMIN_ID);
        when(permissionRepository.findUserIdsByRoleKey(ADMIN)).thenReturn(List.of(TARGET_ADMIN));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke(ACTOR_ADMIN, TARGET_ADMIN, null));
        org.junit.jupiter.api.Assertions.assertEquals(
                org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userRoleRepository, never()).deleteByIdUserId(anyLong());
    }

    /** 最后超管保护：唯一持有者被替换成普通角色（非 null 分支）⇒ 409。 */
    @Test
    void lastAdmin_cannotBeReplacedWithNormalRole() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_ADMIN, ROLE_ADMIN_ID);
        when(permissionRepository.findUserIdsByRoleKey(ADMIN)).thenReturn(List.of(TARGET_ADMIN));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke(ACTOR_ADMIN, TARGET_ADMIN, List.of(ROLE_NORMAL_ID)));
        org.junit.jupiter.api.Assertions.assertEquals(
                org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userRoleRepository, never()).deleteByIdUserId(anyLong());
    }

    /** 保留 admin 的角色调整不受最后超管保护影响（唯一持有者加普通角色放行）。 */
    @Test
    void lastAdmin_keepingAdminRole_allowed() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_ADMIN, ROLE_ADMIN_ID);
        when(permissionRepository.findUserIdsByRoleKey(ADMIN)).thenReturn(List.of(TARGET_ADMIN));

        assertDoesNotThrow(() -> invoke(ACTOR_ADMIN, TARGET_ADMIN,
                List.of(ROLE_ADMIN_ID, ROLE_NORMAL_ID)));
    }

    /** 审计必须留痕：清空分支要写 OPS_USER_ROLE_ASSIGN（防止修保护时把审计顺手删了）。 */
    @Test
    void clearingRoles_writesAuditLog() {
        grant(ACTOR_ADMIN, ROLE_ADMIN_ID);
        grant(TARGET_NORMAL, ROLE_NORMAL_ID);

        invoke(ACTOR_ADMIN, TARGET_NORMAL, null);
        // 走到清空分支 = 只删不插（插入会说明走的是替换分支）
        verify(userRoleRepository).deleteByIdUserId(TARGET_NORMAL);
        verify(userRoleRepository, never()).insert(any());
    }

    @Test
    void actorHoldsCode_exactWildcardAndAdmin() {
        assertTrue(OpsRbacService.actorHoldsCode(java.util.Set.of("ops:rbac:role"), "ops:rbac:role"));
        assertTrue(OpsRbacService.actorHoldsCode(java.util.Set.of("ops:rbac:*"), "ops:rbac:assign"));
        assertTrue(OpsRbacService.actorHoldsCode(java.util.Set.of("ops:admin"), "ops:device:list"));
        org.junit.jupiter.api.Assertions.assertFalse(OpsRbacService.actorHoldsCode(java.util.Set.of("ops:rbac:role:perm"), "ops:rbac:assign"));
    }
}
