package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@TableName("settlement_payee_account")
@Getter
@Setter
public class SettlementPayeeAccount {
    @TableId(type = IdType.AUTO)
    private Long accountId;
    private Long payeeId;
    private String channel;
    private String accountType;
    private String accountName;
    private String accountNoCipher;
    private String accountNoMask;
    private String bankName;
    private String bankProvince;
    private String bankCity;
    private String bankBranch;
    private String bankCode;
    private Boolean isDefault;
    private String status;
    private Long createdBy;
    private Long updatedBy;
    private Instant createdAt;
    private Instant updatedAt;
}
