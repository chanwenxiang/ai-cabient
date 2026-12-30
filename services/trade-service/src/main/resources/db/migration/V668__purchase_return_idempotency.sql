-- MIGRATION_KIND: schema（purchase_return 加退货提交幂等凭证列 + 部分唯一索引，纯 additive，无数据写入）
-- MIGRATION_REVIEWED: yes（2026-12-30 待拍板项2 采购退货：退回供应商时库存出库与
--   应付冲减同事务已通，但建退货单无客户端幂等键——后台超时重试/重复提交会再建一张
--   退货单，再扣一次仓库存、再冲减一次供应商应付（仅受可退量上限兜底，部分退货必双扣）。
--   对齐 V652 盘点幂等契约：退货单行即幂等凭证，键+载荷指纹同行落库，
--   同键同载荷回放原单，同键异载荷 409，已作废单同键拒绝假成功）
-- LOCK_RISK: low（purchase_return 为单据小表；ADD COLUMN 可空无默认值重写，
--   CREATE UNIQUE INDEX 持 SHARE 锁阻塞写不阻塞读，Flyway 社区版事务块内不能跑 CONCURRENTLY，对齐 V648/V652 先例）
-- ROLLING_COMPAT: compatible（旧副本不写新列照常运行，NULL 不受部分唯一索引约束；
--   新后台带键提交到旧副本时未知字段被忽略，滚动窗口内幂等退化为旧行为，部署后恢复；
--   新代码部署须迁移先行，否则带键插入因列不存在失败）
-- ROLLBACK: 可逆——移除唯一索引 uk_purchase_return_idempotency_key 并删除新增两列即可；
--   回滚后退货幂等凭证消失，回到无键旧行为，不影响库存/应付账
-- TABLES: purchase_return（+2 可空列 +1 部分唯一索引）
-- COMPETITOR_REF: not-applicable（既有采购退货单据补幂等凭证，非新建业务表；
--   退货冲减应付的业务对标沿用 V105/V318）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V667，本脚本取 V668；提交前父代理再核
--     最大号（并行 lane 可能占号），若被占则整体顺延并同步改本注释与代码注释。
--   · idempotency_key 上限 64 字符与应付付款/盘点同口径，应用层超长 400 先行拦截，列宽不截断。
--   · 部分唯一索引 WHERE idempotency_key IS NOT NULL：历史单与无键旧客户端恒 NULL，互不碰撞；
--     带键提交全局唯一，跨采购单同键并发由索引兜底（INSERT ON CONFLICT DO NOTHING 后回查核对指纹）。
--   · payload_fingerprint 存 SHA-256 hex（64 字符）：操作人+采购单+备注/归因+逐行
--     采购行/来源分配/货位/件数（排序后），任一意图字段变化即异载荷。
--   · 本迁移不改 status 值域/CHECK，不登记 check-status-enum-parity 迁移清单
--     （该清单只登记状态 CHECK 定义迁移，同 V648/V652 口径）。

ALTER TABLE purchase_return
    ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(64),
    ADD COLUMN IF NOT EXISTS payload_fingerprint VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uk_purchase_return_idempotency_key
    ON purchase_return (idempotency_key)
    WHERE idempotency_key IS NOT NULL;
