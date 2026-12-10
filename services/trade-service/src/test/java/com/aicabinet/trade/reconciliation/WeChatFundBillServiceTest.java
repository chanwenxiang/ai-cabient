package com.aicabinet.trade.reconciliation;

import com.aicabinet.trade.payment.WeChatPayV3Client;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeChatFundBillServiceTest {

    @Mock private WeChatPayV3Client client;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 2026-12-10 复审 #20：口径由「缺 download_url ⇒ 空账单」改为 fail-closed。
     *
     * <p>改口径的理由：把「响应形态异常」当成「当天没有流水」，会让对账任务记 SUCCESS
     * 而余额核对被静默跳过 —— 假绿比红灯贵。失败由 14:30 重试与运营异常卡（#6）兜住，
     * 不再出现「既不对平也没有第二次机会」。
     */
    @Test
    void missingDownloadUrl_failsClosedInsteadOfSilentEmptyBill() {
        LocalDate date = LocalDate.of(2026, 11, 24);
        String path = "/v3/bill/fundflowbill?bill_date=" + date + "&account_type=OPERATION";
        when(client.getWithStatus(path))
                .thenReturn(new WeChatPayV3Client.HttpResult(200, objectMapper.createObjectNode()));
        WeChatFundBillService service = new WeChatFundBillService(client);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.fetchOperatingAccount(date));

        assertTrue(error.getMessage().contains("download_url"));
        verify(client, never()).download(anyString(), any(), any());
    }

    @Test
    void noStatementExist_returnsExplicitEmptyBill() {
        LocalDate date = LocalDate.of(2026, 11, 24);
        String path = "/v3/bill/fundflowbill?bill_date=" + date + "&account_type=OPERATION";
        when(client.getWithStatus(path)).thenReturn(new WeChatPayV3Client.HttpResult(200,
                objectMapper.createObjectNode().put("code", "NO_STATEMENT_EXIST")));

        WeChatFundBillCsvParser.FundBill bill = new WeChatFundBillService(client).fetchOperatingAccount(date);

        assertEquals(0, bill.lines().size());
        assertNull(bill.endingBalanceCents());
        verify(client, never()).download(anyString(), any(), any());
    }

    /** 2026-12-10 复审 #20：404 是网关/路由错配，不再当「当天无流水」（同上条改口径理由）。 */
    @Test
    void notFound_failsClosedInsteadOfSilentEmptyBill() {
        LocalDate date = LocalDate.of(2026, 11, 24);
        String path = "/v3/bill/fundflowbill?bill_date=" + date + "&account_type=OPERATION";
        when(client.getWithStatus(path)).thenReturn(new WeChatPayV3Client.HttpResult(404,
                objectMapper.createObjectNode().put("code", "NOT_FOUND")));

        WeChatFundBillService service = new WeChatFundBillService(client);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.fetchOperatingAccount(date));

        assertTrue(error.getMessage().contains("404"));
    }

    @Test
    void statementCreating_treatedAsNotReadyInsteadOfFailingTheWholeJob() {
        LocalDate date = LocalDate.of(2026, 12, 5);
        String path = "/v3/bill/fundflowbill?bill_date=" + date + "&account_type=OPERATION";
        when(client.getWithStatus(path)).thenReturn(new WeChatPayV3Client.HttpResult(400,
                objectMapper.createObjectNode()
                        .put("code", "STATEMENT_CREATING")
                        .put("message", "请求的账单正在生成中")));

        WeChatFundBillCsvParser.FundBill bill = new WeChatFundBillService(client).fetchOperatingAccount(date);

        assertEquals(0, bill.lines().size());
        assertNull(bill.endingBalanceCents());
        verify(client, never()).download(anyString(), any(), any());
    }

    @Test
    void otherNon2xx_stillFailsInsteadOfLookingLikeEmptyBill() {
        LocalDate date = LocalDate.of(2026, 11, 24);
        String path = "/v3/bill/fundflowbill?bill_date=" + date + "&account_type=OPERATION";
        when(client.getWithStatus(path)).thenReturn(new WeChatPayV3Client.HttpResult(401,
                objectMapper.createObjectNode().put("code", "NO_AUTH").put("message", "denied")));
        WeChatFundBillService service = new WeChatFundBillService(client);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.fetchOperatingAccount(date));

        assertTrue(error.getMessage().contains("status=401"));
        assertTrue(error.getMessage().contains("NO_AUTH"));
        verify(client, never()).download(anyString(), any(), any());
    }
}
