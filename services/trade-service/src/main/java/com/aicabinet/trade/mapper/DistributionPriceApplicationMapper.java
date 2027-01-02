package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DistributionPriceApplication;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface DistributionPriceApplicationMapper {

    @Insert("""
            INSERT INTO distribution_price_application
                (template_id, device_id, sku_id, library_item_id, price_cents, applied_at)
            VALUES (#{templateId}, #{deviceId}, #{skuId}, #{libraryItemId}, #{priceCents}, now())
            ON CONFLICT (template_id, device_id, sku_id) DO UPDATE
               SET library_item_id = EXCLUDED.library_item_id,
                   price_cents = EXCLUDED.price_cents,
                   applied_at = now()
            """)
    int upsert(@Param("templateId") Long templateId,
               @Param("deviceId") String deviceId,
               @Param("skuId") String skuId,
               @Param("libraryItemId") Long libraryItemId,
               @Param("priceCents") int priceCents);

    @Select("""
            SELECT template_id, device_id, sku_id, library_item_id, price_cents, applied_at
            FROM distribution_price_application
            WHERE template_id = #{templateId} AND device_id = #{deviceId} AND sku_id = #{skuId}
            """)
    DistributionPriceApplication findByTemplateDeviceSku(@Param("templateId") Long templateId,
                                                          @Param("deviceId") String deviceId,
                                                          @Param("skuId") String skuId);

    @Select("""
            SELECT template_id, device_id, sku_id, library_item_id, price_cents, applied_at
            FROM distribution_price_application
            WHERE template_id = #{templateId} AND sku_id = #{skuId}
            """)
    List<DistributionPriceApplication> findByTemplateIdAndSkuId(@Param("templateId") Long templateId,
                                                                 @Param("skuId") String skuId);

    @Select("""
            SELECT template_id, device_id, sku_id, library_item_id, price_cents, applied_at
            FROM distribution_price_application
            WHERE template_id = #{templateId}
            """)
    List<DistributionPriceApplication> findByTemplateId(@Param("templateId") Long templateId);

    @Select("""
            SELECT template_id, device_id, sku_id, library_item_id, price_cents, applied_at
            FROM distribution_price_application
            WHERE library_item_id = #{libraryItemId}
            """)
    List<DistributionPriceApplication> findByLibraryItemId(@Param("libraryItemId") Long libraryItemId);

    @Delete("""
            DELETE FROM distribution_price_application
            WHERE template_id = #{templateId} AND device_id = #{deviceId} AND sku_id = #{skuId}
            """)
    int deleteByTemplateDeviceSku(@Param("templateId") Long templateId,
                                  @Param("deviceId") String deviceId,
                                  @Param("skuId") String skuId);

    @Delete("DELETE FROM distribution_price_application WHERE template_id = #{templateId}")
    int deleteByTemplateId(@Param("templateId") Long templateId);
}
