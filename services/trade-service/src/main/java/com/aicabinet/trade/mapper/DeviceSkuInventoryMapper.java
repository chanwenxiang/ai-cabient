package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.io.Serializable;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DeviceSkuInventoryMapper extends BaseTradeMapper<DeviceSkuInventory> {

    default List<DeviceSkuInventory> findByIdDeviceId(String deviceId) {
        return selectList(Wrappers.<DeviceSkuInventory>lambdaQuery().eq(DeviceSkuInventory::getDeviceId, deviceId));
    }

    /** 跨柜候选清单：某 SKU 在哪些柜机有库存行（多柜同步上架入口用）。 */
    default List<DeviceSkuInventory> findBySkuId(String skuId) {
        return selectList(Wrappers.<DeviceSkuInventory>lambdaQuery().eq(DeviceSkuInventory::getSkuId, skuId));
    }

    default List<DeviceSkuInventory> findByIdDeviceIdIn(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<DeviceSkuInventory>lambdaQuery().in(DeviceSkuInventory::getDeviceId, deviceIds));
    }

    /**
     * 铺货幂等建库存行（CB-109）：缺行时新建 quantity=0 / capacity=生效容量 / low_threshold=2；
     * 已有行不动（返回 0），后续只同步容量，绝不动 quantity。返回 1=本次新建。
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO device_sku_inventory (device_id, sku_id, quantity, capacity, low_threshold, updated_at, version)
            VALUES (#{deviceId}, #{skuId}, 0, #{capacity}, 2, now(), 0)
            ON CONFLICT (device_id, sku_id) DO NOTHING
            """)
    int insertInventoryRowIfAbsent(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                                   @org.apache.ibatis.annotations.Param("skuId") String skuId,
                                   @org.apache.ibatis.annotations.Param("capacity") int capacity);

    /**
     * 铺货同步容量（CB-109）：只改 capacity 与 version/updated_at，不动 quantity；
     * 容量已一致时 0 行（重复铺货幂等）。
     */
    @org.apache.ibatis.annotations.Update("""
            UPDATE device_sku_inventory
               SET capacity = #{capacity},
                   updated_at = now(),
                   version = version + 1
             WHERE device_id = #{deviceId}
               AND sku_id = #{skuId}
               AND capacity <> #{capacity}
            """)
    int updateCapacityIfDifferent(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                                  @org.apache.ibatis.annotations.Param("skuId") String skuId,
                                  @org.apache.ibatis.annotations.Param("capacity") int capacity);

    /**
     * 开门柜「台账口径」低库存行，返回的 {@code quantity} 是**可售量**。
     *
     * <p>判据/数量源与 {@code SkuStockLevel.of(sellable, low_threshold).warning()}、
     * 备货建议 {@code WarehouseService.suggestFromLowStock} 同一条：可售 ≤ 阈值（含 0 缺货）。
     * 可售按「柜 + SKU」粒度判断是否走批次账本（见 XML {@code effectiveSellableQty}）——
     * 按柜整体切会把从未进过账本的 SKU 读成 0（2026-10-28 实测 EG943322621391）。
     */
    List<DeviceSkuInventory> findLowStockByDeviceIds(
            @org.apache.ibatis.annotations.Param("deviceIds") Collection<String> deviceIds);

    /** 无设备过滤时的浏览上限，避免全表加载。 */
    default List<DeviceSkuInventory> findAllLimit(int limit) {
        int lim = Math.max(1, Math.min(limit, 5000));
        return selectList(Wrappers.<DeviceSkuInventory>lambdaQuery()
                .orderByAsc(DeviceSkuInventory::getDeviceId)
                .orderByAsc(DeviceSkuInventory::getSkuId)
                .last("LIMIT " + lim));
    }

    /**
     * 全量库存游标分页（复合主键 device_id+sku_id 升序）：调用方逐页聚合，
     * 不得用 {@link #findAllLimit} 做全量统计——超上限静默截断会把尾部柜机
     * 库存算成 0。lastDeviceId/lastSkuId 为上一页末行键，首行传 null。
     */
    default List<DeviceSkuInventory> findAllAfter(String lastDeviceId, String lastSkuId, int limit) {
        int lim = Math.max(1, Math.min(limit, 5000));
        var query = Wrappers.<DeviceSkuInventory>lambdaQuery()
                .orderByAsc(DeviceSkuInventory::getDeviceId)
                .orderByAsc(DeviceSkuInventory::getSkuId)
                .last("LIMIT " + lim);
        if (lastDeviceId != null) {
            query.and(w -> w.gt(DeviceSkuInventory::getDeviceId, lastDeviceId)
                    .or(o -> o.eq(DeviceSkuInventory::getDeviceId, lastDeviceId)
                            .gt(DeviceSkuInventory::getSkuId, lastSkuId)));
        }
        return selectList(query);
    }

        long countLowStock();

        List<DeviceSkuInventory> findLowStock();

        List<DeviceSkuInventory> findLowStockLimit(@org.apache.ibatis.annotations.Param("limit") int limit);

        long countLowStockByDeviceIds(@org.apache.ibatis.annotations.Param("deviceIds") Collection<String> deviceIds);

    /**
     * N-001 配套告警：有货、配了保质期（shelf_life_days 非空），但该柜该 SKU 没有批次账本行
     * ⇒ 效期不可控（宽限期满自动停售，V599）。返回列含 expiry_untracked_first_seen_at /
     * expiry_sale_blocked_at 标记列。
     */
    List<LinkedHashMap<String, Object>> selectUntrackedShelfLifeInventory(@Param("limit") int limit);

    /**
     * V599：无批次账本效期品首次发现落标（宽限起算点）。仅首次写入（IS NULL 谓词），
     * 并发/重复巡检不刷新起算点；version 同步递增防实体级 CAS 失明（同 R18-5）。
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_inventory SET expiry_untracked_first_seen_at = #{now}, "
                    + "version = version + 1, updated_at = NOW() "
                    + "WHERE device_id = #{deviceId} AND sku_id = #{skuId} "
                    + "AND expiry_untracked_first_seen_at IS NULL")
    int markExpiryUntrackedFirstSeen(@Param("deviceId") String deviceId,
                                     @Param("skuId") String skuId,
                                     @Param("now") java.time.Instant now);

    /** V599：宽限期满自动停售（柜+SKU 粒度）。仅首次置位，返回 1=本轮新增停售。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_inventory SET expiry_sale_blocked_at = #{now}, "
                    + "version = version + 1, updated_at = NOW() "
                    + "WHERE device_id = #{deviceId} AND sku_id = #{skuId} "
                    + "AND expiry_sale_blocked_at IS NULL")
    int blockExpiryUntrackedSale(@Param("deviceId") String deviceId,
                                 @Param("skuId") String skuId,
                                 @Param("now") java.time.Instant now);

    /**
     * V599：清除已失效的无批次标记并恢复可售——批次账本已补建、库存归零、
     * 或 SKU 保质期配置已移除时，首次发现/停售标记不再成立。
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_inventory i SET expiry_untracked_first_seen_at = NULL, "
                    + "expiry_sale_blocked_at = NULL, version = version + 1, updated_at = NOW() "
                    + "WHERE (i.expiry_untracked_first_seen_at IS NOT NULL "
                    + "OR i.expiry_sale_blocked_at IS NOT NULL) "
                    + "AND (i.quantity <= 0 "
                    + "OR EXISTS (SELECT 1 FROM device_sku_lot l "
                    + "WHERE l.device_id = i.device_id AND l.sku_id = i.sku_id) "
                    + "OR NOT EXISTS (SELECT 1 FROM sku_catalog c "
                    + "WHERE c.sku_id = i.sku_id AND c.shelf_life_days IS NOT NULL))")
    int clearStaleExpiryUntrackedMarkers();

    default List<LinkedHashMap<String, Object>> findUntrackedShelfLifeInventory(int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectUntrackedShelfLifeInventory(lim);
    }

    /** Composite PK: (device_id, sku_id) — MyBatis-Plus selectById needs a single @TableId. */
    @Override
    default Optional<DeviceSkuInventory> findById(Serializable id) {
        DeviceSkuInventoryId cid = asCompositeId(id);
        if (cid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<DeviceSkuInventory>lambdaQuery()
                .eq(DeviceSkuInventory::getDeviceId, cid.getDeviceId())
                .eq(DeviceSkuInventory::getSkuId, cid.getSkuId())));
    }

    @Override
    default boolean existsById(Serializable id) {
        return findById(id).isPresent();
    }

    @Override
    default DeviceSkuInventory save(DeviceSkuInventory entity) {
        if (entity.getDeviceId() == null || entity.getSkuId() == null) {
            throw new IllegalArgumentException("deviceId and skuId are required for DeviceSkuInventory");
        }
        DeviceSkuInventory existing = selectOne(Wrappers.<DeviceSkuInventory>lambdaQuery()
                .eq(DeviceSkuInventory::getDeviceId, entity.getDeviceId())
                .eq(DeviceSkuInventory::getSkuId, entity.getSkuId()));
        if (existing == null) {
            if (entity.getVersion() < 0) {
                entity.setVersion(0);
            }
            insert(entity);
        } else {
            long expected = entity.getVersion();
            entity.setVersion(expected + 1);
            int rows = update(entity, Wrappers.<DeviceSkuInventory>lambdaUpdate()
                    .eq(DeviceSkuInventory::getDeviceId, entity.getDeviceId())
                    .eq(DeviceSkuInventory::getSkuId, entity.getSkuId())
                    .eq(DeviceSkuInventory::getVersion, expected));
            if (rows == 0) {
                entity.setVersion(expected);
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        com.aicabinet.trade.support.ApiMessages.OPTIMISTIC_LOCK_CONFLICT);
            }
        }
        return entity;
    }

    /**
     * V677：商户端下架（CAS）。只在「当前在售」（off_shelf_at IS NULL）的行上置标记：
     * 返回 1 = 本次实际下架；返回 0 = 行不存在或已下架（并发双提交只有一个赢）。
     * 只写标记列，不动 quantity / 覆盖价 / 批次账本；version 同步递增（同 deductQuantityAtomic 口径）。
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_inventory SET off_shelf_at = #{now}, off_shelf_scope = #{scope}, "
                    + "off_shelf_by_user_id = #{userId}, version = version + 1, updated_at = NOW() "
                    + "WHERE device_id = #{deviceId} AND sku_id = #{skuId} AND off_shelf_at IS NULL")
    int markOffShelf(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                     @org.apache.ibatis.annotations.Param("skuId") String skuId,
                     @org.apache.ibatis.annotations.Param("scope") String scope,
                     @org.apache.ibatis.annotations.Param("userId") Long userId,
                     @org.apache.ibatis.annotations.Param("now") java.time.Instant now);

    /**
     * V677：商户端上架（CAS）。返回 1 = 本次实际恢复；0 = 未下架或行不存在。
     * {@code onlyStore=true}（全店上架）只清 scope=STORE 的行 —— 此前单柜下架（CABINET）的柜不得被一并复活；
     * {@code onlyStore=false}（单柜上架）清该行任意下架标记。
     * 清标记即恢复下架前的账面数量与原售价（下架期间从未改过它们）。
     */
    @org.apache.ibatis.annotations.Update(
            "<script>UPDATE device_sku_inventory SET off_shelf_at = NULL, off_shelf_scope = NULL, "
                    + "off_shelf_by_user_id = NULL, version = version + 1, updated_at = NOW() "
                    + "WHERE device_id = #{deviceId} AND sku_id = #{skuId} AND off_shelf_at IS NOT NULL"
                    + "<if test=\"onlyStore\"> AND off_shelf_scope = 'STORE'</if></script>")
    int clearOffShelf(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                      @org.apache.ibatis.annotations.Param("skuId") String skuId,
                      @org.apache.ibatis.annotations.Param("onlyStore") boolean onlyStore);

    /** V677：柜内已下架 SKU 集合（可售判定入口排除用）。 */
    @org.apache.ibatis.annotations.Select(
            "SELECT sku_id FROM device_sku_inventory WHERE device_id = #{deviceId} AND off_shelf_at IS NOT NULL")
    List<String> findOffShelfSkuIds(@org.apache.ibatis.annotations.Param("deviceId") String deviceId);

    /** V677：多柜批量取已下架行（只回 device_id/sku_id），供目录/补货建议等批量过滤，避免逐柜 N+1。空集合守卫 1=0，禁生成 IN ()。 */
    @org.apache.ibatis.annotations.Select(
            "<script>SELECT device_id AS deviceId, sku_id AS skuId FROM device_sku_inventory "
                    + "WHERE off_shelf_at IS NOT NULL "
                    + "<choose><when test=\"deviceIds != null and deviceIds.size() > 0\">AND device_id IN "
                    + "<foreach collection=\"deviceIds\" item=\"id\" open=\"(\" separator=\",\" close=\")\">#{id}</foreach>"
                    + "</when><otherwise>AND 1 = 0</otherwise></choose></script>")
    List<DeviceSkuInventory> findOffShelfRowsByDeviceIds(
            @org.apache.ibatis.annotations.Param("deviceIds") Collection<String> deviceIds);

    /** V677：按柜集合 + 单 SKU 在 SQL 侧下推过滤（替代拉全量 SKU 台账再内存筛 SKU，STORE 范围用）。 */
    @org.apache.ibatis.annotations.Select(
            "<script>SELECT * FROM device_sku_inventory "
                    + "WHERE sku_id = #{skuId} "
                    + "<choose><when test=\"deviceIds != null and deviceIds.size() > 0\">AND device_id IN "
                    + "<foreach collection=\"deviceIds\" item=\"id\" open=\"(\" separator=\",\" close=\")\">#{id}</foreach>"
                    + "</when><otherwise>AND 1 = 0</otherwise></choose>"
                    + " ORDER BY device_id ASC</script>")
    List<DeviceSkuInventory> findRowsByDeviceIdsAndSkuId(
            @org.apache.ibatis.annotations.Param("deviceIds") Collection<String> deviceIds,
            @org.apache.ibatis.annotations.Param("skuId") String skuId);

    private static DeviceSkuInventoryId asCompositeId(Serializable id) {
        if (id instanceof DeviceSkuInventoryId cid) {
            return cid;
        }
        return null;
    }

    /**
     * 集群就绪 P-1：汇总台账<b>单语句原子扣减</b>（DB 层兜底，勿改回「读→算→写」）。
     *
     * <p>返回影响行数：1 = 扣减成功；0 = 现存不足或行不存在。{@code quantity >= take}
     * 谓词与扣减同一条 UPDATE，无检查-写入间隙；配合 V457 的
     * {@code chk_device_sku_inventory_qty_nonneg} 构成双保险。</p>
     *
     * <p>R18-5（四端审计 2026-11-12）：{@code version} 必须<b>在此处递增</b>——
     * {@code syncAggregateInventory} 的「读实体→汇总→save」走 {@code eq(version)} 实体级 CAS，
     * 本语句若不递增 version，CAS 对算术扣减失明，会把刚扣掉的量按旧快照写回（丢扣）。</p>
     */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_inventory SET quantity = quantity - #{take}, version = version + 1, updated_at = NOW() "
                    + "WHERE device_id = #{deviceId} AND sku_id = #{skuId} AND quantity >= #{take}")
    int deductQuantityAtomic(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                             @org.apache.ibatis.annotations.Param("skuId") String skuId,
                             @org.apache.ibatis.annotations.Param("take") int take);

    /** 同上：单语句原子累加（回库/增量），行不存在返回 0（调用方决定是否建档）。version 同步递增（R18-5）。 */
    @org.apache.ibatis.annotations.Update(
            "UPDATE device_sku_inventory SET quantity = quantity + #{add}, version = version + 1, updated_at = NOW() "
                    + "WHERE device_id = #{deviceId} AND sku_id = #{skuId}")
    int increaseQuantityAtomic(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                               @org.apache.ibatis.annotations.Param("skuId") String skuId,
                               @org.apache.ibatis.annotations.Param("add") int add);

    /**
     * R18-4（四端审计 2026-11-12）：增量建档<b>单语句 upsert</b>。此前「行缺失→INSERT→
     * catch DuplicateKeyException→再 UPDATE」在 PG 下必然失败：唯一键冲突后事务进入
     * aborted（25P02），同事务第二条 UPDATE 抛「current transaction is aborted」，
     * 整笔回补 500 且增量丢失。INSERT…ON CONFLICT DO UPDATE 把建档与累加合成一个原子点，
     * 无「检查-写入」间隙，并发建档双方都成功且终量=两笔之和。返回恒 1（插入或更新都算）。
     * 默认 capacity=20 / low_threshold=2 与 {@code InventoryService#applyDelta} 原 Java 建档口径一致。
     */
    @org.apache.ibatis.annotations.Update(
            "INSERT INTO device_sku_inventory (device_id, sku_id, quantity, capacity, low_threshold, version, updated_at) "
                    + "VALUES (#{deviceId}, #{skuId}, #{add}, 20, 2, 0, NOW()) "
                    + "ON CONFLICT (device_id, sku_id) DO UPDATE SET "
                    + "quantity = device_sku_inventory.quantity + EXCLUDED.quantity, "
                    + "version = device_sku_inventory.version + 1, "
                    + "updated_at = NOW()")
    int upsertIncreaseQuantity(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                               @org.apache.ibatis.annotations.Param("skuId") String skuId,
                               @org.apache.ibatis.annotations.Param("add") int add);
}
