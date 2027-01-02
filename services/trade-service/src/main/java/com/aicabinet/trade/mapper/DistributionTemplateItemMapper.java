package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DistributionTemplateItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface DistributionTemplateItemMapper extends BaseTradeMapper<DistributionTemplateItem> {

    @Select("""
            SELECT ti.item_id, ti.template_id, ti.library_item_id, ti.price_cents, ti.capacity, ti.sort_order,
                   i.sku_id, i.display_name, i.price_cents AS library_price_cents,
                   i.capacity AS library_capacity, i.status AS library_status, i.deleted AS library_deleted,
                   i.owner_type AS library_owner_type, i.owner_merchant_id AS library_owner_merchant_id,
                   s.sku_name, s.barcode, s.image_url, s.price_cents AS catalog_price_cents
            FROM distribution_template_item ti
            LEFT JOIN product_library_item i ON i.item_id = ti.library_item_id
            LEFT JOIN sku_catalog s ON s.sku_id = i.sku_id
            WHERE ti.template_id = #{templateId}
            ORDER BY ti.sort_order ASC, ti.item_id ASC
            """)
    List<DistributionTemplateItemRow> findDetailRows(@Param("templateId") Long templateId);
}
