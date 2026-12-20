package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.util.YuanFen;
import org.springframework.scheduling.annotation.Scheduled;

import java.math.BigDecimal;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.mapper.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class CouponService {
    private static final String COUPON_EXPIRE = "coupon-expire";
    private static final String LITERAL = "优惠券定义不存在";

    private static final Logger log = LoggerFactory.getLogger(CouponService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int COUPON_CODE_LENGTH = 12;

    /** P3-6：券有效期的「天」按业务时区的自然日算，与对账/看板同口径（本工程惯例）。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** MA-028：券名里的「满 N」门槛承诺（N 允许小数，如「满 99.9 减 10 券」）。 */
    private static final java.util.regex.Pattern COUPON_NAME_THRESHOLD_PATTERN =
            java.util.regex.Pattern.compile("满\\s*(\\d+(?:\\.\\d+)?)\\s*(?:元|块)?\\s*减");

    private final ScheduledTaskService taskService;
    private final CouponDefinitionMapper definitionRepository;
    private final UserCouponMapper userCouponRepository;
    private final UserInfoMapper userInfoRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final DistributedLockService distributedLockService;
    private final PromotionService promotionService;
    /** V319：范围判定需要柜机所属商户。 */
    private final DeviceInfoMapper deviceInfoMapper;
    /** CB-106：线长范围校验与当前柜机绑定解析。 */
    private final MarketingLineScopeService lineScopeService;
    /** MA-082：券定义/发券是**直接占用活动预算**的写面，此前全类零留痕。 */
    private final AdminAuditService auditService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final CouponService self;

    @org.springframework.beans.factory.annotation.Autowired
    public CouponService(ScheduledTaskService taskService,
                         CouponDefinitionMapper definitionRepository,
                         UserCouponMapper userCouponRepository,
                         UserInfoMapper userInfoRepository,
                         CabinetOrderMapper orderRepository,
                         CabinetOrderLineMapper orderLineRepository,
                         DistributedLockService distributedLockService,
                         PromotionService promotionService,
                         DeviceInfoMapper deviceInfoMapper,
                         MarketingLineScopeService lineScopeService,
                         AdminAuditService auditService,
                         @Lazy CouponService self) {
        this.taskService = taskService;
        this.definitionRepository = definitionRepository;
        this.userCouponRepository = userCouponRepository;
        this.userInfoRepository = userInfoRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.distributedLockService = distributedLockService;
        this.promotionService = promotionService;
        // 🔴 V319：范围判定需要「柜机 → 商户」映射（scope_type=MERCHANT 时比对）。
        //    复用既有 mapper，不另建服务。
        this.deviceInfoMapper = deviceInfoMapper;
        this.lineScopeService = lineScopeService;
        this.auditService = auditService;
        this.self = self;
    }

    /** 旧测试装配入口；线长范围必须使用带 {@link MarketingLineScopeService} 的完整构造器。 */
    public CouponService(ScheduledTaskService taskService,
                         CouponDefinitionMapper definitionRepository,
                         UserCouponMapper userCouponRepository,
                         UserInfoMapper userInfoRepository,
                         CabinetOrderMapper orderRepository,
                         CabinetOrderLineMapper orderLineRepository,
                         DistributedLockService distributedLockService,
                         PromotionService promotionService,
                         DeviceInfoMapper deviceInfoMapper,
                         AdminAuditService auditService,
                         @Lazy CouponService self) {
        this(taskService, definitionRepository, userCouponRepository, userInfoRepository,
                orderRepository, orderLineRepository, distributedLockService, promotionService,
                deviceInfoMapper, null, auditService, self);
    }

    // ── 优惠券定义管理 ─────────────────────────────────

    @Transactional
    public CouponDefinitionDto createDefinition(Long operatorId, CreateCouponRequest request) {
        // CONCURRENCY: 仅新增一张独立券定义（单次 INSERT，不改既有券/余额）；范围只读校验，重复提交产生独立定义不产生资金增量。
        validateDefinitionRequest(
                request.couponName(),
                request.couponType(),
                request.denominationCents(),
                request.minSpendCents(),
                request.discountPercent(),
                request.validityDays(),
                request.maxIssueCount());
        CouponDefinition def = new CouponDefinition();
        def.setCouponName(request.couponName().trim());
        def.setCouponType(request.couponType().trim());
        applyDefinitionAmounts(
                def,
                request.couponType(),
                request.denominationCents(),
                request.minSpendCents(),
                request.discountPercent());
        def.setValidityDays(request.validityDays());
        def.setMaxIssueCount(Math.max(0, request.maxIssueCount()));
        def.setDescription(request.description());
        applyActivityId(def, request.activityId());
        applyScope(def, request.scopeType(), request.scopeMerchantId(), request.scopeDeviceIds(),
                request.scopeManagerIds());
        def.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
        definitionRepository.save(def);
        log.info("coupon definition created id={} name={} activityId={}",
                def.getCouponDefId(), def.getCouponName(), def.getActivityId());
        // MA-082：券模板即预算载体（面额/限发数），建券此前零留痕
        auditService.appendLog(operatorId, "COUPON_DEF_CREATE", "COUPON_DEF",
                String.valueOf(def.getCouponDefId()),
                "name=" + def.getCouponName() + ",type=" + def.getCouponType()
                        + ",activityId=" + def.getActivityId() + ",maxIssue=" + def.getMaxIssueCount());
        return toDefDto(def);
    }

    @Transactional
    public CouponDefinitionDto updateDefinition(Long operatorId, Long couponDefId, UpdateCouponRequest request) {
        // CONCURRENCY: 券定义行 FOR UPDATE，串行化编辑与 issueToUser（同锁定义行）避免陈旧 issuedCount/范围覆盖。
        CouponDefinition def = definitionRepository.findByIdForUpdate(couponDefId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        validateDefinitionRequest(
                request.couponName(),
                request.couponType(),
                request.denominationCents(),
                request.minSpendCents(),
                request.discountPercent(),
                request.validityDays(),
                request.maxIssueCount());
        def.setCouponName(request.couponName().trim());
        def.setCouponType(request.couponType().trim());
        applyDefinitionAmounts(
                def,
                request.couponType(),
                request.denominationCents(),
                request.minSpendCents(),
                request.discountPercent());
        def.setValidityDays(request.validityDays());
        def.setMaxIssueCount(Math.max(0, request.maxIssueCount()));
        def.setDescription(request.description());
        applyActivityId(def, request.activityId());
        applyScope(def, request.scopeType(), request.scopeMerchantId(), request.scopeDeviceIds(),
                request.scopeManagerIds());
        definitionRepository.save(def);
        // R2-E2：save=updateById 跳过 null ⇒ 券型切换/活动解绑的清空不落库（旧 discount_percent 仍在
        // 定义 DTO 里、旧 activity_id 仍吃预算记账）。显式 UPDATE 收口这两列。
        definitionRepository.writeNullableColumns(
                def.getCouponDefId(), def.getDiscountPercent(), def.getActivityId());
        definitionRepository.writeScopeColumns(def.getCouponDefId(), def.getScopeMerchantId(),
                def.getScopeDeviceIds(), def.getScopeManagerIds());
        log.info("coupon definition updated id={} name={}", def.getCouponDefId(), def.getCouponName());
        auditService.appendLog(operatorId, "COUPON_DEF_UPDATE", "COUPON_DEF",
                String.valueOf(def.getCouponDefId()),
                "name=" + def.getCouponName() + ",type=" + def.getCouponType()
                        + ",activityId=" + def.getActivityId());
        return toDefDto(def);
    }

    /**
     * 🔴 R19-21（2026-11-12）：此处原有 {@code listDefinitions()} / {@code listActiveDefinitions()}
     * 两个 {@code findAll()} 全表方法，**零调用方**（管理端走下面的分页版本）——已删。
     *
     * <p>留着比删掉危险：它俩是「无上限查全表」的现成入口，任何人图省事接一个运营端点/周报任务，
     * 就会在券定义涨到几千条时把整表读进内存（本仓已因「取数上限 + 内存过滤」出过 B13 类缺陷）。
     * 需要全量时请显式写用途（导出/对账）并自带游标或上限，不要复活这两个名字。
     */
    public PageResult<CouponDefinitionDto> listDefinitionsPage(String q, String status, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = definitionRepository.searchPage(q, status, p, s);
        List<CouponDefinitionDto> items = result.getRecords().stream().map(this::toDefDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional
    public CouponDefinitionDto setDefinitionStatus(Long operatorId, Long couponDefId, String status) {
        String normalized = status == null ? "" : status.trim().toUpperCase();
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(normalized) && !"INACTIVE".equals(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "状态仅支持 ACTIVE 或 INACTIVE");
        }
        CouponDefinition def = definitionRepository.findById(couponDefId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        def.setStatus(normalized);
        definitionRepository.save(def);
        log.info("coupon definition status id={} status={}", couponDefId, normalized);
        // MA-082：上下架券模板 = 停/启用一条真实资金抵扣通道
        auditService.appendLog(operatorId, "COUPON_DEF_STATUS", "COUPON_DEF",
                String.valueOf(couponDefId), "status=" + normalized);
        return toDefDto(def);
    }

    // ── 发券 ────────────────────────────────────────────

    @Transactional
    public CouponDto issueToUser(Long operatorId, Long userId, Long couponDefId) {
        return issueToUser(operatorId, userId, couponDefId, null);
    }

    /**
     * WA-052：带 {@code sourceRef}（发券来源幂等引用，V535）的系统发券。
     *
     * <p>{@code sourceRef} 非空时走幂等口径：</p>
     * <ol>
     *   <li>发券前按 (userId, sourceRef) 查重（锁内、预算预留之前）——命中直接返回已有券，
     *       不再新增（外部回滚丢失标记后的重放走这条）；</li>
     *   <li>INSERT 用 {@code ON CONFLICT DO NOTHING}（局部唯一索引
     *       {@code uk_user_coupon_user_source_ref}）兜底并发竞态——撞索引时回查已有券返回，
     *       并释放本次已预留的活动预算，不报错不重复占用。</li>
     * </ol>
     * {@code sourceRef} 为 null 时与原三参版本行为完全一致。
     */
    @Transactional
    public CouponDto issueToUser(Long operatorId, Long userId, Long couponDefId, String sourceRef) {
        String lockKey = "coupon:issue:" + couponDefId;
        if (!distributedLockService.tryLock(lockKey, 30, 3)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "发券繁忙，请稍后重试");
        }
        try {
            CouponDefinition def = definitionRepository.findByIdForUpdate(couponDefId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(def.getStatus())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "优惠券已停用");
            }
            // WA-052：幂等查重必须在预算/计数动作之前——已拿过券就不该再占用任何资源
            if (sourceRef != null) {
                var existing = userCouponRepository.findByUserIdAndSourceRef(userId, sourceRef);
                if (existing.isPresent()) {
                    log.info("coupon dedupe hit userId={} sourceRef={} couponId={}",
                            userId, sourceRef, existing.get().getCouponId());
                    return toDto(existing.get(), def);
                }
            }
            if (def.getMaxIssueCount() > 0 && userCouponRepository.countByCouponDefId(couponDefId) >= def.getMaxIssueCount()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已发完");
            }
            if (def.getActivityId() != null) {
                promotionService.reserveBudgetOnClaim(
                        def.getActivityId(), PromotionService.budgetReserveCents(def));
            }
            userInfoRepository.findById(userId)
                    // 2026-12-15 审查 P2：批量发券是全成或全回滚（同一事务），失败时必须能回答
                    // 「是哪个用户 ID 有问题」，否则运营只能对着几十个 ID 逐个猜。
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在: " + userId));

            UserCoupon uc = new UserCoupon();
            uc.setUserId(userId);
            uc.setCouponDefId(couponDefId);
            uc.setCouponCode(generateCouponCode());
            // P3-6（2026-11-12）：有效期按「发放当日 + N 天」的**日末**算，不按发放时刻加 N×24h。
            // 原写法 validityDays=1 在 20:00 发放 ⇒ 次日 20:00 就失效，用户以为「明天还有一天」，
            // 上午还能用、下午突然用不了（P3-6 报的「到期当天少用近一天」）。
            uc.setExpireAt(expireAtEndOfDay(def.getValidityDays()));
            uc.setStatus(CabinetConstants.COUPON_STATUS_UNUSED);
            uc.setSourceRef(sourceRef);
            if (sourceRef != null) {
                int rows = userCouponRepository.insertWithSourceRefIgnoreConflict(uc);
                if (rows == 0) {
                    // WA-052：并发兜底——预查与插入之间别人已插入同 (user_id, sourceRef)。
                    // 本次预算预留落空要释放；回查已有券原样返回，不报错。
                    releasePromotionBudgetIfAny(def, PromotionService.budgetReserveCents(def));
                    UserCoupon winner = userCouponRepository.findByUserIdAndSourceRef(userId, sourceRef)
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "发券繁忙，请稍后重试"));
                    log.info("coupon insert conflict resolved userId={} sourceRef={} couponId={}",
                            userId, sourceRef, winner.getCouponId());
                    return toDto(winner, def);
                }
            } else {
                userCouponRepository.save(uc);
            }

            long issued = userCouponRepository.countByCouponDefId(couponDefId);
            def.setIssuedCount((int) issued);
            definitionRepository.save(def);

            log.info("coupon issued userId={} couponId={} code={}", userId, uc.getCouponId(), uc.getCouponCode());
            // MA-082：发券即按面额占用活动预算（reserveBudgetOnClaim 在上方），必须能回答「谁发的」
            auditService.appendLog(operatorId, "COUPON_ISSUE", "USER_COUPON",
                    String.valueOf(uc.getCouponId()),
                    "userId=" + userId + ",couponDefId=" + couponDefId
                            + (operatorId == null ? ",by=system" : ""));
            return toDto(uc, def);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    @Transactional
    public List<CouponDto> batchIssue(Long operatorId, Long couponDefId, List<Long> userIds) {
        return userIds.stream().map(uid -> self.issueToUser(operatorId, uid, couponDefId)).toList();
    }

    /**
     * 系统发券（积分兑换/召回等无运营操作者的路径）：operatorId 记 null，
     * 审计里如实标 by=system，不伪装成运营动作。
     */
    @Transactional
    public CouponDto issueToUser(Long userId, Long couponDefId) {
        return self.issueToUser(null, userId, couponDefId);
    }

    /**
     * 按发券来源幂等引用查**已发出**的券（WA-052 同一套 {@code source_ref} 口径）。
     *
     * <p>供调用方在「会产生副作用的动作之前」做幂等预检 —— 典型是积分兑换：同一意图
     * （{@code (userId, itemId, idempotencyKey)}）已兑过就直接返回那张券，
     * 不再扣积分 / 不再占库存 / 不再发券（2026-12-10 审查 P2）。
     *
     * <p>不持锁、不改状态；真正的并发兜底仍是发券侧的
     * {@code uk_user_coupon_user_source_ref} + {@code ON CONFLICT DO NOTHING}。
     */
    @Transactional(readOnly = true)
    public Optional<CouponDto> findIssuedBySourceRef(Long userId, String sourceRef) {
        if (userId == null || sourceRef == null || sourceRef.isBlank()) {
            return Optional.empty();
        }
        return userCouponRepository.findByUserIdAndSourceRef(userId, sourceRef)
                .map(uc -> toDto(uc, definitionRepository.findById(uc.getCouponDefId()).orElse(null)));
    }

    // ── 用户查询 ────────────────────────────────────────

    /**
     * 单次「我的券」列表的有界上限（2026-12-10 §21/§24）。
     *
     * <p>原先无上限：券多的用户每次切页签都是整库拉取（DB 读 + 载荷 + 渲染三头放大）。
     * 200 是「够用且有界」的折中；前端在条数达到上限时明示「仅显示最近 200 张」。
     */
    public static final int LIST_MAX = 200;

    public List<CouponDto> listUserCoupons(Long userId, String statusFilter) {
        boolean hasFilter = statusFilter != null && !statusFilter.isBlank();
        Instant now = Instant.now();
        List<UserCoupon> coupons;
        if (!hasFilter) {
            coupons = userCouponRepository.findByUserIdOrderByCreatedAtDesc(userId, LIST_MAX);
        } else if (CabinetConstants.COUPON_STATUS_EXPIRED.equalsIgnoreCase(statusFilter)) {
            // MA-026 补齐（2026-12-10 §21/§24）：库里 status 只在日批或真正用券时翻成 EXPIRED，
            // 批没跑时已过期的券仍停在 UNUSED ⇒ 只按库内 EXPIRED 取会漏掉它们。
            // 取「库内 EXPIRED ∪ 库内 UNUSED」，再由下面的 effectiveStatus 过滤收敛。
            coupons = userCouponRepository.findByUserIdAndStatusInOrderByExpireAtDesc(userId,
                    List.of(CabinetConstants.COUPON_STATUS_UNUSED, CabinetConstants.COUPON_STATUS_EXPIRED),
                    LIST_MAX);
        } else {
            coupons = userCouponRepository.findByUserIdAndStatusOrderByCreatedAtDesc(userId, statusFilter, LIST_MAX);
        }
        Map<Long, CouponDefinition> defs = loadDefinitionsByIds(
                coupons.stream().map(UserCoupon::getCouponDefId).toList());
        // MA-026：按「有效状态」再筛一次——库里 UNUSED 但已过 expire_at 的券（日批没跑时会出现）
        // 不该出现在「未使用」页签里，也不该被前端当成可用券提供「设为优先使用」。
        return coupons.stream()
                .map(uc -> toDto(uc, defs.get(uc.getCouponDefId()), now))
                .filter(dto -> !hasFilter || statusFilter.equalsIgnoreCase(dto.status()))
                .toList();
    }

    public long countAvailable(Long userId) {
        return userCouponRepository.countUnusedNotExpired(userId, Instant.now());
    }

    // ── 核销 ────────────────────────────────────────────

    /**
     * 手动核销。§04#1（2026-12-06，清单「事务先开、锁后取」/ 自身规则 MA-276「锁必须在事务之外」）：
     * 本方法**刻意不带** {@code @Transactional}。旧形态是「事务包住锁」：事务先开、
     * {@code runWithCouponUseLock} 在事务内取锁，解锁发生在提交前 ⇒ 并发持有者在锁失效窗口
     * 读不到未提交的 USED 改写/预算核减。修法对齐 {@code SiteRentBillService}（§10#70）范式：
     * 锁最外层，事务体经 {@code self} 代理进 {@link #doUseCouponTx}。
     */
    public CouponDto useCoupon(Long userId, Long couponId, String orderId, String deviceId) {
        return runWithCouponUseLock(couponId,
                () -> self.doUseCouponTx(userId, couponId, orderId, deviceId));
    }

    /** §04#1：核销事务体。必须经 {@code self.} 调用才走代理——同类直调 {@code @Transactional} 失效。 */
    @Transactional
    public CouponDto doUseCouponTx(Long userId, Long couponId, String orderId, String deviceId) {
        return doUseCoupon(userId, couponId, orderId, deviceId);
    }

    private CouponDto doUseCoupon(Long userId, Long couponId, String orderId, String deviceId) {
        // CONCURRENCY: 外层 useCoupon 经 runWithCouponUseLock 持显式锁；券与订单均在 require* 内 findByIdForUpdate 串行核销。
        UserCoupon uc = requireValidUserCoupon(userId, couponId);
        CabinetOrder order = requireOrderEligibleForCoupon(userId, orderId, couponId);
        CouponDefinition def = definitionRepository.findById(uc.getCouponDefId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        // M23：手动核销同样校验券定义状态（与自动选券 evaluateCoupon 对齐）
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(def.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "优惠券已停用");
        }
        // AU-110：范围唯一生效点在 evaluateCoupon（自动选券），手动核销曾整体旁路它。
        // 以订单设备为范围上下文：body deviceId 只是核销记录字段，不参与判定，
        // 否则「传个范围内容设备号」即可绕过（与既有 useCoupon 订单无设备的语义兼容）。
        String scopeDeviceId = order.getDeviceId();
        if (!withinScope(def, scopeDeviceId, scopeDeviceId == null ? null : merchantIdOf(scopeDeviceId),
                () -> lineManagerIdsOf(scopeDeviceId))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "优惠券不适用于该订单设备/商户/线长范围");
        }
        int discount = requireApplicableDiscount(def, order);
        int subtotal = resolveOrderLineSubtotal(order);

        uc.setStatus("USED");
        uc.setUsedAt(Instant.now());
        uc.setOrderId(order.getOrderId());
        uc.setDeviceId(deviceId != null && !deviceId.isBlank() ? deviceId : order.getDeviceId());
        uc.setDiscountCents(discount);
        userCouponRepository.save(uc);

        reconcilePromotionBudgetOnUse(def, discount);

        order.setCouponId(uc.getCouponId());
        order.setCouponDiscountCents(discount);
        order.setTotalAmountCents(Math.max(0, subtotal - discount));
        orderRepository.save(order);

        log.info("coupon used userId={} couponId={} order={} discount={}", userId, couponId, orderId, discount);
        return toDto(uc, def);
    }

    private UserCoupon requireValidUserCoupon(Long userId, Long couponId) {
        UserCoupon uc = userCouponRepository.findByIdForUpdate(couponId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "优惠券不存在"));
        if (!uc.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权使用该优惠券");
        }
        if (!CabinetConstants.COUPON_STATUS_UNUSED.equals(uc.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已使用或已过期");
        }
        if (uc.getExpireAt().isBefore(Instant.now())) {
            // R6-H2：事务随 CONFLICT 回滚，save(EXPIRED) 是死写——真实翻转由日批
            // expireOverdueCoupons 承担，读面按 expire_at 判（MA-026），删掉误导代码。
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已过期");
        }
        return uc;
    }

    private CabinetOrder requireOrderEligibleForCoupon(Long userId, String orderId, Long couponId) {
        if (orderId == null || orderId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少订单号");
        }
        CabinetOrder order = orderRepository.findByIdForUpdate(orderId.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在"));
        if (!Objects.equals(order.getUserId(), userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "订单不属于当前用户");
        }
        // 仅允许未支付订单手动核销；已支付不可再核销改额（BUG-018）
        String status = order.getStatus() == null ? "" : order.getStatus().toUpperCase(Locale.ROOT);
        // C07：争议订单禁止手动核销——用券只降应付总额，改单差额退款口径会不一致
        if ("DISPUTED".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "争议处理中的订单不支持使用优惠券");
        }
        if (!Set.of("PENDING", "UNPAID", "CREATED").contains(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单当前状态不可用券");
        }
        // R20-3（2026-11-12）：活动价订单禁券——结算（SettlementOrderFinalizeService:86）与补扣
        // （UnpaidOrderService:464）都拦，唯独用户端手动用券入口漏了这道闸：活动单挂 PENDING 后
        // 手动核销一张券，实付=活动价−券额，且可逐单重复。此闸与那两处同口径（CB-082：活动优先）。
        if (order.getActivityDiscountCents() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "活动价订单不支持使用优惠券");
        }
        if (order.getCouponId() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已使用优惠券");
        }
        for (UserCoupon existing : userCouponRepository.findByOrderIdAndStatus(order.getOrderId(), "USED")) {
            if (!existing.getCouponId().equals(couponId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已核销其他优惠券");
            }
        }
        return order;
    }

    private int requireApplicableDiscount(CouponDefinition def, CabinetOrder order) {
        int subtotal = resolveOrderLineSubtotal(order);
        int minSpend = Math.max(0, def.getMinSpendCents());
        if (subtotal < minSpend) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未满足满减门槛");
        }
        int discount = resolveDiscount(def, subtotal);
        if (discount <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "优惠券不可用于该订单");
        }
        return discount;
    }

    public int resolveDiscount(CouponDefinition def) {
        return resolveDiscount(def, Integer.MAX_VALUE);
    }

    public int resolveDiscount(CouponDefinition def, int subtotalCents) {
        if (def == null) return 0;
        String type = def.getCouponType() == null ? "" : def.getCouponType();
        // 无订单上下文时：满减取面额，折扣券无法计算
        if (subtotalCents == Integer.MAX_VALUE) {
            return "PERCENT_OFF".equals(type) ? 0 : Math.max(0, def.getDenominationCents());
        }
        int cappedSubtotal = Math.max(0, subtotalCents);
        int raw = switch (type) {
            case "AMOUNT_OFF" -> def.getDenominationCents();
            case "PERCENT_OFF" -> {
                int pct = def.getDiscountPercent() != null ? def.getDiscountPercent() : 0;
                // long 中间量，避免 subtotal*pct 逼近 int 上限时溢出吞折扣
                yield (int) ((long) cappedSubtotal * pct / 100L);
            }
            default -> def.getDenominationCents();
        };
        return Math.max(0, Math.min(raw, cappedSubtotal));
    }

    /** 争议改单后按已绑券重算抵扣（USED 券仍有效）。 */
    public int discountForOrderCoupon(Long couponId, int subtotalCents) {
        if (couponId == null || subtotalCents <= 0) {
            return 0;
        }
        UserCoupon uc = userCouponRepository.findById(couponId).orElse(null);
        if (uc == null) {
            return 0;
        }
        CouponDefinition def = definitionRepository.findById(uc.getCouponDefId()).orElse(null);
        if (def == null || subtotalCents < Math.max(0, def.getMinSpendCents())) {
            return 0;
        }
        return resolveDiscount(def, subtotalCents);
    }

    /**
     * 自动挑选当前订单可用且抵扣最大的 UNUSED 优惠券。
     */
    public Optional<BestCoupon> selectBestCoupon(Long userId, int subtotalCents) {
        return selectBestCoupon(userId, subtotalCents, null);
    }

    /**
     * V319：带柜机上下文的选券。
     *
     * @param deviceId 当前操作的柜机；null = 不做范围限制（后台预览等无柜机场景）
     */
    public Optional<BestCoupon> selectBestCoupon(Long userId, int subtotalCents, String deviceId) {
        if (userId == null || subtotalCents <= 0) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        List<UserCoupon> unused = userCouponRepository.findByUserIdAndStatus(
                userId, CabinetConstants.COUPON_STATUS_UNUSED);
        Map<Long, CouponDefinition> defs = loadDefinitionsByIds(
                unused.stream().map(UserCoupon::getCouponDefId).toList());
        // 🔴 商户反查只做一次：下面每张券都要判范围，逐张查 device_info 就是 N+1。
        //   缓存放在本次调用的局部变量里（同一次选券 deviceId 不会变），
        //   不用字段级缓存 —— 后者在并发下要处理跨请求污染。
        String cachedMerchantId = null;
        boolean merchantResolved = deviceId == null || deviceId.isBlank();
        java.util.Set<Long> cachedManagerIds = null;
        BestCoupon best = null;
        for (UserCoupon uc : unused) {
            CouponDefinition def = defs.get(uc.getCouponDefId());
            if (def == null) {
                continue;
            }
            if (!merchantResolved) {
                cachedMerchantId = merchantIdOf(deviceId);
                merchantResolved = true;
            }
            if (cachedManagerIds == null && def != null
                    && com.aicabinet.common.constants.CouponScopeType.LINE_MANAGER.equalsIgnoreCase(def.getScopeType())) {
                cachedManagerIds = lineManagerIdsOf(deviceId);
            }
            Optional<BestCoupon> cand = evaluateCoupon(
                    uc, def, subtotalCents, now, deviceId, cachedMerchantId, cachedManagerIds);
            if (cand.isEmpty()) {
                continue;
            }
            BestCoupon c = cand.get();
            if (best == null || c.discountCents() > best.discountCents()) {
                best = c;
            }
        }
        return Optional.ofNullable(best);
    }

    /** 优先使用指定券；不可用则回退自动择优。 */
    public Optional<BestCoupon> selectPreferredOrBest(Long userId, Long preferredCouponId, int subtotalCents) {
        return selectPreferredOrBest(userId, preferredCouponId, subtotalCents, null);
    }

    /**
     * V319：带柜机上下文的「优先指定券 → 自动择优」。
     *
     * <p>调用方（{@code SettlementOrderFinalizeService} /
     * {@code UnpaidOrderService}）在结算时才有 deviceId ⇒ 范围能真正生效。
     */
    public Optional<BestCoupon> selectPreferredOrBest(Long userId,
                                                      Long preferredCouponId,
                                                      int subtotalCents,
                                                      String deviceId) {
        if (preferredCouponId != null && userId != null && subtotalCents > 0) {
            UserCoupon uc = userCouponRepository.findById(preferredCouponId).orElse(null);
            if (uc != null && userId.equals(uc.getUserId()) && CabinetConstants.COUPON_STATUS_UNUSED.equalsIgnoreCase(uc.getStatus())) {
                CouponDefinition prefDef = definitionRepository.findById(uc.getCouponDefId()).orElse(null);
                Set<Long> preferredManagerIds = prefDef != null
                        && com.aicabinet.common.constants.CouponScopeType.LINE_MANAGER.equalsIgnoreCase(prefDef.getScopeType())
                        ? lineManagerIdsOf(deviceId) : null;
                Optional<BestCoupon> preferred = evaluateCoupon(
                        uc, prefDef, subtotalCents, Instant.now(), deviceId,
                        deviceId == null || deviceId.isBlank() ? null : merchantIdOf(deviceId),
                        preferredManagerIds);
                if (preferred.isPresent()) {
                    return preferred;
                }
            }
        }
        return selectBestCoupon(userId, subtotalCents, deviceId);
    }

    private Optional<BestCoupon> evaluateCoupon(UserCoupon uc, int subtotalCents, Instant now) {
        CouponDefinition def = definitionRepository.findById(uc.getCouponDefId()).orElse(null);
        return evaluateCoupon(uc, def, subtotalCents, now);
    }

    private Optional<BestCoupon> evaluateCoupon(UserCoupon uc, CouponDefinition def, int subtotalCents, Instant now) {
        return evaluateCoupon(uc, def, subtotalCents, now, null, null, null);
    }

    /**
     * V319：带柜机上下文的券可用性判定。
     *
     * <p>🔴 <b>这是范围唯一的生效点</b>。迁移前 {@code device_scope} 是死字段
     * （服务不读、mapper 不筛、库里全 ALL）⇒ 运营配了范围用户侧毫无变化。
     * 接入后范围才真正影响「这张券此刻能不能用」。
     *
     * @param deviceId          当前操作的柜机；null = 无柜机上下文（后台预览/活动发券）⇒ 不做范围限制
     * @param resolvedMerchantId 已解析的柜机所属商户（由调用方解析并复用，避免 N+1）；可为 null
     */
    private Optional<BestCoupon> evaluateCoupon(UserCoupon uc,
                                                 CouponDefinition def,
                                                 int subtotalCents,
                                                 Instant now,
                                                 String deviceId,
                                                 String resolvedMerchantId,
                                                 java.util.Set<Long> resolvedManagerIds) {
        if (uc.getExpireAt() != null && uc.getExpireAt().isBefore(now)) {
            return Optional.empty();
        }
        if (def == null || !CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(def.getStatus())) {
            return Optional.empty();
        }
        // ---- V319：范围判定放在金额判定之前 ----
        // 🔴 顺序有讲究：范围是「这张券与这台柜机有没有关系」，比金额/过期更基础。
        //    先判范围，日志与排查才不会误指向「算不出抵扣」。
        if (!withinScope(def, deviceId, resolvedMerchantId, () -> resolvedManagerIds)) {
            return Optional.empty();
        }
        if (subtotalCents < def.getMinSpendCents()) {
            return Optional.empty();
        }
        int discount = resolveDiscount(def, subtotalCents);
        if (discount <= 0) {
            return Optional.empty();
        }
        return Optional.of(new BestCoupon(uc.getCouponId(), discount, def.getCouponName()));
    }

    /**
     * V319：范围判定。
     *
     * <p>商户反查由调用方完成并传入（见 {@code selectBestCoupon} 的局部缓存说明）。
     */
    private boolean withinScope(CouponDefinition def, String deviceId, String resolvedMerchantId,
                                java.util.function.Supplier<java.util.Set<Long>> resolvedManagerIds) {
        String type = def.getScopeType();
        if (type == null || type.isBlank()
                || com.aicabinet.common.constants.CouponScopeType.ALL.equalsIgnoreCase(type.trim())) {
            return true; // ALL（存量默认）⇒ 不限制
        }
        java.util.Set<Long> managerIds = resolvedManagerIds.get();
        if (managerIds == null
                && com.aicabinet.common.constants.CouponScopeType.LINE_MANAGER.equalsIgnoreCase(type)) {
            managerIds = lineManagerIdsOf(deviceId);
        }
        return CouponScopeValidator.allowsDevice(
                type, def.getScopeDeviceIds(), def.getScopeMerchantId(), def.getScopeManagerIds(),
                deviceId, resolvedMerchantId, managerIds);
    }

    private java.util.Set<Long> lineManagerIdsOf(String deviceId) {
        if (lineScopeService == null) {
            return java.util.Set.of();
        }
        return lineScopeService.findActiveManagerIds(deviceId);
    }

    /** 查柜机所属商户；查不到返回 null（判定侧会按「无法判定 ⇒ 不阻断」处理）。 */
    private String merchantIdOf(String deviceId) {
        try {
            // R21-6（P2）：纯只读元数据反查禁用 findByIdForUpdateRaw（FOR UPDATE 排他行锁）——
            // 每次结算选券/用券都会锁 device_info 行，与设备心跳/状态更新抢锁、有死锁风险；
            // 且只读事务或撞锁超时会被 catch 吞成 null，经 CouponScopeValidator 按「无法判定⇒放行」
            // 处理，限商户券反而跨商户生效。改无锁 selectById。
            DeviceInfo dev = deviceInfoMapper.selectById(deviceId);
            return dev == null ? null : dev.getMerchantId();
        } catch (RuntimeException e) {
            // 🔴 查设备失败不能连带让「用券」失败 —— 那是可降级的元数据查询。
            log.warn("V319 resolve merchant failed deviceId={} err={}", deviceId, e.getMessage());
            return null;
        }
    }

    /**
     * CB-045 比例摊纯计算（不写库）：部分退后的新券抵扣。
     * 每元原价固定摊销（拍板「总额不变」）：新抵扣 = 原抵扣 × (剩余原价/原价总额)，
     * 不重算门槛、不追回——多次部分退递推等价于一次性比例摊。
     *
     * <p>取整口径：整数向下取整（floor），与核销时 PERCENT_OFF 折扣计算同口径；
     * 部分退时 newDiscount 更小 ⇒ 剩余应付更大 ⇒ 退款更少（每单最多少退 1 分），不引入 double。
     */
    static int proportionalCouponDiscount(int priorDiscount, int oldSubtotal, int newSubtotal) {
        if (priorDiscount <= 0 || newSubtotal <= 0 || oldSubtotal <= 0) {
            return 0;
        }
        long scaled = (long) priorDiscount * newSubtotal / oldSubtotal;
        return (int) Math.min(priorDiscount, scaled);
    }

    /**
     * CB-045 拍板（2026-10-15，政府消费券式 + 比例摊）：
     * <ul>
     *   <li><b>部分退</b>（newSubtotal &gt; 0）：券<b>不返还</b>、不重算门槛；抵扣按
     *       oldSubtotal→newSubtotal 比例缩减（{@link #proportionalCouponDiscount}），
     *       预算不回补（优惠在下单时已真实发生，券也不回收）。</li>
     *   <li><b>全额退</b>（newSubtotal ≤ 0）：券返还会员账户（CAS：USED→UNUSED，有效期字段不动），
     *       活动预算释放。</li>
     * </ul>
     * 老系统「用券单禁自动退」不迁移（新系统无 NOT_FALL 场景，见台账 CB-045）；
     * 合规前提：券规则文案须写明本口径（《七日无理由退货办法》第十五条「有约定从其约定」）。
     *
     * @return 部分退后的新券抵扣（全额退返回 0；订单无券返回 0 并清字段）
     */
    @Transactional
    public int settleAfterPartialRefund(CabinetOrder order, int oldSubtotal, int newSubtotal) {
        if (order == null || order.getCouponId() == null) {
            if (order != null) {
                order.setCouponDiscountCents(0);
            }
            return 0;
        }
        Long couponId = order.getCouponId();
        if (newSubtotal <= 0) {
            UserCoupon uc = userCouponRepository.findById(couponId).orElse(null);
            CouponDefinition def = uc == null ? null
                    : definitionRepository.findById(uc.getCouponDefId()).orElse(null);
            // 部分退只缩减订单抵扣，user_coupon 保留核销时的实际预算占用；全额退以它为准，
            // 避免先部分退把预算基数改小，最终只释放一部分而留下幽灵占用。
            int actualDiscountCents = uc != null && uc.getDiscountCents() != null
                    ? Math.max(0, uc.getDiscountCents())
                    : Math.max(0, order.getCouponDiscountCents());
            if (uc != null && "USED".equalsIgnoreCase(uc.getStatus())
                    && userCouponRepository.restoreUsedToUnused(couponId) > 0) {
                releasePromotionBudgetIfAny(def, actualDiscountCents);
                log.info("coupon restored after full refund order={} couponId={}",
                        order.getOrderId(), couponId);
            }
            order.setCouponId(null);
            order.setCouponDiscountCents(0);
            // MA-147：内存里清了不等于落库——updateById 跳过 null（lessons #384）。
            // 显式清列放在这里（单源），让 waive 与「退到零行」两条调用路径都不会留下脏 coupon_id。
            if (order.getOrderId() != null) {
                orderRepository.clearOrderCouponColumns(order.getOrderId(), Instant.now());
            }
            return 0;
        }
        int priorDiscount = Math.max(0, order.getCouponDiscountCents());
        int newDiscount = proportionalCouponDiscount(priorDiscount, oldSubtotal, newSubtotal);
        // user_coupon.discountCents 是核销时实际占用预算的留档，部分退不随订单比例摊改写；
        // 订单自己的 couponDiscountCents 才表达剩余商品对应的抵扣。
        order.setCouponDiscountCents(newDiscount);
        return newDiscount;
    }

    /**
     * 全额退的券结清（MA-147）。<b>单源仍在 {@link #settleAfterPartialRefund}</b>——
     * 全额退就是它的 {@code newSubtotal <= 0} 分支（USED→UNUSED 的 CAS + 仅当券定义带
     * activity_id 才回补预算）。包一层只为让调用方表达意图，别处不再抄第二遍返还逻辑。
     *
     * @param order 调用方须在 save <b>之前</b>调：本方法会清 couponId 并把抵扣归零
     */
    @Transactional
    public int settleAfterFullRefund(CabinetOrder order) {
        return settleAfterPartialRefund(order, 0, 0);
    }

    private void releasePromotionBudgetIfAny(CouponDefinition def, int actualDiscountCents) {
        if (def == null || def.getActivityId() == null) {
            return;
        }
        int reserved = PromotionService.budgetReserveCents(def);
        promotionService.releaseBudget(def.getActivityId(), Math.max(0, Math.min(reserved, actualDiscountCents)));
    }

    /**
     * 释放订单上错绑的已核销券（订单头无券或券未生效时由一致性修复调用）。
     */
    @Transactional
    public int releaseStaleUsedCouponsForOrder(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return 0;
        }
        List<UserCoupon> used = userCouponRepository.findByOrderIdAndStatus(orderId, "USED");
        for (UserCoupon uc : used) {
            releaseUsedCouponToUnused(uc);
        }
        return used.size();
    }

    private void releaseUsedCouponToUnused(UserCoupon uc) {
        if (uc == null || uc.getCouponId() == null) {
            return;
        }
        if (userCouponRepository.restoreUsedToUnused(uc.getCouponId()) <= 0) {
            return;
        }
        CouponDefinition def = definitionRepository.findById(uc.getCouponDefId()).orElse(null);
        releasePromotionBudgetIfAny(def, uc.getDiscountCents());
        log.info("coupon released from order couponId={}", uc.getCouponId());
    }

    /**
     * P3-待定①（口径 B，拍板材料 docs/PENDING_DECISIONS_5_2026-11-13.md，2026-11-13）：
     * 争议改单后券**未产生任何折扣**（被活动覆盖——CB-082 活动优先，或改单后跌破券门槛）
     * → 返还券（USED→UNUSED，复用退款回滚 CAS {@link UserCouponMapper#restoreUsedToUnused}）
     * 并清订单券链接；**已产生折扣的维持 USED**（CB-045 商家券「已享受优惠不退」）。
     * 清列单源走 {@link CabinetOrderMapper#clearOrderCouponColumns}（MA-147：updateById 跳 null）。
     *
     * @return true=券已返还；false=订单无券 / 折扣非零 / 券非 USED（幂等）
     */
    @Transactional
    public boolean restoreUnappliedCouponOnOrder(CabinetOrder order) {
        if (order == null || order.getCouponId() == null || order.getCouponDiscountCents() != 0) {
            return false;
        }
        Long couponId = order.getCouponId();
        UserCoupon uc = userCouponRepository.findById(couponId).orElse(null);
        if (uc == null || !"USED".equalsIgnoreCase(uc.getStatus())) {
            return false;
        }
        if (userCouponRepository.restoreUsedToUnused(couponId) <= 0) {
            return false;
        }
        CouponDefinition def = definitionRepository.findById(uc.getCouponDefId()).orElse(null);
        // R21-8（P3）：原传字面量 0，releasePromotionBudgetIfAny 内 Math.min(reserved, 0) 恒 0，
        // 完全没有释放核销时占用的活动预算。取核销时实际折扣真值 uc.discountCents
        // （releasePromotionBudgetIfAny 内部已 Math.max(0, Math.min(reserved, …)) clamp，无需外层再 clamp）。
        releasePromotionBudgetIfAny(def, uc.getDiscountCents() == null ? 0 : uc.getDiscountCents());
        order.setCouponId(null);
        order.setCouponDiscountCents(0);
        if (order.getOrderId() != null) {
            orderRepository.clearOrderCouponColumns(order.getOrderId(), java.time.Instant.now());
        }
        log.info("unapplied coupon restored after order adjust orderId={} couponId={}",
                order.getOrderId(), couponId);
        return true;
    }

    /** 核销时释放领券预留与实际抵扣的差额（如折扣券实抵小于面额）。 */
    private void reconcilePromotionBudgetOnUse(CouponDefinition def, int actualDiscountCents) {
        if (def == null || def.getActivityId() == null) {
            return;
        }
        int reserved = PromotionService.budgetReserveCents(def);
        reconcilePromotionBudgetDelta(def, Math.max(0, reserved - actualDiscountCents));
    }

    private void reconcilePromotionBudgetDelta(CouponDefinition def, int releaseCents) {
        if (def == null || def.getActivityId() == null || releaseCents <= 0) {
            return;
        }
        promotionService.releaseBudget(def.getActivityId(), releaseCents);
    }

    // R21-1（2026-11-13 起审计批次4）：结算收口（finalizePaidSettlement）在钱已真扣后，
    // 用 try/catch 调本方法做「券核销失败不回滚主资金」的副操作。若本方法保持 REQUIRED，
    // 内层并发过期/已核销抛 409 会先把共享物理事务标成 rollback-only，外层 catch 兜住后
    // 提交仍炸 UnexpectedRollbackException，把 freezePaidAmount/recordSplit/会话绑定整笔回滚
    // （钱扣了、分账没了）。改 REQUIRES_NEW 挂起外层另开事务，内部异常不毒化外层。
    // 🔴 修正（2026-12-03）：user_coupon.order_id 实际**有** FK 到 cabinet_order.order_id
    //   （V66__coupon_promotion_system.sql:58 建表时内联 REFERENCES，pg_constraint 系统命名
    //   user_coupon_order_id_fkey）——旧注释「无 FK」是错的。因此本 REQUIRES_NEW 事务若在
    //   父事务仍持 cabinet_order 行锁时执行，UPDATE user_coupon 的 FK 校验会去等父事务的
    //   cabinet_order 锁 ⇒ 自等待死锁。故调用方（SettlementOrderFinalizeService.finalizeOrder /
    //   UnpaidOrderService.chargeAndFinalize）必须把 markUsed 放到收口事务**提交后**再调。
    // §04#1（2026-12-06 / MA-276）：锁必须在事务之外——public markUsed 去 @Transactional，
    // runWithCouponUseLock 最外层，事务体经 self 代理进 doMarkUsedInNewTx（保留 REQUIRES_NEW，
    // R21-1/2026-12-03 的传播语义不变）。锁失效窗口不再横跨「解锁→提交」。
    public void markUsed(Long userId, Long couponId, String orderId, String deviceId, int discountCents) {
        runWithCouponUseLock(couponId,
                () -> {
                    self.doMarkUsedInNewTx(userId, couponId, orderId, deviceId, discountCents);
                    return null;
                });
    }

    /** §04#1：核销标记事务体（REQUIRES_NEW 语义不变，见上方 R21-1/2026-12-03 注释）。
     *  必须经 {@code self.} 调用才走代理。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void doMarkUsedInNewTx(Long userId, Long couponId, String orderId, String deviceId, int discountCents) {
        doMarkUsed(userId, couponId, orderId, deviceId, discountCents);
    }

    private void doMarkUsed(Long userId, Long couponId, String orderId, String deviceId, int discountCents) {
        UserCoupon uc = userCouponRepository.findByIdForUpdate(couponId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "优惠券不存在"));
        if (!uc.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权使用该优惠券");
        }
        if (orderId != null && !orderId.isBlank()) {
            var usedOnOrder = userCouponRepository.findByOrderIdAndStatus(orderId, "USED");
            if (usedOnOrder.stream().anyMatch(existing -> existing.getCouponId().equals(couponId))) {
                log.info("coupon already marked used userId={} couponId={} order={}",
                        userId, couponId, orderId);
                return;
            }
            if (!usedOnOrder.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已核销其他优惠券");
            }
        }
        if (!CabinetConstants.COUPON_STATUS_UNUSED.equals(uc.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已使用或已过期");
        }
        if (uc.getExpireAt() != null && uc.getExpireAt().isBefore(Instant.now())) {
            // R6-H2：同 requireValidUserCoupon —— 死写删除
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券已过期");
        }
        uc.setStatus("USED");
        uc.setUsedAt(Instant.now());
        uc.setOrderId(orderId);
        uc.setDeviceId(deviceId);
        uc.setDiscountCents(Math.max(0, discountCents));
        userCouponRepository.save(uc);
        CouponDefinition def = definitionRepository.findById(uc.getCouponDefId()).orElse(null);
        reconcilePromotionBudgetOnUse(def, Math.max(0, discountCents));
        log.info("coupon marked used userId={} couponId={} order={} discount={}",
                userId, couponId, orderId, discountCents);
    }

    /** 用券/选券基数：优先明细合计，避免订单头脏折扣字段导致二次打折。 */
    int resolveOrderLineSubtotal(CabinetOrder order) {
        if (order == null || order.getOrderId() == null) {
            return 0;
        }
        int fromLines = orderLineRepository.findByOrderId(order.getOrderId()).stream()
                .mapToInt(CabinetOrderLine::getLineAmountCents)
                .sum();
        if (fromLines > 0) {
            return fromLines;
        }
        return Math.max(0, order.getTotalAmountCents());
    }

    public record BestCoupon(Long couponId, int discountCents, String couponName) {}

    // ── 定时任务：过期处理 ──────────────────────────────

    @Scheduled(cron = "0 0 2 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void expireOverdueCoupons() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(COUPON_EXPIRE, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无过期优惠券";
        int failures = 0;
        try {
            Instant now = Instant.now();
            List<UserCoupon> candidates = userCouponRepository.findByStatusAndExpireAtBefore(
                    CabinetConstants.COUPON_STATUS_UNUSED, now);
            Map<Long, CouponDefinition> defs = loadDefinitionsByIds(
                    candidates.stream().map(UserCoupon::getCouponDefId).toList());
            int expiredCount = 0;
            for (UserCoupon uc : candidates) {
                // 逐张独立事务 + 逐条 catch：单张失败不得回滚整批。
                try {
                    if (self.expireOneOverdueCoupon(uc, defs.get(uc.getCouponDefId()), now)) {
                        expiredCount++;
                    }
                } catch (Exception one) {
                    failures++;
                    log.error("expire coupon failed couponId={}", uc.getCouponId(), one);
                }
            }
            summary = expiredCount > 0 ? "过期优惠券 " + expiredCount + " 张" : "本次无过期优惠券";
            if (failures > 0) {
                summary += ", failures=" + failures;
            }
            if (expiredCount > 0) {
                log.info("expired {} overdue coupons", expiredCount);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(COUPON_EXPIRE, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(COUPON_EXPIRE,
                        failures > 0 ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }

    /** 单张过期券翻转 + 预算释放的事务体：必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public boolean expireOneOverdueCoupon(UserCoupon uc, CouponDefinition def, Instant now) {
        // 报告 §04#5（P2）：原实现是「整实体覆盖」——批处理开头读出 UNUSED 快照，
        // 结束时 saveAll 把整行写回。若批处理与 useCoupon 并发，用户在批处理读完之后、
        // saveAll 之前核销成功（行锁 + status=USED），saveAll 会把 USED 覆盖回 EXPIRED，
        // 且下面 releasePromotionBudgetIfAny 再释放一次预算（券已用、预算还退）⇒ 双花。
        // 改条件 UPDATE：只对「此刻仍是 UNUSED 且确已过 expire_at」的行翻转，
        // 翻转成功（1 行）才释放预算。并发核销先提交 ⇒ 本行 0 行受影响，不覆盖也不释放；
        // 本 UPDATE 先提交 ⇒ useCoupon 的 findByIdForUpdate 读到 EXPIRED 直接判「已过期」拒用。
        // 两侧都靠同一行的行锁串行，不存在「都成功」的交错，故不会双写也不会重复释放。
        int flipped = userCouponRepository.update(null,
                // 用字符串列名的 UpdateWrapper 而不是 lambdaUpdate()：后者要 MyBatis-Plus 的
                // TableInfo lambda 缓存，纯 Mockito 单测（无 MyBatis 上下文）里会抛
                // "can not find lambda cache for this entity"。列名与实体默认映射一致
                // （couponId→coupon_id / status→status / expireAt→expire_at）。
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<UserCoupon>()
                        .eq("coupon_id", uc.getCouponId())
                        .eq("status", CabinetConstants.COUPON_STATUS_UNUSED)
                        .lt("expire_at", now)
                        .set("status", CabinetConstants.COUPON_STATUS_EXPIRED));
        if (flipped <= 0) {
            // 已被并发核销/返还抢先：保持对方的结果，本次不释放预算（释放权只归真正翻转的行）
            return false;
        }
        releasePromotionBudgetIfAny(def, PromotionService.budgetReserveCents(def));
        return true;
    }

    // ── DTO ──────────────────────────────────────────────

    /**
     * MA-028：券名里的门槛承诺必须与 {@code min_spend_cents} 一致。
     *
     * <p>成因：积分兑换页把「券名」与「满 X 可用」并排显示，dev 库里三张券（满 100 减 20 实际满 50、
     * 满 50 减 10 实际满 20、满 20 减 5 实际无门槛）自相矛盾——用户按名字理解门槛必错。
     * 结算执行的是 {@code min_spend_cents}，所以**名字必须服从门槛**，这里在写入口拦住新的错配
     * （历史行由 {@code V422} 改名）。
     *
     * <p>只认「满 + 数字」这种明确承诺：「满减券 ¥5」这类不含数字门槛的名字不受约束。
     */
    static void validateNameMatchesThreshold(String couponName, int minSpendCents) {
        if (couponName == null || couponName.isBlank()) {
            return;
        }
        String name = couponName.trim();
        java.util.regex.Matcher claimed = COUPON_NAME_THRESHOLD_PATTERN.matcher(name);
        if (claimed.find()) {
            // 报告 §04#6（P2）：券名里的门槛是用户可控的字符串。原实现把 new BigDecimal(...)、
            // YuanFen.toCents(...)（>2 位小数抛 IllegalArgumentException，溢出抛 ArithmeticException）
            // 和 (int) 强转裸放在一起：非法小数 ⇒ 未捕获的 IllegalArgumentException ⇒ 500；
            // 超大金额（> Integer.MAX_VALUE 分）经 (int) 静默截断成负数 ⇒ 与 minSpendCents 比较时
            // 结论随机，运营看到的是「名字与门槛不符」这种误导性 400。
            // 这里统一转成明确的 400，并做 long→int 的范围判断，不再依赖强转。
            long claimedCents;
            try {
                claimedCents = YuanFen.toCents(new BigDecimal(claimed.group(1).trim()));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "券名里的「满 " + claimed.group(1) + " 元」不是合法金额（最多两位小数且在合理范围内）", e);
            }
            if (claimedCents < 0 || claimedCents > Integer.MAX_VALUE) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "券名里的门槛「满 " + claimed.group(1) + " 元」超出可支持范围");
            }
            if ((int) claimedCents != minSpendCents) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "券名里的「满 " + claimed.group(1) + " 元」与最低消费 "
                                + String.format("%.2f", minSpendCents / 100.0) + " 元不符，请改名字或改门槛");
            }
        }
        if (name.contains("无门槛") && minSpendCents > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "券名写了「无门槛」但最低消费不是 0，请改名字或把门槛清零");
        }
    }

    private void validateDefinitionRequest(
            String couponName,
            String couponType,
            int denominationCents,
            int minSpendCents,
            Integer discountPercent,
            int validityDays,
            int maxIssueCount) {
        if (couponName == null || couponName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写优惠券名称");
        }
        if (couponType == null || couponType.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择优惠券类型");
        }
        if (validityDays < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "有效天数须至少为 1");
        }
        if (maxIssueCount < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "总量限制不能为负数");
        }
        if (minSpendCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "最低消费不能为负数");
        }
        validateNameMatchesThreshold(couponName, minSpendCents);
        String type = couponType.trim();
        if ("PERCENT_OFF".equals(type)) {
            if (discountPercent == null || discountPercent < 1 || discountPercent > 99) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "折扣百分比须在 1～99 之间");
            }
        } else if ("AMOUNT_OFF".equals(type)) {
            if (denominationCents <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "满减券面值须大于 0");
            }
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的优惠券类型");
        }
    }

    private void applyDefinitionAmounts(
            CouponDefinition def,
            String couponType,
            int denominationCents,
            int minSpendCents,
            Integer discountPercent) {
        String type = couponType.trim();
        def.setMinSpendCents(Math.max(0, minSpendCents));
        if ("PERCENT_OFF".equals(type)) {
            def.setDenominationCents(0);
            def.setDiscountPercent(discountPercent);
        } else {
            def.setDenominationCents(Math.max(0, denominationCents));
            def.setDiscountPercent(null);
        }
    }

    private void applyActivityId(CouponDefinition def, Long activityId) {
        if (activityId == null) {
            def.setActivityId(null);
            return;
        }
        promotionService.requireExists(activityId);
        def.setActivityId(activityId);
    }

    /**
     * V319：落库券的可用范围。
     *
     * <p>🔴 <b>写入时严格、判定时宽松</b>（分工见 {@link CouponScopeValidator}）：
     * 这里对不自洽的配置直接 400（MERCHANT 却没选商户），因为「静默接受」会让人
     * 以为范围配好了，实际判定时被跳过。
     */
    private void applyScope(CouponDefinition def,
                            String scopeType,
                            String scopeMerchantId,
                            java.util.List<String> scopeDeviceIds,
                            java.util.List<Long> scopeManagerIds) {
        String type = com.aicabinet.common.constants.CouponScopeType.normalize(scopeType);
        String[] ids = scopeDeviceIds == null || scopeDeviceIds.isEmpty()
                ? new String[0]
                : scopeDeviceIds.toArray(new String[0]);
        List<Long> managerIds = java.util.List.of();
        if (com.aicabinet.common.constants.CouponScopeType.LINE_MANAGER.equals(type)) {
            if (lineScopeService == null) {
                throw new IllegalStateException("线长范围校验服务未装配");
            }
            managerIds = lineScopeService.validateAndNormalize(scopeManagerIds);
        }
        Long[] managerIdArray = managerIds.toArray(Long[]::new);
        String err = CouponScopeValidator.validate(type, ids, scopeMerchantId, managerIdArray);
        if (err != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, err);
        }
        def.setScopeType(type);
        def.setScopeMerchantId(
                com.aicabinet.common.constants.CouponScopeType.MERCHANT.equals(type)
                        ? scopeMerchantId.trim() : null);
        def.setScopeDeviceIds(
                com.aicabinet.common.constants.CouponScopeType.DEVICE.equals(type) ? ids : new String[0]);
        def.setScopeManagerIds(
                com.aicabinet.common.constants.CouponScopeType.LINE_MANAGER.equals(type)
                        ? managerIdArray : new Long[0]);
        // 🔴 同步清掉历史死字段，避免它与新范围并存造成「两处配置看起来矛盾」。
        def.setDeviceScope(type);
    }

    private CouponDefinitionDto toDefDto(CouponDefinition d) {
        return new CouponDefinitionDto(
                d.getCouponDefId(), d.getCouponName(), d.getCouponType(),
                d.getDenominationCents(), d.getMinSpendCents(), d.getDiscountPercent(),
                d.getValidityDays(), d.getMaxIssueCount(), d.getIssuedCount(),
                d.getStatus(), d.getDescription(), d.getActivityId(),
                com.aicabinet.common.constants.CouponScopeType.normalize(d.getScopeType()),
                d.getScopeMerchantId(),
                d.getScopeDeviceIds() == null ? java.util.List.of() : java.util.Arrays.asList(d.getScopeDeviceIds()),
                d.getScopeManagerIds() == null ? java.util.List.of()
                        : java.util.Arrays.stream(d.getScopeManagerIds()).map(String::valueOf).toList());
    }

    private Map<Long, CouponDefinition> loadDefinitionsByIds(Collection<Long> defIds) {
        if (defIds == null || defIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Set<Long> unique = defIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (unique.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<Long, CouponDefinition> map = new HashMap<>();
        for (CouponDefinition def : definitionRepository.findAllById(unique)) {
            if (def != null && def.getCouponDefId() != null) {
                map.put(def.getCouponDefId(), def);
            }
        }
        return map;
    }

    private CouponDto toDto(UserCoupon uc, CouponDefinition def) {
        return toDto(uc, def, Instant.now());
    }

    /**
     * MA-026：读面下发的状态要带「有效状态」，不是库里那一列的原样。
     *
     * <p>库里 {@code status} 只在日批（{@code expireOverdueCoupons}）或真正用券时才翻成 EXPIRED；
     * 批没跑时它会停在 UNUSED，而 {@code useCoupon}（{@code requireValidUserCoupon}）与
     * {@code selectBestCoupon}（{@code evaluateCoupon}）都按 {@code expire_at} 拒绝/排除。
     * 三处判据必须一致，否则消费者端会出现「1 张可用 · 结算自动选最优券」而结算一张都不选。
     */
    static String effectiveStatus(UserCoupon uc, Instant now) {
        if (CabinetConstants.COUPON_STATUS_UNUSED.equals(uc.getStatus())
                && uc.getExpireAt() != null
                && uc.getExpireAt().isBefore(now)) {
            return CabinetConstants.COUPON_STATUS_EXPIRED;
        }
        return uc.getStatus();
    }

    private CouponDto toDto(UserCoupon uc, CouponDefinition def, Instant now) {
        String name = def != null ? def.getCouponName() : "未知优惠券";
        String type = def != null ? def.getCouponType() : "AMOUNT_OFF";
        int denomination;
        if (def != null) {
            denomination = def.getDenominationCents();
        } else if (uc.getDiscountCents() != null) {
            denomination = uc.getDiscountCents();
        } else {
            denomination = 0;
        }
        int minSpend = def != null ? def.getMinSpendCents() : 0;
        return new CouponDto(
                uc.getCouponId(),
                name,
                type,
                denomination,
                minSpend,
                effectiveStatus(uc, now),
                uc.getExpireAt(),
                uc.getReceivedAt(),
                uc.getUsedAt(),
                uc.getCouponCode(),
                def != null ? def.getDeviceScope() : "ALL",
                def != null ? def.getDescription() : null
        );
    }

    /**
     * P3-6（2026-11-12）：发放日 + {@code validityDays} 天的**当日 23:59:59.999999999**。
     *
     * <p>语义是「有效 N 天（含到期当天整天）」而不是「N×24 小时」：后者在下午发放时会把到期时刻
     * 拖到次日同一时刻，用户看到「还有 1 天」却在当天下午就用不了。{@code validityDays} 由
     * 券定义校验保证 {@code >= 1}（见 {@code validateValidityDays}），故不处理 0/负值。
     */
    private static Instant expireAtEndOfDay(int validityDays) {
        return expireAtEndOfDay(LocalDateTime.now(ZONE), validityDays);
    }

    /** 包级可见：判据传不同发放时刻，断言同一天结果一致（旧实现在这里必然不同）。 */
    static Instant expireAtEndOfDay(LocalDateTime issuedAt, int validityDays) {
        return issuedAt.toLocalDate()
                .plusDays(validityDays)
                .atTime(LocalTime.MAX)
                .atZone(ZONE)
                .toInstant();
    }

    private String generateCouponCode() {        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        StringBuilder sb = new StringBuilder(COUPON_CODE_LENGTH);
        for (int i = 0; i < COUPON_CODE_LENGTH; i++) {
            sb.append(chars.charAt(RANDOM.nextInt(chars.length())));
        }
        return sb.toString();
    }

    static String couponUseLockKey(Long couponId) {
        return "coupon:use:" + couponId;
    }

    private <T> T runWithCouponUseLock(Long couponId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(couponUseLockKey(couponId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "优惠券处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(couponUseLockKey(couponId));
        }
    }
}
