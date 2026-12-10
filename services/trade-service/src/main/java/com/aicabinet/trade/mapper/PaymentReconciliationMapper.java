package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PaymentReconciliation;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PaymentReconciliationMapper extends BaseTradeMapper<PaymentReconciliation> {

    default List<PaymentReconciliation> findByReconDateBetweenOrderByReconDateDesc(LocalDate from, LocalDate to) {
    return selectList(Wrappers.<PaymentReconciliation>lambdaQuery().between(PaymentReconciliation::getReconDate, from, to).orderByDesc(PaymentReconciliation::getReconDate));
    }

    default Optional<PaymentReconciliation> findByReconDateAndChannel(LocalDate reconDate, String channel) {
    return Optional.ofNullable(selectOne(Wrappers.<PaymentReconciliation>lambdaQuery().eq(PaymentReconciliation::getReconDate, reconDate).eq(PaymentReconciliation::getChannel, channel)));
    }

    default List<PaymentReconciliation> findTop10ByStatusOrderByCompletedAtDesc(String status) {
    return selectList(Wrappers.<PaymentReconciliation>lambdaQuery().eq(PaymentReconciliation::getStatus, status).orderByDesc(PaymentReconciliation::getCompletedAt).last("LIMIT 10"));
    }

    default long countByStatus(String status) {
    Long c = selectCount(Wrappers.<PaymentReconciliation>lambdaQuery().eq(PaymentReconciliation::getStatus, status));
    return c == null ? 0 : c;
    }

    /**
     * 2026-12-10 复审 #23：当日对账的<b>事务级互斥锁</b>（PG advisory xact lock，随事务提交/回滚释放）。
     *
     * <p>原实现只有分布式锁 {@code tryLock/unlock}，且解锁在方法 finally —— 而方法体是
     * {@code @Transactional}，解锁时刻早于事务提交。第二个执行体（定时任务撞上运营「立即对账」）
     * 会在这个窗口里进来：{@code deleteByReconId} 看不到未提交的明细 ⇒ 同一份对账的明细被导入两遍，
     * 页面上重复、matched 计数翻倍。本锁由数据库持有，释放点 = 事务边界，窗口消失。
     *
     * <p>与分布式锁并存（前者防跨实例重复执行，后者堵事务窗口）；键与分布式锁同构：{@code date:channel}。
     *
     * <p>用 {@code try} 版本：已被别的事务持有时立刻返回 false，调用方按 409 快速失败。
     * 阻塞版会让「立即对账」一直挂到网关超时，把「处理中」变成一次假超时。
     */
    @Select("SELECT pg_try_advisory_xact_lock(hashtextextended(concat(#{date}, ':', #{channel}), 0))")
    Boolean tryLockDailyRecon(@Param("date") String date, @Param("channel") String channel);

    /** page 为 0-based。 */
    default Page<PaymentReconciliation> searchPage(LocalDate from, LocalDate to, String channel,
                                                     String status, String keyword, int page, int size) {
        var q = Wrappers.<PaymentReconciliation>lambdaQuery()
                .between(PaymentReconciliation::getReconDate, from, to)
                .orderByDesc(PaymentReconciliation::getReconDate);
        if (channel != null && !channel.isBlank()) {
            q.eq(PaymentReconciliation::getChannel, channel.trim().toUpperCase());
        }
        if (status != null && !status.isBlank()) {
            q.eq(PaymentReconciliation::getStatus, status.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            q.and(w -> w.apply("CAST(recon_id AS TEXT) LIKE {0}", "%" + kw + "%")
                    .or().apply("recon_date::text LIKE {0}", "%" + kw + "%")
                    .or().like(PaymentReconciliation::getChannel, kw));
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }

}
