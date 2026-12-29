package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SettlementPayee;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Mapper
public interface SettlementPayeeMapper extends BaseTradeMapper<SettlementPayee> {
    SettlementPayee findByIdForUpdateRaw(@Param("payeeId") Long payeeId);

    default Optional<SettlementPayee> findByIdForUpdate(Long payeeId) {
        return Optional.ofNullable(findByIdForUpdateRaw(payeeId));
    }

    /**
     * 5-3：过滤/数据范围/排序全部下推 SQL。旧版 search() 全量拉回后在内存
     * 过滤+subList 分页（无 SQL LIMIT/count，前端还只能页内排序）。
     * allowedDeviceIds：null=全局不限，空集=OPERATOR/SITE 一律不可见
     * （SUPPLIER/OTHER 无柜机绑定仍可见，与原内存口径一致，fail-closed）。
     * SITE 的绑定柜机经 site_contract 子查询判定，合同缺失即不可见。
     */
    default List<SettlementPayee> searchFiltered(String category, String status, String keyword,
                                                String supplierId, Long siteContractId,
                                                String deviceId,
                                                Collection<String> allowedDeviceIds,
                                                boolean ascending) {
        return selectList(buildQuery(category, status, keyword, supplierId, siteContractId,
                deviceId, allowedDeviceIds, ascending));
    }

    /** page 为 0-based；selectPage 走 SQL LIMIT + COUNT，不再内存切片。 */
    default Page<SettlementPayee> searchPage(String category, String status, String keyword,
                                            String supplierId, Long siteContractId,
                                            String deviceId,
                                            Collection<String> allowedDeviceIds,
                                            boolean ascending, int page, int size) {
        return selectPage(new Page<>(page + 1L, size),
                buildQuery(category, status, keyword, supplierId, siteContractId,
                        deviceId, allowedDeviceIds, ascending));
    }

    private static LambdaQueryWrapper<SettlementPayee> buildQuery(
            String category, String status, String keyword,
            String supplierId, Long siteContractId, String deviceId,
            Collection<String> allowedDeviceIds, boolean ascending) {
        LambdaQueryWrapper<SettlementPayee> q = Wrappers.<SettlementPayee>lambdaQuery()
                .eq(category != null && !category.isBlank(), SettlementPayee::getCategory, category)
                .eq(status != null && !status.isBlank(), SettlementPayee::getStatus, status)
                .eq(supplierId != null && !supplierId.isBlank(),
                        SettlementPayee::getSupplierId, supplierId == null ? null : supplierId.trim())
                .eq(siteContractId != null, SettlementPayee::getSiteContractId, siteContractId);
        if (keyword != null && !keyword.isBlank()) {
            // LIKE 通配符转义：keyword=%/_ 不得变成全表匹配（PostgreSQL 默认转义符为反斜杠）。
            String like = "%" + keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("payee_name ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("contact_name ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("contact_phone ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("CAST(payee_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("supplier_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("CAST(site_contract_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("device_id ILIKE {0} ESCAPE '\\'", like));
        }
        if (deviceId != null && !deviceId.isBlank()) {
            String bound = deviceId.trim();
            q.and(w -> w
                    .and(x -> x.eq(SettlementPayee::getCategory, "OPERATOR")
                            .eq(SettlementPayee::getDeviceId, bound))
                    .or(x -> x.eq(SettlementPayee::getCategory, "SITE")
                            .apply("site_contract_id IN (SELECT contract_id FROM site_contract"
                                    + " WHERE device_id = {0})", bound)));
        }
        if (allowedDeviceIds != null) {
            if (allowedDeviceIds.isEmpty()) {
                q.notIn(SettlementPayee::getCategory, "OPERATOR", "SITE");
            } else {
                StringBuilder placeholders = new StringBuilder();
                for (int i = 0; i < allowedDeviceIds.size(); i++) {
                    placeholders.append(i == 0 ? "{" : ",{").append(i).append('}');
                }
                q.and(w -> w
                        .notIn(SettlementPayee::getCategory, "OPERATOR", "SITE")
                        .or(x -> x.eq(SettlementPayee::getCategory, "OPERATOR")
                                .in(SettlementPayee::getDeviceId, allowedDeviceIds))
                        .or(x -> x.eq(SettlementPayee::getCategory, "SITE")
                                .apply("site_contract_id IN (SELECT contract_id FROM site_contract"
                                                + " WHERE device_id IN (" + placeholders + "))",
                                        allowedDeviceIds.toArray())));
            }
        }
        if (ascending) {
            q.orderByAsc(SettlementPayee::getPayeeId);
        } else {
            q.orderByDesc(SettlementPayee::getPayeeId);
        }
        return q;
    }
}
