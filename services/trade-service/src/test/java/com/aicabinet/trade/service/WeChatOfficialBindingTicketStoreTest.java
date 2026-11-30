package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeChatOfficialBindingTicketStoreTest {

    @Mock private RedissonClient redisson;
    @Mock private RBucket<String> bucket;
    @Mock private RScript script;

    @Test
    void issueStoresHashesNotRawTicketOrBrowserNonce() {
        doReturn(bucket).when(redisson).getBucket(anyString(), eq(StringCodec.INSTANCE));
        WeChatOfficialBindingTicketStore store = new WeChatOfficialBindingTicketStore(redisson);

        WeChatOfficialBindingTicketStore.Issued issued = store.issue(100L, "gh_test", "browser-nonce");

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(redisson).getBucket(key.capture(), eq(StringCodec.INSTANCE));
        assertNotEquals(issued.ticket(), key.getValue());
        ArgumentCaptor<String> raw = ArgumentCaptor.forClass(String.class);
        verify(bucket).set(raw.capture(), eq(WeChatOfficialBindingTicketStore.TTL));
        assertFalse(raw.getValue().contains(issued.ticket()));
        assertFalse(raw.getValue().contains("browser-nonce"));
        assertEquals(4, raw.getValue().split("\\|", -1).length);
        assertTrue(raw.getValue().endsWith(nonceHash("browser-nonce")));
    }

    @Test
    void consumeRequiresMatchingBrowserNonceAndIsOneTime() {
        stubScript("100|gh_test|" + Instant.now().plusSeconds(300).toEpochMilli()
                + "|" + nonceHash("browser-nonce"), null);
        WeChatOfficialBindingTicketStore store = new WeChatOfficialBindingTicketStore(redisson);

        Optional<WeChatOfficialBindingTicketStore.Issued> accepted = store.consume("ticket", "browser-nonce");
        Optional<WeChatOfficialBindingTicketStore.Issued> wrongNonce = store.consume("ticket", "other-nonce");

        assertTrue(accepted.isPresent());
        assertEquals(100L, accepted.get().userId());
        assertTrue(wrongNonce.isEmpty());
    }

    @Test
    void expiredTicketIsRejected() {
        stubScript("100|gh_test|" + Instant.now().minusSeconds(1).toEpochMilli()
                + "|" + nonceHash("browser-nonce"));
        WeChatOfficialBindingTicketStore store = new WeChatOfficialBindingTicketStore(redisson);

        assertTrue(store.consume("ticket", "browser-nonce").isEmpty());
    }

    private void stubScript(String firstResult, String... laterResults) {
        doReturn(script).when(redisson).getScript(StringCodec.INSTANCE);
        when(script.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.VALUE),
                anyList(), anyString())).thenReturn(firstResult, laterResults);
    }

    private static String nonceHash(String nonce) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(nonce.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
