package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 商户备货单（CB-104，V567）。
 *
 * <p>旧模型把「确认生成」直接落成补货任务；新模型分两段：
 * 生成 = 一张 {@code DRAFT} 备货单（可改量/加品/移除），锁定 {@code LOCKED} 时才建补货任务与出库，
 * {@code CANCELLED} 用于整单作废。同柜只允许一张 DRAFT（部分唯一索引兜并发）。
 *
 * <p>2026-12-15（审查 P1，V568）：补 {@code COMPLETED} 终态 —— 补货任务完成后由
 * {@code ReplenishmentService} 按 task_id 回写。没有它时已锁定的单既撤不掉（任务已完成会 409）
 * 也关不掉，而汇总只认「未撤销」，拣货清单会把历史备完的量永久累加。
 */
@TableName("prep_order")
@Getter
@Setter
public class PrepOrder {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_LOCKED = "LOCKED";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    @TableId(type = IdType.AUTO)
    private Long prepOrderId;

    private String deviceId;

    private String merchantId;

    private String status = STATUS_DRAFT;

    private Long generatedBy;

    private Instant generatedAt;

    private Long lockedBy;

    private Instant lockedAt;

    private Long cancelledBy;

    private Instant cancelledAt;

    /** 收口人（补货任务完成时的操作人；系统回写可为空，V568） */
    private Long completedBy;

    /** 备货完成时间（补货任务完成时按 task_id 回写，V568） */
    private Instant completedAt;

    /** 锁定后生成的补货任务 ID（未锁定为 NULL） */
    private Long taskId;

    /** 锁定后生成的出库单 ID（分仓无可用库存时可能为 NULL） */
    private Long outboundId;

    private String remark;
}
