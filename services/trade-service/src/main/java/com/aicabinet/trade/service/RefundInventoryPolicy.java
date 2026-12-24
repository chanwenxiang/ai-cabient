package com.aicabinet.trade.service;

import com.aicabinet.common.constants.RefundReasonCode;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 退款库存策略（第四轮 C15）：是否回库由显式原因代码映射表决定，不再靠文案关键词。
 *
 * <p>判定顺序：
 * <ol>
 *   <li>原因代码为破损/过期/变质/异物（neverRestore）⇒ 强制不回库，
 *       显式 {@code restoreInventory=true} 不能覆盖（食品安全优先）。</li>
 *   <li>原因代码有映射结论（未拿/误识别/多扣=回库，已拿走=不回库）⇒ 以映射为准，
 *       显式参数与之冲突时映射胜出，避免「代码说已拿走、参数说回库」的双口径。</li>
 *   <li>无代码或 OTHER ⇒ 显式参数；再无 ⇒ 调用方默认（运营 false / 消费者自助 true）。
 *       原因文案只留痕展示，永不参与判定。</li>
 * </ol>
 */
public final class RefundInventoryPolicy {

    private RefundInventoryPolicy() {}

    /**
     * @param explicit          请求显式指定回库与否
     * @param reasonCode        显式原因代码（RefundReasonCode 名）；未知代码 400（fail-closed，不猜）
     * @param defaultIfUnknown  无代码/OTHER 且无显式参数时的默认
     */
    public static boolean resolve(Boolean explicit, String reasonCode, boolean defaultIfUnknown) {
        if (reasonCode != null && !reasonCode.isBlank()) {
            RefundReasonCode code = RefundReasonCode.parse(reasonCode)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "未知退款原因代码 reasonCode=" + reasonCode.trim()
                                    + "（可选 NOT_TAKEN/MISRECOGNITION/OVERCHARGE/KEPT_GOODS/"
                                    + "DAMAGED/EXPIRED/SPOILED/FOREIGN_OBJECT/OTHER）"));
            if (code.neverRestore()) {
                return false;
            }
            if (code.restoreInventory() != null) {
                return code.restoreInventory();
            }
        }
        if (explicit != null) {
            return explicit;
        }
        return defaultIfUnknown;
    }

    /** 该代码是否强制不回库（按行退款归一化用：请求级代码压过行级显式参数）。 */
    public static boolean neverRestore(String reasonCode) {
        return RefundReasonCode.parse(reasonCode).map(RefundReasonCode::neverRestore).orElse(false);
    }
}
