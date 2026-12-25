package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 拓扑建档校验（V594）：坏建档绝不落库——固件拿这组值当门锁/摄像头驱动。 */
class JiangyiTopologyServiceTest {

    private JiangyiDeviceMapper mapper;
    private JiangyiTopologyService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(JiangyiDeviceMapper.class);
        service = new JiangyiTopologyService(mapper, new ObjectMapper());
    }

    @Test
    void validTopologyCanonicalizedAndSaved() {
        when(mapper.updateTopology(eq("dev-1"), any(), any())).thenReturn(1);
        int rows = service.saveTopology("dev-1",
                "{\"doorNum\":2,\"locks\":[2,1],\"usbNumLu\":1,\"usbNumLb\":3,"
                        + "\"usbNumRu\":5,\"usbNumRb\":6,\"modelNum\":2}");
        assertEquals(1, rows);
        // 规范化：locks 排序、huodaoNum/industrialControlType 显式 null（与云侧同答）
        verify(mapper).updateTopology(eq("dev-1"),
                eq("{\"doorNum\":2,\"locks\":[1,2],\"usbNumLu\":1,\"usbNumLb\":3,"
                        + "\"usbNumRu\":5,\"usbNumRb\":6,\"modelNum\":2,"
                        + "\"huodaoNum\":null,\"industrialControlType\":null}"), any());
    }

    @Test
    void blankTopologyClearsRegistration() {
        when(mapper.updateTopology(eq("dev-1"), isNull(), any())).thenReturn(1);
        assertEquals(1, service.saveTopology("dev-1", "  "));
        verify(mapper).updateTopology(eq("dev-1"), isNull(), any());
    }

    @Test
    void unknownKeyRejected() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.validateAndCanonicalize(
                        "{\"doorNum\":1,\"locks\":[1],\"usbNumLu\":1,\"usbNumLb\":3,"
                                + "\"usbNumRu\":0,\"usbNumRb\":0,\"modelNum\":2,\"evil\":1}"));
        assertTrue(e.getReason().contains("evil"));
    }

    @Test
    void doorNumLocksMismatchRejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.validateAndCanonicalize(
                        "{\"doorNum\":2,\"locks\":[1],\"usbNumLu\":1,\"usbNumLb\":3,"
                                + "\"usbNumRu\":0,\"usbNumRb\":0,\"modelNum\":2}"));
    }

    @Test
    void duplicateOrOutOfRangeLockRejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.validateAndCanonicalize(
                        "{\"doorNum\":2,\"locks\":[1,1],\"usbNumLu\":1,\"usbNumLb\":3,"
                                + "\"usbNumRu\":0,\"usbNumRb\":0,\"modelNum\":2}"));
        assertThrows(ResponseStatusException.class,
                () -> service.validateAndCanonicalize(
                        "{\"doorNum\":1,\"locks\":[99],\"usbNumLu\":1,\"usbNumLb\":3,"
                                + "\"usbNumRu\":0,\"usbNumRb\":0,\"modelNum\":2}"));
    }

    @Test
    void missingUsbOrNegativeRejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.validateAndCanonicalize(
                        "{\"doorNum\":1,\"locks\":[1],\"modelNum\":2}"));
        assertThrows(ResponseStatusException.class,
                () -> service.validateAndCanonicalize(
                        "{\"doorNum\":1,\"locks\":[1],\"usbNumLu\":-1,\"usbNumLb\":3,"
                                + "\"usbNumRu\":0,\"usbNumRb\":0,\"modelNum\":2}"));
    }
}
