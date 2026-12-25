package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLog;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V607 兑换券过期退分：正常退分、重复调用幂等，以及会员不存在（注销/数据缺失）
 * 时不得「认领已落、无标记、积分永久丢失」——必须建异常卡待人工补偿，
 * 建卡不可用则抛错回滚认领待扫描重试，且单张缺失不堵扫描整批。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PointsCouponRefundServiceTest {

    @Mock UserCouponMapper userCouponRepository;
    @Mock MemberMapper memberRepository;
    @Mock MemberPointsLogMapper pointsLogRepository;
    @Mock OpsExceptionService opsExceptionService;
    @Mock PointsCouponRefundService self;

    private PointsCouponRefundService service;

    @BeforeEach
    void setUp() {
        service = new PointsCouponRefundService(
                userCouponRepository, memberRepository, pointsLogRepository, self);
        service.setOpsExceptionService(opsExceptionService);
    }

    private static UserCoupon expiredRedeemCoupon(long couponId, long userId, int pointsCost) {
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(couponId);
        uc.setUserId(userId);
        uc.setStatus("EXPIRED");
        uc.setPointsCost(pointsCost);
        uc.setPointsRefundedAt(null);
        uc.setReceivedAt(Instant.now().minusSeconds(86400));
        return uc;
    }

    private static Member member(long memberId, long userId, int available, int used) {
        Member member = new Member();
        member.setMemberId(memberId);
        member.setUserId(userId);
        member.setAvailablePoints(available);
        member.setUsedPoints(used);
        member.setPendingClawbackPoints(0);
        return member;
    }

    @Test
    void memberAbsent_createsCompensationCard_notCountedAsRefunded() {
        UserCoupon uc = expiredRedeemCoupon(10L, 7L, 300);
        when(userCouponRepository.findById(10L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.claimPointsRefund(eq(10L), any())).thenReturn(1);
        when(memberRepository.findByUserIdForUpdate(7L)).thenReturn(Optional.empty());

        boolean refunded = service.refundForExpiredCoupon(10L);

        assertFalse(refunded, "会员缺失未实际退分，不得计作已退");
        // 异常卡即待补偿标记：同券去重、refs 全空（user_id 有外键，用户可能已注销），
        // userId/积分/处置指引写进 detail 供人工核对
        verify(opsExceptionService).report(
                eq("POINTS_REFUND_MEMBER_ABSENT"), eq("HIGH"),
                argThat(refs -> refs.deviceId() == null && refs.sessionId() == null
                        && refs.orderId() == null && refs.userId() == null),
                eq("COUPON:10"),
                eq("兑换券过期退积分失败：会员不存在待人工补偿"),
                argThat(detail -> detail.contains("couponId=10")
                        && detail.contains("userId=7")
                        && detail.contains("points=300")
                        && detail.contains("points_refunded_at")));
        verify(userCouponRepository, times(1)).claimPointsRefund(eq(10L), any());
        verify(memberRepository, never()).save(any());
        verify(pointsLogRepository, never()).save(any());
    }

    @Test
    void memberAbsentWithoutOpsService_throwsSoClaimRollsBackForRetry() {
        service.setOpsExceptionService(null);
        UserCoupon uc = expiredRedeemCoupon(10L, 7L, 300);
        when(userCouponRepository.findById(10L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.claimPointsRefund(eq(10L), any())).thenReturn(1);
        when(memberRepository.findByUserIdForUpdate(7L)).thenReturn(Optional.empty());

        // 生产中抛错回滚整事务（含 CAS 认领），points_refunded_at 仍为 NULL，扫描可重试；
        // 绝不静默 return true 把积分丢掉
        assertThrows(IllegalStateException.class, () -> service.refundForExpiredCoupon(10L));
        verify(pointsLogRepository, never()).save(any());
    }

    @Test
    void normalRefund_creditsMemberAndWritesLog() {
        UserCoupon uc = expiredRedeemCoupon(10L, 7L, 300);
        Member member = member(1L, 7L, 100, 500);
        when(userCouponRepository.findById(10L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.claimPointsRefund(eq(10L), any())).thenReturn(1);
        when(memberRepository.findByUserIdForUpdate(7L)).thenReturn(Optional.of(member));
        when(pointsLogRepository.existsByMemberAndSource(1L, "REDEEM_REFUND", "COUPON:10"))
                .thenReturn(false);

        boolean refunded = service.refundForExpiredCoupon(10L);

        assertTrue(refunded);
        assertEquals(400, member.getAvailablePoints(), "可用积分退回兑换扣分");
        assertEquals(200, member.getUsedPoints(), "已用积分同步逆转");
        ArgumentCaptor<MemberPointsLog> captor = ArgumentCaptor.forClass(MemberPointsLog.class);
        verify(pointsLogRepository).save(captor.capture());
        assertEquals(300, captor.getValue().getPoints());
        assertEquals("EARN", captor.getValue().getPointsType());
        assertEquals("REDEEM_REFUND", captor.getValue().getSourceType());
        assertEquals("COUPON:10", captor.getValue().getSourceId());
        verify(opsExceptionService, never()).report(
                anyString(), anyString(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void repeatCall_idempotent_noDoubleCredit() {
        UserCoupon uc = expiredRedeemCoupon(10L, 7L, 300);
        Member member = member(1L, 7L, 100, 500);
        when(userCouponRepository.findById(10L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.claimPointsRefund(eq(10L), any())).thenReturn(1);
        when(memberRepository.findByUserIdForUpdate(7L)).thenReturn(Optional.of(member));
        when(pointsLogRepository.existsByMemberAndSource(1L, "REDEEM_REFUND", "COUPON:10"))
                .thenReturn(false);

        assertTrue(service.refundForExpiredCoupon(10L));
        // 模拟首次认领已落库：重复调度/afterCommit 重放读到 points_refunded_at 非空
        uc.setPointsRefundedAt(Instant.now());
        assertFalse(service.refundForExpiredCoupon(10L), "重复调用幂等跳过");

        assertEquals(400, member.getAvailablePoints(), "只退一次");
        verify(userCouponRepository, times(1)).claimPointsRefund(eq(10L), any());
        verify(memberRepository, times(1)).save(any());
        verify(pointsLogRepository, times(1)).save(any());
    }

    @Test
    void batch_memberAbsentDoesNotBlockOthers() {
        UserCoupon absent = expiredRedeemCoupon(10L, 7L, 300);
        UserCoupon normal = expiredRedeemCoupon(11L, 8L, 200);
        Member member = member(2L, 8L, 0, 200);
        when(userCouponRepository.findExpiredPointsRefundCandidates(200))
                .thenReturn(List.of(absent, normal));
        when(userCouponRepository.findById(10L)).thenReturn(Optional.of(absent));
        when(userCouponRepository.findById(11L)).thenReturn(Optional.of(normal));
        when(userCouponRepository.claimPointsRefund(eq(10L), any())).thenReturn(1);
        when(userCouponRepository.claimPointsRefund(eq(11L), any())).thenReturn(1);
        when(memberRepository.findByUserIdForUpdate(7L)).thenReturn(Optional.empty());
        when(memberRepository.findByUserIdForUpdate(8L)).thenReturn(Optional.of(member));
        when(pointsLogRepository.existsByMemberAndSource(2L, "REDEEM_REFUND", "COUPON:11"))
                .thenReturn(false);
        // 扫描经 self 代理逐张开事务；单测把 self 委托回真实实现
        when(self.refundForExpiredCoupon(anyLong()))
                .thenAnswer(inv -> service.refundForExpiredCoupon(inv.getArgument(0)));

        int refunded = service.refundExpiredCouponPoints(200);

        assertEquals(1, refunded, "只计实际退分张数");
        assertEquals(200, member.getAvailablePoints(), "同批正常券照常退分，不被缺失会员堵住");
        verify(opsExceptionService, times(1)).report(
                eq("POINTS_REFUND_MEMBER_ABSENT"), eq("HIGH"), any(),
                eq("COUPON:10"), anyString(), anyString());
    }
}
