-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-25 后台导航对齐：前端 menu.ts/sidebar.ts 已落 8 组
--   交易与客服/柜机与商品/补货与仓储/商户与场地/财务结算/营销与用户/数据报表/系统管理，
--   本迁移把 RBAC 目录树（ops_permission M 行）与 C 叶子 parent 改到同一口径；
--   范式沿 V558 锚定改名 / V559 拆组补授。取代同号早期 9 组草稿：不新建 ops:nav:report，
--   概览目录直接改名数据报表，既有目录授权原样保留、恰好 8 个目录）
-- LOCK_RISK: low（ops_permission 小表条件更新 + ops_role_permission 条件补授）
-- ROLLING_COMPAT: compatible（不动任何 perm_code 与叶子授权行；目录 code 仍是原 8 个，
--   仅改名/排序/叶子 parent 并补授 M 目录，/rbac/me/nav 的 C 码集不变、零访问变化；
--   旧副本侧栏按前端 menu.ts 分组渲染、不读目录 parent_id，可滚动先行）
-- ROLLBACK: 可逆（须以新迁移执行，勿改本文件）——① 目录名锚定新名还原
--   概览/交易履约/设备商品/仓储履约/商户管理/财务结算/增长风控/系统，sort 还原
--   overview1/biz2/device3/fulfill4/ops5/merchant6/growth7/sys8；
--   ② 叶子 parent 按旧分组还原（dashboard/stock-health 回 overview，feedback/
--   marketing-roi 回 growth，ota/sla 回 fulfill，org:list 回 sys，
--   merchant-withdraw:list/user:list/invoice:list 回 merchant，其余本就同组）；
--   ③ 补授的 M 目录行无法与既有授权区分，保留无访问影响（只决定授权树可见）。
-- TABLES: ops_permission（目录改名/排序/叶子 parent）, ops_role_permission（目录补授）
-- COMPETITOR_REF: CB-085（后台侧栏分组重组，同 V558/V559）
-- NOTES:
--   · 新分组序与前端 NAV_GROUPS 一致：1交易与客服(biz) 2柜机与商品(device)
--     3补货与仓储(fulfill) 4商户与场地(merchant) 5财务结算(ops) 6营销与用户(growth)
--     7数据报表(overview 改名) 8系统管理(sys)。
--   · 叶子 parent 以 menu.ts 归组为权威全表校准（不仅迁已知漂移项）：运营工作台
--     概览→交易与客服、用户反馈 增长风控→交易与客服、固件/SLA 仓储履约→柜机与商品、
--     柜机库存预警 概览→柜机与商品、组织与点位 系统→商户与场地、商户提现/开票
--     商户管理→财务结算、用户余额 商户管理→营销与用户、活动效果分析 增长风控→数据报表；
--     消息记录前端在营销与用户，留在 growth 不迁。
--   · 🔴 只动 perm_type='C' 的叶子行，F 按钮行（如 ops:feedback:reply、
--     ops:dispute:resolve）parent 不动；映射里若某码实际为 F 型则自动跳过。
--   · 共用码例外（一个 perm_code 只能有一个 parent，取主归属，页面分组仍由前端决定）：
--     ops:dashboard:view 归交易与客服（运营工作台；运营大屏页在数据报表组）、
--     ops:fund:list 归财务结算（设备租赁页在商户与场地组）、
--     ops:device:list 归柜机与商品（机器账单页在商户与场地组）。
--   · 改名锚定旧名（V558 范式）：管理员已手工改过的目录名不被覆盖；重放幂等。
--   · 补授沿 V559 并推广到全表：持有某 C 叶子（或其 F 按钮）的角色补授其所属目录，
--     否则角色授权树缺这一支无法继续勾选；admin 兜底持有全部 8 目录。
--     目录授权只决定树可见，不放行叶子。

-- 1) 目录改名（锚定旧名，幂等；财务结算已是现名，仅兜历史名）
UPDATE ops_permission SET perm_name = '交易与客服'
WHERE perm_code = 'ops:nav:biz' AND perm_name = '交易履约';
UPDATE ops_permission SET perm_name = '柜机与商品'
WHERE perm_code = 'ops:nav:device' AND perm_name = '设备商品';
UPDATE ops_permission SET perm_name = '补货与仓储'
WHERE perm_code = 'ops:nav:fulfill' AND perm_name = '仓储履约';
UPDATE ops_permission SET perm_name = '商户与场地'
WHERE perm_code = 'ops:nav:merchant' AND perm_name = '商户管理';
UPDATE ops_permission SET perm_name = '财务结算'
WHERE perm_code = 'ops:nav:ops' AND perm_name IN ('财务与商户', '财务商户');
UPDATE ops_permission SET perm_name = '营销与用户'
WHERE perm_code = 'ops:nav:growth' AND perm_name = '增长风控';
UPDATE ops_permission SET perm_name = '数据报表'
WHERE perm_code = 'ops:nav:overview' AND perm_name = '概览';
UPDATE ops_permission SET perm_name = '系统管理'
WHERE perm_code = 'ops:nav:sys' AND perm_name = '系统';

-- 2) 目录排序固定为前端 8 组序（幂等可重放）
UPDATE ops_permission SET sort_order = 1 WHERE perm_code = 'ops:nav:biz';
UPDATE ops_permission SET sort_order = 2 WHERE perm_code = 'ops:nav:device';
UPDATE ops_permission SET sort_order = 3 WHERE perm_code = 'ops:nav:fulfill';
UPDATE ops_permission SET sort_order = 4 WHERE perm_code = 'ops:nav:merchant';
UPDATE ops_permission SET sort_order = 5 WHERE perm_code = 'ops:nav:ops';
UPDATE ops_permission SET sort_order = 6 WHERE perm_code = 'ops:nav:growth';
UPDATE ops_permission SET sort_order = 7 WHERE perm_code = 'ops:nav:overview';
UPDATE ops_permission SET sort_order = 8 WHERE perm_code = 'ops:nav:sys';

-- 3) C 叶子 parent 全表校准到前端归组（sort 按 menu.ts 组内序；目录缺失时该行不更新）
UPDATE ops_permission c
SET parent_id = d.permission_id,
    sort_order = m.sort_order
FROM (VALUES
    -- 交易与客服
    ('ops:dashboard:view', 'ops:nav:biz', 10),
    ('ops:order:list', 'ops:nav:biz', 20),
    ('ops:session:list', 'ops:nav:biz', 30),
    ('ops:dispute', 'ops:nav:biz', 40),
    ('ops:feedback', 'ops:nav:biz', 50),
    ('ops:exception:list', 'ops:nav:biz', 60),
    -- 柜机与商品
    ('ops:device-ops:list', 'ops:nav:device', 10),
    ('ops:device:list', 'ops:nav:device', 20),
    ('ops:device-map:view', 'ops:nav:device', 30),
    ('ops:device-kpi:view', 'ops:nav:device', 40),
    ('ops:repair:list', 'ops:nav:device', 50),
    ('ops:ota:list', 'ops:nav:device', 60),
    ('ops:sla', 'ops:nav:device', 70),
    ('ops:stock-health:list', 'ops:nav:device', 80),
    ('ops:sku:list', 'ops:nav:device', 90),
    ('ops:sku-review:list', 'ops:nav:device', 100),
    -- 补货与仓储
    ('ops:replenishment:list', 'ops:nav:fulfill', 10),
    ('ops:warehouse:list', 'ops:nav:fulfill', 20),
    -- 商户与场地（fund:list / device:list 共用码见 NOTES 例外）
    ('ops:merchant:list', 'ops:nav:merchant', 10),
    ('ops:merchant:onboard:list', 'ops:nav:merchant', 20),
    ('ops:org:list', 'ops:nav:merchant', 30),
    ('ops:line-manager:list', 'ops:nav:merchant', 40),
    -- 财务结算
    ('ops:fund:list', 'ops:nav:ops', 10),
    ('ops:merchant-withdraw:list', 'ops:nav:ops', 20),
    ('ops:settlement:view', 'ops:nav:ops', 30),
    ('ops:reconciliation:list', 'ops:nav:ops', 40),
    ('ops:consistency:list', 'ops:nav:ops', 50),
    ('ops:recharge:list', 'ops:nav:ops', 60),
    ('ops:balance-refund:list', 'ops:nav:ops', 70),
    ('ops:invoice:list', 'ops:nav:ops', 80),
    -- 营销与用户
    ('ops:user:list', 'ops:nav:growth', 10),
    ('ops:phone-verify:list', 'ops:nav:growth', 20),
    ('ops:risk:list', 'ops:nav:growth', 30),
    ('ops:promotion:list', 'ops:nav:growth', 40),
    ('ops:coupon:list', 'ops:nav:growth', 50),
    ('ops:points:list', 'ops:nav:growth', 60),
    ('ops:member-level:list', 'ops:nav:growth', 70),
    ('ops:ad:list', 'ops:nav:growth', 80),
    ('ops:notify:list', 'ops:nav:growth', 90),
    -- 数据报表（dashboard:view 共用码见 NOTES 例外）
    ('ops:analytics:view', 'ops:nav:overview', 10),
    ('ops:analytics:footfall:view', 'ops:nav:overview', 20),
    ('ops:report:device', 'ops:nav:overview', 30),
    ('ops:sales-report:list', 'ops:nav:overview', 40),
    ('ops:finance:view', 'ops:nav:overview', 50),
    ('ops:user-analysis:view', 'ops:nav:overview', 60),
    ('ops:marketing-roi:view', 'ops:nav:overview', 70),
    -- 系统管理
    ('ops:rbac:assign', 'ops:nav:sys', 10),
    ('ops:rbac:role', 'ops:nav:sys', 20),
    ('ops:dept:list', 'ops:nav:sys', 30),
    ('ops:rbac:menu', 'ops:nav:sys', 40),
    ('ops:approval:list', 'ops:nav:sys', 50),
    ('ops:approval:config', 'ops:nav:sys', 60),
    ('ops:dict:list', 'ops:nav:sys', 70),
    ('ops:config:list', 'ops:nav:sys', 80),
    ('ops:task:list', 'ops:nav:sys', 90),
    ('ops:announcement:list', 'ops:nav:sys', 100),
    ('ops:audit:list', 'ops:nav:sys', 110),
    ('ops:devops:view', 'ops:nav:sys', 120)
) AS m(perm_code, nav_code, sort_order)
JOIN ops_permission d ON d.perm_code = m.nav_code AND d.perm_type = 'M'
WHERE c.perm_code = m.perm_code AND c.perm_type = 'C';

-- 4) 早期 9 组草稿若已在某库手工跑过：残留 ops:nav:report 目录下未被上表覆盖的
--    C 叶子并入数据报表，再停用该目录，避免菜单管理出现两个「数据报表」。
--    正常环境无此行，两条均为 no-op。
UPDATE ops_permission c
SET parent_id = (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:nav:overview')
WHERE c.perm_type = 'C'
  AND c.parent_id = (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:nav:report')
  AND EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:nav:overview');
UPDATE ops_permission SET status = 'INACTIVE'
WHERE perm_code = 'ops:nav:report' AND perm_type = 'M' AND status = 'ACTIVE'
  AND EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:nav:overview');

-- 5) 补授目录：持有 C 叶子或其 F 按钮的角色补授所属目录（V559 范式，授权树不断裂）
INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, d.permission_id
FROM ops_role_permission rp
JOIN ops_permission leaf ON leaf.permission_id = rp.permission_id
JOIN ops_permission mid ON mid.permission_id = leaf.parent_id
JOIN ops_permission d ON d.perm_type = 'M'
  AND d.perm_code IN ('ops:nav:biz', 'ops:nav:device', 'ops:nav:fulfill', 'ops:nav:merchant',
                      'ops:nav:ops', 'ops:nav:growth', 'ops:nav:overview', 'ops:nav:sys')
  AND (d.permission_id = mid.permission_id OR d.permission_id = mid.parent_id)
WHERE NOT EXISTS (
    SELECT 1 FROM ops_role_permission x WHERE x.role_id = rp.role_id AND x.permission_id = d.permission_id
);

-- 6) admin 兜底持有全部 8 目录（同 V126/V624）
INSERT INTO ops_role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
FROM ops_role r
CROSS JOIN ops_permission p
WHERE r.role_key = 'admin'
  AND p.perm_type = 'M'
  AND p.perm_code IN ('ops:nav:biz', 'ops:nav:device', 'ops:nav:fulfill', 'ops:nav:merchant',
                      'ops:nav:ops', 'ops:nav:growth', 'ops:nav:overview', 'ops:nav:sys')
  AND NOT EXISTS (
    SELECT 1 FROM ops_role_permission x WHERE x.role_id = r.role_id AND x.permission_id = p.permission_id
  );
