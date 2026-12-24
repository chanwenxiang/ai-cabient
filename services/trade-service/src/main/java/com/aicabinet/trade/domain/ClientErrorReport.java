package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 前端异常聚合行（V597）。按 (app, fingerprint) 唯一：同指纹只留一行样本，
 * 累计次数与首末见时间随上报 upsert 推进，防匿名上报端点刷爆表。
 */
@TableName("client_error_report")
@Getter
@Setter
public class ClientErrorReport {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String app;

    private String fingerprint;

    private String kind;

    private String name;

    private String message;

    private String stackSample;

    private String route;

    private String info;

    private String release;

    private long totalCount;

    private Instant firstSeenAt;

    private Instant lastSeenAt;
}
