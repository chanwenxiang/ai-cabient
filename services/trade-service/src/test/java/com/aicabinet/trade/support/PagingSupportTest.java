package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PagingSupportTest {

    @Test
    void offset_normalPage() {
        assertEquals(0, PagingSupport.offset(0, 20, 55));
        assertEquals(40, PagingSupport.offset(2, 20, 55));
        assertEquals(55, PagingSupport.offset(3, 20, 55), "越界页钳到 total，返回空页");
    }

    /** 第18轮：page=Integer.MAX_VALUE 时 int 乘法溢出为负，subList 抛错变 500。 */
    @Test
    void offset_hugePageDoesNotOverflow() {
        assertEquals(55, PagingSupport.offset(Integer.MAX_VALUE, 100, 55));
        assertEquals(0, PagingSupport.offset(Integer.MAX_VALUE, 100, 0));
    }

    @Test
    void offset_negativeInputsClamped() {
        assertEquals(0, PagingSupport.offset(-5, 20, 55));
        assertEquals(0, PagingSupport.offset(0, 0, 55));
        assertEquals(0, PagingSupport.offset(1, 20, -1));
    }

    @Test
    void offsetOneBased_normalAndHugePage() {
        assertEquals(0, PagingSupport.offsetOneBased(1, 50, 120));
        assertEquals(100, PagingSupport.offsetOneBased(3, 50, 120));
        assertEquals(120, PagingSupport.offsetOneBased(Integer.MAX_VALUE, 200, 120));
        assertEquals(0, PagingSupport.offsetOneBased(0, 50, 120), "1-based 端点 page=0 按第1页");
    }
}
