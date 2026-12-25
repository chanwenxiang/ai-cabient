package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpdateOpsPermissionRequest;
import com.aicabinet.trade.domain.OpsPermission;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内置权限停用保护（2026-12-10 后台审查 P1）。
 *
 * <p>🔴 缺陷：{@code doDeletePermission} 明确拒 {@code ops:admin}/{@code ops}，{@code doUpdatePermission}
 * 却没有同类判据 ⇒ 运营在「菜单管理」编辑内置权限、把状态改成停用即可落库。
 * 内置码是超管通配旁路（{@code PermissionService} 判 {@code perms.contains("ops:admin")}），
 * 停用后未显式授给 admin 角色的权限码全部 403，只能从「含停用」里再启用恢复。
 *
 * <p><b>为什么反射直调 private 方法</b>：public 入口 {@code updatePermission} 要先过
 * {@code requirePermission} + {@code runWithPermissionLock}，与本判据无关却要把二十个依赖全 mock 到位；
 * 反射能把判据钉在真正出问题的那几行上（同 {@link OpsRbacSuperAdminProtectionTest} 的做法）。
 */
class OpsRbacBuiltInPermissionGuardTest {

    private static final Long OPERATOR = 9001L;
    private static final Long PERM_ID = 7001L;

    private OpsPermissionMapper permissionRepository;
    private OpsRbacService service;
    private Method doUpdatePermission;

    @BeforeEach
    void setUp() throws Exception {
        permissionRepository = mock(OpsPermissionMapper.class);
        // 构造器只赋值不走链路：除 permissionRepository(2) 与 auditService(18) 外全传 null
        service = new OpsRbacService(
                null, permissionRepository, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                mock(AdminAuditService.class), null, null);
        doUpdatePermission = OpsRbacService.class.getDeclaredMethod(
                "doUpdatePermission", Long.class, Long.class, UpdateOpsPermissionRequest.class);
        doUpdatePermission.setAccessible(true);
    }

    private static OpsPermission permission(String permCode) {
        OpsPermission p = new OpsPermission();
        p.setPermissionId(PERM_ID);
        p.setParentId(0L);
        p.setPermCode(permCode);
        p.setPermName("内置权限");
        p.setPermType("M");
        p.setPath("/ops");
        p.setStatus("ACTIVE");
        return p;
    }

    private static UpdateOpsPermissionRequest request(String status) {
        // parentId=0 ⇒ ensureParentExists 直接返回，不需要再 mock 父级存在性
        return new UpdateOpsPermissionRequest(0L, "内置权限", "M", "/ops", 1, status);
    }

    private void invoke(String permCode, String status) {
        when(permissionRepository.findByIdForUpdate(PERM_ID)).thenReturn(Optional.of(permission(permCode)));
        try {
            doUpdatePermission.invoke(service, OPERATOR, PERM_ID, request(status));
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 🔴 主判据：内置 ops:admin 不许被编辑成停用，且必须在落库前就拦。 */
    @Test
    void builtInAdmin_cannotBeDisabledViaUpdate() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke("ops:admin", "INACTIVE"));
        assertTrue(ex.getStatusCode().is4xxClientError(), "必须是 4xx，实际：" + ex.getStatusCode());
        verify(permissionRepository, never()).save(any());
    }

    /** 🔴 同族的根权限码 ops 同样要挡（删除侧就是两个都挡）。 */
    @Test
    void builtInRoot_cannotBeDisabledViaUpdate() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> invoke("ops", "inactive"));
        assertTrue(ex.getStatusCode().is4xxClientError(), "必须是 4xx，实际：" + ex.getStatusCode());
        verify(permissionRepository, never()).save(any());
    }

    /** 自检：内置权限仍可正常编辑（只挡「停用」，别把保护写成谁都不能改）。 */
    @Test
    void builtInAdmin_canStillBeEdited() {
        assertDoesNotThrow(() -> invoke("ops:admin", "ACTIVE"));
        verify(permissionRepository).save(any());
    }

    /** RBAC/菜单入口恒可达：ops:rbac:role/menu/assign 不可停用（停用连恢复入口一起没）。 */
    @Test
    void rbacEntryPermissions_cannotBeDisabledViaUpdate() {
        for (String code : java.util.List.of("ops:rbac:role", "ops:rbac:menu", "ops:rbac:assign")) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> invoke(code, "INACTIVE"), code);
            assertTrue(ex.getStatusCode().is4xxClientError(), code + " 必须是 4xx");
        }
        verify(permissionRepository, never()).save(any());
    }

    /** 自检：普通权限照旧可停用（保护不能误伤日常运维）。 */
    @Test
    void normalPermission_canBeDisabled() {
        assertDoesNotThrow(() -> invoke("ops:order:list", "INACTIVE"));
        verify(permissionRepository).save(any());
    }
}
