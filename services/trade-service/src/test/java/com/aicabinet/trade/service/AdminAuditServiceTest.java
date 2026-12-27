package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.AdminAuditLog;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 审计写入的兜底口径。🔴 {@code admin_audit_log.operator_id} 是 NOT NULL + FK(user_info)，
 * 系统链路传 null 会让整个事务回滚（2026-11-06 服务器实测：选品复核每天都没落库）⇒ 单点归一到 0。
 */
class AdminAuditServiceTest {

    private final AdminAuditLogMapper repository = mock(AdminAuditLogMapper.class);
    private final AdminAuditService service = new AdminAuditService(repository);

    @Test
    void appendLog_nullOperator_fallsBackToSystemOperator() {
        service.appendLog(null, "SKU_DELIST_REVIEW_RUN", "SKU_DELIST_REVIEW", "-", "days=30,rows=0");

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(repository).save(captor.capture());
        assertEquals(SystemConfigService.SYSTEM_OPERATOR_ID, captor.getValue().getOperatorId().longValue());
    }

    /** 有真实操作人时必须原样保留——兜底不能把运营动作记成「系统」。 */
    @Test
    void appendLog_realOperator_isPreserved() {
        service.appendLog(42L, "SKU_DELIST_DECIDE", "SKU", "SKU-A", "action=DELIST");

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(repository).save(captor.capture());
        assertEquals(42L, captor.getValue().getOperatorId().longValue());
        assertEquals("SKU_DELIST_DECIDE", captor.getValue().getAction());
        assertEquals("SKU-A", captor.getValue().getTargetId());
    }

    /**
     * 🔴 补货明细导出一直失败根因：ExportGuardAspect 以「方法名 + URI」作审计 target_id，
     * 补货端点串长 73 > admin_audit_log.target_id VARCHAR(64)（V6），审计插入
     * value too long 且导出守卫 fail-closed ⇒ 整单 500（销售汇总端点串长 57 未爆）。
     * action/target_type/target_id 须与 detail 同口径按列宽截断保落库。
     */
    @Test
    void appendLog_overlongActionTargetTypeTargetId_truncatedToColumnWidths() {
        String endpoint = "exportReplenishmentRecords"
                + " /api/v2/ops/admin/replenishment-records/export";
        assertEquals(73, endpoint.length());
        service.appendLog(1L, "A".repeat(80), "T".repeat(40), endpoint, "rows=1");

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(repository).save(captor.capture());
        assertEquals(64, captor.getValue().getAction().length());
        assertEquals(32, captor.getValue().getTargetType().length());
        assertEquals(64, captor.getValue().getTargetId().length());
        assertEquals(endpoint.substring(0, 64), captor.getValue().getTargetId());
    }

    @Test
    void appendLog_overlongDetail_isTruncatedTo512() {
        service.appendLog(1L, "X", "Y", "1", "a".repeat(600));

        ArgumentCaptor<AdminAuditLog> captor = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(repository).save(captor.capture());
        assertEquals(512, captor.getValue().getDetail().length());
    }
}
