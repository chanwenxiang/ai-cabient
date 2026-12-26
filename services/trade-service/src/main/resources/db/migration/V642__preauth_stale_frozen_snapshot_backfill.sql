-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-26 预授权存量卡死行一次性回填：2026-12-25 测试服实锤
--   真实消费后预授权长期 FROZEN——capture 已在 reload 副本上写 CAPTURED，结算编排手里的
--   旧副本整行 save 把终态盖回 FROZEN；钱与 consumer_preauth_hold 实际已终结，
--   只有 shopping_session.preauth_status 快照卡死。写侧已修（ConsumerPreauthService
--   终态同步回调用方实体 + ShoppingSessionMapper.save 终态吸收守卫），本迁移只清存量）
-- LOCK_RISK: low（shopping_session 两条条件 UPDATE，仅命中快照 FROZEN 且 hold 已终态的
--   存量行，行数预期极少；不建索引、不改表结构，行锁随 Flyway 事务释放）
-- ROLLING_COMPAT: breaking（存量行语义由「仍冻结」翻为终态：旧副本若在迁移后仍整行
--   save，可把终态再盖回 FROZEN，且旧 release/capture 入口见快照 FROZEN 会按
--   preauth_cents 对账户冻结二次释放/冲抵。执行前须先部署含终态守卫的版本并停旧副本/
--   停写；尚无生产数据，测试服停机窗口执行）
-- ROLLBACK: 不做逆向回滚——CAPTURED/RELEASED 是真实资金终局，回滚成 FROZEN 会重开
--   二次释放/冲抵风险；如需再纠正，以新迁移按 hold 终态重新对齐，勿改本文件。
-- TABLES: shopping_session（preauth_status 快照对齐）, consumer_preauth_hold（只读锚点）
-- COMPETITOR_REF: CB-005（消费者开门预冻结；本迁移为存量状态对齐，无新功能面）
-- NOTES:
--   · 锚定条件（两条 UPDATE 共通）：快照 UPPER(preauth_status)='FROZEN'（旧值锚定，
--     重放幂等）AND 同 session_id 的 hold 已终态 AND hold.user_id = session.user_id
--     （防串户对齐）。不锚金额相等：clearSessionPreauth 释放时把 hold_cents 清 0，
--     与快照 preauth_cents 本就不等，锚金额会漏掉这类卡死行。
--   · 已完成/已冲抵会话：hold='CAPTURED' ⇒ 快照对齐 'CAPTURED'。锚 hold 终态而非
--     session.state='COMPLETED'：COMPLETED 后转 DISPUTED、差额不足转待支付等会话
--     同样已 capture，按 state 锚会漏；反之仅 state=COMPLETED 而 hold 仍 FROZEN 的
--     会话钱真冻结（渠道支付未释放/冲抵未发生），绝不靠迁移翻状态掩盖。
--   · 已释放：hold='RELEASED' ⇒ 快照对齐 'RELEASED' 终态（取消/超时/渠道腿释放后
--     被旧副本盖回 FROZEN 的存量行）。
--   · 明确不动：hold 仍 FROZEN（须走 ConsumerPreauthService 释放/冲抵并记流水）、
--     无 hold 行（无资金终局证据，留待运营核查）、快照已终态或 NONE 的行。
--   · 只改 preauth_status 与 updated_at；preauth_cents 保留原冻结额作审计（与服务层
--     终态写入一致，capture/release 只改 status 不清金额）。不动 user_account 的
--     frozen_cents/balance_cents、不动 hold 表、不补写任何资金流水——钱在 capture/
--     release 当时已终结并记账，本迁移零资金移动。

-- 1) 已完成/已冲抵：hold 已 CAPTURED，快照 FROZEN 对齐 CAPTURED
UPDATE shopping_session s
SET preauth_status = 'CAPTURED',
    updated_at = NOW()
FROM consumer_preauth_hold h
WHERE h.session_id = s.session_id
  AND h.user_id = s.user_id
  AND UPPER(COALESCE(s.preauth_status, '')) = 'FROZEN'
  AND UPPER(COALESCE(h.status, '')) = 'CAPTURED';

-- 2) 已释放：hold 已 RELEASED，快照 FROZEN 对齐 RELEASED 终态
UPDATE shopping_session s
SET preauth_status = 'RELEASED',
    updated_at = NOW()
FROM consumer_preauth_hold h
WHERE h.session_id = s.session_id
  AND h.user_id = s.user_id
  AND UPPER(COALESCE(s.preauth_status, '')) = 'FROZEN'
  AND UPPER(COALESCE(h.status, '')) = 'RELEASED';
