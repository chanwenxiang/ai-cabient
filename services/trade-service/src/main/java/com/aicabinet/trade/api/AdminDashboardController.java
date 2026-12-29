package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RateLimited;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.api.support.AdminDashboardControllerSupport;
import com.aicabinet.trade.client.BarcodeLookupClient;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.dto.BarcodeLookupDto;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.AdminDashboardService;
import com.aicabinet.trade.service.OpsDeviceAdminService;
import com.aicabinet.trade.service.OpsSessionOrderQueryService;
import com.aicabinet.trade.support.CacheNames;
import com.aicabinet.trade.support.SessionKind;
import com.fasterxml.jackson.annotation.JsonView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/admin")
public class AdminDashboardController {

    private final AdminDashboardService adminService;
    private final AdminDashboardControllerSupport support;
    private final BarcodeLookupClient barcodeLookupClient;
    private final AdminAuditService auditService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public AdminDashboardController(AdminDashboardService adminService,
                                    AdminDashboardControllerSupport support,
                                    BarcodeLookupClient barcodeLookupClient,
                                    AdminAuditService auditService) {
        this.adminService = adminService;
        this.support = support;
        this.barcodeLookupClient = barcodeLookupClient;
        this.auditService = auditService;
    }

    @RequiresPermissions(value = {"ops:dashboard:view", "ops:analytics:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/stats")
    public ApiResponse<AdminStatsDto> stats(HttpServletRequest request) {
        Long opId = operatorId(request);
        return ApiResponse.ok(support.cacheService().get(
                CacheNames.DASHBOARD_STATS, String.valueOf(opId), CacheNames.TTL_SHORT_MS,
                () -> adminService.stats(opId)));
    }

    /**
     * 大屏/分析：数据口径提示（以 mock/演示数据是否存在为准）。
     *
     * 🔴 这段文案是**运行期真值标签**，不是测试文案：它标出「屏幕上的数字不是生产口径」。
     *    第9轮残留修复：口径恒以 mock/演示数据是否存在为准，`ops.demo_data_banner`
     *    开关**不可关、关了也不生效**（写侧 SystemConfigService.doUpsert 亦拒绝 mock 时关），
     *    存量已关值/直改 DB 都不得把演示数字标成「生产口径」。仅 mock 关闭时才是生产口径。
     *    措辞用运营语言（「演示数据」）而非开发术语；**语义不许弱化**。
     */
    @RequiresPermissions(value = {"ops:dashboard:view", "ops:analytics:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/data-scope")
    public ApiResponse<DataScopeDto> dataScope(HttpServletRequest request) {
        return ApiResponse.ok(dataScopeOf(support.securityProperties().mockEnabled()));
    }

    /** 口径判定单源（可测）：演示数据存在 ⇒ 恒演示标签，与横幅开关取值无关。 */
    static DataScopeDto dataScopeOf(boolean mockEnabled) {
        return new DataScopeDto(
                mockEnabled,
                mockEnabled,
                mockEnabled ? "演示数据 · 非生产口径" : "生产口径");
    }

    @RequiresPermissions("ops:dashboard:view")
    @GetMapping("/workbench")
    public ApiResponse<OpsWorkbenchDto> workbench(HttpServletRequest request) {
        Long opId = operatorId(request);
        return ApiResponse.ok(support.cacheService().get(
                CacheNames.DASHBOARD_WORKBENCH, String.valueOf(opId), CacheNames.TTL_SHORT_MS,
                () -> adminService.workbench(opId)));
    }

    /** 工作台聚合：stats + workbench + 待处理异常数，一次请求。 */
    @RequiresPermissions("ops:dashboard:view")
    @GetMapping("/workbench-bundle")
    public ApiResponse<OpsDashboardBundleDto> workbenchBundle(HttpServletRequest request) {
        Long opId = operatorId(request);
        return ApiResponse.ok(adminService.dashboardBundle(opId));
    }

    @RequiresPermissions(value = {"ops:dashboard:view", "ops:analytics:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/trend")
    public ApiResponse<AdminTrendDto> trend(
            HttpServletRequest request,
            @RequestParam(name = "days", defaultValue = "7") int days) {
        Long opId = operatorId(request);
        return ApiResponse.ok(support.cacheService().get(
                CacheNames.DASHBOARD_TREND, opId + ":" + days, CacheNames.TTL_MEDIUM_MS,
                () -> adminService.orderTrend(opId, days)));
    }

    @RequiresPermissions(value = {"ops:dashboard:view", "ops:analytics:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/trend/ops")
    public ApiResponse<AdminOpsTrendDto> opsTrend(
            HttpServletRequest request,
            @RequestParam(name = "days", defaultValue = "7") int days) {
        return ApiResponse.ok(adminService.opsTrend(operatorId(request), days));
    }

    @RequiresPermissions(value = {"ops:dashboard:view", "ops:analytics:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/trend/channels")
    public ApiResponse<AdminChannelBreakdownDto> channelBreakdown(
            HttpServletRequest request,
            @RequestParam(name = "days", defaultValue = "7") int days) {
        Long opId = operatorId(request);
        return ApiResponse.ok(support.cacheService().get(
                CacheNames.DASHBOARD_CHANNELS,
                opId + ":" + days,
                CacheNames.TTL_MEDIUM_MS,
                () -> adminService.channelBreakdown(opId, days)));
    }

    @RequiresPermissions(value = {"ops:device:list", "ops:device-map:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/devices/map-points")
    public ApiResponse<List<DeviceMapPointDto>> deviceMapPoints(
            HttpServletRequest request,
            @RequestParam(name = "lifecycleStatus", required = false) String lifecycleStatus,
            @RequestParam(name = "routeCode", required = false) String routeCode,
            @RequestParam(name = "online", required = false) String online) {
        return ApiResponse.ok(adminService.listDeviceMapPoints(
                operatorId(request), lifecycleStatus, routeCode, online));
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices")
    public ApiResponse<PageResult<AdminDeviceDto>> devices(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "online", required = false) String online,
            @RequestParam(name = "salesLocked", required = false) Boolean salesLocked,
            @RequestParam(name = "lifecycleStatus", required = false) String lifecycleStatus,
            @RequestParam(name = "coopMode", required = false) String coopMode,
            @RequestParam(name = "routeCode", required = false) String routeCode) {
        return ApiResponse.ok(adminService.listDevicesPaged(
                operatorId(request), new OpsDeviceAdminService.DeviceListQuery(
                        page, size, q, online, salesLocked, lifecycleStatus, coopMode, routeCode)));
    }

    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/reset-hardware-binding")
    public ApiResponse<AdminDeviceDto> resetHardwareBinding(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(adminService.resetHardwareBinding(operatorId(request), deviceId));
    }

    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/regenerate-id")
    public ApiResponse<AdminDeviceDto> regenerateDeviceId(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(adminService.regenerateDeviceId(operatorId(request), deviceId));
    }

    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/commands")
    public ApiResponse<DeviceOpsCommandResultDto> deviceCommand(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @Valid @RequestBody DeviceOpsCommandRequest body) {
        return ApiResponse.ok(support.deviceOpsService().execute(operatorId(request), deviceId, body));
    }

    @RequiresPermissions(value = {"ops:device:create", "ops:device:edit"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/devices")
    public ApiResponse<AdminDeviceDto> createDevice(
            HttpServletRequest request,
            @Valid @RequestBody UpsertDeviceRequest body) {
        return ApiResponse.ok(adminService.createDevice(operatorId(request), body));
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}")
    public ApiResponse<AdminDeviceDto> getDevice(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(adminService.getDevice(operatorId(request), deviceId));
    }

    /**
     * 柜门贴码（小程序码）：微信扫一扫直接拉起消费者小程序。
     *
     * <p>与 {@code /qr.png}（普通链接二维码）的区别见 {@code DeviceQrService#wxacodeFor}：
     * 普通码依赖公众平台的域名规则 + 校验文件，文件丢失即失效；设备详情页的
     * 预览与下载都应走本接口。生成失败<b>不降级</b>，直接 503 让运营看见。
     */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/wxacode.jpg")
    public ResponseEntity<byte[]> deviceWxaCode(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId) {
        operatorId(request);
        byte[] jpeg = support.deviceQrService().wxacodeFor(deviceId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "小程序码生成失败：请检查消费者小程序 appId/secret 配置与微信侧额度"));
        String filename = deviceId + "-wxacode.jpg";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(MediaType.IMAGE_JPEG)
                .body(jpeg);
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/qr-link")
    public ApiResponse<DeviceQrLinkDto> deviceQrLink(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId) {
        operatorId(request);
        return ApiResponse.ok(support.deviceQrService().linkFor(deviceId));
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/qr.png")
    public ResponseEntity<byte[]> deviceQrPng(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId) {
        operatorId(request);
        DeviceQrLinkDto link = support.deviceQrService().linkFor(deviceId);
        byte[] png = support.deviceQrService().pngFor(deviceId);
        String filename = link.deviceId() + "-qr.png";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(MediaType.IMAGE_PNG)
                .body(png);
    }

    @RequiresPermissions("ops:device:edit")
    @PatchMapping("/devices/{deviceId}")
    public ApiResponse<AdminDeviceDto> updateDevice(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @Valid @RequestBody UpdateDeviceRequest body) {
        return ApiResponse.ok(adminService.updateDevice(operatorId(request), deviceId, body));
    }

    /** CB-051：开门柜按商品管理库存——SKU 级 upsert（无则建、有则只改传入字段）。 */
    @RequiresPermissions("ops:device:edit")
    @PutMapping("/devices/{deviceId}/sku-inventory")
    public ApiResponse<DeviceInventoryDto> upsertDeviceSkuInventory(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @RequestBody UpsertDeviceSkuInventoryRequest body) {
        return ApiResponse.ok(adminService.upsertDeviceSkuInventory(operatorId(request), deviceId, body));
    }

    /** CB-051：下架=删除柜×商品库存行（补货/盘点历史不受影响）。 */
    @RequiresPermissions("ops:device:edit")
    @DeleteMapping("/devices/{deviceId}/sku-inventory/{skuId}")
    public ApiResponse<Void> removeDeviceSkuInventory(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @PathVariable("skuId") String skuId) {
        adminService.removeDeviceSkuInventory(operatorId(request), deviceId, skuId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions("ops:device:edit")
    @PostMapping("/devices/{deviceId}/lifecycle")
    public ApiResponse<AdminDeviceDto> deviceLifecycle(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @RequestBody DeviceLifecycleRequest body) {
        support.deviceAssetService().applyLifecycle(operatorId(request), deviceId, body);
        return ApiResponse.ok(adminService.getDevice(operatorId(request), deviceId));
    }

    @RequiresPermissions("ops:device:list")
    @GetMapping("/devices/{deviceId}/lifecycle-events")
    public ApiResponse<List<DeviceLifecycleEventDto>> deviceLifecycleEvents(
            HttpServletRequest request,
            @PathVariable("deviceId") String deviceId,
            @RequestParam(name = "limit", defaultValue = "30") int limit) {
        return ApiResponse.ok(support.deviceAssetService().listLifecycleEvents(operatorId(request), deviceId, limit));
    }

    @RequiresPermissions("ops:session:list")
    @RateLimited(ApiRateLimitService.ACTION_SEARCH)
    @GetMapping("/sessions")
    public ApiResponse<PageResult<DisplayEnrichedDtos.SessionEnriched>> sessions(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "state", required = false) SessionState state,
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "from", required = false) Instant from,
            @RequestParam(name = "to", required = false) Instant to,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "stuckOnly", defaultValue = "false") boolean stuckOnly,
            @RequestParam(name = "stuckMinutes", defaultValue = "30") int stuckMinutes,
            /** 会话类型筛选（MA-007）：此前只在前端对当前页过滤，跨页漏数据。 */
            @RequestParam(name = "kind", required = false) String kind) {
        String normalizedKind = SessionKind.normalize(kind);
        if (kind != null && !kind.isBlank() && normalizedKind == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知会话类型：" + kind);
        }
        return ApiResponse.ok(display().enrichSessions(adminService.listSessions(
                operatorId(request), new OpsSessionOrderQueryService.SessionListQuery(
                        page, size, deviceId, state, sessionId, userId, from, to, q,
                        stuckOnly, stuckMinutes, normalizedKind))));
    }

    @RequiresPermissions(value = {"ops:session:export", "ops:session:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/sessions/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportSessions(
            HttpServletRequest request,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "state", required = false) SessionState state,
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "from", required = false) Instant from,
            @RequestParam(name = "to", required = false) Instant to,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "stuckOnly", defaultValue = "false") boolean stuckOnly,
            @RequestParam(name = "stuckMinutes", defaultValue = "30") int stuckMinutes,
            @RequestParam(name = "kind", required = false) String kind) {
        String normalizedKind = SessionKind.normalize(kind);
        if (kind != null && !kind.isBlank() && normalizedKind == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知会话类型：" + kind);
        }
        // AU-192（批次 9）：导出/下载类接口补审计留痕——合法运营拖取订单/会话数据可追责
        // 留痕带 kind：导出范围与页面筛选同源（MA-007），事后能还原拖的是哪一类。
        auditService.appendLog(operatorId(request), "EXPORT", "SESSION_CSV",
                deviceId, "state=" + state + ",from=" + from + ",to=" + to + ",kind=" + normalizedKind);
        byte[] csv = adminService.exportSessionsCsv(
                operatorId(request), new OpsSessionOrderQueryService.SessionExportQuery(
                        deviceId, state, sessionId, userId, from, to, q, stuckOnly, stuckMinutes, normalizedKind));
        return csvAttachment("sessions.csv", csv);
    }

    @RequiresPermissions("ops:session:cancel")
    @PostMapping("/sessions/{sessionId}/cancel")
    public ApiResponse<DisplayEnrichedDtos.SessionEnriched> cancelSession(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId) {
        return ApiResponse.ok(display().enrichSession(adminService.cancelSession(operatorId(request), sessionId)));
    }

    @RequiresPermissions("ops:order:list")
    @RateLimited(ApiRateLimitService.ACTION_SEARCH)
    @JsonView(OrderViews.Admin.class)
    @GetMapping("/orders")
    public ApiResponse<PageResult<DisplayEnrichedDtos.OrderEnriched>> orders(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "overdue", required = false) Boolean overdue,
            @RequestParam(name = "orderId", required = false) String orderId,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "payTradeNo", required = false) String payTradeNo,
            @RequestParam(name = "payChannel", required = false) String payChannel,
            @RequestParam(name = "from", required = false) Instant from,
            @RequestParam(name = "to", required = false) Instant to,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "excludeZero", required = false) Boolean excludeZero) {
        return ApiResponse.ok(display().enrichOrders(adminService.listOrders(
                operatorId(request), new OpsSessionOrderQueryService.OrderListQuery(
                        page, size, deviceId, status, Boolean.TRUE.equals(overdue),
                        orderId, userId, sessionId, payTradeNo, payChannel, from, to, q,
                        Boolean.TRUE.equals(excludeZero)))));
    }

    @RequiresPermissions(value = {"ops:order:export", "ops:order:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/orders/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportOrders(
            HttpServletRequest request,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "mode", required = false, defaultValue = "orders") String mode,
            @RequestParam(name = "orderId", required = false) String orderId,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "payTradeNo", required = false) String payTradeNo,
            @RequestParam(name = "payChannel", required = false) String payChannel,
            @RequestParam(name = "from", required = false) Instant from,
            @RequestParam(name = "to", required = false) Instant to,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "excludeZero", required = false) Boolean excludeZero,
            @RequestParam(name = "overdue", required = false) Boolean overdue) {
        // AU-192（批次 9）：导出留痕带全筛选口径，事后能还原拖的是哪一类订单
        auditService.appendLog(operatorId(request), "EXPORT", "ORDER_CSV",
                orderId, "mode=" + mode + ",deviceId=" + deviceId + ",status=" + status
                        + ",payChannel=" + payChannel + ",from=" + from + ",to=" + to
                        + ",excludeZero=" + Boolean.TRUE.equals(excludeZero)
                        + ",overdue=" + Boolean.TRUE.equals(overdue)
                        + ",hasKeyword=" + (q != null && !q.isBlank()));
        byte[] csv = adminService.exportOrdersCsv(
                operatorId(request), new OpsSessionOrderQueryService.OrderExportQuery(
                        deviceId, status, mode, orderId, userId, sessionId, payTradeNo, payChannel, from, to, q,
                        Boolean.TRUE.equals(excludeZero), Boolean.TRUE.equals(overdue)));
        String filename = "lines".equalsIgnoreCase(mode) || "product".equalsIgnoreCase(mode)
                ? "order-lines.csv" : "orders.csv";
        return csvAttachment(filename, csv);
    }

    @RequiresPermissions("ops:order:list")
    @JsonView(OrderViews.Admin.class)
    @GetMapping("/orders/{orderId}")
    public ApiResponse<DisplayEnrichedDtos.OrderEnriched> orderDetail(
            HttpServletRequest request,
            @PathVariable("orderId") String orderId) {
        return ApiResponse.ok(display().enrichOrder(adminService.getOrder(operatorId(request), orderId)));
    }

    @RequiresPermissions("ops:user:list")
    @RateLimited(ApiRateLimitService.ACTION_SEARCH)
    @GetMapping("/users")
    public ApiResponse<PageResult<AdminUserDto>> users(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "phone", required = false) String phone,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "role", required = false) String role,
            @RequestParam(name = "verified", required = false) Boolean verified) {
        return ApiResponse.ok(adminService.listUsers(
                operatorId(request), page, size, userId, phone, name, role, verified));
    }

    @RequiresPermissions("ops:user:balance")
    @PostMapping("/users/{userId}/balance")
    public ApiResponse<AdminUserDto> adjustBalance(
            HttpServletRequest request,
            @PathVariable("userId") Long userId,
            @Valid @RequestBody AdjustBalanceRequest body) {
        return ApiResponse.ok(adminService.adjustBalance(operatorId(request), userId, body));
    }

    @RequiresPermissions("ops:user:verify")
    @PostMapping("/users/{userId}/verify")
    public ApiResponse<AdminUserDto> verifyUser(
            HttpServletRequest request,
            @PathVariable("userId") Long userId,
            @Valid @RequestBody VerifyUserRequest body) {
        return ApiResponse.ok(adminService.setUserVerified(operatorId(request), userId, body));
    }

    @RequiresPermissions("ops:recharge:list")
    @GetMapping("/recharges")
    public ApiResponse<PageResult<DisplayEnrichedDtos.UserEnriched<RechargeOrderDto>>> recharges(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "userId", required = false) Long userId,
            @RequestParam(name = "keyword", required = false) String keyword) {
        return ApiResponse.ok(display().enrichRecharges(adminService.listRecharges(operatorId(request), page, size, status, userId, keyword))); 
    }

    @RequiresPermissions("ops:recharge:edit")
    @PostMapping("/recharge/{orderId}/refund")
    public ApiResponse<DisplayEnrichedDtos.UserEnriched<RechargeOrderDto>> refundRecharge(
            HttpServletRequest request,
            @PathVariable("orderId") String orderId,
            @RequestBody(required = false) RechargeRefundRequest body) {
        String reason = body != null ? body.reason() : null;
        return ApiResponse.ok(display().enrichRecharge(adminService.refundRecharge(operatorId(request), orderId, reason)));
    }

    @RequiresPermissions("ops:order:refund")
    @PostMapping("/orders/{orderId}/refund")
    public ApiResponse<OrderRefundResultDto> refundOrder(
            HttpServletRequest request,
            @PathVariable("orderId") String orderId,
            @Valid @RequestBody OrderRefundRequest body) {
        return ApiResponse.ok(support.disputeService().refundByOperator(operatorId(request), orderId, body));
    }

    @RequiresPermissions("ops:order:remind")
    @PostMapping("/orders/{orderId}/remind")
    public ApiResponse<UnpaidOrderActionResultDto> remindUnpaidOrder(
            HttpServletRequest request,
            @PathVariable("orderId") String orderId) {
        return ApiResponse.ok(support.unpaidOrderService().remind(operatorId(request), orderId));
    }

    @RequiresPermissions("ops:order:cancel")
    @PostMapping("/orders/{orderId}/cancel")
    public ApiResponse<UnpaidOrderActionResultDto> cancelUnpaidOrder(
            HttpServletRequest request,
            @PathVariable("orderId") String orderId,
            @Valid @RequestBody CancelUnpaidOrderRequest body) {
        return ApiResponse.ok(support.unpaidOrderService().cancel(operatorId(request), orderId, body));
    }

    @RequiresPermissions(value = {"ops:order:remind", "ops:order:cancel", "ops:order:refund"},
            logical = RequiresPermissions.Logical.OR)
    @JsonView(OrderViews.Admin.class)
    @PostMapping("/orders/{orderId}/collect")
    public ApiResponse<DisplayEnrichedDtos.OrderEnriched> collectUnpaidOrder(
            HttpServletRequest request,
            @PathVariable("orderId") String orderId) {
        return ApiResponse.ok(display().enrichOrder(support.unpaidOrderService().collect(operatorId(request), orderId)));
    }

    // 采购角色建单/打印采购单与标签都要读商品目录，此前缺 ops:procurement:list ⇒ 打印页标签硬失败、采购单商品名全缺
    @RequiresPermissions(value = {"ops:sku:list", "ops:replenishment:list", "ops:warehouse:list", "ops:procurement:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/skus")
    public ApiResponse<PageResult<SkuCatalogDto>> skus(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "category", required = false) String category,
            // 类目字典标签：历史行把标签当键值存，筛选时与 category 一起命中（见 mapper.search）
            @RequestParam(name = "categoryLabel", required = false) String categoryLabel,
            @RequestParam(name = "operationScope", required = false) String operationScope,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            // asc/desc：按添加时间排序（商品管理列表）；不传保持 SKU 编号升序
            @RequestParam(name = "sortDir", required = false) String sortDir) {
        return ApiResponse.ok(adminService.listSkusPage(
                operatorId(request), q, status, category, categoryLabel, operationScope, page, size, sortDir));
    }

    /** 设备基础信息只读（履约角色设备下拉），按账号商户范围过滤。 */
    @RequiresPermissions(value = {"ops:device:list", "ops:device:ref"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/devices/ref")
    public ApiResponse<List<DeviceRefDto>> deviceRefs(HttpServletRequest request) {
        Long opId = operatorId(request);
        return ApiResponse.ok(support.cacheService().get(
                CacheNames.ADMIN_DEVICES_REF,
                String.valueOf(opId),
                CacheNames.TTL_MEDIUM_MS,
                () -> adminService.listDeviceRefs(opId)));
    }

    // MA-149：收窄成单码。`ops:sku:import` 在本仓**没有任何导入端点用它把关**（V106 只建了按钮码，
    // 三处注解里唯一下方条码查询是真生效的），而建/改商品的服务层 OpsCatalogAdminService 只认
    // ops:sku:edit ⇒ 这里的 OR 是死分支。刻意不把服务层放宽成「import 也能建改单个商品」：
    // 那是给一个按钮码扩写权限，无意图证据。
    @RequiresPermissions("ops:sku:edit")
    @PostMapping("/skus")
    public ApiResponse<SkuCatalogDto> createSku(
            HttpServletRequest request,
            @Valid @RequestBody UpsertSkuRequest body) {
        SkuCatalogDto created = adminService.createSku(operatorId(request), body);
        support.cacheService().evict(CacheNames.ADMIN_SKUS);
        return ApiResponse.ok(created);
    }

    // MA-149：同 createSku，收窄成 ops:sku:edit（服务层 updateSku 也只认这一个码）
    @RequiresPermissions("ops:sku:edit")
    @PutMapping("/skus/{skuId}")
    public ApiResponse<SkuCatalogDto> updateSku(
            HttpServletRequest request,
            @PathVariable("skuId") String skuId,
            @Valid @RequestBody UpsertSkuRequest body) {
        SkuCatalogDto updated = adminService.updateSku(operatorId(request), skuId, body);
        support.cacheService().evict(CacheNames.ADMIN_SKUS);
        return ApiResponse.ok(updated);
    }

    /** 商品召回：立即停售 + 对有库存柜生成回收任务（普通下架默认停补卖完为止，不走此路）。 */
    @RequiresPermissions("ops:sku:edit")
    @PostMapping("/skus/{skuId}/recall")
    public ApiResponse<Map<String, Object>> recallSku(
            HttpServletRequest request,
            @PathVariable("skuId") String skuId,
            @RequestBody(required = false) Map<String, Object> body) {
        Object reason = body == null ? null : body.get("reason");
        int tasks = adminService.recallSku(operatorId(request), skuId,
                reason == null ? null : String.valueOf(reason));
        support.cacheService().evict(CacheNames.ADMIN_SKUS);
        return ApiResponse.ok(Map.of("skuId", skuId, "recallTasks", tasks));
    }

    @RequiresPermissions("ops:sku:edit")
    @RateLimited(ApiRateLimitService.ACTION_UPLOAD)
    @PostMapping(value = "/skus/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FileAttachmentDto> uploadSkuImage(
            HttpServletRequest request,
            @RequestPart("file") MultipartFile file) {
        FileAttachmentDto dto = support.fileAttachmentService().uploadSkuImage(operatorId(request), file);
        auditService.appendLog(operatorId(request), "SKU_IMAGE_UPLOAD", "SKU_IMAGE",
                dto == null ? null : String.valueOf(dto.fileId()), "fileName=" + (dto == null ? null : dto.fileName()));
        return ApiResponse.ok(dto);
    }

    /** CB-025：按条码查编码中心注册库官方资料（聚合接口代理），商品建档自动带出名称/品牌/规格。 */
    // MA-149：这一处**刻意保留 OR** —— 它是纯读代理、服务层不再二次判码，OR 在这里是真生效的
    // （持 ops:sku:import 的建档/导入岗确实要查条码带出资料）。收窄它会真的打断该岗。
    @RequiresPermissions(value = {"ops:sku:edit", "ops:sku:import"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/skus/barcode-lookup")
    public ApiResponse<BarcodeLookupDto> barcodeLookup(@RequestParam("code") String code) {
        if (!barcodeLookupClient.isValidBarcode(code)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "条码须为 8/12/13/14 位纯数字");
        }
        return ApiResponse.ok(barcodeLookupClient.lookup(code));
    }

    @RequiresPermissions("ops:report:device")
    @GetMapping("/reports/devices")
    public ApiResponse<PageResult<AdminDeviceReportDto>> deviceReports(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "online", required = false) String online,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "sortDir", required = false) String sortDir) {
        return ApiResponse.ok(adminService.deviceReports(
                operatorId(request), page, size, keyword, online, deviceId, sortDir));
    }

    /** CB-018①：柜机×日营收序列（days 归一化档位 7/30/90；deviceId 可深链单台设备）。 */
    @RequiresPermissions("ops:report:device")
    @GetMapping("/reports/devices/daily-revenue")
    public ApiResponse<List<com.aicabinet.common.dto.AdminDeviceDailyRevenueDto>> deviceDailyRevenue(
            HttpServletRequest request,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "days", defaultValue = "7") int days) {
        return ApiResponse.ok(adminService.deviceDailyRevenue(operatorId(request), deviceId, days));
    }

    @RequiresPermissions("ops:audit:list")
    @GetMapping("/audit-logs")
    public ApiResponse<PageResult<AdminAuditLogDto>> auditLogs(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            // 审计流水默认最新在前（desc）；显式 sortDir=asc 才升序
            @RequestParam(name = "sortDir", defaultValue = "desc") String sortDir,
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "target", required = false) String target,
            @RequestParam(name = "mine", defaultValue = "false") boolean mine,
            @RequestParam(name = "operatorId", required = false) Long operatorFilterId,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "from", required = false) Instant from,
            @RequestParam(name = "to", required = false) Instant to) {
        boolean logIdAsc = "asc".equalsIgnoreCase(sortDir);
        return ApiResponse.ok(adminService.listAuditLogs(
                operatorId(request), page, size, logIdAsc, action, target, mine,
                operatorFilterId, keyword, from, to));
    }

    @RequiresPermissions(value = {"ops:audit:recent", "ops:audit:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/audit-logs/recent")
    public ApiResponse<List<AdminAuditLogDto>> recentAuditLogs(
            HttpServletRequest request,
            @RequestParam(name = "size", defaultValue = "10") int size,
            @RequestParam(name = "mine", defaultValue = "false") boolean mine) {
        return ApiResponse.ok(adminService.listRecentAuditLogs(operatorId(request), size, mine));
    }

    /** CB-021④ 敏感操作汇总报表：近 N 天按 action 聚合（只记录不处理，对齐思迅异常操作报表形态）。 */
    @RequiresPermissions("ops:audit:list")
    @GetMapping("/audit-logs/sensitive-summary")
    public ApiResponse<List<AdminAuditSensitiveSummaryDto>> sensitiveAuditSummary(
            HttpServletRequest request,
            @RequestParam(name = "days", defaultValue = "7") int days) {
        return ApiResponse.ok(adminService.sensitiveAuditSummary(operatorId(request), days));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }

    private static ResponseEntity<byte[]> csvAttachment(String filename, byte[] csv) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }
}
