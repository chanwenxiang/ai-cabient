package com.aicabinet.trade.service;

import com.aicabinet.trade.config.RiskControlProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.RiskEvent;
import com.aicabinet.trade.domain.UserBlacklist;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 2026-12-24 业务规则：黑名单解耦总开关、纠纷驳回降级、邀请去重/月上限、充值自动补扣。 */
class RiskMarketingRulesTest {

    private RiskControlService riskService(boolean enabled, UserBlacklistMapper blacklist,
                                           RiskEventMapper riskEvents) {
        return new RiskControlService(new RiskControlProperties(enabled, 5, 3), blacklist,
                riskEvents, mock(ShoppingSessionMapper.class), new ObjectMapper(),
                mock(DistributedLockService.class));
    }

    @Test
    void blacklist_enforcedEvenWhenRiskDisabled() {
        UserBlacklistMapper blacklist = mock(UserBlacklistMapper.class);
        UserBlacklist bl = new UserBlacklist();
        bl.setUserId(1001L);
        bl.setReason("manual");
        when(blacklist.findById(1001L)).thenReturn(Optional.of(bl));
        RiskControlService svc = riskService(false, blacklist, mock(RiskEventMapper.class));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> svc.validateCanOpenDoor(1001L, "DEV1"));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void disputeCreated_neverAutoBlacklists() {
        UserBlacklistMapper blacklist = mock(UserBlacklistMapper.class);
        RiskEventMapper riskEvents = mock(RiskEventMapper.class);
        RiskControlService svc = riskService(true, blacklist, riskEvents);

        svc.onDisputeCreated(1001L, "S1");

        verify(blacklist, never()).save(any());
        ArgumentCaptor<RiskEvent> cap = ArgumentCaptor.forClass(RiskEvent.class);
        verify(riskEvents).save(cap.capture());
        assertEquals("DISPUTE_CREATED", cap.getValue().getEventType());
    }

    @Test
    void disputeRejected_atThreshold_degradesWithoutBlacklist() {
        UserBlacklistMapper blacklist = mock(UserBlacklistMapper.class);
        RiskEventMapper riskEvents = mock(RiskEventMapper.class);
        when(riskEvents.countByUserIdAndEventTypeAndCreatedAtAfter(eq(1001L), eq("DISPUTE_REJECTED"), any()))
                .thenReturn(3L);
        when(riskEvents.countByUserIdAndEventTypeAndCreatedAtAfter(eq(1001L), eq("DISPUTE_DEGRADED"), any()))
                .thenReturn(0L);
        RiskControlService svc = riskService(true, blacklist, riskEvents);

        svc.onDisputeRejected(1001L, "S1");

        verify(blacklist, never()).save(any());
        ArgumentCaptor<RiskEvent> cap = ArgumentCaptor.forClass(RiskEvent.class);
        verify(riskEvents, org.mockito.Mockito.times(3)).save(cap.capture());
        List<String> types = cap.getAllValues().stream().map(RiskEvent::getEventType).toList();
        assertTrue(types.contains("DISPUTE_DEGRADED"));
        assertTrue(types.contains("DISPUTE_BLACKLIST_REVIEW"));
    }

    @Test
    void decayedCount_dropsOneWithFloorZero() {
        assertEquals(2, UnpaidDunningService.decayedCount(3));
        assertEquals(0, UnpaidDunningService.decayedCount(0));
        assertEquals(0, UnpaidDunningService.decayedCount(null));
    }

    @Test
    void bind_samePhoneAlreadyInvited_rejected() {
        MemberMapper members = mock(MemberMapper.class);
        InviteCouponIssuer issuer = mock(InviteCouponIssuer.class);
        SystemConfigService config = mock(SystemConfigService.class);
        UserInfoMapper users = mock(UserInfoMapper.class);
        when(config.getBoolean(MemberInviteService.KEY_ENABLED, false)).thenReturn(true);
        Member me = member(10001L, "MYCODE23", null, 0);
        Member inviter = member(20002L, "INV23456", null, 3);
        when(members.findByUserId(10001L)).thenReturn(Optional.of(me));
        when(members.findByInviteCode("INV23456")).thenReturn(Optional.of(inviter));
        UserInfo self = user(10001L, "13800000000");
        UserInfo other = user(30003L, "13800000000");
        when(users.findById(10001L)).thenReturn(Optional.of(self));
        when(users.findAllByPhoneNumber("13800000000")).thenReturn(List.of(self, other));
        when(members.findByUserIds(List.of(30003L)))
                .thenReturn(List.of(member(30003L, "OTHER234", 20002L, 1)));
        MemberInviteService svc = new MemberInviteService(members, issuer, config);
        svc.setUserInfoRepository(users);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> svc.bind(10001L, "INV23456"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(members, never()).bindInviter(anyLong(), anyLong(), any());
    }

    @Test
    void settle_issuesNewcomerAfterFirstOrder_andRespectsInviterMonthlyCap() {
        MemberMapper members = mock(MemberMapper.class);
        InviteCouponIssuer issuer = mock(InviteCouponIssuer.class);
        SystemConfigService config = mock(SystemConfigService.class);
        UserCouponMapper coupons = mock(UserCouponMapper.class);
        when(config.getBoolean(MemberInviteService.KEY_ENABLED, false)).thenReturn(true);
        when(config.getPositiveLimit(MemberInviteService.KEY_INVITER_MONTHLY_CAP, 20)).thenReturn(20);
        when(coupons.countByUserIdAndSourceRefPrefixSince(eq(20002L),
                eq(InviteCouponIssuer.SOURCE_REF_INVITER_PREFIX), any(Instant.class))).thenReturn(20L);
        MemberInviteService svc = new MemberInviteService(members, issuer, config);
        svc.setUserCouponRepository(coupons);

        Long result = svc.settleInviterReward(10001L, 20002L, "O-1");

        assertEquals(null, result);
        verify(issuer).issue(10001L, InviteCouponIssuer.CODE_NEWCOMER);
        verify(issuer, never()).issueInviterReward(anyLong(), anyLong());
    }

    @Test
    void autoCollect_collectsOldestFirstAndStopsOnInsufficient() {
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        UnpaidOrderService unpaid = mock(UnpaidOrderService.class);
        NotificationService notify = mock(NotificationService.class);
        CabinetOrder o1 = order("O1", 500);
        CabinetOrder o2 = order("O2", 900);
        when(orders.findPendingByUserIdOldestFirst(1001L, 5)).thenReturn(List.of(o1, o2));
        when(unpaid.collectByUser(1001L, "O2", "BALANCE"))
                .thenThrow(new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "insufficient"));
        UnpaidAutoCollectService svc = new UnpaidAutoCollectService(orders, unpaid, notify);

        assertEquals(1, svc.collectPendingAfterCredit(1001L));
        verify(unpaid).collectByUser(1001L, "O1", "BALANCE");
        verify(notify).notifyConsumer(eq(1001L), eq("unpaid_auto_collected"), any(), eq("ORDER"), eq("O1"));
    }

    private static Member member(Long userId, String code, Long invitedBy, int orderCount) {
        Member m = new Member();
        m.setUserId(userId);
        m.setInviteCode(code);
        m.setInvitedBy(invitedBy);
        m.setOrderCount(orderCount);
        return m;
    }

    private static UserInfo user(Long userId, String phone) {
        UserInfo u = new UserInfo();
        u.setUserId(userId);
        u.setPhoneNumber(phone);
        return u;
    }

    private static CabinetOrder order(String orderId, int totalCents) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId(orderId);
        o.setUserId(1001L);
        o.setTotalAmountCents(totalCents);
        o.setStatus("PENDING");
        return o;
    }
}
