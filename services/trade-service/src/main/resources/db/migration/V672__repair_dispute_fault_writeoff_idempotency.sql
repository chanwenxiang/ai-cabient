-- MIGRATION_KIND: schema（维修创建/争议补充/消费者报修/商户报损补后端幂等凭证，纯 additive，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-30 残留第1项：此前四链只有客户端指纹落盘兜底，
--   杀进程/换设备后指纹丢失或结果未知只能禁止重提；后端无幂等键列时超时重试
--   会再建维修单/再追加争议说明/再建报修单，报损虽有 V671 键列但无载荷指纹，
--   同键改批次/原因/备注仍回放原单。对齐 V668 采购退货契约：单据行（争议补充
--   为追加型、无单据行，另建凭证表）即幂等凭证，键+SHA-256 载荷指纹同行落库，
--   同主体同键同载荷回放原单/原结果，同键异载荷 409，超长键应用层 400）
-- LOCK_RISK: low（repair_ticket/device_fault_report/inventory_adjustment 均为单据量级表；
--   ADD COLUMN 可空无默认值重写，CREATE UNIQUE INDEX 持 SHARE 锁阻塞写不阻塞读，
--   Flyway 社区版事务块内不能跑 CONCURRENTLY，对齐 V648/V652/V668 先例；
--   新凭证表为空表建表无锁风险）
-- ROLLING_COMPAT: compatible（旧副本不写新列/新表照常运行，NULL 不受部分唯一索引约束；
--   新客户端带键提交到旧副本时未知字段被忽略，滚动窗口内幂等退化为旧行为
--   （客户端指纹/未结单合并/120 秒短窗），部署后恢复；新代码部署须迁移先行，
--   否则带键插入因列/表不存在失败）
-- ROLLBACK: 可逆——DROP dispute_supplement_idempotency 表、移除三个部分唯一索引
--   并删除新增列即可；回滚后四链回到无后端键旧行为，不影响工单/库存账本体
-- TABLES: repair_ticket（+2 可空列 +1 部分唯一索引）、device_fault_report（同上）、
--   inventory_adjustment（+payload_fingerprint 1 可空列，V671 唯一索引保留）、
--   dispute_supplement_idempotency（新建凭证表）
-- COMPETITOR_REF: not-applicable（既有单据补幂等凭证列与追加型补充的凭证表，
--   非新建业务表；业务对标沿用各单据原迁移）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V671（V669/V670/V671 为并行 lane 占用），
--     本脚本取 V672；提交前父代理再核最大号，若被占整体顺延并同步代码注释。
--   · idempotency_key 上限 64 字符与 V668/V671 同口径，应用层超长 400 先行拦截，列宽不截断。
--   · 唯一维度按主体：repair_ticket (created_by, idempotency_key)、
--     device_fault_report (user_id, idempotency_key)、
--     dispute_supplement_idempotency (user_id, idempotency_key) 全表唯一、
--     inventory_adjustment 沿用 V671 (submitter_id, idempotency_key, sku_id)
--     （商户报损单行单 SKU，提交人日锁串行化同键判定，异 SKU 同键由指纹 409 收口）。
--     不同主体同键互不冲突。
--   · 部分唯一索引 WHERE idempotency_key IS NOT NULL：历史单与无键旧客户端恒 NULL，
--     互不碰撞；带键并发跨目标（换柜同键）由索引兜底，应用层 INSERT ON CONFLICT
--     DO NOTHING 后回查核对指纹（禁 DuplicateKey 同事务回查）。
--   · payload_fingerprint 存 SHA-256 hex（64 字符）：主体外全部客户端意图字段，
--     任一变化即异载荷。报损存量带键行指纹为 NULL（V671 先行落码），回放判定
--     对 NULL 指纹回落旧字段比对（柜/SKU/量/原因码/批次），不误判 409。
--   · 争议补充凭证表只存键/指纹/争议单/消息 id，不存说明原文（原文在
--     dispute_message，附图绑定在 file_attachment），凭证行与追加同事务落库，
--     追加失败整事务回滚不留假凭证。
--   · 本迁移不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单
--     （该清单只登记状态 CHECK 定义迁移，同 V648/V652/V668 口径）。

ALTER TABLE repair_ticket
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64),
    ADD COLUMN IF NOT EXISTS payload_fingerprint VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_repair_ticket_creator_idempotency_key
    ON repair_ticket (created_by, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

ALTER TABLE device_fault_report
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64),
    ADD COLUMN IF NOT EXISTS payload_fingerprint VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_device_fault_report_user_idempotency_key
    ON device_fault_report (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

ALTER TABLE inventory_adjustment
    ADD COLUMN IF NOT EXISTS payload_fingerprint VARCHAR(64);

CREATE TABLE IF NOT EXISTS dispute_supplement_idempotency (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    idempotency_key VARCHAR(64) NOT NULL,
    ticket_id VARCHAR(64) NOT NULL,
    payload_fingerprint VARCHAR(64) NOT NULL,
    message_id BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_dispute_supplement_user_idempotency_key
    ON dispute_supplement_idempotency (user_id, idempotency_key);

COMMENT ON TABLE dispute_supplement_idempotency IS
  '消费者争议补充证据幂等凭证（V672，同用户同键同载荷回放不重复追加，异载荷 409）';
