package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ProductLibraryItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;

@Mapper
public interface ProductLibraryItemMapper extends BaseTradeMapper<ProductLibraryItem> {

    /**
     * 商品库分页查询（关键词/归属/组织可见性全部下推 SQL）。
     *
     * <p>可见性：PLATFORM 条目按 includeInactivePlatform 决定是否滤掉 INACTIVE；
     * platformScoped=true 时还要求「无组织关联（全平台共享）或关联组织命中 merchantScope」；
     * MERCHANT 条目在 merchantScope != null 时限定归属商户（空集=不可见，fail-closed）。
     */
    @Select("""
            <script>
            SELECT i.item_id, i.owner_type, i.owner_merchant_id, i.sku_id, i.display_name,
                   i.price_cents, i.capacity, i.status, i.remark, i.created_at, i.updated_at,
                   s.sku_name, s.barcode, s.category, s.price_cents AS catalog_price_cents,
                   m.merchant_name AS owner_merchant_name
            FROM product_library_item i
            LEFT JOIN sku_catalog s ON s.sku_id = i.sku_id
            LEFT JOIN merchant m ON m.merchant_id = i.owner_merchant_id
            WHERE i.deleted = FALSE
            <if test="ownerType != null and ownerType != ''">
              AND i.owner_type = #{ownerType}
            </if>
            <if test="merchantIdFilter != null and merchantIdFilter != ''">
              AND i.owner_merchant_id = #{merchantIdFilter}
            </if>
            <if test="keywordPattern != null and keywordPattern != ''">
              AND (i.sku_id ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(i.display_name, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(s.sku_name, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(s.barcode, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(i.owner_merchant_id, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(m.merchant_name, '') ILIKE #{keywordPattern} ESCAPE '\\')
            </if>
            AND (
              (i.owner_type = 'PLATFORM'
               <if test="!includeInactivePlatform"> AND i.status = 'ACTIVE'</if>
               <if test="platformScoped">
                 AND (NOT EXISTS (SELECT 1 FROM product_library_org o WHERE o.item_id = i.item_id)
                      OR EXISTS (SELECT 1 FROM product_library_org o
                                 WHERE o.item_id = i.item_id
                                   AND o.merchant_id IN
                                   <foreach collection="merchantScope" item="mid" open="(" separator="," close=")">#{mid}</foreach>))
               </if>
              )
              OR (i.owner_type = 'MERCHANT'
                  <if test="merchantScope != null">
                    <choose>
                      <when test="merchantScope.size() > 0">
                        AND i.owner_merchant_id IN
                        <foreach collection="merchantScope" item="mid" open="(" separator="," close=")">#{mid}</foreach>
                      </when>
                      <otherwise>AND FALSE</otherwise>
                    </choose>
                  </if>
              )
            )
            ORDER BY i.updated_at DESC, i.item_id DESC
            </script>
            """)
    Page<ProductLibraryItemRow> searchPage(Page<ProductLibraryItemRow> page,
                                           @Param("ownerType") String ownerType,
                                           @Param("merchantIdFilter") String merchantIdFilter,
                                           @Param("keywordPattern") String keywordPattern,
                                           @Param("includeInactivePlatform") boolean includeInactivePlatform,
                                           @Param("platformScoped") boolean platformScoped,
                                           @Param("merchantScope") Collection<String> merchantScope);
}
