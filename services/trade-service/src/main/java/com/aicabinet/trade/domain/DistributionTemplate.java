package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 铺货模板头（CB-109，V679）：平台/商户自有，一键铺货到多柜。 */
@TableName("distribution_template")
@Getter
@Setter
public class DistributionTemplate {

    public static final String OWNER_PLATFORM = "PLATFORM";
    public static final String OWNER_MERCHANT = "MERCHANT";

    @TableId(type = IdType.AUTO)
    private Long templateId;

    private String templateName;

    private String ownerType = OWNER_PLATFORM;

    private String ownerMerchantId;

    private String remark;

    private Long createdBy;

    private Instant createdAt;

    private Long updatedBy;

    private Instant updatedAt;

    @TableLogic(value = "false", delval = "true")
    private Boolean deleted;
}
