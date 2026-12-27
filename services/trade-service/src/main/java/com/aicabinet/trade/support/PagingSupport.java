package com.aicabinet.trade.support;

/**
 * 内存分页 offset 计算（第18轮 API 契约审查）。
 *
 * <p>各服务此前直接写 {@code int from = page * size}：page 只做了下限钳制、没有上限，
 * 调用方传 {@code page=2147483647&size=100} 时乘法溢出为负数，{@code subList(负数, ...)}
 * 抛 IndexOutOfBoundsException 并被全局处理成 500——合法形态的分页参数不该是服务端故障。
 * 超大页码的正确语义是「空页 + 真实 total」，与普通越界页一致。
 *
 * <p>本类只管 offset 的长整型安全计算；page/size 本身的钳制口径（0-based / 1-based、
 * size 上限）仍由各端点既有契约决定，不在此统一，避免静默改变存量客户端语义。
 * 基数约定与 1-based 例外清单（site-rent-bills / device-data-fee-bills /
 * finance/cabinet-monthly-pnl / device-rental/bills 共 4 处，其余主流 0-based）见
 * {@code com.aicabinet.common.dto.PageResult} 类注释——新增 1-based 端点须先登记。
 * {@link #offsetOneBased} 供 cabinet-monthly-pnl 这类内存分页用；另三处走
 * FeeBillMonthResolver.clampPage + mapper 分页，不经本类。
 */
public final class PagingSupport {

    private PagingSupport() {}

    /** 0-based 页码的 offset，钳制到 [0, total]。 */
    public static int offset(int page, int size, int total) {
        long offset = (long) Math.max(page, 0) * Math.max(size, 1);
        return (int) Math.min(offset, Math.max(total, 0));
    }

    /** 1-based 页码的 offset，钳制到 [0, total]。 */
    public static int offsetOneBased(int page, int size, int total) {
        long offset = (long) (Math.max(page, 1) - 1) * Math.max(size, 1);
        return (int) Math.min(offset, Math.max(total, 0));
    }
}
