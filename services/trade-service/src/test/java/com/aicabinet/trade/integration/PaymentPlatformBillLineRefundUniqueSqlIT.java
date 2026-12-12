package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.PaymentPlatformBillLine;
import com.aicabinet.trade.mapper.PaymentPlatformBillLineMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 2026-12-12：对账明细唯一键必须容忍「同一笔交易当日退款」。
 *
 * <p>微信退款行的「微信订单号」沿用<b>原支付单号</b>（生产账单实证），V561 的
 * {@code (recon_id, platform_trade_no)} 会让支付行与退款行撞键 ⇒ {@code doReconcile} 整事务回滚、
 * 重跑必再失败（该日对账被永久阻断）。V563 把 {@code platform_refund_no} 纳入唯一键。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class PaymentPlatformBillLineRefundUniqueSqlIT {

    private static final String CHANNEL = "IT_REFUND_UNIQUE";
    private static final String TRADE_NO = "IT-RF-4200005678";
    private static final LocalDate BILL_DATE = LocalDate.of(2024, 1, 15);

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PaymentPlatformBillLineMapper mapper;

    @BeforeEach
    void resetRows() {
        jdbc.update("DELETE FROM payment_platform_bill_line WHERE platform_trade_no LIKE ?", "IT-RF-%");
        jdbc.update("DELETE FROM payment_reconciliation WHERE channel = ?", CHANNEL);
    }

    @Test
    @DisplayName("同一笔交易当日退款：支付行 + 退款行同 platform_trade_no 也能共存；真重复仍被拦")
    void sameDayRefundOfSameTradeNoIsAllowed_duplicateStillRejected() {
        long reconId = insertRecon();

        // 支付行：无退款单号
        mapper.insert(line(reconId, TRADE_NO, null, 300L));
        // 退款行：同 platform_trade_no，带退款单号 ⇒ 必须能插入（V561 下会撞键）
        mapper.insert(line(reconId, TRADE_NO, TRADE_NO + "-REF", -100L));
        // 第二笔部分退款：退款单号不同 ⇒ 也能共存
        mapper.insert(line(reconId, TRADE_NO, TRADE_NO + "-REF2", -100L));

        // 真重复（同号且都无退款单号）仍必须被唯一键拦下
        assertThrows(DuplicateKeyException.class,
                () -> mapper.insert(line(reconId, TRADE_NO, null, 300L)));
    }

    private long insertRecon() {
        Long id = jdbc.queryForObject(
                "INSERT INTO payment_reconciliation (recon_date, channel, status, detail) "
                        + "VALUES (?, ?, 'EMPTY', '{}'::jsonb) RETURNING recon_id",
                Long.class, BILL_DATE, CHANNEL);
        return id == null ? -1L : id;
    }

    private PaymentPlatformBillLine line(long reconId, String tradeNo, String refundNo, long amountCents) {
        PaymentPlatformBillLine entity = new PaymentPlatformBillLine();
        entity.setReconId(reconId);
        entity.setChannel("WECHAT");
        entity.setPlatformTradeNo(tradeNo);
        entity.setPlatformRefundNo(refundNo);
        entity.setMerchantOrderNo("IT-RF-ORDER");
        entity.setAmountCents(amountCents);
        entity.setTradeTime(Instant.parse("2024-01-15T02:00:00Z"));
        entity.setTradeType("WECHAT");
        entity.setMatched(false);
        entity.setRawDetail("\"it\"");
        return entity;
    }
}
