package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 铺货覆盖价应用台账（CB-109，V681）：模板实际写入设备覆盖价的来源凭证。 */
@TableName("distribution_price_application")
@Getter
@Setter
public class DistributionPriceApplication {

    private Long templateId;

    private String deviceId;

    private String skuId;

    private Long libraryItemId;

    private int priceCents;

    private Instant appliedAt;
}
