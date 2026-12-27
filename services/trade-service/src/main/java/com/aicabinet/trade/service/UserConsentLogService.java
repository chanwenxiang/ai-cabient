package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserConsentLog;
import com.aicabinet.trade.mapper.UserConsentLogMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;

/**
 * 用户同意留痕（AU-149，V394）。
 *
 * 版本口径：当前隐私政策版本号 {@link #PRIVACY_POLICY_VERSION}——政策正文改版时同步
 * 升版本号 ⇒ 老用户下次登录会落一条新版本同意（唯一键含版本号，天然重放）。
 * 记录失败不阻断登录/注销主流程（与 {@code auditPhoneVerify} 同口径：留痕是旁路）。
 */
@Service
public class UserConsentLogService {

    private static final Logger log = LoggerFactory.getLogger(UserConsentLogService.class);

    /** 隐私政策当前版本（改版时递增：YYYY-MM）。 */
    public static final String PRIVACY_POLICY_VERSION = "2026-10";

    /**
     * V611 录像单独同意文案版本（与隐私政策版本解耦：录像告知改版只升此号，
     * 老用户下次开门重新勾选；唯一键含版本号天然重放）。
     */
    public static final String VIDEO_RECORDING_CONSENT_VERSION = "2026-12";

    private final UserConsentLogMapper consentLogMapper;
    private final UserConsentLogService self;

    public UserConsentLogService(UserConsentLogMapper consentLogMapper,
                                 @Lazy UserConsentLogService self) {
        this.consentLogMapper = consentLogMapper;
        this.self = self;
    }

    /** 异常兜底必须在事务代理外：PostgreSQL 事务 aborted 后，事务内 catch 不能挽救提交。 */
    public void recordPrivacyConsent(Long userId) {
        try {
            self.recordPrivacyConsentInNewTransaction(userId);
        } catch (Exception e) {
            log.warn("consent log write failed (non-blocking) userId={}", userId, e);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPrivacyConsentInNewTransaction(Long userId) {
        record(userId, UserConsentLog.TYPE_PRIVACY_POLICY, PRIVACY_POLICY_VERSION);
    }

    /** 记录自助注销动作留痕（AccountService.deleteOwnAccount 调用；异常不阻断）。 */
    public void recordAccountDelete(Long userId) {
        if (userId == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            // 注销外层事务会匿名化 user_info；留痕必须等它提交后再写，避免同事务内的
            // PostgreSQL 错误被 catch 后仍标 rollback-only，最终把已完成的注销一起回滚。
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writeAccountDeleteQuietly(userId);
                }
            });
            return;
        }
        writeAccountDeleteQuietly(userId);
    }

    private void writeAccountDeleteQuietly(Long userId) {
        try {
            record(userId, UserConsentLog.TYPE_ACCOUNT_DELETE, PRIVACY_POLICY_VERSION);
        } catch (Exception e) {
            // afterCommit 已无法回滚注销主流程；写失败只告警，不能把成功的注销读成失败。
            log.warn("account delete consent log write failed (non-blocking) userId={}", userId, e);
        }
    }

    /** V611 录像单独同意状态（版本+同意时刻；未同意 consentedAt=null）。 */
    public record VideoRecordingConsentStatus(boolean consented, String version, Instant consentedAt) {}

    /** 当前版本录像同意状态（首次开门弹窗判据 + 举证查询）。 */
    public VideoRecordingConsentStatus videoRecordingConsentStatus(Long userId) {
        if (userId == null) {
            return new VideoRecordingConsentStatus(false, VIDEO_RECORDING_CONSENT_VERSION, null);
        }
        // 第19轮A面：撤回行存在即未同意（同意行保留作历史举证，不因撤回删除）
        boolean withdrawn = consentLogMapper.findByUserTypeVersion(userId,
                UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW, VIDEO_RECORDING_CONSENT_VERSION).isPresent();
        if (withdrawn) {
            return new VideoRecordingConsentStatus(false, VIDEO_RECORDING_CONSENT_VERSION, null);
        }
        return consentLogMapper.findByUserTypeVersion(userId, UserConsentLog.TYPE_VIDEO_RECORDING,
                        VIDEO_RECORDING_CONSENT_VERSION)
                .map(row -> new VideoRecordingConsentStatus(true, VIDEO_RECORDING_CONSENT_VERSION,
                        row.getConsentedAt()))
                .orElseGet(() -> new VideoRecordingConsentStatus(false,
                        VIDEO_RECORDING_CONSENT_VERSION, null));
    }

    /** 开门服务端门禁判据：当前版本已同意才放行。 */
    public boolean hasVideoRecordingConsent(Long userId) {
        return videoRecordingConsentStatus(userId).consented();
    }

    /**
     * 记录录像单独同意（首次开门勾选后调用）。与隐私总同意不同：本方法是开门前置证据，
     * 写失败必须向上抛（前端据此不放行开门），绝不吞异常假装已同意。
     * 版本必须与当前版一致——旧版客户端弹窗文案已过期，拒收并让前端刷新重弹。
     * 幂等：重复提交返回首次同意时刻。
     */
    @Transactional
    public VideoRecordingConsentStatus recordVideoRecordingConsent(Long userId, String version) {
        if (userId == null) {
            throw new IllegalArgumentException("未登录不能记录录像同意");
        }
        if (!VIDEO_RECORDING_CONSENT_VERSION.equals(version == null ? null : version.trim())) {
            throw new IllegalArgumentException("录像同意文案版本已更新，请刷新后重新确认");
        }
        // 第19轮A面：重新同意先清撤回行（唯一键含版本，撤回行不清则永远判未同意）
        consentLogMapper.deleteByUserTypeVersion(userId,
                UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW, VIDEO_RECORDING_CONSENT_VERSION);
        consentLogMapper.insertIgnoreConflict(userId, UserConsentLog.TYPE_VIDEO_RECORDING,
                VIDEO_RECORDING_CONSENT_VERSION);
        VideoRecordingConsentStatus status = videoRecordingConsentStatus(userId);
        if (!status.consented()) {
            throw new IllegalStateException("录像同意记录失败");
        }
        return status;
    }

    /**
     * 第19轮A面：撤回录像单独同意（PIPL 撤回权，此前只有同意没有撤回入口）。
     * 撤回后开门门禁即判未同意；同意行保留作历史录像举证，撤回行落当前版本。
     * 幂等：未同意/已撤回时重复调用仍返回未同意状态。写失败向上抛，不假装已撤回。
     */
    @Transactional
    public VideoRecordingConsentStatus withdrawVideoRecordingConsent(Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException("未登录不能撤回录像同意");
        }
        consentLogMapper.insertIgnoreConflict(userId,
                UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW, VIDEO_RECORDING_CONSENT_VERSION);
        VideoRecordingConsentStatus status = videoRecordingConsentStatus(userId);
        if (status.consented()) {
            throw new IllegalStateException("录像同意撤回记录失败");
        }
        return status;
    }

    private void record(Long userId, String type, String version) {
        if (userId == null) {
            return;
        }
        consentLogMapper.insertIgnoreConflict(userId, type, version);
    }
}
