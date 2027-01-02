package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceProductDto;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消费者商品目录的可见性口径。
 *
 * <p>背景（线上实测）：运营在设备详情里把货道 A1 的「启用」关掉并保存，库里的
 * {@code device_slot.enabled} 确实变成 false，但消费者小程序照样显示该货道的商品 ——
 * 因为 {@code listProducts()} 走的是「按 sku 汇总批次」的老查询，那条 SQL 里
 * 根本没有货道这个概念，启用开关自然不生效。
 *
 * <p>这里的核心判据是**口径分离**：消费者链路只能调用
 * {@code sumSellableBySkuOnEnabledSlots}，绝不能调用运营口径的 {@code sumSellableBySku}
 * （后者要算物理库存全量，拿它当消费者可见量就等于开关失效）。
 */
@ExtendWith(MockitoExtension.class)
class DeviceCatalogServiceTest {

    private static final String DEVICE_ID = "330449777078";

    @Mock
    private DeviceSkuInventoryMapper inventoryRepository;
    @Mock
    private DeviceSkuLotMapper lotRepository;
    @Mock
    private SkuCatalogMapper skuCatalogRepository;
    @Mock
    private MerchantSkuPricingService skuPricingService;
    @Mock
    private SysDictService sysDictService;
    @Mock
    private PromotionPricingService promotionPricingService;
    @Mock
    private MemberService memberService;

    private DeviceCatalogService service;

    @BeforeEach
    void setUp() {
        service = new DeviceCatalogService(
                inventoryRepository, lotRepository, skuCatalogRepository, skuPricingService, sysDictService,
                promotionPricingService, memberService);
        // 默认无会员折扣（原价透传）；需要会员价的用例自行覆写
        lenient().when(memberService.applyMemberPriceDiscount(any(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
    }

    @Test
    @DisplayName("禁用货道上的 SKU 对消费者不可见（回归：禁用后小程序仍显示）")
    void listProducts_excludesSkuWhoseSlotIsDisabled() {
        // 库里有批次账本 ⇒ 走批次路径
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        // 消费者口径：可口可乐所在货道已禁用 ⇒ 汇总里根本没有它
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-SODA-001", 8)));
        // SKU 目录照旧能查到两个 SKU —— 让「禁用那个」只可能因为口径被排除，
        // 而不是因为查不到 SKU 元数据（否则判据没有判别力）。
        when(skuCatalogRepository.findAllById(any()))
                .thenReturn(List.of(sku("SKU-DEMO-001", "可口可乐 330ml"), sku("SKU-SODA-001", "雪碧 500ml")));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        // C4：目录与结算同取 PriceQuote（含临期标记），本夹具非临期
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));

        List<DeviceProductDto> out = service.listProducts(DEVICE_ID);

        assertEquals(List.of("SKU-SODA-001"), out.stream().map(DeviceProductDto::skuId).toList(),
                "禁用货道上的 SKU-DEMO-001 不该出现在消费者商品列表里");
        // 口径分离：消费者链路绝不允许用运营口径（否则开关失效）
        verify(lotRepository, never()).sumSellableBySku(anyString());
    }

    @Test
    @DisplayName("货道全被禁用时，该柜机商品列表为空（而不是回退成物理库存）")
    void listProducts_allSlotsDisabled_returnsEmpty() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID)).thenReturn(List.of());

        assertTrue(service.listProducts(DEVICE_ID).isEmpty());
        verify(lotRepository, never()).sumSellableBySku(anyString());
    }

    @Test
    @DisplayName("无批次账本时回退到 device_sku_inventory（旧数据兼容路径不受影响）")
    void listProducts_fallsBackToInventoryWhenNoLots() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of());
        when(inventoryRepository.findByIdDeviceId(DEVICE_ID))
                .thenReturn(List.of(inventory("SKU-WATER-001", 12)));
        when(skuCatalogRepository.findAllById(any()))
                .thenReturn(List.of(sku("SKU-WATER-001", "矿泉水 550ml")));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(200, false, 0));

        List<DeviceProductDto> out = service.listProducts(DEVICE_ID);

        assertEquals(List.of("SKU-WATER-001"), out.stream().map(DeviceProductDto::skuId).toList());
        verify(lotRepository, never()).sumSellableBySku(anyString());
    }

    @Test
    @DisplayName("SKU 目录里状态非 ACTIVE 的不下发给消费者")
    void listProducts_skipsInactiveSku() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-OFF-001", 5)));
        SkuCatalog off = sku("SKU-OFF-001", "已下架商品");
        off.setStatus("INACTIVE");
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(off));

        assertTrue(service.listProducts(DEVICE_ID).isEmpty());
    }

    @Test
    @DisplayName("deviceId 为空 ⇒ 400，不静默返回空列表")
    void listProducts_blankDeviceId_rejected() {
        assertThrows(ResponseStatusException.class, () -> service.listProducts("  "));
    }

    @Test
    @DisplayName("价目带规格与计价单位（CB-063：消费者侧要渲染成「¥3.50/罐」）")
    void listProducts_carriesSpecAndUnit() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-SODA-001", 8)));
        SkuCatalog sprite = sku("SKU-SODA-001", "雪碧柠檬味汽水330ml");
        sprite.setSpec("330ml");
        sprite.setUnit("罐");
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(sprite));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        // C4：目录与结算同取 PriceQuote（含临期标记），本夹具非临期
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));

        DeviceProductDto p = service.listProducts(DEVICE_ID).get(0);

        assertEquals("330ml", p.spec());
        assertEquals("罐", p.unit());
    }

    @Test
    @DisplayName("分类字典值翻译成中文标签下发给消费者（回归：小程序把字典码「1」直出成分类 chip）")
    void listProducts_translatesCategoryDictValueToLabel() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-DICT-001", 3), row("SKU-FREETEXT-001", 4),
                        row("SKU-NOCAT-001", 5)));
        SkuCatalog dictCoded = sku("SKU-DICT-001", "雪碧柠檬味汽水330ml");
        dictCoded.setCategory("1");
        SkuCatalog freeText = sku("SKU-FREETEXT-001", "历史自由文本分类");
        freeText.setCategory("零食");
        SkuCatalog noCategory = sku("SKU-NOCAT-001", "无分类商品");
        noCategory.setCategory(" ");
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(dictCoded, freeText, noCategory));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        // C4：目录与结算同取 PriceQuote（含临期标记），本夹具非临期
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));
        when(sysDictService.labelMapOf("category_code")).thenReturn(java.util.Map.of("1", "饮料"));

        List<DeviceProductDto> out = service.listProducts(DEVICE_ID);

        assertEquals("饮料", bySku(out, "SKU-DICT-001").category(),
                "字典值 1 必须翻译成「饮料」——不能把字典码直出给消费者");
        assertEquals("零食", bySku(out, "SKU-FREETEXT-001").category(),
                "字典未收录的自由文本分类应原样返回，不能被吞掉");
        assertEquals(" ", bySku(out, "SKU-NOCAT-001").category(),
                "空分类原样返回，不做翻译也不报错");
    }

    @Test
    @DisplayName("商品卡的划线价＝本用户无活动时的应付单价（MA-023：原价 3.50 减 1.00 活动算不出实付 2.43）")
    void listProducts_priceCentsIsWhatThisUserPaysWithoutActivity() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-MEMBER-001", 6)));
        when(skuCatalogRepository.findAllById(any()))
                .thenReturn(List.of(sku("SKU-MEMBER-001", "雪碧柠檬味汽水330ml")));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        // C4：目录与结算同取 PriceQuote（含临期标记），本夹具非临期
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));
        // 会员 98 折：350 → 343（与结算侧 SettlementOrderSupport 走同一个函数，这里钉的是「同判据」）
        when(memberService.applyMemberPriceDiscount(10001L, 350)).thenReturn(343);
        // 活动立减 1.00 的计价基准是**目录价** 350 ⇒ 活动价 250，再与会员价 343 取优 ⇒ 250
        when(promotionPricingService.resolveBest(10001L, DEVICE_ID, null, "SKU-MEMBER-001", 350, 343))
                .thenReturn(java.util.Optional.of(new PromotionPricingService.Applied(4L, 250, 93)));

        DeviceProductDto p = service.listProducts(DEVICE_ID, 10001L).get(0);

        assertEquals(343, p.priceCents(),
                "划线价必须是「本用户无活动时的应付单价」——下发目录价 350 会让 350−1.00≠2.50，等于虚标原价");
        assertEquals(250, p.activityPriceCents().intValue(),
                "活动价按目录价算（不再在会员价上叠一层），与结算实付同值");
        assertEquals(4L, p.activityId());
        assertEquals(93, p.priceCents() - p.activityPriceCents(),
                "商品卡上「原价 − 活动价」必须等于活动减额，消费者才能自己算平");
    }

    @Test
    @DisplayName("活动价不优于会员价 ⇒ 不命中：activityPriceCents 为 null，卡片只显示会员价（不叠加、取优）")
    void listProducts_activityNotBetterThanMember_isIgnored() {
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-MEMBER-002", 3)));
        when(skuCatalogRepository.findAllById(any()))
                .thenReturn(List.of(sku("SKU-MEMBER-002", "可乐330ml")));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        // C4：目录与结算同取 PriceQuote（含临期标记），本夹具非临期
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 350)).thenReturn(343);
        // 真实判据（活动价 349 仍高于会员价 343）由 PromotionPricingService.resolveBest 拦掉，此处模拟「未命中」
        when(promotionPricingService.resolveBest(10001L, DEVICE_ID, null, "SKU-MEMBER-002", 350, 343))
                .thenReturn(java.util.Optional.empty());

        DeviceProductDto p = service.listProducts(DEVICE_ID, 10001L).get(0);

        assertEquals(343, p.priceCents());
        assertNull(p.activityPriceCents(), "活动价劣于会员价时不得以活动价展示，否则实付会「比标价更贵」");
        assertNull(p.activityId());
    }

    @Test
    @DisplayName("V677：商户端已下架的柜×商品不进消费者目录（批次口径与台账口径都排除）")
    void listProducts_excludesMerchantOffShelfRows_inBothPaths() {
        // ① 批次口径：device_sku_lot 仍有可售量，但台账行 off_shelf_at 非空 ⇒ 不展示
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of(new DeviceSkuLot()));
        when(lotRepository.sumSellableBySkuOnEnabledSlots(DEVICE_ID))
                .thenReturn(List.<Object[]>of(row("SKU-ONSHELF", 5), row("SKU-OFFSHELF", 6)));
        when(inventoryRepository.findOffShelfSkuIds(DEVICE_ID)).thenReturn(List.of("SKU-OFFSHELF"));
        when(skuCatalogRepository.findAllById(any()))
                .thenReturn(List.of(sku("SKU-ONSHELF", "在售可乐"), sku("SKU-OFFSHELF", "已下架雪碧")));
        when(skuPricingService.loadPromoPolicy()).thenReturn(null);
        when(skuPricingService.resolveUnitPriceQuote(anyString(), any(SkuCatalog.class),
                nullable(PricingPromoPolicy.class)))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));

        List<DeviceProductDto> out = service.listProducts(DEVICE_ID);

        assertEquals(List.of("SKU-ONSHELF"), out.stream().map(DeviceProductDto::skuId).toList(),
                "商户已下架的 SKU 不得出现在消费者目录");

        // ② 台账口径（无批次）：off_shelf_at 非空的行同样不可见
        DeviceSkuInventory offRow = inventory("SKU-OFF-ROW", 9);
        offRow.setOffShelfAt(java.time.Instant.parse("2026-12-31T00:00:00Z"));
        offRow.setOffShelfScope("CABINET");
        when(lotRepository.findByDeviceId(DEVICE_ID)).thenReturn(List.of());
        when(inventoryRepository.findByIdDeviceId(DEVICE_ID))
                .thenReturn(List.of(inventory("SKU-ON-ROW", 4), offRow));
        when(inventoryRepository.findOffShelfSkuIds(DEVICE_ID)).thenReturn(List.of("SKU-OFF-ROW"));
        when(skuCatalogRepository.findAllById(any()))
                .thenReturn(List.of(sku("SKU-ON-ROW", "在售水"), sku("SKU-OFF-ROW", "下架水")));

        List<DeviceProductDto> out2 = service.listProducts(DEVICE_ID);

        assertEquals(List.of("SKU-ON-ROW"), out2.stream().map(DeviceProductDto::skuId).toList());
    }

    private static DeviceProductDto bySku(List<DeviceProductDto> list, String skuId) {
        return list.stream().filter(p -> p.skuId().equals(skuId)).findFirst().orElseThrow();
    }

    private static Object[] row(String skuId, int qty) {
        return new Object[] { skuId, qty };
    }

    private static SkuCatalog sku(String skuId, String name) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(skuId);
        s.setSkuName(name);
        s.setStatus("ACTIVE");
        s.setCategory("饮料");
        return s;
    }

    private static DeviceSkuInventory inventory(String skuId, int qty) {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setId(new DeviceSkuInventoryId(DEVICE_ID, skuId));
        inv.setDeviceId(DEVICE_ID);
        inv.setSkuId(skuId);
        inv.setQuantity(qty);
        return inv;
    }
}
