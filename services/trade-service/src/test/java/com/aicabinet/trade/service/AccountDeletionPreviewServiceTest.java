package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AccountDeletionPreviewDto;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** 第二轮审查 #13：注销前资产清单与阻断项（与 deleteOwnAccount 守卫同口径）。 */
@ExtendWith(MockitoExtension.class)
class AccountDeletionPreviewServiceTest {

    @Mock private UserInfoMapper userInfoRepository;
    @Mock private UserAccountMapper userAccountRepository;
    @Mock private MemberMapper memberRepository;
    @Mock private UserCouponMapper userCouponRepository;
    @Mock private BalanceRefundRequestMapper balanceRefundRequestMapper;
    @Mock private NewcomerCooldownService newcomerCooldownService;

    private AccountDeletionPreviewService service;

    @BeforeEach
    void setUp() {
        service = new AccountDeletionPreviewService(userInfoRepository, userAccountRepository,
                memberRepository, userCouponRepository, balanceRefundRequestMapper,
                newcomerCooldownService);
        when(newcomerCooldownService.cooldownDays()).thenReturn(180);
    }

    private UserInfo activeUser() {
        UserInfo user = new UserInfo();
        user.setUserId(7L);
        user.setStatus("ACTIVE");
        user.setPayscoreEnabled(false);
        return user;
    }

    @Test
    void preview_listsVoidedAssetsAndNoBlockersWhenClean() {
        when(userInfoRepository.findById(7L)).thenReturn(Optional.of(activeUser()));
        UserAccount account = new UserAccount();
        account.setBalanceCents(0);
        account.setFrozenCents(0);
        when(userAccountRepository.findById(7L)).thenReturn(Optional.of(account));
        Member member = new Member();
        member.setAvailablePoints(320);
        member.setTotalPoints(1000);
        member.setMemberLevel("GOLD");
        when(memberRepository.findByUserId(7L)).thenReturn(Optional.of(member));
        when(userCouponRepository.countUnusedNotExpired(eq(7L), any())).thenReturn(2L);
        when(balanceRefundRequestMapper.countByUserIdAndStatus(7L, "PROCESSING")).thenReturn(0L);

        AccountDeletionPreviewDto preview = service.preview(7L);

        assertTrue(preview.canDelete());
        assertEquals(320, preview.availablePoints());
        assertEquals(2, preview.unusedCouponCount());
        assertEquals("GOLD", preview.memberLevel());
        assertEquals(180, preview.newcomerCooldownDays());
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("积分")));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("180")));
    }

    @Test
    void preview_blockersMirrorDeleteGuards() {
        UserInfo user = activeUser();
        user.setPayscoreEnabled(true);
        when(userInfoRepository.findById(7L)).thenReturn(Optional.of(user));
        UserAccount account = new UserAccount();
        account.setBalanceCents(500);
        account.setFrozenCents(0);
        when(userAccountRepository.findById(7L)).thenReturn(Optional.of(account));
        when(memberRepository.findByUserId(7L)).thenReturn(Optional.empty());
        when(userCouponRepository.countUnusedNotExpired(eq(7L), any())).thenReturn(0L);
        when(balanceRefundRequestMapper.countByUserIdAndStatus(7L, "PROCESSING")).thenReturn(1L);

        AccountDeletionPreviewDto preview = service.preview(7L);

        assertFalse(preview.canDelete());
        assertEquals(3, preview.blockers().size());
    }
}
