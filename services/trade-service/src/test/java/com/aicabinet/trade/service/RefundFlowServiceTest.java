package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.RefundFlow;
import com.aicabinet.trade.mapper.RefundFlowMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B3（V485）：退款流水幂等钉——refundNo 唯一防重 / 无单号 24h 宽松防重 / 越界参数拒记。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefundFlowServiceTest {

    @Mock
    private RefundFlowMapper mapper;

    private RefundFlowService service;

    private CabinetOrder order;

    @BeforeEach
    void setUp() {
        // lambda 缓存：纯单测需注册 MyBatis-Plus 列缓存（铁律 28 家族：单独跑必红的顺序依赖）
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                RefundFlow.class);
        service = new RefundFlowService(mapper);
        order = new CabinetOrder();
        order.setOrderId("O1");
        order.setMerchantId("M1");
        order.setPayChannel("WECHAT");
        when(mapper.selectCount(any())).thenReturn(0L);
        when(mapper.insertIgnore(any(RefundFlow.class))).thenAnswer(inv -> {
            inv.getArgument(0, RefundFlow.class).setFlowId(99L);
            return 1;
        });
    }

    @Test
    void record_writesCopiedOrderFields_andTruncatesReason() {
        Instant givenAt = Instant.parse("2026-12-20T03:04:05Z");
        Long id = service.record(order, 500, RefundFlowService.METHOD_CHANNEL_REFUND,
                "RF-1", givenAt, "x".repeat(600));
        assertEquals(99L, id);
        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertEquals("O1", f.getOrderId());
            assertEquals("M1", f.getMerchantId());
            assertEquals("WECHAT", f.getOrderPayChannel());
            assertEquals(500, f.getAmountCents());
            assertEquals("RF-1", f.getRefundNo());
            // 变异测试（2026-12-23）：refund_method 落库必须断言（删除赋值会按渠道对账失真）
            assertEquals(RefundFlowService.METHOD_CHANNEL_REFUND, f.getRefundMethod(),
                    "refund_method 不得落 null/错值");
            assertEquals(givenAt, f.getRefundedAt(), "调用方给了退款时间必须原样保留（月账单分日键）");
            org.junit.jupiter.api.Assertions.assertTrue(f.getReason().length() <= 500,
                    "reason 必须截断到 500 以内（含截断标记），实际 " + f.getReason().length());
            org.junit.jupiter.api.Assertions.assertTrue(f.getReason().endsWith("...[截断]"));
            return true;
        }));
    }

    @Test
    void sameRefundNo_isIdempotentSkip() {
        when(mapper.selectCount(any())).thenReturn(1L);
        Long id = service.record(order, 500, RefundFlowService.METHOD_CHANNEL_REFUND,
                "RF-DUP", Instant.now(), "r");
        assertNull(id, "同 refundNo 已存在 ⇒ 幂等跳过（渠道重试不双记）");
        verify(mapper, never()).insertIgnore(any(RefundFlow.class));
    }

    @Test
    void localRefund_derivesIdemKeyFromCumulative() {
        order.setRefundedCents(200);
        Long id = service.record(order, 200, RefundFlowService.METHOD_BALANCE,
                null, Instant.now(), "r");
        assertEquals(99L, id);
        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertEquals("LOCAL:O1:BALANCE:200", f.getIdemKey());
            return true;
        }));
    }

    /** 同单同额第二笔合法部分退：累计额推进到 400 ⇒ 键不同，不会被合并。 */
    @Test
    void localSecondSameAmountRefund_getsDifferentIdemKey() {
        order.setRefundedCents(400);
        service.record(order, 200, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r");
        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertEquals("LOCAL:O1:BALANCE:400", f.getIdemKey());
            return true;
        }));
    }

    /** 同累计额重放：唯一索引裁决，插不进去即返回 null。 */
    @Test
    void localReplay_sameIdemKey_isIgnored() {
        order.setRefundedCents(200);
        when(mapper.insertIgnore(any(RefundFlow.class))).thenReturn(0);
        Long id = service.record(order, 200, RefundFlowService.METHOD_BALANCE,
                null, Instant.now(), "r");
        assertNull(id);
    }

    @Test
    void nonPositiveAmount_isRejected() {
        assertNull(service.record(order, 0, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r"));
        assertNull(service.record(order, -1, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r"));
        assertNull(service.record(null, 100, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r"));
        verify(mapper, never()).insertIgnore(any(RefundFlow.class));
    }

    @Test
    void record_nullMerchant_fallsBackToUnknown() {
        order.setMerchantId(null);
        Long id = service.record(order, 100, RefundFlowService.METHOD_BALANCE,
                null, Instant.now(), "r");
        assertEquals(99L, id);
        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertEquals("UNKNOWN", f.getMerchantId());
            return true;
        }));
    }

    // ── 变异测试补强（2026-12-23）──

    /** refundedAt 未传时必须默认 now()（此前全用例都传 Instant.now()，该分支零覆盖）。 */
    @Test
    void record_nullRefundedAt_defaultsToNow() {
        Instant before = Instant.now();
        Long id = service.record(order, 100, RefundFlowService.METHOD_BALANCE,
                null, null, "r");
        Instant after = Instant.now();

        assertEquals(99L, id);
        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertNotNull(f.getRefundedAt(), "refundedAt 为空必须兜底 now()，否则 NOT NULL 列写入失败/分日丢失");
            assertFalse(f.getRefundedAt().isBefore(before), "默认时间不得早于调用前");
            assertFalse(f.getRefundedAt().isAfter(after), "默认时间不得晚于调用后");
            return true;
        }));
    }

    /**
     * 调用方漏推进 refunded_cents（累计=0）时必须退回「以金额为兜底键」：
     * 否则不同金额退款会共用同一 idemKey 被 ON CONFLICT 静默吞掉。
     */
    @Test
    void record_zeroCumulativeRefunded_usesAmountAsFallbackIdemKey() {
        order.setRefundedCents(0);

        service.record(order, 300, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r");

        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertEquals("LOCAL:O1:BALANCE:300", f.getIdemKey(),
                    "累计额未推进时兜底键必须带金额，不能退化成 :0");
            return true;
        }));
    }

    @Test
    void record_zeroCumulativeRefunded_differentAmountsGetDistinctIdemKeys() {
        order.setRefundedCents(0);
        org.mockito.ArgumentCaptor<RefundFlow> captor =
                org.mockito.ArgumentCaptor.forClass(RefundFlow.class);

        service.record(order, 300, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r");
        service.record(order, 500, RefundFlowService.METHOD_BALANCE, null, Instant.now(), "r");

        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.times(2)).insertIgnore(captor.capture());
        assertEquals("LOCAL:O1:BALANCE:300", captor.getAllValues().get(0).getIdemKey());
        assertEquals("LOCAL:O1:BALANCE:500", captor.getAllValues().get(1).getIdemKey());
        assertNotEquals(captor.getAllValues().get(0).getIdemKey(),
                captor.getAllValues().get(1).getIdemKey(),
                "不同金额的兜底键必须不同，否则第二笔会被静默当成重放吞掉");
    }

    /** reason 为空（null）时落库应为 null，不得抛 NPE 或写成空串。 */
    @Test
    void record_nullReason_persistsNull() {
        service.record(order, 100, RefundFlowService.METHOD_BALANCE, null, Instant.now(), null);

        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertNull(f.getReason(), "reason=null 应保持 null");
            return true;
        }));
    }

    /** reason 恰好 500 字符（等于上限）不得被截断；边界改 {@code <} 会误截成 499 字符。 */
    @Test
    void record_reasonExactlyAtMaxLength_isKeptIntact() {
        String exact = "x".repeat(500);
        service.record(order, 100, RefundFlowService.METHOD_BALANCE, null, Instant.now(), exact);

        org.mockito.Mockito.verify(mapper).insertIgnore(org.mockito.ArgumentMatchers.argThat((RefundFlow f) -> {
            assertEquals(500, f.getReason().length(), "长度等于上限应原样保留，不得截断");
            assertEquals(exact, f.getReason());
            assertTrue(!f.getReason().endsWith("...[截断]"));
            return true;
        }));
    }
}
