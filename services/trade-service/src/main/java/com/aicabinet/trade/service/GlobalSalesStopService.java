package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Announcement;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 全局停售开关（第五轮路A）：平台级刹车。
 *
 * <p>配置 {@code sales.global_stop}（默认关）开启后，消费者建会话/开门入口一律
 * 503 拒绝（错误码文案 {@link ApiMessages#SALES_GLOBAL_STOPPED}）；补货/盘点/运维
 * 远程开门不走消费者入口，不受影响——停售期间仍要能补货与处置柜机。
 * 已在途会话（已开门购物中）不打断结算，避免用户被关在门外/货已取出无法结账。</p>
 *
 * <p>开启瞬间（false→true 跃变，由 {@link SystemConfigService} 写侧钩子调用）
 * 自动生成一条 URGENT 公告<b>草稿</b>（不自动发布，运营确认文案后再发布），
 * 并落审计 {@code SALES_GLOBAL_STOP_ENABLED}。配置变更本身另有
 * system_config_history + admin_audit_log 恒留痕。</p>
 */
@Service
public class GlobalSalesStopService {

    private static final Logger log = LoggerFactory.getLogger(GlobalSalesStopService.class);

    public static final String AUDIT_ACTION_ENABLED = "SALES_GLOBAL_STOP_ENABLED";
    public static final String AUDIT_ACTION_DISABLED = "SALES_GLOBAL_STOP_DISABLED";

    private final SystemConfigService systemConfigService;
    private final AnnouncementService announcementService;
    private final AdminAuditService auditService;

    public GlobalSalesStopService(SystemConfigService systemConfigService,
                                  AnnouncementService announcementService,
                                  AdminAuditService auditService) {
        this.systemConfigService = systemConfigService;
        this.announcementService = announcementService;
        this.auditService = auditService;
    }

    public boolean isStopped() {
        return systemConfigService.getBoolean(SystemConfigService.SALES_GLOBAL_STOP, false);
    }

    /** 停售原因（运营填写，可空）；下发消费者时只作提示后缀。 */
    public String stopReason() {
        String reason = systemConfigService.getValue(SystemConfigService.SALES_GLOBAL_STOP_REASON, "");
        return reason == null ? "" : reason.trim();
    }

    /** 消费者建会话/开门入口闸：停售即 503，文案带稳定错误码前缀便于客户端识别。 */
    public void assertSalesAllowed() {
        if (!isStopped()) {
            return;
        }
        String reason = stopReason();
        String message = ApiMessages.SALES_GLOBAL_STOPPED
                + (reason.isEmpty() ? "" : "（" + reason + "）");
        log.warn("global sales stop rejected consumer session/open reason={}", reason);
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    /**
     * 开关 false→true 跃变时由配置写侧调用：生成公告草稿 + 审计。
     * 草稿生成失败不回滚开关本身（刹车优先于公告），但必须留 ERROR 日志与审计标注。
     * 独立事务（REQUIRES_NEW）：公告落库失败不能把配置写事务标 rollback-only。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onStopEnabled(Long operatorId) {
        String reason = stopReason();
        String detail = "sales.global_stop false→true"
                + (reason.isEmpty() ? "" : ",reason=" + reason);
        try {
            Announcement draft = announcementService.create(
                    "平台暂停销售通知",
                    "因" + (reason.isEmpty() ? "系统维护" : reason)
                            + "，平台已暂停销售，柜机暂时无法开门购物。恢复时间另行通知，给您带来不便敬请谅解。",
                    "ALL", "URGENT", operatorId);
            detail += ",announcementDraftId=" + draft.getAnnounceId();
            log.warn("global sales stop ENABLED operator={} announcementDraftId={}",
                    operatorId, draft.getAnnounceId());
        } catch (Exception e) {
            detail += ",announcementDraftFailed=" + e.getMessage();
            log.error("global sales stop enabled but announcement draft failed operator={}",
                    operatorId, e);
        }
        auditService.appendLog(operatorId, AUDIT_ACTION_ENABLED, "SALES_GLOBAL_STOP",
                SystemConfigService.SALES_GLOBAL_STOP, detail);
    }

    /** 开关 true→false 跃变时留痕（公告草稿不自动撤回/发布，由运营处置）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onStopDisabled(Long operatorId) {
        log.warn("global sales stop DISABLED operator={}", operatorId);
        auditService.appendLog(operatorId, AUDIT_ACTION_DISABLED, "SALES_GLOBAL_STOP",
                SystemConfigService.SALES_GLOBAL_STOP, "sales.global_stop true→false");
    }
}
