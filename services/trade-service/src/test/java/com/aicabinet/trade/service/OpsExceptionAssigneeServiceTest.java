package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsExceptionAssigneeServiceTest {

    @Mock private OpsPermissionMapper permissionMapper;
    @Mock private UserInfoMapper userInfoMapper;

    private static UserInfo user(long id, String name, String accountType, String status) {
        UserInfo u = new UserInfo();
        u.setUserId(id);
        u.setName(name);
        u.setAccountType(accountType);
        u.setStatus(status);
        return u;
    }

    @Test
    void listAssigneesKeepsActiveOperatorsWithPermissionOrAdminAndSortsById() {
        when(permissionMapper.findUserIdsByPermCode("ops:exception:handle")).thenReturn(List.of(5L));
        when(permissionMapper.findUserIdsByRoleKey("admin")).thenReturn(List.of(1L, 2L));
        when(userInfoMapper.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(
                user(5L, "小王", "OPERATOR", "ACTIVE"),
                user(1L, "超管", "OPERATOR", "ACTIVE"),
                user(2L, "停用", "OPERATOR", "INACTIVE"),
                user(9L, "消费者", "CONSUMER", "ACTIVE")));

        var result = new OpsExceptionAssigneeService(permissionMapper, userInfoMapper).listAssignees();

        assertEquals(2, result.size());
        assertEquals(1L, result.get(0).userId());
        assertEquals("超管", result.get(0).name());
        assertEquals(5L, result.get(1).userId());
    }

    @Test
    void isEligibleRejectsNullAndNonCandidate() {
        when(permissionMapper.findUserIdsByPermCode("ops:exception:handle")).thenReturn(List.of(5L));
        when(permissionMapper.findUserIdsByRoleKey("admin")).thenReturn(List.of());
        when(userInfoMapper.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(
                user(5L, "小王", "OPERATOR", "ACTIVE")));
        var service = new OpsExceptionAssigneeService(permissionMapper, userInfoMapper);

        assertTrue(service.isEligible(5L));
        assertFalse(service.isEligible(6L));
        assertFalse(service.isEligible(null));
    }
}
