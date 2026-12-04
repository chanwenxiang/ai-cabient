package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

@TableName("finance_margin_daily_lock")
@Getter
@Setter
public class FinanceMarginDailyLock {
    @TableId(type = IdType.INPUT)
    private LocalDate bizDate;
    private long revenueCents;
    private long cogsCents;
    private long marginCents;
    private long writeOffCents;
    private long orderCount;
    private Instant lockedAt;
    private Long lockedBy;
    /**
     * 口径版本（V545 / P1-39）：这条记录是用哪个营收口径算出来的。
     *
     * <p>历史日只读锁定值、不再回算，所以口径一改历史就不可重算 —— 有了这一列，
     * 「趋势线在切换点断掉」变成可识别的事实，而不是靠锁文件时间猜。
     * 当前值 {@code v1-gross-no-refund} = {@code SUM(total_amount_cents)} 无状态过滤、不减退款。</p>
     */
    private String formulaVersion;

}
