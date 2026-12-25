package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Data;

@Data
@TableName("user_info")
public class UserInfo {

    @TableId(type = IdType.INPUT)
    private Long userId;

    private String phoneNumber;

    private String name;

    /** 运营账号联系邮箱（个人中心可改） */
    private String email;

    /** 头像 / Logo URL（个人中心可改） */
    private String avatarUrl;

    private boolean verified;

    /** 消费者小程序 OpenID（消费者 appid 签发）。 */
    private String wxOpenId;

    /** 商户小程序 OpenID（商户 appid 签发），不得与消费者 OpenID 共用。 */
    private String wxMerchantOpenId;

    private String wxConsumerAppId;

    private String wxMerchantAppId;

    private String wxOfficialOpenId;

    private String wxOfficialAppId;

    private Instant wxOfficialBoundAt;

    /** 微信昵称：wx.login 不回传，由用户在「我的」页自助填写（openid 用户的可辨识身份）。 */
    private String nickname;

    private String passwordHash;

    /** 首次登录强制改密：true=当前为系统下发的临时密码，登录后须先改密方可使用业务接口（V585）。 */
    private boolean mustChangePassword;

    /** ACTIVE(正常) / INACTIVE(运营封禁) / DELETED(AU-149 账号注销匿名化，AccountService 写入、登录闸门拒绝)；
     *  值域钉在 DB CHECK chk_user_info_status（V474）与字典族 user_account_status。 */
    private String status = "ACTIVE";

    /**
     * 账号类型：CONSUMER / OPERATOR。
     * 鉴权以本字段为准；为 null/空时回退 userId 号段（兼容旧数据与单测）。
     */
    private String accountType;

    private boolean payscoreEnabled;

    private String payscoreContractId;

    private String alipayAgreementId;

    private String alipayUserId;

    /** 运营账号 TOTP 密钥密文（V623：PayoutFieldCipher AES-256-GCM，Base32 明文不落库） */
    private String totpSecret;

    /** 是否已启用运营双因子认证 */
    private boolean totpEnabled;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;

    @TableLogic(value = "false", delval = "true")
    @TableField("is_deleted")
    private Boolean deleted;

}
