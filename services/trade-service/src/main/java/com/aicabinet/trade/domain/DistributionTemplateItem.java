package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 铺货模板商品行（CB-109，V679）：引用商品库条目；priceCents/capacity 可覆盖，
 * 为空时铺货回落条目/目录原价/默认 8。
 */
@TableName("distribution_template_item")
@Getter
@Setter
public class DistributionTemplateItem {

    @TableId(type = IdType.AUTO)
    private Long itemId;

    private Long templateId;

    private Long libraryItemId;

    private Integer priceCents;

    private Integer capacity;

    private int sortOrder;
}
