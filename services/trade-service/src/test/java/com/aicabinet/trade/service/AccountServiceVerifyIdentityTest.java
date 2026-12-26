package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.common.dto.AccountDto;
import com.aicabinet.common.dto.VerifyIdentityRequest;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.identity.IdentityVerifyClient;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * M-12：实名核验拆段——渠道核验在事务外，落库段短事务复核。
 * 已实名短路不得再调渠道；未实名先核验后落库，mock 不可信结果不得置 verified。
 */
class AccountServiceVerifyIdentityTest {

    private UserInfoMapper userInfoMapper;
    private DistributedLockService lockService;
    private IdentityVerifyClient identityClient;
    private AccountService self;
    private AccountService service;

    private static AccountDto account(boolean verified) {
        return new AccountDto(10001L, "13800000000", "张三", null, false,
                0, 0, 0, verified, false, false, false, false);
    }

    @BeforeEach
    void setUp() {
        userInfoMapper = mock(UserInfoMapper.class);
        lockService = mock(DistributedLockService.class);
        identityClient = mock(IdentityVerifyClient.class);
        self = mock(AccountService.class);
        service = new AccountService(userInfoMapper, mock(UserAccountMapper.class),
                mock(PayScoreService.class), mock(BalanceLedgerService.class), lockService,
                identityClient, mock(BalanceRefundRequestMapper.class),
                mock(UserConsentLogService.class), self);
        when(lockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    @Test
    void alreadyVerified_shortCircuitsWithoutChannelCall() {
        when(self.getAccount(10001L)).thenReturn(account(true));
        AccountDto result = service.verifyIdentity(10001L,
                new VerifyIdentityRequest("张三", "110101199001011234"));
        assertTrue(result.verified());
        verify(identityClient, never()).verify(anyString(), anyString());
        verify(self, never()).applyVerifiedIdentity(anyLong(), any(), any());
    }

    @Test
    void unverified_verifiesThenApplies() {
        when(self.getAccount(10001L)).thenReturn(account(false));
        var outcome = new IdentityVerifyClient.VerifyOutcome(true, false);
        when(identityClient.verify("张三", "110101199001011234")).thenReturn(outcome);
        when(self.applyVerifiedIdentity(eq(10001L), any(), eq(outcome))).thenReturn(account(true));
        AccountDto result = service.verifyIdentity(10001L,
                new VerifyIdentityRequest("张三", "110101199001011234"));
        assertTrue(result.verified());
        verify(identityClient).verify("张三", "110101199001011234");
    }

    @Test
    void apply_mockOutcome_recordsNameButNotVerified() {
        UserInfo user = new UserInfo();
        user.setUserId(10001L);
        when(userInfoMapper.findByIdForUpdate(10001L)).thenReturn(Optional.of(user));
        when(userInfoMapper.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(self.getAccount(10001L)).thenReturn(account(false));
        service.applyVerifiedIdentity(10001L,
                new VerifyIdentityRequest(" 张三 ", "110101199001011234"),
                new IdentityVerifyClient.VerifyOutcome(true, true));
        assertEquals("张三", user.getName());
        assertEquals(false, user.isVerified());
    }
}
