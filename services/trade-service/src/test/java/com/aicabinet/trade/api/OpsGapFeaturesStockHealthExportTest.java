package com.aicabinet.trade.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aicabinet.common.dto.StockHealthRowDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.AmapGeocodeService;
import com.aicabinet.trade.service.CompetitiveGapService;
import com.aicabinet.trade.service.DeviceAssetService;
import com.aicabinet.trade.service.FundBillService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 库存健康导出列序兼容：下游按下标解析，「商户」列（下标 3）必须保持 merchantId 语义，
 * 其后各列不得移位；商户名称只能追加在末列。
 */
class OpsGapFeaturesStockHealthExportTest {

    private String exportCsv(StockHealthRowDto row) {
        DeviceAssetService deviceAssetService = mock(DeviceAssetService.class);
        when(deviceAssetService.stockHealth(
                        eq(7L), eq("ALL"), isNull(), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(List.of(row));
        OpsGapFeaturesController controller = new OpsGapFeaturesController(
                mock(FundBillService.class),
                mock(CompetitiveGapService.class),
                deviceAssetService,
                mock(AmapGeocodeService.class),
                mock(AdminAuditService.class));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        byte[] body = controller
                .exportStockHealth(request, "ALL", null, null, null, null, null, null)
                .getBody();
        return new String(body, StandardCharsets.UTF_8);
    }

    @Test
    void export_keepsMerchantIdAtOriginalIndexAndAppendsMerchantNameLast() {
        StockHealthRowDto row = new StockHealthRowDto(
                "LOW",
                "DEV-1",
                "柜机甲",
                "M-100",
                "商户甲",
                "R1",
                "ACTIVE",
                "SKU-1",
                "可乐",
                3,
                10,
                5,
                70.0,
                2,
                LocalDate.of(2027, 1, 2),
                Instant.parse("2026-12-28T00:00:00Z"),
                null,
                null);

        String csv = exportCsv(row);

        assertEquals(
                "\uFEFF维度,设备ID,设备名,商户,路线,生命周期,SKU,商品,库存,容量,低库存阈值,缺货率%,断货天数,到期日,更新时间,商户名称\n"
                        + "LOW,DEV-1,柜机甲,M-100,R1,ACTIVE,SKU-1,可乐,3,10,5,70.0,2,2027-01-02,"
                        + "2026-12-28T00:00:00Z,商户甲\n",
                csv);
        String[] lines = csv.split("\n");
        String[] header = lines[0].substring(1).split(",", -1);
        String[] cells = lines[1].split(",", -1);
        assertEquals(16, header.length);
        assertEquals(16, cells.length);
        assertEquals("商户", header[3]);
        assertEquals("M-100", cells[3]);
        assertEquals("R1", cells[4]);
        assertEquals("商户名称", header[15]);
        assertEquals("商户甲", cells[15]);
    }

    @Test
    void export_missingMerchantNameLeavesLastColumnEmptyAndMerchantIdUnchanged() {
        // 兼容旧构造点：merchantName 为 null 时末列为空，不回填/不占用「商户」列。
        StockHealthRowDto row = new StockHealthRowDto(
                "LOW",
                "DEV-1",
                "柜机甲",
                "M-100",
                "R1",
                "ACTIVE",
                "SKU-1",
                "可乐",
                3,
                10,
                5,
                70.0,
                2,
                LocalDate.of(2027, 1, 2),
                Instant.parse("2026-12-28T00:00:00Z"),
                null,
                null);

        String[] cells = exportCsv(row).split("\n")[1].split(",", -1);

        assertEquals(16, cells.length);
        assertEquals("M-100", cells[3]);
        assertEquals("R1", cells[4]);
        assertEquals("", cells[15]);
    }
}
