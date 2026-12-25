package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ShoppingSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-25 实锤：真实消费 ¥1 后 ¥0.10 预授权长期 FROZEN。
 * capture 已在 reload 副本上写 CAPTURED，结算编排手里的第三份旧副本随后
 * {@code setOrderId + save(session)} 整行 updateById 把终态盖回 FROZEN。
 * {@link ShoppingSessionMapper#save} 的终态吸收守卫必须挡住这种回退，
 * 同时不拦 ConsumerPreauthService 自己的 FROZEN→终态写入。
 */
class ShoppingSessionMapperPreauthGuardTest {

    private static ShoppingSession session(String preauthStatus, int preauthCents) {
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-GUARD-1");
        s.setUserId(20L);
        s.setPreauthStatus(preauthStatus);
        s.setPreauthCents(preauthCents);
        return s;
    }

    private static ShoppingSessionMapper mapperWithExisting(ShoppingSession existing) {
        ShoppingSessionMapper mapper = mock(ShoppingSessionMapper.class, CALLS_REAL_METHODS);
        when(mapper.selectById("S-GUARD-1")).thenReturn(existing);
        when(mapper.updateById(any(ShoppingSession.class))).thenReturn(1);
        return mapper;
    }

    /** 结算旧副本（FROZEN）整行 save：终态保留，其余字段（orderId）照常写。 */
    @Test
    void save_staleFrozenCopy_doesNotResurrectCaptured() {
        ShoppingSessionMapper mapper = mapperWithExisting(session("CAPTURED", 10));
        ShoppingSession stale = session("FROZEN", 10);
        stale.setOrderId("O-GUARD-1");

        mapper.save(stale);

        assertEquals("CAPTURED", stale.getPreauthStatus(),
                "旧副本整行 save 不得把 CAPTURED 盖回 FROZEN");
        assertEquals(10, stale.getPreauthCents());
        assertEquals("O-GUARD-1", stale.getOrderId(), "非预授权字段照常更新");
        verify(mapper).updateById(stale);
    }

    /** 渠道腿同理：RELEASED 不得被旧副本的 NONE/0 盖掉。 */
    @Test
    void save_staleNoneCopy_doesNotResurrectReleased() {
        ShoppingSessionMapper mapper = mapperWithExisting(session("RELEASED", 10));
        ShoppingSession stale = session("NONE", 0);

        mapper.save(stale);

        assertEquals("RELEASED", stale.getPreauthStatus());
        assertEquals(10, stale.getPreauthCents());
        verify(mapper).updateById(stale);
    }

    /** 核销写入本身（库里 FROZEN、实体 CAPTURED）不得被守卫拦下。 */
    @Test
    void save_frozenToCaptured_isAllowed() {
        ShoppingSessionMapper mapper = mapperWithExisting(session("FROZEN", 10));
        ShoppingSession captureWrite = session("CAPTURED", 10);

        mapper.save(captureWrite);

        assertEquals("CAPTURED", captureWrite.getPreauthStatus());
        verify(mapper).updateById(captureWrite);
    }
}
