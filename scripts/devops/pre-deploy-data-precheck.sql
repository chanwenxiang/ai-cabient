-- 部署前存量数据预检（只读，真扫目标库；2026-12-30 残留第 5 项落码）
--
-- 背景：此前 V660/V662/V669/V670/V671 只在迁移头注释里写了「部署前扫描」说明，
-- 从未真扫。存量脏数据会让迁移在 trade 启动时直接失败（V660 唯一索引、
-- V671 VALIDATE）或静默写错（V662 按 sku_id 回填品类快照，sku_id 重复时
-- 任选一行）。本脚本把说明变成可执行真扫，并已接进 scripts/deploy-prod.sh
-- [4b/7]（checksum 漂移对账之后、构建之前，红=中止部署）。
--
-- 覆盖（口径逐条对齐迁移原文，改迁移值域/谓词时必须同步改本脚本）：
--   [1] V660 user_info 重复真实手机号：谓词与部分唯一索引完全一致
--       （phone_number ~ '^1[0-9]{10}$' AND is_deleted = false）。
--       wx{userId}/ali{userId} 游客占位、空值、已逻辑删除行不参与唯一，
--       只计数告知、不阻断；非真实号非占位的其它格式（如带 +86 前缀）
--       与 is_deleted IS NULL 的真实号行会绕过唯一索引，记 WARN 不阻断。
--   [2] V662 sku_catalog.sku_id 全局唯一：重复 sku_id 组数、其中多品类
--       组数、受影响 cabinet_order_line 行数。sku_id 实体上是 @TableId，
--       若 DB 里真有重复说明主键约束缺失/被绕过，同样阻断。
--   [3] V671 VALIDATE 前存量状态：notification_log.status 值域
--       {SENT,FAILED,CLOSED}（V667）、notification_dispatch_outbox.status
--       值域 {PENDING,FAILED,SENT,DEAD,CLOSED}。VALIDATE 会全表校验，
--       有脏值迁移必失败，故阻断。NULL 按 CHECK 语义通过（UNKNOWN），
--       只记 WARN。
--   [4] V669 新 CHECK（NOT VALID）存量脏值：repair_ticket.source
--       {OPS,MERCHANT}、device_fault_report.status
--       {PENDING,PROCESSING,HANDLED,WITHDRAWN}。NOT VALID 本身不扫存量、
--       部署不会因此失败，但脏值会让后续 VALIDATE 必挂且值域名存实亡，
--       按阻断处理，先人工处置再部署。
--   [5] V670 新 CHECK（NOT VALID）存量脏值：order_revenue_split
--       adjustment_seq / wallet_pending_settle_cents 非负；
--       batch_refund.reason_code 值域（V661 建、V670 补建兜底，NULL 合法）。
--   [6] V668 部分唯一索引存量重复：purchase_return.idempotency_key
--       非空重复（与 V660 同类失败模式，同批一并扫）。
--   [7] V672/V674 幂等索引存量重复：repair_ticket(created_by,
--       idempotency_key)、device_fault_report(user_id, idempotency_key)
--       主体非空带键重复组阻断（V674 重建索引会因重复失败）；主体为空
--       带键行不参与防重（已知残留），计数 WARN。dispute_supplement_
--       idempotency 表已存在时同扫 (user_id, idempotency_key) 重复。
--   [8] V670 前置权限行：ops_permission 必须有 merchant:devices:list，
--       缺失时 V670 直接 RAISE 且维修权限成孤儿，阻断。
--   [9] V673 维修权限收窄前置：merchant:repair:view/request 两权限行
--       与至少一个目标角色（merchant_store_manager/merchant_
--       replenisher/merchant/merchant_admin）必须存在，缺失阻断
--       （否则收窄会把两码从所有角色撤销）；将被撤销两码的现有角色
--       清单只告知留痕，不阻断。
--       ⚠️ 目标库水位低于 V665（repair_ticket.source 列不存在）时，两权限行
--       尚未由 V665 创建，同批部署会按 V665→V673 顺序先建后收窄 ⇒ 两权限行
--       存在性记 SKIP 不阻断；目标角色存在性仍始终校验。
--   [10] V669 CHECK 的 NULL 面：repair_ticket.source /
--       device_fault_report.status 的 NULL 行计数 WARN（与 [3] 同口径：
--       CHECK 对 NULL 按 UNKNOWN 通过，但属数据质量问题；非 NULL 脏值
--       仍由 [4] 阻断）。
--   不扫：V663 approval_instance 状态 CHECK 是扩域（旧域为新域子集），
--       存量天然满足；V671 inventory_adjustment 幂等索引建在新列上
--       （存量全 NULL），无重复可能。
--
-- 列/表尚不存在时（目标库水位低于对应迁移，如 source 列 V665 才加）：
--   该项记 SKIP 不阻断——迁移加列带默认值/NULL，存量无脏值可能；
--   列已存在（水位已过或部分部署残留）才真扫。
--
-- 只读保证：全程 BEGIN TRANSACTION READ ONLY，任何写语句都会被 PG 拒绝；
--   脚本本身也只有 SELECT / DO 中的 RAISE NOTICE。手机号样本脱敏
--   （前 3 后 4），不输出完整号码。
--
-- 判定标准：阻断项 = 0 才可部署（脚本以 PASS 结束、退出码 0）；
--   任一阻断项 > 0 脚本 RAISE EXCEPTION、psql 非零退出，部署中止。
--   WARN 不阻断，但须在部署记录里留痕并排期处置。
--
-- 有阻断时的处置路径（一律人工确认，脚本不自动修数据）：
--   · 重复手机号：逐组核对 user_ids，确认同一人双档则合并账号
--     （订单/钱包/商户关系迁移须走既有合并流程），不同人则改号/注销
--     误占档；处置后重跑本脚本至 PASS 再部署。
--   · 重复 sku_id：确认目录真值行，合并/删除多余目录行；若 V662 已
--     应用过，还须人工核对受影响订单行的 category_snapshot 是否写错。
--   · 状态/CHECK 脏值：逐条确认业务含义后订正为值域内值或走作废流程，
--     不得为过迁移把脏值批量改成任意合法值。
--
-- 手工执行（测试服/目标库，凭据留在 postgres 容器 env 内不落盘）：
--   cd /data/apps/ai-cabinet
--   docker compose -p ai-cabinet --env-file infra/.env.production \
--     -f infra/docker-compose.yml -f infra/docker-compose.apps.yml \
--     -f infra/docker-compose.production.yml \
--     -f infra/docker-compose.prod-server.yml \
--     -f infra/docker-compose.xxljob.yml --profile apps \
--     exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' \
--     < scripts/devops/pre-deploy-data-precheck.sql
-- 本机直连库时：psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f scripts/devops/pre-deploy-data-precheck.sql
-- （含 psql 元命令，必须用 psql 执行，不要喂给 JDBC/迁移工具。）

\set ON_ERROR_STOP on
\pset pager off

BEGIN TRANSACTION READ ONLY;
SET LOCAL statement_timeout = '180s';
SET LOCAL lock_timeout = '10s';
SELECT set_config('precheck.blockers', '0', false),
       set_config('precheck.warnings', '0', false);

\echo == [0] 目标库水位（仅告知） ==
DO $$
DECLARE
    head_version TEXT;
    failed_count BIGINT;
BEGIN
    IF to_regclass('flyway_schema_history') IS NULL THEN
        RAISE NOTICE '[0] flyway_schema_history 不存在（空库/未迁移库），后续各项按列存在性决定扫/SKIP';
        RETURN;
    END IF;
    SELECT version INTO head_version FROM flyway_schema_history
     WHERE version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1;
    SELECT count(*) INTO failed_count FROM flyway_schema_history WHERE success = false;
    RAISE NOTICE '[0] Flyway 最新已应用版本=V%，失败记录=% 条', COALESCE(head_version, '(无)'), failed_count;
    IF failed_count > 0 THEN
        PERFORM set_config('precheck.blockers',
            (current_setting('precheck.blockers')::int + 1)::text, false);
        RAISE NOTICE '[0] BLOCKER: flyway_schema_history 有失败记录，先按 repair 流程处置再部署';
    END IF;
END $$;

\echo == [1] V660 重复真实手机号 ==
DO $$
DECLARE
    dup_groups BIGINT;
    dup_rows BIGINT;
    sample TEXT;
    placeholder_count BIGINT;
    empty_count BIGINT;
    deleted_real_count BIGINT;
    other_format_count BIGINT;
    null_deleted_real_count BIGINT;
    index_exists BOOLEAN;
BEGIN
    IF to_regclass('user_info') IS NULL THEN
        RAISE EXCEPTION '[1] user_info 表不存在——连错库或库未初始化，中止预检';
    END IF;
    SELECT count(*), COALESCE(sum(cnt), 0) INTO dup_groups, dup_rows FROM (
        SELECT count(*) AS cnt FROM user_info
         WHERE phone_number ~ '^1[0-9]{10}$' AND is_deleted = false
         GROUP BY phone_number HAVING count(*) > 1
    ) d;
    SELECT string_agg(masked || ' x' || cnt || ' user_ids=[' || ids || ']', '; ')
      INTO sample FROM (
        SELECT left(phone_number, 3) || '****' || right(phone_number, 4) AS masked,
               count(*) AS cnt,
               string_agg(user_id::text, ',' ORDER BY user_id) AS ids
          FROM user_info
         WHERE phone_number ~ '^1[0-9]{10}$' AND is_deleted = false
         GROUP BY phone_number HAVING count(*) > 1
         ORDER BY count(*) DESC, phone_number LIMIT 20
    ) s;
    SELECT count(*) FILTER (WHERE phone_number LIKE 'wx%' OR phone_number LIKE 'ali%'),
           count(*) FILTER (WHERE phone_number IS NULL OR btrim(phone_number) = ''),
           count(*) FILTER (WHERE phone_number ~ '^1[0-9]{10}$' AND is_deleted = true),
           count(*) FILTER (WHERE phone_number IS NOT NULL AND btrim(phone_number) <> ''
                              AND phone_number !~ '^1[0-9]{10}$'
                              AND phone_number NOT LIKE 'wx%' AND phone_number NOT LIKE 'ali%'
                              AND is_deleted = false),
           count(*) FILTER (WHERE phone_number ~ '^1[0-9]{10}$' AND is_deleted IS NULL)
      INTO placeholder_count, empty_count, deleted_real_count,
           other_format_count, null_deleted_real_count
      FROM user_info;
    SELECT EXISTS (SELECT 1 FROM pg_indexes
                    WHERE indexname = 'uq_user_info_phone_number_real')
      INTO index_exists;
    RAISE NOTICE '[1] 重复真实手机号组=%，涉及行=%，唯一索引已存在=%；占位号行=%，空值行=%，已删除真实号行=%（后三类不参与唯一，仅告知）',
        dup_groups, dup_rows, index_exists, placeholder_count, empty_count, deleted_real_count;
    IF dup_groups > 0 THEN
        PERFORM set_config('precheck.blockers',
            (current_setting('precheck.blockers')::int + 1)::text, false);
        RAISE NOTICE '[1] BLOCKER: 存量重复真实手机号会让 V660 建索引直接失败。样本（脱敏，最多 20 组）: %', sample;
        RAISE NOTICE '[1] 处置：逐组人工确认合并双档或改号/注销误占档，脚本不自动修；处置后重跑至 PASS';
    END IF;
    IF other_format_count > 0 OR null_deleted_real_count > 0 THEN
        PERFORM set_config('precheck.warnings',
            (current_setting('precheck.warnings')::int + 1)::text, false);
        RAISE NOTICE '[1] WARN: 非真实号非占位格式行=%（如带前缀号码，绕过唯一索引），is_deleted IS NULL 的真实号行=%（同样绕过），排期核对格式与删除标记',
            other_format_count, null_deleted_real_count;
    END IF;
END $$;

\echo == [2] V662 sku_id 全局唯一 ==
DO $$
DECLARE
    dup_groups BIGINT;
    multi_category_groups BIGINT;
    impacted_lines BIGINT;
    sample TEXT;
    pk_exists BOOLEAN;
BEGIN
    IF to_regclass('sku_catalog') IS NULL THEN
        RAISE EXCEPTION '[2] sku_catalog 表不存在——连错库或库未初始化，中止预检';
    END IF;
    SELECT count(*),
           count(*) FILTER (WHERE distinct_categories > 1)
      INTO dup_groups, multi_category_groups FROM (
        SELECT sku_id, count(DISTINCT category) AS distinct_categories
          FROM sku_catalog GROUP BY sku_id HAVING count(*) > 1
    ) d;
    SELECT string_agg(sku_id || ' x' || cnt || ' categories=[' || cats || ']', '; ')
      INTO sample FROM (
        SELECT sku_id, count(*) AS cnt,
               string_agg(DISTINCT COALESCE(category, '(null)'), '|') AS cats
          FROM sku_catalog GROUP BY sku_id HAVING count(*) > 1
         ORDER BY count(*) DESC, sku_id LIMIT 20
    ) s;
    IF to_regclass('cabinet_order_line') IS NOT NULL THEN
        SELECT count(*) INTO impacted_lines FROM cabinet_order_line l
         WHERE l.sku_id IN (SELECT sku_id FROM sku_catalog
                             GROUP BY sku_id HAVING count(*) > 1);
    ELSE
        impacted_lines := 0;
    END IF;
    SELECT EXISTS (
        SELECT 1 FROM pg_constraint c
         WHERE c.conrelid = 'sku_catalog'::regclass AND c.contype = 'p'
    ) INTO pk_exists;
    RAISE NOTICE '[2] 重复 sku_id 组=%，其中多品类组=%，受影响订单行=%，sku_catalog 主键约束存在=%',
        dup_groups, multi_category_groups, impacted_lines, pk_exists;
    IF dup_groups > 0 THEN
        PERFORM set_config('precheck.blockers',
            (current_setting('precheck.blockers')::int + 1)::text, false);
        RAISE NOTICE '[2] BLOCKER: sku_id 非全局唯一，V662 回填 category_snapshot 会任选一行。样本（最多 20 组）: %', sample;
        RAISE NOTICE '[2] 处置：人工确认目录真值行后合并/删除多余行；V662 已应用过的库还须核对受影响订单行快照';
    END IF;
    IF NOT pk_exists THEN
        PERFORM set_config('precheck.warnings',
            (current_setting('precheck.warnings')::int + 1)::text, false);
        RAISE NOTICE '[2] WARN: sku_catalog 无主键约束，sku_id 唯一性仅靠应用层，排期补主键/唯一索引';
    END IF;
END $$;

\echo == [3] V671 VALIDATE 前存量状态 ==
DO $$
DECLARE
    bad_count BIGINT;
    null_count BIGINT;
    sample TEXT;
BEGIN
    IF to_regclass('notification_log') IS NULL THEN
        RAISE NOTICE '[3] SKIP: notification_log 不存在（水位低于建表迁移）';
    ELSE
        SELECT count(*) FILTER (WHERE status IS NOT NULL
                                  AND status NOT IN ('SENT', 'FAILED', 'CLOSED')),
               count(*) FILTER (WHERE status IS NULL)
          INTO bad_count, null_count FROM notification_log;
        SELECT string_agg(id::text || ':' || status, ', ') INTO sample FROM (
            SELECT id, status FROM notification_log
             WHERE status IS NOT NULL AND status NOT IN ('SENT', 'FAILED', 'CLOSED')
             ORDER BY id LIMIT 20
        ) s;
        RAISE NOTICE '[3] notification_log 脏状态行=%，NULL 状态行=%', bad_count, null_count;
        IF bad_count > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[3] BLOCKER: V671 VALIDATE chk_notification_log_status 必失败。样本 id:status（最多 20）: %', sample;
        END IF;
        IF null_count > 0 THEN
            PERFORM set_config('precheck.warnings',
                (current_setting('precheck.warnings')::int + 1)::text, false);
            RAISE NOTICE '[3] WARN: notification_log 有 NULL 状态行（CHECK 语义通过 VALIDATE，但属数据质量问题）';
        END IF;
    END IF;

    IF to_regclass('notification_dispatch_outbox') IS NULL THEN
        RAISE NOTICE '[3] SKIP: notification_dispatch_outbox 不存在（水位低于建表迁移）';
    ELSE
        SELECT count(*) FILTER (WHERE status IS NOT NULL
                                  AND status NOT IN ('PENDING', 'FAILED', 'SENT', 'DEAD', 'CLOSED')),
               count(*) FILTER (WHERE status IS NULL)
          INTO bad_count, null_count FROM notification_dispatch_outbox;
        SELECT string_agg(id::text || ':' || status, ', ') INTO sample FROM (
            SELECT id, status FROM notification_dispatch_outbox
             WHERE status IS NOT NULL
               AND status NOT IN ('PENDING', 'FAILED', 'SENT', 'DEAD', 'CLOSED')
             ORDER BY id LIMIT 20
        ) s;
        RAISE NOTICE '[3] notification_dispatch_outbox 脏状态行=%，NULL 状态行=%', bad_count, null_count;
        IF bad_count > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[3] BLOCKER: V671 VALIDATE chk_notification_dispatch_outbox_status 必失败。样本 id:status（最多 20）: %', sample;
        END IF;
        IF null_count > 0 THEN
            PERFORM set_config('precheck.warnings',
                (current_setting('precheck.warnings')::int + 1)::text, false);
            RAISE NOTICE '[3] WARN: notification_dispatch_outbox 有 NULL 状态行（CHECK 语义通过 VALIDATE，但属数据质量问题）';
        END IF;
    END IF;
END $$;

\echo == [4] V669 新 CHECK 存量脏值 ==
DO $$
DECLARE
    bad_count BIGINT;
    sample TEXT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'repair_ticket' AND column_name = 'source') THEN
        RAISE NOTICE '[4] SKIP: repair_ticket.source 列不存在（水位低于 V665，迁移加列默认 OPS 无脏值可能）';
    ELSE
        EXECUTE $q$
            SELECT count(*) FROM repair_ticket
             WHERE source IS NOT NULL AND source NOT IN ('OPS', 'MERCHANT')
        $q$ INTO bad_count;
        EXECUTE $q$
            SELECT string_agg(ticket_id::text || ':' || source, ', ') FROM (
                SELECT ticket_id, source FROM repair_ticket
                 WHERE source IS NOT NULL AND source NOT IN ('OPS', 'MERCHANT')
                 ORDER BY ticket_id LIMIT 20
            ) s
        $q$ INTO sample;
        RAISE NOTICE '[4] repair_ticket.source 脏值行=%', bad_count;
        IF bad_count > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[4] BLOCKER: chk_repair_ticket_source 存量脏值（NOT VALID 不拦部署，但后续 VALIDATE 必挂）。样本 ticket_id:source: %', sample;
        END IF;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'device_fault_report' AND column_name = 'status') THEN
        RAISE NOTICE '[4] SKIP: device_fault_report.status 列不存在（水位低于 V666，迁移加列默认 PENDING 无脏值可能）';
    ELSE
        EXECUTE $q$
            SELECT count(*) FROM device_fault_report
             WHERE status IS NOT NULL
               AND status NOT IN ('PENDING', 'PROCESSING', 'HANDLED', 'WITHDRAWN')
        $q$ INTO bad_count;
        EXECUTE $q$
            SELECT string_agg(id::text || ':' || status, ', ') FROM (
                SELECT id, status FROM device_fault_report
                 WHERE status IS NOT NULL
                   AND status NOT IN ('PENDING', 'PROCESSING', 'HANDLED', 'WITHDRAWN')
                 ORDER BY id LIMIT 20
            ) s
        $q$ INTO sample;
        RAISE NOTICE '[4] device_fault_report.status 脏值行=%', bad_count;
        IF bad_count > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[4] BLOCKER: chk_device_fault_report_status 存量脏值。样本 id:status: %', sample;
        END IF;
    END IF;
END $$;

\echo == [5] V670 新 CHECK 存量脏值 ==
DO $$
DECLARE
    bad_count BIGINT;
    sample TEXT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'order_revenue_split'
                      AND column_name = 'adjustment_seq') THEN
        RAISE NOTICE '[5] SKIP: order_revenue_split.adjustment_seq 列不存在（水位低于 V664，迁移加列默认 0 无负值可能）';
    ELSE
        EXECUTE $q$
            SELECT count(*) FROM order_revenue_split
             WHERE adjustment_seq < 0 OR wallet_pending_settle_cents < 0
        $q$ INTO bad_count;
        EXECUTE $q$
            SELECT string_agg(split_id || ':seq=' || adjustment_seq
                              || ',pending=' || wallet_pending_settle_cents, ', ')
              FROM (
                SELECT split_id, adjustment_seq, wallet_pending_settle_cents
                  FROM order_revenue_split
                 WHERE adjustment_seq < 0 OR wallet_pending_settle_cents < 0
                 ORDER BY split_id LIMIT 20
            ) s
        $q$ INTO sample;
        RAISE NOTICE '[5] order_revenue_split 非负 CHECK 脏值行=%', bad_count;
        IF bad_count > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[5] BLOCKER: V670 两条非负 CHECK 存量负值（资金列，须人工核账，不得直接改 0）。样本: %', sample;
        END IF;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'batch_refund' AND column_name = 'reason_code') THEN
        RAISE NOTICE '[5] SKIP: batch_refund.reason_code 列不存在（水位低于 V661，迁移加列全 NULL 直接通过 CHECK）';
    ELSE
        EXECUTE $q$
            SELECT count(*) FROM batch_refund
             WHERE reason_code IS NOT NULL
               AND reason_code NOT IN ('NOT_TAKEN', 'MISRECOGNITION', 'OVERCHARGE',
                                       'KEPT_GOODS', 'DAMAGED', 'EXPIRED', 'SPOILED',
                                       'FOREIGN_OBJECT', 'OTHER')
        $q$ INTO bad_count;
        EXECUTE $q$
            SELECT string_agg(batch_id || ':' || reason_code, ', ') FROM (
                SELECT batch_id, reason_code FROM batch_refund
                 WHERE reason_code IS NOT NULL
                   AND reason_code NOT IN ('NOT_TAKEN', 'MISRECOGNITION', 'OVERCHARGE',
                                           'KEPT_GOODS', 'DAMAGED', 'EXPIRED', 'SPOILED',
                                           'FOREIGN_OBJECT', 'OTHER')
                 ORDER BY batch_id LIMIT 20
            ) s
        $q$ INTO sample;
        RAISE NOTICE '[5] batch_refund.reason_code 脏值行=%', bad_count;
        IF bad_count > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[5] BLOCKER: chk_batch_refund_reason_code 存量脏值，V661 非 NOT VALID 形态校验会失败。样本 batch_id:reason_code: %', sample;
        END IF;
    END IF;
END $$;

\echo == [6] V668 purchase_return 幂等键重复 ==
DO $$
DECLARE
    dup_groups BIGINT;
    sample TEXT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'purchase_return'
                      AND column_name = 'idempotency_key') THEN
        RAISE NOTICE '[6] SKIP: purchase_return.idempotency_key 列不存在（水位低于 V668，迁移加列全 NULL 无重复可能）';
        RETURN;
    END IF;
    EXECUTE $q$
        SELECT count(*) FROM (
            SELECT idempotency_key FROM purchase_return
             WHERE idempotency_key IS NOT NULL
             GROUP BY idempotency_key HAVING count(*) > 1
        ) d
    $q$ INTO dup_groups;
    EXECUTE $q$
        SELECT string_agg(left(idempotency_key, 8) || '... x' || cnt, '; ') FROM (
            SELECT idempotency_key, count(*) AS cnt FROM purchase_return
             WHERE idempotency_key IS NOT NULL
             GROUP BY idempotency_key HAVING count(*) > 1
             ORDER BY count(*) DESC LIMIT 20
        ) s
    $q$ INTO sample;
    RAISE NOTICE '[6] purchase_return 重复幂等键组=%', dup_groups;
    IF dup_groups > 0 THEN
        PERFORM set_config('precheck.blockers',
            (current_setting('precheck.blockers')::int + 1)::text, false);
        RAISE NOTICE '[6] BLOCKER: 存量重复幂等键会让 V668 建唯一索引直接失败。样本（键截断）: %', sample;
    END IF;
END $$;

\echo == [7] V672/V674 幂等索引存量重复 ==
DO $$
DECLARE
    dup_groups BIGINT;
    null_subject_rows BIGINT;
    sample TEXT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'repair_ticket'
                      AND column_name = 'idempotency_key') THEN
        RAISE NOTICE '[7] SKIP: repair_ticket.idempotency_key 列不存在（水位低于 V672，迁移加列全 NULL 无重复可能）';
    ELSE
        EXECUTE $q$
            SELECT count(*) FROM (
                SELECT created_by, idempotency_key FROM repair_ticket
                 WHERE created_by IS NOT NULL AND idempotency_key IS NOT NULL
                 GROUP BY created_by, idempotency_key HAVING count(*) > 1
            ) d
        $q$ INTO dup_groups;
        EXECUTE $q$
            SELECT count(*) FROM repair_ticket
             WHERE created_by IS NULL AND idempotency_key IS NOT NULL
        $q$ INTO null_subject_rows;
        EXECUTE $q$
            SELECT string_agg('created_by=' || created_by || ' key=' || left(idempotency_key, 8) || '... x' || cnt, '; ')
              FROM (
                SELECT created_by, idempotency_key, count(*) AS cnt FROM repair_ticket
                 WHERE created_by IS NOT NULL AND idempotency_key IS NOT NULL
                 GROUP BY created_by, idempotency_key HAVING count(*) > 1
                 ORDER BY count(*) DESC LIMIT 20
            ) s
        $q$ INTO sample;
        RAISE NOTICE '[7] repair_ticket 主体非空带键重复组=%，NULL 主体带键行=%', dup_groups, null_subject_rows;
        IF dup_groups > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[7] BLOCKER: 存量重复会让 V672 建索引/V674 重建索引直接失败。样本（键截断）: %', sample;
            RAISE NOTICE '[7] 处置：逐组人工核对是否同一次提交的重复单，保留真单、作废重复单后重跑；不得删数据凑过';
        END IF;
        IF null_subject_rows > 0 THEN
            PERFORM set_config('precheck.warnings',
                (current_setting('precheck.warnings')::int + 1)::text, false);
            RAISE NOTICE '[7] WARN: repair_ticket 有 NULL 主体带键行，不参与幂等防重（V674 已知残留），排期确认带键入口主体必填';
        END IF;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'device_fault_report'
                      AND column_name = 'idempotency_key') THEN
        RAISE NOTICE '[7] SKIP: device_fault_report.idempotency_key 列不存在（水位低于 V672，迁移加列全 NULL 无重复可能）';
    ELSE
        EXECUTE $q$
            SELECT count(*) FROM (
                SELECT user_id, idempotency_key FROM device_fault_report
                 WHERE user_id IS NOT NULL AND idempotency_key IS NOT NULL
                 GROUP BY user_id, idempotency_key HAVING count(*) > 1
            ) d
        $q$ INTO dup_groups;
        EXECUTE $q$
            SELECT count(*) FROM device_fault_report
             WHERE user_id IS NULL AND idempotency_key IS NOT NULL
        $q$ INTO null_subject_rows;
        EXECUTE $q$
            SELECT string_agg('user_id=' || user_id || ' key=' || left(idempotency_key, 8) || '... x' || cnt, '; ')
              FROM (
                SELECT user_id, idempotency_key, count(*) AS cnt FROM device_fault_report
                 WHERE user_id IS NOT NULL AND idempotency_key IS NOT NULL
                 GROUP BY user_id, idempotency_key HAVING count(*) > 1
                 ORDER BY count(*) DESC LIMIT 20
            ) s
        $q$ INTO sample;
        RAISE NOTICE '[7] device_fault_report 主体非空带键重复组=%，NULL 主体带键行=%', dup_groups, null_subject_rows;
        IF dup_groups > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[7] BLOCKER: 存量重复会让 V672 建索引/V674 重建索引直接失败。样本（键截断）: %', sample;
        END IF;
        IF null_subject_rows > 0 THEN
            PERFORM set_config('precheck.warnings',
                (current_setting('precheck.warnings')::int + 1)::text, false);
            RAISE NOTICE '[7] WARN: device_fault_report 有 NULL 主体带键行，不参与幂等防重（V674 已知残留），排期确认匿名报修带键路径';
        END IF;
    END IF;

    IF to_regclass('dispute_supplement_idempotency') IS NULL THEN
        RAISE NOTICE '[7] SKIP: dispute_supplement_idempotency 表不存在（水位低于 V672，建表即带唯一索引无存量重复）';
    ELSE
        SELECT count(*) INTO dup_groups FROM (
            SELECT user_id, idempotency_key FROM dispute_supplement_idempotency
             GROUP BY user_id, idempotency_key HAVING count(*) > 1
        ) d;
        RAISE NOTICE '[7] dispute_supplement_idempotency 重复组=%', dup_groups;
        IF dup_groups > 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[7] BLOCKER: 幂等凭证表已有重复（唯一索引缺失/被绕过），先人工核对凭证真值再部署';
        END IF;
    END IF;
END $$;

\echo == [8] V670 前置权限行 merchant:devices:list ==
DO $$
DECLARE
    parent_count BIGINT;
    orphan_count BIGINT;
BEGIN
    IF to_regclass('ops_permission') IS NULL THEN
        RAISE EXCEPTION '[8] ops_permission 表不存在——连错库或库未初始化，中止预检';
    END IF;
    SELECT count(*) INTO parent_count FROM ops_permission
     WHERE perm_code = 'merchant:devices:list';
    SELECT count(*) INTO orphan_count FROM ops_permission
     WHERE perm_code IN ('merchant:repair:view', 'merchant:repair:request')
       AND parent_id IS NULL;
    RAISE NOTICE '[8] merchant:devices:list 权限行=%，维修权限 parent_id 为空行=%（V670 会回填）',
        parent_count, orphan_count;
    IF parent_count = 0 THEN
        PERFORM set_config('precheck.blockers',
            (current_setting('precheck.blockers')::int + 1)::text, false);
        RAISE NOTICE '[8] BLOCKER: merchant:devices:list 权限行缺失，V670 会 RAISE 中止迁移且维修权限成孤儿。处置：先补权限种子（核对权限初始化迁移/种子数据为何缺失）再部署，不得绕过 V670 守卫';
    END IF;
END $$;

\echo == [9] V673 维修权限收窄前置与撤销面 ==
DO $$
DECLARE
    view_count BIGINT;
    request_count BIGINT;
    target_role_count BIGINT;
    revoke_sample TEXT;
    revoke_count BIGINT;
    v665_applied BOOLEAN;
BEGIN
    IF to_regclass('ops_permission') IS NULL OR to_regclass('ops_role') IS NULL
       OR to_regclass('ops_role_permission') IS NULL THEN
        RAISE EXCEPTION '[9] ops_permission/ops_role/ops_role_permission 表不存在——连错库或库未初始化，中止预检';
    END IF;
    SELECT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_schema = current_schema()
                      AND table_name = 'repair_ticket' AND column_name = 'source')
      INTO v665_applied;
    SELECT count(*) FILTER (WHERE perm_code = 'merchant:repair:view'),
           count(*) FILTER (WHERE perm_code = 'merchant:repair:request')
      INTO view_count, request_count FROM ops_permission
     WHERE perm_code IN ('merchant:repair:view', 'merchant:repair:request');
    SELECT count(*) INTO target_role_count FROM ops_role
     WHERE role_key IN ('merchant_store_manager', 'merchant_replenisher',
                        'merchant', 'merchant_admin');
    SELECT count(*), string_agg(role_key || ':' || perm_code, ', ' ORDER BY role_key, perm_code)
      INTO revoke_count, revoke_sample FROM (
        SELECT r.role_key, p.perm_code FROM ops_role_permission rp
          JOIN ops_role r ON r.role_id = rp.role_id
          JOIN ops_permission p ON p.permission_id = rp.permission_id
         WHERE p.perm_code IN ('merchant:repair:view', 'merchant:repair:request')
           AND r.role_key NOT IN ('merchant_store_manager', 'merchant_replenisher',
                                  'merchant', 'merchant_admin')
         ORDER BY r.role_key, p.perm_code LIMIT 50
    ) s;
    IF NOT v665_applied THEN
        RAISE NOTICE '[9] SKIP: repair_ticket.source 列不存在（水位低于 V665），两权限行将由本次 V665 先建再由 V673 收窄；当前 view=% request=%（不阻断），目标角色行=%',
            view_count, request_count, target_role_count;
    ELSE
        RAISE NOTICE '[9] merchant:repair:view 行=%，merchant:repair:request 行=%，目标角色行=%',
            view_count, request_count, target_role_count;
        RAISE NOTICE '[9] V673 将撤销两码的现有授权行=%（样本最多 50）: %',
            revoke_count, COALESCE(revoke_sample, '(无)');
        IF view_count = 0 OR request_count = 0 THEN
            PERFORM set_config('precheck.blockers',
                (current_setting('precheck.blockers')::int + 1)::text, false);
            RAISE NOTICE '[9] BLOCKER: 维修权限行缺失，V673 收窄后维修入口整体失效。处置：先补 V665 权限种子再部署';
        END IF;
    END IF;
    IF target_role_count = 0 THEN
        PERFORM set_config('precheck.blockers',
            (current_setting('precheck.blockers')::int + 1)::text, false);
        RAISE NOTICE '[9] BLOCKER: 目标角色（店长/补货员/商户管理员）一个都不存在，V673 会把两码从所有角色撤销。处置：先核对角色种子/role_key 异名再部署';
    END IF;
END $$;

\echo == [10] V669 CHECK 的 NULL 面 ==
DO $$
DECLARE
    null_count BIGINT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'repair_ticket' AND column_name = 'source') THEN
        RAISE NOTICE '[10] SKIP: repair_ticket.source 列不存在（水位低于 V665）';
    ELSE
        EXECUTE $q$ SELECT count(*) FROM repair_ticket WHERE source IS NULL $q$
            INTO null_count;
        RAISE NOTICE '[10] repair_ticket.source NULL 行=%', null_count;
        IF null_count > 0 THEN
            PERFORM set_config('precheck.warnings',
                (current_setting('precheck.warnings')::int + 1)::text, false);
            RAISE NOTICE '[10] WARN: repair_ticket.source 有 NULL 行（CHECK 语义通过，但来源不明，后续 VALIDATE/业务口径需处置）';
        END IF;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'device_fault_report' AND column_name = 'status') THEN
        RAISE NOTICE '[10] SKIP: device_fault_report.status 列不存在（水位低于 V666）';
    ELSE
        EXECUTE $q$ SELECT count(*) FROM device_fault_report WHERE status IS NULL $q$
            INTO null_count;
        RAISE NOTICE '[10] device_fault_report.status NULL 行=%', null_count;
        IF null_count > 0 THEN
            PERFORM set_config('precheck.warnings',
                (current_setting('precheck.warnings')::int + 1)::text, false);
            RAISE NOTICE '[10] WARN: device_fault_report.status 有 NULL 行（CHECK 语义通过，但状态不明，后续 VALIDATE/业务口径需处置）';
        END IF;
    END IF;
END $$;

\echo == 汇总 ==
DO $$
DECLARE
    blockers INT := current_setting('precheck.blockers')::int;
    warnings INT := current_setting('precheck.warnings')::int;
BEGIN
    IF blockers > 0 THEN
        RAISE EXCEPTION 'PRECHECK BLOCKED: % 项阻断（WARN % 项），禁止部署。按上方各 BLOCKER 样本人工处置后重跑本脚本至 PASS；脚本只读、未改任何数据',
            blockers, warnings;
    END IF;
    RAISE NOTICE 'PRECHECK PASS: 阻断 0 项，WARN % 项，可以部署（WARN 须在部署记录留痕）', warnings;
END $$;

COMMIT;
