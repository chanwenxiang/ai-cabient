-- MIGRATION_KIND: backfill
-- 种类说明：schema（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24 安全修复路3：短信验证码明文落库、TOTP secret 明文落库、
--        设备 MQTT secret 明文落库三处凭据 at-rest 加固）
-- LOCK_RISK: low（sms_verification_code / user_info / device_mqtt_credential 均为小表；
--        ADD COLUMN 可空、DROP COLUMN code、扩宽 totp_secret/mqtt_secret 均为元数据级操作）
-- ROLLBACK: 不可逆——code 明文列删除后旧版代码无法校验存量码（存量码本就全部作废，见下）；
--        回滚代码须同时恢复 code 列并让用户重新获取验证码。totp_secret/mqtt_secret 扩宽可逆，
--        但已加密行回滚到旧代码会被当明文使用而失效，须先解密回填再回滚。
-- TABLES: sms_verification_code（+code_hash/+code_salt，-code）、user_info（totp_secret 扩宽）、
--        device_mqtt_credential（mqtt_secret 扩宽）
-- COMPETITOR_REF: not-applicable（既有凭据列的存储形态加固，非新建业务表）
-- NOTES:
--   1) 短信验证码：新码只存 code_salt（16 字节随机盐 hex，与设备结算凭据同口径）+
--      code_hash = HMAC-SHA256(pepper=JWT_SECRET, salt:phone:code) hex（pepper 口径与
--      2FA 恢复码一致）。6 位码熵低，盐防彩虹/跨行关联，pepper 防拖库后离线穷举。
--      存量明文码不迁移：本迁移把未用行全部置 used_at 作废并删明文列，用户重新获取即可
--      （验证码 TTL 分钟级，作废代价为一次重发）。
--   2) TOTP secret / MQTT secret：改存 PayoutFieldCipher 的 AES-256-GCM 密文
--      （base64(iv):base64(ct+tag)，密钥 AICABINET_PAYOUT_ENCRYPTION_KEY）。
--      存量明文行由应用启动时 CredentialEncryptionBackfill 用同一密钥加密回填
--      （SQL 迁移拿不到 env 密钥，禁止把密钥写进迁移文件）；回填幂等，明文判据=不含 ':'
--      （Base32 / base64url 明文均不含冒号，密文必含）。密钥缺失且存在明文行时启动失败
--      （fail-closed），部署前必须先配 AICABINET_PAYOUT_ENCRYPTION_KEY。
--   3) 部署顺序：先停旧实例再启新版（滚动混跑时旧实例仍写明文码/明文 secret，
--      新实例校验会拒绝；短信码作废重发、TOTP/MQTT 明文行靠下次启动回填）。
--   编号：落码时最大 V622，本批取 V623；并行批次可能占用，合并前复核。

-- 短信验证码：加盐+哈希列，作废存量明文码，删明文列
ALTER TABLE sms_verification_code
    ADD COLUMN IF NOT EXISTS code_hash VARCHAR(64),
    ADD COLUMN IF NOT EXISTS code_salt VARCHAR(32);

UPDATE sms_verification_code
   SET used_at = NOW()
 WHERE used_at IS NULL;

ALTER TABLE sms_verification_code
    DROP COLUMN IF EXISTS code;

COMMENT ON COLUMN sms_verification_code.code_hash IS 'HMAC-SHA256(pepper=JWT_SECRET, code_salt:phone:code) hex；明文码不落库（V623）';
COMMENT ON COLUMN sms_verification_code.code_salt IS '16 字节随机盐 hex，与设备结算凭据同口径（V623）';

-- TOTP secret：密文约 81 字符（iv b64 16 + ':' + ct b64 64），扩宽到 255 留余量
ALTER TABLE user_info
    ALTER COLUMN totp_secret TYPE VARCHAR(255);

COMMENT ON COLUMN user_info.totp_secret IS '运营 TOTP 密钥 AES-256-GCM 密文（PayoutFieldCipher，密钥 AICABINET_PAYOUT_ENCRYPTION_KEY）；存量明文由启动回填加密（V623）';

-- 设备 MQTT secret：密文约 97 字符，原 VARCHAR(128) 勉强够，扩宽到 255 留余量
ALTER TABLE device_mqtt_credential
    ALTER COLUMN mqtt_secret TYPE VARCHAR(255);

COMMENT ON COLUMN device_mqtt_credential.mqtt_secret IS '设备 MQTT secret AES-256-GCM 密文（PayoutFieldCipher）；生成 EMQX bootstrap 时由服务层解密，存量明文由启动回填加密（V623）';
