package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.Warehouse;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface WarehouseMapper extends BaseTradeMapper<Warehouse> {

    default java.util.Optional<Warehouse> findByIdForUpdate(String warehouseId) {
        return java.util.Optional.ofNullable(selectOne(Wrappers.<Warehouse>lambdaQuery()
                .eq(Warehouse::getWarehouseId, warehouseId)
                .last("FOR UPDATE")));
    }

    /** page 为 0-based。 */
    default Page<Warehouse> searchPage(String keyword, int page, int size) {
        return searchPage(keyword, page, size, null);
    }

    /**
     * 带仓库范围下推的分页（§11#83，2026-12-06）：{@code warehouseIds} 为 null 表示不限；
     * 空集合=零数据范围 ⇒ 直接返回空页（不走 IN () 空列表 SQL）。过滤在 DB 层完成，
     * total 为过滤后真值——不允许「取前 500 再内存过滤」（窗口截断 + total 失真）。
     */
    default Page<Warehouse> searchPage(String keyword, int page, int size, java.util.Collection<String> warehouseIds) {
        var query = Wrappers.<Warehouse>lambdaQuery().orderByAsc(Warehouse::getWarehouseId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            query.and(w -> w.like(Warehouse::getWarehouseId, kw)
                    .or().like(Warehouse::getWarehouseName, kw)
                    .or().like(Warehouse::getAddress, kw));
        }
        if (warehouseIds != null) {
            if (warehouseIds.isEmpty()) {
                Page<Warehouse> empty = new Page<>(page + 1L, size);
                empty.setTotal(0);
                empty.setRecords(java.util.List.of());
                return empty;
            }
            query.in(Warehouse::getWarehouseId, warehouseIds);
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

    /**
     * 负责人名下第一家启用仓（分仓日常采购默认入库）。
     *
     * <p>🔴 V412 起改查 {@code warehouse_manager}（多人集合）：原来读 {@code warehouse.manager_user_id}
     * 单值列，一仓换成第二个人后第一个人就直接丢掉采购/盘点入口。多仓时按仓号升序取第一，
     * 保证同一账号每次解析结果一致。
     */
    default java.util.Optional<Warehouse> findFirstActiveByManagerUserId(Long managerUserId) {
        if (managerUserId == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(selectFirstActiveByManagerUserId(managerUserId));
    }

    @Select("""
            SELECT w.warehouse_id, w.warehouse_name, w.address, w.status, w.created_at, w.manager_user_id,
                   w.operation_mode, w.merchant_id, w.line_leader_user_id
            FROM warehouse w
            JOIN warehouse_manager m ON m.warehouse_id = w.warehouse_id
            WHERE m.user_id = #{userId}
              AND w.status = 'ACTIVE'
              AND COALESCE(w.is_deleted, FALSE) = FALSE
            ORDER BY w.warehouse_id
            """)
    List<Warehouse> selectActiveByManagerUserId(@Param("userId") Long userId);

    default List<Warehouse> findActiveByManagerUserId(Long userId) {
        return userId == null ? List.of() : selectActiveByManagerUserId(userId);
    }

    @Select("""
            SELECT w.warehouse_id, w.warehouse_name, w.address, w.status, w.created_at, w.manager_user_id,
                   w.operation_mode, w.merchant_id, w.line_leader_user_id
            FROM warehouse w
            JOIN warehouse_manager m ON m.warehouse_id = w.warehouse_id
            WHERE m.user_id = #{userId}
              AND w.status = 'ACTIVE'
              AND COALESCE(w.is_deleted, FALSE) = FALSE
            ORDER BY w.warehouse_id
            LIMIT 1
            """)
    Warehouse selectFirstActiveByManagerUserId(@Param("userId") Long userId);

    /**
     * 批量查多个负责人名下的启用仓（用于外部导入读路径人员归仓批量解析，避免逐人逐行查库）。
     */
    @Select("""
            <script>
            SELECT m.user_id AS "userId", w.warehouse_id AS "warehouseId"
            FROM warehouse w
            JOIN warehouse_manager m ON m.warehouse_id = w.warehouse_id
            WHERE w.status = 'ACTIVE'
              AND COALESCE(w.is_deleted, FALSE) = FALSE
              AND m.user_id IN
              <foreach collection="userIds" item="uid" open="(" separator="," close=")">#{uid}</foreach>
            ORDER BY w.warehouse_id
            </script>
            """)
    List<WarehouseManagerRef> selectActiveWarehouseRefsByManagerUserIds(@Param("userIds") Collection<Long> userIds);

    /** 负责人-启用仓映射行（仅批量解析用，不承载完整 Warehouse 字段）。 */
    class WarehouseManagerRef {
        private Long userId;
        private String warehouseId;

        public WarehouseManagerRef() {
        }

        public WarehouseManagerRef(Long userId, String warehouseId) {
            this.userId = userId;
            this.warehouseId = warehouseId;
        }

        public Long getUserId() {
            return userId;
        }

        public void setUserId(Long userId) {
            this.userId = userId;
        }

        public String getWarehouseId() {
            return warehouseId;
        }

        public void setWarehouseId(String warehouseId) {
            this.warehouseId = warehouseId;
        }
    }
}
