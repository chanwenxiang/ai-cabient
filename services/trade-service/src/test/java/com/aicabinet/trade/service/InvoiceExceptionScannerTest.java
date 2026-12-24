package com.aicabinet.trade.service;

import com.aicabinet.trade.config.OpsMonitoringProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.InvoiceRequest;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.InvoiceRequestMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** V604：发票超期未交付异常卡 + 已开具后退款标记待红冲。 */
class InvoiceExceptionScannerTest {

    private OpsExceptionScannerService scanner(InvoiceRequestMapper invoices,
                                               CabinetOrderMapper orders,
                                               OpsExceptionService exceptions) {
        ShoppingSessionMapper sessions = mock(ShoppingSessionMapper.class);
        when(sessions.findByStateAndOpenTimeBefore(any(), any(), anyInt())).thenReturn(List.of());
        when(sessions.findByStateAndUpdatedAtBefore(any(), any(), anyInt())).thenReturn(List.of());
        PayScoreOrderMapper payScores = mock(PayScoreOrderMapper.class);
        when(payScores.findByOrderStates(anyCollection(), anyInt())).thenReturn(List.of());
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(anyString(), anyLong())).thenReturn(true);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.getInt(anyString(), anyInt())).thenAnswer(i -> i.getArgument(1));
        var scanner = new OpsExceptionScannerService(sessions, payScores, exceptions,
                new OpsMonitoringProperties(true, 10, 3, 3), tasks, cfg);
        ReflectionTestUtils.setField(scanner, "invoiceRepository", invoices);
        ReflectionTestUtils.setField(scanner, "orderRepository", orders);
        return scanner;
    }

    private static InvoiceRequest invoice(long id, String orderId, String status) {
        InvoiceRequest inv = new InvoiceRequest();
        inv.setInvoiceId(id);
        inv.setOrderId(orderId);
        inv.setUserId(10001L);
        inv.setStatus(status);
        inv.setAmountCents(5000);
        return inv;
    }

    @Test
    void scan_overdueUndelivered_reportsExceptionCard() {
        InvoiceRequest overdue = invoice(1L, "O-1", "ISSUED");
        overdue.setPromisedDeliverAt(Instant.now().minusSeconds(3600));
        InvoiceRequestMapper invoices = mock(InvoiceRequestMapper.class);
        when(invoices.findOverdueUndelivered(any(), anyInt())).thenReturn(List.of(overdue));
        when(invoices.findIssuedForRedFlushCheck(anyInt())).thenReturn(List.of());
        OpsExceptionService exceptions = mock(OpsExceptionService.class);

        scanner(invoices, mock(CabinetOrderMapper.class), exceptions).scan();

        verify(exceptions).report(eq("INVOICE_DELIVERY_OVERDUE"), eq("HIGH"),
                eq(new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, "O-1", 10001L)),
                eq("1"), eq("发票超承诺时限未交付"), contains("invoiceId=1"));
    }

    @Test
    void scan_issuedThenRefunded_marksRedFlushPendingAndReports() {
        InvoiceRequest issued = invoice(2L, "O-2", "DELIVERED");
        InvoiceRequestMapper invoices = mock(InvoiceRequestMapper.class);
        when(invoices.findOverdueUndelivered(any(), anyInt())).thenReturn(List.of());
        when(invoices.findIssuedForRedFlushCheck(anyInt())).thenReturn(List.of(issued));
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-2");
        order.setRefundedCents(5000);
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        when(orders.findById("O-2")).thenReturn(Optional.of(order));
        OpsExceptionService exceptions = mock(OpsExceptionService.class);

        scanner(invoices, orders, exceptions).scan();

        assertEquals("RED_FLUSH_PENDING", issued.getStatus());
        assertEquals(5000, issued.getRedFlushRefundCents());
        assertNotNull(issued.getRedFlushPendingAt());
        verify(invoices).updateById(issued);
        verify(exceptions).report(eq("INVOICE_RED_FLUSH_PENDING"), eq("HIGH"),
                eq(new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, "O-2", 10001L)),
                eq("2"), eq("已开票订单退款待红冲"), contains("refundedCents=5000"));
    }

    @Test
    void scan_partialRefundBeforeApply_netAmountInvoiceNotMarked() {
        // 部分退款 2000 后按未退 3000 开票：受理快照=2000，退款未新增不得误标红冲
        InvoiceRequest issued = invoice(4L, "O-4", "DELIVERED");
        issued.setAmountCents(3000);
        issued.setRefundedCentsSnapshot(2000);
        InvoiceRequestMapper invoices = mock(InvoiceRequestMapper.class);
        when(invoices.findOverdueUndelivered(any(), anyInt())).thenReturn(List.of());
        when(invoices.findIssuedForRedFlushCheck(anyInt())).thenReturn(List.of(issued));
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-4");
        order.setRefundedCents(2000);
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        when(orders.findById("O-4")).thenReturn(Optional.of(order));
        OpsExceptionService exceptions = mock(OpsExceptionService.class);

        scanner(invoices, orders, exceptions).scan();

        assertEquals("DELIVERED", issued.getStatus());
        verifyNoInteractions(exceptions);
    }

    @Test
    void scan_issuedNotRefunded_noMarkNoCard() {
        InvoiceRequest issued = invoice(3L, "O-3", "ISSUED");
        InvoiceRequestMapper invoices = mock(InvoiceRequestMapper.class);
        when(invoices.findOverdueUndelivered(any(), anyInt())).thenReturn(List.of());
        when(invoices.findIssuedForRedFlushCheck(anyInt())).thenReturn(List.of(issued));
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-3");
        order.setRefundedCents(0);
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        when(orders.findById("O-3")).thenReturn(Optional.of(order));
        OpsExceptionService exceptions = mock(OpsExceptionService.class);

        scanner(invoices, orders, exceptions).scan();

        assertEquals("ISSUED", issued.getStatus());
        verify(invoices, never()).updateById(any());
        verifyNoInteractions(exceptions);
    }
}
