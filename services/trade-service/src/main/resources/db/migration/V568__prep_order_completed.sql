-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: medium（prep_order 加两列 + 一次有界 UPDATE 回填；表为 2026-12-14 新建，
--   回填行数 = 已锁定且关联补货任务已完成的历史单，量级与已截断的列表同阶；不改索引）
-- ROLLBACK: 可逆——
--   UPDATE prep_order SET status = 'LOCKED', completed_at = NULL, completed_by = NULL
--       WHERE status = 'COMPLETED';
--   ALTER TABLE prep_order DROP COLUMN IF EXISTS completed_by;
--   ALTER TABLE prep_order DROP COLUMN IF EXISTS completed_at;
--   （回滚即回到「备货单永远停在 LOCKED」的旧行为：汇总/拣货清单会重新把已备完的单算进去）
-- TABLES: prep_order（改：status 增 COMPLETED + 加 completed_by / completed_at）
-- COMPETITOR_REF: CB-104
-- NOTES: 2026-12-15 代码审查发现 P1：CB-104 的状态机只有 DRAFT / LOCKED / CANCELLED，
--   补货任务完成后备货单**没有任何收口路径**——
--     · 撤销走不通：LOCKED 的撤销先调 cancelEmptyTask，而它对 COMPLETED 任务直接 409；
--     · 自动收口不存在：全仓除 controller/service/mapper/domain 外零引用 prep_order；
--     · 后果：summary() 取 DRAFT + LOCKED 全量，拣货清单把历史已备完的确认量永久累加
--       （第一次 10 支、第二次再 10 支 ⇒ 清单 20 支），商户按清单拣货会重复备货。
--   收口口径与「锁定才建任务」对齐：任务完成 = 这批货已上柜，单据随之收口为 COMPLETED，
--   不再进入汇总/拣货清单；DRAFT（待锁定）与 LOCKED（已建任务未完成）仍是未备完。
--   存量回填只认「关联任务确实 COMPLETED」的单，其余 LOCKED 一律不动（任务被取消时单据仍可撤销）。

ALTER TABLE prep_order
    ADD COLUMN IF NOT EXISTS completed_by BIGINT,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ;

COMMENT ON COLUMN prep_order.status IS 'DRAFT=待锁定 / LOCKED=已锁定（已建补货任务、未备完）/ COMPLETED=已备货完成 / CANCELLED=已撤销';
COMMENT ON COLUMN prep_order.completed_by IS '收口人（补货任务完成时的操作人；系统回写可为空）';
COMMENT ON COLUMN prep_order.completed_at IS '备货完成时间（补货任务完成时按 task_id 回写）';
COMMENT ON TABLE prep_order IS '商户备货单（CB-104）：DRAFT 可改量，LOCKED 才生成补货任务与出库，COMPLETED 备货完成，CANCELLED 整单作废';

-- 存量回填：已锁定且关联任务已完成 ⇒ 收口（没有关联任务、或任务未完成/已取消的单保持 LOCKED）
UPDATE prep_order o
SET status = 'COMPLETED',
    completed_at = COALESCE(t.completed_at, now())
FROM replenishment_task t
WHERE o.status = 'LOCKED'
  AND o.task_id = t.task_id
  AND t.status = 'COMPLETED';
