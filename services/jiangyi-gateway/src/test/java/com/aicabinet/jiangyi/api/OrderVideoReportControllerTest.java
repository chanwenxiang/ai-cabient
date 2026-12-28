package com.aicabinet.jiangyi.api;

import com.aicabinet.jiangyi.auth.DeviceAuthInterceptor;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.outbox.DeviceEventOutboxClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.client.ResourceAccessException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 录像上报网关面：空 body 不 500、片号缺失不默认 1、转发失败入暂存重投不假成功无补偿。 */
class OrderVideoReportControllerTest {

    private TradeInternalClient trade;
    private DeviceEventOutboxClient outbox;
    private OrderVideoReportController controller;

    @BeforeEach
    void setUp() {
        trade = Mockito.mock(TradeInternalClient.class);
        outbox = Mockito.mock(DeviceEventOutboxClient.class);
        controller = new OrderVideoReportController(trade, outbox);
    }

    private MockHttpServletRequest authedRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(DeviceAuthInterceptor.ATTR_DEVICE_ID, "D1");
        return request;
    }

    @Test
    void emptyBodyIs400Not500() {
        assertEquals(400, controller.uploadVideoUrl(authedRequest(), null).get("status"));
        assertEquals(400, controller.replenishmentHistoryVideo(authedRequest(), null).get("status"));
        assertEquals(400, controller.replenishmentHistoryVideo(authedRequest(), Map.of()).get("status"));
    }

    @Test
    void replenishmentMissingSerialPassesNullNotOne() {
        Map<String, Object> body = Map.of("historyNo", "S1", "videoUrls", List.of("a.mp4"));

        assertEquals(200, controller.replenishmentHistoryVideo(authedRequest(), body).get("status"));
        Mockito.verify(trade).orderVideoReport("D1", "S1", null, null, List.of("a.mp4"));
    }

    @Test
    void forwardFailureStagesForRetryAndCounts() {
        Mockito.doThrow(new ResourceAccessException("trade down"))
                .when(trade).orderVideoReport(Mockito.anyString(), Mockito.anyString(),
                        Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.when(outbox.enqueueOrderVideo(Mockito.anyString(), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(true);

        Map<String, Object> resp = controller.uploadVideoUrl(authedRequest(),
                new OrderVideoReportController.UploadVideoUrlRequest("S1", 1, 1, List.of("a.mp4")));

        // 设备面仍回 200 防重试风暴，但已入暂存队列重投且失败计数可见
        assertEquals(200, resp.get("status"));
        assertEquals(1, controller.forwardFailureCount());
        Mockito.verify(outbox).enqueueOrderVideo("D1", "S1", 1, 1, List.of("a.mp4"));
    }
}
