-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-088
-- MIGRATION_REVIEWED: yes（死索引清理，行为零变化）
-- LOCK_RISK: low（仅 DROP 一个局部唯一索引，不锁热表写入）
-- TABLES: user_info
-- NOTES: uk_user_wx_official_binding ON (user_id, wx_official_app_id) 中 user_id 是 user_info 主键，
--        同一 user_id 最多只有一行，该唯一索引永不触发（88052136 多角色绑定后已成死约束）。
--        同账号重复绑定本就走 UPDATE 覆盖、天然幂等，无需索引兜底；代码侧同步删除不可达的 DuplicateKeyException 分支。

DROP INDEX IF EXISTS uk_user_wx_official_binding;
