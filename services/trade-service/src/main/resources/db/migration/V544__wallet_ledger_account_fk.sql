-- P0-4（2026-12-04）：wallet_ledger 补上指向 wallet_account 的外键。
-- TABLES: wallet_ledger（新增约束 fk_wallet_ledger_account，不改列）
-- COMPETITOR_REF: 无
-- NOTES: V388 建这两张多态表时，ledger 只有 PK + CHECK(domain)，**没有**指向 account 的外键。
--        而余额对账（DataConsistencyService）是「从 wallet_account 出发 LEFT JOIN 流水」——
--        删掉账户行之后，流水成孤儿、差额落在 JOIN 之外，任何巡检都不会红（P0-4 实测确认）。
--        本迁移先断言无孤儿行：有则 RAISE 让上线当场失败，绝不静默跳过或补假账户。
--        ON DELETE RESTRICT：账户是流水的父事实，不允许先删账户再补账。
-- ROLLBACK: ALTER TABLE wallet_ledger DROP CONSTRAINT fk_wallet_ledger_account;

DO $$
DECLARE
    orphan_count BIGINT;
BEGIN
    SELECT COUNT(*) INTO orphan_count
      FROM wallet_ledger l
      LEFT JOIN wallet_account a
        ON a.domain = l.domain
       AND a.owner_id = l.owner_id
     WHERE a.domain IS NULL;
    IF orphan_count > 0 THEN
        RAISE EXCEPTION 'wallet_ledger 存在 % 条无对应 wallet_account 的孤儿行，拒绝建立外键（先修数据再上线）', orphan_count;
    END IF;
END $$;

ALTER TABLE wallet_ledger
    ADD CONSTRAINT fk_wallet_ledger_account
    FOREIGN KEY (domain, owner_id)
    REFERENCES wallet_account (domain, owner_id)
    ON DELETE RESTRICT;