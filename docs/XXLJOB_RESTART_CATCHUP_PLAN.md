# XXL-JOB 重启窗口丢任务：补跑方案

> 状态：**A/B/C 三层均已实施或实测（2026-12-17）**：A1（compose 就绪探测 + trade depends_on healthy + deploy 逐副本滚动替换）、
> A2（启动自检改「正向注册受理探测」并修 token 错假绿）、B（告警通路本地端到端 + 服务器真实飞书渠道实测）。
> A3（提高 executor_fail_retry_count）经字节码核实**不采用**（重试无间隔，救不了 40s+ 窗口；且 F6/BR7 明确要求部分任务 retry=0）。
> 已落地：`RestartCatchupJob`（启动延迟 + 每天 12:00）、registry/看护/阈值/迁移种子登记（`restart-catchup`）、
> 4 个幂等单测（含已跑跳过/漏跑补跑/重复跳过/未注册报错）。**未部署、未提交**（本地工作树）。
> 首版只补 finance-margin（判据最清晰），reconciliation 因 ALIPAY 环境特例、machine-payee-bill 因判据较复杂暂未纳入。
> 关联：`SCHEDULED_TASK_MANAGEMENT.md` §四/§五、`ScheduledTaskStaleMonitor`、`ScheduledTaskService`、`merchant-daily-report-retry`（补跑先例）。

## 一、问题界定（先取证，不臆断）

### 1. 现象

服务器 `xxl_job_log` 24h 内 1242 条 `trigger_code=500 / handle_code=0`，触发失败原因：

```
任务触发类型：Cron触发
执行器-地址列表：null
路由策略：故障转移
执行器地址：address route fail, 调度失败：执行器地址为空
```

时间集中在 **15:10** 与 **15:25–15:26**，与 trade 容器重启窗口重合。最后一次失败 15:26:00，最后一次成功 15:31:30 —— **重启完成后已自愈**，不是当前故障。

### 2. 根因（链路级）

```
trade 容器启动
  → Spring @Scheduled 经 tryBegin 无条件让位（只判「开关开 + key 在 KEYS」）
  → XXL 执行器注册线程（ExecutorRegistryThread，异步）尚未完成注册
  → 窗口内调度中心触发：执行器地址列表为空 → Address Router Fail（trigger_code=500）
  → 这些触发永久丢失，等下一个 cron 周期
```

`XxlJobWiringSelfCheck` 只探测「调度中心地址可达」，探测时**执行器注册尚未完成**属正常，它无法感知「我注册上没注册上」（XXL 注册线程吞失败、无状态查询接口）。所以会出现「自检 PASS 但注册未就绪」的窗口。

### 3. 影响分级（决定哪些任务真正需要补跑）

| 类别 | 例子（阈值见 `ScheduleZones.MAX_SILENCE_BY_TASK`） | 重启窗口漏一次的影响 |
|---|---|---|
| **高频幂等扫描**（秒~分钟级） | session-opening-expire(5min)、ops-exception-scanner(5min)、compensation-process(5min)、device-presence(10min) | 下个周期马上补上，**基本无损**；不需要专门补跑 |
| **日级一次性**（26h 阈值） | finance-margin、reconciliation、line-commission、platform-fund-daily、merchant-daily-report、kpi-snapshot、sla-snapshot、warehouse-monthly-close | **错过当天时点要等 24h**，是真损失；需要补跑 |
| **月级一次性** | machine-payee-bill、deposit-monthly-refund、ops-fee-bill-monthly | 错过要等一个月，**损失最大**；必须补跑 |

结论：**补跑只针对「日级/月级一次性任务」。** 高频任务交给下个自然周期，补跑它们纯属过度工程。

## 二、方案总览（三层，治因 + 兜底 + 补跑）

| 层 | 目标 | 改动面 | 优先级 |
|---|---|---|---|
| **A. 治因**：注册就绪后再放行调度 | 缩小/消除触发窗口 | 运维启动顺序 + 应用启动自检增强 | P0（最省事） |
| **B. 兜底**：现有超期看护 | 检测「漏跑」并告警 | 无代码改动，确认告警通路 | P0 |
| **C. 补跑**：重启后补一次性任务 | 自动恢复错过的日/月任务 | 新增一个幂等补跑任务 + 白名单 | P1 |

三层互不替代：A 减少发生，B 保证「漏了能看见」，C 保证「漏了能自愈」。

---

## 三、层 A：治因（推荐先做，改动最小）

### A1. 启动顺序：先让执行器注册，再让调度中心派发

- 现状：compose 里 trade 对 `xxl-job-admin` 只声明 `condition: service_started`（容器起来 ≠ 就绪），且 admin 无 healthcheck；trade 自身注册线程也是异步的。
- 改法（运维侧，零代码）：
  - 给 `xxl-job-admin` 加 healthcheck（探测 `/actuator/health` 或 admin 首页），trade 依赖改为 `service_healthy`；
  - 关键：**给 trade 的 `xxl_job_registry` 就绪留一个显式等待窗口**——在 admin 侧启用 XXL 的「执行器注册发现」延迟，或部署脚本在 trade 起来后 `sleep` 一个注册周期（默认 30s）再认为服务可用。
- 局限：只能缩小窗口，无法归零（网络抖动、注册线程偶发失败仍在）。

### A2. 应用侧：自检从「地址可达」升级为「注册确认」

- 现状：`XxlJobWiringSelfCheck.selfCheck()` 在 `ApplicationReadyEvent` 只探测 admin 地址；不确认本执行器是否已出现在 `xxl_job_registry`。
- 改法：自检增加一步——探测 admin 的执行器列表接口（`GET /api/executorOnline` 或读 `xxl_job_registry`），确认 `appname` 对应的 `address_list` 非空；未就绪则按退避重试（当前已有 3 次重试）。
  - 这一步只能「延迟报告就绪」，不能真正阻止 admin 派发（派发在 admin 侧），所以它是 A1 的补强，不是替代。
- ⚠️ 注意：admin 3.x 的执行器列表接口路径/鉴权需实测确认；不要凭文档猜。

### A3. XXL 任务侧：给一次性任务配「失败重试 + 合适超时」

- 现状：`executor_fail_retry_count` 只读类 0、写型/资金/通知 1~2；重试是秒级，救不了分钟级注册窗口。
- 改法：对日/月级任务把 `executor_fail_retry_count` 提到 2~3，并把首次触发时间错开部署窗口（见 A1）。
- 局限：重试间隔短，仍无法覆盖长窗口；仅作为辅助。

---

## 四、层 B：兜底告警（确认现役有效，无需改动）

`ScheduledTaskStaleMonitor` 已覆盖：判据 `scheduled_task.last_run_at`、每 5 分钟、三路告警（运营异常列表 + webhook + Prometheus），且**停机期豁免**（判据起点取 `max(last_run_at, 进程启动)`）。

需要确认的只有一点：**超期告警是否真的发得出去**。本次巡检里 alertmanager 正常、SMTP 配了阿里云企业邮箱；但 `SCHEDULED_TASK_STALE` 走的是 `OpsAlertDispatcher`（钉钉/企微/通用 Webhook），不是 SMTP。落地前实测一次告警通路（发一条测试 `SCHEDULED_TASK_STALE`），确认不是"告警发了但没人收到"。

---

## 五、层 C：补跑（核心方案）

### C0. 设计原则（来自项目既有先例，不可违背）

1. **补跑判据 = 业务状态，不是失败痕迹。** 先例 `merchant-daily-report-retry` 明确：按「谁还没收到（无 SENT 行）」判定，不按「谁留了 FAILED 痕迹」——后者在主跑根本没跑时会报「无事可补」假装成功。
2. **幂等。** 主跑已完成的任务，补跑必须返回空/跳过，绝不重复产生副作用（尤其资金、通知）。
3. **独立执行记录。** 补跑是独立任务，走自己的 `tryBegin`/`finish`，不覆盖主跑的 `last_run_at`（否则主任务看护被欺骗）。
4. **不进托管清单的例外要登记。** 若补跑任务设计成 Spring 常驻，需按 `check-xxl-job-wiring.mjs` 规则登记（或明确豁免理由）。

### C1. 方案选择：集中式「启动补跑器」 vs 分散式「每任务补跑任务」

| 方案 | 做法 | 优点 | 缺点 |
|---|---|---|---|
| **C1-a 集中式（推荐）** | 新增一个 `RestartCatchupJob`（Spring 常驻 + XXL 均可），启动时/每 N 分钟扫一张「日/月任务补跑登记表」，按业务判据决定是否补跑 | 一处管理、白名单清晰、易加任务 | 需为每个任务提供「是否已执行」的业务判据 |
| C1-b 分散式 | 每个日/月任务各配一个 retry 任务（仿 merchant-daily-report-retry） | 复用现有模式 | 任务数翻倍、七处登记 ×N、库存大 |

**推荐 C1-a**：集中式补跑器 + 任务级判据接口。

### C2. 集中式补跑器设计

#### 2.1 数据结构（新增一张补跑登记表 / 复用 `scheduled_task`）

建议复用 `scheduled_task` 表，增加一列 `catchup_check_date DATE`（本次补跑检查到的业务日期）。不新增表、不动 Flyway 既有迁移（新增一个 `V581__scheduled_task_restart_catchup.sql` 加列）。

字段语义：对每个「日级」任务，`catchup_check_date` 记录「最近一次已确认执行完成的业务日」。补跑器启动时对比「期望业务日」与 `catchup_check_date`，若落后则补跑。

> 若嫌加列太重，退化方案：补跑器直接查各任务的**业务表**（如 finance-margin 查昨日保证金固化记录是否存在），完全不动表结构。首版推荐这个退化方案，零迁移。

#### 2.2 任务级判据接口

```java
public interface CatchupTask {
    String taskKey();                       // 对应 XxlJobManagedTasks 的 key
    boolean needsCatchup(LocalDate bizDate);// 业务判据：该业务日是否漏跑
    void runCatchup(LocalDate bizDate);     // 幂等补跑主体
}
```

每个日/月任务（finance-margin、reconciliation、line-commission、platform-fund-daily、merchant-daily-report、kpi-snapshot、sla-snapshot、machine-payee-bill 等）实现一个 `CatchupTask` bean。判据走业务表，不用 `last_result`（先例教训）。

#### 2.3 触发时机（双保险）

- **启动时补跑一次**：`ApplicationReadyEvent` 后延迟 60s（等注册/依赖就绪），执行 `RestartCatchupJob`，带 `runAllowingBuiltin` 绕过让位（因为这是 Spring 侧主动补，不是调度中心派发）。
- **每天固定点补跑一次**：例如 12:00 再扫一遍，覆盖「非重启原因的漏跑」。
- 两处调用同一个 `CatchupTask` 集合，幂等保证重复触发无害。

#### 2.4 执行守卫

- 补跑器自身走 `tryBegin("restart-catchup", lease)` / `finish`，进 `ScheduledTaskRegistry`，纳入 `ScheduledTaskStaleMonitor` 的 `SPRING_RESIDENT_TASK_KEYS`（否则它自己停跑无人知）。
- 每个子任务补跑前调用 `ensureLeaseHeld()`，长补跑中途失锁立即停。
- **资金/通知类补跑必须幂等**：复用主任务的幂等键（如 `debitIfAbsentGuarded`、`SENT` 行判重），不新造写入路径。

### C3. 白名单（首版范围）

只纳入「日级/月级一次性、且漏跑有真实损失」的任务，逐条评审：

| 任务 key | 业务日判据（示例，需逐条核实） | 漏跑损失 | 首版纳入? |
|---|---|---|---|
| finance-margin | 昨日保证金固化记录是否存在 | 财务日结缺失 | ✅ |
| reconciliation | 昨日对账单是否存在 | 对账延迟 | ✅ |
| line-commission | 昨日佣金入账批次 | 线长佣金延迟 | ✅ |
| platform-fund-daily | 昨日资金日检记录 | 资金缺口无人报 | ✅ |
| kpi-snapshot / sla-snapshot | 昨日快照行 | 趋势缺一天 | ✅ |
| machine-payee-bill / deposit-monthly-refund | 当月账单/退还记录 | 月度出账缺失 | ✅ |
| merchant-daily-report | 昨日 SENT 行（已有 retry 任务） | 已有 09:40 补跑 | ⏸ 已有，不重复 |
| warehouse-monthly-close | 当期草稿是否已生成 | 已有每日幂等 ensure | ⏸ 已有，不重复 |

> ⚠️ 上表「业务日判据（示例）」是设计草案，**实施前必须逐条读各 Scheduler 源码确认真实判据**，不可照抄。

### C4. 明确不做

- 不给高频任务做补跑（下个周期自然覆盖，做了是过度工程）。
- 不在补跑器里"重放 XXL 失败日志"（trigger_code=500 只是触发失败，业务根本没执行，重放日志没有意义；补跑要按业务状态判）。
- 不让补跑器绕过任何业务幂等守卫（宁可跳过，不可重复扣款/重复通知）。

---

## 六、门禁与验证要求（实施时必须配套）

1. **静态门禁**：新增 `restart-catchup` 任务须同步七处登记（`check-xxl-job-wiring.mjs`）、注册表 + 种子（`check-scheduled-task-seed.mjs`）、看护名单（`check-scheduled-task-watched.mjs` 的 R4）。
2. **幂等负向验证**（用户铁律）：构造「已跑过」场景，补跑必须返回 0；构造「漏跑」场景，补跑必须执行 1 次；重复触发第二次必须 0。证明补跑判据不是恒真/恒假。
3. **端到端实证**：在测试服制造一次「执行器未注册时触发」的窗口（或手工删一条业务日记录），观察补跑器在下一轮把数据补齐、`scheduled_task.last_run_at` 由补跑器正确推进。
4. **告警通路实测**：确认 `SCHEDULED_TASK_STALE` 真能发出到值班渠道。

## 七、推荐落地顺序

1. **先做 A1**（运维启动顺序 + admin healthcheck），零代码、当天可做，把窗口压到最小。
2. **确认 B**（告警通路实测），确保漏跑能看见。
3. **再做 C**（集中式补跑器），从 2~3 个最关键的日级任务（finance-margin、reconciliation、machine-payee-bill）试点，验证幂等与负向对照后再扩白名单。
4. 全程按项目铁律：代码修改与部署成对执行、编辑后 grep 复核、CI preflight 通过后再提交。

---

## 附：本次取证的边界

- 方案基于 2026-12-17 15:30 服务器只读快照；xxl_job_log 的 1242 条是历史累积，非当日新增。
- 「业务日判据」列是设计草案，实施前必须逐条读源码确认。
- 未测试 XXL admin 3.4.2 执行器列表接口的实际路径/鉴权（A2 需要），实施前先实测。

---

## 八、实施与实测记录（2026-12-17 下午）

### 8.1 补充取证：窗口的真正成因（滚动替换的由来）

- 服务器 `xxl_job_log` 当日 142 条 `trigger_code=500` 分布在 **每一次 trade 部署重启窗口**（09:09 / 10:11 / 13:40 / 13:41 / 15:09 / 15:25 / 15:40 / 16:01–16:02）。
- 16:01 窗口实证：`scripts/deploy-prod.sh` 用 `up -d --no-deps --force-recreate --scale trade-service=2 trade-service`
  同时重建两个副本（两容器 `StartedAt` 同在 16:01:17）；旧副本优雅停机时 xxl-job-core 3.4.2
  `ExecutorRegistryThreadHelper.stop()` **立即调 `/api/registryRemove`**（反编译 `xxl-job-core-3.4.2.jar` 确认），
  新副本约 37s 后才启动完成（日志 `Started TradeServiceApplication in 36.794 seconds`，16:01:56），
  期间 `xxl_job_registry` 为空 → 16:01:30/40、16:02:00 共 12 条触发失败；16:02:00 两条成功 + 八条失败交错。
  管理端日志同时出现 `ExecutorRouteFailover.route` → `beat http://172.19.0.6:9999` Connection refused。
- 结论：**全栈冷启动顺序不是本次主要成因，主因是「两副本同时重建」**。只加 healthcheck / depends_on 治不了它，
  必须让部署逐副本替换（任一时刻至少 1 个执行器在线）。A1 两项都做。

### 8.2 层 A 落地

- **A1-滚动（`scripts/deploy-prod.sh`）**：新增 `roll_update_trade()` —— 逐个挑「镜像 ID ≠ 本次 SHA」的旧副本：
  `docker stop -t 30`（优雅停，触发 registryRemove，不留死地址）→ `docker rm -f` →
  `compose up -d --no-deps --no-recreate --scale trade-service=N trade-service` 补一个新副本 →
  等新副本 healthy（镜像 ID + health 同 `wait_healthy` 口径，最多 400s）→ 再换下一个；
  `TRADE_REPLICAS<=1` 退化为原 `--force-recreate`（无滚动余量，靠 C 层补跑）。
  管理端 3.4.2 `JobRegistryHelper` 在 registry/remove 时调用 `freshGroupRegistryInfo` 即时刷新内存地址表（字节码核实），
  所以存活副本在窗口内仍可被 FAILOVER 路由到。门禁 `check-deploy-compose-chain` / `check-operational-p0-p1-contracts` 全绿。
- **A1-compose**：`docker-compose.xxljob.yml` / `docker-compose.full.yml` / `docker-compose.production.yml` 给
  `xxl-job-admin` 加 healthcheck（实测 `curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/` → 302，
  用 2xx/3xx 判据；3.4.2 的 `/toLogin` 404、登录页实际是 `/auth/login`）；`xxl-job-admin` 依赖改为
  `condition: service_healthy`（full 栈），并在 `xxljob.yml` overlay 里给 `trade-service` 加
  `depends_on: xxl-job-admin: condition: service_healthy`（映射合并，不覆盖 base 依赖）。
  `docker compose config`（生产五文件链 + `--profile apps`）实测 trade 依赖含 xxl-job-admin healthy、admin 有 healthcheck。
- **A2（`XxlJobWiringSelfCheck`）**：实测 admin 3.4.2 开放接口只有 callback / registry / registryRemove
  （`OpenApiController` 字节码 + curl 确认），**没有执行器列表查询接口**（`/jobgroup/*` 需登录会话，HTTP 200 返回
  `XxlJobSsoException: not login`）⇒ 原「读回执行器列表」方案不可行。改为**正向注册探测**：
  取 `XxlJobExecutor.getInstance().getAddress()`（启动后为 `http://<ip>:<port>/`），带真实
  `RegistryRequest` POST `/api/registry`，要求 `code=200/success=true`。
  实测响应形态：正确 token + 实 body → `{"code":200,...,"success":true}`；错误 token（仍 HTTP 200！）→
  `{"code":500,...,"msg":"The access token is wrong."}`；正确 token + 空 body → `"Illegal Argument."`。
  🔴 顺带修掉旧判据的**假绿**：旧逻辑只看「HTTP 200 且 body 含 `code`」，错误 token 也会 PASS；
  现在按 `code/success/msg` 判定（access token 错 → `TOKEN_REJECTED`；带真实 body 却被拒 → 新增 `REGISTRATION_REJECTED`）。
  单测 19/19 绿（新增 3 例：真实注册请求体与通过判据 / token 错但 HTTP 200 判红 / 注册被拒判红）。
- **A3（不采用）**：反编译管理端 `JobTriggerPoolHelper$5` / `JobTrigger.trigger` 确认 `executor_fail_retry_count`
  的重试循环**无 sleep/间隔**（立即重试），对 40s+ 注册窗口无效；且 seed 注释 F6/BR7 明确要求分账重试与日结通知
  retry=0（防重复外部动作）。故不动 retry 配置。
- **门禁**：`check-xxl-job-wiring.mjs` 增 4.1 判据（xxljob overlay 与 full 栈的 admin 必须有 healthcheck、
  trade 必须 `depends_on xxl-job-admin: condition: service_healthy`）；`check-xxl-job-wiring.test.mjs` 增 2 条负向注入
  （去 healthcheck / 退回 service_started 均判红），5/5 绿。

### 8.3 层 B 告警通路实测

- **本地端到端（真实 monitor 巡检 → dispatcher → 真实 HTTP 接收器）**：
  - 起本机接收器 `127.0.0.1:18888`（容器经 `host.docker.internal` 可达，已实测）；
  - dev 库 `ops.alert.webhook = http://host.docker.internal:18888/alert`；本地 XXL job 122（ops-exception-scanner）
    临时 `trigger_status=0`，`scheduled_task.last_run_at = now()-20min` 制造超期（阈值 5min）；
  - 16:20:11 看护巡检命中 `scheduled task stale detected count=1 tasks=ops-exception-scanner`，
    捕获到 `POST /alert` body：
    `{"type":"SCHEDULED_TASK_STALE","title":"定时任务未按时执行","message":"超期 1 个任务：\n1. 异常卡点扫描（ops-exception-scanner）\n   原因：超过最大静默时长 · 上次执行 12-17 15:58 · 已静默 21 分钟\n判据：scheduled_task.last_run_at（不看调度台状态）","count":1}`；
    trade 日志 `ops alert sent channel=WEBHOOK type=SCHEDULED_TASK_STALE attempts=1`；
    同时 `OpsExceptionMapper.insert` 写入站内异常（`SCHEDULED_TASK_STALE` CRITICAL）→ 站内 + 外发两路都通。
  - 测完已还原：xxl `trigger_status=1`、`last_run_at=now()`、`ops.alert.webhook=''`；假注册行 `127.0.0.1:19999` 已删。
- **服务器真实渠道（飞书）**：服务器仅配置了 `ops.alert.feishu_webhook`（`feishu_sign_secret` 空、email 未启用）。
  用 `OpsAlertDispatcher.feishuPayload` 同形报文（title=真实告警标题「定时任务未按时执行」+ 实测说明）从服务器
  POST 到该 webhook，飞书返回 `{"StatusCode":0,"StatusMessage":"success","code":0,"data":{},"msg":"success"}`
  → `deliveryError` 判 `code=0` 即送达，真实渠道可收。
- **监控栈链路**：服务器 Prometheus 已加载 `ScheduledTaskExecutionFailed` / `ScheduledTaskRecordedFailure` /
  `ScheduledTaskStale` / `XxlJobWiringBroken` 四条规则；alertmanager `/-/ready` 200。
- 备注：服务器 16:01 重启后 `XxlJobWiringSelfCheck` 日志 PASSED（旧版自检）；A2 新自检尚未部署。
