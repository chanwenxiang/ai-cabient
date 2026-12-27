package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 优惠券临期提醒：到期前 3 天推送一次，避免过期浪费。 */
@Service
public class CouponExpiryReminderScheduler {
    private static final String COUPON_EXPIRY_REMIND = "coupon-expiry-remind";


    private static final Logger log = LoggerFactory.getLogger(CouponExpiryReminderScheduler.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZONE);

    private final UserCouponMapper couponRepository;
    private final CouponDefinitionMapper definitionRepository;
    private final NotificationService notificationService;
        /** 经 Spring 代理调用本类方法（remind 已刻意不带事务，保留注入以免改动构造签名）。 */
    private final CouponExpiryReminderScheduler self;
    private final ScheduledTaskService taskService;

    public CouponExpiryReminderScheduler(UserCouponMapper couponRepository,
                                         CouponDefinitionMapper definitionRepository,
                                         NotificationService notificationService,
                                         @Lazy CouponExpiryReminderScheduler self,
                                         ScheduledTaskService taskService) {
        this.couponRepository = couponRepository;
        this.definitionRepository = definitionRepository;
        this.notificationService = notificationService;
        this.self = self;
        this.taskService = taskService;
    }

    /**
     * R19-9 同族（2026-12-12）：**故意不加方法级 {@code @Transactional}**。
     *
     * <p>旧实现 scan/remind 都带事务，而 {@code notifyConsumer} 内部的 {@code persistInAppLog}
     * 是 REQUIRED：单条通知落库抛错即把共享事务标 rollback-only，remind 的 catch 吞掉后
     * {@code finish(SUCCESS)} 以 REQUIRES_NEW 先提交，外层提交再抛 UnexpectedRollbackException
     * ⇒ 整批提醒标记回滚而运营台记 SUCCESS。现在两处都不开事务，单条失败只影响单条。
     */
    @Scheduled(cron = "0 5 0,6,12,18 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void scan() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(COUPON_EXPIRY_REMIND, 600)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "本次无临期优惠券";
        try {
            int[] outcome = self.remindWithOutcome(3);
            int reminded = outcome[0];
            int failures = outcome[1];
            summary = (reminded <= 0 && failures <= 0 ? "本次无临期优惠券" : "临期提醒 " + reminded + " 人")
                    + (failures > 0 ? "，失败 " + failures + " 人" : "");
            // 逐用户隔离执行，但失败必须冒泡到任务台账（旧实现吞成 SUCCESS，运营无从发现）
            failed = failures > 0;
            if (reminded > 0) {
                log.info("coupon expiry remind users={} failures={}", reminded, failures);
            }
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(COUPON_EXPIRY_REMIND, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!finished) {
                taskService.finish(COUPON_EXPIRY_REMIND, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        }
    }

    /** 刻意不带事务（成因同 {@link #scan()}）：单条通知落库失败不得把整批提醒标记拖进回滚。 */
    public int remind(int remindDays) {
        return remindWithOutcome(remindDays)[0];
    }

    /** @return [提醒人数, 失败人数]；逐用户隔离，失败计数冒泡给任务台账。 */
    public int[] remindWithOutcome(int remindDays) {
        Instant now = Instant.now();
        Instant end = now.plus(remindDays, ChronoUnit.DAYS);
        List<UserCoupon> coupons = couponRepository.findByStatusAndExpireAtBetween("UNUSED", now, end);
        Map<Long, List<UserCoupon>> byUser = new LinkedHashMap<>();
        for (UserCoupon c : coupons) {
            byUser.computeIfAbsent(c.getUserId(), k -> new ArrayList<>()).add(c);
        }
        int remindedUsers = 0;
        int failures = 0;
        for (Map.Entry<Long, List<UserCoupon>> e : byUser.entrySet()) {
            // 逐用户隔离：券名查询/通知/标记任一步抛错只影响该用户，不堵整批。
            try {
                // V618（C13）：汇总该用户全部临期券发一条——旧实现只报第一张券名/到期日，
                // 却把其余券一并标记已提醒，用户永远不知道还有别的券要过期。
                // 券名按发券快照（C7），快照缺失回落定义名；同名去重但张数如实报。
                List<String> names = new ArrayList<>();
                Instant earliest = null;
                for (UserCoupon c : e.getValue()) {
                    String name = c.getSnapshotCouponName();
                    if (name == null || name.isBlank()) {
                        CouponDefinition def = c.getCouponDefId() == null
                                ? null
                                : definitionRepository.findById(c.getCouponDefId()).orElse(null);
                        name = def != null ? def.getCouponName() : "优惠券";
                    }
                    if (!names.contains(name)) {
                        names.add(name);
                    }
                    if (c.getExpireAt() != null && (earliest == null || c.getExpireAt().isBefore(earliest))) {
                        earliest = c.getExpireAt();
                    }
                }
                String couponName = String.join("、", names)
                        + (e.getValue().size() > 1 ? "（共" + e.getValue().size() + "张）" : "");
                String expireAt = earliest != null ? DATE_FMT.format(earliest) : "";
                UserCoupon first = e.getValue().get(0);
                notificationService.notifyConsumer(
                        e.getKey(),
                        "coupon_expiring",
                        Map.of("couponName", couponName, "expireAt", expireAt,
                                "couponCount", String.valueOf(e.getValue().size())),
                        "COUPON",
                        first.getCouponId() == null ? null : String.valueOf(first.getCouponId()));
                for (UserCoupon c : e.getValue()) {
                    // 定向 CAS 只写 reminded_at（status='UNUSED' AND reminded_at IS NULL）：
                    // 通知期间券被核销/撤销时 CAS 返回 0，绝不全字段 save 复活已核销券。
                    if (couponRepository.markExpiryRemindedIfUnused(c.getCouponId(), now) == 1) {
                        c.setRemindedAt(now);
                    }
                }
                remindedUsers++;
            } catch (Exception ex) {
                // 发送/标记失败不计已提醒，下一轮扫描重试；失败计数冒泡任务结果。
                failures++;
                log.warn("coupon expiry remind failed userId={} coupons={}",
                        e.getKey(), e.getValue().size(), ex);
            }
        }
        return new int[]{remindedUsers, failures};
    }
}
