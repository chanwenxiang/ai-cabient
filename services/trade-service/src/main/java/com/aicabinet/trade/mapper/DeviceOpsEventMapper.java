package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceOpsEvent;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Mapper
public interface DeviceOpsEventMapper extends BaseTradeMapper<DeviceOpsEvent> {

    record DeviceOpsEventSearchCriteria(
            Collection<String> deviceIds,
            String eventType,
            String severity,
            String deviceId,
            Instant from,
            Instant to,
            int page,
            int size,
            boolean eventIdAsc,
            /** 关键词（MA-011）：匹配 事件ID / 设备编号·名称 / 标题 / 详情；空=不筛。 */
            String keyword) {}

    default Page<DeviceOpsEvent> search(DeviceOpsEventSearchCriteria criteria) {
        var q = Wrappers.<DeviceOpsEvent>lambdaQuery();
        if (criteria.eventIdAsc()) {
            q.orderByAsc(DeviceOpsEvent::getEventId);
        } else {
            q.orderByDesc(DeviceOpsEvent::getEventId);
        }
        if (criteria.deviceId() != null && !criteria.deviceId().isBlank()) {
            q.eq(DeviceOpsEvent::getDeviceId, criteria.deviceId().trim());
        } else if (criteria.deviceIds() != null && !criteria.deviceIds().isEmpty()) {
            q.in(DeviceOpsEvent::getDeviceId, criteria.deviceIds());
        }
        if (criteria.eventType() != null && !criteria.eventType().isBlank()) {
            q.eq(DeviceOpsEvent::getEventType, criteria.eventType().trim());
        }
        if (criteria.severity() != null && !criteria.severity().isBlank()) {
            q.eq(DeviceOpsEvent::getSeverity, criteria.severity().trim());
        }
        if (criteria.from() != null) {
            q.ge(DeviceOpsEvent::getCreatedAt, criteria.from());
        }
        if (criteria.to() != null) {
            q.le(DeviceOpsEvent::getCreatedAt, criteria.to());
        }
        if (criteria.keyword() != null && !criteria.keyword().isBlank()) {
            // LIKE 通配符转义：用户输入 % / _ 应按字面匹配，否则搜「%」等于全表
            String kw = criteria.keyword().trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            q.and(w -> w.like(DeviceOpsEvent::getTitle, kw)
                    .or().like(DeviceOpsEvent::getDetail, kw)
                    .or().like(DeviceOpsEvent::getDeviceId, kw)
                    // 页面展示设备名称：名称命中也算，与上方设备范围 AND 取交集不越权
                    .or().apply("EXISTS (SELECT 1 FROM device_info d WHERE d.device_id = device_ops_event.device_id AND d.device_name LIKE {0})", "%" + kw + "%")
                    .or().apply("CAST(event_id AS TEXT) LIKE {0}", "%" + kw + "%"));
        }
        return selectPage(new Page<>(criteria.page() + 1L, criteria.size()), q);
    }

    default List<DeviceOpsEvent> findRecent(int limit) {
        return selectList(Wrappers.<DeviceOpsEvent>lambdaQuery()
                .orderByDesc(DeviceOpsEvent::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }
}
