package com.aicabinet.trade.api;

import com.aicabinet.common.dto.SettlementPayeeAccountUpsertRequest;
import com.aicabinet.trade.service.SettlementPayeeService;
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

/** 路径与 body 的 payeeId 不一致必须 400，账号不得静默加到另一个收款方。 */
class OpsSettlementPayeeControllerTest {

    @Test
    void createAccount_payeeIdMismatch_isBadRequest() {
        SettlementPayeeService service = mock(SettlementPayeeService.class);
        OpsSettlementPayeeController controller = new OpsSettlementPayeeController(service);
        SettlementPayeeAccountUpsertRequest body = new SettlementPayeeAccountUpsertRequest(
                2L, "BANK", "COMPANY", "户名", "6222020202020202020",
                "招商银行", null, null, null, null, true);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.createAccount(mock(HttpServletRequest.class), 1L, body));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(service, never()).createAccount(anyLong(), any());
    }
}
