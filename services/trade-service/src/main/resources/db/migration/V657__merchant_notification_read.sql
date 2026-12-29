-- MIGRATION_KIND: schema（新增 merchant_notification_read 表，纯 DDL，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-29 外部82条 M13：商户消息已读此前写共享
--   notification_log.read_at，一个成员点开全商户已读、未读角标对所有人下降，
--   其他成员永远看不到未读提醒。改为按人已读行：新标记只写本表；存量
--   read_at 非空仍视为已读（不回填、不让历史消息全变未读），判定=两者或）
-- LOCK_RISK: low（新建空表 + 一个索引，不触碰 notification_log 热表结构）
-- ROLLING_COMPAT: compatible（旧副本忽略新表，已读仍走 read_at 共享口径；
--   新副本上线后新标记只落本表，回滚旧副本时这批已读会重新显示未读，无数据损坏）
-- ROLLBACK: 可逆——回滚即删除新建的 merchant_notification_read 表（建表逆向操作）；回滚后已读回到商户级共享口径
-- TABLES: merchant_notification_read（新增 1 表）
-- COMPETITOR_REF: CB-100
--   （CB-100 通知按自然人而非平台账号建模口径：本迁移仅把站内通知已读状态从商户级共享 read_at
--   改为按操作员一行记录，非新业务能力）
-- NOTES:
--   · 号段：V656 已被 approval_instance_signed_amount 占用，本脚本取 V657；
--     并行 lane 可能同时取号，提交前父代理再核最大号，若 V657 被占则整体顺延并同步改本注释。
--   · 不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单（同 V652/V653/V656 口径）。
--   · 不设 FK：notification_log 为高频追加表且存在清理/归档路径，悬空已读行无害
--     （判定以消息行为主表左连），避免 FK 锁与清理顺序耦合。

CREATE TABLE IF NOT EXISTS merchant_notification_read (
    notification_id BIGINT NOT NULL,
    user_id         BIGINT NOT NULL,
    read_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (notification_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_merchant_notification_read_user
    ON merchant_notification_read (user_id, notification_id);

COMMENT ON TABLE merchant_notification_read IS
    '商户消息按人已读（M13）：一行=某成员已读某条商户消息；与 notification_log.read_at 存量共享已读取或判定';
COMMENT ON COLUMN merchant_notification_read.notification_id IS 'notification_log.id';
COMMENT ON COLUMN merchant_notification_read.user_id IS '已读成员 user_id';
COMMENT ON COLUMN merchant_notification_read.read_at IS '该成员已读时间';
