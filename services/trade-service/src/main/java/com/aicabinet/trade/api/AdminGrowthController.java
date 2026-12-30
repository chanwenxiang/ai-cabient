package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.AdminManualNotificationRequest;
import com.aicabinet.common.dto.AdminUpdateNotificationRequest;
import com.aicabinet.common.dto.MemberLevelRuleDto;
import com.aicabinet.common.dto.MarketingRoiRowDto;
import com.aicabinet.common.dto.PlacementEffectRowDto;
import com.aicabinet.common.dto.NotificationDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.PlatformCouponCostLedgerDto;
import com.aicabinet.common.dto.PlatformCouponCostSummaryDto;
import com.aicabinet.common.dto.PointsRedeemItemDto;
import com.aicabinet.common.dto.SkuDelistReviewDto;
import com.aicabinet.common.dto.UserBehaviorSummaryDto;
import com.aicabinet.common.dto.UserRecallResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.NotificationService;
import com.aicabinet.trade.service.MemberLevelAdminService;
import com.aicabinet.trade.service.UserRecallService;
import com.aicabinet.trade.service.MarketingRoiService;
import com.aicabinet.trade.service.PlatformCouponCostLedgerService;
import com.aicabinet.trade.service.PointsRedeemService;
import com.aicabinet.trade.service.SkuDelistReviewService;
import com.aicabinet.trade.service.UserBehaviorAnalyticsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/admin/growth")
public class AdminGrowthController {

    private final PointsRedeemService pointsRedeemService;
    private final SkuDelistReviewService skuReviewService;
    private final UserBehaviorAnalyticsService userBehaviorAnalyticsService;
    private final NotificationService notificationService;
    private final MemberLevelAdminService memberLevelAdminService;
    private final UserRecallService userRecallService;
    private final MarketingRoiService marketingRoiService;
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;

    /** V621 路C 报表服务（可选 setter 注入，避免改构造器签名打挂测试桩）。 */
    private com.aicabinet.trade.service.PointsLiabilityService pointsLiabilityService;
    private com.aicabinet.trade.service.GrowthCostLedgerService growthCostLedgerService;
    private com.aicabinet.trade.service.FunnelReportService funnelReportService;
    private com.aicabinet.trade.service.RecallExperimentService recallExperimentService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsLiabilityService(
            com.aicabinet.trade.service.PointsLiabilityService pointsLiabilityService) {
        this.pointsLiabilityService = pointsLiabilityService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGrowthCostLedgerService(
            com.aicabinet.trade.service.GrowthCostLedgerService growthCostLedgerService) {
        this.growthCostLedgerService = growthCostLedgerService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFunnelReportService(
            com.aicabinet.trade.service.FunnelReportService funnelReportService) {
        this.funnelReportService = funnelReportService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecallExperimentService(
            com.aicabinet.trade.service.RecallExperimentService recallExperimentService) {
        this.recallExperimentService = recallExperimentService;
    }

    /** 数据范围闸（V621 报表）：可选 setter 注入避免改构造器打挂测试桩。 */
    private com.aicabinet.trade.service.MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantScopeService(
            com.aicabinet.trade.service.MerchantScopeService merchantScopeService) {
        this.merchantScopeService = merchantScopeService;
    }

    public AdminGrowthController(PointsRedeemService pointsRedeemService,
                                 SkuDelistReviewService skuReviewService,
                                 UserBehaviorAnalyticsService userBehaviorAnalyticsService,
                                 NotificationService notificationService,
                                 MemberLevelAdminService memberLevelAdminService,
                                 UserRecallService userRecallService,
                                 MarketingRoiService marketingRoiService,
                                 PlatformCouponCostLedgerService platformCouponCostLedgerService) {
        this.pointsRedeemService = pointsRedeemService;
        this.skuReviewService = skuReviewService;
        this.userBehaviorAnalyticsService = userBehaviorAnalyticsService;
        this.notificationService = notificationService;
        this.memberLevelAdminService = memberLevelAdminService;
        this.userRecallService = userRecallService;
        this.marketingRoiService = marketingRoiService;
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
    }

    // ---------- 积分兑换管理 ----------

    @RequiresPermissions("ops:points:list")
    @GetMapping("/points-redeem")
    public ApiResponse<List<PointsRedeemItemDto>> redeemItems() {
        return ApiResponse.ok(pointsRedeemService.adminList());
    }

    @RequiresPermissions("ops:points:edit")
    @PutMapping("/points-redeem")
    public ApiResponse<PointsRedeemItemDto> upsertRedeemItem(
            HttpServletRequest request,
            @RequestBody PointsRedeemItemDto body) {
        return ApiResponse.ok(pointsRedeemService.adminUpsert(operatorId(request), body));
    }

    @RequiresPermissions("ops:points:edit")
    @PostMapping("/points-redeem/{itemId}/status")
    public ApiResponse<PointsRedeemItemDto> setRedeemItemStatus(
            HttpServletRequest request,
            @PathVariable Long itemId,
            @RequestBody Map<String, String> body) {
        // status 缺失不得默认 INACTIVE 静默下架：传 null 由服务层 400 明示
        return ApiResponse.ok(pointsRedeemService.adminSetStatus(
                operatorId(request), itemId, body == null ? null : body.get("status")));
    }

    // ---------- 选品诊断 ----------

    @RequiresPermissions("ops:sku-review:list")
    @GetMapping("/sku-review")
    public ApiResponse<PageResult<SkuDelistReviewDto>> skuReviews(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(name = "q", required = false) String q) {
        return ApiResponse.ok(skuReviewService.listPage(page, size, status, q));
    }

    // 运行诊断会整批写评审行（且定时任务同入口），属写操作：只读 list 码不得触发
    @RequiresPermissions("ops:sku-review:edit")
    @PostMapping("/sku-review/run")
    public ApiResponse<List<SkuDelistReviewDto>> runSkuReview(
            HttpServletRequest request,
            @RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(skuReviewService.runReview(operatorId(request), days));
    }

    @RequiresPermissions("ops:sku-review:edit")
    @PostMapping("/sku-review/{skuId}/decide")
    public ApiResponse<SkuDelistReviewDto> decideSku(
            HttpServletRequest request,
            @PathVariable String skuId,
            @RequestBody(required = false) Map<String, String> body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        // body 可空（无请求体）：此前直接 body.get 抛 NPE 变 500，应走服务层动作校验回 400
        Map<String, String> safeBody = body == null ? Map.of() : body;
        return ApiResponse.ok(skuReviewService.decide(
                skuId,
                safeBody.get("action"),
                safeBody.get("reason"),
                safeBody.get("replaceSkuId"),
                operatorId));
    }

    // ---------- 用户分析 ----------

    @RequiresPermissions("ops:user-analysis:view")
    @GetMapping("/user-analysis")
    public ApiResponse<UserBehaviorSummaryDto> userAnalysis(
            @RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(userBehaviorAnalyticsService.summary(days));
    }

    @RequiresPermissions(value = {"ops:user-analysis:view", "ops:coupon:create"}, logical = RequiresPermissions.Logical.AND)
    @PostMapping("/user-recall")
    public ApiResponse<UserRecallResult> userRecall(HttpServletRequest request,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        Long couponDefId;
        Integer days;
        List<Long> userIds;
        try {
            couponDefId = body.get("couponDefId") == null
                    ? null
                    : Long.valueOf(String.valueOf(body.get("couponDefId")));
            days = body.get("days") == null
                    ? null
                    : Integer.valueOf(String.valueOf(body.get("days")));
            // userIds 传了却不是数组时绝不能回落成「全部沉睡用户」全量发券
            if (body.get("userIds") != null && !(body.get("userIds") instanceof List<?>)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userIds 必须是数组");
            }
            userIds = body.get("userIds") instanceof List<?> list
                    ? list.stream().map(String::valueOf).map(Long::valueOf).toList()
                    : null;
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "couponDefId/days/userIds 存在非法数值");
        }
        Object requestId = body.get("requestId");
        return ApiResponse.ok(userRecallService.recall(operatorId(request),
                requestId instanceof String s ? s : null, couponDefId, days, userIds));
    }

    // ---------- 营销活动效果分析 ----------

    @RequiresPermissions("ops:marketing-roi:view")
    @GetMapping("/marketing-roi")
    public ApiResponse<List<MarketingRoiRowDto>> marketingRoi(
            @RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(marketingRoiService.list(days));
    }

    /**
     * 活动位效果（批次 T）：按「展示位 × 主体」分桶，含人均与单用户峰值。
     * 复用 ops:marketing-roi:view——它就是同一张报表的读权限，不另立新码。
     */
    @RequiresPermissions("ops:marketing-roi:view")
    @GetMapping("/marketing-roi/placements")
    public ApiResponse<List<PlacementEffectRowDto>> marketingPlacementEffects(
            @RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(marketingRoiService.placements(days));
    }

    /**
     * 平台券成本报表（N-002）：复用 ops:marketing-roi:view 读权限——同一张营销报表族，
     * 只读台账（自营柜机平台券订单），不改分账/月结。
     */
    @RequiresPermissions("ops:marketing-roi:view")
    @GetMapping("/marketing-roi/coupon-cost/summary")
    public ApiResponse<PlatformCouponCostSummaryDto> couponCostSummary(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.ok(platformCouponCostLedgerService.summary(from, to));
    }

    /**
     * 平台券成本台账明细（N-002），按发生时间倒序分页；复用 ops:marketing-roi:view。
     */
    @RequiresPermissions("ops:marketing-roi:view")
    @GetMapping("/marketing-roi/coupon-cost/ledger")
    public ApiResponse<PageResult<PlatformCouponCostLedgerDto>> couponCostLedger(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(platformCouponCostLedgerService.ledger(from, to, page, size));
    }

    // ---------- 消息记录 ----------

    @RequiresPermissions("ops:notify:list")
    @GetMapping("/notifications")
    public ApiResponse<PageResult<NotificationDto>> notifications(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String audience,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(notificationService.adminPage(page, size, q, audience, channel, status));
    }

    @RequiresPermissions("ops:notify:send")
    @PostMapping("/notifications/send")
    public ApiResponse<NotificationDto> sendNotification(
            HttpServletRequest request,
            @Valid @RequestBody AdminManualNotificationRequest body) {
        return ApiResponse.ok(notificationService.sendManual(operatorId(request), body));
    }

    @RequiresPermissions("ops:notify:edit")
    @PutMapping("/notifications/{id}")
    public ApiResponse<NotificationDto> updateNotification(
            HttpServletRequest request,
            @PathVariable Long id,
            @Valid @RequestBody AdminUpdateNotificationRequest body) {
        return ApiResponse.ok(notificationService.updateManual(operatorId(request), id, body));
    }

    @RequiresPermissions("ops:notify:delete")
    @DeleteMapping("/notifications/{id}")
    public ApiResponse<Void> deleteNotification(
            HttpServletRequest request,
            @PathVariable Long id) {
        notificationService.deleteManual(operatorId(request), id);
        return ApiResponse.ok(null);
    }

    /** 投递失败重试：回置 outbox 重投（权限同发送）。 */
    @RequiresPermissions("ops:notify:send")
    @PostMapping("/notifications/{id}/retry")
    public ApiResponse<NotificationDto> retryNotification(
            HttpServletRequest request,
            @PathVariable Long id) {
        return ApiResponse.ok(notificationService.retryFailed(operatorId(request), id));
    }

    /** 投递失败关闭：确认不再投递（权限同编辑），原因可选进审计。 */
    @RequiresPermissions("ops:notify:edit")
    @PostMapping("/notifications/{id}/close")
    public ApiResponse<NotificationDto> closeNotification(
            HttpServletRequest request,
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        return ApiResponse.ok(notificationService.closeFailed(operatorId(request), id, reason));
    }

    @RequiresPermissions("ops:notify:delete")
    @PostMapping("/notifications/batch-delete")
    public ApiResponse<Map<String, Integer>> batchDeleteNotifications(
            HttpServletRequest request,
            @RequestBody Map<String, List<Long>> body) {
        List<Long> ids = body == null ? List.of() : body.getOrDefault("ids", List.of());
        int deleted = notificationService.deleteManualBatch(operatorId(request), ids);
        return ApiResponse.ok(Map.of("deleted", deleted));
    }

    // ---------- 会员等级规则 ----------

    @RequiresPermissions("ops:member-level:list")
    @GetMapping("/member-levels")
    public ApiResponse<List<MemberLevelRuleDto>> memberLevels() {
        return ApiResponse.ok(memberLevelAdminService.list());
    }

    @RequiresPermissions("ops:member-level:edit")
    @PostMapping("/member-levels")
    public ApiResponse<MemberLevelRuleDto> createMemberLevel(
            HttpServletRequest request,
            @RequestBody MemberLevelRuleDto body) {
        return ApiResponse.ok(memberLevelAdminService.create(operatorId(request), body));
    }

    @RequiresPermissions("ops:member-level:edit")
    @PutMapping("/member-levels")
    public ApiResponse<MemberLevelRuleDto> updateMemberLevel(
            HttpServletRequest request,
            @RequestBody MemberLevelRuleDto body) {
        return ApiResponse.ok(memberLevelAdminService.update(operatorId(request), body));
    }

    @RequiresPermissions("ops:member-level:edit")
    @PostMapping("/member-levels/{id}/status")
    public ApiResponse<MemberLevelRuleDto> setMemberLevelStatus(
            HttpServletRequest request,
            @PathVariable Long id,
            @RequestBody Map<String, String> body) {
        // status 缺失不得默认 INACTIVE 静默停用等级：传 null 由服务层 400 明示
        return ApiResponse.ok(memberLevelAdminService.setStatus(
                operatorId(request), id, body == null ? null : body.get("status")));
    }

    // ---------- V621 路C：积分负债 / 增长台账 / 漏斗 / 召回对照 ----------

    /** 积分负债报表：总负债/面值估算/到期分布/预计核销/待扣。复用积分读权限。 */
    @RequiresPermissions("ops:points:list")
    @GetMapping("/points-liability")
    public ApiResponse<Map<String, Object>> pointsLiability() {
        return ApiResponse.ok(pointsLiabilityService.liabilityReport());
    }

    /** 增长成本月账单拆分（商户×来源，平台/商户承担分）。复用营销报表读权限。 */
    @RequiresPermissions("ops:marketing-roi:view")
    @GetMapping("/growth-cost/monthly-bill")
    public ApiResponse<List<Map<String, Object>>> growthCostMonthlyBill(
            HttpServletRequest request,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String month) {
        // 范围闸：merchantId 在查询串（拦截器看不见），显式校验当前运营可访问该商户（越权 403；未传且非全局账号 fail-closed）
        Long operatorId = operatorId(request);
        if (merchantScopeService != null) {
            merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        }
        java.time.YearMonth ym = month == null || month.isBlank() ? null
                : java.time.YearMonth.parse(month.trim());
        return ApiResponse.ok(growthCostLedgerService.monthlyBillSplit(merchantId, ym));
    }

    /** 首单漏斗：注册→扫码/开门→首单→7/30天二单，按 day/device/merchant 拆。 */
    @RequiresPermissions("ops:user-analysis:view")
    @GetMapping("/funnel")
    public ApiResponse<List<Map<String, Object>>> funnel(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "day") String groupBy) {
        return ApiResponse.ok(funnelReportService.funnel(from, to, groupBy));
    }

    /** 召回批次汇总（治疗/对照/冷却/发券计数）。 */
    @RequiresPermissions("ops:user-analysis:view")
    @GetMapping("/recall-batches/{batchId}")
    public ApiResponse<Map<String, Object>> recallBatch(@PathVariable Long batchId) {
        return ApiResponse.ok(recallExperimentService.batchSummary(batchId));
    }

    /** 召回批次列表（报表页入口；此前无从知道有哪些批次）。 */
    @RequiresPermissions("ops:user-analysis:view")
    @GetMapping("/recall-batches")
    public ApiResponse<PageResult<Map<String, Object>>> recallBatches(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(recallExperimentService.listBatches(q, page, size));
    }

    /** 召回目标明细（治疗/对照/冷却逐人行）。 */
    @RequiresPermissions("ops:user-analysis:view")
    @GetMapping("/recall-batches/{batchId}/targets")
    public ApiResponse<PageResult<Map<String, Object>>> recallBatchTargets(
            @PathVariable Long batchId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String groupType,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(recallExperimentService.listTargets(
                batchId, status, groupType, q, page, size));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
