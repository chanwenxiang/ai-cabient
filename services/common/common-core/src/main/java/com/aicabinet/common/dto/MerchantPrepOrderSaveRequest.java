package com.aicabinet.common.dto;

import java.util.List;

/** 备货单保存请求（CB-104）：全量替换明细。 */
public record MerchantPrepOrderSaveRequest(List<MerchantPrepOrderItemUpdate> items) {}
