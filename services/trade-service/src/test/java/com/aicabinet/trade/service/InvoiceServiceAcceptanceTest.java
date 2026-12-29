package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateInvoiceRequest;
import com.aicabinet.common.dto.MerchantTaxProfileDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.InvoiceRequest;
import com.aicabinet.trade.domain.MerchantTaxProfile;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.InvoiceRequestMapper;
import com.aicabinet.trade.mapper.MerchantTaxProfileMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V604：企业抬头强制税号、受理承诺时限、受理文案、开具前退款闸、交付确认。 */
@ExtendWith(MockitoExtension.class)
class InvoiceServiceAcceptanceTest {

    @Mock private InvoiceRequestMapper invoiceRepository;
    @Mock private MerchantTaxProfileMapper taxProfileRepository;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard;
    @Mock private AdminAuditService auditService;

    private InvoiceService service;

    @BeforeEach
    void setUp() {
        service = new InvoiceService(invoiceRepository, taxProfileRepository, orderRepository,
                deviceRepository, permissionService, merchantScopeService, distributedLockService,
                merchantPortalGuard, auditService);
    }

    private CabinetOrder paidOrder(String orderId) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(orderId);
        order.setUserId(10001L);
        order.setStatus("COMPLETED");
        order.setTotalAmountCents(5000);
        return order;
    }

    private void stubApply(String orderId) {
        when(distributedLockService.tryLock(InvoiceService.orderInvoiceLockKey(orderId), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(paidOrder(orderId)));
        when(invoiceRepository.findActiveByOrderIdForUpdate(orderId)).thenReturn(Optional.empty());
    }

    @Test
    void apply_enterpriseWithoutTaxNo_rejectedAndNothingWritten() {
        stubApply("O-E1");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyByConsumer(10001L, "O-E1",
                        new CreateInvoiceRequest("甲公司", null, null, "ENTERPRISE")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getMessage().contains("企业抬头必须填写"));
        verify(invoiceRepository, never()).insert(any(InvoiceRequest.class));
    }

    @Test
    void apply_enterpriseWithBadTaxNo_rejected() {
        stubApply("O-E2");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyByConsumer(10001L, "O-E2",
                        new CreateInvoiceRequest("甲公司", "T1", null, "ENTERPRISE")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(invoiceRepository, never()).insert(any(InvoiceRequest.class));
    }

    @Test
    void apply_enterpriseWithTaxNo_acceptedWithPromiseAndLabel() {
        stubApply("O-E3");
        var dto = service.applyByConsumer(10001L, "O-E3",
                new CreateInvoiceRequest("甲公司", "91330100MA27X8BJ0X", null, "ENTERPRISE"));
        assertEquals("PENDING", dto.status());
        assertEquals("ENTERPRISE", dto.titleType());
        assertEquals(5, dto.promiseWorkingDays());
        assertNotNull(dto.promisedDeliverAt());
        assertTrue(dto.statusLabel().contains("已受理"));
        ArgumentCaptor<InvoiceRequest> captor = ArgumentCaptor.forClass(InvoiceRequest.class);
        verify(invoiceRepository).insert(captor.capture());
        assertEquals(dto.promisedDeliverAt(), captor.getValue().getPromisedDeliverAt());
    }

    @Test
    void apply_personalWithoutTaxNo_accepted() {
        stubApply("O-P1");
        var dto = service.applyByConsumer(10001L, "O-P1",
                new CreateInvoiceRequest("张三", null, null, "PERSONAL"));
        assertEquals("PERSONAL", dto.titleType());
    }

    @Test
    void promisedDeliverAt_skipsWeekend() {
        // 2026-12-25 周五受理 → 5 个工作日 = 12-28,29,30,31,2027-01-01(周五) 23:59:59 +08
        Instant friday = Instant.parse("2026-12-25T02:00:00Z");
        Instant promised = InvoiceService.promisedDeliverAt(friday);
        var local = promised.atZone(ZoneId.of("Asia/Shanghai"));
        assertEquals("2027-01-01", local.toLocalDate().toString());
        assertEquals(23, local.getHour());
    }

    @Test
    void statusLabel_issuedDoesNotClaimDelivered() {
        assertTrue(InvoiceService.statusLabel("ISSUED").contains("交付处理中"));
        assertEquals("已交付", InvoiceService.statusLabel("DELIVERED"));
        assertTrue(InvoiceService.statusLabel("RED_FLUSH_PENDING").contains("待红冲"));
        // 撤回终态不得把英文枚举码原样展示给消费者
        assertEquals("已撤回", InvoiceService.statusLabel("WITHDRAWN"));
    }

    @Test
    void issue_orderRefundedAfterApply_rejected() {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(9L);
        row.setOrderId("O-R1");
        row.setStatus("PENDING");
        row.setAmountCents(5000);
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(9L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(row));
        CabinetOrder order = paidOrder("O-R1");
        order.setRefundedCents(2000);
        when(orderRepository.findById("O-R1")).thenReturn(Optional.of(order));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.issue(1L, 9L));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("PENDING", row.getStatus());
    }

    @Test
    void deliver_fromIssued_marksDelivered() {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(10L);
        row.setOrderId("O-D1");
        row.setStatus("ISSUED");
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(10L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(row));

        var dto = service.deliver(1L, 10L);
        assertEquals("DELIVERED", dto.status());
        assertNotNull(dto.deliveredAt());
        verify(invoiceRepository).updateById(row);
    }

    @Test
    void deliver_fromPending_rejected() {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(11L);
        row.setOrderId("O-D2");
        row.setStatus("PENDING");
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(11L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(11L)).thenReturn(Optional.of(row));

        assertThrows(ResponseStatusException.class, () -> service.deliver(1L, 11L));
    }

    /** V618（C11）：部分退款后 total 已是剩余应付，申请金额不得再减 refunded（双减）。 */
    @Test
    void apply_partialRefunded_amountIsRemainingTotalNotDoubleSubtracted() {
        CabinetOrder order = paidOrder("O-PR1");
        order.setStatus("PARTIAL_REFUNDED");
        order.setTotalAmountCents(3000); // 原价 5000 已退 2000，total 已重算为剩余 3000
        order.setRefundedCents(2000);
        when(distributedLockService.tryLock(InvoiceService.orderInvoiceLockKey("O-PR1"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findById("O-PR1")).thenReturn(Optional.of(order));
        when(invoiceRepository.findActiveByOrderIdForUpdate("O-PR1")).thenReturn(Optional.empty());

        var dto = service.applyByConsumer(10001L, "O-PR1",
                new CreateInvoiceRequest("张三", null, null, "PERSONAL"));

        assertEquals(3000, dto.amountCents(), "双减会开成 1000");
    }

    /** V618（C11）：净额票开具不被双减判据误拦；受理后新增退款才拦。 */
    @Test
    void issue_partialRefundedNetInvoice_notBlockedByDoubleSubtract() {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(20L);
        row.setOrderId("O-PR2");
        row.setStatus("PENDING");
        row.setAmountCents(3000);
        row.setRefundedCentsSnapshot(2000);
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(20L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(row));
        CabinetOrder order = paidOrder("O-PR2");
        order.setStatus("PARTIAL_REFUNDED");
        order.setTotalAmountCents(3000);
        order.setRefundedCents(2000);
        when(orderRepository.findById("O-PR2")).thenReturn(Optional.of(order));

        var dto = service.issue(1L, 20L);
        assertEquals("ISSUED", dto.status());
    }

    /** V618（C11）：红冲确认进终态，之后可按剩余金额重新申请。 */
    @Test
    void confirmRedFlush_terminalThenReapplyRemainingAmount() {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(21L);
        row.setOrderId("O-RF1");
        row.setStatus("RED_FLUSH_PENDING");
        row.setAmountCents(5000);
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(21L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(row));

        var flushed = service.confirmRedFlush(1L, 21L);
        assertEquals("RED_FLUSHED", flushed.status());
        assertNotNull(row.getRedFlushedAt());
        assertTrue(flushed.statusLabel().contains("重新申请"));

        // 终态释放名额（findActive 不再命中），按剩余 3000 重开
        CabinetOrder order = paidOrder("O-RF1");
        order.setStatus("PARTIAL_REFUNDED");
        order.setTotalAmountCents(3000);
        order.setRefundedCents(2000);
        when(distributedLockService.tryLock(InvoiceService.orderInvoiceLockKey("O-RF1"), 60L, 5L))
                .thenReturn(true);
        when(orderRepository.findById("O-RF1")).thenReturn(Optional.of(order));
        when(invoiceRepository.findActiveByOrderIdForUpdate("O-RF1")).thenReturn(Optional.empty());
        var reapplied = service.applyByConsumer(10001L, "O-RF1",
                new CreateInvoiceRequest("张三", null, null, "PERSONAL"));
        assertEquals("PENDING", reapplied.status());
        assertEquals(3000, reapplied.amountCents());
    }

    @Test
    void confirmRedFlush_fromIssued_rejected() {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(22L);
        row.setOrderId("O-RF2");
        row.setStatus("ISSUED");
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(22L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(22L)).thenReturn(Optional.of(row));
        assertThrows(ResponseStatusException.class, () -> service.confirmRedFlush(1L, 22L));
        assertEquals("ISSUED", row.getStatus());
    }

    private InvoiceRequest sensitiveRow(long id, String status) {
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(id);
        row.setOrderId("O-S" + id);
        row.setUserId(10001L);
        row.setTitle("甲公司");
        row.setTaxNo("91310000MA1FL0000X");
        row.setEmail("zhangsan@example.com");
        row.setAmountCents(5000);
        row.setStatus(status);
        return row;
    }

    /** P1 开票 oracle：运营列表税号+邮箱必须后端脱敏，不能只靠前端遮显示。 */
    @Test
    void listForOpsPage_masksTaxNoAndEmail() {
        var page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<InvoiceRequest>(1, 20);
        page.setRecords(List.of(sensitiveRow(30L, "PENDING")));
        page.setTotal(1);
        when(invoiceRepository.search(null, null, 0, 20)).thenReturn(page);

        var dto = service.listForOpsPage(1L, null, 0, 20).items().get(0);

        assertEquals("9131****000X", dto.taxNo());
        assertEquals("z***@example.com", dto.email());
    }

    /** P1 开票 oracle：运营动作回执同样脱敏，点「受理开具」拿不到全值。 */
    @Test
    void issue_receiptMasksTaxNoAndEmail() {
        InvoiceRequest row = sensitiveRow(31L, "PENDING");
        when(distributedLockService.tryLock(InvoiceService.invoiceRequestLockKey(31L), 60L, 5L))
                .thenReturn(true);
        when(invoiceRepository.findByIdForUpdate(31L)).thenReturn(Optional.of(row));
        when(orderRepository.findById("O-S31")).thenReturn(Optional.empty());

        var dto = service.issue(1L, 31L);

        assertEquals("ISSUED", dto.status());
        assertEquals("9131****000X", dto.taxNo());
        assertEquals("z***@example.com", dto.email());
    }

    /** P1 开票 oracle：运营按订单查商户税档，税号/银行卡/电话一并脱敏。 */
    @Test
    void taxProfileForOrder_masksTaxNoBankAndPhone() {
        CabinetOrder order = paidOrder("O-T1");
        order.setDeviceId("DEV-T1");
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("DEV-T1");
        device.setMerchantId("M-T1");
        MerchantTaxProfile profile = new MerchantTaxProfile();
        profile.setMerchantId("M-T1");
        profile.setCompanyName("甲公司");
        profile.setTaxNo("91310000MA1FL0000X");
        profile.setBankAccount("6222021234567890");
        profile.setPhone("13900000001");
        when(orderRepository.findById("O-T1")).thenReturn(Optional.of(order));
        when(deviceRepository.findById("DEV-T1")).thenReturn(Optional.of(device));
        when(taxProfileRepository.selectById("M-T1")).thenReturn(profile);

        var dto = service.taxProfileForOrder(1L, "O-T1");

        assertEquals("9131****000X", dto.taxNo());
        assertEquals("****7890", dto.bankAccount());
        assertEquals("139****0001", dto.phone());
    }

    /** 掩码回传防覆盖：脱敏邮箱不得作为申请邮箱存下。 */
    @Test
    void apply_maskedEmail_rejectedAndNothingWritten() {
        stubApply("O-M1");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyByConsumer(10001L, "O-M1",
                        new CreateInvoiceRequest("张三", null, "z***@example.com", "PERSONAL")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(invoiceRepository, never()).insert(any(InvoiceRequest.class));
    }

    /** 掩码回传防覆盖：税档保存含掩码的银行卡/电话/税号一律拒绝且不落库。 */
    @Test
    void saveTaxProfile_maskedSensitiveValue_rejectedAndNothingWritten() {
        when(distributedLockService.tryLock(InvoiceService.taxProfileLockKey("M-T2"), 60L, 5L))
                .thenReturn(true);
        when(merchantScopeService.allowedMerchantIds(7L)).thenReturn(Set.of("M-T2"));

        var maskedBank = new MerchantTaxProfileDto("M-T2", "甲公司", "91310000MA1FL0000X",
                null, null, "****7890", null);
        assertThrows(ResponseStatusException.class, () -> service.saveTaxProfile(7L, maskedBank));

        var maskedPhone = new MerchantTaxProfileDto("M-T2", "甲公司", "91310000MA1FL0000X",
                null, null, null, "139****0001");
        assertThrows(ResponseStatusException.class, () -> service.saveTaxProfile(7L, maskedPhone));

        verify(taxProfileRepository, never()).insert(any(MerchantTaxProfile.class));
        verify(taxProfileRepository, never()).update(any(), any());
    }
}
