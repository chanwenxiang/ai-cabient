package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.LineManager;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.domain.PayoutAccountStatus;
import com.aicabinet.trade.mapper.LineManagerMapper;
import com.aicabinet.trade.mapper.LineWithdrawRequestMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payout.PayoutChannel;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConstants;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ⑤ 收款账户在途守卫与幂等/乐观锁回归钉（2026-12-31 用户拍板口径）：
 * 账户被在途提现（PENDING_REVIEW/APPROVED/PAYING）引用时拒绝改账户字段与停用（409），
 * 在账户行锁内复核；setDefault 与新建不受在途拦截；首户强制默认不影响同键回放。
 */
@ExtendWith(MockitoExtension.class)
class PayoutAccountInFlightGuardTest {

    @Mock private PayoutAccountMapper accountMapper;
    @Mock private PayoutFieldCipher cipher;
    @Mock private PayoutChannelRegistry channelRegistry;
    @Mock private MerchantWithdrawRequestMapper withdrawMapper;
    @Mock private LineWithdrawRequestMapper lineWithdrawMapper;
    @Mock private LineManagerMapper lineManagerMapper;
    @Mock private UserInfoMapper userInfoMapper;

    private PayoutAccountService service;

    @BeforeEach
    void setUp() {
        service = new PayoutAccountService(accountMapper, cipher, channelRegistry,
                withdrawMapper, lineWithdrawMapper, lineManagerMapper, userInfoMapper);
        lenient().when(cipher.mask(anyString())).thenAnswer(inv -> {
            String v = inv.getArgument(0);
            return "****" + v.substring(Math.max(0, v.length() - 4));
        });
        lenient().when(cipher.encrypt(anyString(), anyString()))
                .thenAnswer(inv -> "ENC(" + inv.getArgument(0) + ")");
        lenient().when(channelRegistry.find(anyString())).thenReturn(Optional.of(org.mockito.Mockito.mock(PayoutChannel.class)));
        lenient().when(withdrawMapper.countInFlightByPayoutAccountId(anyLong())).thenReturn(0L);
        lenient().when(accountMapper.updateWithVersion(any(), anyInt())).thenReturn(1);
        lenient().when(accountMapper.disableWithVersion(anyLong(), anyInt(), any(), any())).thenReturn(1);
    }

    private static PayoutAccount account(long id, String ownerType, String ownerId) {
        PayoutAccount a = new PayoutAccount();
        a.setAccountId(id);
        a.setOwnerType(ownerType);
        a.setOwnerId(ownerId);
        a.setAccountType(PayoutConstants.PAYEE_TYPE_PERSONAL);
        a.setChannel("WECHAT");
        a.setAccountName("张三");
        a.setAccountNo("ENC(oX8kOldAccountNo123456)");
        a.setAccountNoMask("****1234");
        a.setStatus(PayoutAccountStatus.ACTIVE);
        a.setIsDefault(true);
        a.setVersion(2);
        a.setCreatedAt(Instant.now());
        a.setUpdatedAt(Instant.now());
        return a;
    }

    @Test
    void update_changedAccountNo_withInFlightWithdrawal_rejected409AndNeverPersists() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        when(withdrawMapper.countInFlightByPayoutAccountId(1L)).thenReturn(2L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.update("MERCHANT", "M1", 1L, "PAYEE_TYPE_PERSONAL", "WECHAT", "张三",
                        "oX8kNewAccountNo999999", 2, 10L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("在途提现"));
        verify(accountMapper, never()).updateWithVersion(any(), anyInt());
    }

    @Test
    void update_sameTailDifferentAccountNo_withInFlightWithdrawal_rejected409() {
        // 🔴 P0 回归钉：同尾号换账号（如 6222...1234 → 6228...1234）掩码不变，
        //    旧判据 hasNewNo && mask 变化 会绕过在途守卫，在途单打款回查实时密文把钱打去新账号。
        //    修复后：提交新账号（hasNewNo）即触发守卫，与掩码是否相同无关。
        PayoutAccount acc = account(1L, "MERCHANT", "M1"); // 原掩码 ****1234
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        when(withdrawMapper.countInFlightByPayoutAccountId(1L)).thenReturn(1L);
        // 强制新账号掩码与原掩码完全相同（模拟同尾号）
        when(cipher.mask("oX8kSameTailAccount1234")).thenReturn("****1234");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.update("MERCHANT", "M1", 1L, "PAYEE_TYPE_PERSONAL", "WECHAT", "张三",
                        "oX8kSameTailAccount1234", 2, 10L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("在途提现"));
        // 密文绝不更新（在途期间任何账号变更零写入）
        verify(accountMapper, never()).updateWithVersion(any(), anyInt());
    }

    @Test
    void update_unchangedFields_withInFlightWithdrawal_allowed() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));

        PayoutAccount out = service.update("MERCHANT", "M1", 1L, "PAYEE_TYPE_PERSONAL", "WECHAT", "张三",
                null, 2, 10L);
        assertEquals("张三", out.getAccountName());
        verify(accountMapper).updateWithVersion(any(), eq(2));
        // 字段未变化时无需触发在途查询（也不因存在在途而拒绝幂等保存）
        verify(withdrawMapper, never()).countInFlightByPayoutAccountId(anyLong());
    }

    @Test
    void update_changeAccountNo_noInFlight_encryptsNewCipherAndBumpsVersion() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        when(withdrawMapper.countInFlightByPayoutAccountId(1L)).thenReturn(0L);

        PayoutAccount out = service.update("MERCHANT", "M1", 1L, "PAYEE_TYPE_PERSONAL", "WECHAT", "张三",
                "oX8kNewAccountNo999999", 2, 10L);
        assertEquals("****9999", out.getAccountNoMask()); // 掩码尾号来自新账号而非旧尾号 1234
        assertEquals(3, out.getVersion());
        ArgumentCaptor<PayoutAccount> cap = ArgumentCaptor.forClass(PayoutAccount.class);
        verify(accountMapper).updateWithVersion(cap.capture(), eq(2));
        assertEquals("ENC(oX8kNewAccountNo999999)", cap.getValue().getAccountNo());
    }

    @Test
    void update_crossOwnerAccount_fails404NotFoundBeforeGuard() {
        PayoutAccount acc = account(1L, "MERCHANT", "OTHER-MERCHANT");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.update("MERCHANT", "M1", 1L, "PAYEE_TYPE_PERSONAL", "WECHAT", "张三",
                        "oX8kNewAccountNo999999", 2, 10L));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        verify(withdrawMapper, never()).countInFlightByPayoutAccountId(anyLong());
    }

    @Test
    void disableWithVersion_inFlightReferenced_rejected409() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        when(withdrawMapper.countInFlightByPayoutAccountId(1L)).thenReturn(1L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.disableWithVersion("MERCHANT", "M1", 1L, 2, 10L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(accountMapper, never()).disableWithVersion(anyLong(), anyInt(), any(), any());
        verify(accountMapper, never()).updateById(any(PayoutAccount.class));
    }

    @Test
    void disableWithVersion_noInFlight_usesConditionalCasAndPromotesFallbackDefault() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        PayoutAccount next = account(2L, "MERCHANT", "M1");
        next.setIsDefault(false);
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        when(accountMapper.findActiveByOwner("MERCHANT", "M1")).thenReturn(List.of(next));

        // expectedVersion 传 null 也按当前版本走 CAS，绝不 updateById
        service.disableWithVersion("MERCHANT", "M1", 1L, null, 10L);
        verify(accountMapper).disableWithVersion(eq(1L), eq(2), eq(10L), any(Instant.class));
        verify(accountMapper).clearDefaultExcept("MERCHANT", "M1", "PAYEE_TYPE_PERSONAL", 2L);
        verify(accountMapper).markDefaultActive("MERCHANT", "M1", 2L);
        verify(accountMapper, never()).updateById(any(PayoutAccount.class));
    }

    @Test
    void disableWithVersion_casConflict_returns409() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        when(accountMapper.disableWithVersion(eq(1L), eq(2), any(), any())).thenReturn(0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.disableWithVersion("MERCHANT", "M1", 1L, 2, 10L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void lineManagerAccount_notBlockedByMerchantInFlightGuard() {
        // 线长账户不在⑤商户在途守卫范围内（不顺手改线长行为），守卫计数器根本不被查询
        PayoutAccount acc = account(9L, "LINE_MANAGER", "23");
        when(accountMapper.findByAccountIdForUpdate(9L)).thenReturn(Optional.of(acc));

        service.disableWithVersion("LINE_MANAGER", "23", 9L, 2, 10L);
        verify(withdrawMapper, never()).countInFlightByPayoutAccountId(anyLong());
        verify(accountMapper).disableWithVersion(eq(9L), eq(2), eq(10L), any(Instant.class));
    }

    @Test
    void create_firstAccountForcedDefault_replaySameRequestNoWithAsDefaultFalseSucceeds() {
        // 首户强制 isDefault=true，回放请求仍传 asDefault=false：旧 StepCode 比 isDefault 必 409，现已修
        when(accountMapper.findActiveByOwner("MERCHANT", "M1")).thenReturn(List.of());
        when(accountMapper.insert(any(PayoutAccount.class))).thenAnswer(inv -> {
            PayoutAccount a = inv.getArgument(0);
            a.setAccountId(100L);
            return 1;
        });
        PayoutAccount created = service.create("MERCHANT", "M1", "PAYEE_TYPE_PERSONAL", "WECHAT",
                "张三", "oX8kAccountNo123456", false, 10L, "REQ_FIRST_123");
        assertTrue(created.getIsDefault(), "首个账户必须强制默认");

        // 第二次同 clientRequestNo 同参数回放：命中已有账户直接返回，不重复 insert
        when(accountMapper.findByOwnerAndClientRequestNo("MERCHANT", "M1", "REQ_FIRST_123"))
                .thenReturn(Optional.of(created));
        PayoutAccount replay = service.create("MERCHANT", "M1", "PAYEE_TYPE_PERSONAL", "WECHAT",
                "张三", "oX8kAccountNo123456", false, 10L, "REQ_FIRST_123");
        assertEquals(100L, replay.getAccountId());
        verify(accountMapper, org.mockito.Mockito.times(1)).insert(any(PayoutAccount.class));

        // 同键异参（不同户名）409
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.create("MERCHANT", "M1", "PAYEE_TYPE_PERSONAL", "WECHAT",
                        "李四", "oX8kAccountNo123456", false, 10L, "REQ_FIRST_123"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void resolveForApply_locksRowWhenRequestedAndRejectsDisabled() {
        PayoutAccount acc = account(1L, "MERCHANT", "M1");
        when(accountMapper.findByAccountIdForUpdate(1L)).thenReturn(Optional.of(acc));
        PayoutAccount picked = service.resolveForApply("MERCHANT", "M1", 1L, true);
        assertEquals(1L, picked.getAccountId());

        acc.setStatus("DISABLED");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.resolveForApply("MERCHANT", "M1", 1L, true));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }
}
