-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-29 验收实证：采购单待审批取消两次均回
--   「数据校验未通过」且仍待审批。根因=V476 建 chk_approval_instance_status
--   时按当时写点穷举只收 {PENDING,APPROVED,REJECTED} 并明言 CANCELLED 无写点；
--   此后 ApprovalWorkflowService.cancelPending 新增写点把实例落 CANCELLED
--   （业务单作废同步取消待审批实例），NOT VALID 约束仍校验新行更新，
--   取消采购单/库存调整撤回等所有走 cancelPending 的待审批作废必撞 CHECK
--   整事务回滚，全局异常只回泛化校验文案，运营看不到原因。本迁移把
--   CANCELLED 入域，与 SysDictBootstrap approval_instance_status 族 +
--   shared-dict 同步扩域）
-- LOCK_RISK: low（DROP/ADD CHECK ... NOT VALID 只取短暂 ACCESS EXCLUSIVE，
--   不扫存量行；approval_instance 为审批量级小表）
-- ROLLING_COMPAT: compatible（只放宽状态域：旧副本不写 CANCELLED 不受影响；
--   新副本 cancelPending 在迁移执行前仍会被旧约束拒绝，部署顺序须迁移
--   先于或同批于取消入口放量）
-- ROLLBACK: 可逆——恢复旧值域前须先处置 CANCELLED 存量行（改回 PENDING
--   会复活已作废单的审批待办，不得直接改；应先确认对应业务单已作废后
--   再评估），否则旧 CHECK 无法建立
-- TABLES: approval_instance（DROP/ADD 1 个状态 CHECK 约束）
-- COMPETITOR_REF: CB-036（状态域收口口径；本迁移仅修写点与约束值域错位，
--   无新业务能力面）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V662，本脚本取 V663；提交前父代理
--     再核最大号（并行 lane 可能占号），若被占则整体顺延并同步改本注释。
--   · approval_task_status 不动：任务级终态仍是 SKIPPED，无 CANCELLED 写点。
--   · 存量行状态均在旧窄域内，天然满足新宽域，无需回填；NOT VALID 与
--     V464-V479 批次同口径，VALIDATE 解耦为运维动作。

ALTER TABLE approval_instance DROP CONSTRAINT IF EXISTS chk_approval_instance_status;
ALTER TABLE approval_instance
  ADD CONSTRAINT chk_approval_instance_status
  CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED'))
  NOT VALID;
