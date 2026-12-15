package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.PrepOrder;
import com.aicabinet.trade.domain.PrepOrderItem;
import com.aicabinet.trade.mapper.PrepOrderItemMapper;
import com.aicabinet.trade.mapper.PrepOrderMapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 备货单（CB-104）真库回归：钉住单测覆盖不到的 SQL 语义。
 *
 * <p>背景（2026-12-15 代码审查 P2-4）：{@code PrepOrderMapper.insertDraftIfAbsent} 是
 * {@code INSERT … ON CONFLICT (device_id) WHERE status='DRAFT' DO NOTHING RETURNING prep_order_id}
 * 配 {@code @Options(useGeneratedKeys=true)}，仓内没有同类先例，而 {@code prep_order} 在
 * {@code src/test} 里只有 Mockito 用例 ⇒ 一旦驱动不回填主键，就会走「回读刚插的单」分支返回
 * 一张**空明细**的 DRAFT，并被 {@code uk_prep_order_device_draft} 锁死（再点生成只幂等拿回空单）。
 * 本 IT 走真库钉三件事：主键回填、撞唯一索引返回 0 且不抛 25P02、明细与终态回写的读写语义。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class PrepOrderSqlIT {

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
    private PrepOrderMapper prepOrderMapper;

    @Autowired
    private PrepOrderItemMapper prepOrderItemMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private PrepOrder draft(String deviceId) {
        PrepOrder order = new PrepOrder();
        order.setDeviceId(deviceId);
        order.setMerchantId("M-IT");
        order.setStatus(PrepOrder.STATUS_DRAFT);
        order.setGeneratedBy(9L);
        order.setGeneratedAt(Instant.now());
        return order;
    }

    @Test
    void insertDraftIfAbsent_backfillsGeneratedKey_andSecondInsertReturnsZeroWithoutAbortingTx() {
        PrepOrder first = draft("IT-PREP-1");

        assertEquals(1, prepOrderMapper.insertDraftIfAbsent(first));
        assertNotNull(first.getPrepOrderId(), "RETURNING + useGeneratedKeys 必须回填主键，否则会返回空明细单");

        // 同柜第二次生成：撞部分唯一索引 ⇒ DO NOTHING、返回 0；关键是不能把事务打成 aborted
        PrepOrder second = draft("IT-PREP-1");
        assertEquals(0, prepOrderMapper.insertDraftIfAbsent(second));
        assertNull(second.getPrepOrderId());

        // 事务仍可用：回读并发方落下的那张（service 的幂等分支依赖这一点）
        PrepOrder raced = prepOrderMapper.selectById(first.getPrepOrderId());
        assertNotNull(raced);
        assertEquals(PrepOrder.STATUS_DRAFT, raced.getStatus());
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM prep_order WHERE device_id = ?", Integer.class, "IT-PREP-1");
        assertEquals(1, rows, "同柜只允许一张待锁定单");
    }

    @Test
    void items_insertAndRead_byPrepOrderId() {
        PrepOrder order = draft("IT-PREP-2");
        assertEquals(1, prepOrderMapper.insertDraftIfAbsent(order));

        PrepOrderItem item = new PrepOrderItem();
        item.setPrepOrderId(order.getPrepOrderId());
        item.setSkuId("SKU-IT-1");
        item.setCurrentQty(2);
        item.setCapacity(6);
        item.setSuggestQty(4);
        item.setConfirmQty(3);
        item.setChecked(false);
        item.setPackQty(24);
        item.setUnit("罐");
        prepOrderItemMapper.insert(item);

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM prep_order_item WHERE prep_order_id = ?",
                Integer.class, order.getPrepOrderId());
        assertEquals(1, rows);
        Integer confirm = jdbcTemplate.queryForObject(
                "SELECT confirm_qty FROM prep_order_item WHERE prep_order_id = ? AND sku_id = ?",
                Integer.class, order.getPrepOrderId(), "SKU-IT-1");
        assertEquals(3, confirm);
    }

    @Test
    void completeWriteBack_movesLockedToCompleted_onceOnly() {
        // 与 ReplenishmentService.markPrepOrderCompleted 同一形状：只从 LOCKED 出发、按 task_id 命中
        PrepOrder order = draft("IT-PREP-3");
        assertEquals(1, prepOrderMapper.insertDraftIfAbsent(order));
        jdbcTemplate.update(
                "UPDATE prep_order SET status = 'LOCKED', task_id = ?, locked_at = now() WHERE prep_order_id = ?",
                99001L, order.getPrepOrderId());

        UpdateWrapper<PrepOrder> complete = new UpdateWrapper<PrepOrder>()
                .eq("task_id", 99001L)
                .eq("status", PrepOrder.STATUS_LOCKED)
                .set("status", PrepOrder.STATUS_COMPLETED)
                .set("completed_by", 7L)
                .set("completed_at", Instant.now());
        assertEquals(1, prepOrderMapper.update(null, complete));

        PrepOrder done = prepOrderMapper.selectById(order.getPrepOrderId());
        assertEquals(PrepOrder.STATUS_COMPLETED, done.getStatus());
        assertNotNull(done.getCompletedAt(), "完成时间必须落库（汇总口径与前端状态都读它）");
        // 幂等：重复完成（任务重入完成）不得再改一行
        assertEquals(0, prepOrderMapper.update(null, complete));
    }
}
