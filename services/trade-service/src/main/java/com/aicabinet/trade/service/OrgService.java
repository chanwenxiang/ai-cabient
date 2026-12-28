package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrgNodeDto;
import com.aicabinet.common.dto.UpsertOrgNodeRequest;
import com.aicabinet.trade.domain.OpsDeviceOrg;
import com.aicabinet.trade.domain.OpsOrgNode;
import com.aicabinet.trade.mapper.OpsDeviceOrgMapper;
import com.aicabinet.trade.mapper.OpsOrgNodeMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 组织架构：总部/区域/分公司组织树，设备按节点归属，支撑点位管理。
 */
@Service
public class OrgService {
    private static final String PERM_OPS_DEVICE_EDIT = "ops:device:edit";
    private static final String ORG_NODE = "ORG_NODE";
    private static final String LITERAL = "组织不存在";
    private static final String NAME = "name=";
    private static final String DEFAULT_NODE_TYPE = "BRANCH";

    private final OpsOrgNodeMapper nodeRepository;
    private final OpsDeviceOrgMapper deviceOrgRepository;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final SysDictService sysDictService;
    /** 设备存在性 + 数据范围（setter 注入，存量构造器不变；Spring 必注入）。 */
    private com.aicabinet.trade.mapper.DeviceInfoMapper deviceRepository;
    private MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeviceRepository(com.aicabinet.trade.mapper.DeviceInfoMapper deviceRepository) {
        this.deviceRepository = deviceRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantScopeService(MerchantScopeService merchantScopeService) {
        this.merchantScopeService = merchantScopeService;
    }

    public OrgService(OpsOrgNodeMapper nodeRepository,
                      OpsDeviceOrgMapper deviceOrgRepository,
                      PermissionService permissionService,
                      AdminAuditService auditService,
                      DistributedLockService distributedLockService,
                      SysDictService sysDictService) {
        this.nodeRepository = nodeRepository;
        this.deviceOrgRepository = deviceOrgRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.sysDictService = sysDictService;
    }

    /**
     * 组织类型以 org_node_type 字典为权威白名单（仅 ACTIVE 项可写）。
     * 两处降级放行，避免「配置/历史数据问题」升级成「业务不可用」：
     * ① 字典尚未初始化（无任何 ACTIVE 项）⇒ 放行；
     * ② 值等于节点原值（本次并未改类型）⇒ 放行，历史脏数据仍可改名保存。
     */
    private String resolveNodeType(String raw, String current) {
        String currentValue = current == null || current.isBlank() ? null : current.trim().toUpperCase();
        if (raw == null || raw.isBlank()) {
            // 未显式指定：编辑保持原值，新建落默认值（沿用既有行为，不引入新的失败）
            return currentValue != null ? currentValue : DEFAULT_NODE_TYPE;
        }
        String value = raw.trim().toUpperCase();
        if (value.equals(currentValue)) {
            return value;
        }
        if (sysDictService.isActiveDictValue(SysDictService.ORG_NODE_TYPE, value)) {
            return value;
        }
        if (!sysDictService.hasActiveItems(SysDictService.ORG_NODE_TYPE)) {
            return value;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "组织类型不合法：" + value);
    }

    @Transactional(readOnly = true)
    public List<OrgNodeDto> tree(Long operatorId) {
        // MA-070：注解面（OpsOrgController）一直 advertise `ops:org:list`，服务层却只认
        // `ops:device:list` ⇒ 有效权限是两者 AND，只授组织域的角色连树都读不到。
        // 与本类 deleteNode(:209) 已有的 any-permission 口径对齐（拍板：按注解宣称的意图放宽，而非收窄注解）。
        permissionService.requireAnyPermission(operatorId, "ops:org:list", "ops:device:list");
        // 受限账号只看得见自己范围内的设备归属（组织结构本身全局可见，设备清单不外泄）
        Set<String> allowed = merchantScopeService == null ? null
                : merchantScopeService.allowedDeviceIds(operatorId);
        Map<Long, List<String>> devicesByNode = new HashMap<>();
        for (OpsDeviceOrg mapping : deviceOrgRepository.findAll()) {
            if (allowed != null && !allowed.contains(mapping.getDeviceId())) {
                continue;
            }
            devicesByNode.computeIfAbsent(mapping.getNodeId(), k -> new ArrayList<>())
                    .add(mapping.getDeviceId());
        }
        // LinkedHashMap 保 findAllOrderBySort 的排序（HashMap 会把 roots/children 打乱）
        Map<Long, OrgNodeDto> byId = new LinkedHashMap<>();
        for (OpsOrgNode node : nodeRepository.findAllOrderBySort()) {
            byId.put(node.getNodeId(), new OrgNodeDto(
                    node.getNodeId(), node.getParentId(), node.getName(),
                    node.getNodeType(), node.getSortOrder(), node.isEnabled(),
                    devicesByNode.getOrDefault(node.getNodeId(), List.of()),
                    new ArrayList<>()));
        }
        List<OrgNodeDto> roots = new ArrayList<>();
        for (OrgNodeDto node : byId.values()) {
            if (node.parentId() == null || !byId.containsKey(node.parentId())) {
                roots.add(node);
            } else {
                byId.get(node.parentId()).children().add(node);
            }
        }
        return roots;
    }

    @Transactional
    public OrgNodeDto upsertNode(Long operatorId, UpsertOrgNodeRequest request) {
        if (request.nodeId() != null) {
            return runWithOrgNodeLock(request.nodeId(),
                    () -> doUpsertNode(operatorId, request));
        }
        return doUpsertNode(operatorId, request);
    }

    private OrgNodeDto doUpsertNode(Long operatorId, UpsertOrgNodeRequest request) {
        // MA-070：与注解 OR 集对齐（ops:org:edit 或 ops:device:edit 任一即可，同 deleteNode 口径）
        permissionService.requireAnyPermission(operatorId, "ops:org:edit", PERM_OPS_DEVICE_EDIT);
        String name = request.name().trim();
        if (name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "组织名称不能为空");
        }
        if (request.parentId() != null && request.parentId().equals(request.nodeId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级组织不能是自己");
        }
        // MA-080：parent_id 无 FK——悬空父/祖先环会让节点双双缺席 roots，整棵子树从 /org/tree 静默消失
        validateParentNode(request.nodeId(), request.parentId());
        OpsOrgNode node;
        if (request.nodeId() == null) {
            node = new OpsOrgNode();
            node.setName(name);
            node.setParentId(request.parentId());
            node.setNodeType(resolveNodeType(request.nodeType(), null));
            node.setSortOrder(request.sortOrder());
            node.setEnabled(true);
            node.setCreatedAt(Instant.now());
            node.setUpdatedAt(Instant.now());
            nodeRepository.insert(node);
            auditService.appendLog(operatorId, "ORG_NODE_CREATE", ORG_NODE,
                    String.valueOf(node.getNodeId()), NAME + name);
        } else {
            node = nodeRepository.findByIdForUpdate(request.nodeId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            node.setName(name);
            node.setParentId(request.parentId());
            node.setNodeType(resolveNodeType(request.nodeType(), node.getNodeType()));
            node.setSortOrder(request.sortOrder());
            node.setUpdatedAt(Instant.now());
            nodeRepository.updateById(node);
            auditService.appendLog(operatorId, "ORG_NODE_UPDATE", ORG_NODE,
                    String.valueOf(node.getNodeId()), NAME + name);
        }
        return toDto(node, deviceOrgRepository.findByNodeId(node.getNodeId()));
    }

    /** MA-080：父级存在性 + 祖先环检测（对照 DepartmentService.validateParentDepartment 三件套）。 */
    private void validateParentNode(Long nodeId, Long parentId) {
        if (parentId == null) {
            return;
        }
        OpsOrgNode parent = nodeRepository.selectById(parentId);
        if (parent == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级组织不存在");
        }
        Long cursor = parentId;
        int guard = 0;
        while (cursor != null && guard++ < 64) {
            if (cursor.equals(nodeId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能将上级设为自己的下级（会成环）");
            }
            OpsOrgNode p = nodeRepository.selectById(cursor);
            cursor = p == null ? null : p.getParentId();
        }
        if (cursor != null) {
            // 祖先链超过守卫上限仍未到根：要么成环要么深度异常，拒绝而非静默放行
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级组织层级异常（疑似成环）");
        }
    }

    @Transactional
    public OrgNodeDto toggleNode(Long operatorId, Long nodeId, boolean enabled) {
        return runWithOrgNodeLock(nodeId, () -> {
            // MA-070：与注解 OR 集对齐（ops:org:edit 或 ops:device:edit 任一即可，同 deleteNode 口径）
        permissionService.requireAnyPermission(operatorId, "ops:org:edit", PERM_OPS_DEVICE_EDIT);
            OpsOrgNode node = requireNodeForUpdate(nodeId);
            node.setEnabled(enabled);
            node.setUpdatedAt(Instant.now());
            nodeRepository.updateById(node);
            auditService.appendLog(operatorId, enabled ? "ORG_NODE_ENABLE" : "ORG_NODE_DISABLE",
                    ORG_NODE, String.valueOf(nodeId), NAME + node.getName());
            return toDto(node, deviceOrgRepository.findByNodeId(nodeId));
        });
    }

    @Transactional
    public OrgNodeDto assignDevices(Long operatorId, Long nodeId, List<String> deviceIds) {
        // deviceId 大小写敏感（同 SiteContractService 口径）：旧版 toUpperCase 会把小写 ID
        // 写成不存在的柜机归属，且从不校验设备存在/范围，幽灵归属直接落库。
        List<String> normalized = deviceIds == null ? List.of()
                : deviceIds.stream().filter(d -> d != null && !d.isBlank())
                .map(String::trim).distinct().sorted().toList();
        List<String> lockKeys = new ArrayList<>();
        lockKeys.add(orgNodeLockKey(nodeId));
        normalized.forEach(d -> lockKeys.add(orgDeviceAssignLockKey(d)));
        lockKeys.sort(Comparator.naturalOrder());
        List<String> acquired = new ArrayList<>();
        try {
            for (String key : lockKeys) {
                if (!distributedLockService.tryLock(key, 60, 5)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "组织设备归属处理中，请稍后重试");
                }
                acquired.add(key);
            }
            return doAssignDevices(operatorId, nodeId, normalized);
        } finally {
            for (int i = acquired.size() - 1; i >= 0; i--) {
                distributedLockService.unlock(acquired.get(i));
            }
        }
    }

    private OrgNodeDto doAssignDevices(Long operatorId, Long nodeId, List<String> normalized) {
        // MA-070：与注解 OR 集对齐（ops:org:edit 或 ops:device:edit 任一即可，同 deleteNode 口径）
        permissionService.requireAnyPermission(operatorId, "ops:org:edit", PERM_OPS_DEVICE_EDIT);
        OpsOrgNode node = requireNodeForUpdate(nodeId);
        if (!normalized.isEmpty() && deviceRepository != null) {
            Set<String> existing = deviceRepository.findByDeviceIdIn(new java.util.LinkedHashSet<>(normalized))
                    .stream().map(com.aicabinet.trade.domain.DeviceInfo::getDeviceId)
                    .collect(java.util.stream.Collectors.toSet());
            List<String> missing = normalized.stream().filter(d -> !existing.contains(d)).toList();
            if (!missing.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备不存在：" + missing);
            }
        }
        if (merchantScopeService != null) {
            normalized.forEach(d -> merchantScopeService.requireDeviceAccess(operatorId, d));
        }
        deviceOrgRepository.deleteByDeviceIds(normalized);
        deviceOrgRepository.deleteByNodeId(nodeId);
        for (String deviceId : normalized) {
            OpsDeviceOrg mapping = new OpsDeviceOrg();
            mapping.setNodeId(nodeId);
            mapping.setDeviceId(deviceId);
            deviceOrgRepository.insert(mapping);
        }
        auditService.appendLog(operatorId, "ORG_NODE_ASSIGN", ORG_NODE,
                String.valueOf(nodeId), "devices=" + normalized.size());
        return toDto(node, deviceOrgRepository.findByNodeId(nodeId));
    }

    @Transactional
    public void deleteNode(Long operatorId, Long nodeId) {
        runWithOrgNodeLock(nodeId, () -> {
            permissionService.requireAnyPermission(operatorId, "ops:org:edit", PERM_OPS_DEVICE_EDIT);
            OpsOrgNode node = requireNodeForUpdate(nodeId);
            if (nodeRepository.countByParentId(nodeId) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "请先删除子组织");
            }
            if (!deviceOrgRepository.findByNodeId(nodeId).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "请先解除该组织下的设备归属");
            }
            nodeRepository.deleteById(nodeId);
            auditService.appendLog(operatorId, "ORG_NODE_DELETE", ORG_NODE,
                    String.valueOf(nodeId), NAME + node.getName());
            return null;
        });
    }

    private OpsOrgNode requireNodeForUpdate(Long nodeId) {
        return nodeRepository.findByIdForUpdate(nodeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
    }

    static String orgNodeLockKey(Long nodeId) {
        return "org:node:" + nodeId;
    }

    static String orgDeviceAssignLockKey(String deviceId) {
        return "org:device:" + deviceId;
    }

    private <T> T runWithOrgNodeLock(Long nodeId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(orgNodeLockKey(nodeId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "组织节点处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(orgNodeLockKey(nodeId));
        }
    }

    private OrgNodeDto toDto(OpsOrgNode node, List<OpsDeviceOrg> mappings) {
        return new OrgNodeDto(
                node.getNodeId(), node.getParentId(), node.getName(), node.getNodeType(),
                node.getSortOrder(), node.isEnabled(),
                mappings.stream().map(OpsDeviceOrg::getDeviceId).toList(),
                List.of());
    }
}
