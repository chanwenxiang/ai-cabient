package com.aicabinet.common.dto;

import java.util.List;

/**
 * 仓库盘点过账请求。lineIds 为空时默认调整全部差异行。
 *
 * <p>外部82条 3-2：盘亏行过账强制差异原因与责任方口径。
 * {@code lossDiffReason} 仅用于补录存量已完成单上缺失的盘亏原因
 * （行上已有原因时以行上为准）；{@code lossResponsibleParty} 为运营按
 * 直营/非自营口径显式申报的责任方（LINE_LEADER=直营线长承担 /
 * MERCHANT=非自营商户承担）。V658 起仓库已配置经营模式时后端自动判定
 * （DIRECT→LINE_LEADER / NON_DIRECT→MERCHANT），申报与自动判定冲突时
 * 400 拒绝（防把损失转嫁给另一方）；仓库未配置时认显式申报，未申报记
 * UNDETERMINED 待判定，绝不猜测责任方。</p>
 */
public record AdjustStocktakeRequest(
        List<Long> lineIds,
        String lossDiffReason,
        String lossResponsibleParty
) {
    /** 兼容既有调用方（仅勾选行）的构造器。 */
    public AdjustStocktakeRequest(List<Long> lineIds) {
        this(lineIds, null, null);
    }
}
