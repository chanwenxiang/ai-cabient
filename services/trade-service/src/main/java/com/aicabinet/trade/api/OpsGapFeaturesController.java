package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.AmapGeocodeService;
import com.aicabinet.trade.service.CompetitiveGapService;
import com.aicabinet.trade.service.DeviceAssetService;
import com.aicabinet.trade.service.FundBillService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsGapFeaturesController {

    private final FundBillService fundBillService;
    private final CompetitiveGapService gapService;
    private final DeviceAssetService deviceAssetService;
    private final AmapGeocodeService amapGeocodeService;
    private final AdminAuditService auditService;

    public OpsGapFeaturesController(FundBillService fundBillService,
                                    CompetitiveGapService gapService,
                                    DeviceAssetService deviceAssetService,
                                    AmapGeocodeService amapGeocodeService,
                                    AdminAuditService auditService) {
        this.fundBillService = fundBillService;
        this.gapService = gapService;
        this.deviceAssetService = deviceAssetService;
        this.amapGeocodeService = amapGeocodeService;
        this.auditService = auditService;
    }

    // ---- geo ----

    /**
     * 地址 → 坐标。
     *
     * <p>🔴 {@code city} / {@code district} 不是可选装饰：不给定时高德会全国范围模糊匹配，
     * 把「测试门店」解析到广东省梅州市兴宁市（实测）。选定行政区后，解析结果若落在所选
     * 行政区之外会**直接报错**，而不是把错误点位静默写进设备档案。
     *
     * @param address  详细地址
     * @param city     所选城市的 adcode（6 位）
     * @param district 所选区县的 adcode（6 位），给定时校验更严格
     */
    // 新建设备（ops:device:create）表单同样要解析坐标，与 createDevice 的 create OR edit 对齐
    @RequiresPermissions(value = {"ops:device:create", "ops:device:edit"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/geo/geocode")
    public ApiResponse<GeocodeResponse> geocode(@RequestParam("address") String address,
                                                @RequestParam(required = false) String city,
                                                @RequestParam(required = false) String district) {
        return ApiResponse.ok(amapGeocodeService.geocode(address, city, district));
    }

    /**
     * 行政区划下一级（省 / 市 / 区），供表单里做级联下拉。
     *
     * <p>不加 {@code @RequiresPermissions}：这是**纯参照数据**（行政区划名称与 adcode），
     * 不含任何业务数据；而使用它的表单跨多个权限域（设备、仓库、场地），
     * 绑任何一个具体权限都会让另外几处用不了。登录校验仍然生效。
     *
     * @param parent 上级 adcode；留空返回省级列表
     */
    @GetMapping("/geo/districts")
    public ApiResponse<java.util.List<GeoDistrictNode>> districts(
            @RequestParam(required = false) String parent) {
        return ApiResponse.ok(amapGeocodeService.districts(parent));
    }

    @RequiresPermissions(value = {"ops:device:create", "ops:device:edit"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/geo/status")
    public ApiResponse<java.util.Map<String, Boolean>> geoStatus() {
        return ApiResponse.ok(java.util.Map.of("configured", amapGeocodeService.isConfigured()));
    }

    // ---- M1 fund ----

    @RequiresPermissions("ops:fund:list")
    @GetMapping("/fund/daily-bills")
    public ApiResponse<PageResult<FundDailyBillDto>> dailyBills(
            HttpServletRequest request,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(fundBillService.listDailyBillsPage(
                operatorId(request), fromDate, toDate, keyword, page, size));
    }

    @RequiresPermissions("ops:fund:list")
    @GetMapping("/fund/ledger")
    public ApiResponse<PageResult<FundLedgerEntryDto>> ledger(
            HttpServletRequest request,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String financialType,
            @RequestParam(required = false) String direction,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(fundBillService.listLedger(
                operatorId(request), fromDate, toDate, financialType, direction, keyword, page, size));
    }

    @RequiresPermissions(value = {"ops:fund:export", "ops:fund:list"}, logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/fund/daily-bills/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportDailyBills(
            HttpServletRequest request,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String keyword) {
        byte[] csv = fundBillService.exportDailyBillsCsv(operatorId(request), fromDate, toDate, keyword);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"fund-daily-bills.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @RequiresPermissions("ops:finance:view")
    @GetMapping("/finance/margin-locks")
    public ApiResponse<List<FinanceMarginLockDto>> marginLocks(
            HttpServletRequest request,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate) {
        return ApiResponse.ok(fundBillService.listMarginLocks(operatorId(request), fromDate, toDate));
    }

    // R23X-04 / MA-266：全局日键写入必须用写权限点（ops:fund:manage 只授 admin），
    // 不能沿用列表用的 ops:finance:view——否则「能看报表」等于「能覆盖全平台报表」。
    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/finance/margin-locks/solidify")
    public ApiResponse<FinanceMarginLockDto> solidifyMargin(
            HttpServletRequest request,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate bizDate) {
        var dto = fundBillService.solidifyMargin(operatorId(request), bizDate);
        // S9 P2：财务保证金固化改变资金锁，成功路径必须留痕
        auditService.appendLog(operatorId(request), "FINANCE_MARGIN_SOLIDIFY", "FINANCE_MARGIN",
                dto == null ? String.valueOf(bizDate) : dto.bizDate(),
                "locked=" + (dto != null && dto.locked()));
        return ApiResponse.ok(dto);
    }

    // ---- M2 ----

    @RequiresPermissions(value = {"ops:rbac:assign", "ops:rbac:assign:device"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/rbac/users/{userId}/devices")
    public ApiResponse<OpsUserDeviceScopeDto> userDevices(HttpServletRequest request, @PathVariable Long userId) {
        return ApiResponse.ok(gapService.getUserDeviceScope(operatorId(request), userId));
    }

    @RequiresPermissions(value = {"ops:rbac:assign", "ops:rbac:assign:device"}, logical = RequiresPermissions.Logical.OR)
    @PutMapping("/rbac/users/{userId}/devices")
    public ApiResponse<OpsUserDeviceScopeDto> assignDevices(
            HttpServletRequest request,
            @PathVariable Long userId,
            @RequestBody OpsUserDeviceScopeDto body) {
        return ApiResponse.ok(gapService.assignUserDeviceScope(operatorId(request), userId, body));
    }

    @RequiresPermissions("ops:merchant:list")
    @GetMapping("/merchants/{merchantId}/ops-config")
    public ApiResponse<MerchantOpsConfigDto> getOpsConfig(HttpServletRequest request, @PathVariable String merchantId) {
        return ApiResponse.ok(gapService.getOpsConfig(operatorId(request), merchantId));
    }

    @RequiresPermissions("ops:merchant:edit")
    @PutMapping("/merchants/{merchantId}/ops-config")
    public ApiResponse<MerchantOpsConfigDto> saveOpsConfig(
            HttpServletRequest request,
            @PathVariable String merchantId,
            @RequestBody MerchantOpsConfigDto body) {
        return ApiResponse.ok(gapService.saveOpsConfig(operatorId(request), merchantId, body));
    }

    @RequiresPermissions("ops:merchant:list")
    @GetMapping("/merchant-role-templates")
    public ApiResponse<List<MerchantRoleTemplateDto>> roleTemplates(HttpServletRequest request) {
        return ApiResponse.ok(gapService.listRoleTemplates(operatorId(request)));
    }

    @RequiresPermissions("ops:merchant:update")
    @PostMapping("/merchant-role-templates")
    public ApiResponse<MerchantRoleTemplateDto> createRoleTemplate(
            HttpServletRequest request, @RequestBody MerchantRoleTemplateDto body) {
        return ApiResponse.ok(gapService.createRoleTemplate(operatorId(request), body));
    }

    @RequiresPermissions("ops:merchant:update")
    @PutMapping("/merchant-role-templates/{templateKey}")
    public ApiResponse<MerchantRoleTemplateDto> updateRoleTemplate(
            HttpServletRequest request,
            @PathVariable String templateKey,
            @RequestBody MerchantRoleTemplateDto body) {
        return ApiResponse.ok(gapService.updateRoleTemplate(operatorId(request), templateKey, body));
    }

    @RequiresPermissions("ops:merchant:update")
    @DeleteMapping("/merchant-role-templates/{templateKey}")
    public ApiResponse<Void> deleteRoleTemplate(
            HttpServletRequest request, @PathVariable String templateKey) {
        gapService.deleteRoleTemplate(operatorId(request), templateKey);
        return ApiResponse.ok(null);
    }

    // ---- M3 ----

    @RequiresPermissions("ops:device-ops:list")
    @GetMapping("/device-ops/events")
    public ApiResponse<PageResult<DeviceOpsEventDto>> deviceOpsEvents(
            HttpServletRequest request,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String deviceId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "asc") String sortDir,
            /** 可选时间范围（MA-010）；都不传 ⇒ 服务层回落近 14 天默认窗口。 */
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            /** 关键词（MA-011）：匹配 事件ID/设备编号/标题/详情，服务端过滤。 */
            @RequestParam(required = false) String q) {
        boolean eventIdAsc = !"desc".equalsIgnoreCase(sortDir);
        return ApiResponse.ok(gapService.listDeviceOpsEvents(
                operatorId(request), eventType, severity, deviceId, page, size, eventIdAsc, from, to, q));
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/policy")
    public ApiResponse<DevicePolicyDto> getPolicy(HttpServletRequest request, @PathVariable String deviceId) {
        return ApiResponse.ok(gapService.getDevicePolicy(operatorId(request), deviceId));
    }

    @RequiresPermissions("ops:device:edit")
    @PutMapping("/devices/{deviceId}/policy")
    public ApiResponse<DevicePolicyDto> updatePolicy(
            HttpServletRequest request,
            @PathVariable String deviceId,
            @RequestBody DevicePolicyDto body) {
        return ApiResponse.ok(gapService.updateDevicePolicy(operatorId(request), deviceId, body));
    }

    // ---- M4 ----

    @RequiresPermissions("ops:sales-report:list")
    @GetMapping("/sales-reports")
    public ApiResponse<SalesReportPageDto> salesReports(
            HttpServletRequest request,
            @RequestParam(defaultValue = "PRODUCT") String dim,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDir,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(gapService.salesReportPage(
                operatorId(request), dim, fromDate, toDate, deviceId, keyword, sortBy, sortDir, page, size));
    }

    @RequiresPermissions("ops:sales-report:list")
    @GetMapping(value = "/sales-reports/export", produces = "text/csv")
    public ResponseEntity<byte[]> salesReportsExport(
            HttpServletRequest request,
            @RequestParam(defaultValue = "PRODUCT") String dim,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDir) {
        // 与页面同筛选同排序同合计口径：原导出丢 sortBy/sortDir 且合计订单数行求和重复计多商品单
        var rows = gapService.salesReportExportRows(
                operatorId(request), dim, fromDate, toDate, deviceId, keyword, sortBy, sortDir);
        long[] distinctCounts = gapService.salesReportDistinctOrderCounts(
                operatorId(request), dim, fromDate, toDate, deviceId, keyword);
        byte[] body = gapService.salesReportCsv(rows, distinctCounts[0], distinctCounts[1])
                .getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"sales-reports.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(body);
    }

    @RequiresPermissions("ops:phone-verify:list")
    @GetMapping("/phone-verify/logs")
    public ApiResponse<PageResult<PhoneVerifyLogDto>> phoneVerifyLogs(
            HttpServletRequest request,
            @RequestParam(required = false) String phone,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(gapService.listPhoneVerify(operatorId(request), phone, channel, keyword, page, size)); 
    }

    @RequiresPermissions("ops:phone-verify:edit")
    @PostMapping("/phone-verify/logs")
    public ApiResponse<PhoneVerifyLogDto> createPhoneVerify(
            HttpServletRequest request,
            @RequestBody PhoneVerifyLogDto body) {
        return ApiResponse.ok(gapService.recordPhoneVerify(operatorId(request), body));
    }

    @RequiresPermissions("ops:phone-verify:edit")
    @PutMapping("/phone-verify/logs/{logId}")
    public ApiResponse<PhoneVerifyLogDto> updatePhoneVerify(
            HttpServletRequest request,
            @PathVariable Long logId,
            @RequestBody PhoneVerifyLogDto body) {
        return ApiResponse.ok(gapService.updatePhoneVerify(operatorId(request), logId, body));
    }

    @RequiresPermissions("ops:phone-verify:delete")
    @DeleteMapping("/phone-verify/logs/{logId}")
    public ApiResponse<Void> deletePhoneVerify(
            HttpServletRequest request, @PathVariable Long logId) {
        gapService.deletePhoneVerify(operatorId(request), logId);
        return ApiResponse.ok(null);
    }

    // ---- M6 stock health ----

    @RequiresPermissions("ops:stock-health:list")
    @GetMapping("/reports/stock-health")
    public ApiResponse<StockHealthPageDto> stockHealth(
            HttpServletRequest request,
            @RequestParam(required = false, defaultValue = "ALL") String dimension,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String routeCode,
            @RequestParam(required = false) String lifecycleStatus,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String skuId,
            /** 关键词：设备编号·名称 / 商户编号·名称 / 路线 / SKU 编号·名称。 */
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(deviceAssetService.stockHealthPage(
                operatorId(request), new DeviceAssetService.StockHealthPageQuery(
                        dimension, merchantId, routeCode, lifecycleStatus, deviceId, page, size, skuId, keyword)));
    }

    @RequiresPermissions(value = {"ops:stock-health:export", "ops:stock-health:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/reports/stock-health/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportStockHealth(
            HttpServletRequest request,
            @RequestParam(required = false, defaultValue = "ALL") String dimension,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String routeCode,
            @RequestParam(required = false) String lifecycleStatus,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String skuId,
            @RequestParam(required = false) String keyword) {
        List<StockHealthRowDto> rows = deviceAssetService.stockHealth(
                operatorId(request), dimension, merchantId, routeCode, lifecycleStatus, deviceId, skuId, keyword); // 导出与列表同筛选（含关键词），此前丢 deviceId/skuId 得全量
        StringBuilder sb = new StringBuilder("\uFEFF维度,设备ID,设备名,商户,路线,生命周期,SKU,商品,库存,容量,低库存阈值,缺货率%,断货天数,到期日,更新时间,商户名称\n"); // 列序兼容：商户=merchantId 原位不变，商户名称只追加末列
        for (StockHealthRowDto r : rows) {
            sb.append(csv(r.dimension())).append(',')
                    .append(csv(r.deviceId())).append(',')
                    .append(csvText(r.deviceName())).append(',')
                    .append(csv(r.merchantId())).append(',')
                    .append(csv(r.routeCode())).append(',')
                    .append(csv(r.lifecycleStatus())).append(',')
                    .append(csv(r.skuId())).append(',')
                    .append(csvText(r.skuName())).append(',')
                    .append(r.quantity()).append(',')
                    .append(r.capacity()).append(',')
                    .append(r.lowThreshold() == null ? "" : r.lowThreshold()).append(',')
                    .append(r.stockoutRatePct()).append(',')
                    .append(r.daysOutOfStock() == null ? "" : r.daysOutOfStock()).append(',')
                    .append(r.expiryDate() == null ? "" : r.expiryDate()).append(',')
                    .append(r.updatedAt() == null ? "" : r.updatedAt()).append(',')
                    .append(csvText(r.merchantName())).append('\n');
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"stock-health.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }

    private static String csv(String value) {
        // S3/审计 P1-7：统一走 CsvCells——补公式注入中和（=+-@/TAB/CR 前缀在 Excel 中可执行）
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }

    /** 自由文本列（柜机/商品名）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String value) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(value);
    }
}
