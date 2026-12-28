package com.aicabinet.trade.api;

import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos.CreateRequest;
import com.aicabinet.trade.service.MerchantSettlementBillAdjustmentService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 路径单号与 body 单号不一致必须 400，绝不静默改写到路径单（串单）。 */
class SettlementBillAdjustmentControllerTest {

    @Test
    void create_billNoMismatch_isBadRequest() {
        MerchantSettlementBillAdjustmentService service =
                mock(MerchantSettlementBillAdjustmentService.class);
        SettlementBillAdjustmentController controller = new SettlementBillAdjustmentController(service);
        CreateRequest body = new CreateRequest("SB202610-M1", "key-1", "MANUAL", "ticket-1",
                -100L, -10L, -90L, "原因", null);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.create(mock(HttpServletRequest.class), "SB202609-M1", body));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(service, never()).create(anyLong(), any());
    }
}
