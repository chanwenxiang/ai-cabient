package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ClientErrorReport;
import com.aicabinet.trade.mapper.ClientErrorReportMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 前端异常上报接收：白名单/条数上限/二次脱敏/截断/聚合行组装。 */
class ClientErrorReportServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-24T06:00:00Z");

    private final List<ClientErrorReport> upserted = new ArrayList<>();
    private final ClientErrorReportMapper mapper = new ClientErrorReportMapper() {
        @Override
        public int upsertAggregate(ClientErrorReport row) {
            upserted.add(row);
            return 1;
        }

        @Override
        public int deleteLastSeenBefore(Instant cutoff) {
            return 0;
        }
    };
    private final ClientErrorReportService service = new ClientErrorReportService(mapper);

    private int ingest(String json) throws Exception {
        return service.ingest(JSON.readTree(json), NOW);
    }

    @Test
    void validReport_aggregatesWithSanitizedSample() throws Exception {
        int accepted = ingest("""
                {"schemaVersion":1,"app":"consumer-mp","release":"1.2.3",
                 "sentAt":"2026-12-24T06:00:00Z","events":[
                  {"kind":"vue","name":"TypeError",
                   "message":"boom token=abc123 phone 13800138000",
                   "stack":"at f (https://x.example/a.js?token=zzz:1:2)",
                   "route":"/pages/index/index?code=secret","info":"render",
                   "fingerprint":"fp1","count":3,"occurredAt":"2026-12-24T05:59:00Z"}]}
                """);
        assertEquals(1, accepted);
        ClientErrorReport row = upserted.get(0);
        assertEquals("consumer-mp", row.getApp());
        assertEquals(3, row.getTotalCount());
        assertFalse(row.getMessage().contains("abc123"), row.getMessage());
        assertFalse(row.getMessage().contains("13800138000"), row.getMessage());
        assertFalse(row.getStackSample().contains("token=zzz"), row.getStackSample());
        assertEquals("/pages/index/index", row.getRoute());
        assertEquals(Instant.parse("2026-12-24T05:59:00Z"), row.getLastSeenAt());
    }

    @Test
    void unknownAppOrSchema_rejected() {
        assertThrows(ResponseStatusException.class, () -> ingest(
                "{\"schemaVersion\":2,\"app\":\"consumer-mp\",\"events\":[{}]}"));
        assertThrows(ResponseStatusException.class, () -> ingest(
                "{\"schemaVersion\":1,\"app\":\"evil\",\"events\":[{}]}"));
        assertTrue(upserted.isEmpty());
    }

    @Test
    void tooManyEvents_rejected() throws Exception {
        StringBuilder sb = new StringBuilder(
                "{\"schemaVersion\":1,\"app\":\"admin-vue\",\"events\":[");
        for (int i = 0; i < ClientErrorReportService.MAX_EVENTS_PER_REPORT + 1; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"kind\":\"manual\",\"message\":\"m\",\"fingerprint\":\"f")
                    .append(i).append("\"}");
        }
        sb.append("]}");
        assertThrows(ResponseStatusException.class, () -> ingest(sb.toString()));
        assertTrue(upserted.isEmpty());
    }

    @Test
    void dirtyEventSkipped_validSiblingKept() throws Exception {
        int accepted = ingest("""
                {"schemaVersion":1,"app":"merchant-mp","events":[
                  {"kind":"bogus","message":"x","fingerprint":"bad"},
                  {"kind":"manual","message":"ok","fingerprint":"good","count":999999}]}
                """);
        assertEquals(1, accepted);
        assertEquals("good", upserted.get(0).getFingerprint());
        assertEquals(ClientErrorReportService.MAX_COUNT_PER_EVENT,
                upserted.get(0).getTotalCount(), "count 应钳上限防刷计数");
    }

    @Test
    void futureOccurredAt_clampedToReceivedAt() throws Exception {
        ingest("""
                {"schemaVersion":1,"app":"admin-vue","events":[
                  {"kind":"window-error","message":"x","fingerprint":"fp",
                   "occurredAt":"2999-01-01T00:00:00Z"}]}
                """);
        assertEquals(NOW, upserted.get(0).getLastSeenAt());
    }

    @Test
    void sanitize_scrubsCredentialsAndTruncates() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signaturepart";
        String out = ClientErrorReportService.sanitize(
                "Bearer abc.def " + jwt + " mail a@b.example", 500);
        assertFalse(out.contains("abc.def"), out);
        assertFalse(out.contains(jwt), out);
        assertFalse(out.contains("a@b.example"), out);
        assertEquals(10, ClientErrorReportService.sanitize("0123456789ABCDEF", 10).length());
        assertNull(ClientErrorReportService.sanitize(null, 10));
        assertNull(ClientErrorReportService.sanitizeRoute("?only=query"));
    }
}
