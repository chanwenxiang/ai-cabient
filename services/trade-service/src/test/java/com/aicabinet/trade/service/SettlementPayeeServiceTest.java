package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SettlementPayeeAccountDto;
import com.aicabinet.common.dto.SettlementPayeeAccountUpsertRequest;
import com.aicabinet.common.dto.SettlementPayeeDto;
import com.aicabinet.common.dto.SettlementPayeeUpsertRequest;
import com.aicabinet.trade.domain.SettlementPayee;
import com.aicabinet.trade.domain.SettlementPayeeAccount;
import com.aicabinet.trade.mapper.SettlementPayeeAccountMapper;
import com.aicabinet.trade.mapper.SettlementPayeeMapper;
import com.aicabinet.trade.mapper.SiteContractMapper;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.payout.PayoutEncryptionProperties;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SettlementPayeeServiceTest {
    @Mock private SettlementPayeeMapper payeeMapper;
    @Mock private SettlementPayeeAccountMapper accountMapper;
    @Mock private SupplierMapper supplierMapper;
    @Mock private SiteContractMapper siteContractMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;

    private SettlementPayeeService service;

    @BeforeEach
    void setUp() {
        String key = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef"
                .getBytes(StandardCharsets.UTF_8));
        service = new SettlementPayeeService(payeeMapper, accountMapper, supplierMapper,
                siteContractMapper, deviceInfoMapper, merchantScopeService,
                new PayoutFieldCipher(new PayoutEncryptionProperties(key)), permissionService, auditService);
    }

    /** 5-3：范围集合原样下推 SQL（mapper 内 OPERATOR 直判、SITE 经合同子查询），不再全量内存过滤。 */
    @Test
    void list_withoutDeviceFilter_pushesScopeToSql() {
        SettlementPayee operatorIn = payee(1L, "COMPANY", "OPERATOR", "ACTIVE");
        operatorIn.setDeviceId("CAB-IN");
        SettlementPayee siteIn = payee(3L, "COMPANY", "SITE", "ACTIVE");
        siteIn.setSiteContractId(10L);
        SettlementPayee supplier = payee(5L, "COMPANY", "SUPPLIER", "ACTIVE");
        supplier.setSupplierId("SUP-A");
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(java.util.Set.of("CAB-IN"));
        when(payeeMapper.searchFiltered(any(), any(), any(), any(), any(), any(),
                eq(java.util.Set.of("CAB-IN")), eq(false)))
                .thenReturn(List.of(operatorIn, siteIn, supplier));

        List<SettlementPayeeDto> result = service.list(1L, null, null, null, null, null, null);

        assertEquals(List.of(1L, 3L, 5L), result.stream().map(SettlementPayeeDto::payeeId).toList());
        verify(siteContractMapper, never()).selectBatchIds(any());
    }

    /** 5-3：分页走 SQL LIMIT/COUNT（searchPage），sortDir=asc 透传升序。 */
    @Test
    void listPage_usesSqlPageAndSortDir() {
        SettlementPayee a = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        var page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<SettlementPayee>(1, 20, 41);
        page.setRecords(List.of(a));
        when(merchantScopeService.allowedDeviceIds(1L)).thenReturn(null);
        when(payeeMapper.searchPage(any(), any(), any(), any(), any(), any(), any(),
                eq(true), eq(0), eq(20))).thenReturn(page);

        var result = service.listPage(1L, null, null, null, null, null, null, 0, 20, "asc");

        assertEquals(41L, result.total());
        assertEquals(List.of(1L), result.items().stream().map(SettlementPayeeDto::payeeId).toList());
    }

    @Test
    void createAccount_forOutOfScopeOperatorPayee_isRejectedBeforeInsert() {
        SettlementPayee payee = payee(1L, "COMPANY", "OPERATOR", "ACTIVE");
        payee.setDeviceId("CAB-OUT");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(merchantScopeService).requireDeviceAccess(1L, "CAB-OUT");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createAccount(1L, accountRequest("6222020202020202020")));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(accountMapper, never()).insert(any());
    }

    @Test
    void createAccount_forOutOfScopeDisabledPayee_returnsForbiddenBeforeStatus() {
        SettlementPayee payee = payee(1L, "COMPANY", "OPERATOR", "DISABLED");
        payee.setDeviceId("CAB-OUT");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(merchantScopeService).requireDeviceAccess(1L, "CAB-OUT");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createAccount(1L, accountRequest("6222020202020202020")));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(accountMapper, never()).insert(any());
    }

    @Test
    void createAccount_forOutOfScopeTypeMismatch_returnsForbiddenBeforeValidation() {
        SettlementPayee payee = payee(1L, "PERSONAL", "OPERATOR", "ACTIVE");
        payee.setDeviceId("CAB-OUT");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(merchantScopeService).requireDeviceAccess(1L, "CAB-OUT");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createAccount(1L, accountRequest("6222020202020202020")));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(accountMapper, never()).insert(any());
    }

    @Test
    void createAccount_encryptsPlaintextAndReturnsMaskOnly() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        when(accountMapper.selectCount(any())).thenReturn(0L);
        doAnswer(invocation -> {
            SettlementPayeeAccount account = invocation.getArgument(0);
            account.setAccountId(42L);
            return 1;
        }).when(accountMapper).insert(any(SettlementPayeeAccount.class));

        SettlementPayeeAccountDto dto = service.createAccount(1L, accountRequest("6222020202020202020"));

        ArgumentCaptor<SettlementPayeeAccount> captor = ArgumentCaptor.forClass(SettlementPayeeAccount.class);
        verify(accountMapper).insert(captor.capture());
        String cipher = captor.getValue().getAccountNoCipher();
        assertNotEquals("6222020202020202020", cipher);
        assertFalse(cipher.contains("6222020202020202020"));
        assertEquals("****2020", dto.accountNoMask());
        verify(accountMapper).clearDefault(1L);
        verify(accountMapper).updateById(any(SettlementPayeeAccount.class));
    }

    @Test
    void createAccount_rejectsTypeMismatchBeforeEncryptionOrInsert() {
        SettlementPayee payee = payee(1L, "PERSONAL", "SUPPLIER", "ACTIVE");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createAccount(1L, accountRequest("6222020202020202020")));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(accountMapper, never()).insert(any());
    }

    @Test
    void resolveForOffline_rejectsWrongSupplier() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findById(1L)).thenReturn(Optional.of(payee));
        when(accountMapper.findById(42L)).thenReturn(Optional.of(account(42L, 1L, "ACTIVE")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.resolveForOffline(1L, 42L, "SUP-B", null, null));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void resolveForOffline_rejectsAccountFromAnotherPayee() {
        when(payeeMapper.findById(1L)).thenReturn(Optional.of(payee(1L, "COMPANY", "SUPPLIER", "ACTIVE")));
        when(accountMapper.findById(42L)).thenReturn(Optional.of(account(42L, 2L, "ACTIVE")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.resolveForOffline(1L, 42L, "SUP-A", null, null));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void createPayee_rejectsUnknownCategory() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.create(1L, new SettlementPayeeUpsertRequest(
                        "COMPANY", "UNKNOWN", "某公司", null, null, null, null, null, "ACTIVE", null)));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(payeeMapper, never()).insert(any());
    }

    @Test
    void list_rejectsOutOfScopeDeviceBeforeQueryingPayees() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(merchantScopeService).requireDeviceFilter(1L, "CAB-OTHER");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.list(1L, null, null, null, null, null, "CAB-OTHER"));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(payeeMapper, never()).searchFiltered(any(), any(), any(), any(), any(), any(), any(), eq(false));
    }

    @Test
    void updatePayee_withExistingAccounts_cannotChangeType() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        when(supplierMapper.findById("SUP-A")).thenReturn(Optional.of(new com.aicabinet.trade.domain.Supplier()));
        when(accountMapper.findByPayeeId(1L)).thenReturn(List.of(account(42L, 1L, "ACTIVE")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.update(1L, 1L, new SettlementPayeeUpsertRequest(
                        "PERSONAL", "SUPPLIER", "某公司", "SUP-A", null, null, null, null, "ACTIVE", null)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(payeeMapper, never()).updateById(any());
    }

    @Test
    void createAccount_rejectsDemoPlaceholderPrefix() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createAccount(1L, accountRequest("DEMO-ENCRYPTED-PLACEHOLDER-1234")));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(accountMapper, never()).insert(any());
    }

    @Test
    void updatePayee_withExistingAccounts_cannotChangeBinding() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        when(supplierMapper.findById("SUP-B")).thenReturn(Optional.of(new com.aicabinet.trade.domain.Supplier()));
        when(accountMapper.findByPayeeId(1L)).thenReturn(List.of(account(42L, 1L, "ACTIVE")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.update(1L, 1L, new SettlementPayeeUpsertRequest(
                        "COMPANY", "SUPPLIER", "某公司", "SUP-B", null, null, null, null, "ACTIVE", null)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(payeeMapper, never()).updateById(any());
    }

    @Test
    void createAccount_normalizesChannelAndAccountTypeBeforePersistAndResolve() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        when(payeeMapper.findById(1L)).thenReturn(Optional.of(payee));
        when(accountMapper.selectCount(any())).thenReturn(0L);
        ArgumentCaptor<SettlementPayeeAccount> inserted = ArgumentCaptor.forClass(SettlementPayeeAccount.class);
        doAnswer(inv -> {
            SettlementPayeeAccount saved = inv.getArgument(0);
            saved.setAccountId(99L);
            return 1;
        }).when(accountMapper).insert(inserted.capture());

        SettlementPayeeAccountUpsertRequest dirtyCaseReq = new SettlementPayeeAccountUpsertRequest(
                1L, " bank ", " company ", " 对公户 ", "6222020202020202020",
                "工商银行", null, null, null, null, true);

        SettlementPayeeAccountDto dto = service.createAccount(1L, dirtyCaseReq);

        assertEquals("BANK", inserted.getValue().getChannel());
        assertEquals("COMPANY", inserted.getValue().getAccountType());
        assertEquals("BANK", dto.channel());
        assertEquals("COMPANY", dto.accountType());

        when(accountMapper.findById(99L)).thenReturn(Optional.of(inserted.getValue()));
        SettlementPayeeService.OfflinePayeeSnapshot snap =
                service.resolveForOffline(1L, 99L, "SUP-A", null, null);
        assertEquals("BANK", snap.channel());
    }

    private static SettlementPayee payee(Long id, String type, String category, String status) {
        SettlementPayee payee = new SettlementPayee();
        payee.setPayeeId(id);
        payee.setPayeeType(type);
        payee.setCategory(category);
        payee.setPayeeName("测试收款方");
        payee.setStatus(status);
        return payee;
    }

    private static SettlementPayeeAccount account(Long id, Long payeeId, String status) {
        SettlementPayeeAccount account = new SettlementPayeeAccount();
        account.setAccountId(id);
        account.setPayeeId(payeeId);
        account.setAccountType("COMPANY");
        account.setStatus(status);
        // 审计 §10#66：付款只认默认账户，测试基线账户恒为默认（非默认的负向用例单独构造）
        account.setIsDefault(true);
        return account;
    }

    /** 审计 §10#66：非默认的旧卡不能用于付款——否则改卡后仍能打给已替换的账户。 */
    @Test
    void resolveForOffline_rejectsNonDefaultAccount() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findById(1L)).thenReturn(Optional.of(payee));
        SettlementPayeeAccount stale = account(42L, 1L, "ACTIVE");
        stale.setIsDefault(false);
        when(accountMapper.findById(42L)).thenReturn(Optional.of(stale));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.resolveForOffline(1L, 42L, "SUP-A", null, null));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    /** 批次1：收款方停用后存量 ACTIVE 账户不许设默认（默认指向付不出去的主体）。 */
    @Test
    void setDefault_disabledPayeeWithActiveAccount_isRejected() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "DISABLED");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        when(accountMapper.findByIdForUpdate(42L)).thenReturn(Optional.of(account(42L, 1L, "ACTIVE")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.setDefault(1L, 1L, 42L));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(accountMapper, never()).clearDefault(any());
    }

    @Test
    void list_invalidCategory_isBadRequest() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.list(1L, "BAD", null, null, null, null, null));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(payeeMapper, never()).searchFiltered(any(), any(), any(), any(), any(), any(), any(), eq(false));
    }

    @Test
    void resolveForOffline_blankSupplierDoesNotCountAsSubject() {
        SettlementPayee payee = payee(1L, "COMPANY", "OPERATOR", "ACTIVE");
        payee.setDeviceId("CAB-1");
        when(payeeMapper.findById(1L)).thenReturn(Optional.of(payee));
        when(accountMapper.findById(42L)).thenReturn(Optional.of(account(42L, 1L, "ACTIVE")));
        var snap = service.resolveForOffline(1L, 42L, "  ", null, "CAB-1");
        assertEquals(1L, snap.payeeId());
    }

    @Test
    void disableAccount_alreadyDisabledWithStaleDefault_clearsDefault() {
        SettlementPayee payee = payee(1L, "COMPANY", "SUPPLIER", "ACTIVE");
        payee.setSupplierId("SUP-A");
        when(payeeMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(payee));
        SettlementPayeeAccount stale = account(42L, 1L, "DISABLED");
        stale.setIsDefault(true);
        when(accountMapper.findByIdForUpdate(42L)).thenReturn(Optional.of(stale));
        service.disableAccount(1L, 1L, 42L);
        assertFalse(stale.getIsDefault());
        verify(accountMapper).updateById(stale);
    }

    private static SettlementPayeeAccountUpsertRequest accountRequest(String accountNo) {
        return new SettlementPayeeAccountUpsertRequest(1L, "BANK", "COMPANY", "测试收款方",
                accountNo, "招商银行", "广东省", "深圳市", "科技园支行", "123456789012", true);
    }
}
