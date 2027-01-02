package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantPayoutAccountCreateRequest;
import com.aicabinet.common.dto.MerchantPayoutAccountUpdateRequest;
import com.aicabinet.common.dto.PayoutAccountDto;
import com.aicabinet.trade.domain.OpsRole;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ⑤ 商户收款账户服务：仅商户管理员（角色+功能码双查）、子孙商户归属 fail-closed、上级代发起审计、
 * 出参/日志/审计不出明文账号。
 */
@ExtendWith(MockitoExtension.class)
class MerchantPayoutAccountServiceTest {

    private static final String PLAIN_NO = "oX8kPlainSecretAccount99";

    @Mock private PayoutAccountService payoutAccountService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private OpsUserMerchantMapper userMerchantMapper;
    @Mock private OpsUserRoleMapper userRoleMapper;
    @Mock private OpsRoleMapper roleMapper;
    @Mock private AdminAuditService auditService;

    private MerchantPayoutAccountService service;

    @BeforeEach
    void setUp() {
        service = new MerchantPayoutAccountService(payoutAccountService, permissionService,
                merchantScopeService, userMerchantMapper, userRoleMapper, roleMapper, auditService);
        lenient().when(userMerchantMapper.findByIdUserId(10L))
                .thenReturn(List.of(new OpsUserMerchant(10L, "M1")));
        lenient().when(userRoleMapper.findByIdUserId(10L)).thenReturn(List.of(new OpsUserRole(10L, 1L)));
        lenient().when(roleMapper.findById(1L)).thenReturn(Optional.of(role("merchant")));
    }

    private static OpsRole role(String roleKey) {
        OpsRole r = new OpsRole();
        r.setRoleId(1L);
        r.setRoleKey(roleKey);
        return r;
    }

    private static PayoutAccount account(long id, String ownerId, String mask) {
        PayoutAccount a = new PayoutAccount();
        a.setAccountId(id);
        a.setOwnerType("MERCHANT");
        a.setOwnerId(ownerId);
        a.setAccountType("PAYEE_TYPE_PERSONAL");
        a.setChannel("WECHAT");
        a.setAccountName("张三");
        a.setAccountNo("CIPHER:" + PLAIN_NO);
        a.setAccountNoMask(mask);
        a.setStatus("ACTIVE");
        a.setIsDefault(true);
        a.setVersion(0);
        a.setCreatedAt(Instant.now());
        return a;
    }

    private static MerchantPayoutAccountCreateRequest createReq(String merchantId, String requestNo) {
        return new MerchantPayoutAccountCreateRequest(merchantId, "PAYEE_TYPE_PERSONAL", "WECHAT",
                "张三", PLAIN_NO, true, requestNo);
    }

    @Test
    void nonAdminRole_evenWithPermissionCode_rejected403AndNeverCreates() {
        when(roleMapper.findById(1L)).thenReturn(Optional.of(role("replenisher"))); // 店员角色
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.create(10L, createReq("M1", "REQ_ACCT_123")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(permissionService).requirePermission(10L, "merchant:wallet:payout-account");
        verify(payoutAccountService, never()).create(anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(Boolean.class), anyLong(), anyString());
    }

    @Test
    void missingFunctionPerm_propagatesBeforeRoleAndWrite() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无功能权限"))
                .when(permissionService).requirePermission(10L, "merchant:wallet:payout-account");
        assertThrows(ResponseStatusException.class, () -> service.create(10L, createReq("M1", "REQ_ACCT_123")));
        verify(payoutAccountService, never()).create(anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(Boolean.class), anyLong(), anyString());
    }

    @Test
    void dtoRecord_neverExposesAccountNoField_andListReturnsMaskOnly() {
        List<String> components = Arrays.stream(PayoutAccountDto.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();
        assertFalse(components.contains("accountNo"), "DTO 记录分量绝不能含 accountNo");
        assertTrue(components.contains("accountNoMask"));

        when(payoutAccountService.listByOwner("MERCHANT", "M1"))
                .thenReturn(List.of(account(5L, "M1", "****9999")));
        List<PayoutAccountDto> list = service.list(10L, "M1");
        assertEquals(1, list.size());
        assertEquals("****9999", list.get(0).accountNoMask());
    }

    @Test
    void versionField_passedThroughForOptimisticLock() {
        PayoutAccount a = account(5L, "M1", "****9999");
        a.setVersion(7);
        when(payoutAccountService.listByOwner("MERCHANT", "M1")).thenReturn(List.of(a));
        assertEquals(7, service.list(10L, "M1").get(0).version());
    }

    @Test
    void superiorMerchantAdmin_onBehalfDescendant_auditsBothMerchantsAndMaskOnly() {
        when(userMerchantMapper.findByIdUserId(10L))
                .thenReturn(List.of(new OpsUserMerchant(10L, "PARENT")));
        when(merchantScopeService.allowedMerchantIds(10L)).thenReturn(Set.of("PARENT", "CHILD"));
        PayoutAccount created = account(8L, "CHILD", "****9999");
        when(payoutAccountService.create(eq("MERCHANT"), eq("CHILD"), anyString(), eq("WECHAT"),
                eq("张三"), eq(PLAIN_NO), any(Boolean.class), eq(10L), eq("REQ_ACCT_999")))
                .thenReturn(created);

        PayoutAccountDto dto = service.create(10L, createReq("CHILD", "REQ_ACCT_999"));
        assertEquals(8L, dto.accountId());
        assertEquals("****9999", dto.accountNoMask());

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLog(eq(10L), eq("MERCHANT_PAYOUT_ACCOUNT_CREATE"),
                eq("PAYOUT_ACCOUNT"), eq("8"), detail.capture());
        String logText = detail.getValue();
        assertTrue(logText.contains("owner=MERCHANT/CHILD"), logText);
        assertTrue(logText.contains("actorMerchantId=PARENT"), logText);
        assertTrue(logText.contains("mask=****9999"), logText);
        assertFalse(logText.contains(PLAIN_NO), "审计日志绝不含明文账号");
    }

    @Test
    void unrelatedMerchantTarget_rejected403FailClosed() {
        when(userMerchantMapper.findByIdUserId(10L))
                .thenReturn(List.of(new OpsUserMerchant(10L, "M1")));
        when(merchantScopeService.allowedMerchantIds(10L)).thenReturn(Set.of("M1", "M1-SUB"));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.create(10L, createReq("M-STRANGER", "REQ_ACCT_123")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void concurrentDuplicateKey_outsideTx_replaysWithoutErrorOrDuplicateAudit() {
        PayoutAccount existing = account(77L, "M1", "****9999");
        when(payoutAccountService.create(eq("MERCHANT"), eq("M1"), anyString(), anyString(),
                anyString(), anyString(), any(Boolean.class), eq(10L), eq("REQ_ACCT_DUP")))
                .thenThrow(new DuplicateKeyException("uk_payout_account_client_request"));
        when(payoutAccountService.findByClientRequestNo("MERCHANT", "M1", "REQ_ACCT_DUP"))
                .thenReturn(Optional.of(existing));
        when(payoutAccountService.replayCreateByRequestNo("MERCHANT", "M1", "REQ_ACCT_DUP",
                "PAYEE_TYPE_PERSONAL", "WECHAT", "张三", PLAIN_NO)).thenReturn(existing);

        PayoutAccountDto dto = service.create(10L, createReq("M1", "REQ_ACCT_DUP"));
        assertEquals(77L, dto.accountId());
        // 回放分支不再写第二条 CREATE 审计
        verify(auditService, never()).appendLog(eq(10L), eq("MERCHANT_PAYOUT_ACCOUNT_CREATE"),
                anyString(), anyString(), anyString());
    }

    @Test
    void duplicateKey_notFromClientRequestNo_reportsDuplicateAccountConflictNotFakeConcurrency() {
        when(payoutAccountService.create(eq("MERCHANT"), eq("M1"), anyString(), anyString(),
                anyString(), anyString(), any(Boolean.class), eq(10L), eq("REQ_ACCT_DUP2")))
                .thenThrow(new DuplicateKeyException("uk_payout_account_owner_channel_mask"));
        when(payoutAccountService.findByClientRequestNo("MERCHANT", "M1", "REQ_ACCT_DUP2"))
                .thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.create(10L, createReq("M1", "REQ_ACCT_DUP2")));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("不可重复绑定"), ex.getReason());
        verify(payoutAccountService, never()).replayCreateByRequestNo(anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void multiMerchantWithoutExplicitMerchantId_rejected400() {
        when(userMerchantMapper.findByIdUserId(10L)).thenReturn(List.of(
                new OpsUserMerchant(10L, "M1"), new OpsUserMerchant(10L, "M2")));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.update(10L, 1L, new MerchantPayoutAccountUpdateRequest(
                        null, "PAYEE_TYPE_PERSONAL", "WECHAT", "张三", null, 1)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void disable_crossMerchantOwnedAccountDelegatesOwnerScopedCheck() {
        service.disable(10L, "M1", 12L, 3);
        verify(payoutAccountService).disableWithVersion("MERCHANT", "M1", 12L, 3, 10L);
        verify(permissionService).requirePermission(10L, "merchant:wallet:payout-account");
    }
}
