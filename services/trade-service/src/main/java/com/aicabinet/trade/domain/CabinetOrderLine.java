package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Data;

@Data
@TableName("cabinet_order_line")
public class CabinetOrderLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("order_id")
    private String orderId;
    private String skuId;

    private String skuName;

    /** 下单时 SKU 品类快照（category_code 原始值，V662）：SKU 后改品类不改历史归属；
     *  存量回填为迁移时当前品类（历史不可考），NULL=目录缺失/未填，报表回退当前品类。 */
    private String categorySnapshot;

    private int quantity;

    private int unitPriceCents;

    private int lineAmountCents;

    /** v1 活动留痕（CB-082）：命中的活动与行优惠额 */
    private Long activityId;
    private int activityDiscountCents;

    /** C4 临期折扣留痕：(原价-夹取后临期价)×数量；临期绝对价不叠会员/活动，券可叠。非临期行=0。 */
    private int nearExpiryDiscountCents;

    private Float confidence;

    private String batchNo;

    /** 商品取自的货道（结算时按 SKU 唯一绑定推断；多货道同 SKU 时为空） */
    private String slotId;

    private Integer unitCostCents;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;

}
