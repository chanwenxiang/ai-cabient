package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.mapper.PromotionActivityMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

@Service
public class PromotionService {

    /** 定价引擎可直接执行的折扣类活动类型（预算对它们无效，见 normalizeBudgetForType）。 */
    private static final java.util.Set<String> PRICED_ACTIVITY_TYPES =
            java.util.Set.of("SKU_REDUCE", "SKU_DISCOUNT", "SKU_FIXED_PRICE");

    private static final String LITERAL = "活动不存在";


    private static final Logger log = LoggerFactory.getLogger(PromotionService.class);

    private final PromotionActivityMapper repository;
    private final DistributedLockService distributedLockService;
    private final PromotionActivityValidator validator;
    /** MA-082：活动上下架/改规则直接决定定价与预算，此前零留痕。 */
    private final AdminAuditService auditService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final PromotionService self;

    public PromotionService(PromotionActivityMapper repository,
                            DistributedLockService distributedLockService,
                            PromotionActivityValidator validator,
                            AdminAuditService auditService,
                            @Lazy PromotionService self) {
        this.repository = repository;
        this.distributedLockService = distributedLockService;
        this.validator = validator;
        this.auditService = auditService;
        this.self = self;
    }

    @Transactional
    public PromotionActivityDto create(Long operatorId, CreatePromotionRequest request) {
        PromotionActivity a = new PromotionActivity();
        a.setActivityName(request.activityName());
        a.setActivityType(normalizedActivityType(request.activityType()));
        a.setStartTime(request.startTime());
        a.setEndTime(request.endTime());
        a.setBudgetCents(normalizeBudgetForType(a.getActivityType(), request.budgetCents()));
        a.setUserLimit(request.userLimit());
        a.setDeviceScope(request.deviceScope());
        a.setRuleConfig(request.ruleConfig() != null ? request.ruleConfig() : "{}");
        a.setDescription(request.description());
        a.setReduceCents(request.reduceCents());
        a.setDiscountBps(request.discountBps());
        a.setFixedPriceCents(request.fixedPriceCents());
        // 成本承担方：创建时 null 由 validator 归一为 MERCHANT；非法值 validator 转 400
        a.setCostBearer(request.costBearer());
        a.setStatus("DRAFT");
        validator.validateForSave(a);
        repository.save(a);
        log.info("promotion created id={} name={}", a.getActivityId(), a.getActivityName());
        auditService.appendLog(operatorId, "PROMOTION_CREATE", "PROMOTION", String.valueOf(a.getActivityId()),
                "type=" + a.getActivityType() + ",budgetCents=" + a.getBudgetCents());
        return toDto(a);
    }

    public List<PromotionActivityDto> listActive() {
        return repository.findByStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE).stream().map(this::toDto).toList();
    }

    public List<PromotionActivityDto> listAll() {
        return repository.findAll().stream().map(this::toDto).toList();
    }

    public PageResult<PromotionActivityDto> listPage(String q, String status, int page, int size) {
        if (status != null && !status.isBlank()
                && !java.util.Set.of("ACTIVE", "INACTIVE", "DRAFT", "STOPPED", "ENDED")
                        .contains(status.trim().toUpperCase(java.util.Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知的活动状态: " + status);
        }
        int p = Math.max(page, 0);
        // 上限与 admin 选项查询（size=200）/目录查询（500）对齐，避免下拉静默截断
        int s = Math.min(Math.max(size, 1), 500);
        var result = repository.searchPage(q, status, p, s);
        List<PromotionActivityDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    public List<PromotionActivityDto> listCurrentlyRunning() {
        Instant now = Instant.now();
        return repository.findActiveInWindow(CabinetConstants.PROMOTION_STATUS_ACTIVE, now)
                .stream().map(this::toDto).toList();
    }

    /** 券定义绑定活动时校验活动存在。 */
    public void requireExists(Long activityId) {
        if (activityId == null) {
            return;
        }
        repository.findById(activityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
    }

    @Transactional
    public PromotionActivityDto updateStatus(Long operatorId, Long activityId, String status) {
        String normalized = status == null ? "" : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("DRAFT", "ACTIVE", "STOPPED", "ENDED").contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知的活动状态: " + status);
        }
        // 锁活动行：原 findById+整行 save 会覆盖并发预算预留/释放回填的 usedCents
        PromotionActivity a = repository.findByIdForUpdate(activityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        // 第五轮路A：直改 ACTIVE 不得绕过上线门禁（限购/横幅/范围校验与 launch 同源）
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(normalized)
                && !CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(a.getStatus())) {
            validator.validateForLaunch(a);
        }
        a.setStatus(normalized);
        status = normalized;
        repository.save(a);
        log.info("promotion {} status={}", activityId, status);
        auditService.appendLog(operatorId, "PROMOTION_STATUS", "PROMOTION", String.valueOf(activityId),
                "status=" + status);
        return toDto(a);
    }

    @Transactional
    public PromotionActivityDto update(Long operatorId, Long activityId, CreatePromotionRequest request) {
        // 锁行后再判 ACTIVE：防与 launch 并发时「查时草稿、写时已上线」仍改规则，
        // 也防整行 save 覆盖并发预算 usedCents
        PromotionActivity a = repository.findByIdForUpdate(activityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(a.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "进行中的活动请先停止再编辑");
        }
        if (request.endTime() != null && request.startTime() != null
                && !request.endTime().isAfter(request.startTime())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结束时间需晚于开始时间");
        }
        a.setActivityName(request.activityName());
        a.setActivityType(normalizedActivityType(request.activityType()));
        a.setStartTime(request.startTime());
        a.setEndTime(request.endTime());
        long newBudget = normalizeBudgetForType(a.getActivityType(), request.budgetCents());
        if (newBudget > 0 && newBudget < a.getUsedCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "预算不能低于已占用金额（已占用 " + a.getUsedCents() + " 分）");
        }
        a.setBudgetCents(newBudget);
        a.setUserLimit(request.userLimit());
        if (request.deviceScope() != null) {
            a.setDeviceScope(request.deviceScope());
        }
        if (request.ruleConfig() != null) {
            a.setRuleConfig(request.ruleConfig());
        }
        a.setDescription(request.description());
        a.setReduceCents(request.reduceCents());
        a.setDiscountBps(request.discountBps());
        a.setFixedPriceCents(request.fixedPriceCents());
        // 编辑时老客户端不传 costBearer（null）保持原值，不静默把 PLATFORM 翻回 MERCHANT
        if (request.costBearer() != null && !request.costBearer().isBlank()) {
            a.setCostBearer(request.costBearer());
        }
        validator.validateForSave(a);
        repository.save(a);
        log.info("promotion updated id={}", activityId);
        auditService.appendLog(operatorId, "PROMOTION_UPDATE", "PROMOTION", String.valueOf(activityId),
                "type=" + a.getActivityType() + ",budgetCents=" + a.getBudgetCents());
        return toDto(a);
    }

    @Transactional
    public PromotionActivityDto launch(Long operatorId, Long activityId) {
        PromotionActivity a = repository.findByIdForUpdate(activityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(a.getStatus())) {
            return toDto(a); // 幂等重放：已上线不重复跑门禁/写审计
        }
        validator.validateForLaunch(a);
        return self.updateStatus(operatorId, activityId, CabinetConstants.PROMOTION_STATUS_ACTIVE);
    }

    @Transactional
    public PromotionActivityDto stop(Long operatorId, Long activityId) {
        return self.updateStatus(operatorId, activityId, "STOPPED");
    }

    @Transactional
    public void reserveBudgetOnClaim(Long activityId, int reserveCents) {
        if (activityId == null) {
            return;
        }
        // 预留额为 0 也要校验活动状态/窗口：否则停用/未开始/已结束活动的券照样发出。
        runWithActivityLock(activityId, () -> doReserveBudgetOnClaim(activityId, reserveCents));
    }

    private void doReserveBudgetOnClaim(Long activityId, int reserveCents) {
        PromotionActivity activity = repository.findByIdForUpdate(activityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(activity.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "活动未上线或已停止，不能发券（状态=" + activity.getStatus() + "）");
        }
        Instant now = Instant.now();
        if (activity.getStartTime() != null && now.isBefore(activity.getStartTime())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "活动尚未开始，不能发券");
        }
        if (activity.getEndTime() != null && !now.isBefore(activity.getEndTime())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "活动已结束，不能发券");
        }
        if (reserveCents <= 0) {
            return;
        }
        long budget = activity.getBudgetCents();
        long used = activity.getUsedCents();
        if (budget > 0 && used + reserveCents > budget) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "活动预算已用完");
        }
        activity.setUsedCents(used + reserveCents);
        activity.setUpdatedAt(Instant.now());
        repository.save(activity);
        log.info("promotion budget reserved activity={} reserve={} used={}/{}", activityId, reserveCents,
                activity.getUsedCents(), budget);
    }

    /**
     * 已核销券恢复 UNUSED 时补回预算预留（纯会计动作）：核销对账已释放「预留−实抵」，
     * used 贡献只剩实抵部分；券恢复可用后贡献须回到全额预留，否则再核销/过期/撤销
     * 会重复释放。不查活动状态/窗口/预算上限——活动可能已停/过期，退款恢复不应被拦，
     * 且这是把已释放额记回、不是新发券占用。
     */
    @Transactional
    public void restoreBudgetReserve(Long activityId, int reserveCents) {
        if (activityId == null || reserveCents <= 0) {
            return;
        }
        runWithActivityLock(activityId, () -> repository.findByIdForUpdate(activityId)
                .ifPresent(activity -> {
                    activity.setUsedCents(activity.getUsedCents() + reserveCents);
                    activity.setUpdatedAt(Instant.now());
                    repository.save(activity);
                    log.info("promotion budget reserve restored activity={} reserve={} used={}",
                            activityId, reserveCents, activity.getUsedCents());
                }));
    }

    /** 券退还/作废时释放已占用预算。 */
    @Transactional
    public void releaseBudget(Long activityId, int releaseCents) {
        if (activityId == null || releaseCents <= 0) {
            return;
        }
        runWithActivityLock(activityId, () -> doReleaseBudget(activityId, releaseCents));
    }

    private void doReleaseBudget(Long activityId, int releaseCents) {
        repository.findByIdForUpdate(activityId).ifPresent(activity -> {
            activity.setUsedCents(Math.max(0, activity.getUsedCents() - releaseCents));
            activity.setUpdatedAt(Instant.now());
            repository.save(activity);
            log.info("promotion budget released activity={} release={} used={}", activityId, releaseCents,
                    activity.getUsedCents());
        });
    }

    static String promotionActivityLockKey(Long activityId) {
        return "promotion:activity:" + activityId;
    }

    private void runWithActivityLock(Long activityId, Runnable action) {
        runWithActivityLock(activityId, () -> {
            action.run();
            return null;
        });
    }

    private <T> T runWithActivityLock(Long activityId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(promotionActivityLockKey(activityId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "活动处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(promotionActivityLockKey(activityId));
        }
    }

    /**
     * 领券预算占用额：满减券按面额；折扣券（PERCENT_OFF）无面额，按面额估算预留——
     * 以每 100 元消费为基准，预留 {@code discountPercent × 100} 分
     * （如 discountPercent=15 → 每百元优惠 15 元 → 预留 1500 分）。
     * 实际抵扣随订单金额浮动，核销时按「预留 − 实抵」差额回补（见 CouponService.reconcilePromotionBudgetOnUse），
     * 领券与核销两处统一走本口径。
     */
    public static int budgetReserveCents(CouponDefinition def) {
        if (def == null) {
            return 0;
        }
        if (def.getDenominationCents() > 0) {
            return def.getDenominationCents();
        }
        if ("PERCENT_OFF".equals(def.getCouponType()) && def.getDiscountPercent() != null) {
            // 面额估算口径：rate×100 分 = 每百元消费的预计优惠额
            return Math.max(0, def.getDiscountPercent()) * 100;
        }
        return 0;
    }

    private PromotionActivityDto toDto(PromotionActivity a) {
        return new PromotionActivityDto(
                a.getActivityId(), a.getActivityName(), a.getActivityType(),
                a.getStatus(), a.getStartTime(), a.getEndTime(),
                a.getBudgetCents(), a.getUsedCents(), a.getUserLimit(),
                a.getDeviceScope(), a.getRuleConfig(), a.getDescription(),
                a.getReduceCents(), a.getDiscountBps(), a.getFixedPriceCents(),
                validator.managerIds(a).stream().map(String::valueOf).toList(),
                com.aicabinet.common.constants.PromotionCostBearer.normalize(a.getCostBearer()));
    }
    /**
     * MA-085：活动类型必填入库前先归一大写。判定侧多处用 equalsIgnoreCase 看着没事，
     * 但 {@code PromotionActivityMapper:30} 的定价筛选是 {@code activity_type IN ('SKU_REDUCE',...)}——
     * 存成小写就静默不参与活动定价面。
     */
    private static String normalizedActivityType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "activityType 必填");
        }
        return raw.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * MA-085：预算非负（0=不限额是既定语义）。负数会让 reserveBudget 的
     * {@code budget > 0} 闸整体跳过，used_cents 变成无上限推进 ⇒ 活动预算这的资金闸形同虚设。
     */
    private static long requireNonNegativeBudget(long budgetCents) {
        if (budgetCents < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "budgetCents 不得为负（0 = 不限额）");
        }
        return budgetCents;
    }

    /**
     * R20-13：预算只对**券**生效，折扣类活动一律归零（不报错，按 0 落库并留痕）。
     *
     * <p>存量事实：{@code budget_cents} 的唯一消费者是 {@code reserveBudgetOnClaim}（发券占预算）
     * 与 {@code releaseBudget}（退券释放），两者都由 {@code CouponService} 调用；折扣类活动
     * （SKU_REDUCE/SKU_DISCOUNT/SKU_FIXED_PRICE）的折扣在定价时直接生效，**从不校验预算**。
     * 后台却把「预算/剩余预算」显示在所有活动上，运营看到「剩余 5000」会以为有封顶——
     * 这是「死旋钮 + 骗人的展示」。
     *
     * <p>为什么不在定价里接预算：折扣额只落在订单级的 {@code activity_discount_cents}，
     * 同一单多活动时无法拆分到活动，聚合值必然失真；且每候选活动一次聚合查询会拖慢开门计价。
     * 折扣类控量走 {@code userLimit} / {@code ruleConfig.totalOrderLimit}（单数口径）。
     * 券面额可精确预留/释放，预算封顶留给券。
     *
     * <p>不抛 400 是为了兼容存量：老活动带着非零预算再保存时不能让整单编辑失败，直接按 0 收敛。
     */
    private long normalizeBudgetForType(String activityType, long budgetCents) {
        long checked = requireNonNegativeBudget(budgetCents);
        if (checked > 0 && PRICED_ACTIVITY_TYPES.contains(activityType)) {
            log.info("priced activity ignores budget type={} budgetCents={}", activityType, checked);
            return 0L;
        }
        return checked;
    }
}
