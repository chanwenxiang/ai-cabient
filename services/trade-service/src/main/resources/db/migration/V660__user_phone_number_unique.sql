-- MIGRATION_KIND: schema（user_info 真实手机号部分唯一索引，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-29 后端非资金审查：phone_number 此前无
--   唯一约束，防双档全靠应用层分布式锁，而各入口锁 key 不统一
--   （ops:operator:phone / merchant:team-phone / auth:sms-register /
--   auth:phone-rebind / auth:phone-bind），跨入口并发可双占同号；
--   微信授权补绑与运营改号甚至无占用锁。本批代码已统一为
--   PhoneOccupancyLockKeys 并补齐缺锁入口，本迁移再加 DB 兜底，
--   锁失效/绕过时唯一索引 fail-closed 拒绝第二档）
-- LOCK_RISK: medium（CREATE UNIQUE INDEX 非 CONCURRENTLY：Flyway 事务内
--   建索引持 user_info SHARE 锁，阻塞写入直至建完；user_info 为账号表，
--   行数预期有限、建索引快，仍建议低峰部署。若存量已有重复真实手机号，
--   本迁移直接失败——部署前必须先扫描重复号并人工处置（合并/改号），
--   迁移内不静默删改账号）
-- ROLLING_COMPAT: compatible（旧副本不依赖该索引存在；索引只拒绝此前
--   本应被应用层拒绝的重复真实手机号写入。滚动窗口内旧副本并发双占会被
--   索引挡下并报错，属预期 fail-closed）
-- ROLLBACK: 可逆——DROP INDEX IF EXISTS uq_user_info_phone_number_real；
--   回滚后回到仅靠应用层占用锁防双档，无数据丢失
-- TABLES: user_info（新增 1 个部分唯一索引，不改列/数据）
-- COMPETITOR_REF: 不适用（账号唯一性为内部数据完整性建模，无竞品功能面对应）
-- NOTES:
--   · 号段待复核：2026-12-29 落码时现有最大号 V659，本脚本取 V660；
--     并行 lane 可能同时取号，提交前父代理再核最大号，若 V660 被占则
--     整体顺延并同步改本注释与代码注释中的 V660 字样。
--   · 部分索引谓词：仅真实手机号（^1[0-9]{10}$）且未逻辑删除行参与唯一；
--     wx{userId}/ali{userId} 游客占位符、已注销匿名化行不纳入，
--     注销后同号可重新注册。
--   · 部署前预检（只读）：SELECT phone_number, count(*) FROM user_info
--     WHERE phone_number ~ '^1[0-9]{10}$' AND is_deleted = false
--     GROUP BY phone_number HAVING count(*) > 1；有结果先人工处置再部署。
--   · 不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单。

CREATE UNIQUE INDEX IF NOT EXISTS uq_user_info_phone_number_real
    ON user_info (phone_number)
    WHERE phone_number ~ '^1[0-9]{10}$' AND is_deleted = false;
