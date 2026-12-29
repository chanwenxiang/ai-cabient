package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpsertSkuRequest;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.AliyunCategoryMappingMapper;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V612 召回通知已购消费者 + SKU 溯源字段应用。 */
@ExtendWith(MockitoExtension.class)
class SkuRecallNotifyTest {

    static {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SkuCatalog.class);
        TableInfoHelper.initTableInfo(assistant, CabinetOrderLine.class);
        TableInfoHelper.initTableInfo(assistant, CabinetOrder.class);
    }

    @Mock PermissionService permissionService;
    @Mock SkuCatalogMapper skuCatalogRepository;
    @Mock AliyunCategoryMappingMapper aliyunCategoryMappingRepository;
    @Mock UserInfoMapper userInfoRepository;
    @Mock AdminAuditService auditService;
    @Mock FileAttachmentService fileAttachmentService;
    @Mock SkuSceneLimitService skuSceneLimitService;
    @Mock CabinetOrderLineMapper orderLineMapper;
    @Mock CabinetOrderMapper orderMapper;
    @Mock NotificationService notificationService;

    private OpsCatalogAdminService service;

    @BeforeEach
    void setUp() {
        service = new OpsCatalogAdminService(permissionService, skuCatalogRepository,
                aliyunCategoryMappingRepository, userInfoRepository, auditService,
                fileAttachmentService, skuSceneLimitService);
        service.setRecallNotifyDeps(orderLineMapper, orderMapper, notificationService);
    }

    private SkuCatalog sku() {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("1001");
        sku.setSkuName("测试饮料");
        sku.setManufacturer("XX食品有限公司");
        sku.setProductionLicenseNo("SC123");
        return sku;
    }

    private CabinetOrderLine line(String orderId, String batchNo) {
        CabinetOrderLine line = new CabinetOrderLine();
        line.setOrderId(orderId);
        line.setSkuId("1001");
        line.setBatchNo(batchNo);
        return line;
    }

    private CabinetOrder order(String orderId, Long userId, String status) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(orderId);
        order.setUserId(userId);
        order.setStatus(status);
        return order;
    }

    @Test
    void notifyRecallPurchasers_dedupsByOrderAndSkipsCancelled() {
        when(orderLineMapper.selectList(any())).thenReturn(List.of(
                line("O1", "B1"), line("O1", "B2"), line("O2", "B1"), line("O3", null)));
        when(orderMapper.findById("O1")).thenReturn(Optional.of(order("O1", 11L, "PAID")));
        when(orderMapper.findById("O2")).thenReturn(Optional.of(order("O2", 22L, "CANCELLED")));
        when(orderMapper.findById("O3")).thenReturn(Optional.of(order("O3", null, "PAID")));

        int notified = service.notifyRecallPurchasers(sku(), "微生物超标");

        assertEquals(1, notified);
        // 幂等键按 sku+order，重复召回不重复推送；正文带批次与厂家溯源
        verify(notificationService).notifyConsumerDirectInApp(
                eq(11L), eq("sku_recall_safety"), contains("测试饮料"),
                contains("B1"), eq("SKU_RECALL"), eq("O1"), eq("sku-recall:1001:O1"));
        verify(notificationService, never()).notifyConsumerDirectInApp(
                eq(22L), any(), any(), any(), any(), any(), any());
    }

    @Test
    void notifyRecallPurchasers_noDepsReturnsZero() {
        OpsCatalogAdminService bare = new OpsCatalogAdminService(permissionService,
                skuCatalogRepository, aliyunCategoryMappingRepository, userInfoRepository,
                auditService, fileAttachmentService, skuSceneLimitService);
        assertEquals(0, bare.notifyRecallPurchasers(sku(), null));
    }

    @Test
    void applySkuRequest_traceabilityFields() {
        SkuCatalog sku = new SkuCatalog();
        sku.setManufacturer("旧厂家");
        UpsertSkuRequest request = new UpsertSkuRequest(
                null, "可乐", 350, null, true, null, null, null, null, "ACTIVE",
                null, 7, 0, "AMBIENT", null, null, null, null, null, null, null,
                null, null, "550ml", "瓶", 1, null, null, null, null,
                "新厂家", "SC999", "广东", null);
        OpsCatalogAdminService.applySkuRequest(sku, request);
        assertEquals("新厂家", sku.getManufacturer());
        assertEquals("SC999", sku.getProductionLicenseNo());
        assertEquals("广东", sku.getOriginPlace());
    }

    @Test
    void applySkuRequest_nullTraceabilityKeepsExisting() {
        SkuCatalog sku = new SkuCatalog();
        sku.setManufacturer("旧厂家");
        UpsertSkuRequest request = new UpsertSkuRequest(
                null, "可乐", 350, null, true, null, null, null, null, "ACTIVE",
                null, 7, 0, "AMBIENT", null, null, null, null, null, null, null,
                null, null, "550ml", "瓶", 1, null, null, null, null);
        OpsCatalogAdminService.applySkuRequest(sku, request);
        assertEquals("旧厂家", sku.getManufacturer());
    }
}
