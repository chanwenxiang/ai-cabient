package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLot;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.MemberPointsLotMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/**
 * V618（C12）：积分过期按批次 FIFO 判据钉测。
 *
 * <p>旧事故形态：到期 EARN 面额 100、用户已花掉旧积分、余额 10 来自新批次，
 * 到期日按面额扣余额 ⇒ 新积分被清零（多扣）。新口径：消费 FIFO 冲批次剩余，
 * 过期只扣到期批次剩余——到期批次剩多少过期多少，其余批次不动。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PointsExpiryPartialTest {

    @Mock MemberPointsLogMapper pointsLogRepository;
    @Mock MemberMapper memberRepository;
    @Mock MemberPointsLotMapper lotRepository;
    @Mock NotificationService notificationService;
    @Mock ScheduledTaskService taskService;

    private PointsExpiryScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new PointsExpiryScheduler(
                pointsLogRepository, memberRepository, notificationService, null, taskService);
        scheduler.setLotRepository(lotRepository);
        scheduler.setPointsLotService(new PointsLotService(lotRepository));
        org.mockito.Mockito.lenient()
                .when(lotRepository.markExpiryRemindedIfRemaining(
                        org.mockito.ArgumentMatchers.anyLong(), any())).thenReturn(1);
    }

    private static Member member(long memberId, long userId, int available) {
        Member m = new Member();
        m.setMemberId(memberId);
        m.setUserId(userId);
        m.setAvailablePoints(available);
        m.setExpiredPoints(0);
        return m;
    }

    private static MemberPointsLot lot(long lotId, long memberId, int earned, int remaining,
                                       Instant expireAt) {
        MemberPointsLot lot = new MemberPointsLot();
        lot.setLotId(lotId);
        lot.setMemberId(memberId);
        lot.setEarnedPoints(earned);
        lot.setRemainingPoints(remaining);
        lot.setExpiredPoints(0);
        lot.setExpireAt(expireAt);
        lot.setCreatedAt(Instant.now().minus(300, ChronoUnit.DAYS));
        return lot;
    }

    @Test
    void expire_onlyDueLotRemaining_newerLotUntouched() {
        Instant past = Instant.now().minus(1, ChronoUnit.DAYS);
        Instant future = Instant.now().plus(300, ChronoUnit.DAYS);
        // 旧批次面额 100 已花 90 只剩 10 到期；新批次 100 未到期。余额 110。
        MemberPointsLot due = lot(1L, 1L, 100, 10, past);
        MemberPointsLot newer = lot(2L, 1L, 100, 100, future);
        Member member = member(1L, 10001L, 110);
        when(lotRepository.findDueLots(any(), anyInt())).thenReturn(List.of(due));
        when(lotRepository.findRemainingByMemberId(1L)).thenReturn(List.of(due, newer));
        when(memberRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(member));

        int affected = scheduler.expire();

        assertEquals(1, affected);
        assertEquals(100, member.getAvailablePoints(), "只过期到期批次剩余 10，不得按面额扣 100");
        assertEquals(10, member.getExpiredPoints());
        assertEquals(0, due.getRemainingPoints());
        assertEquals(10, due.getExpiredPoints());
        assertNotNull(due.getExpiredAt());
        assertEquals(100, newer.getRemainingPoints(), "未到期批次不得被动");
    }

    @Test
    void expire_dueLotFullySpent_expiresNothing() {
        Instant past = Instant.now().minus(1, ChronoUnit.DAYS);
        // 到期批次已被 FIFO 花光（remaining=0 不入选），余额全来自新批次
        MemberPointsLot newer = lot(2L, 1L, 100, 100, Instant.now().plus(300, ChronoUnit.DAYS));
        Member member = member(1L, 10001L, 100);
        when(lotRepository.findDueLots(any(), anyInt())).thenReturn(List.of());
        when(memberRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(member));

        assertEquals(0, scheduler.expire());
        assertEquals(100, member.getAvailablePoints());
        assertEquals(100, newer.getRemainingPoints());
    }

    /** 提醒金额按临期批次剩余（实际将过期量），不按获得面额虚高。 */
    @Test
    void remind_amountIsLotRemainingNotEarnedFace() {
        Instant future = Instant.now().plus(3, ChronoUnit.DAYS);
        MemberPointsLot lot = lot(1L, 1L, 100, 30, future);
        when(lotRepository.findExpiringBetween(any(), any())).thenReturn(List.of(lot));
        when(memberRepository.findById(1L)).thenReturn(Optional.of(member(1L, 10001L, 30)));
        org.mockito.ArgumentCaptor<java.util.Map> vars =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);

        int reminded = scheduler.remind(7);

        assertEquals(1, reminded);
        org.mockito.Mockito.verify(notificationService).notifyConsumer(
                org.mockito.ArgumentMatchers.eq(10001L),
                org.mockito.ArgumentMatchers.eq("points_expiring"),
                vars.capture(),
                org.mockito.ArgumentMatchers.eq("POINTS"),
                org.mockito.ArgumentMatchers.eq("expire-1"));
        assertEquals("30", vars.getValue().get("points"), "面额 100 已花 70，只提醒将过期的 30");
        assertNotNull(lot.getRemindedAt());
        org.mockito.Mockito.verify(lotRepository, org.mockito.Mockito.never()).save(any());
    }

    /** 发送失败不标记已提醒（可重试）、不计数；其余成员照常。 */
    @Test
    void remind_singleNotificationFailure_notMarkedAndOthersStillProcessed() {
        Instant future = Instant.now().plus(3, ChronoUnit.DAYS);
        MemberPointsLot first = lot(1L, 1L, 100, 100, future);
        MemberPointsLot second = lot(2L, 2L, 50, 50, future);
        when(lotRepository.findExpiringBetween(any(), any())).thenReturn(List.of(first, second));
        when(memberRepository.findById(1L)).thenReturn(Optional.of(member(1L, 10001L, 100)));
        when(memberRepository.findById(2L)).thenReturn(Optional.of(member(2L, 10002L, 50)));
        org.mockito.Mockito.doThrow(new IllegalStateException("通知落库失败"))
                .when(notificationService)
                .notifyConsumer(org.mockito.ArgumentMatchers.eq(10001L),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString());

        int reminded = scheduler.remind(7);

        assertEquals(1, reminded, "失败者不计已提醒");
        assertNull(first.getRemindedAt(), "发送失败不得标记已提醒，下一轮重试");
        assertNotNull(second.getRemindedAt(), "另一成员必须照常标记已提醒");
    }

    /** scan 层：单条通知失败不整批回滚，其余照常；任务结果记 FAILED（R19-B 部分失败诚实化）。 */
    @Test
    void scan_singleNotificationFailure_othersProcessedAndFinishesFailed() {
        org.springframework.test.util.ReflectionTestUtils.setField(scheduler, "self", scheduler);
        when(taskService.tryBegin(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        Instant future = Instant.now().plus(3, ChronoUnit.DAYS);
        MemberPointsLot first = lot(1L, 1L, 100, 100, future);
        MemberPointsLot second = lot(2L, 2L, 50, 50, future);
        when(lotRepository.findExpiringBetween(any(), any())).thenReturn(List.of(first, second));
        when(lotRepository.findDueLots(any(), anyInt())).thenReturn(List.of());
        when(memberRepository.findById(1L)).thenReturn(Optional.of(member(1L, 10001L, 100)));
        when(memberRepository.findById(2L)).thenReturn(Optional.of(member(2L, 10002L, 50)));
        org.mockito.Mockito.doThrow(new IllegalStateException("通知落库失败"))
                .when(notificationService)
                .notifyConsumer(org.mockito.ArgumentMatchers.eq(10001L),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString());

        scheduler.scan();

        assertNull(first.getRemindedAt(), "发送失败不得标记已提醒");
        assertNotNull(second.getRemindedAt(), "另一成员必须照常标记已提醒");
        org.mockito.Mockito.verify(taskService).finish(
                org.mockito.ArgumentMatchers.eq("points-expiry"),
                org.mockito.ArgumentMatchers.eq("FAILED"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong());
    }

    /** R19-B：单会员毒丸只失败自己，其余会员照常过期，失败计数冒泡。 */
    @Test
    void expire_poisonMemberDoesNotBlockOthers() {
        Instant past = Instant.now().minus(1, ChronoUnit.DAYS);
        MemberPointsLot bad = lot(1L, 1L, 100, 100, past);
        MemberPointsLot good = lot(2L, 2L, 50, 50, past);
        Member goodMember = member(2L, 10002L, 50);
        when(lotRepository.findDueLots(any(), anyInt())).thenReturn(List.of(bad, good));
        when(memberRepository.findByIdForUpdate(1L))
                .thenThrow(new IllegalStateException("毒丸会员"));
        when(memberRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(goodMember));
        when(lotRepository.findRemainingByMemberId(2L)).thenReturn(List.of(good));

        int[] outcome = scheduler.expireWithOutcome();

        assertEquals(1, outcome[0], "好会员必须照常过期");
        assertEquals(1, outcome[1], "毒丸会员计入失败");
        assertEquals(0, goodMember.getAvailablePoints());
    }

    /** scan/remind/expire 整批不得带事务（单条失败即整批回滚）；单会员 expireOneMember 必须带（行锁）。 */
    @Test
    void scanAndRemind_mustNotCarryTransactionalAnnotation() throws Exception {
        assertNull(PointsExpiryScheduler.class.getMethod("scan")
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                "scan 又带上了 @Transactional —— 整批回滚 + 台账 SUCCESS 的回归");
        assertNull(PointsExpiryScheduler.class.getMethod("remind", int.class)
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                "remind 又带上了 @Transactional —— 单条通知失败会把整批标 rollback-only");
        assertNull(PointsExpiryScheduler.class.getMethod("expire")
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                "expire 整批带事务 —— 单会员毒丸整批回滚、全员积分永不过期（R19-B）");
        assertNotNull(PointsExpiryScheduler.class.getMethod("expireOneMember", Long.class, Instant.class)
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                "expireOneMember 必须保留事务：findByIdForUpdate 行锁不能丢");
    }
}
