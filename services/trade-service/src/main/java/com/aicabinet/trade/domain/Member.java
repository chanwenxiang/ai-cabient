package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("member")
@Getter
@Setter
public class Member {
    @TableId(type = IdType.AUTO)
    private Long memberId;

    private Long userId;

    private String memberLevel;

    private Integer totalPoints = 0;

    private Integer availablePoints = 0;

    private Integer usedPoints = 0;

    private Integer expiredPoints = 0;

    /** V621：退款追回积分不足时的待扣量；后续得积分先抵扣，available 永不为负。 */
    private Integer pendingClawbackPoints = 0;

    /**
     * 累计消费，单位**元**（{@code DECIMAL(12,2)}）。P1-7 定下的分工：
     *
     * <p><b>本字段是「主值」</b> —— 会员等级判定只认它（{@code calculateMemberLevel} →
     * {@code matchesSpentTier}，与 {@code member_level_rule.max_spent/min_spent} 同为「元」，
     * 自成体系）。唯一写入点是 {@code MemberService.onOrderPaid}（经
     * {@code applyMemberStatsDelta}，幂等闸是 points_log 的 ORDER 行）。
     *
     * <p><b>副本</b>：{@code user_info.total_spent_cents}（分），供对外/BI 用分口径读。
     * 它由同一次 {@code onOrderPaid} 双写（{@link com.aicabinet.trade.mapper.UserInfoMapper#addTotalSpentCents}），
     * 由 V546 回填，并由 {@code DataConsistencyService.MEMBER_TOTAL_SPENT} 巡检保一致。
     *
     * <p>🔴 <b>为什么不统一到分</b>（报告 §03 P1-7 建议「下线 DECIMAL」的反向决策）：
     * 等级规则本身就是「元」，只改本字段会让 {@code matchesSpentTier} 拿分去比元的门槛 ——
     * 制造**新的**不一致，正是本条要防的事。要统一得连规则/DTO/前端一起改，风险大于收益
     * （详见 {@code docs/CODE_REVIEW_2026-12.html} §20 的处置记录）。
     */
    private java.math.BigDecimal totalSpent;

    private Integer orderCount = 0;

    private String inviteCode;

    private Long invitedBy;

    /** V501：被邀请绑定时间（NULL=未绑定邀请人）。 */
    private Instant invitedAt;

    /** V501：绑定即发的新人首单券（{@code user_coupon.coupon_id}；无券模板时为 NULL）。 */
    private Long inviteeCouponId;

    /**
     * V501：该会员首单支付后、把奖励发给邀请人的时间（NULL=未结算）。
     * 支付成功的三条路径都会走 {@code onOrderPaid}，靠这一列做结算幂等。
     */
    private Instant inviteSettledAt;

    /** V501：发给邀请人的奖励券（{@code user_coupon.coupon_id}）。 */
    private Long inviterRewardCouponId;

    private Instant createdAt = Instant.now();

    private Instant updatedAt;

    private Instant levelUpgradeAt;

    /**
     * V607 储值等级防刷：余额退款后、复核前实际生效的权益等级（会员价/积分倍率按此档）。
     * NULL = 未冻结，权益按 {@link #memberLevel}。冻结口径见 MemberService.freezeBenefitsAfterBalanceRefund。
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String benefitLevel;

    /** V607：权益冻结复核时点（退款后下月 1 日 00:00 Asia/Shanghai）；NULL = 未冻结。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Instant benefitFrozenUntil;














}
