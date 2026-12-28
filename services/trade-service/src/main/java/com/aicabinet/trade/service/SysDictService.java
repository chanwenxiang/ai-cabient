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
        String type = normalizeDictType(dictType);
        requireType(type);
        return dataRepository.findByDictTypeOrderBySortOrderAscDictValueAsc(type).stream()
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
        // 类型已停用时其下项一律不算启用（此前只看项状态，停用类型是假停用）
        if (!isTypeActive(type)) {
            return false;
        }
        return dataRepository.findByDictTypeAndDictValue(type, key)
                .filter(row -> CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(row.getStatus()))
                .isPresent();
    }

    private boolean isTypeActive(String dictType) {
        return typeRepository.findById(dictType)
                .map(t -> CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(t.getStatus()))
                .orElse(false);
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
        if (!isTypeActive(type)) {
            return false;
        }
        return dataRepository.findByDictTypeOrderBySortOrderAscDictValueAsc(type).stream()
                .anyMatch(row -> CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(row.getStatus()));
    }

    private DictDtos.DictRuntimeDto buildActiveRuntimeMap() {
        // 已停用的字典类型整类不下发运行时（此前只按项状态过滤，停用类型仍全量下发=假停用）
        java.util.Set<String> inactiveTypes = new java.util.HashSet<>();
        for (SysDictType t : typeRepository.findAllByOrderBySortOrderAscDictTypeAsc()) {
            if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(t.getStatus())) {
                inactiveTypes.add(t.getDictType());
            }
        }
        Map<String, List<DictDtos.DictDataDto>> map = new LinkedHashMap<>();
        for (SysDictData row : dataRepository.findByStatusOrderByDictTypeAscSortOrderAsc(CabinetConstants.PROMOTION_STATUS_ACTIVE)) {
            if (inactiveTypes.contains(row.getDictType())) {
                continue;
            }
            map.computeIfAbsent(row.getDictType(), k -> new ArrayList<>()).add(toDataDto(row));
        }
        return new DictDtos.DictRuntimeDto(map);
    }

    @Transactional
    public DictDtos.DictTypeDto upsertType(Long operatorId, DictDtos.DictTypeUpsertRequest req) {
        // 字典项 CSV 导入只走 upsertItem，从不建/改类型；只持 import 的角色不得借此
        // 改名/停用任意字典类型（此前 edit/import 并受=导入权限可停用整类字典）。
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_EDIT);
        String type = normalizeDictType(req.dictType());
        return runWithDictTypeLock(type, () -> doUpsertType(operatorId, req, type));
    }

    private DictDtos.DictTypeDto doUpsertType(Long operatorId, DictDtos.DictTypeUpsertRequest req, String type) {
        String name = requireText(req.dictName(), "字典名称").trim();
        requireMaxLength(name, 128, "字典名称");
        requireMaxLength(req.remark(), 256, "备注");
        validateSortOrder(req.sortOrder());
        SysDictType entity = typeRepository.findByIdForUpdate(type).orElseGet(SysDictType::new);
        boolean created = entity.getDictType() == null;
        if (created) {
            requireDictTypeFormat(type);
        }
        entity.setDictType(type);
        entity.setDictName(name);
        entity.setStatus(normalizeStatus(req.status(), created ? null : entity.getStatus()));
        // remark=null 表示不改（导入等不带备注的调用不得清掉原备注）；空串表示清空
        if (req.remark() != null) {
            entity.setRemark(blankToNull(req.remark()));
        }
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
                "DICT_TYPE", type, name + "（状态=" + entity.getStatus() + "）");
        return new DictDtos.DictTypeDto(
                entity.getDictType(), entity.getDictName(), entity.getStatus(), entity.getRemark(),
                entity.getSortOrder(), (int) dataRepository.countByDictType(type), entity.getUpdatedAt()
        );
    }

    @Transactional
    public DictDtos.DictDataDto upsertItem(Long operatorId, String dictType, Long dictDataId,
                                           DictDtos.DictDataUpsertRequest req) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DICT_EDIT, PERM_OPS_DICT_IMPORT);
        String type = normalizeDictType(dictType);
        return runWithDictTypeLock(type, () -> doUpsertItem(operatorId, type, dictDataId, req));
    }

    private DictDtos.DictDataDto doUpsertItem(Long operatorId, String dictType, Long dictDataId,
                                              DictDtos.DictDataUpsertRequest req) {
        requireType(dictType);
        String value = requireText(req.dictValue(), "字典值").trim().toUpperCase();
        String label = requireText(req.dictLabel(), "字典标签").trim();
        requireMaxLength(value, 64, "字典值");
        requireMaxLength(label, 128, "字典标签");
        requireMaxLength(req.remark(), 256, "备注");
        validateSortOrder(req.sortOrder());
        SysDictData entity;
        if (dictDataId != null) {
            entity = dataRepository.findByIdForUpdate(dictDataId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "字典项不存在"));
            if (!dictType.equals(entity.getDictType())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "字典类型不匹配");
            }
            // 字典值是业务数据引用的枚举码，改值等于让历史数据失去标签/白名单匹配；
            // 前端编辑已禁用该字段，后端同口径拒绝（确需新值请新增项并停用旧项）。
            if (!value.equals(entity.getDictValue())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "字典值不可修改（当前 " + entity.getDictValue() + "）；请新增字典项并停用旧项");
            }
        } else {
            entity = dataRepository.findByDictTypeAndDictValueForUpdate(dictType, value).orElseGet(SysDictData::new);
            entity.setDictType(dictType);
        }
        boolean created = entity.getDictDataId() == null;
        if (created && !value.matches("[A-Z0-9][A-Z0-9_.-]*")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "字典值须为英文枚举码（大写字母/数字/下划线/连字符/点）：" + value);
        }
        dataRepository.findByDictTypeAndDictValue(dictType, value).ifPresent(existing -> {
            if (entity.getDictDataId() == null || !existing.getDictDataId().equals(entity.getDictDataId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "字典值已存在");
            }
        });
        entity.setDictValue(value);
        entity.setDictLabel(label);
        entity.setStatus(normalizeStatus(req.status(), created ? null : entity.getStatus()));
        if (req.remark() != null) {
            entity.setRemark(blankToNull(req.remark()));
        }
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
                "DICT_DATA", dictType + ":" + value, label + "（状态=" + entity.getStatus() + "）");
        return toDataDto(entity);
    }

    @Transactional
    public void deleteItem(Long operatorId, Long dictDataId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DICT_EDIT);
        runWithDictDataIdLock(dictDataId, () -> {
            SysDictData entity = dataRepository.findByIdForUpdate(dictDataId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "字典项不存在"));
            if (SysDictBootstrap.isBuiltinDictItem(entity.getDictType(), entity.getDictValue())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "代码内置字典项不可删除，请改停用："
                                + entity.getDictType() + ":" + entity.getDictValue());
            }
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
        String type = normalizeDictType(dictType);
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

    /** 空状态：新建默认启用，存量保持原状态（导入漏填不得把已停用项悄悄重新启用）；非法值拒绝而非按启用。 */
    static String normalizeStatus(String status, String existingStatus) {
        if (status == null || status.isBlank()) {
            return existingStatus == null || existingStatus.isBlank()
                    ? CabinetConstants.PROMOTION_STATUS_ACTIVE : existingStatus;
        }
        String v = status.trim().toUpperCase();
        if (!v.equals(CabinetConstants.PROMOTION_STATUS_ACTIVE) && !v.equals("INACTIVE")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "状态只能是 ACTIVE（启用）或 INACTIVE（停用）：" + status);
        }
        return v;
    }

    private static String normalizeDictType(String dictType) {
        return requireText(dictType, "字典类型").trim().toLowerCase();
    }

    private static void requireDictTypeFormat(String type) {
        if (!type.matches("[a-z][a-z0-9_]{0,63}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "字典类型须为小写英文编码（字母开头，字母/数字/下划线，最长64）：" + type);
        }
    }

    private static void requireMaxLength(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    field + "过长（最多" + max + "字）");
        }
    }

    private static void validateSortOrder(Integer sortOrder) {
        if (sortOrder != null && (sortOrder < 0 || sortOrder > 100000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "排序须在0到100000之间");
        }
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
