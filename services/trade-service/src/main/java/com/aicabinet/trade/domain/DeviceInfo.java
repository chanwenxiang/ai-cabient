package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("device_info")
@Getter
@Setter
public class DeviceInfo {

    @TableId(type = IdType.INPUT)
    private String deviceId;

    /** 自增数字 ID，列表展示用；业务主键仍为 deviceId */
    private Long id;

    private String deviceName;

    private String deviceType;

    /** 投放场景（CB-049）：OFFICE/CAMPUS/... 取值见 shared-dict device_scene_type；空=未分类 */
    private String sceneType;

    private String onlineStatus;

    /** 最近一次恢复在线的时间（离线时置空），用于稳定在线自动解锁 */
    private Instant onlineSince;

    /** 最近离线时间（CB-049 扩展：离线巡检/WS 断开写入；展示用） */
    private Instant lastOfflineAt;

    private String appVersion;

    private String firmwareVersion;

    /** 将邑信号强度 0-4（V363，图2 对照：getDeviceSimInfo 上报；非将邑柜恒 null）。 */
    private Integer signalStrength;

    /** 信号强度最近上报时间（V363）。 */
    private Instant signalReportedAt;

    /** 门磁门状态 open/close（V402，§4.2.16 getDoorInfo；§4.3.2.12 getDoorState 触发）。 */
    private String doorState;

    /** 门磁锁状态 open/close（V402，同上；设备自报口径，不作结算判据）。 */
    private String lockState;

    /** 门磁状态最近上报时间（V402）。 */
    private Instant doorReportedAt;

    /**
     * 供电状态 MAINS/BATTERY（V622）；null=从未收到电源信号。
     * 🔴 将邑 V16 心跳/状态上报无电源字段，现役将邑柜恒 null——null 绝不触发停售/拦截，
     * 见 {@code DevicePowerService} 与 docs/ops/power-outage-runbook.md。
     */
    private String powerSupplyStatus;

    /** 市电断供起始时刻（V622，仅首次断供上报写入，恢复市电清空）；电池将尽估算锚点。 */
    private Instant powerOutageSince;

    /** 电源状态最近上报时间（V622）。 */
    private Instant powerReportedAt;

    /** 备用电池电量百分比 0-100（V622，设备直报才有；null=未知）。 */
    private Integer batteryLevelPercent;

    private Double latitude;
    private Double longitude;

    private String address;

    private String merchantId;

    private String alertContactName;

    private String alertContactPhone;

    private Integer targetTempC;

    private Integer currentTempC;

    private Instant tempReportedAt;

    private String opsRemark;

    /** AUTO_REFUND | DISPUTE_ONLY | null=继承全局 */
    private String refundPolicy;

    /** 营业锁机：禁止消费者开门 */
    private Boolean salesLocked;

    /** 停售原因（人工锁机 / 离线超时等） */
    private String salesLockReason;

    /** 锁机原因枚举（V604）：MAINTENANCE/OFFLINE/MANUAL/LIFECYCLE；null=旧数据未分类。 */
    private String salesLockReasonCode;

    /** 预计恢复营业时间（维修锁机填写，消费者文案展示）；null=未知。 */
    private Instant salesLockExpectedRecoveryAt;

    /** 最近一次解锁时间（离线自动锁机宽限用） */
    private Instant salesUnlockedAt;

    /** 最近一次成功心跳时间；从未心跳则为 null（不参与离线自动锁售） */
    private Instant lastHeartbeatAt;

    /** 价格锁：禁止改价 */
    private Boolean priceLocked;

    /** 禁止改 SKU / 货道商品 */
    private Boolean skuEditForbidden;

    /** 禁售（策略层，通常伴随营业锁机） */
    private Boolean saleForbidden;

    /** INBOUND|IDLE|DEPLOYED|RETURNING|RETIRED */
    private String lifecycleStatus;

    private String imei;

    private String assetOwner;

    /** SELF|FRANCHISE|CONSIGN|RENTAL（RENTAL=租赁给商户/运营商，CB-034） */
    private String coopMode;

    private Long depositCents;

    /** 预授权档位 STANDARD（饮料零食，现行链）/ HIGH（高价品类，冻结下限 ¥100）；存量默认 STANDARD。 */
    private String preauthTier;

    private Long dataFeeCents;

    /** 租赁月租金（分/月），仅 coopMode=RENTAL 生效（CB-034） */
    private Long rentCents;

    /** 租赁起租账期（YYYY-MM），账单从此账期开始出 */
    private String rentStartYm;

    private String opsTags;

    private String routeCode;

    /** 所属分仓（补货归线）；空表示未归线 */
    private String homeWarehouseId;

    private Instant deployedAt;

    private String lifecycleRemark;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Instant updatedAt;

    @TableLogic(value = "false", delval = "true")
    @TableField("is_deleted")
    private Boolean deleted;

    public boolean salesLockedEnabled() { return Boolean.TRUE.equals(salesLocked); }

    /** 刷新存活时间戳；同时写入 lastHeartbeatAt，供离线自动锁售判断「是否曾上线」。 */
    public void markHeartbeatReceived() {
        Instant now = Instant.now();
        updatedAt = now;
        lastHeartbeatAt = now;
    }
}
