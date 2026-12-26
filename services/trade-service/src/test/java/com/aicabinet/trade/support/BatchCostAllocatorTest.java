package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BatchCostAllocatorTest {

    @Test
    void allocate_conservesRemainderAcrossPieces() {
        long remaining = 100L;
        long sum = 0L;
        for (int qty = 3; qty >= 1; qty--) {
            long take = BatchCostAllocator.allocate(remaining, qty, 1);
            sum += take;
            remaining -= take;
        }
        assertEquals(100L, sum);
        assertEquals(0L, remaining);
    }

    @Test
    void allocate_oneCentAcross24Pieces_notLost() {
        assertEquals(0L, BatchCostAllocator.allocate(1L, 24, 1));
        assertEquals(1L, BatchCostAllocator.allocate(1L, 24, 24));
        assertEquals(1L, BatchCostAllocator.allocate(1L, 1, 1));
    }

    @Test
    void caseCostForPieces_exactForWholeCases() {
        assertEquals(4800L, BatchCostAllocator.caseCostForPieces(4800, 24, 24));
        assertEquals(9600L, BatchCostAllocator.caseCostForPieces(4800, 24, 48));
        assertEquals(100L, BatchCostAllocator.caseCostForPieces(100, 3, 3));
    }

    @Test
    void allocate_invalidQtyReturnsZeroAndOverTakeReturnsAll() {
        assertEquals(0L, BatchCostAllocator.allocate(100, 0, 1));
        assertEquals(100L, BatchCostAllocator.allocate(100, 3, 4));
    }
}
