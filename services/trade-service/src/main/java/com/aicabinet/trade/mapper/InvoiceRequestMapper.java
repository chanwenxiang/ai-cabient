package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.InvoiceRequest;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface InvoiceRequestMapper extends BaseTradeMapper<InvoiceRequest> {

    InvoiceRequest findByIdForUpdateRaw(@Param("invoiceId") Long invoiceId);

    default Optional<InvoiceRequest> findByIdForUpdate(Long invoiceId) {
        return Optional.ofNullable(findByIdForUpdateRaw(invoiceId));
    }

    InvoiceRequest findActiveByOrderIdForUpdateRaw(@Param("orderId") String orderId);

    default Optional<InvoiceRequest> findActiveByOrderIdForUpdate(String orderId) {
        return Optional.ofNullable(findActiveByOrderIdForUpdateRaw(orderId));
    }

    default List<InvoiceRequest> findByUserIdOrderByCreatedAtDesc(Long userId) {
        return selectList(Wrappers.<InvoiceRequest>lambdaQuery()
                .eq(InvoiceRequest::getUserId, userId)
                .orderByDesc(InvoiceRequest::getCreatedAt)
                .last("LIMIT 100"));
    }

    default Optional<InvoiceRequest> findActiveByOrderId(String orderId) {
        return Optional.ofNullable(selectOne(Wrappers.<InvoiceRequest>lambdaQuery()
                .eq(InvoiceRequest::getOrderId, orderId)
                .in(InvoiceRequest::getStatus, "PENDING", "ISSUED", "DELIVERED", "RED_FLUSH_PENDING")
                .last("LIMIT 1")));
    }

    /** V604：超承诺时限仍未交付（PENDING/ISSUED），供 OpsExceptionScannerService 建异常卡。 */
    default List<InvoiceRequest> findOverdueUndelivered(java.time.Instant now, int limit) {
        return selectList(Wrappers.<InvoiceRequest>lambdaQuery()
                .in(InvoiceRequest::getStatus, "PENDING", "ISSUED")
                .isNotNull(InvoiceRequest::getPromisedDeliverAt)
                .lt(InvoiceRequest::getPromisedDeliverAt, now)
                .orderByAsc(InvoiceRequest::getPromisedDeliverAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500))));
    }

    /** V604：已开具/已交付/待红冲的申请，扫描器与订单退款对账标记待红冲（覆盖全部退款路径）。 */
    default List<InvoiceRequest> findIssuedForRedFlushCheck(int limit) {
        return selectList(Wrappers.<InvoiceRequest>lambdaQuery()
                .in(InvoiceRequest::getStatus, "ISSUED", "DELIVERED", "RED_FLUSH_PENDING")
                .orderByAsc(InvoiceRequest::getInvoiceId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500))));
    }

    default List<InvoiceRequest> findByStatusOrderByCreatedAtDesc(String status, int limit) {
        var q = Wrappers.<InvoiceRequest>lambdaQuery().orderByDesc(InvoiceRequest::getCreatedAt);
        if (status != null && !status.isBlank()) {
            q.eq(InvoiceRequest::getStatus, status.trim().toUpperCase());
        }
        return selectList(q.last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    /** page 为 0-based。 */
    default Page<InvoiceRequest> search(String status, int page, int size) {
        return search(status, null, page, size);
    }

    /** keyword 只匹配申请号/订单号/用户ID/抬头；税号/邮箱不参与（防 oracle），通配符转义。 */
    default Page<InvoiceRequest> search(String status, String keyword, int page, int size) {
        var q = Wrappers.<InvoiceRequest>lambdaQuery().orderByDesc(InvoiceRequest::getCreatedAt);
        if (status != null && !status.isBlank()) {
            q.eq(InvoiceRequest::getStatus, status.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("CAST(invoice_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("order_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("CAST(user_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("title ILIKE {0} ESCAPE '\\'", like));
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }
}
