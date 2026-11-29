-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-093
-- MIGRATION_REVIEWED: yes（第三方收款方主数据 + 线下付款留痕；不接自动打款）
-- LOCK_RISK: low（新建两张主数据表，既有业务表仅 ADD COLUMN 与索引）
-- TABLES: settlement_payee, settlement_payee_account, supplier_payment, site_rent_bill, machine_payee_bill
-- NOTES: 收款方与提现账户分离；账号 AES-GCM 密文落库，DTO 只返回掩码。存量业务行不回填。

CREATE TABLE settlement_payee (
    payee_id     BIGSERIAL PRIMARY KEY,
    payee_type   VARCHAR(16) NOT NULL CHECK (payee_type IN ('COMPANY', 'PERSONAL')),
    category     VARCHAR(16) NOT NULL CHECK (category IN ('SUPPLIER', 'SITE', 'OPERATOR', 'OTHER')),
    payee_name   VARCHAR(128) NOT NULL,
    supplier_id  VARCHAR(32) REFERENCES supplier (supplier_id),
    site_contract_id BIGINT REFERENCES site_contract (contract_id),
    device_id    VARCHAR(64) REFERENCES device_info (device_id),
    contact_name VARCHAR(64),
    contact_phone VARCHAR(32),
    status       VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    remark       VARCHAR(500),
    created_by   BIGINT,
    updated_by   BIGINT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_settlement_payee_category_status ON settlement_payee (category, status, payee_id DESC);

CREATE TABLE settlement_payee_account (
    account_id       BIGSERIAL PRIMARY KEY,
    payee_id         BIGINT NOT NULL REFERENCES settlement_payee (payee_id),
    channel          VARCHAR(16) NOT NULL CHECK (channel IN ('ALIPAY', 'BANK')),
    account_type     VARCHAR(16) NOT NULL CHECK (account_type IN ('COMPANY', 'PERSONAL')),
    account_name     VARCHAR(128) NOT NULL,
    account_no_cipher TEXT NOT NULL,
    account_no_mask  VARCHAR(64) NOT NULL,
    bank_name        VARCHAR(128),
    bank_province    VARCHAR(64),
    bank_city        VARCHAR(64),
    bank_branch      VARCHAR(128),
    bank_code        VARCHAR(32),
    is_default       BOOLEAN NOT NULL DEFAULT false,
    status           VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_by       BIGINT,
    updated_by       BIGINT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_settlement_payee_account_payee ON settlement_payee_account (payee_id, status, account_id);
CREATE UNIQUE INDEX uq_settlement_payee_default
    ON settlement_payee_account (payee_id) WHERE is_default = true AND status = 'ACTIVE';

ALTER TABLE supplier_payment
    ADD COLUMN IF NOT EXISTS payee_id BIGINT REFERENCES settlement_payee (payee_id),
    ADD COLUMN IF NOT EXISTS payee_account_id BIGINT REFERENCES settlement_payee_account (account_id),
    ADD COLUMN IF NOT EXISTS payee_name_snapshot VARCHAR(128),
    ADD COLUMN IF NOT EXISTS account_name_snapshot VARCHAR(128),
    ADD COLUMN IF NOT EXISTS account_no_mask_snapshot VARCHAR(64),
    ADD COLUMN IF NOT EXISTS channel_snapshot VARCHAR(16),
    ADD COLUMN IF NOT EXISTS voucher_no VARCHAR(128),
    ADD COLUMN IF NOT EXISTS paid_at TIMESTAMPTZ;

ALTER TABLE site_rent_bill
    ADD COLUMN IF NOT EXISTS payee_id BIGINT REFERENCES settlement_payee (payee_id),
    ADD COLUMN IF NOT EXISTS payee_account_id BIGINT REFERENCES settlement_payee_account (account_id),
    ADD COLUMN IF NOT EXISTS payee_name_snapshot VARCHAR(128),
    ADD COLUMN IF NOT EXISTS account_name_snapshot VARCHAR(128),
    ADD COLUMN IF NOT EXISTS account_no_mask_snapshot VARCHAR(64),
    ADD COLUMN IF NOT EXISTS channel_snapshot VARCHAR(16);

ALTER TABLE machine_payee_bill
    ADD COLUMN IF NOT EXISTS payee_id BIGINT REFERENCES settlement_payee (payee_id),
    ADD COLUMN IF NOT EXISTS payee_account_id BIGINT REFERENCES settlement_payee_account (account_id),
    ADD COLUMN IF NOT EXISTS payee_name_snapshot VARCHAR(128),
    ADD COLUMN IF NOT EXISTS account_name_snapshot VARCHAR(128),
    ADD COLUMN IF NOT EXISTS account_no_mask_snapshot VARCHAR(64),
    ADD COLUMN IF NOT EXISTS channel_snapshot VARCHAR(16),
    ADD COLUMN IF NOT EXISTS settled_by BIGINT,
    ADD COLUMN IF NOT EXISTS voucher_no VARCHAR(128),
    ADD COLUMN IF NOT EXISTS paid_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS payment_remark VARCHAR(500);
