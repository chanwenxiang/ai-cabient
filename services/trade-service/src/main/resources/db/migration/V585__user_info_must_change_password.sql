-- MIGRATION_KIND: schema（user_info 加 must_change_password 列）
-- COMPETITOR_REF: N/A（账号安全：运营/商户号首登强制改密）
-- MIGRATION_REVIEWED: pending（待人工复核；ADD COLUMN 带默认值，低风险可重跑）
-- LOCK_RISK: low（ADD COLUMN IF NOT EXISTS ... DEFAULT false：PG11+ 无全表重写）
-- TABLES: user_info (+1 列)
-- NOTES: 运营账号密码开通改造。新建账号由服务端生成随机临时密码（短信下发/后台一次性回显），
--   用户首登必须改密；超管手动重置后同样置为待改密。登录签发带 mc 声明，AuthInterceptor
--   在改密完成前仅放行改密白名单端点（运营 /rbac/me/password 与商户 /merchant/password-change）；
--   登录/登出/刷新/验证码/忘记密码位于 /api/v2/auth/** 免登录区，其余业务端点一律 403。

ALTER TABLE user_info
    ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT false;

COMMENT ON COLUMN user_info.must_change_password IS '首次登录强制改密：true=当前密码为系统下发的临时密码，登录后须先改密方可使用业务接口';
