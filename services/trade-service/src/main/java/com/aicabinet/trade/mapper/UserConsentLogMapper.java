package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.UserConsentLog;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Optional;

@Mapper
public interface UserConsentLogMapper extends BaseTradeMapper<UserConsentLog> {

    /**
     * 幂等写入：唯一键 (user_id, consent_type, policy_version) 冲突即忽略。
     * 登录路径每次发 token 都会调用本方法，靠 DB 层幂等免重查。
     */
    @Insert("INSERT INTO user_consent_log (user_id, consent_type, policy_version) "
            + "VALUES (#{userId}, #{consentType}, #{policyVersion}) "
            + "ON CONFLICT (user_id, consent_type, policy_version) DO NOTHING")
    int insertIgnoreConflict(@Param("userId") Long userId,
                             @Param("consentType") String consentType,
                             @Param("policyVersion") String policyVersion);

    /** V611：查某用户某类型某版本的同意行（录像单独同意门禁/举证用，含 consented_at）。 */
    default Optional<UserConsentLog> findByUserTypeVersion(Long userId, String consentType,
                                                           String policyVersion) {
        if (userId == null || consentType == null || policyVersion == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<UserConsentLog>lambdaQuery()
                .eq(UserConsentLog::getUserId, userId)
                .eq(UserConsentLog::getConsentType, consentType)
                .eq(UserConsentLog::getPolicyVersion, policyVersion)));
    }
}
