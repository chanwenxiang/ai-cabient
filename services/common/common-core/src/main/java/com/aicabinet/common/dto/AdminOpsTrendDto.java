package com.aicabinet.common.dto;

import java.util.List;

public record AdminOpsTrendDto(
        List<AdminOpsDailyDto> last7Days,
        /** 第15轮：会话样本被上限截断时为 true——此前 LIMIT 5000 静默截断，
         *  趋势读数与全量无从区分（且按 updated_at 正序取，丢的是最新天）。 */
        boolean truncated
) {
    /** 兼容旧构造点：未声明截断即按未截断。 */
    public AdminOpsTrendDto(List<AdminOpsDailyDto> last7Days) {
        this(last7Days, false);
    }
}
