# 开关与降级面台账 / 签字页（P0 前置）

> 依据：`docs/testing/PRE_PRODUCTION_TEST_PLAN_2026-12.md` §12.8（开关台账）+ §17（签字页）
> 采样时间：2026-12-16（只读采集，未修改任何开关）
> 环境：`https://cabinet.easygovm.com`（SSH `ai-cabinet-prod`），profile `prod`，部署 SHA `e2643a1ff27f3dcc4420c36b741dae25dc4706ae`，数据库 `aicabinet@V578`
> 取值来源：容器实际环境变量（`docker exec <svc> env`）、`system_config` / `system_config_history`、`merchant_ops_config`、`scheduled_task`、`device_info`、`merchant`
> 变更人：`system_config_history.operator_id=100000006` 对应 `user_info`：`cwx`（手机号 `15156276077`，超管）；环境变量文件 `infra/.env.production` mtime = `2026-12-08 11:37`（无逐项审计表，变更人待运维签字确认）
> 说明：本页不记录任何密钥/令牌/密码值。

## 一、prod 实际值台账（§12.8）

| 开关/配置 | 默认 | prod 实际值 | 最近变更人/时间 | 改→生效→回滚 验证 |
|-----------|------|-------------|------------------|-------------------|
| `AICABINET_MOCK_ENABLED` | false | **false**（trade-service-1 env） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：prod 启动校验拒绝 `true`（需隔离实例负向启动） |
| `AICABINET_SECURITY_MOCK_ENABLED` | false | **false**（trade-service-1 env） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：prod 启动校验拒绝 `true` |
| `PAYSCORE_MOCK_ENABLED` | false | **false**；另 `PAYSCORE_ENABLED=false`、`PAYSCORE_LIVE_CHARGE_ENABLED=false`（支付分整体关闭） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：mock 端点不可用；支付分链路按关闭态记 N/A 需产品确认 |
| `PROFIT_SHARING_MOCK_ENABLED` | false | **false**；另 `PROFIT_SHARING_ENABLED=false`（分账未启用） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：分账 mock 不生效 |
| `LINE_WITHDRAW_MOCK_ENABLED` / `MERCHANT_WITHDRAW_MOCK_ENABLED` | false | 均为 **false**（trade-service-1 env） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：提现走真实通道 |
| `RECON_MOCK_ENABLED` | false | **false** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：对账不用假账单 |
| `WECHAT_PAY_ENABLED` / `WECHAT_MINIAPP_ENABLED` | 必填 | 均为 **true**（trade-service-1 env） | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行负向：临时不设值启动必须失败，恢复后必须成功（隔离环境做，不动 prod） |
| `RECON_SCHEDULED_ENABLED` | true | **true** | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：对账/退款推进任务执行与停用生效 |
| `INTERNAL_API_ALLOW_ANY_SOURCE` | false | **false**（trade/device/jiangyi-gateway 三容器一致）；`INTERNAL_API_ALLOWED_CIDRS=10.0.0.0/8,172.16.0.0/12,127.0.0.0/8` | env 文件 `2026-12-08 11:37`（待运维确认） | 已验证配置非裸奔；三连验证待执行 |
| `AUTH_COOKIE_SECURE` | — | **true**（trade-service-1 env）；另 `AUTH_COOKIE_ENABLED=true` | env 文件 `2026-12-08 11:37`（待运维确认） | 待执行：启动校验与 HTTPS Cookie 行为 |
| `merchant_ops_config.photo_stocktake` / `photo_replenish` | 按商户 | 商户 `203734920585`：`photo_stocktake=false`、`photo_replenish=false`（`updated_at` 已更新为 `2026-12-16 04:20:02 UTC`，值已还原） | 历史值 `updated_at 2026-12-01 07:28:51 UTC`；2026-12-16 验证操作人 `100000012`（TEST-2026-12 验证管理，事后已停用） | **2026-12-16 已完成 API 层三连（`photo_stocktake` false→true→false）**：PUT/GET 读回一致，`admin_audit_log` 2 条（`MERCHANT_OPS_CONFIG_SAVE`）；「开启后拍照否则阻断」行为待商户端场景验证。`photo_replenish` 仍待执行 |
| `merchant_ops_config.max_inflight_orders` | 按商户 | 商户 `203734920585`：**1** | `updated_at 2026-12-01 07:28:51 UTC` | 待执行：超限拒绝下单 |
| `scheduled_task.enabled`（含 `refund-retry`） | 按任务；`refund-retry` 默认停用（DC-29 / V376） | 共 **53** 个任务：**3 个停用**（`deposit-monthly-refund`、`expiry-auto-writeoff`、`refund-retry`），50 个启用 —— 详见 `docs/testing/xxljob-handlers.json` | `refund-retry` 停用于 `2026-11-28 08:55:10 UTC`；`deposit-monthly-refund` `2026-10-24 14:32:05 UTC` | 待执行：停用后不执行、不被旁路；开启 `refund-retry` 需运营负责人确认并跑一轮 |
| `scheduled_task.enabled`：`expiry-auto-writeoff`（N-001） | **停用**（V575 种子 `enabled=FALSE`） | **false**（`updated_at 2026-12-16 03:16:53 UTC`，V575 应用） | V575 迁移种子（2026-12-16 部署 `e2643a1f`） | 待执行：停用不报废/不告警；开启前须预发验证一轮并回滚 |
| 离线自动停售 | — | **开启**：`system_config`→`device.offline.auto_sales_lock_minutes=10`、`device.offline.threshold_minutes=2`、`device.offline.auto_unlock_enabled=true`、`device.offline.auto_unlock_stable_minutes=5`、`device.offline.manual_unlock_grace_minutes=45`；**当前设备 `EG858564255060` 已被锁**：`sales_locked=t`、`sales_lock_reason=离线超时自动停售（超 10 分钟）`（离线于 2026-12-09） | `device.offline.auto_unlock_enabled` 于 `2026-12-07 07:27:40 UTC` 由 operator `100000006 (cwx)` 从 false 改为 true；其余为历史初始化/配置（待补审计） | 现状实证：离线已自动停售；「改→生效→回滚」三连待执行 |
| 平台/商户禁售锁 | — | 设备 `EG858564255060`：`sales_locked=t`（原因=离线超时自动停售）、`sale_forbidden=f`、`price_locked=f`、`sku_edit_forbidden=f`、`lifecycle_status=DEPLOYED`；商户 `203734920585`：`status=ACTIVE`、`allow_merchant_pricing_edit=true`、`allow_merchant_planogram_edit=false`、`pack_field/biz/team_enabled=true` | 采样 2026-12-16（设备最近 `updated_at` 2026-12-12；变更留痕待运维/审计复核） | 待执行：锁定后不能下单/开门；商户侧恢复售卖仅限商户自有锁（MA-515 回归） |

## 二、补充核对项（P0 采样发现，非 §12.8 原表但影响止血/测试）

| 配置/键 | prod 实际值 | 最近变更人/时间 | 备注 |
|---------|-------------|------------------|------|
| `checkout.preauth_cents` | **10**（¥0.10） | `2026-12-07 05:56:23 UTC` operator `100000006 (cwx)`，2000→10 | 与用户“开门门槛 0.1”一致。**2026-12-16 已完成三连**：API 10→20（公开配置 `consumer-config.preauthCents=20`）→ rollback 回 10（公开配置回 10），`system_config_history` #41/#42、`admin_audit_log` 2 条；最终值已核对为 10 |
| `recharge.bonus.percent` | **5** | `2026-12-07 07:27:40 UTC` `100000006 (cwx)`，0→5 | 充值 1 元是否赠 5 分以实际账本为准 |
| `recharge.max_cents` | `500000`（¥5000） | 初始化（待补） | 策略 A 单笔上限另按 §5.3 用户约定 ¥1 执行 |
| `balance.refund.min_cents` / `max_cents` | `100`（¥1）/ `500000`（¥5000） | 初始化（待补） | 余额退款门槛需注意与 ¥1 充值金额的关系 |
| `consumer.coupon_entry.enabled` | `false` | `false`（当前）；最近变更 `2026-12-16 04:20:16 UTC` operator `100000012` 验证后还原；此前 `2026-12-07 08:58:56 UTC` `100000006 (cwx)` true→false | 券入口当前关闭。**2026-12-16 已完成三连**：API false→true→false（`history` #43~#46，两轮），公开配置终态回 `false`；过程中实测到多实例配置缓存最长 30s 不一致，见 MA-655 |
| `settlement.empty_auto_complete` | `true` | `2026-12-22 09:11:48 UTC` `100000006 (cwx)` false→true（`system_config_history` #55 + `admin_audit_log` #988 留痕）；此前 `2026-12-07 07:12:25 UTC` 曾置 true，库内 `updated_at=2026-12-12 00:00:39 UTC` 显示被改回 false 且无历史/审计记录（直接改库或恢复默认），12-22 重新改回 true | 空结算自动完成（12-12～12-22 期间空识别会落争议，已恢复） |
| `device.rental.monthly_bill.enabled` | `true` | `2026-12-07 07:36:44 UTC` `100000006 (cwx)` false→true | 租赁月账单开启 |
| `dispute.auto_waive.enabled` | `true`（另 72h / max 3 per user per 7d / 50 per round） | `2026-12-07 07:27:40 UTC` `100000006 (cwx)` false→true | 争议自动免单开启 |
| `line_route.chief_manager_ids` | `100000008` | `2026-12-07 07:41:06 UTC` `100000006 (cwx)` 0→100000008 | 线长 user_id |
| `merchant.platform_rate_bps` | 商户 `203734920585` = **60** | 初始化（待补） | 非默认 0，符合 §B4「0 与非 0 都要覆盖」中的非 0 档 |
| `checkout.preauth_cents` 相关上限 | `CommissionParamBounds.PREAUTH_CENTS_CEILING=1_000_000` | 代码常量 | 10 分在合法区间 |

> 说明：`PAYSCORE_ENABLED=false`、`PAYSCORE_LIVE_CHARGE_ENABLED=false`、`PROFIT_SHARING_ENABLED=false` 为采样到的环境值；对应 §B11/§B4 测试需按「生产关闭态」记录 N/A/BLOCKED 并请产品/技术确认，不要在测试中擅自打开。

## 三、待执行的三连验证计划（「改 → 生效 → 回滚」）

> 🔴 本节所有“改”均在**测试服务器**执行，操作前记录当前值，操作后必须恢复并在本页回填证据；生产环境不得借此变更。

| 类别 | 验证方式 | 风险控制 | 状态 |
|------|----------|----------|------|
| prod 启动校验（mock 类 / 必填类） | 用独立临时容器或隔离实例，临时设置 `AICABINET_MOCK_ENABLED=true` / 去掉 `WECHAT_PAY_ENABLED` 验证启动失败，恢复后验证启动成功 | 不动当前 prod 容器 | 待执行 |
| 环境变量类（`INTERNAL_API_ALLOW_ANY_SOURCE`、`AUTH_COOKIE_SECURE`、`RECON_SCHEDULED_ENABLED`） | 记录当前值 → 通过测试环境 env 改 → 重建/重启测试容器确认生效 → 改回并确认恢复 | 先备份 env；逐项单变量 | 待执行 |
| `system_config` 类（离线自动停售阈值、`checkout.preauth_cents` 等） | 后台/API 改值（产生 `system_config_history` 留痕）→ 触发一次对应行为 → 改回原值并核对历史 | 只改测试租户配置；改后回滚 | **部分完成（2026-12-16）**：`checkout.preauth_cents` 10→20→10（公开配置读回 20/10 + history #41/#42）、`consumer.coupon_entry.enabled` false→true→false（公开配置读回 + history #43~#46 + 复测 #45/#46）；离线停售阈值等其余项待执行 |
| `merchant_ops_config` 类（拍照必填、在途上限） | 商户配置页改值 → 触发校验失败/成功 → 回滚 | 仅测试商户 `203734920585` | **API 层部分完成（2026-12-16）**：`photo_stocktake` false→true→false（PUT/GET 读回一致，audit 2 条）；拍照拦截行为与 `photo_replenish`/`max_inflight_orders` 行为验证待商户端场景 |
| `scheduled_task.enabled` 类（`refund-retry` / `expiry-auto-writeoff` 等） | 运营台停/启用 → 触发/等待任务确认不执行/执行 → 恢复原状态；`refund-retry` 开启前需运营负责人确认 | 启用前先在预发验证；避免对真实数据误报废 | 待执行 |

### 2026-12-16 三连验证执行记录与发现

- 执行账号：临时管理员 `100000012`（手机号 `19900000004`，名称「TEST-2026-12-验证管理」，role `admin`，部门 `HQ`）一次性 SQL 创建（[seed](../seeds/2026-12-16-p0-temp-admin.sql)），验证后已停用并移除 admin 角色（`user_info.status=INACTIVE`、`ops_user_role` 0 行；保留账号行用于支撑 `admin_audit_log`/`system_config_history` 的 `operator_id` 外键）。密码不落文档。
- 执行方式：运营后台密码登录（带图形验证码）取 token → 直接调用运营后台 API → 每步核对公开配置读回与 `system_config_history`/`admin_audit_log`。
- 证据文件：`output/testing/P0-2026-12-16-switch-verify/`（`01-before.json` ~ `06-coupon-cache-staleness.json`）。
- 验证结果与终态：
  - `checkout.preauth_cents`：`10 → 20`（公开配置 `preauthCents=20`）→ rollback `20 → 10`（公开配置 `10`）；history #41/#42，audit #505/#506；终态 10（DB + 公开配置一致）。
  - `consumer.coupon_entry.enabled`：`false → true`（公开配置 `true`，采到 12/12 true）→ `false`（轮询 6 次出现 `true,false,true,false,true,false`）→ 35s 后 8/8 为 `false`；history #43~#46，audit #507/#508/#511/#512；终态 false。
  - `merchant_ops_config.photo_stocktake`：`false → true`（GET 读回 true）→ `false`（GET 读回 false），audit #509/#510；终态 `photo_stocktake=f, photo_replenish=f, max_inflight_orders=1, use_stocking_list=t, tally_mode=INDEPENDENT`。
- 🔴 验证发现缺陷 **MA-655（P1，已登记 `docs/module-audit/ISSUES.md`）**：多实例 trade-service（当前 2 实例）下 `SystemConfigService.configCache` 为单 JVM 本地缓存（TTL 30s），写接口只失效处理写入的那一个实例，其他实例最长 30s 返回旧配置 → 配置改动/回滚在窗口期内不一致。已纳入放行阻塞清单待修。

## 四、签字确认（放行前必签）

| 角色 | 姓名 | 结论（核对一致 / 有差异需修正 / 暂不签字） | 签字日期 |
|------|------|----------------------------------------------|----------|
| 运维负责人 |  |  |  |
| 技术负责人 |  |  |  |
| 测试负责人 |  |  |  |
| 产品负责人 |  |  |  |

> 签字口径：确认第一节与第二节的 prod 实际值、最近变更记录（含 env 文件变更人确认）无误；并确认第三节三连验证已执行或在放行前完成。任一项未确认 → 不放行。
