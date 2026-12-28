package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OpsDepartment;
import com.aicabinet.trade.domain.OpsUserDepartment;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.OpsDepartmentMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 部门成员展示名批量取用户：此前逐成员 selectById（N+1），人数即查询数。 */
class DepartmentServiceMembersBatchTest {

    @Test
    void members_batchLoadsUsers_notPerMemberSelectById() {
        OpsDepartmentMapper departmentMapper = mock(OpsDepartmentMapper.class);
        OpsUserDepartmentMapper userDepartmentMapper = mock(OpsUserDepartmentMapper.class);
        UserInfoMapper userInfoMapper = mock(UserInfoMapper.class);
        DepartmentService service = new DepartmentService(
                departmentMapper,
                userDepartmentMapper,
                userInfoMapper,
                mock(PermissionService.class),
                mock(AdminAuditService.class),
                mock(DepartmentService.class));

        OpsDepartment dept = new OpsDepartment();
        dept.setDeptId(7L);
        dept.setDeptKey("ops");
        dept.setDeptName("运营部");
        when(departmentMapper.selectById(7L)).thenReturn(dept);
        when(userDepartmentMapper.findByDeptId(7L)).thenReturn(List.of(
                new OpsUserDepartment(100000001L, 7L),
                new OpsUserDepartment(100000002L, 7L),
                new OpsUserDepartment(100000003L, 7L)));
        UserInfo alice = new UserInfo();
        alice.setUserId(100000001L);
        alice.setName("Alice");
        UserInfo bob = new UserInfo();
        bob.setUserId(100000002L);
        bob.setPhoneNumber("13900000001");
        when(userInfoMapper.selectBatchIds(any())).thenReturn(List.of(alice, bob));

        var dto = service.members(1L, 7L);

        assertEquals(List.of(100000001L, 100000002L, 100000003L), dto.userIds());
        // 无姓名回落脱敏手机号；用户不存在回落 id 本身（与批量化前口径一致）
        assertEquals(List.of("Alice", "139****0001", "100000003"), dto.userNames());
        verify(userInfoMapper).selectBatchIds(any());
        verify(userInfoMapper, never()).selectById(anyLong());
    }
}
