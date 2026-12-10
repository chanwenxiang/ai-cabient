package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.DictDtos;
import com.aicabinet.trade.domain.SysDictData;
import com.aicabinet.trade.domain.SysDictType;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.aicabinet.trade.mapper.SysDictDataMapper;
import com.aicabinet.trade.mapper.SysDictTypeMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class SysDictService {
    private static final String PERM_OPS_DICT_LIST = "ops:dict:list";
    private static final String PERM_OPS_DICT_EDIT = "ops:dict:edit";
    private static final String PERM_OPS_DICT_IMPORT = "ops:dict:import";


    private final SysDictTypeMapper typeRepository;
    private final SysDictDataMapper dataRepository;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;

    public SysDictService(SysDictTypeMapper typeRepository,
                          SysDictDataMapper dataRepository,
                          PermissionService permissionService,
                          AdminAuditService auditService,
                          DistributedLockService distributedLockService) {
        this.typeRepository = typeRepository;
        this.dataRepository = dataRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
    }

    public List<DictDtos.DictTypeDto> listTypes(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_LIST);
        return typeRepository.findAllByOrderBySortOrderAscDictTypeAsc().stream()
                .map(t -> new DictDtos.DictTypeDto(
                        t.getDictType(),
                        t.getDictName(),
                        t.getStatus(),
                        t.getRemark(),
                        t.getSortOrder(),
                        (int) dataRepository.countByDictType(t.getDictType()),
                        t.getUpdatedAt()
                ))
                .toList();
    }

    public List<DictDtos.DictDataDto> listItems(Long operatorId, String dictType) {
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_LIST);
        requireType(dictType);
        return dataRepository.findByDictTypeOrderBySortOrderAscDictValueAsc(dictType).stream()
                .map(this::toDataDto)
                .toList();
    }

    public DictDtos.DictRuntimeDto runtimeMap(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_LIST);
        return buildActiveRuntimeMap();
    }

    /** Labels for any authenticated client (consumer / merchant / admin). Display only — not capability flags. */
    public DictDtos.DictRuntimeDto runtimeMapForAuthenticatedUser() {
        return buildActiveRuntimeMap();
    }

  public static final String DEVICE_FAULT_ISSUE = "device_fault_issue";

  public static final String ORG_NODE_TYPE = "org_node_type";

  public static final String DEVICE_SCENE_TYPE = "device_scene_type";

    /**
     * 字典驱动的业务值白名单（V404 场景字典后台可配）：字典有 ACTIVE 项时以字典为准（新值可配、
     * 停用项拒新写入）；字典无任何 ACTIVE 项时回落调用方给的内置集（fail-safe：不因配置缺失
     * 瘫痪业务，也**不**放开任意值）。与 {@link #isActiveDictValue}+{@link #hasActiveItems} 的
     * 两段式等价，合并成一次语义供白名单场景使用。
     */
    @Transactional(readOnly = true)
    public boolean isKnownDictValue(String dictType, String value, java.util.Set<String> builtinFallback) {
        if (value == null || value.isBlank()) {
            return false;
        }
        if (hasActiveItems(dictType)) {
            return isActiveDictValue(dictType, value);
        }
        return builtinFallback != null && builtinFallback.contains(value.trim());
    }

    /** 展示用：含已停用项，便于历史数据仍显示运营配置过的中文。 */
    @Transactional(readOnly = true)
    public String labelOf(String dictType, String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback != null ? fallback : "暂无";
        }
        String type = dictType.trim().toLowerCase();
        String key = value.trim().toUpperCase();
        return dataRepository.findByDictTypeAndDictValue(type, key)
                .map(SysDictData::getDictLabel)
                .filter(label -> label != null && !label.isBlank())
                .orElse(fallback != null ? fallback : key);
    }

    @Transactional(readOnly = true)
    public boolean isActiveDictValue(String dictType, String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String type = dictType.trim().toLowerCase();
        String key = value.trim().toUpperCase();
        return dataRepository.findByDictTypeAndDictValue(type, key)
                .filter(row -> CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(row.getStatus()))
                .isPresent();
    }

    /**
     * 批量取某字典类型的 value→label 全映射（含停用项，展示口径与 {@link #labelOf} 一致）。
     * 用途：列表接口的逐行翻译 —— 一次查库建映射，避免 N 行 × 逐条 {@code labelOf} 放大成 N 次查库。
     */
    @Transactional(readOnly = true)
    public Map<String, String> labelMapOf(String dictType) {
        if (dictType == null || dictType.isBlank()) {
            return new java.util.HashMap<>();
        }
        String type = dictType.trim().toLowerCase();
        Map<String, String> map = new LinkedHashMap<>();
        for (SysDictData row : dataRepository.findByDictTypeOrderBySortOrderAscDictValueAsc(type)) {
            if (row.getDictValue() != null && row.getDictLabel() != null && !row.getDictLabel().isBlank()) {
                map.putIfAbsent(row.getDictValue(), row.getDictLabel());
            }
        }
        return map;
    }

    /**
     * 字典类型是否已初始化（存在任意 ACTIVE 项）。
     * 用途：业务侧做字典白名单校验时，若字典尚未 seed（迁移缺失/被清空）应降级放行，
     * 避免「配置缺失」升级成「整个业务不可用」。
     */
    @Transactional(readOnly = true)
    public boolean hasActiveItems(String dictType) {
        if (dictType == null || dictType.isBlank()) {
            return false;
        }
        String type = dictType.trim().toLowerCase();
        return dataRepository.findByDictTypeOrderBySortOrderAscDictValueAsc(type).stream()
                .anyMatch(row -> CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(row.getStatus()));
    }

    private DictDtos.DictRuntimeDto buildActiveRuntimeMap() {
        Map<String, List<DictDtos.DictDataDto>> map = new LinkedHashMap<>();
        for (SysDictData row : dataRepository.findByStatusOrderByDictTypeAscSortOrderAsc(CabinetConstants.PROMOTION_STATUS_ACTIVE)) {
            map.computeIfAbsent(row.getDictType(), k -> new ArrayList<>()).add(toDataDto(row));
        }
        return new DictDtos.DictRuntimeDto(map);
    }

    @Transactional
    public DictDtos.DictTypeDto upsertType(Long operatorId, DictDtos.DictTypeUpsertRequest req) {
        // 批次 Q：CSV 导入按行走这里，只持 ops:dict:import 的角色此前必 403（前端 importPerm 已把按钮给他）
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DICT_EDIT, PERM_OPS_DICT_IMPORT);
        String type = requireText(req.dictType(), "字典类型").trim().toLowerCase();
        return runWithDictTypeLock(type, () -> doUpsertType(operatorId, req, type));
    }

    private DictDtos.DictTypeDto doUpsertType(Long operatorId, DictDtos.DictTypeUpsertRequest req, String type) {
        String name = requireText(req.dictName(), "字典名称").trim();
        SysDictType entity = typeRepository.findByIdForUpdate(type).orElseGet(SysDictType::new);
        boolean created = entity.getDictType() == null;
        entity.setDictType(type);
        entity.setDictName(name);
        entity.setStatus(normalizeStatus(req.status()));
        entity.setRemark(blankToNull(req.remark()));
        if (req.sortOrder() != null) {
            entity.setSortOrder(req.sortOrder());
        }
        typeRepository.save(entity);
        // R16-MA-175 家族：remark 清空后 updateById 跳 null ⇒ 旧值残留。
        if (entity.getRemark() == null && !created) {
            typeRepository.update(null, Wrappers.<SysDictType>lambdaUpdate()
                    .eq(SysDictType::getDictType, entity.getDictType())
                    .set(SysDictType::getRemark, null));
        }
        auditService.appendLog(operatorId, created ? "DICT_TYPE_CREATE" : "DICT_TYPE_UPDATE",
                "DICT_TYPE", type, name);
        return new DictDtos.DictTypeDto(
                entity.getDictType(), entity.getDictName(), entity.getStatus(), entity.getRemark(),
                entity.getSortOrder(), (int) dataRepository.countByDictType(type), entity.getUpdatedAt()
        );
    }

    @Transactional
    public DictDtos.DictDataDto upsertItem(Long operatorId, String dictType, Long dictDataId,
                                           DictDtos.DictDataUpsertRequest req) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DICT_EDIT, PERM_OPS_DICT_IMPORT);
        String type = dictType.trim().toLowerCase();
        return runWithDictTypeLock(type, () -> doUpsertItem(operatorId, type, dictDataId, req));
    }

    private DictDtos.DictDataDto doUpsertItem(Long operatorId, String dictType, Long dictDataId,
                                              DictDtos.DictDataUpsertRequest req) {
        requireType(dictType);
        String value = requireText(req.dictValue(), "字典值").trim().toUpperCase();
        String label = requireText(req.dictLabel(), "字典标签").trim();
        SysDictData entity;
        if (dictDataId != null) {
            entity = dataRepository.findByIdForUpdate(dictDataId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "字典项不存在"));
            if (!dictType.equals(entity.getDictType())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "字典类型不匹配");
            }
        } else {
            entity = dataRepository.findByDictTypeAndDictValueForUpdate(dictType, value).orElseGet(SysDictData::new);
            entity.setDictType(dictType);
        }
        boolean created = entity.getDictDataId() == null;
        dataRepository.findByDictTypeAndDictValue(dictType, value).ifPresent(existing -> {
            if (entity.getDictDataId() == null || !existing.getDictDataId().equals(entity.getDictDataId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "字典值已存在");
            }
        });
        entity.setDictValue(value);
        entity.setDictLabel(label);
        entity.setStatus(normalizeStatus(req.status()));
        entity.setRemark(blankToNull(req.remark()));
        if (req.sortOrder() != null) {
            entity.setSortOrder(req.sortOrder());
        }
        dataRepository.save(entity);
        // R16-MA-175 家族：remark 清空后 updateById 跳 null ⇒ 旧值残留。
        if (entity.getRemark() == null && !created) {
            dataRepository.update(null, Wrappers.<SysDictData>lambdaUpdate()
                    .eq(SysDictData::getDictType, entity.getDictType())
                    .eq(SysDictData::getDictValue, entity.getDictValue())
                    .set(SysDictData::getRemark, null));
        }
        auditService.appendLog(operatorId, created ? "DICT_DATA_CREATE" : "DICT_DATA_UPDATE",
                "DICT_DATA", dictType + ":" + value, label);
        return toDataDto(entity);
    }

    @Transactional
    public void deleteItem(Long operatorId, Long dictDataId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_EDIT);
        runWithDictDataIdLock(dictDataId, () -> {
            SysDictData entity = dataRepository.findByIdForUpdate(dictDataId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "字典项不存在"));
            dataRepository.delete(entity);
            auditService.appendLog(operatorId, "DICT_DATA_DELETE", "DICT_DATA",
                    entity.getDictType() + ":" + entity.getDictValue(), entity.getDictLabel());
            return null;
        });
    }

    /** 删除字典类型及其全部字典项。 */
    @Transactional
    public void deleteType(Long operatorId, String dictType) {
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_EDIT);
        String type = requireText(dictType, "字典类型").trim();
        // MA-079：内置类型（org_node_type 等）是代码侧白名单权威来源，硬删后 fail-open 放行任意值
        if (SysDictBootstrap.isBuiltinDictType(type)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "代码内置字典类型不可删除：" + type);
        }
        runWithDictTypeLock(type, () -> {
            SysDictType entity = typeRepository.findByIdForUpdate(type)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "字典类型不存在"));
            long itemCount = dataRepository.countByDictType(type);
            dataRepository.deleteByDictType(type);
            typeRepository.deleteById(type);
            auditService.appendLog(operatorId, "DICT_TYPE_DELETE", "DICT_TYPE", type,
                    entity.getDictName() + "（含 " + itemCount + " 项）");
            return null;
        });
    }

    static String dictTypeLockKey(String dictType) {
        return "dict:type:" + dictType.trim().toLowerCase();
    }

    static String dictDataIdLockKey(Long dictDataId) {
        return "dict:data:" + dictDataId;
    }

    private <T> T runWithDictTypeLock(String dictType, java.util.function.Supplier<T> action) {
        String key = dictTypeLockKey(dictType);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "字典处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private <T> T runWithDictDataIdLock(Long dictDataId, java.util.function.Supplier<T> action) {
        String key = dictDataIdLockKey(dictDataId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "字典项处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private SysDictType requireType(String dictType) {
        return typeRepository.findById(dictType)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "字典类型不存在"));
    }

    private DictDtos.DictDataDto toDataDto(SysDictData row) {
        return new DictDtos.DictDataDto(
                row.getDictDataId(),
                row.getDictType(),
                row.getDictValue(),
                row.getDictLabel(),
                row.getSortOrder(),
                row.getStatus(),
                row.getRemark()
        );
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return CabinetConstants.PROMOTION_STATUS_ACTIVE;
        }
        return "INACTIVE".equalsIgnoreCase(status) ? "INACTIVE" : CabinetConstants.PROMOTION_STATUS_ACTIVE;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + "不能为空");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
