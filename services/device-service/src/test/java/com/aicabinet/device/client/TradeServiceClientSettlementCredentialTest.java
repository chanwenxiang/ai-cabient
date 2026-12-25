package com.aicabinet.device.client;

import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.common.security.InternalApiProperties;
import com.aicabinet.common.security.SettlementCredentialProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * V595 一机一密启用：device-service 调 door-event 时按 body deviceId 带
 * X-Device-Id + X-Device-Secret（已注入）；未注入只带 fleet key 并计数。
 */
class TradeServiceClientSettlementCredentialTest {

    private HttpServer server;
    private String baseUrl;
    private final String[] captured = new String[3];

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/internal/v1/sessions/door-event", exchange -> {
            captured[0] = exchange.getRequestHeaders().getFirst("X-Internal-Api-Key");
            captured[1] = exchange.getRequestHeaders().getFirst("X-Device-Id");
            captured[2] = exchange.getRequestHeaders().getFirst("X-Device-Secret");
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"code\":0,\"message\":\"ok\",\"data\":null}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void notifyDoorEvent_carriesPerDeviceCredential() {
        TradeServiceClient client = new TradeServiceClient(baseUrl,
                new InternalApiProperties("fleet-key", null, null, false),
                new SettlementCredentialProperties("123456789012:secret-a"));

        client.notifyDoorEvent(new DoorEventRequest(
                "S-1", "123456789012", DoorState.CLOSED, System.currentTimeMillis()));

        assertEquals("fleet-key", captured[0]);
        assertEquals("123456789012", captured[1]);
        assertEquals("secret-a", captured[2]);
        assertEquals(0, client.settlementFleetFallbackCount());
    }

    @Test
    void notifyDoorEvent_missingCredential_fleetOnlyAndCounted() {
        TradeServiceClient client = new TradeServiceClient(baseUrl,
                new InternalApiProperties("fleet-key", null, null, false),
                SettlementCredentialProperties.empty());

        client.notifyDoorEvent(new DoorEventRequest(
                "S-2", "210987654321", DoorState.CLOSED, System.currentTimeMillis()));

        assertEquals("fleet-key", captured[0]);
        assertNull(captured[1]);
        assertNull(captured[2]);
        assertEquals(1, client.settlementFleetFallbackCount());
        assertEquals(java.util.Set.of("210987654321"),
                client.settlementCredentialMissingDeviceIds());
    }
}
