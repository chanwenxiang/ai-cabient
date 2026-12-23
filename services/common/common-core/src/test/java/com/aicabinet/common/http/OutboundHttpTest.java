package com.aicabinet.common.http;

import org.junit.jupiter.api.Test;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboundHttpTest {

    @Test
    void nonPositiveTimeoutsAreRejectedAsInfiniteWaitTrap() {
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.factory(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.factory(-1, 1000));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.factory(1000, 0));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.factory(1000, -5));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.bufferingFactory(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.bufferingFactory(1000, 0));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.builder(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.jdk(0));
        assertThrows(IllegalArgumentException.class, () -> OutboundHttp.jdk(-100));
    }

    @Test
    void positiveTimeoutsBuildFactoriesAndHttpClientsWithoutOpeningSockets() {
        SimpleClientHttpRequestFactory f = OutboundHttp.factory(1000, 2000);
        assertNotNull(f);
        assertTrue(OutboundHttp.bufferingFactory(1000, 2000) instanceof BufferingClientHttpRequestFactory);
        assertNotNull(OutboundHttp.publicApi());
        assertNotNull(OutboundHttp.publicApiBuffered());
        assertNotNull(OutboundHttp.internalRpc());
        assertNotNull(OutboundHttp.bulkDownload());
        assertNotNull(OutboundHttp.barcodeLookup());
        assertNotNull(OutboundHttp.callbackThreadRpc());
        assertDoesNotThrow(() -> OutboundHttp.jdk(OutboundHttp.CONNECT_HUB_MS).build());
    }
}
