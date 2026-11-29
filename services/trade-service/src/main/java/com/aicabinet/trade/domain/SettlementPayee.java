package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@TableName("settlement_payee")
@Getter
@Setter
public class SettlementPayee {
    @TableId(type = IdType.AUTO)
    private Long payeeId;
    private String payeeType;
    private String category;
    private String payeeName;
    private String supplierId;
    private Long siteContractId;
    private String deviceId;
    private String contactName;
    private String contactPhone;
    private String status;
    private String remark;
    private Long createdBy;
    private Long updatedBy;
    private Instant createdAt;
    private Instant updatedAt;
}
