package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.SiteRentBill;
import com.aicabinet.trade.mapper.SiteContractMapper;
import com.aicabinet.trade.mapper.SiteRentBillMapper;
import com.aicabinet.trade.mapper.SiteRentSplitRuleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-27 回归钉：租金账单的**读写两侧**都必须过操作者设备范围。
 *
 * <p>🔴 缺陷（2026-12-04 取证）：{@code markPaid} / {@code voidBill} 原先只有
 * {@code requirePermission(operatorId, "ops:org:edit")} + {@code requireBill(billId)}，
 * <b>没有任何设备范围校验</b>（构造函数里连 {@code MerchantScopeService} 都没注入）。
 * 而 {@code OpsDeviceScopeInterceptor} 只拦路径里的 {@code {deviceId}}，
 * {@code /site-rent-bills/{billId}/pay} 不被覆盖 ⇒ 任何持该权限的受限运营都能把
 * <b>其他片区</b>的对外付款登记为「已付 + 凭证号」，付款事实可被伪造且无范围告警。
 * {@code list} 同样不带范围下推 ⇒ 可读全部合同租金账单（含金额、收款账户掩码）。</p>
 *
 * <p>范式对齐 {@code MachinePayeeBillService} 在 R19-3 专门补的 {@code requireDeviceAccess}。</p>
 */
class SiteRentBillScopeTest {

    private static final Long OPERATOR = 9001L;
    private static final Long BILL_ID = 7001L;
    private static final String OTHER_DEVICE = "DEV-OTHER-片区";

    private SiteRentBillMapper billMapper;
    private MerchantScopeService merchantScopeService;
    private SiteRentBillService service;

    @BeforeEach
    void setUp() {
        billMapper = mock(SiteRentBillMapper.class);
        merchantScopeService = mock(MerchantScopeService.class);
        service = new SiteRentBillService(
                billMapper,
                mock(SiteContractMapper.class),
                mock(SiteRentSplitRuleMapper.class),
                mock(PermissionService.class),
                mock(AdminAuditService.class),
                mock(DistributedLockService.class),
                mock(FeeBillMonthResolver.class),
                mock(SettlementPayeeService.class),
                merchantScopeService,
                null);

        SiteRentBill bill = new SiteRentBill();
        bill.setBillId(BILL_ID);
        bill.setDeviceId(OTHER_DEVICE);
        bill.setStatus("UNPAID");
        bill.setAmountCents(120000);
        // requireBill 走的是 default 方法 selectByIdForUpdate（内部才调 Raw），
        // 而 mock 的 default 方法默认不执行真实实现 ⇒ 必须直接给 default 方法打桩，
        // 否则 Optional.ofNullable(null) 会变成 404，判据就测不到范围校验了。
        when(billMapper.selectByIdForUpdate(BILL_ID)).thenReturn(Optional.of(bill));
    }

    /** 🔴 主判据：越权标记已付必须 403，且**不得**落库（付款事实不可被伪造）。 */
    @Test
    void markPaid_outOfScopeDevice_isRejected() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "PERMISSION_DENIED"))
                .when(merchantScopeService).requireDeviceAccess(eq(OPERATOR), eq(OTHER_DEVICE));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.markPaid(OPERATOR, BILL_ID, 41L, 42L, "V-001", Instant.now(), "remark"));
        assertEquals(403, ex.getStatusCode().value(), "越权标记已付必须 403，实际：" + ex.getStatusCode());
        verify(billMapper, never()).updateById(any());
    }

    /** 🔴 作废同样是资金处置动作，必须同判据。 */
    @Test
    void voidBill_outOfScopeDevice_isRejected() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "PERMISSION_DENIED"))
                .when(merchantScopeService).requireDeviceAccess(eq(OPERATOR), eq(OTHER_DEVICE));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.voidBill(OPERATOR, BILL_ID));
        assertEquals(403, ex.getStatusCode().value(), "越权作废必须 403，实际：" + ex.getStatusCode());
        verify(billMapper, never()).updateById(any());
    }

    /**
     * 🔴 范围校验必须**在状态判断之前**生效。
     *
     * <p>若先判状态再判范围，越权者可以靠「已作废/已付」的早退分支拿到账单 DTO
     * （金额、收款账户掩码）——那仍然是越权读。判据是「任何分支都先过范围」。</p>
     */
    @Test
    void scopeIsCheckedBeforeStatusBranches_evenForVoidBill() {
        SiteRentBill voided = new SiteRentBill();
        voided.setBillId(BILL_ID);
        voided.setDeviceId(OTHER_DEVICE);
        voided.setStatus("VOID"); // 早退分支：原实现直接 return toDto(bill)
        when(billMapper.selectByIdForUpdate(BILL_ID)).thenReturn(Optional.of(voided));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "PERMISSION_DENIED"))
                .when(merchantScopeService).requireDeviceAccess(eq(OPERATOR), eq(OTHER_DEVICE));

        assertThrows(ResponseStatusException.class, () -> service.voidBill(OPERATOR, BILL_ID));
    }

    /**
     * 🔴 list 的范围必须**下推到 SQL**，不是查全量再内存过滤。
     *
     * <p>内存过滤会造成窗口截断（分页总数错、翻页漏数据）。判据：受限账号的 deviceIds
     * 必须原样传给 mapper。</p>
     */
    @Test
    void list_pushesDeviceScopeDownToMapper() {
        FeeBillMonthResolver monthResolver = mock(FeeBillMonthResolver.class);
        when(monthResolver.clampPage(anyInt())).thenReturn(1);
        when(monthResolver.clampPageSize(anyInt())).thenReturn(20);
        SiteRentBillService scopedService = new SiteRentBillService(
                billMapper, mock(SiteContractMapper.class), mock(SiteRentSplitRuleMapper.class),
                mock(PermissionService.class), mock(AdminAuditService.class),
                mock(DistributedLockService.class), monthResolver,
                mock(SettlementPayeeService.class), merchantScopeService, null);

        java.util.Set<String> allowed = java.util.Set.of("DEV-MINE");
        when(merchantScopeService.allowedDeviceIds(OPERATOR)).thenReturn(allowed);
        // searchPage 新增 overdueBeforeMonth 参数（逾期口径），桩/验证须对齐八参重载
        when(billMapper.searchPage(any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20));

        scopedService.list(OPERATOR, null, null, null, 1, 20);

        verify(billMapper).searchPage(any(), any(), any(), eq(allowed), any(), any(), anyInt(), anyInt());
    }

    /** 🔴 受限账号范围内一台柜机都没有 ⇒ 空页，**绝不能**退化成「查全部」。 */
    @Test
    void list_emptyScope_doesNotFallBackToAll() {
        FeeBillMonthResolver monthResolver = mock(FeeBillMonthResolver.class);
        when(monthResolver.clampPage(anyInt())).thenReturn(1);
        when(monthResolver.clampPageSize(anyInt())).thenReturn(20);
        SiteRentBillService scopedService = new SiteRentBillService(
                billMapper, mock(SiteContractMapper.class), mock(SiteRentSplitRuleMapper.class),
                mock(PermissionService.class), mock(AdminAuditService.class),
                mock(DistributedLockService.class), monthResolver,
                mock(SettlementPayeeService.class), merchantScopeService, null);

        when(merchantScopeService.allowedDeviceIds(OPERATOR)).thenReturn(java.util.Set.of());

        // mapper 的空集分支直接返回空页（不拼 IN 谓词）
        when(billMapper.searchPage(any(), any(), any(), eq(java.util.Set.<String>of()), any(), any(), anyInt(), anyInt()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20));

        scopedService.list(OPERATOR, null, null, null, 1, 20);
        verify(billMapper).searchPage(any(), any(), any(), eq(java.util.Set.<String>of()), any(), any(), anyInt(), anyInt());
    }

    /**
     * 空集下推时 mapper 必须直接返回空页 —— 钉住「空集 ≠ 不加谓词」这个易错点。
     *
     * <p>用 {@code CALLS_REAL_METHODS}：要验的是 {@code searchPage} 这个 default 方法**自己的分支**，
     * 普通 mock 会把 default 方法一起 mock 掉（返回 null），那样测的就不是实现了。</p>
     */
    @Test
    void mapper_emptyDeviceIds_returnsEmptyPageWithoutQuery() {
        SiteRentBillMapper realMapper = mock(SiteRentBillMapper.class, org.mockito.Mockito.CALLS_REAL_METHODS);

        var page = realMapper.searchPage(null, null, null, java.util.Set.of(), 1, 20);

        assertEquals(0, page.getTotal(), "空集范围必须返回空页（total=0），不能退化成查全部");
        verify(realMapper, never()).selectPage(any(), any());
    }

    // 注：刻意**不**测「null = 全局不限」分支 —— 它要走到 selectPage，而 selectPage 同样是
    // BaseMapper 的 default 方法，CALLS_REAL_METHODS 下会执行真实实现并 NPE。
    // 该分支的正确性由 list_pushesDeviceScopeDownToMapper 间接覆盖（service 层把集合原样下推）；
    // 真正易错的是「空集退化成查全部」，上面那条已钉住。
}
