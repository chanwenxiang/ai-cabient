package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiGatherClient;
import com.aicabinet.trade.client.JiangyiRestockClient;
import com.aicabinet.trade.domain.JiangyiClassMapping;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.domain.JiangyiSkuJiangyiLink;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.dto.JiangyiGatherDtos.GatherPendingProduct;
import com.aicabinet.trade.dto.JiangyiGatherDtos.JiangyiCategory;
import com.aicabinet.trade.dto.JiangyiGatherDtos.JiangyiStdSku;
import com.aicabinet.trade.dto.JiangyiGatherDtos.LearnableProduct;
import com.aicabinet.trade.dto.JiangyiRestockDtos.ProductCreateCommand;
import com.aicabinet.trade.dto.JiangyiRestockDtos.ProductState;
import com.aicabinet.trade.dto.JiangyiRestockDtos.State;
import com.aicabinet.trade.util.YuanFen;
import com.aicabinet.trade.mapper.JiangyiClassMappingMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.JiangyiSkuJiangyiLinkMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 将邑商品库挂接（CB-023 二期，范围 B）：我方 SKU ↔ 将邑商品（stdSku）的商品维度关联。
 *
 * <p>设计铁律（CB-023 台账结论 2）：不动 sku_catalog 主数据表；将邑 barCode 可空且
 * barCodeSource=manual 不可靠——仅作 bind 时一致性校验，不作唯一键；jiangyi_product_id
 * 唯一（一个将邑商品至多挂一个我方 SKU，防识别歧义）。</p>
 */
@Service
public class SkuJiangyiLinkService {

    private static final Logger log = LoggerFactory.getLogger(SkuJiangyiLinkService.class);

    /**
     * 规格归一化：330ml / 330毫升 / 1.5L / 1500ml 统一成毫升数。
     *
     * <p>{@code hs} 是按 ml 处理的：将邑库里的 specs 是自由文本，实测同一行的名称与 specs
     * 单位互证——「小吊梨汤310ml罐」specs={@code 310hs}、「三得利利趣拿铁310ml」specs={@code 310hs}、
     * 「康师傅冰红茶柠檬口味茶饮品」specs={@code 500hs}。不认 hs 的话这类条目解析不出规格，
     * 500ml 瓶装会以「相关」露出来供挂接到 310ml 罐装 SKU 上（2026-10-23 实盘缺陷）。</p>
     * <p>数字与单位之间容忍 ≤2 个字母：将邑还有 {@code 500gml} / {@code 330hsg} / {@code 500mlg}。
     * 纯克重（{@code 107g}）与 {@code 1s}/{@code 90k}/{@code dt} 仍解析不出——不猜。</p>
     */
    private static final Pattern VOLUME_PATTERN =
            Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[a-z]{0,2}?(ml|毫升|l|升|hs)", Pattern.CASE_INSENSITIVE);
    /**
     * 同名判定：将邑侧会把全角括号等标点吞掉（我方「康师傅冰红茶（柠檬口味茶饮品）」→ 对方「康师傅冰红茶柠檬口味茶饮品」）。
     * 用 {@code \p{L}\p{N}} 而不是 {@code \p{Alnum}}——后者在 Java 里默认只覆盖 ASCII，会把汉字整条剥空。
     */
    private static final Pattern NAME_NOISE = Pattern.compile("[^\\p{L}\\p{N}]+");
    /** 同一商品线内会改变实物身份的版本词：仅出现在一方即判明显不符。 */
    private static final List<String> VARIANT_MARKERS =
            List.of("零卡", "无糖", "纤维", "纪念", "摩登");
    private static final List<String> JUNK_MARKERS = List.of("test", "测试");
    /** 未挂接优先 → 匹配度 → 扫码条码优先于手填 → 编号。 */
    private static final Comparator<Ranked> RESULT_ORDER = Comparator
            .comparing(Ranked::linked)
            .thenComparingInt(r -> r.match().rank())
            .thenComparingInt(r -> "manual".equals(r.sku().barCodeSource()) ? 1 : 0)
            .thenComparingLong(r -> r.sku().id());

    private final JiangyiSkuJiangyiLinkMapper linkMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final JiangyiGatherClient jiangyiGatherClient;
    private final JiangyiRestockClient jiangyiRestockClient;
    private final JiangyiDeviceMapper deviceMapper;
    private final JiangyiClassMappingMapper mappingMapper;
    private final String publicBaseUrl;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;

    public SkuJiangyiLinkService(JiangyiSkuJiangyiLinkMapper linkMapper,
                                 SkuCatalogMapper skuCatalogMapper,
                                 JiangyiGatherClient jiangyiGatherClient,
                                 JiangyiRestockClient jiangyiRestockClient,
                                 @Value("${JIANGYI_PUBLIC_BASE_URL:}") String publicBaseUrl,
                                 AdminAuditService auditService,
                                 JiangyiDeviceMapper deviceMapper,
                                 JiangyiClassMappingMapper mappingMapper,
                                 DistributedLockService distributedLockService) {
        this.linkMapper = linkMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.jiangyiGatherClient = jiangyiGatherClient;
        this.jiangyiRestockClient = jiangyiRestockClient;
        this.deviceMapper = deviceMapper;
        this.mappingMapper = mappingMapper;
        this.publicBaseUrl = publicBaseUrl;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
    }

    public List<JiangyiSkuJiangyiLink> listLinks(String skuId) {
        requireSku(skuId);
        return linkMapper.listBySku(skuId);
    }

    /** 全量生效挂接（非 RETIRED），供商品管理列表 join 出「将邑挂接」状态列。 */
    public List<JiangyiSkuJiangyiLink> listActiveLinks() {
        return linkMapper.listBoundAll();
    }

    /**
     * 上报报文里的 {@code thirdPid}（将邑标准商品 id）→ 我方 skuId（2026-10-21）。
     *
     * <p>识别归一的首选通路：{@code uk_sku_jiangyi_product} 保证一个将邑商品至多挂一个 SKU，
     * 所以挂接一次即全 fleet 生效，不必逐设备配 classId 映射。RETIRED（解挂留痕）不认。</p>
     *
     * <p>刻意<b>不</b>在这里再校验 SKU 上下架：设备级门槛已由
     * {@code jiangyi_class_mapping} 的 ACTIVE 行承担（classId 兜底路径），落架 SKU 该由结算侧
     * 现有的取价/售卖校验拒绝并转人工，两条路径不该各长一套判据。</p>
     */
    public Optional<String> resolveSkuIdByProductId(String jiangyiProductId) {
        if (jiangyiProductId == null || jiangyiProductId.isBlank()) {
            return Optional.empty();
        }
        return linkMapper.byProduct(jiangyiProductId.trim())
                .filter(link -> !"RETIRED".equals(link.getSyncStatus()))
                .map(JiangyiSkuJiangyiLink::getSkuId)
                .filter(skuId -> skuId != null && !skuId.isBlank());
    }

    /**
     * 搜索将邑商品库（透传 §4.1.2）+ 匹配分级。传 skuId 时以我方 SKU 为基准：
     * 条码一致 &gt; 同规格 &gt; 同名待核对 &gt; 相关；规格/版本词/test 明显不符默认隐藏（includeAll=true 返回并标 SUSPECT）。
     * 排序：未挂接优先 → 匹配度 → 扫码条码优先于手填 → 编号。
     */
    public StdSkuSearchResult searchJiangyiProducts(String name, String barCode,
                                                    String skuId, boolean includeAll) {
        List<JiangyiStdSku> skus = jiangyiGatherClient.stdSkuList(name, barCode);
        SkuCatalog sku = skuId == null || skuId.isBlank() ? null : requireSku(skuId);
        List<String> bound = linkMapper.listBoundProductIds(
                skus.stream().map(s -> String.valueOf(s.id())).toList());
        Set<String> boundSet = new HashSet<>(bound);
        Set<String> modelTextNames = skus.isEmpty() ? Set.of() : boundDeviceModelTextNames();
        List<Ranked> ranked = skus.stream()
                .map(s -> new Ranked(s, evaluate(s, sku), boundSet.contains(String.valueOf(s.id()))))
                .sorted(RESULT_ORDER)
                .toList();
        List<StdSkuView> items = ranked.stream()
                .filter(r -> includeAll || r.match().mismatchReasons().isEmpty())
                .map(r -> r.toView(modelTextNames))
                .toList();
        return new StdSkuSearchResult(items, ranked.size(), ranked.size() - items.size());
    }

    /**
     * 当前已绑定柜机模型里训练过的识别名集合，供搜索结果标「是否在模型里」。
     *
     * <p>🔴 判据与 {@link JiangyiMappingAutoBindService} 挂接时完全一致：只认
     * {@code class_id >= 0} 的行（负哨兵是复核重算腾位用的失效行），按 textName 等值比对。
     * 不另写一套宽松匹配，否则会出现「列表显示在模型里、点挂接却挂不上」。</p>
     */
    private Set<String> boundDeviceModelTextNames() {
        List<String> deviceIds = deviceMapper.listBound().stream()
                .map(JiangyiDevice::getDeviceId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (deviceIds.isEmpty()) {
            return new HashSet<>();
        }
        Set<String> names = new HashSet<>();
        for (JiangyiClassMapping row : mappingMapper.listByDevices(deviceIds)) {
            if (row.getClassId() == null || row.getClassId() < 0) {
                continue;
            }
            String textName = trimToNull(row.getTextName());
            if (textName != null) {
                names.add(textName);
            }
        }
        return names;
    }

    /**
     * 将邑待采集列表（§4.3.2）：已进将邑、还没采集学习过的商品。
     *
     * <p>存在的意义是补一个盲区：这类条目<b>不在 §4.1.2 商品库搜索结果里</b>（实测 41159
     * 康师傅冰红茶在 waitGatherProduct 里、stdSku/getList 查不到），运营「搜不到」时
     * 会误判成「将邑库里没有」。name 留空即全量（该接口 barCode 空转，见客户端注释）。</p>
     */
    public List<PendingGatherView> listPendingGather(String name) {
        // 旧 selfhelpGatherProduct/waitGatherProduct 已停用；待采集改读我方挂接快照
        // （NEED_PHONE/REJECTED/REVIEWING），name 仅作名称过滤。
        String needle = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        return linkMapper.listBoundAll().stream()
                .filter(l -> l.getJiangyiState() != null
                        && Set.of("NEED_PHONE", "REJECTED", "REVIEWING").contains(l.getJiangyiState()))
                .filter(l -> needle.isEmpty()
                        || (l.getJiangyiName() != null && l.getJiangyiName().toLowerCase(Locale.ROOT).contains(needle)))
                .map(l -> new PendingGatherView(parseProductId(l.getJiangyiProductId()), l.getJiangyiName(),
                        null, null, null, null, null, null, l.getSkuId(), l.getSyncStatus()))
                .toList();
    }

    private static long parseProductId(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * 以我方 SKU 评估将邑商品。条码不一致本身不判不符（69 码按包装版本不同，2026-10-21 拍板），
     * 只在条目上如实展示；只有规格/版本词/test 这类实物身份差异才隐藏。
     */
    private Match evaluate(JiangyiStdSku vendor, SkuCatalog ours) {
        if (ours == null) {
            return new Match("UNKNOWN", 3, List.of());
        }
        String ourBarcode = trimToNull(ours.getBarcode());
        if (ourBarcode != null && ourBarcode.equals(trimToNull(vendor.barCode()))) {
            return new Match("EXACT_BARCODE", 0, List.of());
        }
        List<String> reasons = new ArrayList<>();
        Integer ourMl = volumeMl(ours.getSpec(), ours.getSkuName());
        Integer vendorMl = volumeMl(vendor.specs(), vendor.name());
        if (ourMl != null && vendorMl != null && !ourMl.equals(vendorMl)) {
            reasons.add("规格 " + mlText(vendorMl) + " ≠ 我方 " + mlText(ourMl));
        }
        List<String> variantDiff = variantDiff(
                nullToEmpty(ours.getSkuName()) + " " + nullToEmpty(ours.getSpec()),
                nullToEmpty(vendor.name()) + " " + nullToEmpty(vendor.specs()));
        if (!variantDiff.isEmpty()) {
            reasons.add("版本词不一致：" + String.join("、", variantDiff));
        }
        if (containsAny(nullToEmpty(vendor.name()) + " " + nullToEmpty(vendor.specs()), JUNK_MARKERS)) {
            reasons.add("将邑名称含 test/测试");
        }
        if (!reasons.isEmpty()) {
            return new Match("SUSPECT", 3, List.copyOf(reasons));
        }
        if (ourMl != null && vendorMl != null) {
            return new Match("SAME_SPEC", 1, List.of());
        }
        // 同名但规格至少有一侧解析不出＝比不动：既不能当同规格，也不能混进「相关」让人以为已核对过
        if (sameName(ours, vendor)) {
            return new Match("UNVERIFIED", 1, List.of());
        }
        return new Match("RELATED", 2, List.of());
    }

    private static boolean sameName(SkuCatalog ours, JiangyiStdSku vendor) {
        String oursKey = NAME_NOISE.matcher(nullToEmpty(ours.getSkuName())).replaceAll("");
        String vendorKey = NAME_NOISE.matcher(nullToEmpty(vendor.name())).replaceAll("");
        return !oursKey.isEmpty() && oursKey.equalsIgnoreCase(vendorKey);
    }

    private static Integer volumeMl(String... texts) {
        for (String text : texts) {
            if (text == null) {
                continue;
            }
            Matcher m = VOLUME_PATTERN.matcher(text);
            if (!m.find()) {
                continue;
            }
            double value = Double.parseDouble(m.group(1));
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            boolean liters = "l".equals(unit) || "升".equals(unit);
            return (int) Math.round(liters ? value * 1000 : value);
        }
        return null;
    }

    private static String mlText(int ml) {
        return ml % 1000 == 0 ? (ml / 1000) + "L" : ml + "ml";
    }

    private static List<String> variantDiff(String ours, String vendor) {
        return VARIANT_MARKERS.stream()
                .filter(m -> ours.contains(m) != vendor.contains(m))
                .toList();
    }

    private static boolean containsAny(String text, List<String> markers) {
        String lower = text.toLowerCase(Locale.ROOT);
        return markers.stream().anyMatch(lower::contains);
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 类目下拉：走 §7.19（第七章接口），旧的 /merchant/productCategory/getTopList 已停用。 */
    public List<JiangyiCategory> productCategories() {
        return jiangyiRestockClient.categories().stream()
                .map(c -> new JiangyiCategory(c.categoryId(), c.name()))
                .toList();
    }

    /**
     * 挂接既有将邑商品。jiangyi_product_id 唯一（非 RETIRED 行冲突 409）。
     * 双方 barCode 不一致只留痕不阻断——69 码是罐身固有属性，同款不同包装版本条码本就不同
     * （2026-10-21 拍板）；识别扣款走 classId 映射、不读本关联，挂错仍可在识别映射页纠正。
     */
    public JiangyiSkuJiangyiLink bind(Long operatorId, String skuId, long jiangyiProductId,
                                      String jiangyiName, String barCode) {
        if (jiangyiProductId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "将邑商品 ID 必须为正整数");
        }
        String name = trimToNull(jiangyiName);
        String code = trimToNull(barCode);
        SkuCatalog sku = requireSku(skuId);
        if (code != null && sku.getBarcode() != null && !sku.getBarcode().isBlank()
                && !sku.getBarcode().trim().equals(code)) {
            log.info("jiangyi sku link barCode differs — bind proceeds by operator choice skuId={} skuBarCode={} jiangyiBarCode={}",
                    skuId, sku.getBarcode(), code);
        }
        // 与 createInJiangyi 同锁序（SKU 锁 → product 锁）：防并发 bind 同 product 挂两个 SKU、
        // 或同 SKU 并发叠两条 BOUND 穿透下方检查后撞唯一键 500。
        String skuLockKey = "jiangyi:sku-link:create:" + skuId;
        if (!distributedLockService.tryLock(skuLockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该 SKU 正在处理挂接，请稍后重试");
        }
        try {
            String productLockKey = "jiangyi:sku-link:product:" + jiangyiProductId;
            if (!distributedLockService.tryLock(productLockKey, 30, 5)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该将邑商品正在被其他挂接请求处理，请稍后重试");
            }
            try {
                return bindLocked(operatorId, skuId, jiangyiProductId, name, code);
            } finally {
                distributedLockService.unlock(productLockKey);
            }
        } finally {
            distributedLockService.unlock(skuLockKey);
        }
    }

    private JiangyiSkuJiangyiLink bindLocked(Long operatorId, String skuId, long jiangyiProductId,
                                             String name, String code) {
        JiangyiSkuJiangyiLink existing =
                linkMapper.byProduct(String.valueOf(jiangyiProductId)).orElse(null);
        Instant now = Instant.now();
        if (existing != null && !"RETIRED".equals(existing.getSyncStatus())) {
            if (skuId.equals(existing.getSkuId())) {
                // 同 SKU 同商品重复挂接幂等返回，不再误报「已挂接到其他 SKU」
                if (name != null) {
                    existing.setJiangyiName(name);
                }
                if (code != null) {
                    existing.setBarCode(code);
                }
                existing.setUpdatedAt(now);
                linkMapper.updateById(existing);
                return existing;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该将邑商品已挂接到其他 SKU（" + existing.getSkuId()
                            + "，jiangyiProductId=" + jiangyiProductId + "），请先核对/解挂");
        }
        // 同一 SKU 同一条码只允许一条有效挂接：换 product 时退役同条码旧行
        // （2026-11-09 真机实证多条 BOUND 会按错价结算）。不同条码并存是
        // 2026-10-21 拍板口径（同款不同包装），不在此阻断。
        if (code != null) {
            for (JiangyiSkuJiangyiLink sibling : linkMapper.listBySku(skuId)) {
                if (code.equals(trimToNull(sibling.getBarCode()))
                        && !String.valueOf(jiangyiProductId).equals(sibling.getJiangyiProductId())) {
                    sibling.setSyncStatus("RETIRED");
                    sibling.setUpdatedAt(now);
                    linkMapper.updateById(sibling);
                    log.info("jiangyi sku link retired same-barcode sibling skuId={} barCode={} oldProductId={} newProductId={}",
                            skuId, code, sibling.getJiangyiProductId(), jiangyiProductId);
                }
            }
        }
        JiangyiSkuJiangyiLink link = existing != null ? existing : new JiangyiSkuJiangyiLink();
        boolean resurrecting = link.getId() != null;
        link.setSkuId(skuId);
        link.setJiangyiProductId(String.valueOf(jiangyiProductId));
        link.setJiangyiName(name);
        link.setBarCode(code);
        link.setSyncStatus("BOUND");
        link.setSyncedAt(now);
        link.setUpdatedAt(now);
        if (resurrecting) {
            // 复活 RETIRED 行：旧状态/识别名快照属于上一轮挂接，清掉防假状态；
            // name/barCode 传空时 updateById 跳 null，旧值若属其他 SKU 同样误导——
            // 前端挂接恒传两者，传空则保留旧快照仅作排障（不参与结算）。
            link.setJiangyiState(null);
            link.setNextAction(null);
            link.setRejectCause(null);
            link.setJiangyiTextName(null);
            link.setStateCheckedAt(null);
            linkMapper.updateById(link);
            linkMapper.clearStateSnapshot(link.getId());
        } else {
            link.setCreatedAt(now);
            linkMapper.insert(link);
        }
        log.info("jiangyi sku link bound skuId={} jiangyiProductId={}", skuId, jiangyiProductId);
        auditService.appendLog(operatorId, "JIANGYI_SKU_LINK_BIND", "JIANGYI_SKU_LINK",
                link.getId() == null ? skuId : String.valueOf(link.getId()),
                "skuId=" + skuId + ",jiangyiProductId=" + jiangyiProductId
                        + ",jiangyiName=" + name + ",barCode=" + code);
        return link;
    }

    /**
     * 我方商品新增到将邑商品库（§7.6 /restock/product/create）→ 成功才落 link(CREATED)，无半挂状态。
     * 旧的 /merchant/product/create（V1.13 §4.1.5）已停用；§7.6 回 state/nextAction，顺手落快照。
     * color 枚举 0-10 / category ∈ bottle|box|bag|bowl|egg 由服务层缺省兜底（color=0 其他）。
     *
     * <p>现行 V16（2026-10-24）§7.6：mainImg 是<b>可选</b>字段（O），不传由将邑按条码从标准商品库
     * 自动带出名称/品牌/规格/主图；设备已改为商品特征识别，不再依赖旧 69 类模型。因此这里不再
     * 强制主图、也不再回退我方 SKU 主图（避免把网图/占位图当商品主图传过去）。建档后厂商返回
     * READY（已有识别资料，免采集）或 NEED_PHONE（走 §7.7–7.9 手机采集）。</p>
     *
     * <p>同一 SKU 只允许一条生效挂接：已有非 RETIRED 挂接时直接 409，要求先解挂再建档——避免像
     * 2026-12-18 实测那样「先挂标准库条目、再建档」叠出两条生效挂接。</p>
     */
    public JiangyiSkuJiangyiLink createInJiangyi(Long operatorId, String skuId, ProductCreateSpec spec) {
        requireSku(skuId);
        if (spec.barCode() == null || spec.barCode().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "条码为必填（§7.6）");
        }
        if (spec.catId() <= 0 || spec.catId() > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "将邑类目 ID 非法");
        }
        if (spec.color() != null && (spec.color() < 0 || spec.color() > 10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "color 枚举仅支持 0-10");
        }
        if (spec.category() != null && !spec.category().isBlank()
                && !java.util.Set.of("bottle", "box", "bag", "bowl", "egg")
                        .contains(spec.category().trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "category 仅支持 bottle/box/bag/bowl/egg");
        }
        // 同一 SKU 建档串行化：防并发请求都通过「无生效挂接」检查后插入多条生效挂接；
        // 外部建档成功后还需按 productId 二次加锁，防不同 SKU 同条码并发复活同一 RETIRED 行互相覆盖 sku_id。
        String skuLockKey = "jiangyi:sku-link:create:" + skuId;
        if (!distributedLockService.tryLock(skuLockKey, 120, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该 SKU 正在建档，请稍后重试");
        }
        try {
            List<JiangyiSkuJiangyiLink> active = linkMapper.listBySku(skuId);
            if (!active.isEmpty()) {
                JiangyiSkuJiangyiLink current = active.get(0);
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该 SKU 已有生效挂接（商品 " + current.getJiangyiProductId()
                                + "），请先解挂再新建档，避免重复挂接");
            }
            // 主图可选：空白 = 不传该字段（将邑按条码自动带出标准库资料），不回退我方 SKU 图
            String mainImg = spec.mainImg() == null || spec.mainImg().isBlank()
                    ? null
                    : absoluteImageUrl(spec.mainImg());
            long salePriceCents;
            Long purchasePriceCents = null;
            try {
                salePriceCents = YuanFen.toCents(new BigDecimal(spec.salePrice()));
                if (spec.purchasePrice() != null && !spec.purchasePrice().isBlank()) {
                    purchasePriceCents = YuanFen.toCents(new BigDecimal(spec.purchasePrice()));
                }
            } catch (RuntimeException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "售价/进价格式错误（单位元）：" + e.getMessage());
            }
            if (salePriceCents <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "售价必须大于 0（空售价不得以 0 元建档）");
            }
            if (purchasePriceCents != null && purchasePriceCents < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "进价不能为负");
            }
            ProductState state = jiangyiRestockClient.create(new ProductCreateCommand(
                    spec.barCode().trim(), salePriceCents, purchasePriceCents, spec.name(), spec.brandName(),
                    spec.specs(), spec.category(), (int) spec.catId(),
                    spec.color() == null ? 0 : spec.color(), mainImg));
            if (state == null || state.productId() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "将邑建档未返回商品 ID（§7.6）");
            }
            long productId = state.productId();
            String productLockKey = "jiangyi:sku-link:product:" + productId;
            if (!distributedLockService.tryLock(productLockKey, 30, 5)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该将邑商品正在被其他建档请求处理，请稍后重试");
            }
            try {
                Instant now = Instant.now();
                // 7.6 按条码幂等：同条码此前解挂/删除留下的 RETIRED 行会占着 jiangyi_product_id 唯一键，
                // 命中它就复活而不是 insert（同 bind 的 RETIRED 复活语义）；若已被别的 SKU 生效挂接则 409。
                JiangyiSkuJiangyiLink existing = linkMapper.byProduct(String.valueOf(productId)).orElse(null);
                if (existing != null && !"RETIRED".equals(existing.getSyncStatus())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "将邑返回的商品 " + productId + " 已挂接到其他 SKU（" + existing.getSkuId()
                                    + "），请先核对/解挂后再建档");
                }
                JiangyiSkuJiangyiLink link = existing != null ? existing : new JiangyiSkuJiangyiLink();
                link.setSkuId(skuId);
                link.setJiangyiProductId(String.valueOf(productId));
                link.setJiangyiName(spec.name());
                link.setBarCode(spec.barCode().trim());
                link.setSyncStatus("CREATED");
                link.setSyncedAt(now);
                link.setUpdatedAt(now);
                // 与 JiangyiProductStateService.persist 同口径：UNKNOWN 保留厂商原始值（列长 32）
                String storedState = state.state() == null ? null
                        : state.state() == State.UNKNOWN
                        ? truncate(firstNonBlank(state.rawState(), "UNKNOWN"), 32)
                        : state.state().name();
                link.setJiangyiState(storedState);
                link.setNextAction(state.nextAction());
                link.setRejectCause(state.rejectCause());
                link.setStateCheckedAt(now);
                if (link.getId() == null) {
                    link.setCreatedAt(now);
                    linkMapper.insert(link);
                } else {
                    linkMapper.updateById(link);
                    // 复活 RETIRED 行时 updateById 跳过 null，旧驳回原因需显式清掉
                    if (state.rejectCause() == null) {
                        linkMapper.clearRejectCause(link.getId());
                    }
                    if (state.nextAction() == null) {
                        linkMapper.clearNextAction(link.getId());
                    }
                }
                log.info("jiangyi sku link created-in-jiangyi skuId={} productId={}", skuId, productId);
                auditService.appendLog(operatorId, "JIANGYI_SKU_LINK_CREATE", "JIANGYI_SKU_LINK",
                        link.getId() == null ? skuId : String.valueOf(link.getId()),
                        "skuId=" + skuId + ",jiangyiProductId=" + productId + ",name=" + spec.name()
                                + ",catId=" + spec.catId() + ",barCode=" + spec.barCode());
                return link;
            } finally {
                distributedLockService.unlock(productLockKey);
            }
        } finally {
            distributedLockService.unlock(skuLockKey);
        }
    }

    /**
     * 把我方新增到将邑的商品删掉（§4.1.6）——用于「字段填错了还没采集」的返工：
     * 将邑没有改名称/规格的接口，只能删了重建。删成功才把挂接行置 RETIRED（失败不留假删除）。
     *
     * <p>闸门只放 CREATED：BOUND 指向将邑标准库里本来就有的商品，那是共享条目，
     * 删它会波及别的商户，我方无权处置（要断开走 {@link #unbind}）。</p>
     */
    public void deleteFromJiangyi(Long operatorId, String skuId, long linkId) {
        JiangyiSkuJiangyiLink link = requireLink(skuId, linkId);
        if (!"CREATED".equals(link.getSyncStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "只有「我方新增」的挂接能从将邑删除（当前是 " + link.getSyncStatus()
                            + "）；标准库既有商品属共享条目，请改用解挂");
        }
        long productId;
        try {
            productId = Long.parseLong(link.getJiangyiProductId());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "挂接行的厂商商品 ID 非法：" + link.getJiangyiProductId());
        }
        try {
            jiangyiGatherClient.productDelete(productId);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "将邑删除商品失败：" + e.getMessage());
        }
        link.setSyncStatus("RETIRED");
        link.setUpdatedAt(Instant.now());
        linkMapper.updateById(link);
        log.info("jiangyi sku link deleted-in-jiangyi skuId={} linkId={} jiangyiProductId={}",
                skuId, linkId, link.getJiangyiProductId());
        auditService.appendLog(operatorId, "JIANGYI_SKU_LINK_DELETE", "JIANGYI_SKU_LINK",
                String.valueOf(linkId),
                "skuId=" + skuId + ",jiangyiProductId=" + link.getJiangyiProductId());
    }

    /**
     * 改将邑商品主图（V1.13 §4.1.7）——用于我方商品图更新后同步到将邑（不必删了重建）。
     *
     * <p>闸门只放 CREATED：BOUND 指向将邑标准库共享条目，改图会波及别的商户，我方无权处置。
     * 主图取我方 SKU 已登记的图片（站内相对路径按 {@code JIANGYI_PUBLIC_BASE_URL} 补成公网地址）。</p>
     */
    public JiangyiSkuJiangyiLink updateMainImage(Long operatorId, String skuId, long linkId) {
        SkuCatalog sku = requireSku(skuId);
        JiangyiSkuJiangyiLink link = requireLink(skuId, linkId);
        if (!"CREATED".equals(link.getSyncStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "只有「我方新增」的商品能改将邑主图（当前是 " + link.getSyncStatus()
                            + "）；标准库既有商品属共享条目");
        }
        String mainImg = absoluteImageUrl(sku.getImageUrl());
        if (mainImg.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "将邑要求商品主图：请先在商品管理登记该商品的图片");
        }
        long productId;
        try {
            productId = Long.parseLong(link.getJiangyiProductId());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "挂接行的厂商商品 ID 非法：" + link.getJiangyiProductId());
        }
        try {
            jiangyiGatherClient.updateMainImage(productId, mainImg);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "将邑改主图失败：" + e.getMessage());
        }
        link.setUpdatedAt(Instant.now());
        linkMapper.updateById(link);
        log.info("jiangyi sku link main image updated skuId={} linkId={} productId={}",
                skuId, linkId, productId);
        auditService.appendLog(operatorId, "JIANGYI_SKU_LINK_MAIN_IMAGE", "JIANGYI_SKU_LINK",
                String.valueOf(linkId),
                "skuId=" + skuId + ",jiangyiProductId=" + productId + ",mainImg=" + mainImg);
        return link;
    }

    /**
     * 按 barCode 从厂商可学习商品名单回填 text_name（classes.txt 直接键）。
     *
     * <p>🔴 命中多条不猜（2026-10-22 用户拍板）：将邑库里同一条码可能同时挂着正式行与
     * test/纪念装行（实测「雪碧」11 条里 {@code id=3563 test雪碧听装330ml} 条码为空、
     * {@code id=4083 雪碧330ml} 亦空，同规格还有 4 个不同 69 码）。textName 是 classes.txt
     * 的行内容，挑错一行 = 整列 classId 错位 = 按错的商品扣钱。故只接受
     * <b>条码精确相等且 textName 唯一</b>的结果；多值一律 409 并列出候选，
     * 由人工在识别映射页指定。</p>
     */
    public int pullTextName(Long operatorId, String skuId) {
        SkuCatalog sku = requireSku(skuId);
        if (sku.getBarcode() == null || sku.getBarcode().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "我方 SKU 未登记条形码，无法按条码回填");
        }
        List<LearnableProduct> learnable = jiangyiGatherClient.learnableProducts();
        List<LearnableProduct> hits = new ArrayList<>();
        Set<String> textNames = new LinkedHashSet<>();
        for (LearnableProduct p : learnable) {
            if (!sku.getBarcode().equals(p.barCode())) {
                continue;
            }
            hits.add(p);
            if (p.textName() != null && !p.textName().isBlank()) {
                textNames.add(p.textName());
            }
        }
        if (hits.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "将邑可学习商品名单中未找到条形码 " + sku.getBarcode());
        }
        if (textNames.size() > 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "条码 " + sku.getBarcode() + " 在将邑可学习商品名单中命中 " + hits.size() + " 条且 textName 不同（"
                            + String.join(" / ", textNames) + "），不自动回填——请到识别映射页人工指定 classId 对应商品");
        }
        if (textNames.isEmpty()) {
            // 宁可不动，也不把已核对过的 textName 静默清空
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "条码 " + sku.getBarcode() + " 命中的 " + hits.size() + " 条将邑商品没有 textName");
        }
        String textName = textNames.iterator().next();
        int updated = 0;
        for (JiangyiSkuJiangyiLink link : linkMapper.listBySku(skuId)) {
            link.setJiangyiTextName(textName);
            link.setSyncedAt(Instant.now());
            link.setUpdatedAt(Instant.now());
            linkMapper.updateById(link);
            updated++;
        }
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该 SKU 没有生效挂接，识别名无处回填；请先挂接将邑商品");
        }
        auditService.appendLog(operatorId, "JIANGYI_SKU_LINK_PULL_TEXT", "JIANGYI_SKU_LINK",
                skuId, "textName=" + textName + ",rows=" + updated);
        return updated;
    }

    /** 解挂（RETIRED 留痕，不物理删）。 */
    public void unbind(Long operatorId, String skuId, long linkId) {
        JiangyiSkuJiangyiLink link = requireLink(skuId, linkId);
        if ("RETIRED".equals(link.getSyncStatus())) {
            return; // 幂等：重复解挂不重复审计
        }
        link.setSyncStatus("RETIRED");
        link.setUpdatedAt(Instant.now());
        linkMapper.updateById(link);
        log.info("jiangyi sku link unbound linkId={} skuId={} jiangyiProductId={}",
                linkId, link.getSkuId(), link.getJiangyiProductId());
        auditService.appendLog(operatorId, "JIANGYI_SKU_LINK_UNBIND", "JIANGYI_SKU_LINK",
                String.valueOf(linkId),
                "skuId=" + skuId + ",jiangyiProductId=" + link.getJiangyiProductId());
    }

    /** 挂接行必须属于路径上的那个 SKU——否则同一条 link 能从任意 skuId 路径被改。 */
    private JiangyiSkuJiangyiLink requireLink(String skuId, long linkId) {
        JiangyiSkuJiangyiLink link = linkMapper.selectById(linkId);
        if (link == null || !skuId.equals(link.getSkuId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "挂接记录不存在：" + linkId);
        }
        return link;
    }

    /**
     * 将邑 mainImg 是给其服务端/端侧直接取图的 URL；我方 SKU 主图存的是站内相对路径
     * （/api/v2/media/sku-images/…），发送前按 JIANGYI_PUBLIC_BASE_URL 补成公网绝对地址。
     * 已是 http(s) 的完整 URL 原样保留；基址未配置时保持原值（由将邑侧决定是否接受）。
     */
    private String absoluteImageUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("/") && publicBaseUrl != null && !publicBaseUrl.isBlank()) {
            return publicBaseUrl.replaceAll("/+$", "") + trimmed;
        }
        return trimmed;
    }

    private SkuCatalog requireSku(String skuId) {
        SkuCatalog sku = skuCatalogMapper.selectById(skuId);
        if (sku == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SKU 不存在：" + skuId);
        }
        return sku;
    }

    /** 单条匹配结果：SUSPECT 才有 mismatchReasons，其余为空。 */
    private record Match(String level, int rank, List<String> mismatchReasons) {}

    private record Ranked(JiangyiStdSku sku, Match match, boolean linked) {
        StdSkuView toView(Set<String> modelTextNames) {
            String textName = trimToNull(sku.textName());
            boolean inDeviceModel = textName != null && modelTextNames.contains(textName);
            return new StdSkuView(sku.id(), sku.name(), sku.barCode(), sku.specs(), sku.brandName(),
                    sku.category(), sku.mainImg(), sku.stdSkuCode(), linked,
                    sku.barCodeSource(), match.level(), match.mismatchReasons(), textName,
                    inDeviceModel);
        }
    }

    /**
     * 搜索视图。barCodeSource 原值 app/manual/null；matchLevel ∈
     * EXACT_BARCODE|SAME_SPEC|UNVERIFIED|RELATED|SUSPECT|UNKNOWN（未传 skuId 时不比对）。
     * UNVERIFIED=名称去掉标点后与我方完全一致，但规格至少一侧解析不出，须人工核对实物。
     */
    public record StdSkuView(long id, String name, String barCode, String specs, String brandName,
                             String category, String mainImg, String stdSkuCode, boolean linked,
                             String barCodeSource, String matchLevel, List<String> mismatchReasons,
                             // 识别类目名（模型 classes.txt 行的原文）：挂接后靠它把 SKU 对到柜机编号。
                            // 空 = 这条厂商商品没训练进模型，挂了也识别不了——必须让运营当场看见。
                             String textName,
                             // 该识别名是否落在当前已绑定柜机的模型类目里（与自动挂接同判据）。
                             boolean inDeviceModel) {}

    /** items=当前返回项；total=将邑原始条数；hidden=被隐藏的明显不符条数（includeAll 时 0）。 */
    public record StdSkuSearchResult(List<StdSkuView> items, int total, int hidden) {}

    /**
     * 待采集视图：将邑原样字段 + 我方挂接回标。
     * linkedSkuId/linkedSyncStatus 为 null 表示这条不是我方建的（别的商户/历史遗留）。
     */
    public record PendingGatherView(long productId, String name, String brandName, String specs,
                                    String category, String mainImg, String barCodeSource,
                                    String productEn, String linkedSkuId, String linkedSyncStatus) {}

    /** 新增到将邑商品库的入参（§4.1.5 必填集合）。 */
    public record ProductCreateSpec(String name, String specs, long catId, String brandName,
                                    String purchasePrice, String salePrice, String mainImg,
                                    Integer color, String category, String barCode) {}
}
