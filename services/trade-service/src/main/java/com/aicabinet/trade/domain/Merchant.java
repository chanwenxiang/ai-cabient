package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("merchant")
@Getter
@Setter
public class Merchant {

    @TableId(type = IdType.INPUT)
    private String merchantId;

    private String merchantName;

    private String contactPhone;

    /**
     * 主联系人姓名（`merchant.contact_name`）。
     * 2026-12-01：库里早有此列，但实体与 {@code MerchantDto} 都没映射 ⇒ 后台「商户与分账」
     * 的联系人列恒空（D2 假表格扫描发现）。此处补齐读映射；写入仍走既有保存链路。
     */
    private String contactName;

    /**
     * 平台分账费率（万分比）。2026-10-17 拍板「这笔费用是否存在还没定，先不收」⇒ 默认 0；
     * 0 = 平台不抽成，此时分账**不发微信请求**，商户份额整笔走钱包入账
     * （见 RevenueSplitService 与 WeChatProfitSharingService 的 0 抽成闸）。
     */
    private int platformRateBps = 0;

    private String wechatReceiverId;

    private String status = "ACTIVE";

    private String remark;

    private String alertContactName;

    private String alertContactPhone;

    private boolean allowMerchantPricingEdit = false;

    /** 功能包：现场作业 */
    private boolean packFieldEnabled = true;

    /** 功能包：经营工具 */
    private boolean packBizEnabled = true;

    /** 功能包：团队与设置 */
    private boolean packTeamEnabled = true;

    private String parentMerchantId;

    /**
     * V321 法人姓名。**提现门禁必填项之一**。
     *
     * <p>⚠️ 存了**不等于**审过：系统没有「资质审核状态」概念（未取证），
     * 内容真伪由人工运营负责。⇒ 不要给这个字段加「已认证」语义的接口。
     */
    private String legalPerson;

    /**
     * V321 营业执照地址（存**地址**不是文件本体，文件走 FileAttachment）。
     * **提现门禁必填项之一**。
     */
    private String businessLicenseUrl;

    /** V604 资质审核状态：PENDING 待审 / APPROVED 通过 / REJECTED 驳回。提现门禁认此字段，不再只认字段非空。 */
    private String qualificationStatus = "PENDING";

    /** V604 资质审核人（运营 user_id，取证列无外键）。 */
    private Long qualificationReviewerId;

    private Instant qualificationReviewedAt;

    private String qualificationRejectReason;

    /** V604 存量宽限截止（迁移时点+30天）；新建商户为 null=无宽限。宽限内 PENDING 可提现并告警。 */
    private Instant qualificationGraceUntil;

    /** V604 退出清算状态：NONE/EXIT_FROZEN/EXIT_OBSERVING/EXIT_SETTLED/EXIT_COMPLETED，每步 CAS 推进。 */
    private String exitStatus = "NONE";

    private Long exitOperatorId;

    private Instant exitFrozenAt;

    /** 观察期截止 = 冻结时点+30天；未到此点不得进入净额结算。 */
    private Instant exitObservationEndsAt;

    private Instant exitSettledAt;

    private Instant exitCompletedAt;

    /** 结算快照（分）：钱包 balance（含 frozen，结算时 frozen 须为 0）。 */
    private Long exitWalletBalanceCents;

    private Long exitWalletFrozenCents;

    /** 结算快照（分）：HELD 押金剩余可退合计。 */
    private Long exitDepositBalanceCents;

    /** 结算净额（分）= 钱包 balance + HELD 押金合计；负数即欠款。 */
    private Long exitNetCents;

    /** 欠款额（分，正数）= max(0, -exitNetCents)，同步挂 merchant_debt_recovery 追偿记录。 */
    private Long exitDebtCents = 0L;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;

    @TableLogic(value = "false", delval = "true")
    @TableField("is_deleted")
    private Boolean deleted;

}
