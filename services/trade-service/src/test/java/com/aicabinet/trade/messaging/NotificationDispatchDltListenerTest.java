package com.aicabinet.trade.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aicabinet.trade.service.OpsAlertDispatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

@ExtendWith(MockitoExtension.class)
class NotificationDispatchDltListenerTest {

    private static final String PAYLOAD = "{\"templateCode\":\"order_paid\",\"userId\":100,"
            + "\"bizType\":\"ORDER\",\"bizId\":\"O1\"}";

    @Mock private OpsAlertDispatcher opsAlertDispatcher;

    private NotificationDispatchDltListener listener;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        listener = new NotificationDispatchDltListener(opsAlertDispatcher);
        logger = (Logger) LoggerFactory.getLogger(NotificationDispatchDltListener.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void onDeadLetter_logsErrorAndSendsOpsAlertWithoutReplay() {
        assertThatCode(() -> listener.onDeadLetter(PAYLOAD)).doesNotThrowAnyException();

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(opsAlertDispatcher).sendAfterCommit(
                eq("NOTIFICATION_DLT"), eq("通知分发死信告警"), message.capture());
        assertThat(message.getValue())
                .contains("payloadLength=" + PAYLOAD.length())
                .contains("templateCode")
                .contains("order_paid")
                .contains("O1");

        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.get(0);
        assertThat(event.getLevel()).isEqualTo(Level.ERROR);
        assertThat(event.getFormattedMessage())
                .contains("ack without replay")
                .contains("payloadPreview=")
                .contains("order_paid");
    }

    @Test
    void onDeadLetter_truncatesPreviewAndDoesNotExposeSensitiveContent() {
        String longBizId = "BIZ-" + "x".repeat(5_000) + "-TAIL-MUST-NOT-LEAK";
        String payload = "{\"templateCode\":\"order_paid\",\"body\":\"sensitive-phone-13800000000\","
                + "\"smsParams\":{\"code\":\"123456\"},\"bizId\":\"" + longBizId + "\"}";

        listener.onDeadLetter(payload);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(opsAlertDispatcher).sendAfterCommit(
                eq("NOTIFICATION_DLT"), eq("通知分发死信告警"), message.capture());
        assertThat(message.getValue())
                .contains("payloadLength=" + payload.length())
                .contains("bizId")
                .contains("…[truncated]")
                .doesNotContain("sensitive-phone", "123456", "TAIL-MUST-NOT-LEAK");
        assertThat(message.getValue().length()).isLessThan(700);

        String errorLog = appender.list.get(0).getFormattedMessage();
        assertThat(errorLog)
                .contains("…[truncated]")
                .doesNotContain("sensitive-phone", "123456", "TAIL-MUST-NOT-LEAK");
        assertThat(errorLog.length()).isLessThan(700);
    }

    @Test
    void onDeadLetter_alertFailureIsSwallowedAndExplicitlyLogged() {
        IllegalStateException alertFailure = new IllegalStateException("webhook unavailable");
        doThrow(alertFailure).when(opsAlertDispatcher)
                .sendAfterCommit(anyString(), anyString(), anyString());

        assertThatCode(() -> listener.onDeadLetter(PAYLOAD)).doesNotThrowAnyException();

        verify(opsAlertDispatcher).sendAfterCommit(
                eq("NOTIFICATION_DLT"), eq("通知分发死信告警"), anyString());
        assertThat(appender.list).hasSize(2);
        ILoggingEvent failureEvent = appender.list.get(1);
        assertThat(failureEvent.getLevel()).isEqualTo(Level.ERROR);
        assertThat(failureEvent.getFormattedMessage())
                .contains("NOTIFICATION_DLT ops alert dispatch failed")
                .contains("acknowledged without replay");
        assertThat(failureEvent.getThrowableProxy()).isNotNull();
        assertThat(failureEvent.getThrowableProxy().getClassName())
                .isEqualTo(alertFailure.getClass().getName());
        assertThat(failureEvent.getThrowableProxy().getMessage()).isEqualTo(alertFailure.getMessage());
    }

    @Test
    void onDeadLetter_malformedPayloadIsOmittedInsteadOfLoggedRaw() {
        String payload = "{not-json-sensitive-openid-1";

        listener.onDeadLetter(payload);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(opsAlertDispatcher).sendAfterCommit(
                eq("NOTIFICATION_DLT"), eq("通知分发死信告警"), message.capture());
        assertThat(message.getValue())
                .contains("payload omitted")
                .contains("sha256=")
                .doesNotContain("sensitive-openid-1");
        assertThat(appender.list.get(0).getFormattedMessage()).doesNotContain("sensitive-openid-1");
    }
}
