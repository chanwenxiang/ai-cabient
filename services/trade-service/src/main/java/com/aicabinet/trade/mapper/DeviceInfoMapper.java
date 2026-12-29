package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceInfo;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface DeviceInfoMapper extends BaseTradeMapper<DeviceInfo> {

    DeviceInfo findByIdForUpdateRaw(@Param("deviceId") String deviceId);

    default Optional<DeviceInfo> findByIdForUpdate(String deviceId) {
        return Optional.ofNullable(findByIdForUpdateRaw(deviceId));
    }

    default List<DeviceInfo> findAllOrderByDeviceIdAsc() {
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .orderByAsc(DeviceInfo::getDeviceId));
    }

    default long countByMerchantId(String merchantId) {
    Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery().eq(DeviceInfo::getMerchantId, merchantId));
    return c == null ? 0 : c;
    }

    default long countByOnlineStatusNot(String onlineStatus) {
    Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery().ne(DeviceInfo::getOnlineStatus, onlineStatus));
    return c == null ? 0 : c;
    }

    default List<DeviceInfo> findTop10ByOnlineStatusNotOrderByUpdatedAtAsc(String onlineStatus) {
    return selectList(Wrappers.<DeviceInfo>lambdaQuery().ne(DeviceInfo::getOnlineStatus, onlineStatus).orderByAsc(DeviceInfo::getUpdatedAt).last("LIMIT 10"));
    }

    default List<DeviceInfo> findByOnlineStatus(String onlineStatus) {
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getOnlineStatus, onlineStatus)
                .orderByAsc(DeviceInfo::getUpdatedAt));
    }

    default List<DeviceInfo> findByOnlineStatusAndUpdatedAtBefore(String onlineStatus, java.time.Instant cutoff) {
        return findByOnlineStatusAndUpdatedAtBefore(onlineStatus, cutoff, 500);
    }

    default List<DeviceInfo> findByOnlineStatusAndUpdatedAtBefore(
            String onlineStatus, java.time.Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getOnlineStatus, onlineStatus)
                .and(w -> w.isNull(DeviceInfo::getUpdatedAt).or().lt(DeviceInfo::getUpdatedAt, cutoff))
                .orderByAsc(DeviceInfo::getUpdatedAt)
                .last("LIMIT " + lim));
    }

    default List<DeviceInfo> findOfflineUpdatedBefore(java.time.Instant cutoff) {
        return findOfflineUpdatedBefore(cutoff, 500);
    }

    default List<DeviceInfo> findOfflineUpdatedBefore(java.time.Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        // 仅补报「曾上线过」的离线柜；未装机新柜不误报。
        // 🔴 2026-12-12（MA-535 同源收口）：判据必须与 DevicePresenceService.reportPersistentOfflineDevices
        // **逐字同源**——服务端已放宽为「在线证据三字段皆空才跳过」，这里却只认 online_since/心跳，
        // 把「走 WS 通道、无 MQTT 心跳、ws-offline 清了 online_since 但写了 last_offline_at」的将邑柜
        // 挡在候选之外 ⇒ 运维侧永远看不到离线告警（生产 EG858564255060 12-09 离线即无 DEVICE_OFFLINE）。
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getOnlineStatus, "OFFLINE")
                .lt(DeviceInfo::getUpdatedAt, cutoff)
                .and(w -> w.isNotNull(DeviceInfo::getOnlineSince)
                        .or().isNotNull(DeviceInfo::getLastHeartbeatAt)
                        .or().isNotNull(DeviceInfo::getLastOfflineAt))
                .orderByAsc(DeviceInfo::getUpdatedAt)
                .last("LIMIT " + lim));
    }

    default List<DeviceInfo> findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(
            String onlineStatus, java.time.Instant cutoff) {
        return findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(onlineStatus, cutoff, 500);
    }

    default List<DeviceInfo> findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(
            String onlineStatus, java.time.Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        // 🔴 2026-12-12（MA-534 同源收口）：判据必须与 DevicePresenceService.autoLockLongOfflineDevices
        // **逐字同源**。服务端已放宽为「心跳与 WS 离线证据皆空才跳过」，这里却仍要求 last_heartbeat_at 非空
        // ⇒ 将邑柜（走 WS、无 MQTT 心跳）永远进不了候选集 ⇒ 离线超时永不自动停售
        //（生产实测：EG858564255060 离线 2 天仍 sales_locked=false，device-presence 每分钟「自动锁机 0 台」）。
        // 新建未联网的幽灵柜两列皆空，仍被排除（V263/BUG-004 初衷保留）。
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getOnlineStatus, onlineStatus)
                .and(w -> w.isNull(DeviceInfo::getSalesLocked).or().eq(DeviceInfo::getSalesLocked, false))
                .and(w -> w.isNotNull(DeviceInfo::getLastHeartbeatAt)
                        .lt(DeviceInfo::getLastHeartbeatAt, cutoff)
                        .or(ow -> ow.isNull(DeviceInfo::getLastHeartbeatAt)
                                .isNotNull(DeviceInfo::getLastOfflineAt)
                                .lt(DeviceInfo::getLastOfflineAt, cutoff)))
                .orderByAsc(DeviceInfo::getUpdatedAt)
                .last("LIMIT " + lim));
    }

    /** updateById 默认跳过 null 字段，离线置空 online_since 需要显式 SQL。 */
    default void clearOnlineSince(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getOnlineSince, null));
    }

    /**
     * 解绑时清空所属商户（R2-D2）。
     * <p>{@code DeviceAssetService} 解绑只做 {@code setMerchantId(null)} + {@code save}（=updateById
     * 跳 null）⇒ 库里 {@code merchant_id} 原地不动，原商户的设备列表/异常/经营分析/自主补货
     * 仍包含该柜并能继续操作。必须与 {@link #clearSalesLockReason} 一样走显式 SQL。</p>
     */
    default void clearMerchantId(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getMerchantId, null));
    }

    /** 锁机时清空解锁宽限时间戳。 */
    default void clearSalesUnlockedAt(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getSalesUnlockedAt, null));
    }

    /**
     * 解锁时清空停售原因。
     * <p>{@code updateById} 默认跳过 null 字段，服务层 {@code setSalesLockReason(null)} 不会落库，
     * 必须与 {@link #clearSalesUnlockedAt} 一样走显式 SQL；否则解锁后设备会残留
     * 「离线超时自动停售」这类原因，与 {@code sales_locked=false} 自相矛盾。</p>
     */
    default void clearSalesLockReason(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getSalesLockReason, null));
    }

    /** 解锁/非维修锁时清空锁因枚举与预计恢复时间（updateById 跳 null，须显式 SQL）。 */
    default void clearSalesLockExpectedRecoveryAt(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getSalesLockExpectedRecoveryAt, null));
    }

    /** 市电恢复时清空断供起始时刻（V622，updateById 跳 null 须显式 SQL）。 */
    default void clearPowerOutageSince(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getPowerOutageSince, null));
    }

    default void clearSalesLockMeta(String deviceId) {
        update(null, Wrappers.<DeviceInfo>lambdaUpdate()
                .eq(DeviceInfo::getDeviceId, deviceId)
                .set(DeviceInfo::getSalesLockReasonCode, null)
                .set(DeviceInfo::getSalesLockExpectedRecoveryAt, null));
    }

    /** 锁机中且已稳定在线超过 cutff 的设备（用于稳定在线自动解锁）。 */
    default List<DeviceInfo> findByOnlineStatusAndSalesLockedTrueAndOnlineSinceBefore(
            String onlineStatus, java.time.Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getOnlineStatus, onlineStatus)
                .eq(DeviceInfo::getSalesLocked, true)
                .isNotNull(DeviceInfo::getOnlineSince)
                .lt(DeviceInfo::getOnlineSince, cutoff)
                .orderByAsc(DeviceInfo::getOnlineSince)
                .last("LIMIT " + lim));
    }

    default List<DeviceInfo> findByOnlineStatusNot(String onlineStatus) {
    return selectList(Wrappers.<DeviceInfo>lambdaQuery().ne(DeviceInfo::getOnlineStatus, onlineStatus).orderByAsc(DeviceInfo::getUpdatedAt));
    }

    default List<DeviceInfo> findByOnlineStatusNot(String onlineStatus, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .ne(DeviceInfo::getOnlineStatus, onlineStatus)
                .orderByAsc(DeviceInfo::getUpdatedAt)
                .last("LIMIT " + lim));
    }

    default long countByOnlineStatus(String onlineStatus) {
        Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery().eq(DeviceInfo::getOnlineStatus, onlineStatus));
        return c == null ? 0 : c;
    }

    /**
     * 已激活（曾经上报过心跳）的设备台数 —— MA-439 的告警分母。
     *
     * <p>为什么不能直接拿「全部设备」当分母：新装的柜机在首次心跳前 {@code online_status}
     * 恒为 OFFLINE、{@code last_heartbeat_at} 为 NULL。若把它们计入，「唯一设备尚未激活」
     * 会被判成「全部设备离线」critical 告警，且这条告警永远不会自行恢复 ——
     * 实测（2026-12-05）唯一设备 EG858564255060 就是此形态，告警自 11-24 持续 firing。
     *
     * <p>口径：已删除的不算；心跳时间非空才算「激活过」。在线率与全离线判定都应基于它。
     */
    default long countActivated() {
        Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                .isNotNull(DeviceInfo::getLastHeartbeatAt));
        return c == null ? 0 : c;
    }

    /**
     * **在线**且固件版本 ≠ 期望值的台数（P0-1 阶段 B「边缘盒监控」的固件漂移信号）。
     *
     * <p>NULL 语义：从未上报过固件的设备也算「不合规」（{@code isNull ... or().ne(...)}），
     * 否则一台从没上报固件的盒子会被读成「合规」，把没数据当成没问题。
     */
    default long countByOnlineStatusAndFirmwareVersionNot(String onlineStatus, String firmwareVersion) {
        Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getOnlineStatus, onlineStatus)
                .and(w -> w.isNull(DeviceInfo::getFirmwareVersion)
                        .or().ne(DeviceInfo::getFirmwareVersion, firmwareVersion)));
        return c == null ? 0 : c;
    }

    default long countByDeviceIdInAndOnlineStatusNot(Collection<String> deviceIds, String onlineStatus) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return 0;
        }
        Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                .in(DeviceInfo::getDeviceId, deviceIds)
                .ne(DeviceInfo::getOnlineStatus, onlineStatus));
        return c == null ? 0 : c;
    }

    /**
     * 工作台「柜机离线」待办：**设备范围下推** + 排序 + `LIMIT`（上限落在过滤之后）。
     *
     * <p>旧写法是「取全局按 updatedAt 最早的 N 台，再内存过滤设备范围」——窗口是全局的，
     * 域受限账号自己的离线柜排在窗口外就一条都不显示（B13 同族）。计数早已带范围
     * （{@link #countByDeviceIdInAndOnlineStatusNot}），列表不带 → 数字与列表互相矛盾。
     */
    default List<DeviceInfo> findByDeviceIdInAndOnlineStatusNotOrderByUpdatedAtAsc(
            Collection<String> deviceIds, String onlineStatus, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        if (deviceIds == null) {
            return findByOnlineStatusNot(onlineStatus, lim);
        }
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<DeviceInfo>lambdaQuery()
                .in(DeviceInfo::getDeviceId, deviceIds)
                .ne(DeviceInfo::getOnlineStatus, onlineStatus)
                .orderByAsc(DeviceInfo::getUpdatedAt)
                .last("LIMIT " + lim));
    }

    /**
     * 投放柜离线谓词单源：计数、告警明细与设备列表下钻逐字同义。
     * 离线只认 {@code UPPER(online_status)='OFFLINE'}（旧 {@code <>'ONLINE'} 会把
     * NULL/未知态也算离线，与列表对不上）；投放柜按
     * {@code DeviceAssetService.normalizeLifecycle} 归一：lifecycle 为 NULL/空白/未知/
     * 小写 deployed 都归 DEPLOYED，即不在 {INBOUND, IDLE, RETURNING, RETIRED} 内。
     * 改这里必须同步列表口径，反之亦然。
     */
    String DEPLOYED_OFFLINE_PREDICATE =
            "UPPER(online_status) = 'OFFLINE'"
                    + " AND (lifecycle_status IS NULL"
                    + " OR UPPER(TRIM(lifecycle_status)) NOT IN"
                    + " ('INBOUND', 'IDLE', 'RETURNING', 'RETIRED'))";

    /**
     * 运营端「设备离线」待办：在设备范围之上再叠「投放柜」口径（谓词见
     * {@link #DEPLOYED_OFFLINE_PREDICATE}）。{@code onlineStatus} 参数保留签名兼容，
     * 谓词已固定为 OFFLINE，不再按入参取反。
     */
    default List<DeviceInfo> findDeployedByDeviceIdInAndOnlineStatusNotOrderByUpdatedAtAsc(
            Collection<String> deviceIds, String onlineStatus, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        var query = Wrappers.<DeviceInfo>lambdaQuery()
                .apply(DEPLOYED_OFFLINE_PREDICATE)
                .orderByAsc(DeviceInfo::getUpdatedAt)
                .last("LIMIT " + lim);
        if (deviceIds != null) {
            query.in(DeviceInfo::getDeviceId, deviceIds);
        }
        return selectList(query);
    }

    /** 运营端离线计数（全量口径）：与告警明细同一谓词 {@link #DEPLOYED_OFFLINE_PREDICATE}。 */
    default long countDeployedByOnlineStatusNot(String onlineStatus) {
        Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                .apply(DEPLOYED_OFFLINE_PREDICATE));
        return c == null ? 0 : c;
    }

    /** 运营端离线计数（设备范围口径）：同上，范围下推，不再「全表拉回内存里 filter(count)」。 */
    default long countDeployedByDeviceIdInAndOnlineStatusNot(Collection<String> deviceIds, String onlineStatus) {
        if (deviceIds == null) {
            return countDeployedByOnlineStatusNot(onlineStatus);
        }
        if (deviceIds.isEmpty()) {
            return 0;
        }
        Long c = selectCount(Wrappers.<DeviceInfo>lambdaQuery()
                .in(DeviceInfo::getDeviceId, deviceIds)
                .apply(DEPLOYED_OFFLINE_PREDICATE));
        return c == null ? 0 : c;
    }

    default List<DeviceInfo> findByMerchantIdIn(Collection<String> merchantIds) {
    return selectList(Wrappers.<DeviceInfo>lambdaQuery().in(DeviceInfo::getMerchantId, merchantIds));
    }

    default List<DeviceInfo> findByDeviceIdIn(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<DeviceInfo>lambdaQuery().in(DeviceInfo::getDeviceId, deviceIds));
    }

    @Select("""
            SELECT COALESCE(MAX(CAST(device_id AS BIGINT)), 0)
            FROM device_info
            WHERE device_id ~ '^[0-9]+$'
              AND LENGTH(device_id) BETWEEN 6 AND 10
              AND is_deleted = false
            """)
    Long maxNumericDeviceIdRaw();

    /**
     * 门磁回执定点更新（V402 §4.2.16）：只写 door/lock 三列。
     * <p>不用 {@code findById + updateById} 整行回写——那会把读到的旧 online_status 一并写回，
     * 与并发的 ws-online 置位抢写。只更新非 null 的字段，另一侧保留上次值。</p>
     */
    default int updateDoorState(String deviceId, String doorState, String lockState,
                                java.time.Instant reportedAt) {
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<DeviceInfo> wrapper =
                Wrappers.<DeviceInfo>lambdaUpdate()
                        .eq(DeviceInfo::getDeviceId, deviceId)
                        // 单调性守卫：旧回执（多实例时钟差/乱序到达）不得覆盖更新的门磁快照，
                        // 否则 door_reported_at 倒退且状态回滚到过期值。
                        .and(w -> w.isNull(DeviceInfo::getDoorReportedAt)
                                .or().le(DeviceInfo::getDoorReportedAt, reportedAt))
                        .set(DeviceInfo::getDoorReportedAt, reportedAt)
                        .set(DeviceInfo::getUpdatedAt, reportedAt);
        if (doorState != null) {
            wrapper.set(DeviceInfo::getDoorState, doorState);
        }
        if (lockState != null) {
            wrapper.set(DeviceInfo::getLockState, lockState);
        }
        return update(null, wrapper);
    }

    default Optional<DeviceInfo> findByImei(String imei) {
        if (imei == null || imei.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<DeviceInfo>lambdaQuery()
                .eq(DeviceInfo::getImei, imei.trim())));
    }

    /**
     * 附近柜机候选（R20 P2-16）：把「有坐标 + 生命周期在投放态 + 地理矩形框」三件事下推到 SQL。
     *
     * <p>原实现 {@code findAllOrderByDeviceIdAsc()} 全表载回内存再逐个算 haversine ——
     * 线下柜机越多越慢，且一次「附近柜机」把全表都拉过网络。这里先用**外接矩形**粗筛
     * （SQL 走 latitude/longitude 索引可用区间），再由调用方用 haversine 精筛半径。
     * 矩形是圆的超集，因此不会漏目标柜机，只是候选里会多出矩形角落的几个。
     *
     * <p>经度跨越 ±180（日界线附近）时 SQL 的 {@code BETWEEN} 无法表达环绕，此时调用方传
     * {@code minLon=null} ⇒ **只按纬度过滤**（仍能砍掉绝大部分），精度不受影响（后续 haversine
     * 才是判据）。宁可少用一次索引，也不能因为跨日界线把该出现的柜机漏掉。
     *
     * <p>生命周期判据必须与内存版 {@code isExcludedLifecycle} 逐字对齐：trim + upper 后落在
     * {RETIRED, WAREHOUSE, SCRAPPED, DECOMMISSIONED} 才排除。{@code NULL} 与空串都要**放行**
     * （历史行 lifecycle 为 null 时按 DEPLOYED 处理，见 {@code DeviceAssetService.normalizeLifecycle}），
     * 所以不能写成 {@code NOT IN} 单条件——SQL 三值逻辑里 {@code NULL NOT IN (...)} 是 NULL，
     * 会把历史柜机整批滤掉。
     *
     * <p>{@code is_deleted = false} 手写：{@code @TableLogic} 只对 Wrapper 生效，注解 SQL 不受管。
     */
    @Select("""
            <script>
            SELECT * FROM device_info
            WHERE is_deleted = false
              AND latitude IS NOT NULL AND longitude IS NOT NULL
              AND latitude BETWEEN #{minLat} AND #{maxLat}
              AND (lifecycle_status IS NULL
                   OR UPPER(TRIM(lifecycle_status)) NOT IN
                      ('RETIRED', 'WAREHOUSE', 'SCRAPPED', 'DECOMMISSIONED'))
              <if test="minLon != null">
              AND longitude BETWEEN #{minLon} AND #{maxLon}
              </if>
            ORDER BY device_id ASC
            </script>
            """)
    List<DeviceInfo> findNearbyCandidates(@Param("minLat") double minLat,
                                          @Param("maxLat") double maxLat,
                                          @Param("minLon") Double minLon,
                                          @Param("maxLon") Double maxLon);

    /**
     * 7-3 柜机营收报表分页：范围/关键词/在线状态/排序下推 SQL（LIMIT + COUNT）。
     * allowedDeviceIds：null=全局不限，空集=空页（fail-closed，不查全表）。
     * keyword 与旧内存口径一致：device_id/device_name 子串、大小写不敏感、通配符转义。
     * page 为 0-based。
     */
    default com.baomidou.mybatisplus.extension.plugins.pagination.Page<DeviceInfo> searchReportPage(
            Collection<String> allowedDeviceIds, String keyword, String online, String deviceId,
            boolean ascending, int page, int size) {
        if (allowedDeviceIds != null && allowedDeviceIds.isEmpty()) {
            return new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(page + 1L, size, 0);
        }
        var q = Wrappers.<DeviceInfo>lambdaQuery();
        if (allowedDeviceIds != null) {
            q.in(DeviceInfo::getDeviceId, allowedDeviceIds);
        }
        if (deviceId != null && !deviceId.isBlank()) {
            q.eq(DeviceInfo::getDeviceId, deviceId.trim());
        }
        if (online != null && !online.isBlank()) {
            q.apply("UPPER(online_status) = {0}", online.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("device_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("device_name ILIKE {0} ESCAPE '\\'", like));
        }
        if (ascending) {
            q.orderByAsc(DeviceInfo::getDeviceId);
        } else {
            q.orderByDesc(DeviceInfo::getDeviceId);
        }
        return selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(page + 1L, size), q);
    }

}
