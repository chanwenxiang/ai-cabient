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
-- 保持 NOT VALID 不在迁移内全表校验存量：check-status-enum-parity 明令禁止
-- VALIDATE CONSTRAINT（大表全扫 + 存量脏值会让 Flyway 失败＝部署失败）。
-- 存量行此前已受 V621 同四值 ck_user_coupon_status 约束，值域并未放宽。
