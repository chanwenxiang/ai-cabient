package com.aicabinet.trade.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** 争议话术预填发送空回归：旧 admin 包发 {content}，正式字段 body，两者都须取到正文。 */
class AdminCustomerServiceReplyRequestTest {

    @Test
    void bodyIsPrimaryField() {
        assertEquals("您好", new AdminCustomerServiceController.ReplyRequest("您好", null).effectiveBody());
    }

    @Test
    void legacyContentAliasStillDeliversPrefilledScript() {
        assertEquals(
                "已核实退款",
                new AdminCustomerServiceController.ReplyRequest(null, "已核实退款").effectiveBody());
        assertEquals(
                "已核实退款",
                new AdminCustomerServiceController.ReplyRequest("  ", "已核实退款").effectiveBody());
    }

    @Test
    void bodyWinsOverContentAndBothBlankStaysBlank() {
        assertEquals(
                "正式正文",
                new AdminCustomerServiceController.ReplyRequest("正式正文", "旧字段").effectiveBody());
        assertNull(new AdminCustomerServiceController.ReplyRequest(null, null).effectiveBody());
    }
}
