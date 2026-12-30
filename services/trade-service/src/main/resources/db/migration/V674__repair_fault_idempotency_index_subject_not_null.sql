-- MIGRATION_KIND: schema（V672 两条幂等部分唯一索引谓词补主体非空，前向重建）
-- MIGRATION_REVIEWED: yes（2026-12-30 验证红项 unique-index-nullable：
--   V672 uk_repair_ticket_creator_idempotency_key 的 created_by（V132 建表可空）
--   与 uk_device_fault_report_user_idempotency_key 的 user_id（V51 建表可空）
--   既未 COALESCE 也不在部分索引 WHERE 中。PG 唯一索引 NULL 与 NULL 不相等，
--   主体为 NULL 的带键行实际不参与防重——与现状等价地把该事实写进谓词：
--   主体非空的带键行唯一性不变，主体为空的带键行仍不防重（见 NOTES 残留）。
--   不改已在本地容器执行的 V672（改文件会使本地库 checksum 不一致、须 repair/
--   重建；测试服尚未执行本批亦无须 repair），本迁移前向 DROP+重建同名索引，
--   本地在 V673 之上直接续跑，测试服按 V672→V674 顺序执行，终态一致。
--   V672 原索引定义仍会被 unique-index-nullable 静态扫描判红（门禁扫相对
--   基线的新增文件，前向迁移不消红），已在 scripts/unique-index-exemptions.json
--   登记两条豁免并注明被本迁移取代）
-- LOCK_RISK: low（repair_ticket/device_fault_report 为单据量级表；DROP INDEX 与
--   CREATE UNIQUE INDEX 在 Flyway 事务内完成，CREATE 持 SHARE 锁阻塞写不阻塞读，
--   对齐 V672 先例不用 CONCURRENTLY。存量重复风险：主体非空带键行此前已受
--   V672 索引唯一约束，测试服/新库键列为 V672 新加全 NULL，均无重复可言；
--   仅当某库 V672 索引缺失而带键数据已存在（部分部署残留）时重建会因重复
--   失败——fail-closed，须人工核对重复行后重跑，不得删数据凑过）
-- ROLLING_COMPAT: compatible-with-caveat（旧副本不写 idempotency_key 不受影响；
--   带键写入若应用层用带目标的 ON CONFLICT (created_by, idempotency_key)
--   WHERE idempotency_key IS NOT NULL 推断索引，新谓词多出主体非空条件后
--   推断不再匹配、带键插入直接报错（fail-closed，不会产生重复单），故后端
--   ON CONFLICT 谓词须同批改为与新索引谓词完全一致；若应用层用无目标
--   ON CONFLICT DO NOTHING 则无须改。后端 lane 须核对实际写法后同批部署）
-- ROLLBACK: 可逆——DROP 两条索引并按 V672 原谓词（仅 idempotency_key IS NOT
--   NULL）重建即回 V672 形态；回滚不影响工单/报修单本体数据
-- TABLES: repair_ticket（uk_repair_ticket_creator_idempotency_key 重建）、
--   device_fault_report（uk_device_fault_report_user_idempotency_key 重建）
-- COMPETITOR_REF: not-applicable（既有幂等索引谓词收窄，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V673，本脚本取 V674；提交前再核最大号，
--     若被占整体顺延并同步豁免登记与代码注释中的 V674 字样。
--   · 不用 COALESCE 哨兵（如 COALESCE(created_by, -1)）：会把所有 NULL 主体
--     压成同一主体，同键跨匿名/系统创建者互相冲突或误回放，破坏按主体隔离；
--     且表达式索引要求 ON CONFLICT 目标同步改表达式，改动面更大。
--   · 残留（本迁移不解决）：主体为 NULL 且带 idempotency_key 的行仍可重复
--     插入。维修单带键入口为运营/商户已登录主体、消费者报修带键应有 user_id，
--     预期带键必有主体，但本 lane 未核后端代码，不在此加 CHECK
--     (idempotency_key IS NULL OR 主体 IS NOT NULL) 硬拦——若存在匿名报修
--     带键路径，CHECK 会把上报打挂。待后端 lane 确认带键主体必填（应用层
--     校验或确认无匿名带键路径）后，再前向补 CHECK NOT VALID 收口；
--     确认前应用层至少应带键时主体为空直接拒绝（fail-closed）。
--   · dispute_supplement_idempotency 的 user_id/idempotency_key 建表即
--     NOT NULL，V671 inventory_adjustment 索引不在本轮红项内，均不动。

DROP INDEX IF EXISTS uk_repair_ticket_creator_idempotency_key;

CREATE UNIQUE INDEX uk_repair_ticket_creator_idempotency_key
    ON repair_ticket (created_by, idempotency_key)
    WHERE created_by IS NOT NULL AND idempotency_key IS NOT NULL;

DROP INDEX IF EXISTS uk_device_fault_report_user_idempotency_key;

CREATE UNIQUE INDEX uk_device_fault_report_user_idempotency_key
    ON device_fault_report (user_id, idempotency_key)
    WHERE user_id IS NOT NULL AND idempotency_key IS NOT NULL;
