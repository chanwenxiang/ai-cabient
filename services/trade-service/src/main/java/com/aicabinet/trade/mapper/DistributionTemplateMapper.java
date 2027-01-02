package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DistributionTemplate;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface DistributionTemplateMapper extends BaseTradeMapper<DistributionTemplate> {

    @Select("""
            <script>
            SELECT t.template_id, t.template_name, t.owner_type, t.owner_merchant_id,
                   t.remark, t.created_at, t.updated_at,
                   m.merchant_name AS owner_merchant_name,
                   COALESCE(agg.item_count, 0) AS item_count
            FROM distribution_template t
            LEFT JOIN merchant m ON m.merchant_id = t.owner_merchant_id
            LEFT JOIN (
                SELECT template_id, COUNT(*) AS item_count
                FROM distribution_template_item
                GROUP BY template_id
            ) agg ON agg.template_id = t.template_id
            WHERE t.deleted = FALSE
            <if test="ownerType != null and ownerType != ''">
              AND t.owner_type = #{ownerType}
            </if>
            <if test="merchantIdFilter != null and merchantIdFilter != ''">
              AND t.owner_merchant_id = #{merchantIdFilter}
            </if>
            <if test="keywordPattern != null and keywordPattern != ''">
              AND (t.template_name ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(t.remark, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(t.owner_merchant_id, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(m.merchant_name, '') ILIKE #{keywordPattern} ESCAPE '\\')
            </if>
            <if test="merchantScope != null">
              AND (t.owner_type = 'PLATFORM'
                   <choose>
                     <when test="merchantScope.size() > 0">
                       OR (t.owner_type = 'MERCHANT' AND t.owner_merchant_id IN
                           <foreach collection="merchantScope" item="mid" open="(" separator="," close=")">#{mid}</foreach>)
                     </when>
                     <otherwise></otherwise>
                   </choose>
              )
            </if>
            ORDER BY t.updated_at DESC, t.template_id DESC
            </script>
            """)
    Page<DistributionTemplateRow> searchPage(Page<DistributionTemplateRow> page,
                                             @Param("ownerType") String ownerType,
                                             @Param("merchantIdFilter") String merchantIdFilter,
                                             @Param("keywordPattern") String keywordPattern,
                                             @Param("merchantScope") Collection<String> merchantScope);

    /** 导出与列表同筛选同排序：一模板多行（模板头 × 商品行），上限由调用方显式判定。 */
    @Select("""
            <script>
            SELECT t.template_id, t.template_name, t.owner_type, t.owner_merchant_id,
                   m.merchant_name AS owner_merchant_name, t.remark AS template_remark, t.created_at,
                   ti.item_id, ti.library_item_id, ti.price_cents, ti.capacity, ti.sort_order,
                   i.sku_id, i.display_name, i.price_cents AS library_price_cents,
                   i.capacity AS library_capacity, s.sku_name, s.price_cents AS catalog_price_cents,
                   i.status AS library_status, i.deleted AS library_deleted,
                   i.owner_type AS library_owner_type, i.owner_merchant_id AS library_owner_merchant_id
            FROM distribution_template t
            LEFT JOIN merchant m ON m.merchant_id = t.owner_merchant_id
            LEFT JOIN distribution_template_item ti ON ti.template_id = t.template_id
            LEFT JOIN product_library_item i ON i.item_id = ti.library_item_id
            LEFT JOIN sku_catalog s ON s.sku_id = i.sku_id
            WHERE t.deleted = FALSE
            <if test="ownerType != null and ownerType != ''">
              AND t.owner_type = #{ownerType}
            </if>
            <if test="merchantIdFilter != null and merchantIdFilter != ''">
              AND t.owner_merchant_id = #{merchantIdFilter}
            </if>
            <if test="keywordPattern != null and keywordPattern != ''">
              AND (t.template_name ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(t.remark, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(t.owner_merchant_id, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(m.merchant_name, '') ILIKE #{keywordPattern} ESCAPE '\\')
            </if>
            <if test="merchantScope != null">
              AND (t.owner_type = 'PLATFORM'
                   <choose>
                     <when test="merchantScope.size() > 0">
                       OR (t.owner_type = 'MERCHANT' AND t.owner_merchant_id IN
                           <foreach collection="merchantScope" item="mid" open="(" separator="," close=")">#{mid}</foreach>)
                     </when>
                     <otherwise></otherwise>
                   </choose>
              )
            </if>
            ORDER BY t.updated_at DESC, t.template_id DESC, ti.sort_order ASC, ti.item_id ASC
            LIMIT #{limit}
            </script>
            """)
    List<DistributionTemplateExportRow> searchExportRows(@Param("ownerType") String ownerType,
                                                         @Param("merchantIdFilter") String merchantIdFilter,
                                                         @Param("keywordPattern") String keywordPattern,
                                                         @Param("merchantScope") Collection<String> merchantScope,
                                                         @Param("limit") int limit);
}
