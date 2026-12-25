package com.aicabinet.jiangyi.client;

import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.VisionRecognitionResultDto;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * V595 一机一密启用：网关调 door-event / edge-results 时按 body deviceId
 * 带 X-Device-Id + X-Device-Secret（已注入）；未注入只带 fleet key 并计数。
 */
class TradeInternalClientSettlementCredentialTest {

    private HttpServer server;
    private String baseUrl;
    private final Map<String, String[]> captured = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        for (String path : List.of("/internal/v1/sessions/door-event",
                "/internal/v1/vision/edge-results")) {
            server.createContext(path, exchange -> {
                captured.put(path, new String[]{
                        exchange.getRequestHeaders().getFirst("X-Internal-Api-Key"),
                        exchange.getRequestHeaders().getFirst("X-Device-Id"),
                        exchange.getRequestHeaders().getFirst("X-Device-Secret")});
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
        }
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
    void doorEventAndEdgeResults_carryPerDeviceCredential() {
        TradeInternalClient client = new TradeInternalClient(baseUrl,
                new InternalApiProperties("fleet-key", null, null, false),
                new SettlementCredentialProperties("123456789012:secret-a"));

        client.doorEvent(new DoorEventRequest(
                "S-1", "123456789012", DoorState.CLOSED, System.currentTimeMillis()));
        client.edgeResults(new VisionRecognitionResultDto(
                "S-1", "123456789012", null, null, List.of(), 0.9, false,
                "model-v1", List.of(), "JIANGYI", null));

        for (String path : captured.keySet()) {
            String[] headers = captured.get(path);
            assertEquals("fleet-key", headers[0], path);
            assertEquals("123456789012", headers[1], path);
            assertEquals("secret-a", headers[2], path);
        }
        assertEquals(2, captured.size());
        assertEquals(0, client.settlementFleetFallbackCount());
    }

    @Test
    void missingCredential_fleetOnlyAndCounted() {
        TradeInternalClient client = new TradeInternalClient(baseUrl,
                new InternalApiProperties("fleet-key", null, null, false),
                SettlementCredentialProperties.empty());

        client.doorEvent(new DoorEventRequest(
                "S-2", "210987654321", DoorState.CLOSED, System.currentTimeMillis()));

        String[] headers = captured.get("/internal/v1/sessions/door-event");
        assertEquals("fleet-key", headers[0]);
        assertNull(headers[1]);
        assertNull(headers[2]);
        assertEquals(1, client.settlementFleetFallbackCount());
        assertEquals(java.util.Set.of("210987654321"),
                client.settlementCredentialMissingDeviceIds());
    }
}
