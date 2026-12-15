package com.aicabinet.trade.reconciliation;

/**
 * 平台**未提供**账单单据（零交易日 / 账单尚未生成）——与「账单下载到了但读不懂」区分开。
 *
 * <p>为什么需要这个区分（2026-12-15）：支付宝对「当天无账单」不给明确信号（微信交易账单有
 * {@code NO_STATEMENT_EXIST} 表示零交易日），而是返回一个下载地址、其内容是 HTML 错误页
 * （实测 25 字节 {@code <h1>Error</h1> <p>}）。若把它当「解析失败」处理，零支付宝交易的
 * 日子里对账会天天落 FAILED + 发告警（每天 2 封：10:30 主跑 / 14:30 重试），真问题被噪音埋掉；
 * 若继续当「空账单」静默通过，又会回到 MA-649 的假绿。</p>
 *
 * <p>另：微信交易账单的 {@code STATEMENT_CREATING}（账单生成中）不是零交易日，但也不是
 * 「解析失败」；2026-12-15 起与支付宝无账单同口径抛本异常，避免生成中时落假红 FAILED。
 * 支付宝侧只认实测的极简无账单页，网关错误页仍是普通 {@link IllegalStateException}。</p>
 *
 * <p>正确处理：本异常由对账服务捕获，按「平台侧无数据」处理——台账侧也为空 ⇒ {@code EMPTY}
 * 且不告警；台账侧有交易 ⇒ 自然算出差异、落 {@code MISMATCH} 并告警（这才是真问题）。
 * 证据（响应体摘要）随 detail 落库，可回溯。</p>
 *
 * <p>继承 {@link IllegalStateException}：既有的「下载失败必须 fail-closed」断言与契约测试
 * 仍按 IllegalStateException 判定，行为不变。</p>
 */
public class PlatformBillNotProvidedException extends IllegalStateException {

    /** 平台回来的原始内容摘要（压成单行、截断），用于落库留证。 */
    private final String preview;

    public PlatformBillNotProvidedException(String message, String preview) {
        super(message);
        this.preview = preview == null ? "" : preview;
    }

    public String preview() {
        return preview;
    }
}
