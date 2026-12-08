package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 告警渠道体检：所有渠道都空时，在运营台落一条**看得见**的 WARN 异常。
 *
 * <p><b>为什么需要这一层。</b>{@link OpsAlertDispatcher#send} 对「一个渠道都没配」的处理是
 * 「视为无需投递、返回 true」——这个返回值语义是刻意保持的（升级链/重试条件依赖它），
 * 代价是告警被<b>静默丢弃</b>：异常卡点、任务停摆、资金缺口全部只写日志，
 * 运营台看起来一切正常，值班的人一条都收不到。2026-12-08 停摆查因就是踩在这里
 * （看护任务其实报了 {@code withdraw-funding-retry} 超期，但出口没配 ⇒ 没人知道）。</p>
 *
 * <p><b>不改投递语义，只让状态可见。</b>本类不调用 {@code alertDispatcher.send}
 * ——否则「告警发不出去」这件事本身又会走那条发不出去的链路。改为写一条站内异常，
 * 渠道配好任一后自动关闭。</p>
 *
 * <p>由 {@link ScheduledTaskStaleMonitor#check} 顺带调用（该任务已在注册表/调度台登记，
 * 不额外新增一个 {@code @Scheduled} 入口）；可用 {@code aicabinet.alert.channel-watch-enabled=false} 关掉。</p>
 */
@Service
public class AlertChannelGuard {

    /** 运营台异常类型：所有告警渠道均未配置。 */
    public static final String ALERT_TYPE = "ALERT_CHANNEL_UNCONFIGURED";

    /** 去重键（全系统唯一一条，不按订单/设备分片）。 */
    static final String DEDUP_SCOPE = "GLOBAL";

    private static final Logger log = LoggerFactory.getLogger(AlertChannelGuard.class);

    private final OpsAlertDispatcher alertDispatcher;
    private final OpsExceptionService exceptionService;
    private final boolean enabled;

    public AlertChannelGuard(OpsAlertDispatcher alertDispatcher,
                             OpsExceptionService exceptionService,
                             @Value("${aicabinet.alert.channel-watch-enabled:true}") boolean enabled) {
        this.alertDispatcher = alertDispatcher;
        this.exceptionService = exceptionService;
        this.enabled = enabled;
    }

    /**
     * 体检一次：全空 ⇒ 落 WARN 异常；任一渠道可用 ⇒ 关闭那条异常。
     *
     * <p>幂等：已开着就不再重复写（避免每 5 分钟刷一条）；关闭走 {@code resolveSystem}，
     * 与「渠道配好」一一对应。</p>
     */
    public void evaluate() {
        if (!enabled) {
            return;
        }
        OpsAlertDispatcher.ChannelStatus status = alertDispatcher.channelStatus();
        if (status == null) {
            // 单测里 dispatcher 是 mock，未打桩时不参与判断
            return;
        }
        if (status.anyConfigured()) {
            exceptionService.resolveSystem(ALERT_TYPE, DEDUP_SCOPE, "至少一个运营告警渠道已配置");
            return;
        }
        if (exceptionService.hasOpen(ALERT_TYPE, DEDUP_SCOPE)) {
            return;
        }
        log.warn("所有运营告警渠道均未配置：告警只写站内日志，不会外发（missing={}）", status.missing());
        exceptionService.report(ALERT_TYPE, "WARN",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                DEDUP_SCOPE, "运营告警渠道未配置",
                "飞书/钉钉/企微/Webhook/邮件 五个渠道全部未配置，未配置项：" + String.join("、", status.missing())
                        + "。异常卡点、任务停摆、资金缺口这类告警目前只写站内，运维侧一条都收不到。"
                        + "处置：在「系统设置 → 告警渠道」填任一 webhook（或开启邮件并补齐 SMTP 主机/账号/密码/收件人），"
                        + "填好后用「测试发送」验证；本异常会在任一渠道可用后自动关闭。");
    }
}