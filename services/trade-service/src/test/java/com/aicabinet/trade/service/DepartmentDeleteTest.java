package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OpsDepartment;
import com.aicabinet.trade.mapper.OpsDepartmentMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 部门软删：理由必填、有成员/子部门 409、已删幂等、列表过滤。 */
@ExtendWith(MockitoExtension.class)
class DepartmentDeleteTest {
    static {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                OpsDepartment.class);
    }

    @Mock OpsDepartmentMapper departmentRepository;
    @Mock OpsUserDepartmentMapper userDepartmentRepository;
    @Mock UserInfoMapper userInfoRepository;
    @Mock PermissionService permissionService;
    @Mock AdminAuditService auditService;
    @Mock DepartmentService self;
    private DepartmentService service;

    @BeforeEach
    void setUp() {
        service = new DepartmentService(departmentRepository, userDepartmentRepository,
                userInfoRepository, permissionService, auditService, self);
    }

    private OpsDepartment dept(String status) {
        OpsDepartment row = new OpsDepartment();
        row.setDeptId(7L);
        row.setDeptKey("FINANCE");
        row.setDeptName("财务部");
        row.setStatus(status);
        when(departmentRepository.selectById(7L)).thenReturn(row);
        return row;
    }

    @Test
    void delete_emptyDept_softDeletesAndAudits() {
        OpsDepartment row = dept("ACTIVE");
        when(userDepartmentRepository.countByDeptId(7L)).thenReturn(0L);
        when(departmentRepository.selectCount(any())).thenReturn(0L);
        when(departmentRepository.update(isNull(), any())).thenReturn(1);

        var dto = service.deleteDepartment(10L, 7L, "组织调整，部门撤销");

        assertEquals("INACTIVE", dto.status());
        assertNotNull(row.getDeletedAt());
        verify(auditService).appendLog(eq(10L), eq("OPS_DEPT_DELETE"), eq("OPS_DEPT"),
                eq("7"), contains("组织调整"));
    }

    @Test
    void delete_blankReason_isBadRequest() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.deleteDepartment(10L, 7L, " "));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(auditService);
    }

    @Test
    void delete_withMembers_isConflict() {
        dept("ACTIVE");
        when(userDepartmentRepository.countByDeptId(7L)).thenReturn(3L);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.deleteDepartment(10L, 7L, "撤销"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(departmentRepository, never()).update(isNull(), any());
    }

    @Test
    void delete_withChildren_isConflict() {
        dept("INACTIVE");
        when(userDepartmentRepository.countByDeptId(7L)).thenReturn(0L);
        when(departmentRepository.selectCount(any())).thenReturn(2L);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.deleteDepartment(10L, 7L, "撤销"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void delete_alreadyDeleted_isIdempotentWithoutSecondAudit() {
        OpsDepartment row = dept("INACTIVE");
        row.setDeletedAt(java.time.Instant.now());
        var dto = service.deleteDepartment(10L, 7L, "重复删除");
        assertEquals("INACTIVE", dto.status());
        verifyNoInteractions(auditService);
        verify(departmentRepository, never()).update(isNull(), any());
    }

    @Test
    void list_excludesDeleted() {
        OpsDepartment active = new OpsDepartment();
        active.setDeptId(1L);
        active.setDeptKey("OPS");
        active.setDeptName("运营部");
        active.setStatus("ACTIVE");
        OpsDepartment deleted = new OpsDepartment();
        deleted.setDeptId(7L);
        deleted.setDeptKey("FINANCE");
        deleted.setDeptName("财务部");
        deleted.setStatus("INACTIVE");
        deleted.setDeletedAt(java.time.Instant.now());
        when(departmentRepository.findAllOrderBySort()).thenReturn(List.of(active, deleted));
        when(userDepartmentRepository.countByDeptId(anyLong())).thenReturn(0L);

        var list = service.list(10L);

        assertEquals(1, list.size());
        assertEquals("OPS", list.get(0).deptKey());
    }

    @Test
    void assignMembers_nullList_isBadRequestNotClearAll() {
        dept("ACTIVE");
        var ex = assertThrows(ResponseStatusException.class,
                () -> service.assignMembers(10L, 7L, new com.aicabinet.common.dto.AssignDepartmentMembersRequest(null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(userDepartmentRepository, never()).deleteByDeptId(anyLong());
    }

    @Test
    void assignMembers_invalidUserId_isBadRequestNotSkipped() {
        dept("ACTIVE");
        var ex = assertThrows(ResponseStatusException.class,
                () -> service.assignMembers(10L, 7L, new com.aicabinet.common.dto.AssignDepartmentMembersRequest(List.of(5L))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
}
