-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 V621 积分兑券退款冻结：user_coupon.status 纳入状态值域自动对齐门禁）
-- LOCK_RISK: low（DROP 后立即以 NOT VALID 重建 CHECK，不扫存量行；测试服停机窗口执行；短暂 ACCESS EXCLUSIVE）
-- ROLLING_COMPAT: breaking（含破坏性变更：约束先 DROP 后 NOT VALID 重建；尚无生产数据，测试服可停机迁移，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——删 ck_user_coupon_status/chk_user_coupon_status 后恢复 V476 三值 CHECK（须先将 FROZEN 行处置为 UNUSED/EXPIRED）
-- TABLES: user_coupon（status CHECK 值域补 FROZEN 并恢复 chk_user_coupon_status 命名）
-- COMPETITOR_REF: CB-058

-- 背景：V621 用 DO 块动态 DROP 旧 chk_user_coupon_status 并建了 ck_user_coupon_status，
-- 静态状态值域门禁（check-status-enum-parity）无法按同名约束对账。此处统一收敛回
-- chk_user_coupon_status（静态 DROP + NOT VALID ADD，不扫存量行），与 coupon_status 字典同步含 FROZEN。
ALTER TABLE user_coupon DROP CONSTRAINT IF EXISTS ck_user_coupon_status;
ALTER TABLE user_coupon DROP CONSTRAINT IF EXISTS chk_user_coupon_status;
ALTER TABLE user_coupon
  ADD CONSTRAINT chk_user_coupon_status
  CHECK (status IN ('UNUSED', 'USED', 'EXPIRED', 'FROZEN')) NOT VALID;
-- 同迁移内立即 VALIDATE：NOT VALID 只保证新写入受检，存量行未经校验时约束
-- 在 pg_constraint.convalidated=false 状态下长期悬空，后续任何人都不敢断言
-- 存量 status 全在值域内。VALIDATE 扫存量行（SHARE UPDATE EXCLUSIVE，不阻塞
-- 读写）；若有值域外存量行则本迁移整体失败回滚（fail-closed），须先处置脏行
-- 再重跑，而不是把未验证约束留给以后。V621 的 ck_ 约束值域同为四值，正常
-- 存量应直接通过。
ALTER TABLE user_coupon VALIDATE CONSTRAINT chk_user_coupon_status;
