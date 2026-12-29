package com.aicabinet.trade.service;

import com.aicabinet.trade.config.GlobalExceptionHandler;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.PrepOrderItem;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 外部82条商户端 M1-M22 回归（2026-12-29）：覆盖可纯单测的修复点。
 * M1/M3/M4/M5/M7/M8/M9/M15/M16/M17 的范围/权限语义由既有服务测试与
 * 部署后验收覆盖，此处钉住参数校验、开关、已读、令牌等纯逻辑。
 */
class MerchantExternal82FixTest {

    // M2：改价开关按目标商户判定，借别家开关不得放行
    @Test
    void pricingGate_requiresTargetMerchantSwitch() {
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        when(scope.allowedMerchantIds(7L)).thenReturn(Set.of("M-A", "M-B"));
        Merchant a = new Merchant();
        a.setAllowMerchantPricingEdit(true);
        Merchant b = new Merchant();
        b.setAllowMerchantPricingEdit(false);
        when(merchantMapper.findById("M-A")).thenReturn(Optional.of(a));
        when(merchantMapper.findById("M-B")).thenReturn(Optional.of(b));
        MerchantSelfServiceGate gate = new MerchantSelfServiceGate(merchantMapper, scope);

        gate.requirePricingEditForMerchant(7L, "M-A");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> gate.requirePricingEditForMerchant(7L, "M-B"));
        assertEquals(403, ex.getStatusCode().value());
        assertThrows(ResponseStatusException.class,
                () -> gate.requirePricingEditForMerchant(7L, "M-OTHER"));
    }

    // M6：补货备注保留在 notes，标记首行不变
    @Test
    void selfInitiatedNotes_keepsRemark() {
        assertEquals("self-initiated by user 7",
                MerchantReplenishmentService.selfInitiatedNotes(7L, "  "));
        assertEquals("self-initiated by user 7\n备注：多带两箱水",
                MerchantReplenishmentService.selfInitiatedNotes(7L, "多带两箱水"));
        String longRemark = "x".repeat(300);
        assertTrue(MerchantReplenishmentService.selfInitiatedNotes(7L, longRemark).length() < 260);
    }

    // M11/M12：非法日期/月份 400，不 500、不静默回落
    @Test
    void financeDateParams_invalidIs400() throws Exception {
        assertEquals(400, invokeFinanceParse("parseDateStart", "2026-13-40"));
        assertEquals(400, invokeFinanceParse("parseDateEnd", "not-a-date"));
        assertEquals(400, invokeFinanceParse("parseMonthOrNull", "2026-13"));
        Method ym = MerchantFinanceService.class.getDeclaredMethod(
                "parseYearMonthOrDefault", String.class, java.time.YearMonth.class);
        ym.setAccessible(true);
        InvocationTargetException ex = assertThrows(InvocationTargetException.class,
                () -> ym.invoke(null, "2026-13", java.time.YearMonth.now()));
        assertEquals(400, ((ResponseStatusException) ex.getCause()).getStatusCode().value());
    }

    private int invokeFinanceParse(String name, String arg) throws Exception {
        Method m = MerchantFinanceService.class.getDeclaredMethod(name, String.class);
        m.setAccessible(true);
        InvocationTargetException ex = assertThrows(InvocationTargetException.class,
                () -> m.invoke(null, arg));
        return ((ResponseStatusException) ex.getCause()).getStatusCode().value();
    }

    // M13：标记已读只写本人行，不写共享 read_at
    @Test
    void markMerchantRead_writesPerUserRowOnly() {
        NotificationLogMapper logMapper = mock(NotificationLogMapper.class);
        DistributedLockService lock = mock(DistributedLockService.class);
        when(lock.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        NotificationLog log = new NotificationLog();
        log.setId(42L);
        log.setMerchantId("M-A");
        log.setAudience("MERCHANT");
        when(logMapper.findByIdForUpdate(42L)).thenReturn(Optional.of(log));
        NotificationService service = new NotificationService(
                null, logMapper, null, null, lock, null, null, null);

        service.markMerchantRead(List.of("M-A"), 7L, 42L);

        verify(logMapper).insertMerchantRead(42L, 7L);
        verify(logMapper, never()).save(log);
        assertEquals(null, log.getReadAt());
        // 不在绑定集内的商户消息不得标记
        assertThrows(ResponseStatusException.class,
                () -> service.markMerchantRead(List.of("M-B"), 7L, 42L));
    }

    // M21：明细令牌随确认量/勾选变化，顺序无关
    @Test
    void prepItemsVersion_changesWithContent() {
        PrepOrderItem i1 = prepItem("SKU-1", 3, true);
        PrepOrderItem i2 = prepItem("SKU-2", 5, false);
        String v1 = MerchantPrepOrderService.itemsVersion(List.of(i1, i2));
        assertEquals(v1, MerchantPrepOrderService.itemsVersion(List.of(i2, i1)));
        assertNotEquals(v1, MerchantPrepOrderService.itemsVersion(
                List.of(prepItem("SKU-1", 4, true), i2)));
        assertNotEquals(v1, MerchantPrepOrderService.itemsVersion(
                List.of(prepItem("SKU-1", 3, false), i2)));
        assertNotEquals(v1, MerchantPrepOrderService.itemsVersion(List.of(i1)));
    }

    private PrepOrderItem prepItem(String skuId, int qty, boolean checked) {
        PrepOrderItem item = new PrepOrderItem();
        item.setSkuId(skuId);
        item.setConfirmQty(qty);
        item.setChecked(checked);
        return item;
    }

    // M22：已退场路径族判定（gather status 兼容入口不算退场）
    @Test
    void retiredMerchantPaths() throws Exception {
        Method m = GlobalExceptionHandler.class.getDeclaredMethod("isRetiredMerchantPath", String.class);
        m.setAccessible(true);
        assertTrue((Boolean) m.invoke(null, "/api/v2/merchant/devices/D1/jiangyi/gather/start"));
        assertFalse((Boolean) m.invoke(null, "/api/v2/merchant/devices/D1/jiangyi/gather/status"));
        assertTrue((Boolean) m.invoke(null, "/api/v2/merchant/devices/D1/slots"));
        assertTrue((Boolean) m.invoke(null, "/api/v2/merchant/slots/adjust"));
        assertFalse((Boolean) m.invoke(null, "/api/v2/merchant/orders"));
    }
}
