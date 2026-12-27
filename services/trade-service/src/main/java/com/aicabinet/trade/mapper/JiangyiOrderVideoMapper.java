package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Mapper
public interface JiangyiOrderVideoMapper extends BaseTradeMapper<JiangyiOrderVideo> {

    /**
     * §4.2.14 幂等落库：uk(order_no, serial_num) 冲突即整行覆盖（设备重试重报以最后一次为准，
     * 语义安全——同一片视频地址只会在分片内变化）。返回是否新插入（false=更新已有行）。
     */
    default boolean upsertReport(String orderNo, String deviceId, Integer serialNum,
                                 Integer videoQuantity, List<String> videoUrls, Instant reportedAt) {
        // null 元素保留为空段（该路失败位置不丢），不让 String.join NPE 打成 500
        List<String> safeUrls = videoUrls == null ? List.of()
                : videoUrls.stream().map(u -> u == null ? "" : u.trim()).toList();
        String joined = String.join(",", safeUrls);
        boolean hasPlayable = safeUrls.stream().anyMatch(u -> !u.isBlank());
        JiangyiOrderVideo existing = selectOne(Wrappers.<JiangyiOrderVideo>lambdaQuery()
                .eq(JiangyiOrderVideo::getOrderNo, orderNo)
                .eq(JiangyiOrderVideo::getSerialNum, serialNum));
        if (existing == null) {
            JiangyiOrderVideo row = new JiangyiOrderVideo();
            row.setOrderNo(orderNo);
            row.setDeviceId(deviceId);
            row.setSerialNum(serialNum);
            row.setVideoQuantity(videoQuantity);
            row.setVideoUrls(joined);
            row.setReportedAt(reportedAt);
            return insert(row) > 0;
        }
        // 归属已在 service 校验；此处不改 deviceId，防绕过 service 的调用把行改归他人
        if (videoQuantity != null) {
            existing.setVideoQuantity(videoQuantity);
        }
        // 空上报（失败片）不得抹除已落库的可播证据；仅当存量也无可播地址时才更新失败标记
        boolean existingPlayable = existing.getVideoUrls() != null
                && java.util.Arrays.stream(existing.getVideoUrls().split(",", -1))
                        .anyMatch(u -> !u.isBlank());
        if (hasPlayable || !existingPlayable) {
            existing.setVideoUrls(joined);
        }
        existing.setReportedAt(reportedAt);
        updateById(existing);
        // 契约：返回「是否新插入」；更新路径恒 false（调用方只用于日志/排障区分分支）
        return false;
    }

    /** 按订单查全部分片（admin 复核：serial_num 升序，失败片 video_urls 空串也在列）。 */
    default List<JiangyiOrderVideo> findByOrderNo(String orderNo) {
        return selectList(Wrappers.<JiangyiOrderVideo>lambdaQuery()
                .eq(JiangyiOrderVideo::getOrderNo, orderNo)
                .orderByAsc(JiangyiOrderVideo::getSerialNum));
    }

    /** 2026-12-23：列表路径按订单号批量查视频台账，避免逐行查库（录像核验判据同源）。 */
    default List<JiangyiOrderVideo> findByOrderNoIn(Collection<String> orderNos) {
        if (orderNos == null || orderNos.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<JiangyiOrderVideo>lambdaQuery()
                .in(JiangyiOrderVideo::getOrderNo, orderNos));
    }

    /** V611 到期清理候选：reported_at 早于 cutoff 的行（最旧优先，限量防单轮打爆网关）。 */
    default List<JiangyiOrderVideo> findReportedBefore(Instant cutoff, int limit) {
        return selectList(Wrappers.<JiangyiOrderVideo>lambdaQuery()
                .lt(JiangyiOrderVideo::getReportedAt, cutoff)
                .orderByAsc(JiangyiOrderVideo::getReportedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 1000))));
    }

    /** 按设备查最近上报（admin 设备详情卡片：复核入口）。 */
    default List<JiangyiOrderVideo> findRecentByDevice(String deviceId, int limit) {
        return selectList(Wrappers.<JiangyiOrderVideo>lambdaQuery()
                .eq(JiangyiOrderVideo::getDeviceId, deviceId)
                .orderByDesc(JiangyiOrderVideo::getReportedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
    }
}
