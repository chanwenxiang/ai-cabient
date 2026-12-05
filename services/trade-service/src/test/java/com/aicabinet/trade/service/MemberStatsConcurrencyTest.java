package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.mapper.MemberLevelRuleMapper;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MemberStatsConcurrencyTest {

    @Mock private MemberMapper memberRepository;
    @Mock private MemberLevelRuleMapper levelRuleRepository;
    @Mock private MemberPointsLogMapper pointsLogRepository;
    @Mock private RechargeOrderMapper rechargeOrderRepository;
    @Mock private UserInfoMapper userInfoMapper;
    @Mock private DistributedLockService distributedLockService;

    private MemberService memberService;

    @BeforeEach
    void setUp() {
        memberService = new MemberService(memberRepository, levelRuleRepository, pointsLogRepository,
                rechargeOrderRepository, userInfoMapper, distributedLockService, (invitee, inviter, order) -> null, null);
    }

    @Test
    void createMember_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MemberService.memberUserLockKey(200L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> memberService.createMember(200L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void clawbackPointsOnRefund_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MemberService.memberUserLockKey(201L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> memberService.clawbackPointsOnRefund(201L, 100, "O-2", "R-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    // P1-7（2026-12-04）：原 updateMemberStats_unlocksLockAfterSuccess 用例已随
    // MemberService.updateMemberStats 一起删除 —— 该入口是 onOrderPaid 之前的旧路径，
    // 生产零调用且没有幂等闸（同一单重放会把累计消费双计）。铁律 62：删功能同步删钉住它的用例。
}
