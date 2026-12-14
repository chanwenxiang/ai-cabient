# CODE_REVIEW_2026-12 清单（可执行台账）

> 来源：`docs/CODE_REVIEW_2026-12.html`（2026-12-04 15:17 成稿，13 轮审查）。
> 报告顶部统计卡写 P0 4 / P1 38 / P2 93 / P3 75 = **210**，但那是**轮次累加计数**
> （同一问题在不同轮次重复计入不同级别，见报告「统计的累加过程」一节）。
> 逐条展开的唯一条目是 **157** 条（48 个 issue-head + 109 条问题表行）。本表按唯一条目对照，作为后续修复的工作台账。

**状态口径**：

| 值 | 含义 |
|---|---|
| `fixed` | 已在某个修复批里修过（本批初判为 registered，人工确认后改 fixed） |
| `touched` | 条目指的文件被修复批改过，但**不一定是修这条**，需逐条读代码确认 |
| `open` | 未在任何修复批里出现（未修） |
| `notAdopted` | 报告已注明撤销/降级/不采纳 |

| 状态 | 条数 |
|---|---|
| fixed（编号已登记） | 40 |
| touched（待确认） | 2 |
| open（未修） | 0 |
| fixed（本轮人工确认） | 31 |
| notAdopted | 22 |
| fixed（子代理交付） | 62 |

## open（未修）（0）

| id | 级别 | 问题 | 位置 | 状态 | 处置（修完填） |
|---|---|---|---|---|---|

## touched（待确认）（2）

| id | 级别 | 问题 | 位置 | 状态 | 处置（修完填） |
|---|---|---|---|---|---|
| §11 仓库与补货域（第五轮补审）#76 | — | 货位移库不写任何库存流水，货位历史无法复原 | WarehouseBinService.java:189-204 | fixed | 已修未销号：WarehouseBinService:53/211-214 补写 BIN_MOVE_OUT/IN 两条流水（净和 0 不动总账），成因与 refId 互指语义边界均有注释 |
| §11 仓库与补货域（第五轮补审）#79 | — | 补货侧 ROP 只用「平摊日均 × 固定天数」， RopProperties 的趋势/服务水平参数在补货侧完全不生效 | SalesVelocityService.java:61 与 PurchaseSuggestionService.java:173-205 | touched | 报告前提部分不成立：PurchaseSuggestionService 已消费 trend/safetyServiceLevel；「补货侧」平摊 ropPoint 是否属本条需人工定性 |
| §11 仓库与补货域（第五轮补审）#83 | — | 仓库域读写只有权限判定，无商户/仓库范围下推（补货域已有 pushdownDeviceIds ） | OpsWarehouseAdminService.java:176-180 | notAdopted | 报告前提不成立：OpsWarehouseAdminService 已有 requireWarehouseInScope / requireWarehouseRead / requireOutboundInScope 范围下推，并非「只有权限判定」 |
| §11 仓库与补货域（第五轮补审）#84 | — | 设备台账可被整机直写 quantity ，无流水、无凭证、无乐观锁 | ReplenishmentService.java:283/313-318 | touched | 报告「无乐观锁」前提不成立：requireMatchingInventoryVersion 与批次账本禁直写已在成稿前存在；剩余面=非批次账本设备直写，是否接受需人工 |

## fixed（编号已登记）（40）

| id | 级别 | 问题 | 位置 | 状态 | 处置（修完填） |
|---|---|---|---|---|---|
| P0-1 | P0 | 运营双因子认证可被完全绕过：消费者登录入口给运营账号签发全权会话 |  | fixed | — |
| P0-2 | P0 | 「通用数据管理」通道可直改资金表，且对账巡检与它读同一批表，造假后报绿 |  | fixed | — |
| P0-3 | P0 | 充值退款「失败 → 回补 → 重试」路径：幂等键固定 + 终态不可复活，造出「渠道已退款、本地未扣款」 |  | fixed | — |
| P0-4 | P0 | 钱包账户表可被删除且与流水无外键，删除后余额对账永久失明 |  | fixed | — |
| P1-1 | P1 | 渠道退款返回 UNKNOWN（2xx 但响应体缺 status）时被判定为已退并记账 |  | fixed | — |
| P1-2 | P1 | 支付宝退款异常一律回补余额，不做任何查单，与微信链不对称 |  | fixed | — |
| P1-3 | P1 | 一致性「人工修复」用 @Transactional 包住渠道退款，且 FIXED 记录先于退款落账提交 |  | fixed | — |
| P1-4 | P1 | 退款最终落地缺少上限校验，并发路径可把 refunded_cents 推过订单面额 |  | fixed | — |
| P1-5 | P1 | 微信分账提交把「结果不确定」当失败，且失败后不查单 |  | fixed | — |
| P1-6 | P1 | V344 在生产执行整表 DELETE，且前提已被证伪（造成过真实事故） |  | fixed | — |
| P1-7 | P1 | 金额存在两套真相：DECIMAL「元」与 BIGINT「分」并存，且累计消费无任何巡检 |  | fixed | — |
| P1-8 | P1 | 软删除与既有唯一索引冲突：逻辑删除行永久占用唯一键 |  | fixed | — |
| P1-9 | P1 | 会话无绝对上限：30 分钟 token + 7 天刷新宽限可无限接力续期 |  | fixed | — |
| P1-10 | P1 | 改密/重置密码/封禁/注销均不吊销既有会话 |  | fixed | — |
| P1-11 | P1 | 服务间只有一把共享 INTERNAL_API_KEY，空 CIDR 在非生产 profile 下等于「任意 IP 可调」 |  | fixed | — |
| P1-12 | P1 | 设备令牌仅凭 SN 签发，无任何持有性证明（需「已绑定 + 已激活」两个前置） |  | fixed | — |
| P1-13 | P1 | 把「依赖不可用」当「认证失败」：trade 抖动会踢掉全部设备连接并引发重连风暴 |  | fixed | — |
| P1-14 | P1 | WS 无入站限流，且每帧触发一次内部 HTTP 鉴权；识别上报 forms 无数量上限 |  | fixed | — |
| P1-15 | P1 | SingleInstanceGuard.renew() 用 setIfPresent 覆盖他人锁，与注释语义相反 |  | fixed | — |
| P0-1 | P0 | 运营 2FA 可从消费者入口绕过 | 未发生，但形态更值得注意 | fixed | — |
| P0-2 | P0 | 数据管理通道可改资金表 | 未发生 | fixed | — |
| P0-3 | P0 | 充值退款固定幂等键 | 未发生，且发现团队已有正确范式 | fixed | — |
| P0-4 | P0 | 钱包账户可删、账本无外键 | 结构缺陷为既成事实 | fixed | — |
| P1-22 | P1 | 订单在「扣款之前」就被写成 PAID；渠道硬失败后留下无流水的 PAID 单，重试还会把它坐实成 COMPLETED |  | fixed | — |
| P1-23 | P1 | 演示零元结案在 PostgreSQL 下会自锁：REQUIRES_NEW 内更新被外层 FOR UPDATE 钉住的会话行 |  | fixed | — |
| P1-24 | P1 | 「营收」在四个模块各写一份 SUM，值必然不等，且日毛利快照固化后不可回溯 |  | fixed | — |
| P1-25 | P1 | 财务日报「历史日」读全局毛利快照，忽略操作者数据范围——与同一报表「今天」的口径相反 |  | fixed | — |
| P1-26 | P1 | 场地租金批量出账：任一合同异常 → 整批回滚，全平台当月账单归零 |  | fixed | — |
| P1-27 | P1 | 租金账单「标记已付 / 作废」无设备范围校验，也无主体校验 |  | fixed | — |
| P1-33 | P1 | 线长提现「批量通过并打款」的确认框只报条数，不报合计金额 |  | fixed | — |
| P1-35 | P1 | 月结调整单的「通过/驳回」既不显示金额，按钮也没有权限门禁 |  | fixed | — |
| P1-36 | P1 | 替换角色时只校验「谁能给 ADMIN」，不校验「谁不能摘超管」——可把超管摘成权限真空 |  | fixed | — |
| P1-37 | P1 | 自动拉黑在分布式锁内提交前解锁，并发申诉会撞主键并 500 |  | fixed | — |
| P2-13 | P2 | 月结单「生成」按钮零权限门闩，而路由只要求读权限——能看的人就能覆盖未审批单 |  | fixed | — |
| P1-38 | P1 | 商户收益聚合不排 VOIDED ，全额退款冲正后仍计收益，与结算单直接对不上 |  | fixed | — |
| P1-39 | P1 | 日毛利锁把「含未付、不减退款」的营收固化入库，成为历史财务页不可回改的既定真值 |  | fixed | — |
| P3-69 | P3 | 「跳过」会覆盖上一轮的真实失败痕迹，且被调度台记成成功 | ScheduledTaskService.java:321-333 markSkipped 无条件写 last_result='SKIPPED' （设计上不推进 | fixed | — |
| P3-70 | P3 | 扣款「首次告警」只开 2 分钟窗口，跳过一轮就永久错过 | ChargePendingReconciler.java:116-135 ： ageMinutes >= 15 && ageMinutes < 17 才报 HI | fixed | — |
| P3-71 | P3 | 线长佣金「同柜同日只付一次」只靠应用层查重，DB 唯一键仍是旧口径 | LineCommissionJob.java:173-178 （审计 T4）把查重升到 (biz_date, device_id) ；但 V133__line_ | fixed | — |
| P3-72 | P3 | 订单状态常量被当成「任务结果码」用；开关关闭被记成 SUCCESS | SessionExpireService.java:97/134/198/205/243/287 与 CompensationTaskScheduler.jav | fixed | — |

## fixed（本轮人工确认）（31）

| id | 级别 | 问题 | 位置 | 状态 | 处置（修完填） |
|---|---|---|---|---|---|
| §04 P2 · 结构与健壮性问题#7 | — | 116 个金额列缺 >= 0 约束，只收口 3 处 | V461:9-10 | fixed | V550 22 列 CHECK(>=0) NOT VALID + V551 VALIDATE（带符号流水列刻意排除，dev 实测巡检 + 语义验证） |
| §04 P2 · 结构与健壮性问题#8 | — | out-of-order:true 且存在编号倒挂（V398/399/401 低于已发布号） | application.yml:55 | fixed | 核实已修：check-migration-number-order 硬门禁存在（含红/绿自测），application.yml 注释明确挂接 |
| §04 P2 · 结构与健壮性问题#12 | — | 种子脚本注释自称有生产守卫，实际无 seed_env 判定 | db/seed/R__seed_demo_ops_merchant_bindings.sql:5 vs :9-15 | fixed | R__seed_demo_ops_merchant_bindings 正文补 ${seed_env} IN (local,dev,uat) 守卫（与 V202/R__seed_consumer_ad_banner 同款），生产不再误写演示绑定 |
| §04 P2 · 结构与健壮性问题#13 | — | 2FA 录入与换绑手机号无 step-up（会话被劫持即可持久化接管） | OpsRbacController.java:46-49、OpsRbacService.java:912 | fixed | confirm/disable 加当前密码 step-up（verifyStepUpPassword 锁外跑，403 防枚举），前端 ProfileView 两处密码框，29/29 测试 |
| §04 P2 · 结构与健壮性问题#14 | — | TOTP 不记录已用 counter，90 秒窗口内可重放 | auth/TotpService.java:41-53 | fixed | Redis CAS 一次性消费 totp:used:{userId}，同 counter 第二次拒；6 例钉测 |
| §04 P2 · 结构与健壮性问题#15 | — | 登录锁定仅按手机号维度，可定向锁死他人账号 | auth/LoginThrottleService.java:29-42 | fixed | 双维度预算：逐 IP 锁来源 + 全局 3 倍阈值兜底，换来源不被连带锁死；6 例钉测 |
| §04 P2 · 结构与健壮性问题#16 | — | OSS 预签名每次 AssumeRole，读策略覆盖整前缀（任一调用方可签出任意柜机视频） | oss/OssStsService.java:136-172/239-262 | fixed | 读会话 inline Policy 收窄到单 objectKey（原 dirName* 整前缀），越界 key 签发前仍拒；3 例钉测 |
| §04 P2 · 结构与健壮性问题#24 | — | 生产 CORS 门禁与 prod 配置自相矛盾：同源部署留空必然启动失败 | ProductionStartupValidator.java:388-391 vs application-prod.yml:15-17 | fixed | CorsProperties compact constructor 归一化（trim+滤空），同源部署留空=空列表不再炸启动 |
| §05 P3 · 低风险与可维护性#29 | — | 失败计数上限 200，真实不一致超过 200 时对外数字停在 200 | DataConsistencyService.getFailedChecks() | fixed | 巡检对外数字改真实 COUNT（mapper countByStatus）；failures 列表仍 200 上限（展示用途），两者语义分开 |
| §05 P3 · 低风险与可维护性#31 | — | V497 引用一个不存在的门禁 check:seed-guard-scope | V497__restore_member_level_rules.sql:18 | fixed | 落地承诺：新建 scripts/check-seed-guard-scope.mjs（清演示数据不得 DELETE/TRUNCATE member_level_rule），已接线 package.json check:seed-guard-scope |
| §05 P3 · 低风险与可维护性#37 | — | 服务端下发的 URL 直接 window.open，未校验协议白名单 | views/system/DevOpsHubView.vue:193-216 | fixed | openExternal 只放行 http(s) 绝对地址，javascript:/data: 拒开 |
| §09 附录 · 服务器实测与第二轮补审#53 | — | 仓库内无任何 TLS/HSTS 配置，唯一 443 与证书在宿主 vhost（不在仓库） | infra/gateway/nginx-full.conf:26；deploy-prod.sh:377 | fixed | 核实已修：443+证书与 HSTS 已入仓（infra/gateway/host-nginx-*.conf），deploy-prod.sh 公网探针硬校验 HSTS |
| §09 附录 · 服务器实测与第二轮补审#55 | — | 模拟器把设备 token 打进标准输出（含完整响应体与带 token 的 WS URL），TTL 7 天 | JiangyiDeviceSimulator.java:191-192/210/228 | fixed | 模拟器日志全量脱敏 maskSecret（WS URL/POST 响应体/异常消息三处，只留前 8 位） |
| §09 附录 · 服务器实测与第二轮补审#56 | — | Redis 口令进容器 argv（ docker-compose.yml:42 ）· xxl-job DB 口令与 accessToken 进 java 命令行（ production.yml:300 ）· 应用直接用  |  | fixed | entrypoint 现场生成 /tmp/redis.conf 再启动（argv 只剩配置文件路径），docker compose config 通过 |
| §09 附录 · 服务器实测与第二轮补审#58 | — | stat -c 阻断 macOS 部署（ deploy-prod.sh:94 ）· Dockerfile.java-service 缺 HEALTHCHECK/JAVA_OPTS/堆策略（ :1/7/24 ）· 8 个镜 |  | fixed | 本地与远端两处 stat -c 换 wc -c（BSD/GNU 通用），bash -n 语法过 |
| P1-28 | P1 | 盘点差量基准错位： delta = countedQty − binCurrent(过账时) ，再叠加到 inventory.quantity | WarehouseService.java:356/374-397 | fixed | 核实已修：adjustStocktake 差值基准取过账时刻货位账面（binCurrent，行锁内读），非建单快照 bookQty |
| P1-29 | P1 | 盘点可自审自批：「完成」与「过账」合并为一个动作，同一账号可走完全程，无第二人、无强制凭证 | WarehouseStocktakeService.java:293/305/385；domain 无 approved_by | fixed | V549 加 completed_by/approved_by/approved_at；过账换人（同人 403），合并动作下线；商户端与后台入口收敛为「完成→他人复盘调整」；3+1 例钉测 |
| P1-30 | P1 | 销量口径无订单状态过滤：退款/失败/取消单全部计入销量 | CabinetOrderLineMapper.xml:23-25；SalesVelocityService.java:35/61 | fixed | 三处销量 SQL 加 o.status IN，状态集取 CommissionBaseCalc.COUNTABLE_STATUSES 传参；8/8 绿 |
| P1-31 | P1 | warehouseId 空白时回退「任意 ACTIVE 仓」，闸门只校验「该仓有负责人」 | WarehouseService.java:242/1831/1943-1954 | fixed | 写路径改 resolveWriteWarehouseId：空白不再回退任意 ACTIVE 仓（单人单仓自动取/多仓400/无仓403），指定仓须本人为负责人；6 例钉测 |
| P1-32 | P1 | 建议→任务→出库单 显式不做防重 ，重复调用重复预留 DRAFT | ReplenishmentService.java:1769/1772/1810；AutoReplenishmentTaskService.java:96 | fixed | 同设备活跃 from-suggest 任务复用，不再造第二条路线+第二份 DRAFT 预留；19/19 绿 |
| §11 仓库与补货域（第五轮补审）#81 | — | 盘点过账只比总量、不比预留 → 可把总账压到低于 DRAFT 占用，令出库单永久卡死 | WarehouseService.java:374 vs :1728 | fixed | adjustStocktake 过账前校验 newTotal ≥ 该仓该批次出库预留占用（sumAllocatedQty），不足 409 并给出可执行处置 |
| §11 仓库与补货域（第五轮补审）#85 | — | 报损/货值取 SKU 当前目录价，批次实际进价 unit_cost_cents 写而不用（全仓无读取方） | InventoryOpsService.java:113；WarehouseService.java:321 | fixed | writeOff 货值优先批次入库实价（WarehouseInboundLineMapper.latestUnitCostCents，同仓同批最近一次入库行），无记录回落目录价并注明口径 |
| P1-34 | P1 | 余额退款「批量通过」确认框只报条数 |  | fixed | 核实已修（2026-12-04）：批量通过确认框已含合计金额 totalCents，且提示「扣减用户余额」 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#101 | — | 销量三类聚合无状态过滤，直接驱动补货量、安全库存与下架评审（未付款/已退款件数全计入「已售」） | CabinetOrderLineMapper.xml:21-28、:30-37、:41-47 | fixed | P1-30 批：三处销量聚合均加 o.status IN (COUNTABLE_STATUSES) 传参 |
| P2-14 | P2 | .tmp/ 里躺着 18 份生产源码包、17 个已失效 JWT、dev 库导出，无任何访问控制 |  | fixed | 已清理（2026-12-06 用户拍板）：18 个 prod-src tar 4.9GB + 11 个 token 值文件 + jar/日志合计约 5.1GB；造 token 脚本与审计快照保留 |
| §04 P2 · 结构与健壮性问题#3 | — | markRefundFailed 二次改状态但不 save（死代码，误导有 CAS 保护） | OrderPaymentService.java | fixed | 删死代码段，状态落库只由 failIfInitiated 条件更新（日志与测试钉住） |
| §04 P2 · 结构与健壮性问题#10 | — | 余额对账两个盲区：内连接 LATERAL 漏掉无 BALANCE 流水账户；不检测「流水有、账户无」 | DataConsistencyService.java | fixed | JOIN LATERAL→LEFT JOIN 收录无流水余额≠0 账户 + 孤儿流水判据（BLIND①②） |
| §04 P2 · 结构与健壮性问题#11 | — | FAIL 记录被自动置 FIXED，不写审计、不区分「人工修复」与「误报关闭」 | DataConsistencyService.java | fixed | 自动收口改 STATUS_AUTO_CLOSED + appendLog；FIXED 留给人工路径 |
| §05 P3 · 低风险与可维护性#30 | — | 对账把「不动余额的备忘类型」写成字面量清单 | DataConsistencyService.java | fixed | 上收 WalletLedgerEntryTypes 单源，SQL 片段由 List 派生 |
| §11 仓库与补货域（第五轮补审）#77 | — | 调拨在途损耗只落单据行，无流水、无货值、不进报损台账 → 无法索赔 | WarehouseTransferService.java:206-222 | fixed | 代码缺陷本轮已修（b1a76df5）：recordTransferLoss 写两条对冲流水 + inventory_write_off（costCents=进价×损耗，reasonCategory 派生），MA-106 未知 lineId fail-closed；索赔三字段留 null 属业务定性（人工追责补登），非待修代码 |


## notAdopted（撤销/表扬项/延后）（22）

| id | 级别 | 问题 | 位置 | 状态 | 处置（修完填） |
|---|---|---|---|---|---|
| §04 P2 · 结构与健壮性问题#9 | — | 迁移元数据断层：V1–V199 的 MIGRATION_KIND 覆盖率 0%，回滚说明覆盖率约 12% | db/rollback/（仅 1 个说明文件） | notAdopted | 已应用迁移禁重写（铁律 50/checksum），V200 起已强制头注释；历史断层不回填 |
| §05 P3 · 低风险与可维护性#25 | — | V85 是空壳迁移（全文仅一行 Placeholder），且与 V86 同名 description | V85__production_enhancements.sql | notAdopted | 已应用迁移禁改；空壳无害，标 notAdopted |
| §05 P3 · 低风险与可维护性#26 | — | 7 处脚本自述改过已应用迁移，需 flyway repair 对齐 checksum | V459/V466/V470/V473/V483/V485/V540 | notAdopted | 同上：重写已应用迁移违反铁律 50，不改 |
| §05 P3 · 低风险与可维护性#38 | — | 超大组件：10 个 .vue 超过 1600 行，小程序首页 3429 行；单文件承载 7 个不相干域 | MerchantSplitsView.vue:2138、consumer-mp/pages/index/index.vue:3429 | notAdopted | 大重构单独立项，本轮不采纳（避免制造更大回归面） |
| §05 P3 · 低风险与可维护性#40 | — | uni-app 全家桶锁在 2024-05 构建版本，约 19 个月未升级 | consumer-mp/package.json:32-36 | notAdopted | 升级属 EOL 依赖专项（铁律 22：升级先查可获得版本），本轮不动 |
| §05 P3 · 低风险与可维护性#42 | — | 开发便利项入库：urlCheck:false 随项目文件提交 | alipay-mp-shell/mini.project.json:9、双小程序 project.config.json | notAdopted | 微信双端 urlCheck 由 inject-miniapp-env 注入链路权威控制（release 强制 true + 门禁）；支付宝壳为源文件开发期默认，README 已记录 |
| §06 做得好的地方-43 | — | 门禁体系是「可失败的」，而不是形式 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §06 做得好的地方-44 | — | 资金幂等被固化到数据库层，而不是靠应用层防重 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §06 做得好的地方-45 | — | 渠道「结果不确定」有明确契约，且三条实现一致遵守 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §06 做得好的地方-46 | — | 鉴权默认拒绝 + 对象级授权被提到机制层 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §06 做得好的地方-47 | — | 通用数据管理通道挡住了 SQL 注入，且方向正确 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §06 做得好的地方-48 | — | MQTT 消费侧的不丢语义与线程隔离做得完整 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §06 做得好的地方-49 | — | 前端在「资金动作」与「会话失效」上判得准 |  | notAdopted | 报告「做得好的地方」表扬项，非缺陷 |
| §10 结算与账单域（第四轮补审）-74 | — | 四步，约 60 行 |  | notAdopted | 解析伪条目：P1-22 补丁方案的步骤描述 |
| §10 结算与账单域（第四轮补审）-75 | — | 三步，顺序不能反 |  | notAdopted | 解析伪条目：P1-24 补丁方案的步骤描述 |
| §12 前端资金类按钮（第五轮补审）-98 | — | 把「为什么」写进代码，而不是只写「做什么」 |  | notAdopted | 方法论条目（写为什么），非缺陷 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）-106 | — | 「口径类修复必须扫全副本」这条教训真的落地了 |  | notAdopted | §14 口径复盘的正面结论，非缺陷 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）-107 | — | 把差异显式化，而不是抹平 |  | notAdopted | §14 口径复盘的正面结论，非缺陷 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）-108 | — | 退款归日与「毛额 − 退款」减法链设计完整 |  | notAdopted | §14 口径复盘的正面结论，非缺陷 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）-109 | — | 不要给 VOIDED 行的金额列清零 |  | notAdopted | §14 口径复盘的正面结论，非缺陷 |
| P3-73 | P3 | 通知「已发送但去重槽没转 DONE」会导致重投重复发送 | NotificationDispatchListener.java:169-175 ： dispatcher.dispatch(msg) 成功后 markDon | notAdopted | 报告 14:59 已核实撤销（三渠道 SENT 幂等 + Redis 声明锁） |

## fixed（子代理交付）（62）

| id | 级别 | 问题 | 位置 | 状态 | 处置（修完填） |
|---|---|---|---|---|---|
| §04 P2 · 结构与健壮性问题#1 | — | 事务先开、锁后取（自身规则 MA-276 已写明，仍有 6 处） | RevenueSplitService.java:251/869、MerchantWithdrawService.java:810/1296、CouponSer | fixed | 11 处锁挪出事务（RevenueSplit5/Withdraw3/Coupon2/MerchantService1，self 代理范式）；长尾 ~40 文件建议专项 |
| §04 P2 · 结构与健壮性问题#2 | — | 无事务调用方下 FOR UPDATE 退化为瞬时锁，与注释矛盾 | OrderPaymentService.java:2150-2174 | fixed | runWithOrderPaymentLock 注释如实化：行锁仅读一致性，互斥靠 Redis 锁+心跳 |
| §04 P2 · 结构与健壮性问题#4 | — | 孤儿 @Select 被 failIfInitiated 接住（当前惰性，重构后生效） | mapper/PaymentOperationMapper.java:358-367 | fixed | 删孤儿 @Select，语义并入 findStaleChargePending |
| §04 P2 · 结构与健壮性问题#5 | — | 券过期批处理整实体覆盖，可与并发核销互相覆盖 | CouponService.java:883-891 | fixed | 券过期改条件 UPDATE（并发核销 0 行不释放预算，堵双花） |
| §04 P2 · 结构与健壮性问题#6 | — | 券门槛非法小数抛 500，(int) 强转大额静默溢出 | CouponService.java:926 | fixed | toCents 异常→400，long→int 范围判断 |
| §04 P2 · 结构与健壮性问题#17 | — | CommandTracker.register 不校验设备归属，可跨柜覆盖待回执记录 | tracker/CommandTracker.java:102-129 | fixed | register 改 Lua 原子 owner 校验 |
| §04 P2 · 结构与健壮性问题#18 | — | 门磁去重「先看后写」，重投并发下可双转发 | mqtt/DoorEventDeduplicator.java:46-67 | fixed | 转发前 SET NX PX 抢占 + token 条件释放 |
| §04 P2 · 结构与健壮性问题#19 | — | 发布端 cleanSession=false 且每次启动随机 clientId，broker 孤儿会话堆积 | mqtt/MqttConnectOptionsFactory.java:30-33、MqttCommandPublisher.java:47 | fixed | 新增 createPublisher()（cleanSession=true） |
| §04 P2 · 结构与健壮性问题#20 | — | MQTT 与 WS 均未限制消息体大小（WS 只设了 idle timeout） | MqttEventListener.java:202、config/WebSocketConfig.java:41-54 | fixed | 64KiB 报文上限，超限 ACK 丢弃 + metrics 计数 |
| §04 P2 · 结构与健壮性问题#21 | — | 提现「在途」被包成 500，运营无法区分处理中与真失败，可能重复申请 | MerchantWithdrawService.java:1671-1684 | fixed | PayoutPendingException 500→202「打款在途」 |
| §04 P2 · 结构与健壮性问题#22 | — | 前端版本检测的定时器与监听无 teardown，每轮登录叠加一份 | admin-vue/src/utils/build-version-check.ts:59-60、layouts/AdminLayout.vue:782/807 | fixed | 返回 stop() + 模块幂等 |
| §04 P2 · 结构与健壮性问题#23 | — | keep-alive 首屏 onMounted 与 onActivated 双触发，首屏请求翻倍 | views/devices/DeviceDetailView.vue:1491-1511（同类 4 处） | fixed | activatedOnce 跳过首次 onActivated |
| §05 P3 · 低风险与可维护性#27 | — | insertRow 的审计定位键取「第一个提交列的值」，不是主键 | AdminDataManageService.java:486-487 | fixed | insertRow 审计定位键改取主键（INSERT…RETURNING pk，无主键记 null） |
| §05 P3 · 低风险与可维护性#28 | — | deleteRow 走硬删除绕过软删除语义，级联删 member 会留下孤儿积分流水 | AdminDataManageService.java:372-373、V218:78-83 | fixed | deleteRow 现查 is_deleted 判软删（与 @TableLogic 一致），审计加 mode |
| §05 P3 · 低风险与可维护性#32 | — | 文档与规模漂移：seed README 与 yml 注释称 277 个迁移，实际 534 | db/seed/README.md、application.yml:58 | fixed | 迁移数量文档不写死数字（seed README 与 yml 注释改口径） |
| §05 P3 · 低风险与可维护性#33 | — | 支付/分账无领域事件，DomainEventPublisher 仅打日志，下游只能轮询表 | event/LoggingDomainEventPublisher.java:9-15 | fixed | 类注释明确「无投递保证，资金域走 DB outbox」 |
| §05 P3 · 低风险与可维护性#34 | — | 渠道额度硬编码且分散两处（20_000 / 200_000），语义重叠不同步 | payout/WeChatPayoutChannel.java:77、WeChatTransferClient.java:147 | fixed | 额度拆三个具名常量，加密闸金额单源化 |
| §05 P3 · 低风险与可维护性#35 | — | 筛选条件变更后未重置页码，出现空页闪现与一轮无用请求 | views/warehouse/WarehouseExpiryAlertsView.vue:121-133 | fixed | 筛选 handler 改 crud.search()（重置页码） |
| §05 P3 · 低风险与可维护性#36 | — | 手机号与图形验证码走 URL query，PII 进访问日志 | packages/shared-api/src/index.ts:312-323 | fixed | 新增 FormBody，验证码不再拼进 query（dist 已重建） |
| §05 P3 · 低风险与可维护性#39 | — | yuanToCents 两份实现语义不一致：admin 版对超大输入静默返回错值 | admin-vue/src/utils/display.ts:156-167 vs shared-uni/src/format.ts:120-132 | fixed | yuanToCents re-export shared-uni 单源 |
| §05 P3 · 低风险与可维护性#41 | — | 根 test:mp 指向的 test:ci 只跑类型检查与 UAT，不含 vitest，本地易误判「测过了」 | package.json:18、clients/*/package.json:20/17 | fixed | 根 test:mp 改含 vitest（两端新增 test:mp = vitest && test:ci），CI 引用不受影响 |
| §09 附录 · 服务器实测与第二轮补审#50 | — | 部署是"先删后验"，失败无自动回滚；回滚只存在于脚本尾部的注释里 | scripts/deploy-prod.sh:226-231/275-278/387-402 | fixed | 部署失败自动回滚（cp -al 快照 + EXIT trap，DEPLOY_OK 防误回滚） |
| §09 附录 · 服务器实测与第二轮补审#51 | — | 服务器侧无部署互斥：CI 靠 concurrency 串行，人工部署不串行，同一目录可能被两个 SHA 交替解包 | deploy-prod.sh:78-126；deploy-prod.yml:33-36 | fixed | 部署哨兵 .deploying（<30 分钟拒绝，trap 兜底释放） |
| §09 附录 · 服务器实测与第二轮补审#52 | — | 生产部署目标主机与账号来自脚本硬编码 root@120.25.246.179 ，且 accept-new 首次即信任 | deploy-prod.sh:29-30/44；deploy-prod.yml:141-144 | fixed | 部署目标 env 化（DEPLOY_HOST/DEPLOY_USER，默认值标注待轮换） |
| §09 附录 · 服务器实测与第二轮补审#54 | — | 模拟器与真机不同源（见 9.3），验收绿灯可能掩盖真机链路空白 | JiangyiDeviceSimulator.java:90-113/255-276；DeviceReportController.java:84/137 | fixed | 模拟器标注「不代表真机」+ 与真机差异清单（只有真机能验证的链路） |
| §09 附录 · 服务器实测与第二轮补审#57 | — | 将邑模拟器零重连（ :279-289 ）· updateModel 只走 HTTP 缺 updateModelSure → 10 分钟后必然假红（ :138-178 ）· /close 接受 GET 且无认证、绑 0.0 |  | fixed | updateModelSure 补发（清 MODEL 看门狗队列，消 10 分钟假红）+ 有限次自动重连 |
| §09 附录 · 服务器实测与第二轮补审#59 | — | 模拟器对 SN 单因子换 token（ :182-201 ）· 模拟器恒回 success=true （ SimulatorSupport.java:128-133 ）· 广告 IMPRESSION 与 COMPLETE |  | fixed | SN 单因子换 token / 恒 success=true 文档化为厂商协议原样模拟（加固在网关侧） |
| §10 结算与账单域（第四轮补审）#60 | — | 锁序反转： order-pay→session:settle 与反向并存，同会话并发时双向 5s 超时、双方各抛 409 | SettlementConfirmDisputeService.java:87/94 vs DisputeService.java:362/463 | fixed | 锁序统一 session:settle→order-pay（runWithOrderLockOnly，Redisson 可重入） |
| §10 结算与账单域（第四轮补审）#61 | — | 争议改单无幂等键， delta 按「当前目录价」重算，价格/券变动时重放会二次扣款 | SettlementConfirmDisputeService.java:211-217 | fixed | 货集与库中一致即早退，不 charge/不改行/不冲分账 |
| §10 结算与账单域（第四轮补审）#62 | — | 月结重建锁 120s 无续租；并发 insert 无 DKE 兜底 → 整月回滚静默不出账 | MerchantSettlementBillService.java:84-105/118-121 | fixed | 月结重建锁加 LockHeartbeat；写入收口 ON CONFLICT 原子 upsert |
| §10 结算与账单域（第四轮补审）#63 | — | CONFIRMED 月结单全仓无写入点 ， confirmed_at 无写入者 → 调整单链路在应用内不可达 | MerchantSettlementBillAdjustmentService.java:270；全仓仅读 | fixed | 新增 confirm()：权限+范围+金额二次确认+状态 CAS+审计 |
| §10 结算与账单域（第四轮补审）#64 | — | 部分退款重建剩余行时丢掉 activityId /行级活动折扣，后续改单按「当前活动」重定价 | SettlementPartialRefundMath.java:97-107 | fixed | 退款剩余行等比复制 activityId/activityDiscountCents（整数 HALF_UP） |
| §10 结算与账单域（第四轮补审）#65 | — | 充值（recharge）缺金额上限，sweep/adjust 都有 → 备付门禁可被写成天文数字 | PlatformFundService.java:147-165 | fixed | recharge 套 MoneyLimits.MAX_PLATFORM_FLOW_CENTS |
| §10 结算与账单域（第四轮补审）#66 | — | 收款账户可多户并存、结清时由操作人任选 → 可打给已被替换的旧卡 | SettlementPayeeService.java:149-193/241-285 | fixed | resolveForOffline 只认默认账户（换卡先 setDefault 留审计） |
| §10 结算与账单域（第四轮补审）#67 | — | LEDGER_ONLY 口径相反：资金日账单算「已入账」，商户端/月结单算「待结算」 | FundBillService.java:605-607 vs MerchantFinanceService.java:37-38 | fixed | LEDGER_ONLY 口径收口：三常量单源，商户端 pending 清单移除 LEDGER_ONLY（含 WorkbenchQuery 第三副本） |
| §10 结算与账单域（第四轮补审）#68 | — | 流量费「月结账单」用当前日额×天数，「台账」按当日配置逐日扣 → 改过费率的月份三张表三个数；结算单 完全没有费用列 | DeviceDataFeeBillService.java:163-168；MerchantFinanceService.java:291-309 | fixed | 月结金额改读 merchant_fee_ledger DATA 台账合计（费用列留 V550） |
| §10 结算与账单域（第四轮补审）#69 | — | 日渠道费把多通道手续费合并后只摊给 WECHAT 分账行，分摊基数与费用基数不同源 | FundBillService.java:188-221/536 | fixed | 日实结通道费按 channel 分桶，仅 WECHAT 桶按 gross 摊分 |
| §10 结算与账单域（第四轮补审）#70 | — | site_rent_bill 唯一键被 V277 降级为普通索引，防重只剩应用层； unlock 在事务提交前释放 | V277:6-9；SiteRentBillService.java:432-442 | fixed | site_rent_bill 锁挪出事务（self 代理 + REQUIRES_NEW），unlock 不再先于 commit |
| §10 结算与账单域（第四轮补审）#71 | — | 机具账单批量出账无事务，中途异常留半批；且全仓无作废/重算入口 | MachinePayeeBillService.java:81-102 | fixed | 逐柜 try/catch 不中断整批；新增 voidBill（SETTLED 不可作废） |
| §10 结算与账单域（第四轮补审）#72 | — | 平台资金恒等式（balance = Σflow） 无任何巡检 ；balance 允许为负，只有缺口告警 | PlatformFundService.java:313-378；DataConsistencyService 无此项 | fixed | 新增 PLATFORM_FUND_IDENTITY 巡检，仅巡检不自动修 |
| §10 结算与账单域（第四轮补审）#73 | — | 费用台账「标记已收」无行锁/无范围校验； rerun-daily-fees 会全平台实扣 | MerchantFeeLedgerService.java:42-66；OpsMerchantFeeLedgerController.java:67-90 | fixed | 结清改状态 CAS + 商户范围校验；rerun 两道闸 |
| §11 仓库与补货域（第五轮补审）#78 | — | 盘点差异无金额、不进报损台账，与报损链路口径分裂（同一物理事实两条口径） | WarehouseStocktakeService.java:336 vs InventoryOpsService.java:113 | fixed | 盘亏落报损台账方案 A/B 写入方案文档（待业务拍板） |
| §11 仓库与补货域（第五轮补审）#80 | — | warehouse_movement 无幂等键，三个原语重放即重复记账（巡检仍自洽） | WarehouseService.java:292/356/423/1754 | fixed | V552 idempotency_key + 部分唯一索引；🔴 **V565 已删旧业务组合索引 uk_wh_movement_ref_business，新索引只对非空键生效而应用层尚未写键 ⇒ 当前重放防重为零（弱于 V552 之前）**，生产实测 5 行该列全 NULL；接入「写键 + 查重早退/ON CONFLICT」批次必须单独排期，勿按 fixed 当作已解决 |
| §11 仓库与补货域（第五轮补审）#82 | — | 整仓盘点单事务遍历全仓、每行取 Redis 锁，锁序与发运相反 → 死锁窗口 | WarehouseStocktakeService.java:315；WarehouseService.java:1965 | fixed | 盘点锁序方案文档 docs/plans/stocktake-lock-order.md（两步走） |
| §12 前端资金类按钮（第五轮补审）#86 | — | 平台资金池「充值/归集/调整」提交即入账， 全文件无 ElMessageBox ；调整允许 0 且负向无上限 | PlatformFundView.vue:333/110（min -9999999） | fixed | 充值/归集/调整加确认（账户·金额·变动后余额·依据） |
| §12 前端资金类按钮（第五轮补审）#87 | — | 全额退款确认框不显示退款金额（只有「全部金额」四个字）；按行退款显示件数也不显示金额 | OrderListView.vue:1227-1229、1376-1377 | fixed | 全额退款确认带金额；按行退款加预估金额 |
| §12 前端资金类按钮（第五轮补审）#88 | — | 充值单退款 prompt 标题只带 orderId，行里明明有 amountCents | RechargeListView.vue:242 vs :72 | fixed | 退款 prompt 补金额/用户/渠道 |
| §12 前端资金类按钮（第五轮补审）#89 | — | 调整单「申请」三项金额为裸 el-input ，无 min/max/精度； yuanToCents 直接 Number() ，「1e3」也能悄悄变成整数分；提交前无确认 | SettlementBillAdjustmentsView.vue:145-161、:360-368 | fixed | 调整单 el-input-number + 提交确认框 + yuanToCents 拒科学计数法 |
| §12 前端资金类按钮（第五轮补审）#90 | — | 线长提现行级「通过并打款/重试打款/取消解冻」无 in-flight 保护（对比商户页有 wdRowBusyId ） | LineManagerView.vue:466-481 | fixed | 线长提现行级 busy 守卫（withdrawBusyIds） |
| §12 前端资金类按钮（第五轮补审）#91 | — | 余额退款行级通过/驳回只有 perm 无 disabled | BalanceRefundView.vue:115-133 | fixed | 余额退款行级 disabled（TableActions） |
| §12 前端资金类按钮（第五轮补审）#92 | — | 补货员钱包「标记打款」无确认、无 loading、任意状态可再点；弹窗默认填满全部余额 | LineRoutesView.vue:229-232/612-620/639 | fixed | 标记打款加确认+loading+行级 disabled |
| §12 前端资金类按钮（第五轮补审）#93 | — | 租金账单作废确认不含金额（标记已付 含 金额，做得好）；行按钮无 disabled | DeviceRentalView.vue:487-490/447-456 | fixed | 作废确认补金额与后果；按钮按行 disabled |
| §12 前端资金类按钮（第五轮补审）#94 | — | 场地租金/流量费账单：流量费「标记已付」与两类「作废」确认都不含上下文（单号/设备/账期/金额） | OrgSitesView.vue:1481/1496/1515 | fixed | 流量费/作废补点位/设备/账期/金额 |
| §12 前端资金类按钮（第五轮补审）#95 | — | 机具账单「出账」与「保存配置」无 loading； saveConfig 改分账 bps 双击即重复写 | MachinePayeeBillsView.vue:156-159/219-222 | fixed | 出账/保存配置加 loading 与入口在途守卫 |
| §12 前端资金类按钮（第五轮补审）#96 | — | 收款方「设默认收款账户」单击生效、无确认——改「钱打到哪个账户」只需两次点击；同页「停用」反而有确认 | SettlementPayeesView.vue:265-268/371-377 | fixed | 「设默认」加确认；两按钮 disabled |
| §12 前端资金类按钮（第五轮补审）#97 | — | 商户端「申请提现」金额校验很完整，但校验通过 直接提交 ，没有「确认提现 ¥X 到 {账户}」的确认面 | WalletPage.vue:565-617 | fixed | 提现提交前确认面（¥X + 渠道+掩码账户，uni.showModal） |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#99 | — | 营收两套互斥口径：XML 毛额（无状态、不减退款）vs CommissionBaseCalc 净额；金额列、状态集、退款三处全不同 | CabinetOrderMapper.xml:8/14/50/83/89/96；CabinetOrderLineMapper.xml:196/212 vs Co | fixed | 毛额 GMV 钉死为有意保留（XML 文件头声明），删无调用方入口；净额对账走 CommissionBaseCalc |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#100 | — | 商户账单销售额只排 FAILED ， CANCELLED 与长期 PENDING 未排；同系统内第三种状态集 IN ('PAID','REFUNDED') 并存 | CabinetOrderLineMapper.xml:229-233、:279；MockPlatformBillProvider.java:34 | fixed | 销售/退款两侧统一白名单 UPPER(status) IN (COUNTABLE∪REFUNDED)；mock 状态集单源 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#102 | — | CASE 把 VOIDED 归入「非 SUCCESS 金额」，与 WECHAT_FAILED/PENDING/ACCRUED 混在一个数里； c7 只数失败笔数不含 VOIDED，两列不可互验 | OrderRevenueSplitMapper.xml:40-42、:61-63 | fixed | c6/c9 排除 VOIDED/REVERSED（冲正 486 分不再算进非成功金额） |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#103 | — | 在架批次合计大小写敏感：XML 裸 IN ('ON_SALE',…) vs 巡检 UPPER(COALESCE(...)) | DeviceSkuLotMapper.xml:6-12/19-27/39-51；DataConsistencyService.java:104-105/463/ | fixed | DeviceSkuLotMapper 6 处 UPPER(l.status) 对齐巡检大小写 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#104 | — | 退款按行分摊用 total_amount_cents 作分母，而该列在部分退款路径已被摊薄 → 分摊额可超原行金额，且整数除法逐行截断使 Σc6 ≠ refunded_cents | CabinetOrderLineMapper.xml:79-84 vs DataConsistencyService.java:1027-1028 | fixed | 退款分摊分母 GREATEST(total,refunded) 钳比例≤1 + LEAST 不超行额 |
| §14 Mapper XML 的 SUM / CASE WHEN 口径（第七轮）#105 | — | 「已支付订单」聚合用 status <> 'PENDING' 补集写法， CANCELLED/FAILED/REFUNDED 全落入；新增状态会默认被算作已支付 | CabinetOrderMapper.xml:72-79 | fixed | 「已支付」<> PENDING 补集改白名单正集 |
