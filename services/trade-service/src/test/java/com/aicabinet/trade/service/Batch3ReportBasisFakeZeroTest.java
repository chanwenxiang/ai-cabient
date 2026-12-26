package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantMonthlyBillDto;
import com.aicabinet.common.dto.MerchantSettlementBillDto;
import com.aicabinet.common.dto.ReportBasis;
import com.aicabinet.common.dto.SalesReportPageDto;
import com.aicabinet.common.dto.SalesReportSummaryDto;
import com.aicabinet.common.dto.SlaRealtimeDto;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 批次3 去重假值回归钉：无样本率/均值未知（null）不回假 0；
 * 毛利/销售/月账单双口径/导出实付口径标识互不混淆；签到距离配置写校验。
 */
class Batch3ReportBasisFakeZeroTest {

    @Test
    void disputeSlaCompliance_noResolvedSamples_isNullNotFakeZero() {
        DisputeTicketMapper mapper = mock(DisputeTicketMapper.class);
        when(mapper.countResolvedSince(any())).thenReturn(0L);
        DisputeSlaService service = new DisputeSlaService(
                mapper, mock(DisputeSlaProperties.class), mock(SystemConfigService.class));
        assertNull(service.slaComplianceRate24h());
    }

    @Test
    void disputeSlaCompliance_withSamples_returnsRate() {
        DisputeTicketMapper mapper = mock(DisputeTicketMapper.class);
        when(mapper.countResolvedSince(any())).thenReturn(4L);
        when(mapper.countResolvedWithinSlaSince(any())).thenReturn(3L);
        DisputeSlaService service = new DisputeSlaService(
                mapper, mock(DisputeSlaProperties.class), mock(SystemConfigService.class));
        assertEquals(0.75, service.slaComplianceRate24h());
    }

    @Test
    void checkInMaxDistance_validationBounds() {
        // 默认 500、0=关闭、上限 5000；负数/非数值/荒谬大值拒绝
        SystemConfigService.validateCheckInMaxDistance("500");
        SystemConfigService.validateCheckInMaxDistance("0");
        SystemConfigService.validateCheckInMaxDistance("5000");
        assertThrows(ResponseStatusException.class,
                () -> SystemConfigService.validateCheckInMaxDistance("-1"));
        assertThrows(ResponseStatusException.class,
                () -> SystemConfigService.validateCheckInMaxDistance("5001"));
        assertThrows(ResponseStatusException.class,
                () -> SystemConfigService.validateCheckInMaxDistance("abc"));
        assertEquals(500, SystemConfigService.CHECK_IN_MAX_DISTANCE_DEFAULT_M);
    }

    @Test
    void reportBasis_salesVsExportVsMonthlyBills_areDistinct() {
        SalesReportPageDto page = new SalesReportPageDto(
                List.of(), 0, 20, 0, SalesReportSummaryDto.from(List.of()));
        assertEquals(ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND, page.basis());
        assertNotNull(page.asOf());
        // 导出实付口径与报表净额口径必须可区分（paid=0 不回落成交额）
        assertEquals(ReportBasis.PAID_ONLY_MINUS_REFUND, OpsReportExportService.SALES_SUMMARY_BASIS);
        assertNotEquals(page.basis(), OpsReportExportService.SALES_SUMMARY_BASIS);
        assertTrue(OpsReportExportService.SALES_SUMMARY_HEADER.contains("口径标识"));
        assertTrue(OpsReportExportService.SALES_SUMMARY_HEADER.contains("数据时点"));

        MerchantMonthlyBillDto monthly = new MerchantMonthlyBillDto(
                "2026-12", null, null, 0, 0, 0, 0, 0, 0, 0, 0, "NONE", 0, 0, List.of());
        MerchantSettlementBillDto settlement = new MerchantSettlementBillDto(
                "SB202612-M1", "M1", "商户", LocalDate.of(2026, 12, 1), "PENDING",
                0, 0, 0, 0, 0, 0, 0, null, null, 0, 0, 0, 0, 0, 0);
        assertEquals(ReportBasis.REMAINING_LINES_SALES_PROFIT, monthly.basis());
        assertEquals(ReportBasis.REVENUE_SPLIT_SETTLEMENT, settlement.basis());
        assertNotEquals(monthly.basis(), settlement.basis());
    }

    @Test
    void slaRealtime_noSamples_ratesAndAvgAreNull() {
        SlaRealtimeDto dto = new SlaRealtimeDto(null, null, null, 0, 0, 0, null);
        assertNull(dto.doorSuccessRate24h());
        assertNull(dto.avgRecognizeMs24h());
        assertNull(dto.deviceOnlineRateNow());
        assertNull(dto.disputeSlaCompliance24h());
    }
}
