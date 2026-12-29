package com.aicabinet.common.dto;

import java.util.List;

/** 备货单保存请求（CB-104）：全量替换明细。 */
public record MerchantPrepOrderSaveRequest(
        List<MerchantPrepOrderItemUpdate> items,
        /** M21：期望的明细版本令牌（详情 itemsVersion 回传）；带令牌且已变化则 409。 */
        String expectedItemsVersion,
        /** M-6：备货备注（null=不改存量，空串=清空）；锁定生成任务时带入任务 notes。 */
        String remark
) {
    /** 旧构造器兼容：不带令牌/备注保持旧全量替换语义（旧客户端）。 */
    public MerchantPrepOrderSaveRequest(List<MerchantPrepOrderItemUpdate> items) {
        this(items, null, null);
    }

    /** M21 构造器兼容：带令牌不带备注。 */
    public MerchantPrepOrderSaveRequest(List<MerchantPrepOrderItemUpdate> items,
                                        String expectedItemsVersion) {
        this(items, expectedItemsVersion, null);
    }
}
