package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Data;

/** 将邑多柜同步上架异步任务状态（V587，B-1：跨实例/重启可查询）。 */
@Data
@TableName("jiangyi_multi_shelf_job")
public class JiangyiMultiShelfJob {

    @TableId(type = IdType.INPUT)
    private String jobId;

    private Long operatorId;

    private String skuId;

    private String skuName;

    private String barCode;

    private Integer floorNum;

    private Integer requestedDevices;

    private String status;

    private String devicesJson;

    private Long createdAtMs;

    private Instant createdAt;

    private Instant updatedAt;
}
