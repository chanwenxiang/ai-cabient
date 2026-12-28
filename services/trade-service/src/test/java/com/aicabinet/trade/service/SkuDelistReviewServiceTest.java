package com.aicabinet.trade.service;

import com.aicabinet.common.dto.SkuDelistReviewDto;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.SkuDelistReview;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.SkuDelistReviewMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SkuDelistReviewServiceTest {

    static {
        // decide 清列走 LambdaUpdateWrapper：纯 Mockito 环境需手动注册 TableInfo 缓存
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                SkuDelistReview.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                SkuCatalog.class);
    }

    @Mock private CabinetOrderLineMapper lineRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private SkuDelistReviewMapper reviewRepository;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private AdminAuditService auditService;

    private SkuDelistReviewService service() {
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        SkuDelistReviewService svc = new SkuDelistReviewService(lineRepository, inventoryRepository,
                skuCatalogRepository, reviewRepository, inventoryLotService, distributedLockService,
                auditService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "self", svc);
        return svc;
    }

    private static SkuCatalog sku(String id, String name, String status) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(id);
        s.setSkuName(name);
        s.setCategory("饮料");
        s.setStatus(status);
        return s;
    }

    @Test
    void runReview_shouldCreatePendingRowsForSkus() {
        SkuDelistReviewService service = service();
        when(lineRepository.skuBreakdownSinceCountable(any(), any()))
                .thenReturn(List.<Object[]>of(
                        new Object[]{"SKU-A", "可乐", 90, 18000L, 9000L},
                        new Object[]{"SKU-B", "果汁", 1, 300L, 150L}));
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId("CAB-1");
        inv.setSkuId("SKU-A");
        inv.setQuantity(12);
        inv.setCapacity(20);
        when(inventoryRepository.findAllAfter(null, null, SkuDelistReviewService.STOCK_PAGE_SIZE))
                .thenReturn(List.of(inv));
        when(inventoryLotService.deviceUsesLotLedger(anyString())).thenReturn(false);
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(List.of(sku("SKU-A", "可乐", "ACTIVE"), sku("SKU-B", "果汁", "ACTIVE")));
        when(reviewRepository.findBySkuId(anyString())).thenReturn(Optional.empty());
        when(reviewRepository.findAll()).thenReturn(List.of());

        List<SkuDelistReviewDto> result = service.runReview(1L, 30);

        assertEquals(0, result.size()); // list() 返回空（mock 未持久化）；重点验证 insert 被调用
        verify(reviewRepository, org.mockito.Mockito.times(2)).insert(any(SkuDelistReview.class));
    }

    @Test
    void runReview_shouldSkipInactiveSkus() {
        SkuDelistReviewService service = service();
        when(lineRepository.skuBreakdownSinceCountable(any(), any())).thenReturn(List.<Object[]>of());
        when(inventoryRepository.findAllAfter(null, null, SkuDelistReviewService.STOCK_PAGE_SIZE))
                .thenReturn(List.of());
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(List.of(sku("SKU-A", "可乐", "ACTIVE"), sku("SKU-B", "果汁", "INACTIVE")));
        when(reviewRepository.findBySkuId(anyString())).thenReturn(Optional.empty());
        when(reviewRepository.findAll()).thenReturn(List.of());

        service.runReview(1L, 30);

        // 已下架 SKU 不建评审行：负向漂移=去掉过滤后此断言会变 2 次
        verify(reviewRepository, org.mockito.Mockito.times(1)).insert(any(SkuDelistReview.class));
        verify(reviewRepository, org.mockito.Mockito.never())
                .insert(org.mockito.ArgumentMatchers.argThat(r -> r != null && "SKU-B".equals(r.getSkuId())));
    }

    /**
     * 🔴 定时任务（SkuReviewScheduler）没有登录人 ⇒ 传 null；而审计行 operator_id 是 NOT NULL + FK(user_info)，
     * 透传 null 会让整轮事务抛约束错并回滚（2026-11-06 服务器实测：SKU_DELIST_REVIEW_RUN 连续 5 条 ERROR，
     * 选品复核每天一行都没落库）⇒ 必须归一到系统操作人 0。
     * 负向漂移：把 runReview 改回直接透传 operatorId，本断言立刻红。
     */
    @Test
    void runReview_nullOperatorFromScheduler_shouldAuditAsSystemOperator() {
        SkuDelistReviewService service = service();
        when(lineRepository.skuBreakdownSinceCountable(any(), any())).thenReturn(List.<Object[]>of());
        when(inventoryRepository.findAllAfter(null, null, SkuDelistReviewService.STOCK_PAGE_SIZE))
                .thenReturn(List.of());
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(List.of(sku("SKU-A", "可乐", "ACTIVE")));
        when(reviewRepository.findBySkuId(anyString())).thenReturn(Optional.empty());
        when(reviewRepository.findAll()).thenReturn(List.of());

        service.runReview(null, 30);

        verify(auditService).appendLog(
                org.mockito.ArgumentMatchers.eq(0L),
                org.mockito.ArgumentMatchers.eq("SKU_DELIST_REVIEW_RUN"),
                org.mockito.ArgumentMatchers.eq("SKU_DELIST_REVIEW"),
                org.mockito.ArgumentMatchers.eq("-"),
                org.mockito.ArgumentMatchers.eq("days=30,rows=0"));
    }

    @Test
    void runReview_stockBeyondFirstPage_isAggregatedNotTruncated() {
        SkuDelistReviewService service = service();
        // 窗口 30 天销量 30 ⇒ 日均 1，库存天数 = 总库存，可直接验聚合是否漏页
        when(lineRepository.skuBreakdownSinceCountable(any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{"SKU-A", "可乐", 30, 6000L, 3000L}));
        int pageSize = SkuDelistReviewService.STOCK_PAGE_SIZE;
        java.util.List<DeviceSkuInventory> firstPage = new java.util.ArrayList<>();
        for (int i = 0; i < pageSize; i++) {
            DeviceSkuInventory inv = new DeviceSkuInventory();
            inv.setDeviceId(String.format("CAB-%04d", i));
            inv.setSkuId("SKU-A");
            inv.setQuantity(1);
            firstPage.add(inv);
        }
        DeviceSkuInventory tail = new DeviceSkuInventory();
        tail.setDeviceId("CAB-ZZZZ");
        tail.setSkuId("SKU-A");
        tail.setQuantity(7);
        when(inventoryRepository.findAllAfter(null, null, pageSize)).thenReturn(firstPage);
        when(inventoryRepository.findAllAfter(
                String.format("CAB-%04d", pageSize - 1), "SKU-A", pageSize))
                .thenReturn(List.of(tail));
        when(inventoryLotService.deviceUsesLotLedger(anyString())).thenReturn(false);
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(List.of(sku("SKU-A", "可乐", "ACTIVE")));
        when(reviewRepository.findBySkuId(anyString())).thenReturn(Optional.empty());
        when(reviewRepository.findAll()).thenReturn(List.of());

        service.runReview(1L, 30);

        // 旧 findAllLimit(5000) 口径下尾页 7 件会被截断，库存天数只剩第一页件数
        verify(reviewRepository).insert(org.mockito.ArgumentMatchers.argThat(
                r -> r != null && Integer.valueOf(pageSize + 7).equals(r.getStockDays())));
    }

    @Test
    void list_shouldExcludeRowsOfInactiveSkus() {
        SkuDelistReviewService service = service();
        SkuDelistReview activeRow = new SkuDelistReview();
        activeRow.setId(1L);
        activeRow.setSkuId("SKU-A");
        SkuDelistReview inactiveRow = new SkuDelistReview();
        inactiveRow.setId(2L);
        inactiveRow.setSkuId("SKU-B");
        when(reviewRepository.findAll()).thenReturn(List.of(activeRow, inactiveRow));
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(List.of(sku("SKU-A", "可乐", "ACTIVE"), sku("SKU-B", "果汁", "INACTIVE")));

        List<SkuDelistReviewDto> result = service.list();

        // 负向漂移=去掉 list() 过滤后此断言会变 2
        assertEquals(1, result.size());
        assertEquals("SKU-A", result.get(0).skuId());
    }

    @Test
    void decide_shouldMarkDelistedAndDisableSku() {
        SkuDelistReviewService service = service();
        SkuDelistReview review = new SkuDelistReview();
        review.setId(1L);
        review.setSkuId("SKU-A");
        review.setReviewStatus("PENDING");
        SkuCatalog sku = sku("SKU-A", "可乐", "ACTIVE");
        when(reviewRepository.findBySkuIdForUpdate("SKU-A")).thenReturn(Optional.of(review));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc()).thenReturn(List.of(sku));

        SkuDelistReviewDto dto = service.decide("SKU-A", "DELIST", "滞销", null, 1L);

        assertEquals("DELISTED", dto.reviewStatus());
        assertEquals("INACTIVE", sku.getStatus());
        verify(reviewRepository).save(review);
        verify(skuCatalogRepository).save(sku);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("SKU_DELIST_DECIDE"),
                org.mockito.ArgumentMatchers.eq("SKU"),
                org.mockito.ArgumentMatchers.eq("SKU-A"),
                org.mockito.ArgumentMatchers.contains("action=DELIST"));
    }

    @Test
    void decide_shouldKeepSku() {
        SkuDelistReviewService service = service();
        SkuDelistReview review = new SkuDelistReview();
        review.setId(1L);
        review.setSkuId("SKU-A");
        review.setReviewStatus("PENDING");
        SkuCatalog sku = sku("SKU-A", "可乐", "ACTIVE");
        when(reviewRepository.findBySkuIdForUpdate("SKU-A")).thenReturn(Optional.of(review));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc()).thenReturn(List.of(sku));

        SkuDelistReviewDto dto = service.decide("SKU-A", "KEEP", null, null, 1L);

        assertEquals("KEPT", dto.reviewStatus());
        assertEquals("ACTIVE", sku.getStatus());
    }

    /** 已确认下架后不能再「保留」改写评审：商品不会因此重新上架，只会留矛盾记录。 */
    @Test
    void decide_delistedReview_keepShouldConflict() {
        SkuDelistReviewService service = service();
        SkuDelistReview review = new SkuDelistReview();
        review.setId(1L);
        review.setSkuId("SKU-A");
        review.setReviewStatus("DELISTED");
        SkuCatalog sku = sku("SKU-A", "可乐", "INACTIVE");
        when(reviewRepository.findBySkuIdForUpdate("SKU-A")).thenReturn(Optional.of(review));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.decide("SKU-A", "KEEP", null, null, 1L));
        verify(reviewRepository, org.mockito.Mockito.never()).save(any());
    }

    /** 替换 SKU 必须存在且在售，不能填不存在/已停售的 SKU 当替换建议。 */
    @Test
    void decide_replaceSkuNotOnShelfShouldReject() {
        SkuDelistReviewService service = service();
        SkuDelistReview review = new SkuDelistReview();
        review.setId(1L);
        review.setSkuId("SKU-A");
        review.setReviewStatus("PENDING");
        SkuCatalog sku = sku("SKU-A", "可乐", "ACTIVE");
        SkuCatalog replace = sku("SKU-B", "果汁", "INACTIVE");
        when(reviewRepository.findBySkuIdForUpdate("SKU-A")).thenReturn(Optional.of(review));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuCatalogRepository.findById("SKU-B")).thenReturn(Optional.of(replace));

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.decide("SKU-A", "DELIST", "滞销", "SKU-B", 1L));
        verify(reviewRepository, org.mockito.Mockito.never()).save(any());
    }

    /** 禁售商品不进诊断（与已下架同理，且确认下架不得把禁售降级）。 */
    @Test
    void runReview_shouldSkipDisabledSkus() {
        SkuDelistReviewService service = service();
        when(lineRepository.skuBreakdownSinceCountable(any(), any()))
                .thenReturn(List.<Object[]>of());
        when(inventoryRepository.findAllAfter(null, null, SkuDelistReviewService.STOCK_PAGE_SIZE))
                .thenReturn(List.of());
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(List.of(sku("SKU-A", "可乐", "ACTIVE"), sku("SKU-B", "果汁", "DISABLED")));
        when(reviewRepository.findBySkuId(anyString())).thenReturn(Optional.empty());
        when(reviewRepository.findAll()).thenReturn(List.of());

        service.runReview(1L, 30);

        verify(reviewRepository, org.mockito.Mockito.times(1)).insert(any(SkuDelistReview.class));
    }
}
