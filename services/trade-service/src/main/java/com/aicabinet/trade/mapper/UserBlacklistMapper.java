package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.UserBlacklist;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Mapper
public interface UserBlacklistMapper extends BaseTradeMapper<UserBlacklist> {

    UserBlacklist findByIdForUpdateRaw(@Param("userId") Long userId);

    default Optional<UserBlacklist> findByIdForUpdate(Long userId) {
        return Optional.ofNullable(findByIdForUpdateRaw(userId));
    }

    /** 当前生效中的黑名单记录（未过期或未设过期时间）。 */
    default Optional<UserBlacklist> findActiveByUserId(Long userId) {
        Instant now = Instant.now();
        return Optional.ofNullable(selectOne(Wrappers.<UserBlacklist>lambdaQuery()
                .eq(UserBlacklist::getUserId, userId)
                .and(w -> w.isNull(UserBlacklist::getExpiresAt).or().gt(UserBlacklist::getExpiresAt, now))
                .last("LIMIT 1")));
    }

    /** 批量取生效中的黑名单用户 ID（未过期或未设过期时间）。 */
    default Set<Long> findActiveUserIds(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Set.of();
        }
        Instant now = Instant.now();
        List<UserBlacklist> rows = selectList(Wrappers.<UserBlacklist>lambdaQuery()
                .in(UserBlacklist::getUserId, userIds)
                .and(w -> w.isNull(UserBlacklist::getExpiresAt).or().gt(UserBlacklist::getExpiresAt, now)));
        Set<Long> out = new HashSet<>();
        for (UserBlacklist row : rows) {
            out.add(row.getUserId());
        }
        return out;
    }

    /** page 为 0-based。created_at 同秒批量加入时补 user_id 次序，防翻页重漏。 */
    default Page<UserBlacklist> searchPage(int page, int size) {
        return searchPage(page, size, null);
    }

    /** keyword 只匹配用户ID/来源，原因自由文本不参与；通配符转义。 */
    default Page<UserBlacklist> searchPage(int page, int size, String keyword) {
        var q = Wrappers.<UserBlacklist>lambdaQuery()
                .orderByDesc(UserBlacklist::getCreatedAt)
                .orderByDesc(UserBlacklist::getUserId);
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("CAST(user_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("source ILIKE {0} ESCAPE '\\'", like));
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }
}
