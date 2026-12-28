package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PhoneVerifyLog;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface PhoneVerifyLogMapper extends BaseTradeMapper<PhoneVerifyLog> {

    PhoneVerifyLog findByIdForUpdateRaw(@Param("logId") Long logId);

    default Optional<PhoneVerifyLog> findByIdForUpdate(Long logId) {
        return Optional.ofNullable(findByIdForUpdateRaw(logId));
    }

    default Page<PhoneVerifyLog> search(String phone, String channel, Instant from, Instant to, int page, int size) {
        var q = Wrappers.<PhoneVerifyLog>lambdaQuery().orderByDesc(PhoneVerifyLog::getVerifiedAt);
        if (phone != null && !phone.isBlank()) {
            String term = phone.trim();
            if (term.contains("*")) {
                // 列表只回脱敏号，运营拿到的就是掩码：按掩码的前缀/后缀匹配库内原文，
                // 否则把 138****8000 贴回搜索框永远查不到（脱敏口径不一致）。
                // 只取数字段，%/_ 等 LIKE 通配符不进查询，避免通配枚举。
                String[] parts = term.split("\\*+", -1);
                String prefix = parts[0].replaceAll("\\D", "");
                String suffix = parts[parts.length - 1].replaceAll("\\D", "");
                if (!prefix.isEmpty()) {
                    q.likeRight(PhoneVerifyLog::getPhone, prefix);
                }
                if (!suffix.isEmpty() && parts.length > 1) {
                    q.likeLeft(PhoneVerifyLog::getPhone, suffix);
                }
                if (prefix.isEmpty() && suffix.isEmpty()) {
                    q.eq(PhoneVerifyLog::getPhone, "");
                }
            } else {
                q.like(PhoneVerifyLog::getPhone, term.replaceAll("[%_\\\\]", ""));
            }
        }
        if (channel != null && !channel.isBlank()) {
            q.eq(PhoneVerifyLog::getChannel, channel.trim());
        }
        if (from != null) {
            q.ge(PhoneVerifyLog::getVerifiedAt, from);
        }
        if (to != null) {
            q.le(PhoneVerifyLog::getVerifiedAt, to);
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }
}
