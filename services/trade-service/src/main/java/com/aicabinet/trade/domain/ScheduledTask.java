package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("scheduled_task")
@Getter
@Setter
public class ScheduledTask {

    @TableId(type = IdType.INPUT)
    private String taskKey;

    private String taskName;
    private String taskGroup;
    private String scheduleDesc;
    private Boolean enabled;
    private Instant lastRunAt;
    private String lastResult;
    private String lastMessage;
    private Long lastDurationMs;
    private String remark;
    /**
     * 语义收口（无 enabled_at/created_at 列）：只在建行、启停状态真变、真实执行
     * 落痕（finish）时推进；markSkipped 与改名/说明/备注等配置编辑刻意不刷它。
     * 超期看护拿它作「刚种子/刚启用」的 NEVER_RUN 宽限起点——任何新写路径
     * （含迁移 SQL 的配置订正）若顺手 {@code updated_at = NOW()}，都会给从未
     * 执行的任务续期宽限、掩盖真停摆，新增写路径前先核对这条不变量。
     */
    private Instant updatedAt;

}
