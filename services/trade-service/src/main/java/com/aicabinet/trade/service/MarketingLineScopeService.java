package com.aicabinet.trade.service;

import com.aicabinet.common.dto.LineManagerOptionDto;
import com.aicabinet.trade.domain.LineDevice;
import com.aicabinet.trade.domain.LineManager;
import com.aicabinet.trade.mapper.LineDeviceMapper;
import com.aicabinet.trade.mapper.LineManagerMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * CB-106 营销投放的线长范围：统一负责配置校验、下拉选项与「柜机 → 当前有效线长」解析。
 *
 * <p>唯一机器关系是 {@code line_device} 的 ACTIVE 绑定；同时要求 {@code line_manager=ACTIVE}。
 * 不读取 {@code line_route} / {@code device_info.route_code}，因为前者没有机器成员，后者未关联线路实体。
 */
@Service
public class MarketingLineScopeService {

    public static final String ACTIVE = "ACTIVE";
    // 与 admin 目录查询上限对齐，避免线长超过 100 人后下拉静默截断、已选回显成裸 ID
    private static final int OPTION_LIMIT = 500;
    private static final Logger log = LoggerFactory.getLogger(MarketingLineScopeService.class);

    private final LineManagerMapper managerMapper;
    private final LineDeviceMapper deviceMapper;

    public MarketingLineScopeService(LineManagerMapper managerMapper, LineDeviceMapper deviceMapper) {
        this.managerMapper = managerMapper;
        this.deviceMapper = deviceMapper;
    }

    /** 营销配置页选项：停用线长也返回并标记，便于回显；前端禁止新选，保存时后端再拒绝。 */
    public List<LineManagerOptionDto> listOptions(String keyword) {
        var query = Wrappers.<LineManager>lambdaQuery()
                .orderByAsc(LineManager::getManagerId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            query.and(w -> {
                w.like(LineManager::getManagerName, kw)
                        .or().like(LineManager::getOrgName, kw);
                try {
                    long id = Long.parseLong(kw);
                    w.or().eq(LineManager::getManagerId, id);
                } catch (NumberFormatException ignored) {
                    // 非数字关键词只查姓名/组织
                }
            });
        }
        Page<LineManager> page = managerMapper.selectPage(new Page<>(1, OPTION_LIMIT, false), query);
        return page.getRecords().stream().map(MarketingLineScopeService::toOption).toList();
    }

    /** 写入前严格校验：去重、正数、线长存在且 ACTIVE。返回保持顺序的 ID 列表。 */
    public List<Long> validateAndNormalize(Collection<Long> rawIds) {
        Set<Long> requested = new LinkedHashSet<>();
        if (rawIds != null) {
            for (Long id : rawIds) {
                if (id == null || id <= 0) {
                    throw badRequest("线长编号必须为正整数");
                }
                requested.add(id);
            }
        }
        if (requested.isEmpty()) {
            throw badRequest("按线长投放时请至少选择一位线长");
        }
        List<LineManager> managers = managerMapper.selectBatchIds(requested);
        Map<Long, LineManager> byId = managers.stream()
                .collect(Collectors.toMap(LineManager::getManagerId, Function.identity(), (a, b) -> a));
        List<Long> invalid = new ArrayList<>();
        for (Long id : requested) {
            LineManager manager = byId.get(id);
            if (manager == null || !ACTIVE.equalsIgnoreCase(trim(manager.getStatus()))) {
                invalid.add(id);
            }
        }
        if (!invalid.isEmpty()) {
            throw badRequest("所选线长不存在或已停用：" + invalid.stream()
                    .map(String::valueOf).collect(Collectors.joining("、")));
        }
        return List.copyOf(requested);
    }

    /**
     * 当前柜机绑定的有效线长集合。正常唯一索引保证至多一个 ACTIVE 绑定；
     * 若历史脏数据有多条，则任一有效线长命中即可。
     *
     * <p>运行时元数据查询失败返回空集合（线长范围不匹配），但不阻断其他范围类型的券。
     */
    public Set<Long> findActiveManagerIds(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Set.of();
        }
        try {
            List<LineDevice> bindings = deviceMapper.findAllByDeviceIdAndStatus(deviceId.trim(), ACTIVE);
            if (bindings.isEmpty()) {
                return Set.of();
            }
            Set<Long> managerIds = bindings.stream()
                    .map(LineDevice::getManagerId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            List<LineManager> managers = managerMapper.selectBatchIds(managerIds);
            return managers.stream()
                    .filter(m -> ACTIVE.equalsIgnoreCase(trim(m.getStatus())))
                    .map(LineManager::getManagerId)
                    .collect(Collectors.toSet());
        } catch (RuntimeException e) {
            log.warn("CB-106 resolve active line manager failed deviceId={} err={}", deviceId, e.getMessage());
            return Set.of();
        }
    }

    /** 供单元测试与批量上下文使用的纯判定：空配置或无当前线长均不匹配（fail-closed）。 */
    public static boolean allows(Collection<Long> configuredManagerIds,
                                 Collection<Long> currentManagerIds) {
        if (configuredManagerIds == null || configuredManagerIds.isEmpty()
                || currentManagerIds == null || currentManagerIds.isEmpty()) {
            return false;
        }
        Set<Long> current = Set.copyOf(currentManagerIds);
        return configuredManagerIds.stream().filter(java.util.Objects::nonNull).anyMatch(current::contains);
    }

    private static LineManagerOptionDto toOption(LineManager manager) {
        return new LineManagerOptionDto(
                String.valueOf(manager.getManagerId()), manager.getManagerName(), manager.getOrgName(),
                trim(manager.getStatus()).toUpperCase(Locale.ROOT));
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
