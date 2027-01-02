package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.DeviceSkuPriceId;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DeviceSkuPriceMapper extends BaseTradeMapper<DeviceSkuPrice> {

    DeviceSkuPrice findByDeviceIdAndSkuIdForUpdateRaw(
            @Param("deviceId") String deviceId, @Param("skuId") String skuId);

    default Optional<DeviceSkuPrice> findByDeviceIdAndSkuIdForUpdate(String deviceId, String skuId) {
        return Optional.ofNullable(findByDeviceIdAndSkuIdForUpdateRaw(deviceId, skuId));
    }

    /**
     * 铺货覆盖价幂等写入（CB-109）：仅在模板/条目解析出覆盖价时调用；
     * 价格与启用态已一致时 0 行（重复铺货幂等），否则 upsert 并 version+1。
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO device_sku_price (device_id, sku_id, price_cents, updated_at, updated_by_user_id, version, enabled)
            VALUES (#{deviceId}, #{skuId}, #{priceCents}, now(), #{operatorId}, 0, TRUE)
            ON CONFLICT (device_id, sku_id) DO UPDATE
               SET price_cents = EXCLUDED.price_cents,
                   updated_at = now(),
                   updated_by_user_id = EXCLUDED.updated_by_user_id,
                   version = device_sku_price.version + 1,
                   enabled = TRUE
             WHERE device_sku_price.price_cents <> EXCLUDED.price_cents
                OR device_sku_price.enabled = FALSE
            """)
    int upsertPriceIfChanged(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                             @org.apache.ibatis.annotations.Param("skuId") String skuId,
                             @org.apache.ibatis.annotations.Param("priceCents") int priceCents,
                             @org.apache.ibatis.annotations.Param("operatorId") Long operatorId);

    /** 清除铺货覆盖价：仅当设备当前价仍等于铺货台账记录价时删除，后续人工改价不被误删。 */
    @org.apache.ibatis.annotations.Delete("""
            DELETE FROM device_sku_price
            WHERE device_id = #{deviceId} AND sku_id = #{skuId} AND price_cents = #{priceCents}
            """)
    int deleteIfPriceMatches(@org.apache.ibatis.annotations.Param("deviceId") String deviceId,
                             @org.apache.ibatis.annotations.Param("skuId") String skuId,
                             @org.apache.ibatis.annotations.Param("priceCents") int priceCents);

    default List<DeviceSkuPrice> findByIdDeviceIdIn(Collection<String> deviceIds) {
        return selectList(Wrappers.<DeviceSkuPrice>lambdaQuery().in(DeviceSkuPrice::getDeviceId, deviceIds));
    }

    default List<DeviceSkuPrice> findByIdDeviceId(String deviceId) {
        return selectList(Wrappers.<DeviceSkuPrice>lambdaQuery().eq(DeviceSkuPrice::getDeviceId, deviceId));
    }

    default Optional<DeviceSkuPrice> findByDeviceIdAndSkuId(String deviceId, String skuId) {
        return Optional.ofNullable(selectOne(Wrappers.<DeviceSkuPrice>lambdaQuery()
                .eq(DeviceSkuPrice::getDeviceId, deviceId)
                .eq(DeviceSkuPrice::getSkuId, skuId)
                .last("LIMIT 1")));
    }

    /** Composite PK: (device_id, sku_id) — MyBatis-Plus selectById needs a single @TableId. */
    @Override
    default Optional<DeviceSkuPrice> findById(Serializable id) {
        DeviceSkuPriceId cid = asCompositeId(id);
        if (cid == null) {
            return Optional.empty();
        }
        return findByDeviceIdAndSkuId(cid.getDeviceId(), cid.getSkuId());
    }

    @Override
    default boolean existsById(Serializable id) {
        return findById(id).isPresent();
    }

    @Override
    default DeviceSkuPrice save(DeviceSkuPrice entity) {
        if (entity.getDeviceId() == null || entity.getSkuId() == null) {
            throw new IllegalArgumentException("deviceId and skuId are required for DeviceSkuPrice");
        }
        DeviceSkuPrice existing = selectOne(Wrappers.<DeviceSkuPrice>lambdaQuery()
                .eq(DeviceSkuPrice::getDeviceId, entity.getDeviceId())
                .eq(DeviceSkuPrice::getSkuId, entity.getSkuId())
                .last("LIMIT 1"));
        if (existing == null) {
            if (entity.getVersion() < 0) {
                entity.setVersion(0);
            }
            insert(entity);
        } else {
            long expected = entity.getVersion();
            entity.setVersion(expected + 1);
            int rows = update(entity, Wrappers.<DeviceSkuPrice>lambdaUpdate()
                    .eq(DeviceSkuPrice::getDeviceId, entity.getDeviceId())
                    .eq(DeviceSkuPrice::getSkuId, entity.getSkuId())
                    .eq(DeviceSkuPrice::getVersion, expected));
            if (rows == 0) {
                entity.setVersion(expected);
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        com.aicabinet.trade.support.ApiMessages.OPTIMISTIC_LOCK_CONFLICT);
            }
        }
        return entity;
    }

    @Override
    default void delete(DeviceSkuPrice entity) {
        if (entity == null || entity.getDeviceId() == null || entity.getSkuId() == null) {
            return;
        }
        delete(Wrappers.<DeviceSkuPrice>lambdaQuery()
                .eq(DeviceSkuPrice::getDeviceId, entity.getDeviceId())
                .eq(DeviceSkuPrice::getSkuId, entity.getSkuId()));
    }

    private static DeviceSkuPriceId asCompositeId(Serializable id) {
        if (id instanceof DeviceSkuPriceId cid) {
            return cid;
        }
        return null;
    }
}
