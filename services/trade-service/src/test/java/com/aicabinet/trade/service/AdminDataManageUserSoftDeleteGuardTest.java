package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A5 存量兜底：仍有 PENDING 审批待办时，经通用数据管理通道软删 user_info 必须被拒绝。
 * 软删只置 is_deleted=true、不改 status；账号登不进 ⇒ 既无法处理待办，也无改派入口，
 * 唯一处理人 / ALL 会签节点会永久卡死。
 */
@ExtendWith(MockitoExtension.class)
class AdminDataManageUserSoftDeleteGuardTest {

    private static final long OPERATOR_ID = 100000009L;

    @Mock private JdbcTemplate jdbc;
    @Mock private AdminAuditService auditService;

    private AdminDataManageService service;

    @BeforeEach
    void setUp() {
        service = new AdminDataManageService(jdbc, auditService);
    }

    private void stubUserInfoSchema(long pendingTasks) {
        stubUserInfoSchema(pendingTasks, "ACTIVE");
    }

    private void stubUserInfoSchema(long pendingTasks, String currentStatus) {
        lenient().when(jdbc.queryForObject(anyString(), any(Class.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0);
                    if (sql.contains("approval_task")) {
                        return Long.valueOf(pendingTasks);
                    }
                    if (sql.contains("SELECT status FROM user_info")) {
                        return currentStatus;
                    }
                    return Integer.valueOf(1);
                });
        lenient().when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0);
                    if (sql.contains("PRIMARY KEY")) {
                        return List.of(Map.of("name", "user_id", "udt", "int8"));
                    }
                    if (sql.contains("::text AS")) {
                        return List.of(Map.of("is_deleted", "false"));
                    }
                    return List.of(
                            Map.of("name", "user_id", "udt", "int8"),
                            Map.of("name", "is_deleted", "udt", "bool"),
                            Map.of("name", "status", "udt", "varchar"));
                });
        lenient().when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
    }

    @Test
    void updateRow_userInfoSetDeletedTrue_blockedWhenPendingApprovalsExist() {
        stubUserInfoSchema(3L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateRow(1L, "user_info", String.valueOf(OPERATOR_ID),
                        Map.of("is_deleted", true)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("3 条待处理审批任务"),
                "文案要指明待办条数与无法删除；实际：" + ex.getReason());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void deleteRow_userInfo_softDeleteBlockedWhenPendingApprovalsExist() {
        stubUserInfoSchema(2L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.deleteRow(1L, "user_info", String.valueOf(OPERATOR_ID)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("2 条待处理审批任务"),
                "文案要指明待办条数与无法删除；实际：" + ex.getReason());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void updateRow_userInfoSetDeletedFalse_isNotBlocked() {
        stubUserInfoSchema(5L);

        int rows = service.updateRow(1L, "user_info", String.valueOf(OPERATOR_ID),
                Map.of("is_deleted", false));
        assertEquals(1, rows);
        verify(jdbc).update(contains("UPDATE user_info SET is_deleted ="), any(Object[].class));
    }

    @Test
    void updateRow_userInfoDeactivateActiveUser_blockedWhenPendingApprovalsExist() {
        stubUserInfoSchema(2L, "ACTIVE");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateRow(1L, "user_info", String.valueOf(OPERATOR_ID),
                        Map.of("status", "INACTIVE")));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("2 条待处理审批任务"),
                "文案要指明待办条数与无法停用；实际：" + ex.getReason());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void updateRow_userInfoDeactivateAlreadyInactiveUser_isNotBlocked() {
        stubUserInfoSchema(5L, "INACTIVE");

        int rows = service.updateRow(1L, "user_info", String.valueOf(OPERATOR_ID),
                Map.of("status", "INACTIVE"));
        assertEquals(1, rows);
        verify(jdbc).update(contains("UPDATE user_info SET status ="), any(Object[].class));
    }

    @Test
    void isTruthy_handlesBooleanAndString() {
        assertTrue(AdminDataManageService.isTruthy(Boolean.TRUE));
        assertTrue(AdminDataManageService.isTruthy("true"));
        assertTrue(AdminDataManageService.isTruthy(" TRUE "));
        assertTrue(AdminDataManageService.isTruthy("1"), "PG boolean 接受 '1' 为真，守卫不得被绕过");
        assertTrue(AdminDataManageService.isTruthy("t"));
        assertTrue(AdminDataManageService.isTruthy("yes"));
        assertEquals(false, AdminDataManageService.isTruthy(Boolean.FALSE));
        assertEquals(false, AdminDataManageService.isTruthy("false"));
        assertEquals(false, AdminDataManageService.isTruthy("0"));
        assertEquals(false, AdminDataManageService.isTruthy("f"));
        assertEquals(false, AdminDataManageService.isTruthy("no"));
        assertEquals(false, AdminDataManageService.isTruthy(""));
        assertEquals(false, AdminDataManageService.isTruthy(null));
    }
}
