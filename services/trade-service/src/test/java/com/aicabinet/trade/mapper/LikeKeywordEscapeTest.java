package com.aicabinet.trade.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LIKE 关键词转义钉：%/_/\ 是字面量不是通配符，否则搜 % 命中全表。
 * 此前仓储库存/会话/优惠券/促销四处 searchPage 未转义，与公告/订单 Mapper 口径不一致。
 */
class LikeKeywordEscapeTest {

    private static String lastDebug = "";

    private static void collectNestedParams(Object wrapper, java.util.Map<String, Object> out) {
        if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw) {
            out.putAll(aw.getParamNameValuePairs());
        }
        for (java.lang.reflect.Field f : wrapper.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object v = f.get(wrapper);
                if (v instanceof com.baomidou.mybatisplus.core.conditions.Wrapper<?> w) {
                    collectNestedParams(w, out);
                } else if (v instanceof java.util.Collection<?> col) {
                    for (Object o : col) {
                        if (o != null && o.getClass().getName().contains("Wrapper")) collectNestedParams(o, out);
                    }
                }
            } catch (Exception ignored) { }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> capturedParams(Object mapper) throws Exception {
        ArgumentCaptor<LambdaQueryWrapper> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify((BaseTradeMapper) mapper).selectPage(any(Page.class), captor.capture());
        String sql = captor.getValue().getCustomSqlSegment();
        java.util.Map<String, Object> pairs = captor.getValue().getParamNameValuePairs();
        if (pairs.isEmpty()) {
            // 嵌套 and(...) 参数在子 wrapper 中，触发 SQL 片段生成后由父 wrapper 合并或递归收集
            collectNestedParams(captor.getValue(), pairs);
        }
        lastDebug = sql + " pairs=" + pairs;
        return List.copyOf(pairs.values());
    }

    @Test
    void warehouseInventory_keywordWildcardsEscaped() throws Exception {
        WarehouseInventoryMapper mapper = mock(WarehouseInventoryMapper.class, CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(new Page<>()).when(mapper).selectPage(any(Page.class), any());

        mapper.searchPage(null, "a_b%c", 0, 10);

        assertTrue(capturedParams(mapper).contains("%a\\_b\\%c%"),
                "关键词里的 _/% 必须转义后才进 LIKE 参数: " + lastDebug);
    }

    @Test
    void couponDefinition_keywordWildcardsEscaped() throws Exception {
        CouponDefinitionMapper mapper = mock(CouponDefinitionMapper.class, CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(new Page<>()).when(mapper).selectPage(any(Page.class), any());

        mapper.searchPage("%", null, 0, 10);

        assertTrue(capturedParams(mapper).contains("%\\%%"), "搜 % 不得变成全表命中: " + lastDebug);
    }

    @Test
    void promotionActivity_keywordWildcardsEscaped() throws Exception {
        PromotionActivityMapper mapper = mock(PromotionActivityMapper.class, CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(new Page<>()).when(mapper).selectPage(any(Page.class), any());

        mapper.searchPage("_", null, 0, 10);

        assertTrue(capturedParams(mapper).contains("%\\_%"), "搜 _ 不得匹配任意单字符: " + lastDebug);
    }

    @Test
    void shoppingSession_keywordAndOpsPrefixEscaped() throws Exception {
        ShoppingSessionMapper mapper = mock(ShoppingSessionMapper.class, CALLS_REAL_METHODS);
        org.mockito.Mockito.doReturn(new Page<>()).when(mapper).selectPage(any(Page.class), any());

        mapper.findByFiltersOrderByUpdatedAtDesc(
                new ShoppingSessionMapper.SessionFilterCriteria(
                        null, null, null, null, null, null, null, null, "%", null, "OPS"),
                org.springframework.data.domain.PageRequest.of(0, 10));

        List<Object> params = capturedParams(mapper);
        assertTrue(params.contains("%\\%%"), "会话关键词 % 必须转义: " + lastDebug);
        assertTrue(params.contains("OPS\\_REMOTE:%"),
                "OPS_REMOTE: 前缀里的 _ 是通配符，必须转义成字面量: " + lastDebug);
    }
}
