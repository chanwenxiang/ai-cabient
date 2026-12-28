package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UserRecallResult;
import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 沉睡用户召回：定向发券 + 通知触达，形成「分析→触达→召回」闭环。 */
@Service
public class UserRecallService {

    private static final Logger log = LoggerFactory.getLogger(UserRecallService.class);
    private static final int MAX_RECALL_USERS = 1000;

    private final UserBehaviorAnalyticsService behaviorAnalyticsService;
    private final CouponService couponService;
    private final CouponDefinitionMapper couponDefinitionRepository;
    private final NotificationService notificationService;
    private final DistributedLockService distributedLockService;

    /** V621：对照组/冷却骨架（可选 setter 注入，避免改构造器签名打挂测试桩）。 */
    private RecallExperimentService recallExperimentService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecallExperimentService(RecallExperimentService recallExperimentService) {
        this.recallExperimentService = recallExperimentService;
    }

    public UserRecallService(UserBehaviorAnalyticsService behaviorAnalyticsService,
                             CouponService couponService,
                             CouponDefinitionMapper couponDefinitionRepository,
                             NotificationService notificationService,
                             DistributedLockService distributedLockService) {
        this.behaviorAnalyticsService = behaviorAnalyticsService;
        this.couponService = couponService;
        this.couponDefinitionRepository = couponDefinitionRepository;
        this.notificationService = notificationService;
        this.distributedLockService = distributedLockService;
    }

    /**
     * MA-099：锁只防并发不防顺序重放——双击=同批用户每人多发一张券。
     * 请求体带 requestId 时按幂等键去重（10 分钟窗，获锁即标记、不释放）；
     * 未带键时退化为同券 60 秒短窗去重，挡住双击/重试风暴。
     */
    @Transactional
    public UserRecallResult recall(Long operatorId, String requestId, Long couponDefId,
                                   Integer days, List<Long> userIds) {
        if (couponDefId == null || couponDefId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择召回优惠券");
        }
        // 显式名单先校验再占幂等键：非法名单烧掉 requestId 后改对了也重试不了
        if (userIds != null && userIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userIds 必须为正整数");
        }
        if (requestId != null && !requestId.isBlank()) {
            if (!distributedLockService.tryLock(recallRequestKey(requestId.trim()), 600, 0)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该召回请求已受理（requestId 重复），请勿重复提交；如需再次召回请换 requestId");
            }
        } else if (!distributedLockService.tryLock(recallWindowKey(couponDefId), 60, 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "同券召回间隔过短（60 秒内已触发过），如确需立即再次召回请在请求中携带 requestId");
        }
        return runWithRecallCouponLock(couponDefId,
                () -> doRecall(operatorId, requestId, couponDefId, days, userIds));
    }

    private UserRecallResult doRecall(Long operatorId, String requestId, Long couponDefId,
                                      Integer days, List<Long> userIds) {
        CouponDefinition def = couponDefinitionRepository.findByIdForUpdate(couponDefId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "优惠券不存在"));
        if (!"ACTIVE".equalsIgnoreCase(def.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该优惠券已停用");
        }

        boolean explicitTargets = userIds != null && !userIds.isEmpty();
        List<Long> targets;
        if (explicitTargets) {
            targets = userIds.stream().distinct().toList();
            // 显式名单超限不得静默截断：调用方以为全发、实际只发前 1000
            if (targets.size() > MAX_RECALL_USERS) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "单次召回最多 " + MAX_RECALL_USERS + " 人，请分批");
            }
        } else {
            // 沉睡口径恒为末单 30~90 天前，与页面窗口 days 无关：固定 summary(30)，
            // 避免把运营选的 7/90 天窗口误记成 dormant_days 污染对照实验元数据
            targets = behaviorAnalyticsService.summary(30).dormantUsers().stream()
                    .map(r -> r.userId())
                    .distinct()
                    .toList();
        }
        if (targets.isEmpty()) {
            return new UserRecallResult(0, 0);
        }

        // V621：10% 对照组不发只记录 + 30 天冷却拦截；无实验服务（测试桩）时保持旧行为全发
        RecallExperimentService.RecallPlan plan = recallExperimentService == null ? null
                : recallExperimentService.plan(operatorId, requestId, couponDefId, explicitTargets ? null : 30, targets);
        List<Long> sendTargets = plan == null ? targets : plan.treatmentUserIds();
        if (sendTargets.isEmpty()) {
            log.info("user recall all held coupon={} targets={} control={} cooldown={}",
                    couponDefId, targets.size(),
                    plan == null ? 0 : plan.controlCount(),
                    plan == null ? 0 : plan.cooldownSkippedCount());
            return new UserRecallResult(0, 0);
        }

        String couponName = def.getCouponName() == null ? "优惠券" : def.getCouponName();
        var issuedCoupons = couponService.batchIssue(operatorId, couponDefId, sendTargets);

        java.util.List<Long> notifiedUserIds = new java.util.ArrayList<>();
        for (Long userId : sendTargets) {
            try {
                notificationService.notifyConsumer(
                        userId,
                        "user_recall",
                        Map.of("couponName", couponName),
                        "RECALL",
                        null);
                notifiedUserIds.add(userId);
            } catch (Exception e) {
                log.warn("user recall notification failed userId={}", userId, e);
            }
        }
        if (plan != null) {
            recallExperimentService.markIssued(plan.batchId(), sendTargets,
                    issuedCoupons.stream().map(c -> c.couponId()).toList(), notifiedUserIds);
        }
        log.info("user recall issued coupon={} users={} notified={} control={} cooldown={}",
                couponDefId, issuedCoupons.size(), notifiedUserIds.size(),
                plan == null ? 0 : plan.controlCount(),
                plan == null ? 0 : plan.cooldownSkippedCount());
        return new UserRecallResult(issuedCoupons.size(), notifiedUserIds.size());
    }

    static String recallCouponLockKey(long couponDefId) {
        return "user-recall:coupon:" + couponDefId;
    }

    static String recallRequestKey(String requestId) {
        return "user-recall:req:" + requestId;
    }

    static String recallWindowKey(long couponDefId) {
        return "user-recall:win:" + couponDefId;
    }

    private <T> T runWithRecallCouponLock(long couponDefId, Supplier<T> action) {
        String lockKey = recallCouponLockKey(couponDefId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "召回处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }
}
