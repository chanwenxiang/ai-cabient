package com.aicabinet.common.dto;

import java.util.List;

/**
 * 备货单列表分页壳（CB-104，2026-12-15 第二轮/第三轮审查 P2-1）。
 *
 * <p>原先 {@code GET /prep-orders} 直接返回数组，服务层再固定 {@code limit 200}：
 * 超过 200 张时页面拿到的就是「前 200 张」，既少算又看不出来。现在把窗口诚实性放到契约里：
 * <ul>
 *   <li>{@code total}：该状态下数据范围内的全量条数（不受窗口影响，单独 count）；</li>
 *   <li>{@code truncated}：{@code items} 只是前 N 条时为 true，页面必须显式提示「还有更多」。</li>
 * </ul>
 */
public record MerchantPrepOrderListDto(
        List<MerchantPrepOrderDto> items,
        int total,
        boolean truncated
) {}
