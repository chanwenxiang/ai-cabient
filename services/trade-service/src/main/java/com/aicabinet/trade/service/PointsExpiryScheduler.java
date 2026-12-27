package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLog;
import com.aicabinet.trade.domain.MemberPointsLot;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 积分过期管理：到期前 N 天提醒，到期后把可用积分结转至过期并写日志。
 */
@Service
public class PointsExpiryScheduler {
    private static final String POINTS_EXPIRY = "points-expiry";


    private static final Logger log = LoggerFactory.getLogger(PointsExpiryScheduler.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZONE);

    private final MemberPointsLogMapper pointsLogRepository;
    private final MemberMapper memberRepository;
    private final NotificationService notificationService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final PointsExpiryScheduler self;
    private final ScheduledTaskService taskService;
    /** V607：兑换券过期退分扫描（可选 setter 注入，避免改构造器签名）。 */
    private PointsCouponRefundService pointsCouponRefundService;
    /** V607：会员权益冻结到期复核扫描（可选 setter 注入同上）。 */
    private MemberService memberService;
    /** V618（C12）：积分批次账（可选 setter 注入同上；生产必装配，提醒/过期按批次走）。 */
    private com.aicabinet.trade.mapper.MemberPointsLotMapper lotRepository;
    private PointsLotService pointsLotService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLotRepository(com.aicabinet.trade.mapper.MemberPointsLotMapper lotRepository) {
        this.lotRepository = lotRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsLotService(PointsLotService pointsLotService) {
        this.pointsLotService = pointsLotService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsCouponRefundService(PointsCouponRefundService pointsCouponRefundService) {
        this.pointsCouponRefundService = pointsCouponRefundService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMemberService(MemberService memberService) {
        this.memberService = memberService;
    }

    public PointsExpiryScheduler(MemberPointsLogMapper pointsLogRepository,
                                 MemberMapper memberRepository,
                                 NotificationService notificationService,
                                 @Lazy PointsExpiryScheduler self,
                                 ScheduledTaskService taskService) {
        this.pointsLogRepository = pointsLogRepository;
        this.memberRepository = memberRepository;
        this.notificationService = notificationService;
        this.self = self;
        this.taskService = taskService;
    }

    /**
     * R19-9 同族（2026-12-12）：**故意不加方法级 {@code @Transactional}**。
     *
     * <p>旧实现 scan 带事务、remind 也带事务（经 self 代理 REQUIRED 加入同一事务），而
     * {@code notificationService.notifyConsumer} 内部的 {@code persistInAppLog} 也是 REQUIRED：
     * 单条通知落库抛错就把共享事务标成 rollback-only，remind 的 catch 又把它吞掉，
     * {@code finish(SUCCESS)} 以 REQUIRES_NEW 先提交 ⇒ 外层提交再抛 UnexpectedRollbackException：
     * 整批提醒标记与积分过期结转一次性回滚，运营台却记 SUCCESS，每 6 小时重演。
     * 现在 scan/remind 都不开事务：每条通知落库自成短事务，单条失败只影响单条。
     * R19-B：{@link #expire()} 也不再整批开事务——逐会员经 {@link #expireOneMember}
     * 独立事务（{@code findByIdForUpdate} 行锁保留），单会员毒丸不再整批回滚堵死全员过期。
     */
    @Scheduled(cron = "0 5 0,6,12,18 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void scan() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(POINTS_EXPIRY, 600)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "本次无积分提醒或过期";
        try {
            int[] remindOutcome = self.remindWithOutcome(7);
            int[] expireOutcome = self.expireWithOutcome();
            int reminded = remindOutcome[0];
            int expired = expireOutcome[0];
            // V607 搭车扫描（各自短事务、单条失败不影响积分过期主流程，下一轮重试）：
            // ① 兑换券已过期未退分 ⇒ 退回积分；② 会员权益冻结到期 ⇒ 复核降档/解冻
            int[] couponOutcome = refundExpiredCouponPointsQuietly();
            int[] benefitOutcome = reviewDueBenefitFreezesQuietly();
            int failures = remindOutcome[1] + expireOutcome[1] + couponOutcome[1] + benefitOutcome[1];
            summary = "提醒 " + reminded + " 人，过期结转 " + expired + " 人"
                    + "，兑换券过期退分 " + couponOutcome[0] + " 张"
                    + "，权益冻结复核 " + benefitOutcome[0] + " 人"
                    + (failures > 0 ? "，失败 " + failures + " 项" : "");
            // R19-B：逐条失败隔离执行但冒泡记 FAILED（此前吞成 0/只打日志，台账恒 SUCCESS）。
            failed = failures > 0;
            if (reminded > 0 || expired > 0) {
                log.info("points expiry scan reminded={} expired={}", reminded, expired);
            }
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(POINTS_EXPIRY, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!finished) {
                taskService.finish(POINTS_EXPIRY, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        }
    }

    /** @return [退分数, 失败数] */
    private int[] refundExpiredCouponPointsQuietly() {
        if (pointsCouponRefundService == null) {
            return new int[]{0, 0};
        }
        try {
            return new int[]{pointsCouponRefundService.refundExpiredCouponPoints(200), 0};
        } catch (Exception e) {
            log.error("expired coupon points refund scan failed", e);
            return new int[]{0, 1};
        }
    }

    /** @return [复核数, 失败数] */
    private int[] reviewDueBenefitFreezesQuietly() {
        if (memberService == null) {
            return new int[]{0, 0};
        }
        int reviewed = 0;
        int failures = 0;
        try {
            for (Member member : memberRepository.findBenefitFreezeDue(Instant.now(), 200)) {
                try {
                    memberService.reviewBenefitFreeze(member.getUserId());
                    reviewed++;
                } catch (Exception e) {
                    failures++;
                    log.error("benefit freeze review failed userId={}", member.getUserId(), e);
                }
            }
        } catch (Exception e) {
            failures++;
            log.error("benefit freeze review scan failed", e);
        }
        return new int[]{reviewed, failures};
    }

    /**
     * 到期前 remindDays 提醒一次，返回提醒的用户数。
     *
     * <p>刻意不带事务（同 {@link #scan()} 的成因）：本方法若开事务，单条通知落库失败就会把
     * 整批标成 rollback-only，catch 吞掉后提交处抛 UnexpectedRollbackException ⇒ 整批提醒标记回滚。
     * 不开事务时每条通知落库、每行 remindedAt 各自提交，单条失败只影响单条。
     */
    public int remind(int remindDays) {
        return remindWithOutcome(remindDays)[0];
    }

    /** @return [提醒人数, 失败人数] */
    public int[] remindWithOutcome(int remindDays) {
        Instant now = Instant.now();
        Instant end = now.plus(remindDays, ChronoUnit.DAYS);
        // V618（C12）：按批次提醒——金额 = 临期批次剩余之和（已花掉的部分不在剩余里，
        // 不再按 EARN 面额虚高）；发送失败不标记已提醒，下一轮重试。
        List<MemberPointsLot> lots = lotRepository == null
                ? List.of() : lotRepository.findExpiringBetween(now, end);
        Map<Long, List<MemberPointsLot>> byMember = new LinkedHashMap<>();
        for (MemberPointsLot lot : lots) {
            byMember.computeIfAbsent(lot.getMemberId(), k -> new ArrayList<>()).add(lot);
        }
        int remindedUsers = 0;
        int failures = 0;
        for (Map.Entry<Long, List<MemberPointsLot>> e : byMember.entrySet()) {
            Long memberId = e.getKey();
            // R19-B：逐会员隔离——会员查询/标记保存抛错此前在通知 try 之外，毒丸堵整批提醒。
            try {
            Member member = memberRepository.findById(memberId).orElse(null);
            if (member == null || member.getUserId() == null) {
                continue;
            }
            int points = e.getValue().stream()
                    .mapToInt(l -> Math.max(0, l.getRemainingPoints()))
                    .sum();
            if (points <= 0) {
                continue;
            }
            Instant expireAt = e.getValue().stream()
                    .map(MemberPointsLot::getExpireAt)
                    .filter(java.util.Objects::nonNull)
                    .min(Instant::compareTo)
                    .orElse(end);
            try {
                notificationService.notifyConsumer(
                        member.getUserId(),
                        "points_expiring",
                        Map.of("points", String.valueOf(points), "expireAt", DATE_FMT.format(expireAt)),
                        "POINTS",
                        "expire-" + memberId);
            } catch (Exception ex) {
                // 发送失败不标记、不计数，下一轮扫描重试（旧实现失败也标记，提醒永久丢失）
                failures++;
                log.warn("points expiry remind failed member={}", memberId, ex);
                continue;
            }
            for (MemberPointsLot lot : e.getValue()) {
                // 定向 CAS 只写 reminded_at/updated_at：全字段 save 会把扫描快照的
                // remaining_points 写回，恢复通知期间已被消费冲减的积分。
                if (lotRepository.markExpiryRemindedIfRemaining(lot.getLotId(), now) == 1) {
                    lot.setRemindedAt(now);
                    lot.setUpdatedAt(now);
                }
            }
            remindedUsers++;
            } catch (Exception ex) {
                failures++;
                log.warn("points expiry remind member failed member={}", memberId, ex);
            }
        }
        return new int[]{remindedUsers, failures};
    }

    /**
     * 过期结转（V618 C12 批次口径）：只扣到期批次的剩余量。
     * 旧实现按到期 EARN 面额扣可用余额——用户已花掉旧积分、余额来自新批次时，
     * 到期日会把新积分扣掉（多扣清零）。现在消费已按 FIFO 冲减批次剩余，
     * 到期批次剩余多少就过期多少，其余批次与余额不受影响。
     */
    public int expire() {
        return expireWithOutcome()[0];
    }

    /**
     * R19-B：整批不再包一个事务——此前单会员毒丸（对账/保存抛错）整批回滚，
     * 其余会员积分永不过期且每 6 小时重演。逐会员独立事务 + 隔离，失败计数冒泡。
     *
     * @return [过期结转人数, 失败人数]
     */
    public int[] expireWithOutcome() {
        Instant now = Instant.now();
        if (lotRepository == null) {
            return new int[]{0, 0};
        }
        Map<Long, List<MemberPointsLot>> byMember = new LinkedHashMap<>();
        for (MemberPointsLot lot : lotRepository.findDueLots(now, 2000)) {
            byMember.computeIfAbsent(lot.getMemberId(), k -> new ArrayList<>()).add(lot);
        }
        PointsExpiryScheduler proxy = self != null ? self : this;
        int affected = 0;
        int failures = 0;
        for (Long memberId : byMember.keySet()) {
            try {
                if (proxy.expireOneMember(memberId, now)) {
                    affected++;
                }
            } catch (Exception e) {
                failures++;
                log.error("points expire failed member={}", memberId, e);
            }
        }
        return new int[]{affected, failures};
    }

    /** 单会员过期结转独立事务（行锁 findByIdForUpdate 在此事务内）。 */
    @Transactional
    public boolean expireOneMember(Long memberId, Instant now) {
        return expireMemberLots(memberId, now);
    }

    private boolean expireMemberLots(Long memberId, Instant now) {
        Member member = memberRepository.findByIdForUpdate(memberId).orElse(null);
        if (member == null) {
            return false;
        }
        // 对账兜底：旁路增减造成的批次/余额漂移先收敛（多余批次 FIFO 冲减视为已消费），
        // 再按收敛后的到期批次剩余结转，绝不多扣。
        if (pointsLotService != null) {
            pointsLotService.reconcile(member);
        }
        List<MemberPointsLot> due = lotRepository.findRemainingByMemberId(memberId).stream()
                .filter(l -> l.getExpireAt() != null && !l.getExpireAt().isAfter(now))
                .toList();
        int dueRemaining = due.stream().mapToInt(l -> Math.max(0, l.getRemainingPoints())).sum();
        int available = nz(member.getAvailablePoints());
        int actualExpire = Math.min(available, dueRemaining);
        if (actualExpire <= 0) {
            return false;
        }
        member.setAvailablePoints(available - actualExpire);
        member.setExpiredPoints(nz(member.getExpiredPoints()) + actualExpire);
        member.setUpdatedAt(now);
        memberRepository.save(member);
        int remaining = actualExpire;
        for (MemberPointsLot lot : due) {
            if (remaining <= 0) {
                break;
            }
            int take = Math.min(Math.max(0, lot.getRemainingPoints()), remaining);
            if (take <= 0) {
                continue;
            }
            lot.setRemainingPoints(lot.getRemainingPoints() - take);
            lot.setExpiredPoints(nz(lot.getExpiredPoints()) + take);
            if (lot.getRemainingPoints() <= 0) {
                lot.setExpiredAt(now);
            }
            lot.setUpdatedAt(now);
            lotRepository.save(lot);
            syncEarnLogExpired(lot, take, now);
            remaining -= take;
        }
        writeExpireLog(memberId, actualExpire, now);
        return true;
    }

    /** 同步来源 EARN 流水的已过期量（历史读面/对账口径保持一致）。 */
    private void syncEarnLogExpired(MemberPointsLot lot, int take, Instant now) {
        if (lot.getSourceLogId() == null) {
            return;
        }
        pointsLogRepository.findById(lot.getSourceLogId()).ifPresent(logRow -> {
            int total = nz(logRow.getExpiredPoints()) + take;
            logRow.setExpiredPoints(total);
            if (logRow.getPoints() != null && total >= logRow.getPoints()) {
                logRow.setExpiredAt(now);
            }
            pointsLogRepository.save(logRow);
        });
    }

    private void writeExpireLog(Long memberId, int actualExpire, Instant now) {
        MemberPointsLog expireLog = new MemberPointsLog();
        expireLog.setMemberId(memberId);
        expireLog.setPoints(-actualExpire);
        expireLog.setPointsType("EXPIRE");
        expireLog.setSourceType("EXPIRE");
        expireLog.setSourceId("points-expire-" + DATE_FMT.format(now));
        expireLog.setDescription("积分过期");
        expireLog.setExpiredAt(now);
        pointsLogRepository.save(expireLog);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
