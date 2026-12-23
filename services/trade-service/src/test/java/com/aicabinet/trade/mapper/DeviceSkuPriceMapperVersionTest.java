package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.DeviceSkuPriceId;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * R-06 核查（2026-12-23）：{@link DeviceSkuPriceMapper#save} 是自定义 default 方法——
 * 入参 {@code version} 语义是「期望版本（当前行版本）」，内部 +1 并带 {@code WHERE version=expected}
 * 做 CAS。商户端/运营端改价服务把 {@code request.expectedVersion()} 写回 row 后调 save，
 * 版本正是由这里自增的；若服务层改成 existing+1，WHERE 会落空并返回 409。
 */
class DeviceSkuPriceMapperVersionTest {

    private static DeviceSkuPrice existingRow(long version) {
        DeviceSkuPrice dbRow = new DeviceSkuPrice();
        dbRow.setId(new DeviceSkuPriceId("CAB-1", "SKU-A"));
        dbRow.setVersion(version);
        dbRow.setPriceCents(400);
        dbRow.setEnabled(true);
        return dbRow;
    }

    private static DeviceSkuPrice updatePayload(long expectedVersion) {
        DeviceSkuPrice row = new DeviceSkuPrice();
        row.setId(new DeviceSkuPriceId("CAB-1", "SKU-A"));
        row.setVersion(expectedVersion);
        row.setPriceCents(500);
        row.setEnabled(true);
        return row;
    }

    @Test
    void save_existingRow_incrementsVersionAndUsesExpectedVersionAsCasGuard() {
        DeviceSkuPriceMapper mapper = mock(DeviceSkuPriceMapper.class, CALLS_REAL_METHODS);
        when(mapper.selectOne(any())).thenReturn(existingRow(3));
        when(mapper.update(any(DeviceSkuPrice.class), any())).thenReturn(1);
        DeviceSkuPrice payload = updatePayload(3);

        DeviceSkuPrice saved = mapper.save(payload);

        assertEquals(4L, saved.getVersion(), "已有行保存后版本 +1");
        assertEquals(4L, payload.getVersion());
        verify(mapper).update(any(DeviceSkuPrice.class), any());
    }

    @Test
    void save_expectedVersionAlreadyBumped_returns409InsteadOfSilentOverwrite() {
        // 服务层若错误地把 expectedVersion 预先 +1 写回 row，CAS 的 WHERE version=expected 会匹配不到当前行
        DeviceSkuPriceMapper mapper = mock(DeviceSkuPriceMapper.class, CALLS_REAL_METHODS);
        when(mapper.selectOne(any())).thenReturn(existingRow(3));
        when(mapper.update(any(DeviceSkuPrice.class), any())).thenReturn(0);
        DeviceSkuPrice payload = updatePayload(4);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> mapper.save(payload));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(4L, payload.getVersion(), "冲突时恢复为入参期望版本，便于客户端重取后重试");
    }

    @Test
    void save_newRow_insertsWithVersionZero() {
        DeviceSkuPriceMapper mapper = mock(DeviceSkuPriceMapper.class, CALLS_REAL_METHODS);
        when(mapper.selectOne(any())).thenReturn(null);
        when(mapper.insert(any(DeviceSkuPrice.class))).thenReturn(1);
        DeviceSkuPrice payload = updatePayload(0);

        DeviceSkuPrice saved = mapper.save(payload);

        assertEquals(0L, saved.getVersion(), "新建覆盖价从版本 0 开始");
        verify(mapper, never()).update(any(DeviceSkuPrice.class), any());
    }
}
