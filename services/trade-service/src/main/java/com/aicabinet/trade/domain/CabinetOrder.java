package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;

@Data
@TableName("cabinet_order")
public class CabinetOrder {

    @TableId(type = IdType.INPUT)
    private String orderId;

    private String sessionId;

    private Long userId;

    private String deviceId;

    /** 设备名称冗余（结算写入） */
    private String deviceName;

    /** 商户 ID 冗余（结算写入） */
    private String merchantId;

    /** 商户名称冗余（结算写入） */
    private String merchantName;

    private int totalAmountCents;

    /**
     * 收款时点冻结的订单毛额（分，CB-057/F-9）：扣款成功时写入，退款与改单**永不改写**。
     * 0 = 从未扣到过款（欠款单 / 历史无流水），读侧回落 {@code totalAmountCents}。
     */
    private int paidAmountCents;

    private String status;

    private String payChannel = "BALANCE";

    private String payTradeNo;

    private String paymentOperationId;
    private Integer balanceBeforeCents;
    private Integer balanceAfterCents;

    /** 微信支付分（先享后付）订单标记：完结后扣款异步，PAID 以渠道回调为准（CB-064）。 */
    private boolean payScoreUsed;

    private boolean inventoryDeducted;

    private Instant refundedAt;

    /** 累计已退款金额（分）；部分退可累加 */
    private int refundedCents;

    /**
     * V605 本轮退款责任方戳记（PLATFORM/MERCHANT/VENDOR/CONSUMER，默认 MERCHANT）。
     * 运营入口在渠道退款前落库，续跑 finalize 重读订单行据此决定是否冲商户钱包。
     */
    private String refundResponsibilityParty = "MERCHANT";

    private Long couponId;

    private int couponDiscountCents;

    /** v1 活动优惠合计（CB-082）：命活动价的订单不再用券 */
    private int activityDiscountCents;

    /**
     * 会员优惠留档（分）＝ Σ(目录价 − 会员价) × 数量（MA-029 方案 A，2026-11-02 起有写入者）。
     * 折扣本身已在 {@code cabinet_order_line.unit_price_cents} 里生效过一次，本列**不是订单级减项**；
     * 应付永远是「行合计 − 券」。
     */
    private int memberDiscountCents;

    /**
     * MA-023②/024：全部优惠前毛额（分）＝目录/柜机价 × 数量之和，落库列 `gross_amount_cents`。
     * 恒等式 {@code gross − memberDiscount − activityDiscount − couponDiscount = totalAmount}
     * （部分退款单例外：{@code total} 会因退款变小，本列保持原毛额，差额看 refundedCents）。
     */
    private int grossAmountCents;

    private Long promotionId;

    @TableField(exist = false)
    private int originalAmountCents;

    @TableField(exist = false)
    private List<CabinetOrderLine> lines = new ArrayList<>();

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

    /** 催缴短信档已处理时刻（V572）：通知链路走通才写；NULL=未处理，失败不写以便下一轮重试。 */
    private Instant dunSmsAt;

    /** 人工电话催收待办已创建时刻（V572）：建卡成功才写；NULL=未处理。 */
    private Instant callTodoAt;

    /** 超时关单扫集的轮转尝试时刻（V574）：每轮取批后批量写；NULL=尚未尝试。 */
    private Instant cancelAttemptAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;

    public void addLine(CabinetOrderLine line) {
        line.setOrderId(this.orderId);
        lines.add(line);
    }
}
