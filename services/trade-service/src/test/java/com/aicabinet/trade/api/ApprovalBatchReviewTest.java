package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.ApprovalWorkflowService;
import com.aicabinet.trade.service.InventoryAdjustmentService;
import com.aicabinet.trade.service.NotificationService;
import com.aicabinet.trade.service.OpsWarehouseAdminService;
import com.aicabinet.trade.service.ProcurementService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** B6 批量审批：分发/去重/驳回备注必填/逐条结果（权限与节点校验在各业务服务内）。 */
class ApprovalBatchReviewTest {

    private final ProcurementService procurement = mock(ProcurementService.class);
    private final InventoryAdjustmentService inventoryAdjustment = mock(InventoryAdjustmentService.class);
    private final OpsWarehouseAdminService warehouseAdmin = mock(OpsWarehouseAdminService.class);
    private final ApprovalController controller = new ApprovalController(
            mock(ApprovalWorkflowService.class), mock(NotificationService.class),
            procurement, inventoryAdjustment, warehouseAdmin);

    private static HttpServletRequest request() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        return request;
    }

    @Test
    void batchReviewDedupesAndDispatchesPerBizType() {
        var response = controller.batchReview(request(), Map.of(
                "approve", true,
                "remark", "批量通过",
                "items", List.of(
                        Map.of("bizType", "PURCHASE_ORDER", "bizId", "11"),
                        Map.of("bizType", "PURCHASE_ORDER", "bizId", "11"),
                        Map.of("bizType", "INVENTORY_ADJUSTMENT", "bizId", "IA-1"),
                        Map.of("bizType", "MERCHANT_WITHDRAW", "bizId", "9"))));

        assertEquals(3, response.data().get("total"));
        assertEquals(2, response.data().get("succeeded"));
        assertEquals(1, response.data().get("failed"));
        verify(procurement, times(1)).reviewPurchaseOrder(7L, 11L, true, "批量通过");
        verify(inventoryAdjustment, times(1)).review(7L, "IA-1", true, "批量通过");
    }

    @Test
    void rejectRequiresRemark() {
        assertThrows(ResponseStatusException.class, () -> controller.batchReview(request(), Map.of(
                "approve", false,
                "items", List.of(Map.of("bizType", "PURCHASE_ORDER", "bizId", "11")))));
    }

    @Test
    void batchReviewCapsAtFifty() {
        List<Map<String, String>> items = java.util.stream.IntStream.range(0, 51)
                .mapToObj(i -> Map.of("bizType", "PURCHASE_ORDER", "bizId", String.valueOf(i)))
                .toList();
        assertThrows(ResponseStatusException.class, () -> controller.batchReview(request(),
                Map.of("approve", true, "items", items)));
    }
}
