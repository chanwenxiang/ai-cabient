package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiGatherClient;
import com.aicabinet.trade.client.JiangyiRestockException;
import com.aicabinet.trade.client.JiangyiRestockClient;
import com.aicabinet.trade.dto.JiangyiRestockDtos.ProductCreateCommand;
import com.aicabinet.trade.dto.JiangyiRestockDtos.ProductState;
import com.aicabinet.trade.dto.JiangyiRestockDtos.State;
import com.aicabinet.trade.dto.JiangyiRestockDtos.ProductCategory;
import com.aicabinet.trade.domain.JiangyiClassMapping;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiSkuJiangyiLink;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiGatherDtos.GatherPendingProduct;
import com.aicabinet.trade.dto.JiangyiGatherDtos.JiangyiStdSku;
import com.aicabinet.trade.dto.JiangyiGatherDtos.LearnableProduct;
import com.aicabinet.trade.mapper.JiangyiClassMappingMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.JiangyiSkuJiangyiLinkMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商品库挂接（CB-023 范围 B）单测：唯一性 409 / barCode 一致性 / RETIRED 复活 /
 * pullTextName 按条码回填 / createInJiangyi 失败不落半挂。
 */
@ExtendWith(MockitoExtension.class)
class SkuJiangyiLinkServiceTest {

    private static final String SKU_ID = "SKU-WATER-001";

    @Mock private JiangyiSkuJiangyiLinkMapper linkMapper;
    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private JiangyiGatherClient jiangyiGatherClient;
    @Mock private JiangyiRestockClient jiangyiRestockClient;
    @Mock private AdminAuditService auditService;
    @Mock private JiangyiDeviceMapper deviceMapper;
    @Mock private JiangyiClassMappingMapper mappingMapper;
    @Mock private DistributedLockService distributedLockService;

    private SkuJiangyiLinkService service() {
        org.mockito.Mockito.lenient()
                .when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        return new SkuJiangyiLinkService(linkMapper, skuCatalogMapper, jiangyiGatherClient,
                jiangyiRestockClient, "https://public.example.com", auditService,
                deviceMapper, mappingMapper, distributedLockService);
    }

    private SkuCatalog sku(String barcode) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(SKU_ID);
        s.setSkuName("农夫山泉 550ml");
        s.setBarcode(barcode);
        return s;
    }

    @Test
    void bind_conflictWhenProductAlreadyLinkedToOtherSku() {
        JiangyiSkuJiangyiLink existing = new JiangyiSkuJiangyiLink();
        existing.setId(9L);
        existing.setSkuId("SKU-OTHER");
        existing.setJiangyiProductId("88");
        existing.setSyncStatus("BOUND");
        when(linkMapper.byProduct("88")).thenReturn(Optional.of(existing));
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().bind(1L, SKU_ID, 88L, "农夫山泉", "6901234567890"));
        assertEquals(409, e.getStatusCode().value());
        verify(linkMapper, never()).insert(any(JiangyiSkuJiangyiLink.class));
    }

    @Test
    void bind_barCodeMismatchIsLoggedButNotBlocked() {
        // 2026-10-21 拍板：69 码是罐身固有属性，同款不同包装版本条码不同，不做硬阻断
        when(linkMapper.byProduct("88")).thenReturn(Optional.empty());
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));

        JiangyiSkuJiangyiLink link = service().bind(1L, SKU_ID, 88L, "农夫山泉", "6900000000009");

        assertEquals("BOUND", link.getSyncStatus());
        assertEquals("6900000000009", link.getBarCode());
        verify(linkMapper).insert(link);
    }

    @Test
    void bind_barCodeAbsentOnEitherSideDoesNotBlock() {
        when(linkMapper.byProduct("88")).thenReturn(Optional.empty());
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku(null));

        JiangyiSkuJiangyiLink link = service().bind(1L, SKU_ID, 88L, "农夫山泉", null);

        assertEquals("BOUND", link.getSyncStatus());
        ArgumentCaptor<JiangyiSkuJiangyiLink> captor = ArgumentCaptor.forClass(JiangyiSkuJiangyiLink.class);
        verify(linkMapper).insert(captor.capture());
        assertEquals(SKU_ID, captor.getValue().getSkuId());
        assertEquals("88", captor.getValue().getJiangyiProductId());
    }

    @Test
    void bind_retiredLinkIsRevokedNotDuplicated() {
        JiangyiSkuJiangyiLink retired = new JiangyiSkuJiangyiLink();
        retired.setId(9L);
        retired.setSkuId("SKU-OLD");
        retired.setJiangyiProductId("88");
        retired.setSyncStatus("RETIRED");
        when(linkMapper.byProduct("88")).thenReturn(Optional.of(retired));
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));

        JiangyiSkuJiangyiLink link = service().bind(1L, SKU_ID, 88L, "农夫山泉", "6901234567890");

        assertEquals(9L, link.getId());
        assertEquals(SKU_ID, link.getSkuId());
        assertEquals("BOUND", link.getSyncStatus());
        verify(linkMapper).updateById(link);
        verify(linkMapper, never()).insert(any(JiangyiSkuJiangyiLink.class));
    }

    /**
     * 2026-11-09 真机实证：同一 SKU 同一条码并存两条 BOUND（1018 听装 + 664 瓶装），
     * 拿听装会被扣成瓶装价。换 thirdPid 时旧行必须置 RETIRED，不能再留第二条有效挂接。
     */
    @Test
    void bind_sameBarCodeNewProductRetiresOldBoundRow() {
        JiangyiSkuJiangyiLink old = new JiangyiSkuJiangyiLink();
        old.setId(1L);
        old.setSkuId(SKU_ID);
        old.setJiangyiProductId("1018");
        old.setBarCode("6901234567890");
        old.setSyncStatus("BOUND");
        when(linkMapper.byProduct("664")).thenReturn(Optional.empty());
        when(linkMapper.listBySku(SKU_ID)).thenReturn(List.of(old));
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));

        service().bind(1L, SKU_ID, 664L, "雪碧柠檬味汽水330ml", "6901234567890");

        assertEquals("RETIRED", old.getSyncStatus());
        verify(linkMapper).updateById(old);
        ArgumentCaptor<JiangyiSkuJiangyiLink> captor = ArgumentCaptor.forClass(JiangyiSkuJiangyiLink.class);
        verify(linkMapper).insert(captor.capture());
        assertEquals("664", captor.getValue().getJiangyiProductId());
        assertEquals("BOUND", captor.getValue().getSyncStatus());
    }

    /** 不同条码的并存挂接不在此列（69 码是同款不同包装，2026-10-21 拍板不阻断）。 */
    @Test
    void bind_differentBarCodeKeepsSiblingBound() {
        JiangyiSkuJiangyiLink other = new JiangyiSkuJiangyiLink();
        other.setId(2L);
        other.setSkuId(SKU_ID);
        other.setJiangyiProductId("1018");
        other.setBarCode("6900000000001");
        other.setSyncStatus("BOUND");
        when(linkMapper.byProduct("664")).thenReturn(Optional.empty());
        when(linkMapper.listBySku(SKU_ID)).thenReturn(List.of(other));
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));

        service().bind(1L, SKU_ID, 664L, "雪碧柠檬味汽水330ml", "6901234567890");

        assertEquals("BOUND", other.getSyncStatus());
        verify(linkMapper, never()).updateById(other);
    }

    @Test
    void createInJiangyi_clientFailureMeansNoLinkRow() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiRestockClient.create(any()))
                .thenThrow(new JiangyiRestockException("productCreate", 503, "商品名称已存在"));

        assertThrows(JiangyiRestockException.class,
                () -> service().createInJiangyi(1L, SKU_ID, new SkuJiangyiLinkService.ProductCreateSpec(
                        "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                        "http://img/1.png", null, "bottle", "6901234567890")));
        verify(linkMapper, never()).insert(any(JiangyiSkuJiangyiLink.class));
    }

    /** §7.19：类目下拉走第七章接口，不再打旧的 productCategory/getTopList。 */
    @Test
    void productCategories_useRestockClient() {
        when(jiangyiRestockClient.categories())
                .thenReturn(List.of(new ProductCategory(4465, "饮料", 0)));

        var list = service().productCategories();

        assertEquals(1, list.size());
        assertEquals(4465L, list.get(0).id());
        assertEquals("饮料", list.get(0).name());
    }

    @Test
    void createInJiangyi_successFallsLinkAsCreatedWithDefaultColorZero() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiRestockClient.create(any())).thenReturn(
                new ProductState("6901234567890", null, "RESTOCK", 123L, "农夫山泉 550ml", null));

        JiangyiSkuJiangyiLink link = service().createInJiangyi(1L, SKU_ID,
                new SkuJiangyiLinkService.ProductCreateSpec(
                        "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                        "http://img/1.png", null, "bottle", "6901234567890"));

        assertEquals("CREATED", link.getSyncStatus());
        assertEquals("123", link.getJiangyiProductId());
        assertEquals("RESTOCK", link.getNextAction());
        verify(linkMapper).insert(link);
    }

    /**
     * 现行 V16（2026-10-24）§7.6：mainImg 是可选字段（O），不传由将邑按条码从标准库带出；
     * 我方 SKU 主图可能是网图/占位图，不能自动回退当商品主图发送。
     */
    @Test
    void createInJiangyi_blankMainImgIsSentAsNullNotSkuImage() {
        SkuCatalog s = sku("6901234567890");
        s.setImageUrl("http://img/sku-main.png");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiRestockClient.create(any())).thenReturn(
                new ProductState("6901234567890", State.NEED_PHONE, "PHONE_CAPTURE", 123L, "农夫山泉 550ml", null));

        service().createInJiangyi(1L, SKU_ID, new SkuJiangyiLinkService.ProductCreateSpec(
                "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                " ", null, "bottle", "6901234567890"));

        ArgumentCaptor<ProductCreateCommand> body = ArgumentCaptor.forClass(ProductCreateCommand.class);
        verify(jiangyiRestockClient).create(body.capture());
        assertNull(body.getValue().mainImg(), "主图留空应不传，不能回退我方 SKU 图");
    }

    @Test
    void createInJiangyi_noMainImgStillCreatesAndRecordsNeedPhone() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiRestockClient.create(any())).thenReturn(
                new ProductState("6901234567890", State.NEED_PHONE, "PHONE_CAPTURE", 456L, "农夫山泉 550ml", null));

        JiangyiSkuJiangyiLink link = service().createInJiangyi(1L, SKU_ID,
                new SkuJiangyiLinkService.ProductCreateSpec(
                        "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                        "", null, "bottle", "6901234567890"));

        assertEquals("456", link.getJiangyiProductId());
        assertEquals("CREATED", link.getSyncStatus());
        assertEquals("NEED_PHONE", link.getJiangyiState());
        assertEquals("PHONE_CAPTURE", link.getNextAction());
        verify(linkMapper).insert(link);
    }

    @Test
    void createInJiangyi_relativeMainImgIsSentAsPublicAbsoluteUrl() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiRestockClient.create(any())).thenReturn(
                new ProductState("6928804010145", State.READY, "RESTOCK", 123L, "雪碧", null));

        service().createInJiangyi(1L, SKU_ID, new SkuJiangyiLinkService.ProductCreateSpec(
                "330ml雪碧柠檬味汽水", "330ml", 4465L, "雪碧", "1.5", "3.0",
                "/api/v2/media/sku-images/1", null, "bottle", "6928804010145"));

        ArgumentCaptor<ProductCreateCommand> body = ArgumentCaptor.forClass(ProductCreateCommand.class);
        verify(jiangyiRestockClient).create(body.capture());
        assertEquals("https://public.example.com/api/v2/media/sku-images/1", body.getValue().mainImg());
        assertEquals(300, body.getValue().salePriceCents());
        assertEquals(0, body.getValue().colorId());
    }

    /** 同一 SKU 已有生效挂接时不允许再建档，避免「先挂 1843 再建 42910」两条生效挂接并存。 */
    @Test
    void createInJiangyi_lockBusy_is409WithoutCallingJiangyi() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        SkuJiangyiLinkService svc = service();
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(false);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> svc.createInJiangyi(1L, SKU_ID, new SkuJiangyiLinkService.ProductCreateSpec(
                        "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                        "", null, "bottle", "6901234567890")));

        assertEquals(409, e.getStatusCode().value());
        verify(jiangyiRestockClient, never()).create(any());
        verify(linkMapper, never()).insert(any(JiangyiSkuJiangyiLink.class));
    }

    @Test
    void createInJiangyi_existingActiveLinkIs409WithoutCallingJiangyi() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        JiangyiSkuJiangyiLink active = new JiangyiSkuJiangyiLink();
        active.setId(5L);
        active.setSkuId(SKU_ID);
        active.setJiangyiProductId("1843");
        active.setSyncStatus("BOUND");
        when(linkMapper.listBySku(SKU_ID)).thenReturn(List.of(active));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().createInJiangyi(1L, SKU_ID, new SkuJiangyiLinkService.ProductCreateSpec(
                        "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                        "", null, "bottle", "6901234567890")));
        assertEquals(409, e.getStatusCode().value());
        assertTrue(e.getReason().contains("已有生效挂接"));
        verify(jiangyiRestockClient, never()).create(any());
        verify(linkMapper, never()).insert(any(JiangyiSkuJiangyiLink.class));
    }

    /** 同条码解挂/删除留下的 RETIRED 行占着 jiangyi_product_id 唯一键：命中应复活而不是 insert。 */
    @Test
    void createInJiangyi_retiredRowForSameProductIsRevived() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiRestockClient.create(any())).thenReturn(
                new ProductState("6901234567890", State.READY, "RESTOCK", 123L, "农夫山泉 550ml", null));
        JiangyiSkuJiangyiLink retired = new JiangyiSkuJiangyiLink();
        retired.setId(9L);
        retired.setSkuId(SKU_ID);
        retired.setJiangyiProductId("123");
        retired.setSyncStatus("RETIRED");
        when(linkMapper.byProduct("123")).thenReturn(Optional.of(retired));

        JiangyiSkuJiangyiLink link = service().createInJiangyi(1L, SKU_ID,
                new SkuJiangyiLinkService.ProductCreateSpec(
                        "农夫山泉 550ml", "550ml", 238L, "农夫山泉", "1.5", "2.0",
                        "", null, "bottle", "6901234567890"));

        assertEquals(9L, link.getId());
        assertEquals("CREATED", link.getSyncStatus());
        assertEquals("READY", link.getJiangyiState());
        verify(linkMapper).updateById(link);
        verify(linkMapper).clearRejectCause(9L);
        verify(linkMapper, never()).insert(any(JiangyiSkuJiangyiLink.class));
    }

    @Test
    void pullTextName_withoutOwnBarcodeIsRejected() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku(null));
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().pullTextName(1L, SKU_ID));
        assertEquals(409, e.getStatusCode().value());
    }

    @Test
    void pullTextName_fillsTextNameByBarCodeFromLearnableProducts() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiGatherClient.learnableProducts()).thenReturn(List.of(
                new LearnableProduct(1L, "农夫山泉 550ml", "农夫山泉 550ml", "6901234567890"),
                new LearnableProduct(2L, "可口可乐", "可口可乐 330ml", "6901111111111")));
        JiangyiSkuJiangyiLink link = new JiangyiSkuJiangyiLink();
        link.setId(9L);
        link.setSkuId(SKU_ID);
        link.setJiangyiProductId("123");
        when(linkMapper.listBySku(SKU_ID)).thenReturn(List.of(link));

        int updated = service().pullTextName(1L, SKU_ID);

        assertEquals(1, updated);
        assertEquals("农夫山泉 550ml", link.getJiangyiTextName());
        verify(linkMapper).updateById(link);
    }

    @Test
    void pullTextName_noTrainedMatchIs404() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiGatherClient.learnableProducts()).thenReturn(List.of());
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().pullTextName(1L, SKU_ID));
        assertEquals(404, e.getStatusCode().value());
    }

    @Test
    void pullTextName_multipleTextNamesUnderSameBarCodeAre409AndTouchNothing() {
        // 2026-10-22 拍板：同一条码命中多条且 textName 不同 ⇒ 不猜、不写、要求人工
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiGatherClient.learnableProducts()).thenReturn(List.of(
                new LearnableProduct(1L, "雪碧清爽柠檬味汽水普通听装330ml",
                        "kkkl_xb_qsnmw_pttz_330ml", "6901234567890"),
                new LearnableProduct(2L, "test雪碧听装330ml", "test_xb_tz330ml", "6901234567890")));
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().pullTextName(1L, SKU_ID));

        assertEquals(409, e.getStatusCode().value());
        assertTrue(e.getReason().contains("kkkl_xb_qsnmw_pttz_330ml"));
        assertTrue(e.getReason().contains("test_xb_tz330ml"));
        verify(linkMapper, never()).listBySku(any());
        verify(linkMapper, never()).updateById(any(JiangyiSkuJiangyiLink.class));
    }

    @Test
    void pullTextName_duplicateTextNamesStillFill() {
        // 同 textName 的重复学习行不算歧义（同一解码键），仍按原行为回填
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiGatherClient.learnableProducts()).thenReturn(List.of(
                new LearnableProduct(1L, "雪碧 330ml 一版", "kkkl_xb_qsnmw_pttz_330ml", "6901234567890"),
                new LearnableProduct(2L, "雪碧 330ml 二版", "kkkl_xb_qsnmw_pttz_330ml", "6901234567890")));
        JiangyiSkuJiangyiLink link = new JiangyiSkuJiangyiLink();
        link.setId(9L);
        link.setSkuId(SKU_ID);
        when(linkMapper.listBySku(SKU_ID)).thenReturn(List.of(link));

        assertEquals(1, service().pullTextName(1L, SKU_ID));
        assertEquals("kkkl_xb_qsnmw_pttz_330ml", link.getJiangyiTextName());
    }

    @Test
    void pullTextName_blankTextNameDoesNotWipeExistingValue() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku("6901234567890"));
        when(jiangyiGatherClient.learnableProducts()).thenReturn(List.of(
                new LearnableProduct(1L, "雪碧 330ml", null, "6901234567890")));
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().pullTextName(1L, SKU_ID));

        assertEquals(404, e.getStatusCode().value());
        assertTrue(e.getReason().contains("没有 textName"));
        verify(linkMapper, never()).updateById(any(JiangyiSkuJiangyiLink.class));
    }

    @Test
    void search_marksWhetherTextNameIsInBoundDeviceModel() {
        when(jiangyiGatherClient.stdSkuList("可乐", null)).thenReturn(List.of(
                new JiangyiStdSku(1033L, "可口可乐经典美味普通听装330ml", "6954767410388", "330ml",
                        "可口可乐", "bottle", null, null, "manual", "kkkl_jdmw_pttz_330ml"),
                new JiangyiStdSku(1843L, "可口可乐摩登罐肉食动物装330ml", "6928804014570", "330ml",
                        "可口可乐", "bottle", null, null, "manual", "kkkl_mdg_rsdwz_330ml"),
                new JiangyiStdSku(9999L, "无识别名商品", null, "330ml",
                        "可口可乐", "bottle", null, null, "manual", null),
                new JiangyiStdSku(8888L, "负哨兵行商品", null, "330ml",
                        "可口可乐", "bottle", null, null, "manual", "kkkl_parked_textname")));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of());

        JiangyiDevice device = new JiangyiDevice();
        device.setDeviceId("EG1");
        when(deviceMapper.listBound()).thenReturn(List.of(device));
        JiangyiClassMapping inModel = new JiangyiClassMapping();
        inModel.setClassId(26);
        inModel.setTextName("kkkl_jdmw_pttz_330ml");
        JiangyiClassMapping parked = new JiangyiClassMapping();
        parked.setClassId(-7);
        parked.setTextName("kkkl_parked_textname");
        when(mappingMapper.listByDevices(List.of("EG1"))).thenReturn(List.of(inModel, parked));

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("可乐", null, null, false);

        Map<Long, SkuJiangyiLinkService.StdSkuView> byId = result.items().stream()
                .collect(Collectors.toMap(
                        SkuJiangyiLinkService.StdSkuView::id, v -> v));
        assertTrue(byId.get(1033L).inDeviceModel(), "识别名在模型类目里 ⇒ 标在模型");
        assertFalse(byId.get(1843L).inDeviceModel(), "识别名不在模型里 ⇒ 标不在模型");
        assertFalse(byId.get(9999L).inDeviceModel(), "无识别名 ⇒ 不在模型");
        assertFalse(byId.get(8888L).inDeviceModel(), "负哨兵行（class_id<0）不算在模型");
    }

    @Test
    void search_marksLinkedProductsAndPutsUnlinkedFirst() {
        when(jiangyiGatherClient.stdSkuList("农夫山泉", null)).thenReturn(List.of(
                new JiangyiStdSku(88L, "农夫山泉 550ml", "6901234567890", "550ml",
                        "农夫山泉", "bottle", "http://img/1.png", "STD-001", "app", null),
                new JiangyiStdSku(99L, "可口可乐 330ml", "6901111111111", "330ml",
                        "可口可乐", "bottle", "http://img/2.png", "STD-002", "app", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of("88"));

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("农夫山泉", null, null, false);

        assertEquals(2, result.items().size());
        assertEquals(99L, result.items().get(0).id());
        assertFalse(result.items().get(0).linked());
        assertTrue(result.items().get(1).linked());
        assertEquals("UNKNOWN", result.items().get(0).matchLevel());
        assertEquals(0, result.hidden());
    }

    @Test
    void search_exactBarcodeFirstAndVolumeMismatchHiddenUnlessIncludeAll() {
        SkuCatalog s = sku("6928804010145");
        s.setSkuName("330ml雪碧柠檬味汽水");
        s.setSpec("330毫升");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiGatherClient.stdSkuList("雪碧", null)).thenReturn(List.of(
                new JiangyiStdSku(2014L, "雪碧", "6928804010220", "500ml",
                        "雪碧", "bottle", null, null, "manual", null),
                new JiangyiStdSku(2211L, "雪碧", "6954767437583", "330ml",
                        "雪碧", "bottle", null, null, "app", null),
                new JiangyiStdSku(100013L, "雪碧", "6928804010145", "330ml",
                        "雪碧", "bottle", null, null, "app", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of());

        SkuJiangyiLinkService.StdSkuSearchResult filtered =
                service().searchJiangyiProducts("雪碧", null, SKU_ID, false);

        assertEquals(2, filtered.items().size());
        assertEquals(100013L, filtered.items().get(0).id());
        assertEquals("EXACT_BARCODE", filtered.items().get(0).matchLevel());
        assertEquals(2211L, filtered.items().get(1).id());
        assertEquals("SAME_SPEC", filtered.items().get(1).matchLevel());
        assertEquals(3, filtered.total());
        assertEquals(1, filtered.hidden());

        SkuJiangyiLinkService.StdSkuSearchResult all =
                service().searchJiangyiProducts("雪碧", null, SKU_ID, true);

        assertEquals(3, all.items().size());
        assertEquals(0, all.hidden());
        assertEquals(2014L, all.items().get(2).id());
        assertEquals("SUSPECT", all.items().get(2).matchLevel());
        assertTrue(all.items().get(2).mismatchReasons().get(0).contains("500ml"));
    }

    @Test
    void search_variantWordOnlyOnOneSideIsSuspect() {
        SkuCatalog s = sku("6928804010145");
        s.setSkuName("330ml雪碧柠檬味汽水");
        s.setSpec("330毫升");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiGatherClient.stdSkuList("雪碧", null)).thenReturn(List.of(
                new JiangyiStdSku(2137L, "雪碧零卡", "6928804014686", "330ml",
                        "雪碧", "bottle", null, null, "app", null),
                new JiangyiStdSku(2211L, "雪碧", "6954767437583", "330ml",
                        "雪碧", "bottle", null, null, "app", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of("2211"));

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("雪碧", null, SKU_ID, true);

        assertEquals(2, result.items().size());
        // 未挂接优先：零卡虽被标 SUSPECT，仍排在已挂接的同规格之前
        assertEquals(2137L, result.items().get(0).id());
        assertEquals("SUSPECT", result.items().get(0).matchLevel());
        assertTrue(result.items().get(0).mismatchReasons().get(0).contains("零卡"));
        assertEquals("SAME_SPEC", result.items().get(1).matchLevel());
    }

    @Test
    void search_volumeUnitsAreNormalizedBeforeComparing() {
        SkuCatalog s = sku("6901234567890");
        s.setSkuName("雪碧");
        s.setSpec("1.5L");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiGatherClient.stdSkuList("雪碧", null)).thenReturn(List.of(
                new JiangyiStdSku(1L, "雪碧", null, "1500ml", "雪碧", "bottle", null, null, null, null)));

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("雪碧", null, SKU_ID, false);

        assertEquals(0, result.hidden());
        assertEquals("SAME_SPEC", result.items().get(0).matchLevel());
        assertNull(result.items().get(0).barCodeSource());
    }

    @Test
    void search_jiangyiDirtyUnitHsIsComparedAsMillilitres() {
        // 2026-10-23 实盘：我方 310ml 罐装 vs 将邑同名 500ml 瓶装，对方 specs 写的是 "500hs"
        SkuCatalog s = sku("6921294307016");
        s.setSkuName("康师傅冰红茶（柠檬口味茶饮品）");
        s.setSpec("310ml");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiGatherClient.stdSkuList("康师傅", null)).thenReturn(List.of(
                new JiangyiStdSku(128L, "康师傅冰红茶柠檬口味茶饮品", "6922456805012", "500hs",
                        "康师傅", "bottle", null, null, "app", null),
                new JiangyiStdSku(1473L, "康师傅陈皮酸梅汤", "6973870135001", "500ml",
                        "康师傅", "bottle", null, null, "app", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of());

        SkuJiangyiLinkService.StdSkuSearchResult filtered =
                service().searchJiangyiProducts("康师傅", null, SKU_ID, false);
        assertEquals(0, filtered.items().size());
        assertEquals(2, filtered.hidden());

        SkuJiangyiLinkService.StdSkuSearchResult all =
                service().searchJiangyiProducts("康师傅", null, SKU_ID, true);
        assertEquals(128L, all.items().get(0).id());
        assertEquals("SUSPECT", all.items().get(0).matchLevel());
        assertTrue(all.items().get(0).mismatchReasons().get(0).contains("500ml"));
    }

    @Test
    void search_sameNameWithUnparseableSpecIsUnverifiedNotRelated() {
        SkuCatalog s = sku("6921294307016");
        s.setSkuName("康师傅冰红茶（柠檬口味茶饮品）");
        s.setSpec("310ml");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiGatherClient.stdSkuList("康师傅", null)).thenReturn(List.of(
                new JiangyiStdSku(128L, "康师傅冰红茶柠檬口味茶饮品", "6922456805012", "1s",
                        "康师傅", "bottle", null, null, "app", null),
                new JiangyiStdSku(1413L, "康师傅大红袍红茶", "6973870132925", "dt",
                        "康师傅", "bottle", null, null, "app", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of());

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("康师傅", null, SKU_ID, false);

        // 同名不隐藏（隐藏会诱导运营重复新建），但降级为「同名待核对」并排在噪声之前
        assertEquals(2, result.items().size());
        assertEquals("UNVERIFIED", result.items().get(0).matchLevel());
        assertEquals("RELATED", result.items().get(1).matchLevel());
    }

    @Test
    void search_gramSpecIsNotGuessedIntoMillilitres() {
        SkuCatalog s = sku("6921294307016");
        s.setSkuName("康师傅冰红茶（柠檬口味茶饮品）");
        s.setSpec("310ml");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);
        when(jiangyiGatherClient.stdSkuList("康师傅", null)).thenReturn(List.of(
                new JiangyiStdSku(140L, "康师傅红烧牛肉面桶装107g", "6920208900770", "107g",
                        "康师傅", "bowl", null, null, "manual", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of());

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("康师傅", null, SKU_ID, false);

        assertEquals("RELATED", result.items().get(0).matchLevel());
        assertEquals(0, result.hidden());
    }

    @Test
    void search_withoutSkuIdDoesNotFilterOrScore() {
        when(jiangyiGatherClient.stdSkuList("雪碧", null)).thenReturn(List.of(
                new JiangyiStdSku(1L, "雪碧 500ml", "6901234567890", "500ml",
                        "雪碧", "bottle", null, null, "manual", null),
                new JiangyiStdSku(2L, "雪碧零卡 330ml", "6901111111111", "330ml",
                        "雪碧", "bottle", null, null, "app", null)));
        when(linkMapper.listBoundProductIds(anyList())).thenReturn(List.of());

        SkuJiangyiLinkService.StdSkuSearchResult result =
                service().searchJiangyiProducts("雪碧", null, null, false);

        assertEquals(2, result.items().size());
        assertEquals(0, result.hidden());
        assertEquals("UNKNOWN", result.items().get(0).matchLevel());
    }

    @Test
    void unbind_missingLinkIs404AndExistingGoesRetired() {
        when(linkMapper.selectById(404L)).thenReturn(null);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().unbind(1L, SKU_ID, 404L));
        assertEquals(404, e.getStatusCode().value());

        JiangyiSkuJiangyiLink link = new JiangyiSkuJiangyiLink();
        link.setId(9L);
        link.setSkuId(SKU_ID);
        link.setSyncStatus("BOUND");
        when(linkMapper.selectById(9L)).thenReturn(link);
        service().unbind(1L, SKU_ID, 9L);
        assertEquals("RETIRED", link.getSyncStatus());
        verify(linkMapper).updateById(link);
    }

    @Test
    void unbind_linkOwnedByAnotherSkuIs404() {
        // 路径上的 skuId 必须与挂接行一致，否则任意 skuId 都能改掉别人的挂接
        JiangyiSkuJiangyiLink link = new JiangyiSkuJiangyiLink();
        link.setId(9L);
        link.setSkuId("SKU-OTHER");
        link.setSyncStatus("BOUND");
        when(linkMapper.selectById(9L)).thenReturn(link);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().unbind(1L, SKU_ID, 9L));
        assertEquals(404, e.getStatusCode().value());
        verify(linkMapper, never()).updateById(any(JiangyiSkuJiangyiLink.class));
    }

    // ---------- deleteFromJiangyi（§4.1.6 删我方新建的商品，用于填错返工） ----------

    private JiangyiSkuJiangyiLink vendorLink(long id, String syncStatus, String productId) {
        JiangyiSkuJiangyiLink l = new JiangyiSkuJiangyiLink();
        l.setId(id);
        l.setSkuId(SKU_ID);
        l.setSyncStatus(syncStatus);
        l.setJiangyiProductId(productId);
        return l;
    }

    @Test
    void deleteFromJiangyi_createdDeletesAtVendorThenRetiresLink() {
        JiangyiSkuJiangyiLink link = vendorLink(9L, "CREATED", "41159");
        when(linkMapper.selectById(9L)).thenReturn(link);

        service().deleteFromJiangyi(1L, SKU_ID, 9L);

        verify(jiangyiGatherClient).productDelete(41159L);
        assertEquals("RETIRED", link.getSyncStatus());
        verify(linkMapper).updateById(link);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("JIANGYI_SKU_LINK_DELETE"),
                org.mockito.ArgumentMatchers.eq("JIANGYI_SKU_LINK"),
                org.mockito.ArgumentMatchers.eq("9"),
                org.mockito.ArgumentMatchers.contains("jiangyiProductId=41159"));
    }

    @Test
    void deleteFromJiangyi_boundIs409AndVendorNeverCalled() {
        // BOUND 指向将邑标准库共享条目，删它会波及别的商户
        when(linkMapper.selectById(9L)).thenReturn(vendorLink(9L, "BOUND", "1018"));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().deleteFromJiangyi(1L, SKU_ID, 9L));

        assertEquals(409, e.getStatusCode().value());
        verify(jiangyiGatherClient, never()).productDelete(anyLong());
        verify(linkMapper, never()).updateById(any(JiangyiSkuJiangyiLink.class));
    }

    @Test
    void deleteFromJiangyi_vendorFailureKeepsLinkActive() {
        JiangyiSkuJiangyiLink link = vendorLink(9L, "CREATED", "41159");
        when(linkMapper.selectById(9L)).thenReturn(link);
        doThrow(new IllegalStateException("将邑采集 productDelete 失败 status=500"))
                .when(jiangyiGatherClient).productDelete(41159L);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().deleteFromJiangyi(1L, SKU_ID, 9L));

        assertEquals(502, e.getStatusCode().value());
        assertEquals("CREATED", link.getSyncStatus());
        verify(linkMapper, never()).updateById(any(JiangyiSkuJiangyiLink.class));
    }

    // ---------- listPendingGather（§4.3.2 待采集：商品库搜不到的那一半） ----------

    @Test
    void pendingGather_readsOurLinkSnapshotNotVendor() {
        JiangyiSkuJiangyiLink need = vendorLink(2L, "CREATED", "41159");
        need.setJiangyiState("NEED_PHONE");
        need.setJiangyiName("康师傅冰红茶柠檬口味茶饮品");
        JiangyiSkuJiangyiLink ready = vendorLink(3L, "BOUND", "1018");
        ready.setJiangyiState("READY");
        when(linkMapper.listBoundAll()).thenReturn(List.of(need, ready));

        List<SkuJiangyiLinkService.PendingGatherView> views = service().listPendingGather("冰红茶");

        assertEquals(1, views.size());
        assertEquals(41159L, views.get(0).productId());
        assertEquals(SKU_ID, views.get(0).linkedSkuId());
        assertEquals("CREATED", views.get(0).linkedSyncStatus());
    }

    @Test
    void pendingGather_blankNameReturnsAllNeedingCapture() {
        JiangyiSkuJiangyiLink rej = vendorLink(4L, "CREATED", "50001");
        rej.setJiangyiState("REJECTED");
        when(linkMapper.listBoundAll()).thenReturn(List.of(rej));

        assertEquals(1, service().listPendingGather(null).size());
    }

    @Test
    void bind_unknownSkuIs404() {
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(null);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().bind(1L, SKU_ID, 88L, "x", null));
        assertEquals(404, e.getStatusCode().value());
    }

    // ---------- resolveSkuIdByProductId（识别上报 thirdPid → SKU，CB-061 解析优先级） ----------

    private JiangyiSkuJiangyiLink link(String syncStatus, String skuId) {
        JiangyiSkuJiangyiLink l = new JiangyiSkuJiangyiLink();
        l.setSyncStatus(syncStatus);
        l.setSkuId(skuId);
        return l;
    }

    @Test
    void resolveSku_byProductHit() {
        when(linkMapper.byProduct("100013")).thenReturn(Optional.of(link("BOUND", SKU_ID)));
        assertEquals(Optional.of(SKU_ID), service().resolveSkuIdByProductId(" 100013 "));
    }

    @Test
    void resolveSku_retiredLinkIsMiss() {
        when(linkMapper.byProduct("100013")).thenReturn(Optional.of(link("RETIRED", SKU_ID)));
        assertTrue(service().resolveSkuIdByProductId("100013").isEmpty());
    }

    @Test
    void resolveSku_blankProductIdNeverTouchesMapper() {
        assertTrue(service().resolveSkuIdByProductId(null).isEmpty());
        assertTrue(service().resolveSkuIdByProductId("  ").isEmpty());
        verify(linkMapper, never()).byProduct(anyString());
    }

    @Test
    void resolveSku_linkWithoutSkuIdIsMiss() {
        when(linkMapper.byProduct("100013")).thenReturn(Optional.of(link("CREATED", "  ")));
        assertTrue(service().resolveSkuIdByProductId("100013").isEmpty());
    }

    // ---------- updateMainImage（V1.13 §4.1.7 改将邑主图，只放 CREATED） ----------

    /**
     * 2026-11-10：改主图用于我方商品图更新后同步到将邑（不必删了重建）。
     * 站内相对路径必须按 JIANGYI_PUBLIC_BASE_URL 补成公网地址（厂商直接抓图）。
     */
    @Test
    void updateMainImage_createdSyncsAbsoluteImageAndAudits() {
        JiangyiSkuJiangyiLink link = vendorLink(9L, "CREATED", "41175");
        when(linkMapper.selectById(9L)).thenReturn(link);
        SkuCatalog s = sku(null);
        s.setImageUrl("/api/v2/media/sku-images/11");
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(s);

        service().updateMainImage(1L, SKU_ID, 9L);

        verify(jiangyiGatherClient).updateMainImage(41175L,
                "https://public.example.com/api/v2/media/sku-images/11");
        verify(linkMapper).updateById(link);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("JIANGYI_SKU_LINK_MAIN_IMAGE"),
                org.mockito.ArgumentMatchers.eq("JIANGYI_SKU_LINK"),
                org.mockito.ArgumentMatchers.eq("9"),
                org.mockito.ArgumentMatchers.contains("jiangyiProductId=41175"));
    }

    @Test
    void updateMainImage_boundIs409AndVendorNeverCalled() {
        // BOUND 指向将邑标准库共享条目，改图会波及别的商户
        when(linkMapper.selectById(9L)).thenReturn(vendorLink(9L, "BOUND", "1018"));
        when(skuCatalogMapper.selectById(SKU_ID)).thenReturn(sku(null));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service().updateMainImage(1L, SKU_ID, 9L));

        assertEquals(409, e.getStatusCode().value());
        verify(jiangyiGatherClient, never()).updateMainImage(anyLong(), anyString());
        verify(linkMapper, never()).updateById(any(JiangyiSkuJiangyiLink.class));
    }
}
