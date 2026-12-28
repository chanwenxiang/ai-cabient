package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 商户费用台账（V355，2026-10-14；2026-10-16 F-2 拍板改口径）：
 * 日结批<b>先从商户钱包扣款成功、再写行</b>（行即收据，对齐老系统「没扣到钱就不留费用行」），
 * 写入即为 SETTLED；PENDING 只用于人工补录的历史/例外行。
 * 费用为 0 或未配置的柜机不进扣款路径、也不写行。催缴/锁柜只看未结清（PENDING）累计与其账龄。
 */
@TableName("merchant_fee_ledger")
public class MerchantFeeLedger {

    /**
     * 台账里 {@code fee_type} 的<b>实际存储值</b>。
     *
     * <p>⚠️ 与 {@code CabinetConstants.FEE_TYPE_SITE_RENT="SITE_RENT"} /
     * {@code FEE_TYPE_DATA_FEE="DATA_FEE"} <b>不是同一套</b>——那两个常量全仓零引用（死常量），
     * 日结批发的是这里的 "REN"/"DATA"。MA-272 期间核对"月账单读哪张表"时撞见这个不一致，
     * 于是把写入侧与读取侧收口到同一处常量，防下一个人拿另一种拼法查出 0 行。
     */
    public static final String FEE_TYPE_REN = "REN";
    public static final String FEE_TYPE_DATA = "DATA";

    @TableId(type = IdType.AUTO)
    private Long ledgerId;
    private String merchantId;
    /**
     * B4（V486）：费用归属设备（DATA 逐台行）；NULL=商户级聚合行（历史行 / RENT 行）。
     * 源头流量费本就逐台计收（device_info.data_fee_cents 分/天），此处只恢复维度、无分摊口径。
     */
    private String deviceId;
    private LocalDate feeDate;

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }
    /** REN=租金 / DATA=流量费（费用项可扩展） */
    private String feeType;
    private Long amountCents;
    /** PENDING=待结清 / SETTLED=线下已结清 / VOIDED=已撤销（误录作废，不计欠费与月账单） */
    private String status;
    private Instant settledAt;
    private String remark;
    /** 柜机名称（纯 ID 回填，列表批量填充；非 DB 列） */
    @TableField(exist = false)
    private String deviceName;
    /** 商户名称（纯 ID 回填，列表批量填充；非 DB 列） */
    @TableField(exist = false)
    private String merchantName;

    public Long getLedgerId() { return ledgerId; }
    public void setLedgerId(Long v) { this.ledgerId = v; }
    public String getMerchantId() { return merchantId; }
    public void setMerchantId(String v) { this.merchantId = v; }
    public LocalDate getFeeDate() { return feeDate; }
    public void setFeeDate(LocalDate v) { this.feeDate = v; }
    public String getFeeType() { return feeType; }
    public void setFeeType(String v) { this.feeType = v; }
    public Long getAmountCents() { return amountCents; }
    public void setAmountCents(Long v) { this.amountCents = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public Instant getSettledAt() { return settledAt; }
    public void setSettledAt(Instant v) { this.settledAt = v; }
    public String getRemark() { return remark; }
    public void setRemark(String v) { this.remark = v; }
    public String getDeviceName() { return deviceName; }
    public void setDeviceName(String v) { this.deviceName = v; }
    public String getMerchantName() { return merchantName; }
    public void setMerchantName(String v) { this.merchantName = v; }
}
