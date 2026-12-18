package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("approval_definition")
@Getter
@Setter
public class ApprovalDefinition {
    @TableId(type = IdType.AUTO)
    private Long defId;
    private String bizType;
    private String defName;
    private Boolean enabled = true;
    /** N2：资金/承诺类定义置 true——空审批人节点禁止回退提交人自审（fail-closed）。 */
    private Boolean noSelfApproval = false;
    private String remark;
    private Instant createdAt = Instant.now();
}
