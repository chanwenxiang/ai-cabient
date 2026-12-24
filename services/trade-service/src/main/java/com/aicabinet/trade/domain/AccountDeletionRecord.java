package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 注销留痕（V606，第二轮审查 #13）：只存标识的 HMAC-SHA256 哈希（pepper=JWT_SECRET，
 * 橙项B-4；存量无盐 SHA-256 行冷却判定双读兼容），不存明文手机号/openid，
 * 用途仅为「注销后重注册新人冷却期」判定。identity_type ∈ PHONE / WX_OPENID。
 */
@TableName("account_deletion_record")
@Getter
@Setter
public class AccountDeletionRecord {

    @TableId(type = IdType.AUTO)
    private Long recordId;

    private Long userId;

    private String identityType;

    private String identityHash;

    private Instant deletedAt;

    private Instant createdAt = Instant.now();
}
