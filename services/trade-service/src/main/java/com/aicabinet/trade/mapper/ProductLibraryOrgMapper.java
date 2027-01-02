package com.aicabinet.trade.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ProductLibraryOrgMapper {

    @Select("""
            SELECT item_id, merchant_id
            FROM product_library_org
            WHERE item_id = #{itemId}
            ORDER BY merchant_id
            """)
    List<ProductLibraryOrgRow> findByItemId(@Param("itemId") Long itemId);

    @Select("""
            <script>
            SELECT item_id, merchant_id
            FROM product_library_org
            WHERE item_id IN
            <foreach collection="itemIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY item_id, merchant_id
            </script>
            """)
    List<ProductLibraryOrgRow> findByItemIds(@Param("itemIds") Collection<Long> itemIds);

    @Insert("""
            INSERT INTO product_library_org (item_id, merchant_id)
            VALUES (#{itemId}, #{merchantId})
            ON CONFLICT DO NOTHING
            """)
    int insertIfAbsent(@Param("itemId") Long itemId, @Param("merchantId") String merchantId);

    @Delete("DELETE FROM product_library_org WHERE item_id = #{itemId}")
    int deleteByItemId(@Param("itemId") Long itemId);
}
