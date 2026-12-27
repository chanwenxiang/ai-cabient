package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ExternalChannelFlowDto;
import com.aicabinet.common.dto.ExternalImportBatchDto;
import com.aicabinet.common.dto.ExternalImportCommitRequest;
import com.aicabinet.common.dto.ExternalImportTemplateDto;
import com.aicabinet.common.dto.ExternalParsedRowDto;
import com.aicabinet.common.dto.ExternalProductDto;
import com.aicabinet.common.dto.ExternalUnmappedProductDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.ExternalChannelFlow;
import com.aicabinet.trade.domain.ExternalImportBatch;
import com.aicabinet.trade.domain.ExternalImportTemplate;
import com.aicabinet.trade.domain.ExternalProduct;
import com.aicabinet.trade.domain.ExternalProductMapping;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.mapper.ExternalChannelFlowMapper;
import com.aicabinet.trade.mapper.ExternalImportBatchMapper;
import com.aicabinet.trade.mapper.ExternalImportTemplateMapper;
import com.aicabinet.trade.mapper.ExternalProductMapper;
import com.aicabinet.trade.mapper.ExternalProductMappingMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 外部渠道对账导入服务（CB-036，V347；设计定稿见 {@code docs/SATELLITE_WAREHOUSE.md} 与任务台账）。
 *
 * <p><b>两步法</b>：① preview 上传解析（模板驱动）→ 落批次 PARSED + 外部商品首见建档
 * → ② ops 在映射治理页把外部商品绑到本系统 SKU、人员覆盖归仓后 commit →
 * 聚合为 {@link ExternalChannelFlow}（仓×SKU×渠道×操作类型），月结（账期制）按
 * {@code period_label + warehouse_id} 取数。COMMITTED 批次锁死不可删。
 *
 * <p>🔴 外部商品不进我方商品目录（2026-10-13 拍板）；🔴 本表不回写
 * {@code warehouse_movement}（业务时间在往期，混入实时流水会污染实时库存口径）。
 */
@Service
public class ExternalChannelImportService {

    private final ExternalImportTemplateMapper templateMapper;
    private final ExternalProductMapper productMapper;
    private final ExternalProductMappingMapper mappingMapper;
    private final ExternalImportBatchMapper batchMapper;
    private final ExternalChannelFlowMapper flowMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final UserInfoMapper userInfoMapper;
    private final WarehouseMapper warehouseMapper;
    private final AdminAuditService auditService;
    private final ExternalChannelFileParser fileParser;
    private final ObjectMapper objectMapper;
    /** 仓范围单一真源：commit 按文件解析出的仓号写流水，必须逐仓过闸（MA-640 同族漏改）。 */
    private final OpsWarehouseAdminService warehouseAdminService;

    public ExternalChannelImportService(ExternalImportTemplateMapper templateMapper,
                                        ExternalProductMapper productMapper,
                                        ExternalProductMappingMapper mappingMapper,
                                        ExternalImportBatchMapper batchMapper,
                                        ExternalChannelFlowMapper flowMapper,
                                        SkuCatalogMapper skuCatalogMapper,
                                        UserInfoMapper userInfoMapper,
                                        WarehouseMapper warehouseMapper,
                                        AdminAuditService auditService,
                                        ExternalChannelFileParser fileParser,
                                        ObjectMapper objectMapper,
                                        OpsWarehouseAdminService warehouseAdminService) {
        this.templateMapper = templateMapper;
        this.productMapper = productMapper;
        this.mappingMapper = mappingMapper;
        this.batchMapper = batchMapper;
        this.flowMapper = flowMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.userInfoMapper = userInfoMapper;
        this.warehouseMapper = warehouseMapper;
        this.auditService = auditService;
        this.fileParser = fileParser;
        this.objectMapper = objectMapper;
        this.warehouseAdminService = warehouseAdminService;
    }

    // ── 模板 ────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ExternalImportTemplateDto> listTemplates() {
        return templateMapper.selectList(Wrappers.<ExternalImportTemplate>lambdaQuery()
                        .orderByAsc(ExternalImportTemplate::getTemplateId))
                .stream().map(this::toTemplateDto).toList();
    }

    // ── ① 预览（上传解析）────────────────────────────────────────────────────────────────────

    /**
     * 上传解析并落 PARSED 批次。外部商品首见建档（timesSeen 累计）；
     * 行不立即落任何流水——映射与归仓在治理页完成后 commit。
     */
    @Transactional
    public ExternalImportBatchDto preview(Long operatorId, String channelCode, String periodLabel,
                                          String personOverride, String fileName, byte[] content) {
        ExternalImportTemplate template = requireTemplate(channelCode);
        String period = normalizePeriod(periodLabel);
        if (content == null || content.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件内容为空");
        }
        boolean manualPerson = ExternalImportTemplate.PERSON_MANUAL.equals(template.getPersonSource());
        if (manualPerson && (personOverride == null || personOverride.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该渠道人员来源=人工指定，请填写线长姓名");
        }
        if (manualPerson && personOverride.trim().length() > 60) {
            // MA-114：person_override VARCHAR(60)，超长是 22001→500
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "线长姓名最长 60 字");
        }
        if (manualPerson && personOverride.trim().length() > 60) {
            // MA-114：person_override VARCHAR(60)，超长是 22001→500
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "线长姓名最长 60 字");
        }
        ExternalChannelFileParser.ParseResult parsed =
                fileParser.parse(content, fileName, template, manualPerson ? personOverride.trim() : null);
        if (parsed.rows().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "解析到 0 条有效数据行；问题明细：" + String.join("；", firstN(parsed.errors(), 5)));
        }

        // V348 盘点导入直通：SKU 已是本系统 skuId（KEY_SKU_ID），不建外部商品档案、不做映射统计；
        // 人员仍须可归仓（sheet 名=线长 → 仓）
        boolean stocktakePass = ExternalImportTemplate.OP_WAREHOUSE_STOCKTAKE.equals(template.getOpType());

        ExternalImportBatch batch = new ExternalImportBatch();
        batch.setChannelCode(template.getChannelCode());
        batch.setPeriodLabel(period);
        batch.setFileName(safeFileName(fileName));
        batch.setPersonOverride(manualPerson ? personOverride.trim() : null);
        batch.setStatus(ExternalImportBatch.STATUS_PARSED);
        batch.setRowsTotal(parsed.rows().size());
        batch.setParsedRows(toJson(toRowDtos(parsed.rows())));
        batch.setUploadedBy(operatorId);
        batch.setUploadedAt(Instant.now());

        if (stocktakePass) {
            resolveMappingState(batch, template, parsed.rows(), Map.of(), Map.of());
        } else {
            Map<String, ExternalUnmappedProductDto> unmapped = refreshExternalProducts(template, parsed.rows());
            resolveMappingState(batch, template, parsed.rows(), unmapped, Map.of());
        }

        batchMapper.insert(batch);
        return toBatchDto(batch, template, parsed.errors());
    }

    /** 外部商品首见建档 / 再见累计；返回本次出现的外部商品键 → 未映射概要（已映射的键不出现）。 */
    private Map<String, ExternalUnmappedProductDto> refreshExternalProducts(
            ExternalImportTemplate template, List<ExternalChannelFileParser.ParsedRow> rows) {
        // CONCURRENCY: 本次仅将 SKU 建议查询改为批量（读优化），不改变外部商品先查后建写路径；
        // 同 (channel_code, external_key) 并发首建沿用既有唯一键兜底语义。
        Map<String, ExternalChannelFileParser.ParsedRow> firstByKey = new LinkedHashMap<>();
        for (ExternalChannelFileParser.ParsedRow row : rows) {
            firstByKey.putIfAbsent(row.extKey(), row);
        }
        Map<String, ExternalProduct> seenProducts = new LinkedHashMap<>();
        Set<String> unmappedKeys = new LinkedHashSet<>();
        for (Map.Entry<String, ExternalChannelFileParser.ParsedRow> e : firstByKey.entrySet()) {
            ExternalChannelFileParser.ParsedRow row = e.getValue();
            ExternalProduct product = productMapper.selectOne(Wrappers.<ExternalProduct>lambdaQuery()
                    .eq(ExternalProduct::getChannelCode, template.getChannelCode())
                    .eq(ExternalProduct::getExternalKey, row.extKey()));
            Long productId;
            if (product == null) {
                product = new ExternalProduct();
                product.setChannelCode(template.getChannelCode());
                product.setExternalKey(row.extKey());
                product.setExternalName(row.extName());
                product.setBrand(row.brand());
                product.setSpec(row.spec());
                product.setUnitPriceCents(row.unitPriceCents());
                product.setFirstSeenAt(Instant.now());
                product.setLastSeenAt(Instant.now());
                product.setTimesSeen(1);
                productMapper.insert(product);
                productId = product.getExternalProductId();
            } else {
                product.setLastSeenAt(Instant.now());
                product.setTimesSeen(product.getTimesSeen() + 1);
                if (row.extName() != null && !row.extName().isBlank()) {
                    product.setExternalName(row.extName());
                }
                if (row.brand() != null) {
                    product.setBrand(row.brand());
                }
                if (row.spec() != null) {
                    product.setSpec(row.spec());
                }
                if (row.unitPriceCents() != null) {
                    product.setUnitPriceCents(row.unitPriceCents());
                }
                productMapper.updateById(product);
                productId = product.getExternalProductId();
            }
            seenProducts.put(row.extKey(), product);
            if (findMapping(productId).isEmpty()) {
                unmappedKeys.add(row.extKey());
            }
        }
        List<String> unmappedNames = new ArrayList<>();
        for (String key : unmappedKeys) {
            unmappedNames.add(firstByKey.get(key).extName());
        }
        Map<String, String> suggestions = suggestSkuBatch(unmappedNames);
        Map<String, ExternalUnmappedProductDto> unmapped = new LinkedHashMap<>();
        for (String key : unmappedKeys) {
            ExternalChannelFileParser.ParsedRow row = firstByKey.get(key);
            ExternalProduct product = seenProducts.get(key);
            unmapped.put(key, new ExternalUnmappedProductDto(
                    product.getExternalProductId(), row.extKey(), row.extName(), product.getTimesSeen(),
                    suggestions.get(trimName(row.extName()))));
        }
        return unmapped;
    }

    /** 名称精确匹配本系统 SKU 的批量建议值：同名唯一才给建议（>1 歧义、0 无建议；不自动绑定）。 */
    private Map<String, String> suggestSkuBatch(Collection<String> extNames) {
        Set<String> names = new LinkedHashSet<>();
        for (String extName : extNames) {
            String name = trimName(extName);
            if (name != null) {
                names.add(name);
            }
        }
        Map<String, String> out = new HashMap<>();
        if (names.isEmpty()) {
            return out;
        }
        Map<String, List<String>> idsByName = new HashMap<>();
        for (SkuCatalog sku : skuCatalogMapper.selectList(Wrappers.<SkuCatalog>lambdaQuery()
                .in(SkuCatalog::getSkuName, new ArrayList<>(names)))) {
            if (sku.getSkuName() != null && sku.getSkuId() != null) {
                idsByName.computeIfAbsent(sku.getSkuName(), k -> new ArrayList<>()).add(sku.getSkuId());
            }
        }
        for (Map.Entry<String, List<String>> entry : idsByName.entrySet()) {
            if (entry.getValue().size() == 1) {
                out.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return out;
    }

    private static String trimName(String extName) {
        return extName == null || extName.isBlank() ? null : extName.trim();
    }

    private Optional<ExternalProductMapping> findMapping(Long externalProductId) {
        return Optional.ofNullable(mappingMapper.selectOne(Wrappers.<ExternalProductMapping>lambdaQuery()
                .eq(ExternalProductMapping::getExternalProductId, externalProductId)));
    }

    /** 行级映射/归仓状态（纯计算，不写库；preview 落库与读时刷新共用）。 */
    private record MappingState(int rowsMapped, int rowsUnmapped,
                                List<ExternalUnmappedProductDto> unmappedProducts,
                                List<String> unresolvedPersons) {
    }

    private MappingState computeMappingState(List<ExternalChannelFileParser.ParsedRow> rows,
                                             Map<String, ExternalUnmappedProductDto> unmapped,
                                             Map<String, String> personOverrides) {
        Map<String, PersonResolution> resolutions = resolvePersons(rows, personOverrides);
        int mapped = 0;
        List<ExternalUnmappedProductDto> unmappedList = new ArrayList<>(unmapped.values());
        List<String> unresolvedPersons = new ArrayList<>();
        for (var row : rows) {
            boolean productOk = !unmapped.containsKey(row.extKey());
            String person = row.person();
            PersonResolution resolution = resolutions.get(person);
            String issue = resolution == null ? "人员为空，无法归仓" : resolution.issue();
            boolean personOk = issue == null;
            if (person != null && !personOk && !unresolvedPersons.contains(issue)) {
                unresolvedPersons.add(issue);
            }
            if (productOk && personOk) {
                mapped++;
            }
        }
        return new MappingState(mapped, rows.size() - mapped, unmappedList, unresolvedPersons);
    }

    /** 单次解析出全部人员的归仓结果（1 次用户查询 + 1 次仓库查询），取代逐行查库。 */
    private record PersonResolution(String warehouseId, String issue) {
    }

    private Map<String, PersonResolution> resolvePersons(List<ExternalChannelFileParser.ParsedRow> rows,
                                                         Map<String, String> overrides) {
        Map<String, PersonResolution> out = new HashMap<>();
        List<String> overridePersons = new ArrayList<>();
        List<String> namePersons = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Set<String> overrideIds = new LinkedHashSet<>();
        for (var row : rows) {
            String person = row.person();
            if (person == null || person.isBlank()) {
                out.putIfAbsent(person, new PersonResolution(null, "人员为空，无法归仓"));
                continue;
            }
            if (!seen.add(person)) {
                continue;
            }
            String override = overrides == null ? null : overrides.get(person);
            if (override != null && !override.isBlank()) {
                overridePersons.add(person);
                overrideIds.add(override.trim());
            } else {
                namePersons.add(person);
            }
        }
        if (!overrideIds.isEmpty()) {
            Set<String> existing = new HashSet<>();
            for (Warehouse warehouse : warehouseMapper.selectBatchIds(overrideIds)) {
                if (warehouse.getWarehouseId() != null) {
                    existing.add(warehouse.getWarehouseId());
                }
            }
            for (String person : overridePersons) {
                String whId = overrides.get(person).trim();
                out.put(person, existing.contains(whId)
                        ? new PersonResolution(whId, null)
                        : new PersonResolution(null, "人员「" + person + "」指定仓库不存在"));
            }
        }
        if (!namePersons.isEmpty()) {
            Map<String, List<UserInfo>> usersByName = new HashMap<>();
            for (UserInfo user : userInfoMapper.selectList(Wrappers.<UserInfo>lambdaQuery()
                    .in(UserInfo::getName, namePersons))) {
                if (user.getName() != null) {
                    usersByName.computeIfAbsent(user.getName(), k -> new ArrayList<>()).add(user);
                }
            }
            List<Long> singleUserIds = new ArrayList<>();
            for (String person : namePersons) {
                List<UserInfo> users = usersByName.getOrDefault(person, List.of());
                if (users.size() == 1 && users.get(0).getUserId() != null) {
                    singleUserIds.add(users.get(0).getUserId());
                }
            }
            Map<Long, List<String>> warehousesByUserId = new HashMap<>();
            if (!singleUserIds.isEmpty()) {
                for (WarehouseMapper.WarehouseManagerRef ref : warehouseMapper
                        .selectActiveWarehouseRefsByManagerUserIds(singleUserIds)) {
                    if (ref.getUserId() != null && ref.getWarehouseId() != null) {
                        warehousesByUserId.computeIfAbsent(ref.getUserId(), k -> new ArrayList<>())
                                .add(ref.getWarehouseId());
                    }
                }
            }
            for (String person : namePersons) {
                List<UserInfo> users = usersByName.getOrDefault(person, List.of());
                if (users.isEmpty()) {
                    out.put(person, new PersonResolution(null, "人员「" + person + "」未找到"));
                } else if (users.size() > 1) {
                    out.put(person, new PersonResolution(null,
                            "人员「" + person + "」存在同名用户，请显式指定仓库"));
                } else {
                    Long userId = users.get(0).getUserId();
                    List<String> whs = userId == null ? List.of()
                            : warehousesByUserId.getOrDefault(userId, List.of());
                    if (whs.isEmpty()) {
                        out.put(person, new PersonResolution(null,
                                "人员「" + person + "」未找到启用仓库"));
                    } else if (whs.size() > 1) {
                        out.put(person, new PersonResolution(null,
                                "人员「" + person + "」负责多个启用仓库，请显式指定仓库"));
                    } else {
                        out.put(person, new PersonResolution(whs.get(0), null));
                    }
                }
            }
        }
        return out;
    }

    /** 行级映射/归仓状态：写入批次统计与未映射/未归仓清单（preview 时调用，unmapped 为当次权威）。 */
    private void resolveMappingState(ExternalImportBatch batch, ExternalImportTemplate template,
                                     List<ExternalChannelFileParser.ParsedRow> rows,
                                     Map<String, ExternalUnmappedProductDto> unmapped,
                                     Map<String, String> personOverrides) {
        MappingState state = computeMappingState(rows, unmapped, personOverrides);
        batch.setRowsMapped(state.rowsMapped());
        batch.setRowsUnmapped(state.rowsUnmapped());
        batch.setUnmappedProducts(toJson(state.unmappedProducts()));
        batch.setUnresolvedPersons(toJson(state.unresolvedPersons()));
    }

    /**
     * MA-659：读时按当前映射治理结果重算未映射商品。
     *
     * <p>批次落库的 rowsMapped/rowsUnmapped/unmappedProducts 只是 preview 当时的快照；用户在
     * 映射治理页绑定/解绑后，PARSED 批次的详情/列表必须反映最新映射态，否则预览页仍禁用提交。
     */
    private Map<String, ExternalUnmappedProductDto> loadCurrentUnmapped(
            ExternalImportTemplate template, List<ExternalChannelFileParser.ParsedRow> rows) {
        Map<String, ExternalChannelFileParser.ParsedRow> firstByKey = new LinkedHashMap<>();
        for (ExternalChannelFileParser.ParsedRow row : rows) {
            firstByKey.putIfAbsent(row.extKey(), row);
        }
        if (firstByKey.isEmpty()) {
            return new HashMap<>();
        }
        List<ExternalProduct> products = productMapper.selectList(Wrappers.<ExternalProduct>lambdaQuery()
                .eq(ExternalProduct::getChannelCode, template.getChannelCode())
                .in(ExternalProduct::getExternalKey, new ArrayList<>(firstByKey.keySet())));
        Map<String, ExternalProduct> productByKey = new HashMap<>();
        List<Long> productIds = new ArrayList<>();
        for (ExternalProduct product : products) {
            productByKey.put(product.getExternalKey(), product);
            productIds.add(product.getExternalProductId());
        }
        Map<Long, ExternalProductMapping> mappings = new HashMap<>();
        if (!productIds.isEmpty()) {
            for (ExternalProductMapping mapping : mappingMapper.selectList(
                    Wrappers.<ExternalProductMapping>lambdaQuery()
                            .in(ExternalProductMapping::getExternalProductId, productIds))) {
                mappings.put(mapping.getExternalProductId(), mapping);
            }
        }
        Map<String, String> suggestions = suggestSkuBatch(firstByKey.values().stream()
                .map(ExternalChannelFileParser.ParsedRow::extName).toList());
        Map<String, ExternalUnmappedProductDto> unmapped = new LinkedHashMap<>();
        for (Map.Entry<String, ExternalChannelFileParser.ParsedRow> entry : firstByKey.entrySet()) {
            ExternalProduct product = productByKey.get(entry.getKey());
            if (product != null && mappings.containsKey(product.getExternalProductId())) {
                continue;
            }
            ExternalChannelFileParser.ParsedRow row = entry.getValue();
            unmapped.put(entry.getKey(), new ExternalUnmappedProductDto(
                    product == null ? null : product.getExternalProductId(),
                    row.extKey(), row.extName(),
                    product == null ? 1 : product.getTimesSeen(),
                    suggestions.get(trimName(row.extName()))));
        }
        return unmapped;
    }

    /** 读接口（详情/列表）：PARSED 批次的映射态按当前 external_product_mapping 重算。 */
    private ExternalImportBatchDto toBatchDtoWithCurrentMapping(ExternalImportBatch b) {
        if (!ExternalImportBatch.STATUS_PARSED.equals(b.getStatus())) {
            return toBatchDto(b, null);
        }
        ExternalImportTemplate template = templateMapper.selectOne(Wrappers.<ExternalImportTemplate>lambdaQuery()
                .eq(ExternalImportTemplate::getChannelCode, b.getChannelCode()));
        return toBatchDtoWithCurrentMapping(b, template);
    }

    /** 列表页复用一个模板映射，避免每个批次逐条查模板。 */
    private ExternalImportBatchDto toBatchDtoWithCurrentMapping(ExternalImportBatch b,
                                                                 ExternalImportTemplate template) {
        if (!ExternalImportBatch.STATUS_PARSED.equals(b.getStatus())) {
            return toBatchDto(b, template);
        }
        ExternalImportTemplate resolved = template != null ? template
                : templateMapper.selectOne(Wrappers.<ExternalImportTemplate>lambdaQuery()
                        .eq(ExternalImportTemplate::getChannelCode, b.getChannelCode()));
        List<ExternalChannelFileParser.ParsedRow> rows = b.getParsedRows() == null
                ? List.of() : fromRowJson(b.getParsedRows());
        if (resolved == null || rows.isEmpty()) {
            return toBatchDto(b, resolved);
        }
        boolean stocktakePass = ExternalImportTemplate.OP_WAREHOUSE_STOCKTAKE.equals(resolved.getOpType());
        Map<String, ExternalUnmappedProductDto> unmapped = stocktakePass
                ? Map.of() : loadCurrentUnmapped(resolved, rows);
        MappingState state = computeMappingState(rows, unmapped, Map.of());
        return buildBatchDto(b, resolved, List.of(), state.rowsMapped(), state.rowsUnmapped(),
                state.unmappedProducts(), state.unresolvedPersons(), toRowDtos(rows));
    }

    /** commit 前置校验用：按键查当前映射状态（预览后可能又绑了新映射）。 */
    private boolean hasMappingNow(String channelCode, String extKey) {
        ExternalProduct product = productMapper.selectOne(Wrappers.<ExternalProduct>lambdaQuery()
                .eq(ExternalProduct::getChannelCode, channelCode)
                .eq(ExternalProduct::getExternalKey, extKey));
        return product != null && findMapping(product.getExternalProductId()).isPresent();
    }

    // ── ② 确认提交（聚合入流水）──────────────────────────────────────────────────────────────

    @Transactional
    public ExternalImportBatchDto commit(Long operatorId, Long batchId, ExternalImportCommitRequest request) {
        ExternalImportBatch batch = batchMapper.findByIdForUpdate(batchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "导入批次不存在"));
        if (!ExternalImportBatch.STATUS_PARSED.equals(batch.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该批次已提交，不可重复提交");
        }
        // MA-101：闸门原来只管「同一批次不能提交两次」，同渠道同账期的**另一份**批次全放行。
        // 而月结 flowBySku 对 (period_label, warehouse_id, op_type) 无条件 sum
        // （WarehouseMonthlyCloseService），第二份 COMMITTED 直接翻倍盘点/外调口径；
        // COMMITTED 批次又不可删（见 deleteBatch 的状态闸），错账没有补救入口。
        ExternalImportBatch committedSibling = batchMapper.selectOne(
                Wrappers.<ExternalImportBatch>lambdaQuery()
                        .eq(ExternalImportBatch::getChannelCode, batch.getChannelCode())
                        .eq(ExternalImportBatch::getPeriodLabel, batch.getPeriodLabel())
                        .eq(ExternalImportBatch::getStatus, ExternalImportBatch.STATUS_COMMITTED)
                        .ne(ExternalImportBatch::getBatchId, batchId)
                        .last("LIMIT 1"));
        if (committedSibling != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "同渠道同账期已有已提交批次 batchId=" + committedSibling.getBatchId()
                            + "（" + batch.getChannelCode() + "/" + batch.getPeriodLabel()
                            + "）；再提交会让月结数量翻倍");
        }
        ExternalImportTemplate template = requireTemplate(batch.getChannelCode());
        Map<String, String> overrides = request == null || request.personWarehouseOverrides() == null
                ? Map.of() : request.personWarehouseOverrides();

        List<ExternalChannelFileParser.ParsedRow> rows = fromRowJson(batch.getParsedRows());
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "批次解析行丢失，请重新上传");
        }
        Map<String, PersonResolution> personResolutions = resolvePersons(rows, overrides);

        // V348 盘点导入直通：SKU=extKey（本系统 skuId）校验存在即可，不走映射治理
        boolean stocktakePass = ExternalImportTemplate.OP_WAREHOUSE_STOCKTAKE.equals(template.getOpType());

        // 提交闸门：全部行商品已映射 + 人员可归仓（含覆盖）；顺带解析行→SKU
        List<String> blockers = new ArrayList<>();
        Map<String, String> skuIdByExtKey = new HashMap<>();
        if (stocktakePass) {
            for (var row : rows) {
                String skuId = row.extKey().trim();
                if (skuCatalogMapper.findById(skuId).isEmpty()) {
                    blockers.add("SKU「" + skuId + "」在本系统商品目录不存在（盘点导入按本系统 SKU 定位）");
                    continue;
                }
                skuIdByExtKey.put(row.extKey(), skuId);
                PersonResolution resolution = personResolutions.get(row.person());
                String issue = resolution == null ? "人员为空，无法归仓" : resolution.issue();
                if (issue != null) {
                    blockers.add(issue);
                }
            }
        } else {
            for (var row : rows) {
                ExternalProduct product = productMapper.selectOne(Wrappers.<ExternalProduct>lambdaQuery()
                        .eq(ExternalProduct::getChannelCode, batch.getChannelCode())
                        .eq(ExternalProduct::getExternalKey, row.extKey()));
                Optional<ExternalProductMapping> mapping = product == null
                        ? Optional.empty() : findMapping(product.getExternalProductId());
                if (mapping.isEmpty()) {
                    blockers.add("商品「" + row.extName() + "」未映射");
                    continue;
                }
                skuIdByExtKey.put(row.extKey(), mapping.get().getSkuId());
                PersonResolution resolution = personResolutions.get(row.person());
                String issue = resolution == null ? "人员为空，无法归仓" : resolution.issue();
                if (issue != null) {
                    blockers.add(issue);
                }
            }
        }
        if (!blockers.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "存在 " + blockers.size() + " 个阻断项：" + String.join("；", firstN(blockers, 8)));
        }

        // 聚合：仓×SKU（op_type 模板级）
        record Agg(String warehouseId, String skuId, int qty, Long price, LocalDate min, LocalDate max,
                   int lines, String person) {
        }
        // CONCURRENCY: 批次级 findByIdForUpdate 行锁已串行化同批次提交；聚合仅内存累加，流水一次性插入。
        Map<String, Agg> aggs = new LinkedHashMap<>();
        Map<String, String> skuNameByKey = new HashMap<>();
        for (var row : rows) {
            PersonResolution resolution = personResolutions.get(row.person());
            if (resolution == null || resolution.issue() != null || resolution.warehouseId() == null) {
                throw new IllegalStateException("人员归仓解析缺失：" + row.person());
            }
            String warehouseId = resolution.warehouseId();
            String skuId = skuIdByExtKey.get(row.extKey());
            String key = warehouseId + "\u0001" + skuId;
            Agg a = aggs.get(key);
            boolean priceConflict = a != null && a.price != null && row.unitPriceCents() != null
                    && !a.price.equals(row.unitPriceCents());
            if (a == null) {
                aggs.put(key, new Agg(warehouseId, skuId, row.qty(), row.unitPriceCents(),
                        row.happenedAt(), row.happenedAt(), 1, row.person()));
                skuNameByKey.put(row.extKey(), row.extName());
            } else {
                long mergedQty = (long) a.qty() + row.qty();
                if (mergedQty > Integer.MAX_VALUE) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "聚合数量超出可解析范围，请核对文件数量列");
                }
                aggs.put(key, new Agg(warehouseId, skuId, (int) mergedQty,
                        priceConflict ? null : (row.unitPriceCents() != null ? row.unitPriceCents() : a.price()),
                        minDate(a.min(), row.happenedAt()), maxDate(a.max(), row.happenedAt()),
                        a.lines() + 1, a.person()));
            }
        }

        // 🔴 写侧范围闸（MA-640 同族）：仓号来自**文件内容**（人员归仓），不是请求参数，
        // 所以 Controller 的注解与 check-scope-gate-coverage 都看不见它。必须在写流水之前
        // 逐仓过一遍——域受限账号提交含范围外仓的批次 ⇒ 403，一条流水都不写。
        for (Agg a : aggs.values()) {
            warehouseAdminService.requireWarehouseInScope(operatorId, a.warehouseId());
        }

        String summary = "渠道导入：" + template.getChannelName() + " " + batch.getPeriodLabel()
                + "；来源文件 " + batch.getFileName();
        int qtyTotal = 0;
        List<String> warehouses = new ArrayList<>();
        for (Map.Entry<String, Agg> e : aggs.entrySet()) {
            Agg a = e.getValue();
            ExternalChannelFlow flow = new ExternalChannelFlow();
            flow.setBatchId(batch.getBatchId());
            flow.setChannelCode(batch.getChannelCode());
            flow.setPeriodLabel(batch.getPeriodLabel());
            flow.setWarehouseId(a.warehouseId());
            flow.setPersonName(a.person());
            flow.setSkuId(a.skuId());
            flow.setOpType(template.getOpType());
            flow.setQty(a.qty());
            flow.setUnitPriceCents(a.price());
            flow.setHappenedMin(a.min());
            flow.setHappenedMax(a.max());
            flow.setRowCount(a.lines());
            flow.setRemark(summary);
            flow.setCreatedAt(Instant.now());
            flowMapper.insert(flow);
            qtyTotal += a.qty();
            if (!warehouses.contains(a.warehouseId())) {
                warehouses.add(a.warehouseId());
            }
        }

        batch.setStatus(ExternalImportBatch.STATUS_COMMITTED);
        batch.setCommittedAt(Instant.now());
        Map<String, Object> commitSummary = new LinkedHashMap<>();
        commitSummary.put("flows", aggs.size());
        commitSummary.put("qtyTotal", qtyTotal);
        commitSummary.put("warehouses", warehouses);
        batch.setCommitSummary(toJson(commitSummary));
        batchMapper.updateById(batch);

        auditService.appendLog(operatorId, "EXTERNAL_IMPORT_COMMIT", "EXTERNAL_IMPORT_BATCH",
                String.valueOf(batch.getBatchId()),
                summary + "；聚合 " + aggs.size() + " 条流水，共 " + qtyTotal + " 件");
        return toBatchDto(batch, template);
    }

    // ── 批次查询/删除 ────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResult<ExternalImportBatchDto> listBatches(String channelCode, String periodLabel,
                                                          int page, int size) {
        Page<ExternalImportBatch> p = batchMapper.selectPage(
                new Page<>(Math.max(page, 0) + 1L, Math.min(Math.max(size, 1), 100)),
                Wrappers.<ExternalImportBatch>lambdaQuery()
                        .eq(channelCode != null && !channelCode.isBlank(),
                                ExternalImportBatch::getChannelCode, channelCode)
                        .eq(periodLabel != null && !periodLabel.isBlank(),
                                ExternalImportBatch::getPeriodLabel, periodLabel)
                        .orderByDesc(ExternalImportBatch::getBatchId));
        Map<String, ExternalImportTemplate> templateByChannel = new HashMap<>();
        for (ExternalImportTemplate t : templateMapper.selectList(Wrappers.<ExternalImportTemplate>lambdaQuery())) {
            templateByChannel.put(t.getChannelCode(), t);
        }
        List<ExternalImportBatchDto> items = p.getRecords().stream()
                .map(b -> toBatchDtoWithCurrentMapping(b, templateByChannel.get(b.getChannelCode())))
                .toList();
        return new PageResult<>(items, page, size, p.getTotal());
    }

    @Transactional(readOnly = true)
    public ExternalImportBatchDto getBatch(Long batchId) {
        ExternalImportBatch batch = requireBatch(batchId);
        return toBatchDtoWithCurrentMapping(batch);
    }

    @Transactional
    public void deleteBatch(Long operatorId, Long batchId) {
        ExternalImportBatch batch = requireBatch(batchId);
        if (!ExternalImportBatch.STATUS_PARSED.equals(batch.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已提交批次不可删除");
        }
        batchMapper.deleteById(batchId);
        auditService.appendLog(operatorId, "EXTERNAL_IMPORT_BATCH_DELETE", "EXTERNAL_IMPORT_BATCH",
                String.valueOf(batchId), batch.getChannelCode() + " " + batch.getPeriodLabel()
                        + " " + batch.getFileName());
    }

    // ── 外部商品与映射治理 ───────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResult<ExternalProductDto> listProducts(String channelCode, Boolean mapped,
                                                       String keyword, int page, int size) {
        Page<ExternalProduct> p = productMapper.selectPage(
                new Page<>(Math.max(page, 0) + 1L, Math.min(Math.max(size, 1), 200)),
                Wrappers.<ExternalProduct>lambdaQuery()
                        .eq(channelCode != null && !channelCode.isBlank(),
                                ExternalProduct::getChannelCode, channelCode)
                        .and(keyword != null && !keyword.isBlank(), w -> w
                                .like(ExternalProduct::getExternalName, keyword.trim())
                                .or().like(ExternalProduct::getExternalKey, keyword.trim()))
                        .orderByDesc(ExternalProduct::getLastSeenAt));
        List<ExternalProductDto> items = p.getRecords().stream()
                .map(this::toProductDto)
                .filter(d -> mapped == null || (mapped && d.mappedSkuId() != null)
                        || (!mapped && d.mappedSkuId() == null))
                .toList();
        return new PageResult<>(items, page, size, p.getTotal());
    }

    @Transactional
    public ExternalProductDto bindMapping(Long operatorId, Long externalProductId,
                                          String skuId, String note) {
        ExternalProduct product = requireProduct(externalProductId);
        if (skuId == null || skuId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择本系统 SKU");
        }
        SkuCatalog sku = skuCatalogMapper.findById(skuId.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "SKU 不存在：" + skuId));
        ExternalProductMapping mapping = findMapping(externalProductId).orElseGet(ExternalProductMapping::new);
        boolean isNew = mapping.getMappingId() == null;
        mapping.setExternalProductId(externalProductId);
        mapping.setSkuId(sku.getSkuId());
        mapping.setBoundBy(operatorId);
        mapping.setBoundAt(Instant.now());
        mapping.setNote(note == null || note.isBlank() ? null : note.trim());
        if (isNew) {
            mappingMapper.insert(mapping);
        } else {
            mappingMapper.updateById(mapping);
        }
        auditService.appendLog(operatorId, isNew ? "EXTERNAL_MAPPING_BIND" : "EXTERNAL_MAPPING_REBIND",
                "EXTERNAL_PRODUCT", String.valueOf(externalProductId),
                product.getExternalName() + " → " + sku.getSkuId());
        return toProductDto(product);
    }

    @Transactional
    public ExternalProductDto unbindMapping(Long operatorId, Long externalProductId) {
        ExternalProduct product = requireProduct(externalProductId);
        ExternalProductMapping mapping = findMapping(externalProductId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "该商品未绑定映射"));
        mappingMapper.deleteById(mapping.getMappingId());
        auditService.appendLog(operatorId, "EXTERNAL_MAPPING_UNBIND", "EXTERNAL_PRODUCT",
                String.valueOf(externalProductId), product.getExternalName());
        return toProductDto(product);
    }

    // ── 渠道流水（月结取数源预览）────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ExternalChannelFlowDto> listFlows(String periodLabel, String warehouseId, String opType) {
        return flowMapper.selectList(Wrappers.<ExternalChannelFlow>lambdaQuery()
                        .eq(periodLabel != null && !periodLabel.isBlank(),
                                ExternalChannelFlow::getPeriodLabel, periodLabel)
                        .eq(warehouseId != null && !warehouseId.isBlank(),
                                ExternalChannelFlow::getWarehouseId, warehouseId)
                        .eq(opType != null && !opType.isBlank(), ExternalChannelFlow::getOpType, opType)
                        .orderByDesc(ExternalChannelFlow::getFlowId))
                .stream().map(this::toFlowDto).toList();
    }

    /**
     * 渠道流水（按仓集合下推）。{@code warehouseIds=null} = 不限；空集 = 零范围，直接空列表不查库。
     *
     * <p>MA-640（2026-12-12）：域受限账号的「全部仓库」按范围下推，判据与
     * {@code OpsWarehouseAdminService#pushdownWarehouseIds} 同源，不另写第二套范围逻辑。
     */
    @Transactional(readOnly = true)
    public List<ExternalChannelFlowDto> listFlowsInScope(String periodLabel,
                                                         java.util.Collection<String> warehouseIds,
                                                         String opType) {
        if (warehouseIds != null && warehouseIds.isEmpty()) {
            return List.of();
        }
        return flowMapper.selectList(Wrappers.<ExternalChannelFlow>lambdaQuery()
                        .eq(periodLabel != null && !periodLabel.isBlank(),
                                ExternalChannelFlow::getPeriodLabel, periodLabel)
                        .in(warehouseIds != null, ExternalChannelFlow::getWarehouseId, warehouseIds)
                        .eq(opType != null && !opType.isBlank(), ExternalChannelFlow::getOpType, opType)
                        .orderByDesc(ExternalChannelFlow::getFlowId))
                .stream().map(this::toFlowDto).toList();
    }

    // ── 组装 ────────────────────────────────────────────────────────────────────────────────

    private ExternalImportTemplateDto toTemplateDto(ExternalImportTemplate t) {
        return new ExternalImportTemplateDto(t.getTemplateId(), t.getChannelCode(), t.getChannelName(),
                t.getFileType(), t.getSheetStrategy(), t.getQtySemantics(), t.getKeyField(),
                t.getPersonSource(), t.getOpType(), fromJsonMap(t.getColumnMap()),
                t.getDefaultWarehouseId(), t.isEnabled(), t.getRemark(), t.getUpdatedAt());
    }

    private ExternalImportBatchDto toBatchDto(ExternalImportBatch b, ExternalImportTemplate template) {
        return toBatchDto(b, template, List.of());
    }

    private ExternalImportBatchDto toBatchDto(ExternalImportBatch b, ExternalImportTemplate template,
                                              List<String> errors) {
        List<ExternalUnmappedProductDto> unmapped = b.getUnmappedProducts() == null ? List.of()
                : fromJson(b.getUnmappedProducts(), new TypeReference<List<ExternalUnmappedProductDto>>() { });
        List<String> unresolved = b.getUnresolvedPersons() == null ? List.of()
                : fromJson(b.getUnresolvedPersons(), new TypeReference<List<String>>() { });
        List<ExternalParsedRowDto> rows = b.getParsedRows() == null ? List.of()
                : fromJson(b.getParsedRows(), new TypeReference<List<ExternalParsedRowDto>>() { });
        return buildBatchDto(b, template, errors, b.getRowsMapped(), b.getRowsUnmapped(),
                unmapped, unresolved, rows);
    }

    private ExternalImportBatchDto buildBatchDto(ExternalImportBatch b, ExternalImportTemplate template,
                                                 List<String> errors, int rowsMapped, int rowsUnmapped,
                                                 List<ExternalUnmappedProductDto> unmapped,
                                                 List<String> unresolved, List<ExternalParsedRowDto> rows) {
        String channelName = template != null ? template.getChannelName() : b.getChannelCode();
        if (template == null) {
            ExternalImportTemplate t = templateMapper.selectOne(Wrappers.<ExternalImportTemplate>lambdaQuery()
                    .eq(ExternalImportTemplate::getChannelCode, b.getChannelCode()));
            channelName = t != null ? t.getChannelName() : b.getChannelCode();
        }
        Map<String, Object> summary = b.getCommitSummary() == null ? null
                : fromJson(b.getCommitSummary(), new TypeReference<Map<String, Object>>() { });
        return new ExternalImportBatchDto(b.getBatchId(), b.getChannelCode(), channelName,
                b.getPeriodLabel(), b.getFileName(), b.getPersonOverride(), b.getStatus(),
                b.getRowsTotal(), rowsMapped, rowsUnmapped, unmapped, unresolved, rows,
                summary, operatorName(b.getUploadedBy()), b.getUploadedAt(), b.getCommittedAt(),
                errors == null ? List.of() : errors);
    }

    private String operatorName(Long userId) {
        if (userId == null) {
            return null;
        }
        return userInfoMapper.findById(userId)
                .map(u -> u.getName() != null && !u.getName().isBlank()
                        ? u.getName() : u.getPhoneNumber()).orElse("账号 " + userId);
    }

    private ExternalProductDto toProductDto(ExternalProduct p) {
        Optional<ExternalProductMapping> mapping = findMapping(p.getExternalProductId());
        String skuId = mapping.map(ExternalProductMapping::getSkuId).orElse(null);
        String skuName = null;
        if (skuId != null) {
            skuName = skuCatalogMapper.findById(skuId).map(SkuCatalog::getSkuName).orElse(skuId);
        }
        return new ExternalProductDto(p.getExternalProductId(), p.getChannelCode(), p.getExternalKey(),
                p.getExternalName(), p.getBrand(), p.getSpec(), p.getUnitPriceCents(), p.getTimesSeen(),
                p.getLastSeenAt(), skuId, skuName);
    }

    private ExternalChannelFlowDto toFlowDto(ExternalChannelFlow f) {
        return new ExternalChannelFlowDto(f.getFlowId(), f.getBatchId(), f.getChannelCode(),
                f.getPeriodLabel(), f.getWarehouseId(), f.getPersonName(), f.getSkuId(), f.getOpType(),
                f.getQty(), f.getUnitPriceCents(), f.getHappenedMin(), f.getHappenedMax(),
                f.getRowCount(), f.getRemark(), f.getCreatedAt());
    }

    private List<ExternalParsedRowDto> toRowDtos(List<ExternalChannelFileParser.ParsedRow> rows) {
        return rows.stream()
                .map(r -> new ExternalParsedRowDto(r.person(), r.extKey(), r.extName(), r.qty(),
                        r.unitPriceCents(), r.happenedAt() == null ? null : r.happenedAt().toString(),
                        r.srcLine()))
                .toList();
    }

    private List<ExternalChannelFileParser.ParsedRow> fromRowJson(String json) {
        List<ExternalParsedRowDto> dtos = fromJson(json, new TypeReference<List<ExternalParsedRowDto>>() { });
        return dtos.stream()
                .map(d -> new ExternalChannelFileParser.ParsedRow(d.person(), d.extKey(), d.extName(),
                        null, null, d.unitPriceCents(), d.qty(),
                        d.happenedAt() == null ? null : LocalDate.parse(d.happenedAt()), d.srcLine()))
                .toList();
    }

    private ExternalImportTemplate requireTemplate(String channelCode) {
        ExternalImportTemplate t = templateMapper.selectOne(Wrappers.<ExternalImportTemplate>lambdaQuery()
                .eq(ExternalImportTemplate::getChannelCode, channelCode));
        if (t == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知渠道：" + channelCode);
        }
        if (!t.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "渠道「" + t.getChannelName() + "」已停用");
        }
        return t;
    }

    private ExternalImportBatch requireBatch(Long batchId) {
        ExternalImportBatch b = batchMapper.selectById(batchId);
        if (b == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "批次不存在");
        }
        return b;
    }

    private ExternalProduct requireProduct(Long externalProductId) {
        ExternalProduct p = productMapper.selectById(externalProductId);
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "外部商品不存在");
        }
        return p;
    }

    /** 上传文件名净化（第19轮C面）：去路径段/控制字符、封顶 200 字，防超长落库 500 与审计日志注入。 */
    static String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "upload";
        }
        String name = fileName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? "upload" : cleaned.substring(0, Math.min(cleaned.length(), 200));
    }

    /** 账期标签=结束月（yyyyMM）；容错 yyyy-MM。26~25 账期口径由月结侧解释。 */
    static String normalizePeriod(String raw) {
        if (raw == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写账期（所属月份，如 202609）");
        }
        String v = raw.trim().replace("-", "");
        if (!v.matches("20\\d{2}(0[1-9]|1[0-2])")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账期格式应为 yyyyMM（如 202609），收到：" + raw);
        }
        return v;
    }

    private static LocalDate minDate(LocalDate a, LocalDate b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isBefore(b) ? a : b;
    }

    private static LocalDate maxDate(LocalDate a, LocalDate b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isAfter(b) ? a : b;
    }

    private static List<String> firstN(List<String> list, int n) {
        return list.size() <= n ? list : list.subList(0, n);
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    private <T> T fromJson(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 反序列化失败", e);
        }
    }

    private Map<String, String> fromJsonMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, String>>() { });
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private List<String> fromJsonList(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() { });
        } catch (Exception e) {
            return List.of();
        }
    }
}
