-- MIGRATION_KIND: schema（device_ops_event 加柜机盘点幂等凭证列 + 部分唯一索引，纯 additive，无数据写入）
-- MIGRATION_REVIEWED: yes（盘点串柜 P1：开门柜盘点提交此前无客户端幂等键，refId 服务端随机，
--   超时重试/异柜复用无凭证可核对；对齐自助补货 V401 clientRequestNo 契约，
--   盘点事件行即幂等凭证，键+柜机+操作人+明细指纹同行落库）
-- LOCK_RISK: low（device_ops_event 为事件小表；ADD COLUMN 可空无默认值重写，
--   CREATE UNIQUE INDEX 持 SHARE 锁阻塞写不阻塞读，Flyway 社区版事务块内不能跑 CONCURRENTLY，对齐 V648 先例）
-- ROLLING_COMPAT: compatible（旧副本不写新列照常运行，NULL 不受部分唯一索引约束；
--   新副本带键提交在旧副本上会被忽略未知字段，滚动窗口内幂等退化为旧行为，部署后恢复）
-- ROLLBACK: 可逆——DROP INDEX uk_device_ops_event_stocktake_client_request_no 后
--   DROP COLUMN 三列即可；回滚后盘点幂等凭证消失，回到无键旧行为，不影响库存账
-- TABLES: device_ops_event（+3 可空列 +1 部分唯一索引）
-- COMPETITOR_REF: CB-017, CB-091, CB-090（沿用 V589/V648 库存盘点调整对标；
--   本迁移仅给既有盘点提交补幂等凭证，无新业务能力面）
-- NOTES:
--   · clientRequestNo 上限 64 字符与自助补货同口径，应用层超长 400 先行拦截，列宽不截断。
--   · 部分唯一索引 WHERE stocktake_client_request_no IS NOT NULL：非盘点事件与旧客户端
--     无键盘点恒 NULL，互不碰撞；带键提交全局唯一，异柜/异人同键并发由索引兜底转 409。
--   · 指纹列存 SHA-256 hex（64 字符）：柜机+操作人+逐行 sku/实盘/台账快照/效期+凭证 URL。
--   · 本迁移不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单
--     （该清单只登记状态 CHECK 定义迁移，同 V648/V650 口径）。

ALTER TABLE device_ops_event
    ADD COLUMN IF NOT EXISTS stocktake_client_request_no VARCHAR(64),
    ADD COLUMN IF NOT EXISTS stocktake_operator_id BIGINT,
    ADD COLUMN IF NOT EXISTS stocktake_payload_fingerprint VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_device_ops_event_stocktake_client_request_no
    ON device_ops_event (stocktake_client_request_no)
    WHERE stocktake_client_request_no IS NOT NULL;
