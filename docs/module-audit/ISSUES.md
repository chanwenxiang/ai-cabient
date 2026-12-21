# 问题台账（MA-xxx 唯一编号源）

> 规则见 [README.md](README.md)。领号前先回读本表（编号全局递增，禁止撞号）。
> 入账前提：**已在当前 HEAD 实跑复现**（用户拍板：旧文档结论只当线索，复现通过才入账）。

## 索引表

| ID | 级 | 状态 | 端/页面 | 一句话 | 发现人/日期 | 关联 |
|----|----|------|---------|--------|-------------|------|
| MA-001 | P2 | fixed | admin `/user-analysis`（后端口径） | 30 天口径 KPI 随所选窗口漂移：days=7 时活跃/新增「30 天」显示 0（真值 2），days=90 时显示 24（真值 2） | Qoder R1 / 2026-10-31 | |
| MA-002 | P3 | fixed | admin `/user-analysis` | 沉睡名单静默截断 20 条：KPI=22 但表格/CSV 导出/召回弹窗「目标人数」均按 20 显示且无截断提示 | Qoder R1 / 2026-10-31 | |
| MA-003 | P3 | fixed | admin `/user-analysis`（召回弹窗） | 「目标人数（近 {{days}} 天沉睡名单）」文案与实际不符：沉睡窗口固定 30-90 天，与所选 days 无关 | Qoder R1 / 2026-10-31 | |
| MA-004 | P2 | fixed | admin `/sales-reports` + `/big-screen`（品类维度） | 品类维度直接渲染字典 value 裸码（显示「1」而非品类中文名），两处同源（`CompetitiveGapService.aggregateByCategory`） | Qoder R1 / 2026-10-31 | 355bb308 |
| MA-005 | P3 | fixed | admin `/big-screen`（头部） | 窄视口（<1600px）下大屏头部标题与右侧信息重叠溢出 | Qoder R1 / 2026-10-31 | 5a62f77e + 产物 0eb90b49 |
| MA-006 | P2 | fixed | 三端共享 `displayBizNo`（admin `/orders` 首发） | 列表显示的单号是剥出来的假短号（`E2E-TAIL-0001`→「20001」），按显示值搜索 0 结果，且同行「复制单号」给的是真值 | Qoder R2 / 2026-10-31 | 见明细 |
| MA-015 | P2 | fixed | admin `/consistency`（巡检规则） | 巡检把「下单时无批次」的历史订单判成 MISSING_SALE（规则只看设备现在有无批次账本，不看订单行是否带批次）⇒ 本轮 5 条 FAIL 里 2 条是误报 | Qoder R6 / 2026-10-31 | 见明细 |
| MA-019 | P2 | fixed（档 A） | admin `/menus` 菜单管理 | 提示语称侧栏叶子与「菜单 C」一一对应，实测 19 页共用他页权限码（`ops:warehouse:list` 一行管 8 页），停用一行会连带隐藏全部共用页且树上毫无提示；另有 `/recognition-demo` 幽灵 C 行（无路由无页面、3 角色持有） | Qoder R8 / 2026-11-01 | rounds/R08-system.md |
| MA-020 | P1 | fixed（档 B，`b2da3814`） | admin `/login` | 「记住账号密码」默认勾选，登录口令以 base64（可逆）常驻 `localStorage.admin_password`，只有取消勾选才清；资金后台凭据在浏览器侧一步可还原 | Qoder R8 / 2026-11-01 | 档 B 已落地：口令不再落地、历史明文三处无条件清除；`auth-storage.test.ts` 3/0 + 活栈登录实测 `admin_password` 不存在；另见 R09 轮报告「值守期落地记录」 |
| MA-021 | P2 | fixed（V421） | admin `/menus` + 角色权限树 | 4 个「前后端零引用」页面权限码仍 ACTIVE（H51 只改了前端 perm），菜单管理显示成启用页、角色树勾了不生效＝幽灵菜单 | Qoder R8 / 2026-11-01 | 沿用 V386 RETIRED 口径；`ops:operlog`/`ops:pricing:view`/`ops:nav:*` 判据不同刻意保留 |
| MA-022 | P3 | fixed | admin `/devops` + `/observability` | dev（vite）端内嵌看板恒 404：在线探针由后端发起说「在线」，iframe 走同源 `/devops/grafana` 而 vite 只代理 `/api` ⇒ 「卡片在线、嵌入区空白」自相矛盾 | Qoder R8 / 2026-11-01 | 生产形态（网关挂 /admin）已实证 200，非产品缺陷 |
| MA-023 | P2 | 展示侧 fixed（`a96b57c8`）/ 记账侧随 MA-029 闭合 | consumer-mp `pages/index` 商品卡 + `cabinet_order` 优惠拆解 | 会员 98 折在两层都不现身：商品卡下发目录价 350、活动价按 343 再减 100 ⇒「原价 ¥3.50 − 1.00 ≠ 实付 ¥2.43」；且 `member_discount_cents` 全仓无写入者恒 0，而巡检对账式正在消费该列 | Qoder R9 / 2026-11-01 | 原价列 V424 已落；巡检折后式已拆雷（`813bb20e`）；入账与检测式于 2026-11-02 随 MA-029 落齐 |
| MA-024 | P2 | fixed（V424 毛额列 + 明细摊开） | consumer-mp `pages/order-detail` vs `pages/result` | 同一单结果页披露「活动优惠 减¥1.00」、订单详情页没有活动行；且 `cabinet_order` 无 `original_amount_cents` 列 ⇒ 读模型反推的「商品合计」是活动后金额，现在补行只会更对不上 | Qoder R9 / 2026-11-01 | 新增 `gross_amount_cents`；页面按 合计−会员−活动−券=实付 摊开，会员档账面为 0 时反推 |
| MA-029 | P1 | fixed（方案 A：①为权威） | 结算链 `SettlementOrderSupport` + 巡检 + 部分退预估 | 会员折扣有两套并存机制：①单价里已折（行金额含折扣）②把 `member_discount_cents` 当订单级减项再扣一次。历史因②无写入者恒 0 而潜伏；一旦入账即重复扣减＝少收钱 | Qoder R9 / 2026-11-01 | 2026-11-02 落地：删 ②共 **5 处**减项（改单重算/比例退/退侧预估/巡检检测式/脏券清理不再抹会员）+ ①入账 + V425 改 ②形种子；见 rounds/R09 与 AUTO-RUN §1。**端到端腿已挣**（R11 段 1 `MemberOrderChainE2ETest`：真 HTTP 链 + 真库，会员单 `gross 700 / member 14 / 券 200 → total 486`，consumer+merchant 读面同数、分账 LEDGER_ONLY 全额归商户、钱包台账↔账户互证、全库折后式违规 0） |
| MA-030 | P2 | fixed（R9 批 1 轮内修） | merchant-mp 首页 + 待办页（同一屏两个「待办数」） | 首页快捷入口角标 = `mergedTodos.length`（全量 60），底部 tab 角标与页内四卡 = 归类合计（58）——根因是 `RESTOCK_TASK_TIMEOUT`（补货任务超时）没归任何卡；同屏两数对不上，用户把四卡相加也复算不出角标 | Qoder R9 / 2026-11-02 | 修法沿用 2026-10-27 `OPEN_TIMEOUT` 那条：归库存/补货卡 + 新增单源 `todoBadgeCount()`，两处徽标改走它；不变式「徽标==列表行数（全类型清单）」3 例钉测（先红 2 例再绿 29/29）+ 活体复验 60/60 |
| MA-032 | P3 | fixed（轮末文案批，活体复验） | merchant-mp `pages/warehouse-stocktake` 盘点单列表 | 「待录入」盘点单显示 `明盘 · 账面 502 · 实盘 502 · 差异 0（0 行）`，读起来像「已核平无差异」；DB 实证该单 9 行全 `PENDING`、`counted_qty` 是**创建时按账面预填**的（明盘设计＝只改偏差行）⇒ 数字不算错，但状态语义没交代，运营/商户会误读 | Qoder R9 / 2026-11-02 | 建议：`status=DRAFT` 时渲染「实盘 未录入（默认同账面）」；模板 `warehouse-stocktake.vue:43-44` 已有 `countedQty ?? '—'` 兜底，改的是「预填态」而不是空值态。判据 = 待录入单不再出现「差异 0（0 行）」 |
| MA-033 | P3 | fixed（R9 批 2 轮内修） | merchant-mp `pages/self-replenish` | 空明细时页面同时显示两句打脸话：上面「已按缺货与销量建议预填数量，可直接调整」，下面「该柜机暂无在架商品（商品已下架或柜内无台账）」；默认选中柜机是 门店二号柜（`/suggestions?deviceId=CAB-OTHER` 实测返回 `[]`，因其 7 个货道 `assignedSkuId` 全为 null） | Qoder R9 / 2026-11-02 | 修法：提示行加 `v-if="draftLines.length"`；活体复验（重烤产物 + `cli auto :9420`）⇒ 空态只剩一句实话 + 按钮显示「发起补货（0 种）」。图证 `b2-m13*`（修前）/`b2-m21*`（修后） |
| MA-031 | P3 | fixed（轮末文案批：基线+dist+bootstrap+V426 四处同改，活体复验） | merchant-mp 待办行类型标签 | 4 个待办类型不在 `merchant_alert_type` 基线里 ⇒ 行首类型显示「未知」（实测命中 补货任务超时 / 开门超时 两行）；缺 `OPEN_TIMEOUT`、`RESTOCK_TASK_TIMEOUT`、`SLOT_DISCREPANCY`、`INVENTORY_MISMATCH`；另 `DOOR_OPEN_TOO_LONG` 与 `OPEN_TIMEOUT` 若都译成「开门超时」会撞 `DictLabelUniquenessIT` 的同名门禁 | Qoder R9 / 2026-11-02 | 修法：基线 `packages/shared-dict/src/index.ts:783-798` 补 4 值（`DOOR_OPEN_TOO_LONG` 改「长时间未关门」与 `exception_type` 对齐）+ 重烤 shared-dict dist + `SysDictBootstrap` 默认值 + 迁移补 DB 侧字典（admin 读 DB）；判据 = 待办页 0 行「未知」 ⇒ **已达成**：重烤产物后实跑 `pages/alerts`，「未知」出现 0 次，两行改读「开门超时 / 补货任务超时」；`DictLabelUniquenessIT`（真库 Flyway 从零含 V426）1/0/0 证明同 type 无重名。🔴 **2026-11-05 订正**：四个补进来的译名里 `SLOT_DISCREPANCY` 的**类型本身**已随货道退场（批 3b 第十一刀：producers 全删 + `V445` 置 INACTIVE），该键只作历史行译名保留（`shared-dict:566/859` 勿跟着删） |
| MA-034 | P3 | fixed（轮末文案批：两处标注同批改，活体复验） | merchant-mp `pages/business` 经营分析 KPI 卡 | 同屏两套分母不标注：「营收 ¥7.00 / 件均 ¥3.50」用**行原价营收**，而「客单 ¥2.50」用**实付合计 ÷ 成交单数** ⇒ 用户按屏上数算不平（7.00 ÷ 2 单 ≠ 2.50） | Qoder R9 / 2026-11-02 | 代码已证实两个分子：`MerchantAnalyticsService:113` `sumRevenueByDeviceIdsSince`（原价）与 `:124-126` `orderRevenue/orderCount`（注释「客单 = 剩余实付合计 / 成交单数（零元单不进分母）」）。数值本身都对，缺的是标注；最小修法＝标签改「客单(实付)」或复用本页既有 `help-q` 说明位。判据 = 卡内任意两数可互相推导。**M 批 5 追加实证（升级为「同屏算不平」级）**：`pages/cabinet-reports` 同窗同柜（将邑测试机 10-04–11-02、2 单、营收 ¥7.00）显示**客单 ¥3.50**，来源是另一套实现 `business-display.ts:77-80 rowAov = revenueCents / orderCount`（原价分子）⇒ 同一次走查里两页对同一概念给出 **2.50 vs 3.50** 两个数。修法必须一次覆盖两处（后端字段 + `rowAov`），否则改一边就对不上另一边 |
| MA-035 | P3 | fixed（轮末文案批：shared-uni 一处修两端 + 2 例钉测，活体复验） | merchant-mp + consumer-mp `pages/announcements/detail` | 深链没带公告编号时，页面显示「公告不存在」+ 组件默认副文案「请检查网络后重试」+ 一个必然失败的「重试」按钮（`load()` 重读的还是那个空 id）⇒ 三处都在骗用户 | Qoder R9 / 2026-11-02 | 根因单点：`packages/shared-uni/src/announcements.ts:98-102`（`if (!announceId) error='公告不存在'`），两端页面都 `import useAnnouncementDetail` 共用它 ⇒ 改一次修两端。同族先例已修过：`device-detail.vue:609-614` 注释「参数缺失属入口问题，不是网络故障…文案与按钮都在骗用户」。修法＝区分「缺参数」与「真不存在」两种文案，缺参数时不给重试；注意 shared-uni 改动要重烤 dist（`check:shared-dist-fresh`） |
| MA-036 | P3 | fixed（V427） | admin 角色权限树 + 商户端组织树（`ops_permission`） | 4 个 ACTIVE 权限码**全仓零引用**（既无 `@RequiresPermissions` 注解，也不在 menu.ts/merchant-nav.ts 或任何 .ts/.vue 字面量里），却被 1~2 个角色持有 ⇒ 角色树里可勾选、勾了不生效＝MA-021 同形残留：`merchant:coupon:view`(C, 1 角色)、`ops:operlog:export`(F, 1)、`ops:upload:export`(F, 2)、`ops:vision:export`(F, 2) | Qoder R10 / 2026-11-02 | V427 一并 RETIRED **5 行**：4 个幽灵 + `ops:operlog`（MA-021 当初保留它的唯一理由是子节点 `ops:operlog:export` 在用，本轮复核该子节点即幽灵 ⇒ 保留理由消失；对照 `ops:pricing:view` 有 2 个在用子节点，继续保留）。dev 事务内试跑 `UPDATE 5` 后回滚；三方对账脚本 `.tmp/r10-perm-closure.mjs`（A=后端 162 / B=表 241 / C=前端 234）；🔴 反例护栏：`ops:audit:recent` 以非注解形式在用，落门禁时 A 集必须双扫注解**与**字符串用法 |
| MA-025 | P2 | fixed（读面判据） | consumer-mp `pages/balance` 余额明细 | 微信支付分的 `CHARGE`（通道 WECHAT、余额前后 NULL）被列进「余额明细」并显示「余额 ¥0.00」，而同页可用余额 140 未动 ⇒ 读成「余额被扣到 0」 | Qoder R9 / 2026-11-01 | 根因＝可见性查询不按通道过滤 + `value()` 把 null 兜底成 0 |
| MA-026 | P2 | fixed（读面判据） | consumer-mp `pages/coupons` + `pages/marketing` | 过期券（`expire_at` 已过 5 天）在读面仍算「未使用/1 张可用」且可设优先使用，而 `CouponService` 用券抛 409、自动选券直接排除 ⇒ 「提示可用、结算不选」自相矛盾 | Qoder R9 / 2026-11-01 | 置过期只靠日批（最近成功 10-24 02:00），读面无 `expire_at` 兜底 |
| MA-027 | P2 | fixed（V423 + 三处默认值） | consumer-mp `pages/help` vs `pages/policy` | 客服电话两个号：帮助中心读配置 `consumer.service_phone`=400-888-0018，用户协议/隐私政策正文硬编码 4000182992（3 处）⇒ 法定联系方式披露与实际客服号不一致 | Qoder R9 / 2026-11-01 | 🔴 用户 2026-11-01 确认 **4000182992 是实号**（微信支付已认证）⇒ 改配置侧，法律文本不动 |
| MA-028 | P3 | fixed（V422 + 写入口校验） | consumer-mp `pages/points/redeem` | 3 张兑换券券名与 `min_spend_cents` 不符（满100减20 实际满50、满50减10 实际满20、满20减5 实际无门槛），页面把券名与「满 X 可用」并排显示 | Qoder R9 / 2026-11-01 | 建议以门槛为准改名 + 加「券名满N ⇔ 门槛」校验门禁 |
| MA-018 | P3 | fixed（V418 彻底清除） | admin 各页字典下拉 | 8 组字典同一 type 下两个值同名（如「已回复」「对账差异」「手工入库」），下拉出现重复项；根因是 `SysDictBootstrap` 的兼容别名 | 用户 / 2026-10-31 | 门禁 `DictLabelUniquenessIT`（白名单已清空）+ V418 + shared-dict baseline 同步 |
| MA-017 | P3 | fixed | consumer`/auth` 短信验证码（phone-verify 代码审查） | 校验是「查出未用 → save(used_at)」，并发两个请求可同时通过同一码（双花） | Qoder R7 / 2026-10-31 | 见明细 |
| MA-016 | P3 | fixed | admin `/consistency`（争议规则） | 「争议已结案但无关联订单」一律记不一致（3 条），未区分「无购买争议」是否本就允许无单 | Qoder R6 / 2026-10-31 | 见明细 |
| MA-014 | P3 | fixed | admin `/fund-bills`（账务明细） | 账期留空时后端只看**近 7 天**且页面不交代 ⇒ 库里 6 条 10 月流水全不显示，空态「暂无流水」误导为没数据 | Qoder R6 / 2026-10-31 | 见明细 |
| MA-013 | P3 | fixed | admin `/print`（打印预览） | 纸张固定 720px + 左右 40px 内边距 ⇒ 窄视口（702px）溢出、`margin:auto` 失效看着偏左 | 用户 / 2026-10-31 | 见明细 |
| MA-012 | P2 | fixed | admin `/ad-campaigns`（关键词） | 关键词为前端本页过滤（`data.items.filter`），`total` 仍取服务端 ⇒ 行数与「共 N 条」不符、跨页命中丢失（MA-007/011 同族，由新门禁扫出） | Qoder R3 门禁 / 2026-10-31 | `check:list-filter-server-side` |
| MA-011 | P2 | fixed | admin `/device-ops`（关键词） | 关键词是**前端本页过滤**（`filterByKeyword` + 页内条数顶替 total），与 MA-007 同类：命中第 2 页的事件搜不到、总数谎报 | Qoder R3 / 2026-10-31 | 同 MA-007 族 |
| MA-010 | P2 | fixed（档 A → 已加 from/to） | admin `/device-ops` 设备运维 | 列表后端写死「近 14 天」窗口（100 条事件只显 54），前端既无提示也无日期筛选 ⇒ 14 天前的事件在页面上永久不可见，而「共 54 条」看着像全量 | Qoder R3 / 2026-10-31 | 见明细 |
| MA-009 | P3 | fixed | admin `/devices/:id`（关联单据 tab） | 两张表各只取最近 8 条，段级既无总数也无「查看全部」入口（总数已取回却只用于空态判断） | Qoder R3 / 2026-10-31 | 见明细 |
| MA-008 | P2 | fixed | admin `/reports` vs `/dashboard`（同名 KPI） | 「离线设备」两处不同数（报表 5 / 工作台 3）且报表侧不标口径：报表=全量含未投放/已退役，工作台=仅 DEPLOYED（刻意设计） | Qoder R3 / 2026-10-31 | 线索 #2 转正 |
| MA-007 | P1 | fixed | admin `/sessions`（类型筛选） | 「类型」筛选是**客户端只对当前页生效**：已完成+消费 显 13 条，真值 17 条，且 `total` 被换成页内过滤后条数 ⇒ 结果不全、分页总数不可信、导出同源 | Qoder R2 / 2026-10-31 | 见明细；lessons #205 |
| MA-037 | P1 | fixed（V428，活栈实证） | admin `/warehouse-transfers` 新建调拨 | 跨仓调拨创建**必然 500**：`warehouse_transfer_line` 的检查约束 `chk_wh_transfer_loss = (received_qty + loss_qty) = quantity` 与创建期插入语义冲突——创建时服务写 `received_qty=0, loss_qty=0` 而 `quantity>0` ⇒ 约束立即违反；接口把 DB 异常直接冒成 500「系统繁忙」而非 4xx | Qoder R11 / 2026-11-02 | 证据：traceId `f46acef186cc`，`Failing row contains (5, 2, 100013, '', null, 1, 0, 0, null, null)`；库存前后一致（失败不改库存这点是对的）。修法二选一：①创建只插 `quantity`、把 loss 约束改成 `received_qty+loss_qty <= quantity` 且仅 `RECEIVED` 状态要求相等；②创建即写 `received_qty=quantity, loss_qty=0` 再在 receive 时回填真实值。需产品定 loss 口径 |
| MA-038 | P2 | fixed（创建期校验，活栈实证） | admin `/warehouse-transfers` 收货 | 调拨**收货必然 500**：`warehouse_inventory.expiry_date` 为 NOT NULL，而 `WarehouseTransferService.doReceive` 用 `new LotSpec(sku,batchNo,null,line.getExpiryDate())` 入库、调拨行常无有效期（创建接口也不校验）⇒ 收货时 500「系统繁忙」 | Qoder R11 / 2026-11-02 | 证据 traceId `f4f7927fb786`：`null value in column "expiry_date" of relation "warehouse_inventory"`；传输单 1793586826720675318377 停在 `SHIPPED`（源仓已扣 46→45）。修法：创建校验 `expiryDate` 必填（400）或收货时从源批次继承；同时把 `DataIntegrityViolationException` 映射为 409/400 |
| MA-039 | P1 | fixed（钉测 + 活栈实证，含无活动对照腿） | 消费者 `/orders/{id}/pay` + admin 待支付「代收」 | 补扣链没有「活动价订单禁用券」闸：活动价 PENDING 单在补缴/代收时在**活动价小计上再选一张最优券**，违反 CB-082「活动优先」拍板 ⇒ 少收一张券面额 | Qoder 三端审计 / 2026-11-02 | `UnpaidOrderService:441`；主链闸 `SettlementOrderFinalizeService:84` |
| MA-040 | P2 | fixed（钉测 + 活栈实证） | 结算转 PENDING 的落库金额 | 活动单转待支付时 `clearCouponSelection` 按 `originalAmountCents`（**活动前**合计）还原应付 ⇒ PENDING `total` 虚高一个活动优惠额，风控事件与催缴短信同错；补扣时才按行金额纠回 | Qoder 三端审计（复核时新挖） / 2026-11-02 | `SettlementOrderFinalizeService:281` |
| MA-041 | P1 | fixed（活栈 UI 实证 8/8） | admin `/warehouse/fulfillment` 新建调拨弹窗 | MA-038 只把**后端**收紧成批次/有效期必填，表单根本没有有效期控件且批次标注「可空」⇒ 运营台任何填写组合都 400，故障从「收货 500」前移成「创建 400」，写路径整条断 | Qoder 三端审计 轨 C / 2026-11-02 | `WarehouseTransferDialogs.vue` + `useWarehouseTransfers.ts`；回归脚本 `scripts/verify-warehouse-transfer-form.mjs` |
| MA-042 | P1 | fixed（脚本级） | `scripts/cleanup-test-data.ps1` | 仍 DELETE 两张 V431 已 DROP 的表（`revenue_share_detail`/`promotion_device`），单事务 `ON_ERROR_STOP=1` ⇒ 首条即 `relation does not exist`，四份 UAT 跑批文档依赖的清库链必失败 | Qoder 三端审计 轨 B / 2026-11-02 | AU-186/FS-15 同型第三次 |
| MA-043 | P2 | fixed（钉测 3 例 + 活栈实证） | 争议确认改单重算 | `applyItemsToOrder` 按**当前**活动重定价所有行，`recalculatePayableAfterLineChange` 又照折旧券 ⇒ 券单在新配活动期间被双折；且活动过期时旧行会丢活动价、本单还把自己算进 `user_limit` | Qoder 三端审计 轨 A1 / 2026-11-02 | 拍板：成交即定价（沿用原单活动决策） |
| MA-044 | P2 | fixed（钉测 + 真库 IT） | 活动限购 `user_limit`/`totalOrderLimit` | check-then-act 无锁：两柜并发结算可双吃活动价（`findByIdForUpdate` 早已存在但定价链没人调） | Qoder 三端审计 轨 A1 / 2026-11-02 | `PromotionPricingService.resolveUnitPriceForOrder` |
| MA-045 | P2 | fixed（钉测 + 活栈实证） | 按行部分退款重试 | 渠道退款成功、本地 prepare/finalize 失败后，同参重试命中 COMPLETED 幂等键被直接 409 ⇒ 本地 total/行/status 永远补不上（远端钱已退） | Qoder 三端审计 轨 A2 / 2026-11-02 | `[LOCAL_PREPARED]` 标记与 prepare 同事务 |
| MA-046 | P2 | fixed（单测；启用当天看日志） | `profit-sharing-retry` 调度器 | 调度器方法自带 `@Transactional`，把 `submitSplit` 的 B2 三段式 HTTP 又包回 DB 事务；且逐行无 catch ⇒ 一条坏行抛异常整批回滚、后面的失败分账永不重试（当前分账休眠） | Qoder 三端审计 轨 A2 / 2026-11-02 | 报告原例「receiver 缺失」经复核不成立（`recordSplit` 已落 LEDGER_ONLY） |
| MA-047 | P2 | fixed（钉测 + 活栈实证） | `/api/v2/payment/payscore/notify` | 支付分回调漏在 `WebConfig` 免登录白名单外（wechat/alipay 回调都在）⇒ 微信回调必 401，`DONE` 无法把 PENDING 自愈为 PAID，欠款闸误伤正常用户 | Qoder 三端审计 轨 A2 / 2026-11-02 | 活栈实测：修后 400（缺头），对照 `/api/v2/orders` 仍 401 |
| MA-048 | P2 | fixed（runbook 项，非代码） | 部署前置 / V431 | V431 的逐表 0 行守卫是**环境依赖**的：V222 曾向 `revenue_share_detail` 补最多 5 行演示数据，从未清库的存量库会在生产部署时 Flyway fail-loud 阻断启动 | Qoder 三端审计 轨 B / 2026-11-02 | 两库实测已越过 V434/V433 ⇒ 只对将来的新生产库生效 |
| MA-049 | P3 | fixed（钉测） | 部分退优惠拆解 | 只等比缩会员留档、活动留档不缩 ⇒ 部分退后「商品合计 − 各档 ≠ 实付」展示对不平 | Qoder 三端审计 / 2026-11-02 | 写侧与预估侧同步 |
| MA-050 | P3 | fixed（钉测） | 争议重算会员留档 | `memberDisc = min(member, subtotal−coupon)` 在 >50% 会员折扣档把留档夹小，写坏 `gross−member−activity−coupon=total` | Qoder 三端审计 / 2026-11-02 | 留档列不进应付 |
| MA-051 | P3 | fixed（钉测） | 读面「原价/优惠」 | `OrderViewAssembler.originalAmountCents` 兜底只加 coupon+member，漏 activity ⇒ 活动单「原价」少一个活动优惠额；admin 两处优惠汇总同样漏（列表 + 设备关联单据） | Qoder 三端审计 / 2026-11-02 | — |
| MA-052 | P3 | fixed（钉测） | 券全额抵扣的 0 元单 | `chargeOrder` 在 `total<=0` 直接 return，既不完结也不取消支付分开门单 ⇒ 远端留一张永不结算的 CREATED/DOING 服务单 | Qoder 三端审计 / 2026-11-02 | 取消失败落 `CANCEL_FAILED` 供对账 |
| MA-053 | P3 | fixed（钉测） | 锁包装器异常出口 | 几十个 `runWith*Lock` 用 `catch (Exception) → ResponseStatusException(500)`，把 `DataIntegrityViolation` 从全局 409 通道截胡成 500（现实可触发=跨商户并发同 requestNo 提现） | Qoder 三端审计 / 2026-11-02 | 改为按 cause 链还原 409，不逐个改 wrapper |
| MA-054 | P3 | fixed | 运营「刷新分账」 | `refreshSplitStatus` 带 `@Transactional`，在事务（含行锁）内做微信查单 GET | Qoder 三端审计 / 2026-11-02 | HTTP 出事务、落库短事务 |
| MA-055 | P3 | fixed | admin `/stock-health` | 注释写「警示只用色条不改底色」，但 `.kpi-tile.warn` 黄底规则还在（脚本改注释漏同步，本批唯一实锤） | Qoder 三端审计 轨 C / 2026-11-02 | — |
| MA-056 | P3 | fixed | admin `/dashboard` | quick-row/quick-tile/page-pager 等约 70 行死 CSS（模板早已换成 zone-* 家族） | Qoder 三端审计 轨 C / 2026-11-02 | — |
| MA-057 | P3 | fixed | admin `/devices/:id` + `/devices` | 设备 KPI 数值仍是 `display-md`(22px)/600，未跟规范 24px·700 | Qoder 三端审计 轨 C / 2026-11-02 | — |
| MA-058 | P3 | fixed（活栈 UI 实证） | admin `/warehouse/fulfillment` 新建调拨弹窗 | 一行一字段，违反 `form-grid` 两列拼排规范（采购/实体弹窗都是两列） | Qoder 三端审计 轨 C / 2026-11-02 | 随 MA-041 同批改；同一脚本 A2 判据验证 |
| MA-059 | P3 | fixed | merchant-mp `pages/self-replenish` | `.input` 三套互斥规则并存（80/88/88 + 8rpx/20rpx/token 圆角），前两套是死 CSS | Qoder 三端审计 轨 E / 2026-11-02 | 产物级复验：只剩一套 |
| MA-060 | P3 | fixed | merchant-mp `pages/device-detail` + `pages/mine` | 表单输入统一批（88rpx + `--radius-control` + `#f1f5f9`）漏了这两页，仍是 80rpx/8px/`--page-bg` | Qoder 三端审计 轨 E / 2026-11-02 | 产物级复验：0 处 80rpx |
| MA-061 | P3 | fixed | shared-uni `theme.css` | `ui-btn*`/`ui-thumb*`/`ui-row`/`ui-num`/`ui-caption`/`ui-divider`/`ui-empty`/`ui-group-title`/`ui-section-title`/`app-mono`/`app-icon--sm|md` 全仓零引用（各页自己复制度量 ⇒ 漂移源） | Qoder 三端审计 轨 E / 2026-11-02 | 删前逐一交叉核对动态类名形态 |
| MA-062 | P3 | fixed | shared-uni `empty-state` | 显式传 `icon="glyph"` 且 kind 缺省时，第二个分支不放图、掉到文本分支 ⇒ 把字符串 "glyph" 当图标渲染 | Qoder 三端审计 轨 E / 2026-11-02 | — |
| MA-063 | P3 | fixed | consumer-mp + merchant-mp | `absoluteImageUrl` 两端各一份逐字相同实现（当前无漂移，但属结构性重复） | Qoder 三端审计 轨 D/E / 2026-11-02 | 收进 `shared-uni/product-image` |
| MA-064 | P3 | fixed | `docs/TROUBLESHOOTING_GUIDE.md` | 排障 SQL 仍指 `idempotency_keys`（本就拼错且 V431 已删）、`payments`/`orders`/`revenue_share_tasks` 三张不存在的表，还教人手改订单/插流水 | Qoder 三端审计 轨 B / 2026-11-02 | 同批给历史 `wipe-business.sql` 加「勿重跑」头 |
| MA-065 | P3 | fixed（钉测 + 活栈实证） | 支付/支付分回调 | 白名单落地后实测：缺 `Wechatpay-Timestamp` 等请求头冒 **500**（全局只映射了缺参数、没映射缺请求头）⇒ 渠道探测刷 ERROR 日志 | Qoder 活栈复验 / 2026-11-02 | 改 400，`GlobalExceptionHandlerTest` 8 例 |
| MA-066 | P2 | fixed（钉测 4 例 + 活栈实证） | 争议确认/结算的欠款转待支付链 | 余额不足被吞掉转 PENDING 后，事务早被标 rollback-only ⇒ 提交抛 `UnexpectedRollbackException` 500，订单/工单/风控整链回滚（编程式 `TransactionTemplate` 无 noRollbackFor + `chargeOrder` 只放行 `BalanceInsufficientException`） | Qoder 活栈资金链复现 / 2026-11-02 | 账本收下该 412、出锁出事务后再抛并折成业务信号；同型第三例（P1-1/BUG-007） |
| MA-067 | P2 | fixed（钉测 1 例 + 活栈实证） | 结算「待支付不占券」落库 | `clearCouponSelection` 把 couponId 置 null，但订单此时已 insert ⇒ `save` 走 MP `updateById` **跳过 null**，库里仍留 coupon_id 而 `user_coupon` 仍 UNUSED（券没核销却挂在单上）；后续按 `order.getCouponId()` 重算的链路会对没收的券再折一次 | Qoder 活栈资金链复现 / 2026-11-02 | 新增显式 UPDATE `clearOrderCouponSelection` + `markPendingAndDropCoupon` 两支都走；e2e 腿 2 钉 PENDING 行 coupon_id=NULL |
| MA-148 | P3 | fixed（钉测 1 例 + 活栈实证） | 参数配置写侧留痕 | 审计总开关 `ops.config.audit.enabled=false`（dev 实测就是 false）时只有 `FUND_GUARDED_KEYS` 强制留痕；而「开关即资金动作」的**布尔键进不了那个集合**（`validateFundKeyValue` 只吃整数，写 `"true"` 当场 400）⇒ 谁把争议自动免单打开了，历史与审计双零 | Qoder 旋钮落地时自查 / 2026-11-03 | 新增 `AUDIT_FORCED_SWITCH_KEYS`（只管留痕、不管值校验），`recordChangeIfEnabled` 一并放行 |
| MA-149 | P2 | fixed（收窄两处注解；条码查询保留 OR） | `POST/PUT /ops/admin/skus`（建/改商品） | 注解 `OR{ops:sku:edit, ops:sku:import}`（AdminDashboardController.java:517/:527）与服务层单码 `ops:sku:edit`（OpsCatalogAdminService.java:115/:140）双轨：`ops:sku:import` 是 V106 已授角色的**真码**，只授「导入商品」的运营过注解门后建/改商品恒 403，只能靠 `ops:*` 通配绕过（MA-105 同族，但那条的 `ops:finance:view` 分支更少被授） | Qoder 批次A/B 复核时挖出 / 2026-11-03 | 新增 |
| MA-150 | P3 | fixed（批次 U：A 档归因落地，`user_id`+`position=BANNER`+按人去重；残余刷量倍率转 MA-154） | 广告打点回写无归属主体 | `POST /api/v2/devices/{deviceId}/ad-play`（`DeviceController#adPlay`）既不取登录主体、服务层 `recordPlayEvent` 也不校验调用者能否写这台柜机；`ad_play_event`（V191）没有 user 列，去重键是 `(device, campaign, asset, type)` ⇒ 换 deviceId 即绕开 60s 窗口，事后也查不出这批曝光来自谁 | 权限矩阵规则 2 首跑 / 2026-11-04 | **口径订正（用户 2026-11-04）**：我们是**收益侧**——接腾讯广告做流量主赚钱，自有活动位放自己的活动，不是花钱投放；曝光面 = 首页 / 开门前 / 关门后（所以「绑会话才计数」的方案作废）。现无资金路径（实测：`ad_play_event`/`AdPlayEvent` 只被 `DeviceController`/`DeviceInternalController`/`MarketingController`/`AdCampaignService` 与 ROI 报表读，未进分账/费用台账/结算/佣金任何一处）⇒ 危害目前限于内部决策报表失真；接流量主后结算以腾讯后台为准，自刷反而踩对方反作弊，属于「绝不能自动补量」的合规问题而不是配额问题。待拍板的最小动作＝归因（加可空 `user_id` + 去重键含 user + 报表显式列「人均/单用户最大次数」），**不设配额阈值**（当前无真实流量分布，阈值只能是猜的死旋钮） |
| MA-151 | P3 | fixed（批次 S：三列 + 三位置全打点 + 9 例钉测） | 开门前 / 关门后弹窗位完全无打点 | `MarketingController` 只有 `/ads/{campaignId}/events`（banner 组件在用），而 CB-082 的两个弹窗位（`POPUP_BEFORE_OPEN` 首页、`POPUP_AFTER_CLOSE` 结果页）从展示到点击一次都不上报 ⇒ 「这个活动位有多少人看过/点过」在弹窗位上是**空数据**；另外小程序主体此前被伪装成柜机号写入 `device_id`（`MP-U{userId}`），去重键也是设备维度 ⇒ 换 deviceId 就绕过 60s 窗口 | Qoder 批次 S / 2026-11-04 | 「多少人享受活动」不在本行——权威口径是 `cabinet_order.promotion_id + activity_discount_cents`（本批未动） |
| MA-152 | P2 | fixed（批次 T：V440 放开两列 + 反向 CHECK IT） | 批次 S 的弹窗位打点**在真库 100% 插入失败**，而前端把它降成一条 console 噪音 | `ad_play_event`（V191）的 `campaign_id BIGINT NOT NULL` 与 `device_id VARCHAR(64) NOT NULL` 从没被放宽，而批次 S 的弹窗事件按设计**只有** `activity_id`（campaign_id/device_id 皆 null）⇒ 每一次 `POST /api/v2/marketing/placement-events` 都在 DB 层炸 `NotNullViolation`；MP 侧 `.catch(e => console.warn(...))` 把它吞成一条日志 ⇒ 真机上看不到任何异常，弹窗位仍是零数据，只是原因从「没上报」变成「上报必失败」。9 例单测全绿（mapper 是 mock，MyBatis-Plus 生成的 INSERT 从未被执行） | 批次 T 的 `PlacementEffectSqlIT` 首跑（2026-11-04） | 与 MA-151 同族但判据不同：那条是「代码不报」，这条是「报了也进不了库」。修法=`V440` 放开两列 NOT NULL，并补 `ck_ad_play_subject`（campaign_id 与 activity_id 至少一个）兜住底线，配一条**反向** IT 钉「两主体全空的行必须被拒」 |
| MA-153 | P2 | fixed（编码还原由并发会话 `569ac0a6` 落仓；本批补**产物侧哨兵** + 批次 T 形状 regen） | regen 把 `openapi.ts` 里 460 个中文写成双重编码乱码，本地门禁全绿、CI 独红 | 批次 S 的 live regen 落盘的产物里所有 springdoc 中文描述变成「UTF-8 字节按 latin1 解码后再存 UTF-8」形态（`点位费用配置` ⇒ `ç¹ä½Mè´¹…`，`Buffer.from(x,'latin1').toString('utf8')` 可逐字节还原）；类型名与结构全是 ASCII ⇒ **形状门禁与结构校验都看不见**，只有 CI 起 HEAD 的 jar 抽真 spec 做 `git diff` 才红（`build` job:41761621025）。批次 S 的**形状**其实是对的：按现抓 spec 重打后「删除行去掉注释 = 0 行」 | Qoder 批次 T 归因 / 2026-11-04 | 取 spec 的那一步为何被码页污染没能复现（`.tmp` 里现存的 spec 全部干净），所以补的是**产物侧哨兵**而不是链路修法：`check-openapi-types.mjs` 现在对 `openapi.ts` + 8 个别名文件跑 `[\u00c2-\u00f3][\u0080-\u00bf]` 判定，命中即 exit 1；`check-openapi-types.test.mjs` 9 向钉测（含「正常中文注释不得误报」「缺失仍要红」「沙箱不碰真实树」）。peer 同期在 `gen-openapi-types.mjs` 加了落盘前防线，两处不重复：一个拦「写坏」，一个拦「已坏的推上去」 |
| MA-154 | P3 | fixed（IDOR 轴收口：9 条钉双向用例 + 2 条定性） | 归属校验普遍**没有「换别人的 id 必须失败」的用例**；ad-play 的 `{deviceId}` 与调用者仍无归属关系 | 逐条核 13 条带路径 id 的 self-service 写端点（权限矩阵基线 37 条里的子集）：12 条服务层确有归属闸（订单支付/退款/发票、充值取消、会话取消/购物车/创建、通知已读、活动领券、报修），但只有 `POST /payment/recharge/{orderId}/cancel` 有一条 `cancelRecharge_wrongUser_forbidden`（`PaymentServiceTest.java:86-92`）真正钉住「非本人 403」（全仓同类用例共 3 条，另两条 `CouponServiceTest.java:317 useCoupon_shouldThrow_whenWrongUser`、`FileAttachmentOperatorReadTest.java:103 otherUser_cannotReadForeignFile` 覆盖的是 body 里的券号与附件读面，不在本轮 13 条内）；其余 11 条要么只有「记录不存在/锁忙」用例（不等价），要么完全无测试（`sessions/{id}/cart`、`sessions/{id}/demo-close` 零命中）。⇒ 这些闸**现在是对的，但改一行就能悄悄失效**。另外 `POST /devices/{deviceId}/ad-play` 归因已补（MA-150），残余是：`deviceScope=ALL` 的计划对 deviceId 完全不校验（该行为被 `AdCampaignServiceTest#recordPlayEvent_allScopeAcceptsAnyDevice` 当契约钉住）、`assetId` 不校验是否属于该 campaign ⇒ 单人每 60s 窗口可产生的行数 ≈ RUNNING 计划数 × 存在素材数 × 3，且每行可挂不同柜机号；只失真报表，不动钱 | Qoder IDOR 轴第一轮（子代理取证 + 我逐行复核）/ 2026-11-04 | 补测口径：每条都要「第二个用户重放第一个用户的 id ⇒ 403/404」+「本人仍成功」两向，只断言前者会漏「整块闸坏掉」的假绿。**已钉（批次 U 续，7 条 / 11 例）**：`sessions/{id}/cancel`（他人 403 且零写入）、`sessions/{id}/demo-close`（他人 404 而非 403，403 等于告诉探测者会话号存在）、`sessions/{id}/cart`（他人 403 于任何 item 写入之前）、`member/notifications/{id}/read`（他人 403 且不先把 readAt 写上），各带本人正向对照。本笔再补三条**钱路**：`orders/{id}/invoice`（他人 403 且对开票表零交互，本人用 409 状态门证明不是归属门）、`orders/{id}/refund`（他人 404 而非 403，且不触发 `waiveAndRefund`）、`orders/{id}/pay`（他人 404 且不读明细行、不 save 订单）⇒ `SessionOwnershipGuardTest` 5 例 + `NotificationServiceTest` 2 例 + `InvoiceConcurrencyTest` 2 例 + `DisputeOrderRefundTest` 2 例 + `UnpaidOrderConcurrencyTest` 2 例。**本笔再补 2 条 / 5 例**：`marketing/campaigns/{id}/claim`——这条口没有可伪造的路径主体，风险形态是「额度算错人」，所以钉的是「调用者已达限领 ⇒ 409 且 `issueToUser` 一次都不调」+「换一个人额度干净 ⇒ 能领且**只发给自己**」（`ConsumerMarketingConcurrencyTest` 由 1 例增至 3 例）；`POST /sessions` 的 `idempotencyKey`——越权面藏在 body 的键里，`SessionIdempotentReplayTest` 3 例分别钉「他人键重放 ⇒ 409 且**不抢开门设备锁**、不落新会话」「本人换柜机重放 ⇒ 同样 409（否则一次重试就能把会话挪到别的柜开门）」「本人同柜重放 ⇒ 原样返回既有会话」。**两条定性**：`payment/recharge/prepay` 主体只从登录态取、请求里没有可重放的对象 id ⇒ **无 IDOR 面**；`devices/{id}/fault-report` 归属正确（工单记调用者），缺的是**频率限制**（每次成功都推一条 HIGH 运营异常），那不属于本行，另开 MA-158。ad-play 的 deviceId 归属要不要收成「调用者近期开过这台柜」属产品决定，先不动 |
| MA-158 | P3 | fixed（档①：按用户小时窗口限流已落，闸在抢锁之前） | `POST /api/v2/devices/{deviceId}/fault-report` 任何登录用户可对任意柜机反复报修 | 主体取自登录态、工单也记调用者（`DeviceFaultReportService:123`），所以**不是 IDOR**；缺的是限流：服务层只有防并发锁（`:111` 调用、`:155-159` 实现）。⚠️ **原判已订正（2026-11-04 复核）**：「每次成功都会推一条 `DEVICE_FAULT/HIGH` 异常 ⇒ 可刷运营告警」**不成立**——`OpsExceptionService.report` 的 dedupKey = `类型:第一个非空(sessionId,orderId,deviceId,userId)`（`OpsExceptionService:81`）= `DEVICE_FAULT:{deviceId}`，命中 `status ∈ {OPEN, PROCESSING}` 就直接返回既有异常（`:83`、`:44`）⇒ 同柜机未结案期间的重复报修**不产生新告警**。真实剩余面＝每次成功仍往 `device_fault_report` 多插一行，而该表全仓**无读面**（只有这条 POST 写入，`docs/archive/EMPTY_TABLES_DISPOSITION_2026-11-02.md` §3.3）⇒ 刷的是行数。同族对照：`claim`/`pay` 都有 `ApiRateLimitService.assert*` 门（`ConsumerMarketingService:262`、`UnpaidOrderService:221`），这条口原本没有 | Qoder IDOR 轴第二批附带 / 2026-11-04 | 落地＝复用既有的 Redis 小时窗口：`ApiRateLimitService.assertFaultReportAllowed(userId)`（`ApiRateLimitService:76`）在 `DeviceFaultReportService:109` 调用，**放在抢锁之前** ⇒ 被拒的重复上报既不占 (user,device) 锁、也不落行。阈值 `maxFaultReportsPerHour` 默认 **10**（env `RATE_LIMIT_FAULT_REPORTS_PER_HOUR`，`RATE_LIMIT_ENABLED=false` 仍可整体关掉），与非正数即回落到默认的钳位先例一致。**刻意不做设备维度计数器**（否掉原候选的 `(userId, deviceId)` 形态）：同一台真坏的柜机应允许多名消费者各报一次，共用设备计数器会把后来者误拦——这条判据写进了 `RateLimitProperties` 的类注释防顺手对齐。**档②「同一未结案工单幂等合并」＝不需要（2026-11-04 复核后撤下）**：它的目标（重复报修别刷告警）已由 `OpsExceptionService` 的 OPEN/PROCESSING 去重覆盖，剩下的「行级幂等」只省一张**无读面**表的行数，等于给没人读的表造机件 ⇒ 不做；将来若真开「我的报修」读面、`reportId` 有了消费方，再按 `(user, device, issueType)` 窗口合并。钉测：`ApiRateLimitServiceTest` 7→9（键名钉 `aicabinet:rate:fault_report:{userId}`、超限 429 且不回写计数）、`DeviceFaultReportConcurrencyTest` 1→3（超限 ⇒ 429 且 never tryLock / never save / never 推告警；正向对照 ⇒ 未超限照常落单并释放锁，同时证明「闸被删掉」会因未消费的桩与 verify 立刻红）、`RateLimitPropertiesBindingTest` 四向补新键。**隔离栈活栈复验（2026-11-06，9/9 通过）**：干净 worktree(HEAD) 构建 jar + 临时 PG/Redis + 18100（不碰 18080/共享库/共享 Redis）实测——前 10 次 200、第 11 次 429、`device_fault_report` 只多 10 行、`ops_exception` 只多 1 条（告警去重同时也被实测坐实） |

| MA-068 | P2 | fixed（钉测 1 例） | merchant-mp `POST /merchant/devices/{id}/stocktake-evidence` | 盘点凭证上传缺设备归属校验（同 Controller 全部设备写端点都过 requireDevicePack，唯独上传漏）⇒ 商户 A 可对商户 B 柜机挂任意照片/灌图，盘点凭证链可跨租户污染 | ZCode R12批1 / 2026-11-02 | rounds/R12-write-surface.md |
| MA-069 | P2 | fixed（限幅单源+门禁） | `POST/PATCH /ops/admin/line-managers` 佣金参数 | 线长佣金 rateBps/fixedCents 裸 Map 无界直落（负数/50000bps=GMV5倍佣金都存得进），LineCommissionJob 按日真实入钱包 ⇒ 持续性资金乘数无范围校验；对照 WalletAdjustRequest ±1亿分先例 | ZCode R12批1 / 2026-11-02 | rounds/R12-write-surface.md |
| MA-070 | P2 | fixed（档 A：服务层按注解放宽） | admin `/org-sites` 组织与点位 | 权限码双轨：Controller 注解 ops:org:*、服务层强制 ops:device:*（AND），唯 DELETE 是 OR ⇒ 只授 ops:org:* 的角色「页面 403、增改 403、删除却放行」，删比改松方向反常 | ZCode R12批1 / 2026-11-02 | rounds/R12-write-surface.md |
| MA-071 | P3 | fixed（三处去重幂等接受） | OpsRbacService 三个分配端点 | 整删整插 body 裸 List 无去重，重复 ID 触发复合主键 DuplicateKey→500（应 200 去重或 400）；roles/{id}/permissions、users/{id}/roles、users/{id}/merchants 三处 | ZCode R12批1 / 2026-11-02 | |
| MA-072 | P3 | fixed（改密 + 2FA 开关三处留痕） | 运营改密/2FA 关闭 | PUT /rbac/me/password、two-factor/confirm、/disable 零审计留痕——同 Controller 其它 14 处 RBAC 写全留痕（CB-021），账号接管链关键事件审计页不可见；商户端改密反而有 PASSWORD_CHANGE | ZCode R12批1 / 2026-11-02 | |
| MA-073 | P3 | fixed（商户/线长提现申请留痕；系统重试仍记为系统） | 提现「申请」动作（商户+线长） | review/payout/cancel 三兄弟全有 MERCHANT_WITHDRAW_* 审计，唯独 APPLY 无；运营代提在低于阈值自动打款分支下操作者三处不可归因（线长侧 submitter 恒 null） | ZCode R12批1 / 2026-11-02 | |
| MA-074 | P3 | fixed（钉测 2 例，幂等命中不留痕） | `POST /ops/admin/staff-wallets/{id}/payout` | 补货员钱包打款标记（资金出账销账动作）无操作者审计；同族 LINE_MANAGER_ADJUST/MERCHANT_WITHDRAW_PAYOUT 均有 | ZCode R12批1 / 2026-11-02 | |
| MA-075 | P3 | fixed（快照留痕） | `PATCH /ops/admin/line-managers/{id}` | userId 换绑/改名/改手机不进 LINE_MANAGER_UPDATE 审计（只有佣金/状态变化才记）；userId 是 CB-066 实名守卫锚点，longVal 不校验用户存在可绑到不存在/他人 ID | ZCode R12批1 / 2026-11-02 | |
| MA-076 | P3 | fixed（税务资料 + 补货配置均留痕） | 商户补货配置 + 开票税务资料 | PUT /merchant/ops-config（CompetitiveGapService:301）与 PUT /merchant/tax-profile（InvoiceService:174）两处配置类写无审计；税务资料含银行账号。补货配置收口：`MERCHANT_OPS_CONFIG_SAVE`（阈值/模式/开关全量快照）+ 商户门户透传 userId + verify 钉测 | ZCode R12批1 / 2026-11-02 | |
| MA-077 | P3 | fixed（白名单 400） | OpsPayoutAccountController 收款账户 | ownerType 无白名单：未知值落到 else 分支 `ops:finance:view`（只读权限可写）且垃圾值原样入库；无资金影响（提现链只认 LINE_MANAGER/MERCHANT） | ZCode R12批1 / 2026-11-02 | |
| MA-078 | P3 | fixed（status 白名单 ACTIVE/INACTIVE） | `POST /ops/admin/merchants` | merchant.status 自由字符串直落：无白名单（"OPEN" 等静默生效使商户从 ACTIVE 过滤面消失）、超 16 字符触发 PG 22001→500 而非 400 | ZCode R12批1 / 2026-11-02 | |
| MA-079 | P3 | fixed（内置类型 409 禁删） | `DELETE /ops/admin/dicts/types/{dictType}` | 可硬删代码内置字典类型（ORG_NODE_TYPE 等白名单权威来源），删除后 resolveNodeType fail-open 放行任意值；fail-open 本身是 javadoc 钉的设计，缺的是内置类型删除门槛 | ZCode R12批1 / 2026-11-02 | |
| MA-080 | P3 | fixed（父级存在 + 祖先环检测） | `PUT /ops/admin/org/nodes` | 组织节点 upsert 只拦「上级是自己」，不查父级存在性也不查祖先环（parent_id 无 FK，对照 DepartmentService 有完整防护）⇒ 环中节点双双缺席 roots，整棵子树从 /org/tree 静默消失 | ZCode R12批1 / 2026-11-02 | |
| MA-081 | P3 | 复核不成立（撤账，见文末批次A/B收口节） | `POST /account/bind-openid`（mock-only） | 重复绑定他人已占 openId 撞 uk_user_wx_open_id 唯一索引→500 而非 409；生产 403 门禁在，仅 mock 环境报错语义问题 | ZCode R12批1 / 2026-11-02 | |

| MA-082 | P3 | fixed（券/活动/展示位/素材四服务留痕） | 营销域运营写面（券模板/发券/活动上下架/展示位/素材 5 服务 15 端点） | 审计留痕整体缺失（零处 appendLog），同域兄弟 AdCampaignService 四处全有 AD_CAMPAIGN_* 审计 ⇒ 券面值改动/活动上下架/素材删除在 /audit 页不可查 | ZCode R12批2 / 2026-11-03 | rounds/R12-write-surface.md |
| MA-083 | P3 | fixed（DTO 约束 + Validator 钉测） | `POST /coupons/batch-issue` + `/issue` | DTO 零约束：userIds=null → NPE 500（应 400）；userIds 无上限（万级元素长事务持 coupon_def 行锁）；对照充值 DTO 有完整 @Min/@Size | ZCode R12批2 / 2026-11-03 | |
| MA-084 | P3 | fixed（status 白名单） | `PUT /ops/admin/ad/assets/{id}` | 素材 status 自由串直落（MA-078 同构）：垃圾值静默从全部 ACTIVE 过滤面消失、超 16 字符 22001→500 | ZCode R12批2 / 2026-11-03 | |
| MA-085 | P3 | fixed（闭集+钉测 7 例） | `POST/PUT /ops/promotions` | activityType 无白名单（垃圾类型经 launch 直接 ACTIVE 进消费端可见列表，非 SKU 类型跳过全部校验）；budgetCents 负数直落使预算守卫 fail-open（`budget>0 &&` 守卫），与 user_limit「0/负=不限」钉测口径不一致 | ZCode R12批2 / 2026-11-03 | |
| MA-086 | P3 | fixed（时间窗倒挂 400，对齐 Promotion） | `POST/PUT /ops/admin/ad/campaigns` | 投放计划时间窗倒挂不拦（startAt>endAt 静默接受→计划永不生效、轮播静默空转）；同域 Promotion 面有拦，兄弟端点不一致 | ZCode R12批2 / 2026-11-03 | |
| MA-087 | P3 | fixed（@Size 补齐，先例 FileDisputeRequest） | 营销域字符串 DTO | couponName/campaignName/mediaTitle/idempotencyKey 缺 @Size，超长撞列宽 22001→500（本仓已有 FileDisputeRequest @Size(256) 等成熟先例，属漏网） | ZCode R12批2 / 2026-11-03 | |
| MA-088 | P3 | fixed（拒入账+告警，双例钉测） | `POST /api/v2/payment/wechat/refund-notify` | refund_id 缺失时幂等键塌缩为全局字面量 `channel-refund-sync:null` 且不含 orderId ⇒ 理论上不同订单第二笔退款扣余额被静默吞掉而 refunded_cents 照常推进（幽灵余额窗口）；微信 v3 实际必带该字段，防御性加固 | ZCode R12批2 / 2026-11-03 | |
| MA-089 | P3 | fixed（去 DTO @Max） | `POST /api/v2/account/balance-refunds` | DTO @Max(500_000) 硬编码与服务端可配置上限 BALANCE_REFUND_MAX_CENTS 口径不一致——配置只能收紧不能放宽；对照充值 DTO 无 @Max 全由 DC-6 裁决，两 DTO 风格矛盾 | ZCode R12批2 / 2026-11-03 | |

| MA-090 | P2 | fixed（钉测 7 例） | `PUT /ops/admin/machine-payee-bills/config/{deviceId}` | 机器账单分成比例 shareBps 无界直落（>10000 可生成超 GMV 五倍的分成账单且每账期持续生效）；同仓三处先例都有闸（SiteRentSplit 400 / FundBill 钉测 / allocate 钳位），与 MA-069（线长佣金）完全同构；次要：enabled 无 0/1 约束（垃圾值使该柜从出账面消失）、payeeName null→500 | ZCode R12批3 / 2026-11-03 | rounds/R12-write-surface.md |
| MA-091 | P3 | fixed（机器账单结清补归因；费用台账/重跑此前已接） | 商户费用台账结清 / 机器账单结清 / 按日重跑日扣 | 三处资金处置动作零操作者归因（连 operatorId 参数都没有；rerun-daily-fees 是批量真扣钱包 WalletEngine.debitIfAbsentAllowNegative）；MA-074 同类 | ZCode R12批3 / 2026-11-03 | |
| MA-092 | P3 | fixed（开票/驳回/机器账单/对账重跑全留痕） | 发票开具/驳回、机器账单出账、对账重跑 | 财务面 5 写端点无 /audit 审计（对照 SiteRentBill/DeviceDataFeeBill 全有 appendLog）；ReconciliationService.runDaily 的 operatorId 传而不用，重跑删旧重建无痕。收口：`RECONCILIATION_RUN`（date/channel/rebuilt/diff/status）+ verify 钉测 | ZCode R12批3 / 2026-11-03 | |
| MA-093 | P3 | fixed（充值正数闸 + 零落账钉测） | `POST /ops/admin/platform-fund/accounts/{id}/recharge` | 负数「充值」直落：以 TYPE_RECHARGE 语义落负数出账流水扣余额，绕过 adjust 的必填原因口径（V341 三闸类型语义失真）；Controller 用 Map 手工取参，字符串金额 ClassCastException→500 | ZCode R12批3 / 2026-11-03 | |
| MA-094 | P3 | fixed（非法账期 400 + 未来账期守卫） | `POST /ops/admin/machine-payee-bills/generate` | billMonth 裸 YearMonth.parse：非法账期 DateTimeParseException→500（同域 SiteRentBill/DeviceDataFeeBill 都走 FeeBillMonthResolver 400）；顺带无未来账期守卫 | ZCode R12批3 / 2026-11-03 | |
| MA-095 | P3 | fixed（区间/倍率/折扣/状态写侧闸） | `POST/PUT /ops/admin/growth/member-levels` | 会员等级规则零入参校验：区间倒挂 min>max 恒 false=静默死档、负 pointsRate 该档返积分恒 0、status 自由串静默失效；读侧 priceDiscountPct 有钳制（≤90）故无资金直损，写侧应对齐口径 | ZCode R12批3 / 2026-11-03 | |
| MA-096 | P3 | fixed（写侧闸 + 七分支钉测） | `PUT /ops/admin/growth/points-redeem` | 兑换商品 pointsCost 负数直落=持续性积分铸造参数（消费端 redeem 负 cost 使可用积分倒增）；0=免费兑；couponDefId 可 null/不存在（带病上架每次兑换必失败）；与 MA-069/MA-085 同类 | ZCode R12批3 / 2026-11-03 | |
| MA-097 | P3 | fixed（解除补记 BLACKLIST_REMOVE） | `DELETE /ops/admin/risk/blacklist/{userId}` | 黑名单解除零留痕（add 有 BLACKLIST_ADD 事件含 by，remove 完全无痕迹）——被收买账号可无声解除作弊者；一行改动级 | ZCode R12批3 / 2026-11-03 | |
| MA-098 | P3 | fixed（增长域 8 写端点全留痕） | 增长域运营写（MemberLevelAdmin/PointsRedeem/UserRecall/Notification/SkuDelistReview 6 服务 9 端点） | 审计整体缺失（grep 零 appendLog），同批 OpsRisk/DeviceOps/AdCampaign/MemberFinance 全有——MA-082 同构；等级规则叠加价格+积分双资金乘数。修法：`MEMBER_LEVEL_UPSERT/STATUS`、`POINTS_REDEEM_UPSERT/STATUS`、`SKU_DELIST_REVIEW_RUN/DECIDE`、`NOTIFY_SEND/UPDATE/DELETE` 九类 appendLog + 控制器透传 operatorId；钉测 4 处 verify | ZCode R12批3 / 2026-11-03 | |
| MA-099 | P3 | fixed（requestId 幂等键 + 同券 60s 短窗） | `POST /ops/admin/growth/user-recall` | 一键召回无顺序重放幂等：锁只防并发不防重放，双击=同批用户每人多发一张券+通知（maxIssueCount 只限总量）；对照订单积分有 existsByMemberAndSource 唯一索引幂等。收口：body 可带 requestId（Redis NX 10 分钟标记，重放 409 不再发券）；未带键退化为同券 60 秒短窗去重；body 解析错误改 400；4 条钉测 | ZCode R12批3 / 2026-11-03 | |

| MA-100 | P2 | fixed（限幅+留痕） | `PUT /ops/admin/line-routes/{routeId}/members` | 线路成员佣金参数（rateBps/perUnitCents/basis）无界零校验直落且零审计，LineCommissionJob 按 bps 计佣直接 creditIfAbsent 入补货员可提现钱包（bps=1000000=100倍GMV）；同族第三例（MA-069 线长佣金/MA-090 机器账单分成），G2-13 已给 LineManager 落了 before/after 审计先例，本端点漏网 | ZCode R12批4 / 2026-11-03 | rounds/R12-write-surface.md |
| MA-101 | P2 | fixed（409 + V435 唯一索引） | `POST /ops/admin/external-import/batches/{id}/commit` | 外部导入同渠道同账期可多批次重复 commit（只挡同批次重提交，无 channel+period 闸，V347 无部分唯一索引），月结 flowBySku 无条件 sum ⇒ 盘点/外调口径翻倍；COMMITTED 批次不可删，错数据无补救只能三倍重导 | ZCode R12批4 / 2026-11-03 | |
| MA-102 | P3 | fixed（留痕 + 调用点断言） | `POST /ops/admin/warehouse/transfers/{id}/cancel` | 调拨取消零审计零操作者（同单 create/ship/receive 三兄弟全有 WH_TRANSFER_* 审计，表亦无 cancelled_by）；状态机仅 DRAFT，改动零风险。收口：cancel 成功路径 verify 钉住 WH_TRANSFER_CANCEL/操作者/单号 | ZCode R12批4 / 2026-11-03 | |
| MA-103 | P3 | fixed（行锁读 + 真并发 IT，含反向对照） | 月结差异处置 + 效期建补货任务 | `POST /close-sheets/{id}/lines/{lineId}/disposition` 与 `POST /expiry/alerts/{taskId}/create-replenishment` 先读后写无锁无版本：并发双击可双挂索赔台账（两条 inventory_write_off）或双建路线任务；同域标准是锁+FOR UPDATE，本面漏配 | ZCode R12批4 / 2026-11-03 | |
| MA-104 | P3 | fixed（非空 + 非负写侧闸） | `PUT /ops/admin/inventory` | 直写柜机库存汇总零校验（无 @Valid，DTO 零注解）：负数 quantity 污染短缺计算、空 deviceId/skuId 造主键残行；lot 账本设备已被 sync 挡住，非账本老设备暴露 | ZCode R12批4 / 2026-11-03 | |
| MA-105 | P3 | fixed（收窄注解） | `POST /ops/admin/purchase-orders/{id}/review` | 注解 OR(edit, finance:view) 是死分支——服务端只认 ops:procurement:edit ⇒ 持 finance:view 过注解门后必 403（MA-070 双轨同族，fail-closed 无安全洞但误导权限配置者） | ZCode R12批4 / 2026-11-03 | |
| MA-106 | P3 | fixed（未知 lineId fail-closed 400） | `POST /ops/admin/warehouse/transfers/{id}/receive` | 收货登记未知/缺 lineId 的行被静默按「全部到齐」入账（reported map miss → 按发运量全额入库）——在途损耗黑洞恰是 V314 要堵的场景；应校验 lineId 全部 ∈ 本单行 | ZCode R12批4 / 2026-11-03 | |
| MA-107 | P3 | fixed（assertNotDoorCabinet + 设备存在 400） | `POST /ops/admin/slot-templates/{id}/apply/{deviceId}` | 套用模板绕过「开门柜无货道」写守卫（DeviceSlotService 同类入口都有 assertNotDoorCabinet，注释明说 fail-closed，此处漏配）；目标设备不存在时 FK 500 而非 400 | ZCode R12批4 / 2026-11-03 | |
| MA-108 | P3 | fixed（幽灵线长 400） | `POST/PUT /ops/admin/line-routes` | create 缺 routeName/managerId → PG NOT NULL 违约 500（应 400）；update 的 managerId 不校验存在性，幽灵线长进 monthlySummary 财务聚合 | ZCode R12批4 / 2026-11-03 | |
| MA-109 | P3 | fixed（binStockChange 入库方向同闸） | 「入库不落无主仓」闸门两旁路 | P2-8 治理闸只在 inbound/receivePurchaseStock/returnPurchaseStock 三处；binStockChange 原语被货位入库与调拨收货复用且不设闸，显式传无主仓照样进（缓解：ops:warehouse:edit 门内+可调拨救回） | ZCode R12批4 / 2026-11-03 | |
| MA-110 | P3 | fixed（remark 链截断到 255） | 维修工单/异常结案列宽链断裂 | repair_ticket.remark(512)/event.remark(255) 双落列，256~512 字关单必失败；resolveWithRepair 三级列宽 detail(1000)→remark(512)→event(255) 拼接后超限（MA-087 同族新点位） | ZCode R12批4 / 2026-11-03 | |
| MA-111 | P3 | fixed（改窄+留痕+注解反射钉测） | `DELETE /ops/feedback/{id}` | 用户反馈查看权限即可物理硬删且零审计（reply 反而要求严格 :reply 码；权限字典缺 delete 码）；无痕删用户输入 | ZCode R12批4 / 2026-11-03 | |
| MA-112 | P3 | fixed（marker 单源 IDEMPOTENCY_MARKER） | `POST /ops/admin/exceptions/{id}/retry` | 幂等 marker 格式错位：Controller 查英文 `idempotencyKey=`、Service 写中文「幂等键：」⇒ alreadyProcessed 恒 false，幂等承诺失效（同文件 manualResolve 用英文自洽反证非设计；下层 409 兜底故 P3）。收口：三处写入 + 控制器读取共用 `OpsExceptionService.IDEMPOTENCY_MARKER`，manualResolve 审计断言钉住 | ZCode R12批4 / 2026-11-03 | |
| MA-113 | P3 | fixed（assignee null 陷阱 + ticketIds 400） | `POST /ops/admin/repair-tickets/batch-assign` | `{"assignee": null}` 经 String.valueOf 变字面量 "null" 入库；ticketIds 非数字 NumberFormatException→500（应 400） | ZCode R12批4 / 2026-11-03 | |
| MA-114 | P3 | fixed（personOverride 60 / title 128 / remark 512 闸） | @Size 家族补点（批4b） | 外部导入 personOverride 无 @Size(列60)；维修单 title(128)/remark(512) 无 @Size——并入 MA-087/110 批次修 | ZCode R12批4 / 2026-11-03 | |

| MA-115 | P2 | fixed（钉测 2 例） | `POST /ops/admin/ota/releases` + `/{id}/unpublish` | OTA 固件发布/下架零审计零归因：operatorId 传而不用（OtaService.java:69-70 收下即弃）、表无列、连 log.info 都没有——推错固件全车队瘫痪的最高危动作出事无法回答「谁推的哪个包」；主会话复核 grep OtaService 全文 0 处留痕 | ZCode R12批5 / 2026-11-03 | rounds/R12-write-surface.md |
| MA-116 | P2 | fixed（归因+追加） | `POST /ops/admin/consistency/{recordId}/fix` | 数据一致性修复零归因 + 修复结果覆写原始不一致描述（error_message 被覆盖=「当初为什么不一致」证据被抹）；fix 链直改订单头金额/清券/触发真实退款；类内 logChange 脚手架全仓零调用（出生即死）；修错了无法追责 | ZCode R12批5 / 2026-11-03 | |
| MA-117 | P3 | fixed（五服务 + shelf 全留痕） | 将邑运营写面 ~30 端点 | 审计留痕整体缺失（Onboarding/ClassMapping/ModelSync/Gather/SkuJiangyiLink 五服务 0 appendLog；含租户级 setTenantDomain 厂商云写、识别映射对位锚改写、deleteInJiangyi 不可逆删除）；同域 JiangyiDeviceOpsService 六处范本在，借它回补。修法：`JIANGYI_CLASS_MAPPING_*`、`JIANGYI_SKU_LINK_*`、`JIANGYI_GATHER_*`、`JIANGYI_TRAINING_*`、`JIANGYI_MODEL_PREGENERATE/ACTIVATE/PUSH` + 商户采集入口透传 userId；内部接口/回调按系统 null；三处 verify 钉测 | ZCode R12批5 / 2026-11-03 | |
| MA-118 | P3 | fixed（非整数 400 + 反向锁钉测） | `POST /ops/admin/device-rental/deposits` | 原始 Map 数值参数静默吞错：monthlyRefundCents 非数字被 catch 后静默 null=「无月退」、contractYears 落默认 5——押金月退链（真扣真退商户余额）关键参数静默缩水无 400 反馈（与 MA-094 裸 parse 是同族两端，一个炸一个吞） | ZCode R12批5 / 2026-11-03 | |
| MA-119 | P3 | fixed（钉测 1 例） | 设备 MQTT/HTTP 凭据签发 | 不校验 device_info 存在性：12 位数字手滑一位即签出孤儿活跃凭据（明文 secret 回显一次）；同场景将邑入驻有现成闸（registerForDevice 防孤儿），凭据签发漏配 | ZCode R12批5 / 2026-11-03 | |
| MA-120 | P3 | fixed（NaN/Inf 丢弃 + 三读数物理区间钳制） | `POST /internal/v1/devices/{id}/heartbeat` | 心跳环境读数零界：NaN/Infinity→BigDecimal.valueOf 抛异常→心跳 500（且在 presence 更新之后）；1e8 量级直落污染环境看板；同源 signal 0-4 静默丢、OTA pct clamp 先例在，本条漏网 | ZCode R12批5 / 2026-11-03 | |
| MA-121 | P3 | fixed（register 走 registerForDevice 闸；status/source 白名单） | JiangyiInternal 遗留入口 | /onboarding/register 缺「柜机档案存在」闸（运营面 registerForDevice 有，internal 直连底层无）；/class-mappings upsert 收自由串 status/source（"active" 小写成死行）；grep 证实无代码调用方（运维脚本入口）+fleet key 保护故 P3 | ZCode R12批5 / 2026-11-03 | |
| MA-122 | P3 | fixed（create/update 字段校验 + scope/priority 白名单） | `POST/PUT /ops/announcements` | 公告 create/update 裸 Map 零校验：title>256/priority 9+字符→22001 500；targetScope 拼错（"CONSUER"）静默落库发布成三端不可见公告（MA-078/084/087 家族新点位） | ZCode R12批5 / 2026-11-03 | |
| MA-123 | P3 | fixed（三端点留痕 + 重复发布幂等） | 公告 update/publish/archive | 零操作者归因零审计（operator_id 只在 create 落库，V220 加 FK 证明留痕是既定口径）；publish 无状态机：ARCHIVED 可复活、重复发布刷新 publishAt 重排消费端 | ZCode R12批5 / 2026-11-03 | |
| MA-124 | P3 | fixed（不重放+退款回执） | `POST /ops/admin/consistency/{id}/fix` 重放 | 无 status 闸：FIXED 记录可重放，fixInventoryMismatch 用记录快照旧库存值回写覆盖当前（脏窗口）；fixPaymentAmount 重放被 M02 幂等键吞掉却回「已退多收 X 分」假成功（refundOrder 返回值未检查，javadoc 明说必须检测） | ZCode R12批5 / 2026-11-03 | |
| MA-125 | P3 | fixed（409 预检 + channel 白名单 + gray/ttl 钳制） | `POST /ops/admin/ota/releases` | 入参缺口：重复版本撞唯一索引 500 而非 409；channel 自由串拼错（"stabel"）=发布静默不可见；grayPercent>100 无钳制；presignTtlSeconds 无上界（可配一年有效预签名 URL）；降级推送设备侧有兜底判部分刻意 | ZCode R12批5 / 2026-11-03 | |

| MA-126 | P3 | fixed（@Positive 默认消息先行翻译） | 提现等全仓 `@Positive` 字段的 400 文案 | R17 活栈实测：amountCents=0/-500 都回「amountCents不能为空」——根因 `@Positive` 默认消息 "must be greater than 0"（严格大于）不匹配 ApiMessages 的 RANGE_MIN_PATTERN（只匹配 "greater than or equal to" 形式）落兜底误报；2026-10-23 生产实证修过 @Min/@Max 同款（代码注释在位），漏了 @Positive 形式，误导性完全相同 | ZCode R17批1 / 2026-11-03 | rounds/R17-runtime-flows.md |

| MA-127 | P2 | fixed（三端活动优惠行铺齐） | 活动优惠行三端铺开不齐 | activityDiscountCents 在 merchant-mp **全端 0 引用**、admin 订单明细/差额说明无活动行；admin 列表优惠列却含活动（05ec42c8）⇒ 同一活动单 consumer 详情能自证而 merchant 明细「已扣−会员≠实收」、admin 列表与自家明细对不上；MA-023/024 修复面只铺了 consumer | ZCode R16 / 2026-11-03 | rounds/R16-cross-end-static.md |
| MA-128 | P2 | fixed（已扣/实收改恒等式） | merchant-mp 订单详情「已扣/实收」 | 取 originalAmountCents：部分退后该列被重写为「剩余折后行合计」，前端再减一次 refunded ⇒ 半退单显示「实收 ¥0.00」（真实净收 ¥1.21）；且与钱包/分账基数 paidAmountCents 同单不同数（3.43 vs 2.43）；主会话已复核前端代码 | ZCode R16 / 2026-11-03 | |
| MA-129 | P2 | fixed（拍板②：剩余合计行，零后端字段） | 部分退款单 consumer 优惠拆解自证 | MA-049 把 member/activity 等比缩而 gross 不缩（V424 契约前提是优惠不缩）⇒ 半退单「合计−各档=1.22」缺口 1.75 而退款行只交代 1.21，剩 0.53（被缩掉的优惠）无行解释——MA-024 页面承诺「用户自己能算平」在所有部分退优惠单失效；需与巡检折后式一起拍板 | ZCode R16 / 2026-11-03 | |
| MA-130 | P2 | fixed（改走 restock_line_type 字典） | merchant-mp `pages/tally-records` 理货记录 | 整页裸英文：lineTypeLabel 只认 **PUT_ON**（页面发明的幽灵键，后端全仓 0 处写 PUT_ON、实际写 RESTOCK）⇒ 配货 Tab 每行 chip 显示 "RESTOCK"；taskStatus 只译 COMPLETED，PENDING/IN_PROGRESS/CANCELLED 裸码；主会话已复核 | ZCode R16 / 2026-11-03 | |
| MA-131 | P2 | fixed（VOIDED→VOID + 新字典类型 V436） | admin `DeviceRentalView` 租赁账单 | 本地 map/筛选键 **VOIDED** ≠ 后端常量 FEE_BILL_STATUS_VOID=**"VOID"** ⇒ 作废账单状态列裸码且「已作废」筛选永远查空；UNPAID 同族字典叫「待付」此处叫「未付」两词；主会话已复核 | ZCode R16 / 2026-11-03 | |
| MA-132 | P2 | fixed（V436 补两值） | wallet_entry_type 字典 | 缺后端真实写入的 COMMISSION_CLAWBACK/WITHDRAW_FEE（基线+DB 双缺）⇒ admin 资金页流水显示「未知」、merchant-mp 靠 remark 兜底显示中文——同流水两端不同词（V379 迁移注释还把 CLAWBACK 列入幂等白名单，字典却没回填） | ZCode R16 / 2026-11-03 | |
| MA-133 | P2 | fixed（entryType 改字典；WITHDRAW_PAYOUT 由 V436 补） | admin `LineRoutesView` 钱包流水弹窗 | entryType 裸码直出（STAFF_COMMISSION_DAILY/WITHDRAW_PAYOUT 等）；同数据 LineManagerView 走字典出中文——staff 系枚举从未入任何字典 | ZCode R16 / 2026-11-03 | |
| MA-134 | P2 | fixed（V436 补两值 + 自愈目录） | purchase_order_status | MA-031 同构复发：SysDictBootstrap 仅 4 值，缺在写的 PENDING_APPROVAL/REJECTED（ensureMissingDictItems 永不自愈）；admin「待审批」vs merchant-mp「待审核」两词，mp fallback 把未知值显示「处理中」 | ZCode R16 / 2026-11-03 | |
| MA-135 | P2 | fixed（V436 补两值 + 自愈目录新增该类型） | notification_biz_type | 缺后端真实下发的 DAILY_INCOME/FEE_REMINDER（每日批量落库的高频行）⇒ admin 站内信记录页整片「未知」、merchant-mp 本地 map 显示中文；写入点新增值没回填字典与 MA-132 同模式 | ZCode R16 / 2026-11-03 | |
| MA-136 | P2 | fixed（盘点状态改字典单源） | stocktake_status | 同值两套词：admin 走字典（草稿/盘点中/已调整）vs merchant-mp 本地 map（待录入/录入中/已过账）+ 未知值裸码兜底；违反 shared-dict「前端不得自行改文案」既定口径（expiry_urgency 曾为此立 lint 红线） | ZCode R16 / 2026-11-03 | |
| MA-137 | P3 | fixed（OrderReadModel 补 grossAmountCents） | shared-types 手写 OrderReadModel/OrderSummary | 缺 activityDiscountCents/grossAmountCents（生成物有）⇒ consumer 订单列表要补活动标签时 TS 无字段可用（MA-127 列表漏活动的直接诱因）；建议补字段或切 OpenApi 别名+加「手写接口 vs 生成物 diff」门禁 | ZCode R16 / 2026-11-03 | |
| MA-138 | P3 | fixed（门禁收编 composables/*.ts，3 处手算改 centsToYuanNumber） | check-no-inline-money-math 门禁盲区 | 只扫 views/components 的 .vue，composables/*.ts 残留 3 处手算（useWarehouseEntityDialogs.ts:102,226,266）不受棘轮约束；DIRS 加 composables 收编 | ZCode R16 / 2026-11-03 | |
| MA-139 | P3 | fixed（admin 费用列三态：—/金额/（免收）） | 提现 feeCents 空态两口径 | merchant「—（未结算/免收可区分）」vs admin `feeCents || 0` 显示「¥0.00」——null 被抹平后「未结算」与「免收」在 admin 不可区分；admin 费用列改三态对齐 | ZCode R16 / 2026-11-03 | |
| MA-140 | P3 | fixed（SPLIT_REV 入基线/Bootstrap/V437） | wallet_ref_type 缺 SPLIT_REV | 后端真实写入（RevenueSplitService:473）但基线/DB 均无 ⇒ admin 显示「关联/未知」vs mp 本地「分账冲正」同流水两词 | ZCode R16 / 2026-11-03 | |
| MA-141 | P3 | fixed（SPLIT_REVERSE 三源统一「分账冲正」，V437 带守卫 UPDATE） | wallet_entry_type.SPLIT_REVERSE 措辞漂移 | DB/迁移「分账退回」vs shared 基线「分账冲正」——runtime 加载状态不同则显示不同词（低频窗口）；择一统一（DB 侧改需幂等 UPDATE，参照 V415 范式） | ZCode R16 / 2026-11-03 | |
| MA-142 | P3 | fixed（shared-dict 注释钉住分受众话术差异） | 站内信 bizType 三端三词 | DISPUTE：consumer「售后」/merchant「争议」/字典「争议」；活动 vs 用户召回混用——分受众话术可理解但未登记为「有意差异」，对齐时无据可查；至少 shared-dict 注释钉住 | ZCode R16 / 2026-11-03 | |
| MA-143 | P3 | fixed（基线补齐 14 值，与 DB 33 值对齐） | exception_type 基线缺 15 值 | DB 33 值 vs 基线 19 值（G7 补集+将邑码只落 DB）；admin 靠 runtime 正常，runtime 未加载首屏 ExceptionListView 落「未知」；双 mp 不直接渲染故 P3 | ZCode R16 / 2026-11-03 | |
| MA-144 | P3 | fixed（4 类型补基线） | 反向缺：DB 有基线无的 4 类型 | sku_operation_scope/ops_fee_type/device_fault_code/risk_disposition_status——runtime 未加载时 SkuListView 首屏闪「未知」；违反 shared-dict 契约后半句「then seed here」 | ZCode R16 / 2026-11-03 | |
| MA-145 | P3 | fixed（10 类型入 seedCatalog + V437 回填 DB） | 基线独有 10 类型从未种子 | balance_refund_status/user_role/wallet_ref_type/wallet_ledger_type/consistency_diag_code/merchant_settlement_bill_status/close_sheet_*/expiry_urgency——字典管理不可见、runtime 常态性缺类型（结构性欠账，暂无可见故障） | ZCode R16 / 2026-11-03 | |
| MA-146 | P3 | fixed（批次 O 收口：CLOSED 死值删+幽灵选项 IT、enable_status 基线收 3 值、feedback 未知态显「—」） | 死字典值与局部内联漂移 | repair_ticket_status.CLOSED 状态机写不出（幽灵选项）；enable_status 基线冗余 DRAFT/STOPPED；AdAssetsView 内联三元与同页字典混用；MerchantOnboardingView PAYSCORE→支付分 vs 字典「微信支付分」；consumer feedback 未知状态兜底「处理中」掩盖 | ZCode R16 / 2026-11-03 | 活 dev 库仍留 CLOSED 行（未对共享栈跑迁移），新库/CI 已由 V438 删除 |

| MA-147 | P2 | fixed（显式清列+矩阵真库断言，门禁豁免已撤销） | 消费端全额退 `POST /orders/{id}/refund`（无 lines） | 全额退**不返还已核销券**：waive 路径（SettlementWaiveRefundService.waiveAndRefund）全文 0 处券处理，券返还（restoreUsedToUnused+活动预算释放）只接在比例退路径（CouponService.settleAfterPartialRefund:573-583）；R17 矩阵 E2E 实测全额退后 user_coupon 仍 USED（MemberOrderChain 同库可见）；券面额随退款被吞且活动预算不释放；类注释无「刻意不返还」声明 | ZCode R17批2 / 2026-11-03 | rounds/R17-runtime-flows.md |
| MA-155 | P3 | fixed（dfb794b9：desc 改「领货上柜」+ merchantNav 入 selfpickup 门禁白名单/BANNED/desc 断言） | merchant-mp `pages/mine` 导航「发起补货」描述 | 菜单描述仍写「缺啥补啥，直接生成**分仓出库**与补货任务」（`config/merchant-nav.ts:197`，经 `mine.vue` 的 `menu-desc` 直接渲染），与 2026-10-29 拍板的「补货＝自提自送；领货/上柜/领而未上」口径不一致——同批已把提交提示里的「分仓出库」删掉，导航描述漏改 | Delta R18 / 2026-11-04 | 铁律 80；`UI_STYLE_UNIFICATION_PLAN.md` Phase 4「补货措辞对齐」条。静态可证（常量直出 UI）；**已补实跑取证**：商户端模拟器 `pages/mine` 全文匹配命中该文案（298×14px，offset 50/482），截图 `.tmp/three-end-delta-20261104/mp-shots/merchant/_ma155-mine-menudesc.png` |
| MA-157 | P2 | **fixed（静态判据 + 构建产物双向实证 2026-11-06；runtime 复测待 DevTools）**：横向改用 `min-width: 88rpx`（不是负 inset——这些 chip 横向相邻且 `gap` 仅 8rpx，负 inset 会让相邻热区互相重叠，比小热区更糟），纵向补 `min-height: 32rpx` 与伪元素 56rpx 合计 88 ⇒ 两条边都可证；settlements 页原先零 padding（实测 43.1px 高）已补 `padding: 8rpx 4rpx` 对齐 orders 配方 | merchant-mp `pages/orders` / `pages/settlements` / `pages/cabinet-reports` 的 `.aux-link` | 时间筛选（近7天/近30天…）与「隐藏零元单」这类 `role="button"` 文本链接触控高度实测 **14px / 22px / 31px**（源码只给 `padding:8rpx …`，无 `::after` 扩展），远低于项目自定 88rpx（≈45.7px）；消费端同形控件实测 **45px** ⇒ 同一交互两端差 2–3 倍。与 `UI_STYLE_UNIFICATION_PLAN` Phase 4「aux-link 已改 88rpx 热区 + 小视觉、small=0」的记载**冲突**（那次清点未覆盖这三页） | Delta R18 / 2026-11-04 | 实测 `.tmp/three-end-delta-20261104/mp-elements-merchant.json`（heatSmall=4）。同批的 `.help-tip` 16px 判为假红：真命中层是 88rpx 的 `.help-tip-hit` 包裹层，`.help-tip` 只是内部图标。**2026-11-04 复核**（`build:mp-weixin:dev` 重编 dev 产物后 automator 实测，8 样本）：全部时间 48×51.1 PASS｜今天 26×51.1｜近7天 32×51.1｜近30天 39×51.1｜零元单(orders) 37×51.1｜零元单(settlements) 33×**43.1**｜商品/毛利 50×60.1 PASS ⇒ 纵向已解决，横向与 settlements 页纵横均未达标；证据 `.tmp/three-end-delta-20261104/ma-verify.json`。**2026-11-06 收口**：改的三处都落进 release 产物（`dist/build/mp-weixin/pages/{orders,settlements,cabinet-reports}/*.wxss` 内 `min-width: 88rpx` 逐页 grep 到）；门禁侧 merchant 两条 `.aux-link` 从「不可验」出档 ⇒ `TOUCH_UNVERIFIABLE_BASELINE` **219→217**（同笔下调，脚本对 216/218 两个方向都判红，非空转）。判据用门禁自身导出函数验过四种样式：改后 `null`、改前 `unverifiable`、`min-width:40rpx`/`min-height:20rpx` 均 `undersized`。**真机复验已完成**（2026-11-06，微信开发者工具 automator，`dist/dev` 重编后实测，windowWidth=390 ⇒ 88rpx=45.76px）：orders 5 个 chip **49×53.1**、settlements 零元单 **49×53.1**（原 33×43.1）、cabinet-reports 商品/毛利 **69×60.1** —— 全部 PASS；相邻 chip 间距 53 > 49 ⇒ **热区零相交**。脚本 `.tmp/ma157-runtime2.mjs`（只读；有效热区 = `el.size()` + 该页 WXSS 的 `::after` 负 inset） |
| MA-159 | P2 | fixed（2026-11-04 判据重写：单边可证即判 + inset 按边展开 + 动态类前缀，见 PK §12「修 MA-159」；**2026-11-06 独立复验**：jy-v16 合入的新采集页 `.mini`/`.submit` 因无显式宽高被计入「不可验」档、把基线顶到 221>219 而挡住推送 ⇒ 老问题「靠 padding/内容撑开恒放行」确已消失） | `scripts/check-mp-touch-target-ratchet.mjs` 的 `isViolation()` / `INSET_NEG_RE` | 热区门禁对「靠 padding/内容撑开」的可点元素**结构上不判**：`isViolation` 首行要求显式宽且显式高，否则 `return false` ⇒ `.aux-link`（解析得 `{hit:28}`，无 width/height）、`.app-btn--sm`（`{hit:8,minHeight:72,height:72}`，**有高无宽**）恒放行。故 dfb794b9 所称「热区门禁补扫 `shared-uni/components` 关闭 MA-156 盲区」实测**判定收益为 0**（用门禁自身导出函数解析真实文件，加不加 `::after` 都是 false）。另 `INSET_NEG_RE` 只捕获 `inset` 第一个值，`inset:-28rpx 0`（只扩上下）被当四向 28rpx ⇒ 即便日后补了显式宽高，横向会被**高估 56rpx** —— 这正是 MA-157 残留能通过门禁的原因 | Delta R18 复核 / 2026-11-04 | 复现：`node --input-type=module -e "const m=await import('./scripts/check-mp-touch-target-ratchet.mjs'); ..."` 解析 `app-button.vue` / `settlements.vue`，见 2026-11-04 日志。**2026-11-06 修 MA-157 时发现同类新盲区（未修，需拍板）**：脚本第 376 行对 `.css` 文件一律给空可点集，而每页只抽 `<style>` **内联**块；17 个页面用 `<style scoped src="./x.page.css">` 外置样式 ⇒ 这些页面的可点类**一条都不进判据**（cabinet-reports 的 `.aux-link` 实测就在门禁两档清单里都找不到）。收口它（展开 `src=`/`@import` 再解析）会让「不可验」档一次性从 217 跳到更多（量尺 `.tmp/measure-src-css-blindspot.mjs` 实测：**新增 87 条不可验 + 另有 4 条 undersized**），属基线重定 ⇒ **2026-11-06 用户拍板「按推荐」已收口**：`collectCssFor` 展开 `<style src>` 与 `@import`（按引用者目录解析、深 ≤5 去环、缺文件不崩），实测 **不可验 217→303、小热区仍 0**，基线同笔重定并在脚本内写明「这是判据变严后的重定，不是放宽」；自检新增 4 条（src 指向 40rpx⇒undersized／88rpx⇒合规／@import 链同抓／缺文件返回空），且 302 与 304 两个方向都 exit=1（只减不增 + 腐烂强制收紧）。**那 4 条真小热区已于同日修掉**（2026-11-06）：merchant-mp `prep-generate`/`prep-list` 的 `.step-btn` 与 `purchase`/`self-replenish` 的 `.qty-btn` 原为 48×48rpx（24px），改为「视觉 60rpx + `::after inset:-16rpx`」⇒ 两轴 92rpx；几何逐页核过才敢外扩——行间靠 `.line-row{padding:16rpx 0}` 撑出 32rpx 空档，与相邻行扩展**恰好相接不重叠**；横向靠 `.stepper gap:10rpx`／`.qty-box gap:8rpx` + `.qty-val` min-width 92/40rpx，两侧各进数字框 ≤12rpx，两按钮扩展区不相遇。🔴 **第一版取「56rpx + 16」= 恰好 88rpx，被真机否掉**：实测有效热区 45.6×45.6 < 45.76（88rpx@390px），亚像素舍入把边界设计吃穿；改 60rpx 后实测 **47.6×47.6（qty）/ 48.6×48.6（step）PASS，相邻零相交**（行距 57–64px > 热区高）。四页 release 产物的 `:after`（uni-app 已展开成 top/right/bottom/left）逐页 grep 到；收口后这些类**已进门禁判据**（可证 ⇒ 不再是「看不见」） |
| MA-156 | P3 | fixed（dfb794b9：app-button sm/compact 伪元素 +8rpx（72+16=88）+ 门禁补扫 shared-uni/components；负向门禁沙箱清单同步 31 判据复验能红） | 双小程序 `packages/shared-uni` `app-button` sm/compact 变体 | 可点按钮本体 72rpx（消费端模拟器实测 **37px**）低于项目自定 88rpx 热区阈值，且该变体**没有** `::after` 负 inset 扩展（`app-button.wxss` 里只有 `.app-btn:after{border:none}`）；而 `check-mp-touch-target-ratchet` 报「小热区 0/0（扫 95 文件）」⇒ 这一类「组件内尺寸变体」不在门禁判据覆盖面内。全仓 `<app-button compact>` 实测 **10 处**（recharge 1 / device-detail 4 / device-stocktake 5；另有若干 `compact` 用在别类组件上） | Delta R18 / 2026-11-04 | 实测页 `consumer-mp pages/recharge`「提交申请」；判据同 Phase 4「可点元素 <88rpx 清单」。修法二选一：给 sm/compact 补 `::after` 扩展，或把门禁判据扩到组件变体类 |
| MA-160 | P1 | fixed（`d7b37278`：两条渠道腿与余额腿共用单源 `remainingChargeCents`；差额≤0 不打渠道；痕迹行按实扣额） | 消费者补缴 `POST /orders/{id}/pay`（结算页选微信/支付宝）+ 自动决策渠道腿 | **「余额+渠道」组合腿重复扣**：PENDING 单若已被钱包预授权冲抵 N 分，`submitChannelCharge` 仍按 `totalAmountCents` 全额发起渠道扣款并记同额 CHARGE 流水 ⇒ 用户实付=冲抵+全额（钉测：冲抵 60 + 渠道 100 vs 应付 100），`freezePaidAmount` 随之把 160 冻成佣金基数；`markPaid` 的净额三分支只拦了「≥全额」那一档，其注释「补扣只收差额」在渠道腿从未实现（`applyBalanceCharge` 才减净额） | Qoder R17批3收口 / 2026-11-05 | 复现即红：`OrderPaymentChargeInvariantTest.partialCaptureThenWechatCollect_netEqualsTotalAndChannelChargesRemainder` 修前 `expected: <40> but was: <100>`；修后该类 6/0、trade-service 全量 2762/0。原判据链见 rounds/R17-runtime-flows.md 批 3 段 |
| MA-161 | P1 | **fixed（A1+A2 已落；剩活栈复跑属运维前置，不是代码缺口）** | 组合单退款 `OrderPaymentService.prepareOrderRefund` → 微信/支付宝原路退 | 退款只按 `order.payChannel` 把整笔压回**单一**渠道：组合单（钱包冲抵 60 + 微信 40）全额退时 refund=100 打在只收 40 的微信交易上 ⇒ 被网关拒（MA-160 修前微信确实收了 100 所以退成功，但钱包那 60 永远不退＝静默少退用户）。即修法把「静默少退」变成「显式失败」，闭合还需按渠道拆分：渠道退 `min(退款额, 该渠道实扣)`，其余退余额 | Qoder R17批3收口 / 2026-11-05 | `OrderPaymentService.java:774-786`（MA-161 拆腿判定与 `planRefundLegs` 消费点）、`:1354-1360`（`resolveOriginalChargeTotalCents`）〔行号 2026-11-06 现取：A2 与合流 `129dceaa` 之后整体后移，旧值 `745-755`／`1274-1287` 已失效，勿照抄〕；🔴 **口径订正**（2026-11-06 复核，旧写法与现码不符）：原记「取 CHARGE+ADJUST 合计，天然不含 `PREAUTH_CAPTURE`」错——`channelChargeBreakdown:1374-1376` 把 `CHARGE + ADJUST_CHARGE + PREAUTH_CAPTURE` **一并**计入并按 `op.getChannel()` 分组，而冲抵行由 `BalanceLedgerService.java:151` 写成 `channel=BALANCE` ⇒ 预授权冲抵不是被排除项，**它就是钱包腿的资金来源**，组合单退款能兜住那 60 靠的正是这一点；钉测已补齐并实跑（2026-11-06 09:06 全量 `mvn verify` 产物）：`OrderPaymentRefundLegsTest` **9/0** + `OrderPaymentIdempotencyTest.comboRefund_splitsChannelLegAtActualChargeAndWalletLegForTheRest` + **`OrderPaymentComboRefundLedgerSqlIT` 2/0（真库 23.77s，四层对账：渠道实扣/钱包冲抵/退款上限/痕迹行合计==退款额==refunded_cents，并钉「重试复用同一幂等键」）**；A2 期间另修掉两个自造缺陷（重试换键⇒网关双退、余额腿重复累加 refunded_cents），见 `8382d814`。 |
| MA-162 | P2 | **fixed（2026-11-06 五批全清，门禁 303→285）** | merchant-mp 热区门禁「不可验」档里、被真机证实 < 88rpx 的可点控件（此前因外置样式盲区**根本测不到**） | 门禁收口外置样式后（`15a58db8`，不可验 217→303），把新增的 118 条 merchant 类逐页真机量了一遍：**25 条有效热区 < 45.76px**。剔除状态类/无动作容器（`.is-off`/`.is-primary` 是同一元素的状态类、`.qty-box`/`.group-head` 只挂了 `@click.stop`）后约 12 条真候选 | 2026-11-06（DevTools automator，dist/dev，windowWidth=390 ⇒ 88rpx=45.76px） | 实测（本体 ⇒ 有效热区）：`disputes .reply-btn` 44×22（32 处，最广）｜`orders .filter-reset` 34×22｜`devices .nav-link`/`.app-link-chevron` 38×16、`.tool-item` 191×38｜`home .section-more` 62×16、`.app-link-chevron` 62×17、`.ov-item` 88×40、`.scan-btn` 52×45（差 0.76px）、`.home-notice` 366×38｜`mine .danger-cell` 366×43｜`prep-list .tab` 177×32、`.tool-link` 44×14｜`prep-generate .group-head` 343×38｜`pricing .history-btn` 68×25｜`replenishment .scan-primary`/`.clear-pill` 358×45（差 0.76px）｜`self-replenish .hint` 44×14。**修法不能一刀切**：纵向负 inset 受行距约束（`.line-row` 32rpx 空档 ⇒ 每侧 ≤16rpx），横向受相邻控件 gap 约束（MA-157 的教训）；每条须先核容器几何，再在「抬视觉尺寸 / 加 min-width·min-height / 不对称 inset」里选，并用 `.tmp/ratchet-303-runtime.mjs` 复测「≥88rpx 且相邻零相交」。优先级建议：`.reply-btn`（32 处）→ `.filter-reset`/`.history-btn`/`.tool-link`/`.hint`（文本链接族，可复用 aux-link 配方）→ 其余按页面批次。✅ **第一刀已落（2026-11-06）**：`disputes .reply-btn` 补 `min-width: 88rpx` + `min-height: 48rpx` + `::after inset:-22rpx 0` ⇒ 门禁不可验 303→**302**（写 301 判红），真机实测 32 处全 **67×54.9 PASS、零相交**（原 44×22）；几何依据：`.card-foot` 上下无相邻可点元素、左侧 `.card-id` 是 `flex:1` 的不可点文本，两侧扩展不抢点击。✅ **第二刀（2026-11-06）**：prep-list `.tool-link`（手动生成，44×14）与 self-replenish `.hint`（刷新建议，44×14）同样补 `min-width` + `min-height: 48rpx` + `inset:-22rpx 0` ⇒ 门禁 302→**300**；真机实测均 **49×46.9 PASS**。🔴 两处 `min-width` 都取 **96rpx 而非 88rpx**：88rpx 在真机被取整成 **45.0px**（< 45.76）——与步进器同一个亚像素坑，凡「恰好等于阈值」的设计都必须留余量。✅ **第三刀（2026-11-06）**：`orders .filter-reset` 34×22 ⇒ 真机 **49.6×47 PASS、与 aux-link 和导出按钮零相交**（左沿 343.1 vs aux 右沿 342.0，留 1.1px）；门禁 300→**299**。这条最难：它在筛选行**第二行**，上行 5 个 aux-link 的热区向下多探 14.6px、下方 7.8px 就是整宽导出按钮 ⇒ 只能向上/向右扩（`inset: -36rpx -28rpx -12rpx 0`）。🔴 第一版用 `min-width` 失败：`min-width` 作用在**内容盒**上，配合 `margin-left:auto` 把盒子整体左移 12px，正好撞进 aux-link 热区；正解是 `box-sizing: border-box` + 固定 `width: 68rpx`（≈原视觉宽）——宽度可证且盒子不位移。✅ **第四刀（2026-11-06）**：`pricing .history-btn` 68×25 ⇒ 真机 **67×47.9 PASS、与柜机选择器零相交**；门禁 299→**298**。这条最简单——**宽度本来就达标**，只差高度；上下是卡片内边距与 44px 卡间距、无可点元素 ⇒ 只补纵向（`min-height: 48rpx` + `inset:-22rpx 0`），横向一点不扩（左侧 8px 外就是可点的选择器）。✅ **第五批（2026-11-06，一次性 11 处）**：devices `.tool-item`/`.nav-link`、home `.section-more`/`.ov-item`/`.scan-btn`/`.home-notice`、mine `.menu-cell`+`.danger-cell`、prep-generate/prep-list `.group-head`、prep-list `.tab`、replenishment `.scan-primary`/`.clear-pill` ⇒ 门禁 298→**286**（12 类出档）。真机实测：`.nav-link` 49×24+纵向 22rpx ⇒ 46.9；`.section-more` 50/76×24 ⇒ 46.9；`.ov-item` 88×41 ⇒ 49.3；`.scan-btn` 52×49；`.home-notice` 366×55；`.tool-item` 191×57；`.menu-cell` 54 ⇒ 56.1、`.danger-cell` 45.0 ⇒ 47.1；`.scan-primary`/`.clear-pill` 抬到 96rpx ⇒ 49.9。🔴 过程中纠正一次自造回退：`.menu-cell` 一开始把 `inset` 从 `-2rpx` 加到 `-8rpx`，但菜单行**行距=行高、无间隙**，会让相邻行热区重叠 8px ⇒ 改为「inset 保持 -2rpx、min-height 84→88rpx」。✅ **第六刀（2026-11-06，用户「按推荐」）：`.star` 也已收**——给它一个**真实占位**的 96rpx 槽位（`display:inline-flex` + `justify-content:flex-start` ⇒ 字形靠左、视觉不位移）+ `min-height: 40rpx` + `::after inset:-28rpx 0` ⇒ 两轴 96rpx。真机 3 处全 **49.0×49.1 PASS**；门禁 286→**285**。取舍说明：星星在整卡可点的 `device-card` 内，其上下约 15px 环形带归开关（点那里不再进详情），这是嵌套小控件的固有取舍，按「开关优先」定。至此 MA-162 真候选 12 项全清（`.is-off`/`.is-primary`/`.qty-box`/`.app-link-chevron` 是同类元素的别名或 marker 类，非独立控件）|

| MA-513 | P0 | fixing（2026-12-10：源码已改 + 定向单测/门禁绿；未提交、未部署、未实机点验） | merchant-mp `pages/disputes` + `POST /merchant/disputes/{ticketId}/resolve` | 商户结案体只发 `resolutionType`（WAIVE 再加 `restoreInventory:false`），而 `DisputeService.validateVideoReviewGate` 对商户路径同样生效（`session.video_uri` 非空⇒必须 `videoReviewed=true`；为空⇒必须 `noVideoAck=true`；都空即 400）⇒ KEEP/WAIVE/CONFIRM 全部 400，工单只能等 `DisputeAutoWaiveScheduler` 超时免单（少收钱）；`money-ui-contracts.test.ts` 还把缺字段的体断言成正确（假绿）。全仓 `videoReviewed|noVideoAck` 在 merchant-mp 零命中，运营端 admin-vue 已有两勾选框并回传 | 商户端审查 / 2026-12-10 | CB-019；修法=后端在商户争议详情下发与闸同源的可空判据 + 前端只渲染对应的单个必勾勾选 |
| MA-514 | P0 | fixing（2026-12-10：源码已改 + 定向单测/门禁绿；未提交、未部署、未实机点验） | merchant-mp `components/WalletPage`（商户钱包 + 线长钱包共用） | 提现打款渠道结果不确定时后端回 202（`runWithMerchantWalletLock` 映射 `PayoutPendingException`，单已建+已冻结+PAYING，文案「请勿重复申请」），`X-Error-Mode` 不包装 202、`isRetriableMpTransportError` 不认 202 ⇒ `submitWithdraw` catch 走「业务失败」清掉内存幂等键 `pendingRequestNo` 且不 `load()`；商户再点一次生成新 `requestNo` ＝ 第二笔提现（余额够即双倍出款） | 商户端审查 / 2026-12-10 | CB-089、CB-092；修法=202 按在途态：保留幂等键 + 立即刷新 + 在途期间禁用「申请提现」 |
| MA-515 | P0 | fixing（2026-12-10：源码已改 + 定向单测/门禁绿；未提交、未实机点验） | merchant-mp `pages/device-detail` + `POST /merchant/devices/{deviceId}/commands`（UNLOCK） | 商户「恢复售卖」只判 `salesLocked`，后端解锁**无锁因闸**：`applySalesLock(locked=false)` 无条件 `setSaleForbidden(false)` + 清 `salesLockReason` ⇒ 商户可一键解除**平台禁售策略**（`CompetitiveGapService` 注释即「解锁逻辑会清禁售」）与**欠租锁**（`RENTAL_LOCK_PREFIX`，仅日检重锁）；接口对未锁柜机也接受 UNLOCK | 商户端审查 R2 / 2026-12-10 | 证据：`device-detail.vue:161-178`、`:642-645`；`AdminDeviceOpsService:94-109`、`:185-190`；`DeviceSalesLockService:55-74`；`CompetitiveGapService:537-559`；`DeviceRentalService:58-59`、`:688-712`。修法：后端 UNLOCK 加闸（禁售/欠租/风控锁 ⇒ 409 并回可解标记）+ 前端按标记置灰。**2026-12-10 修复**：后端新增 `DeviceSalesLockService.applyMerchantSalesLock` + `requireMerchantLockOwnership`（正向白名单「商户停售」+ 历史值 `merchant-portal`；禁售/平台锁/未锁时解锁一律 409；锁因不采信客户端 reason，堵 LOCK→UNLOCK 两步绕过）；`MerchantDeviceSettingsDto` 加 `salesLockOwnedByMerchant` 并重生成 openapi；前端 `device-detail.vue` 平台锁时置灰「恢复售卖（平台锁定）」+ 提示；钉测 `MerchantSalesLockGateTest` 8 例 + `AdminDeviceOpsMerchantLockRoutingTest` 2 例 |
| MA-516 | P0 | fixing（2026-12-10：源码已改 + 定向单测/门禁绿；未提交、未实机点验） | merchant-mp `pages/device-stocktake` + `POST /merchant/devices/{deviceId}/stocktake-evidence` | 柜机盘点凭证按 **deviceId 累计**限 5 张（`refId=deviceId`），全仓无 `DEVICE_STOCKTAKE` 删除/清理路径 ⇒ 该柜第 6 张起永久 400「最多上传 5 张盘点照片」；ops-config 打开「盘点必须拍照」时 `requirePhotoEvidence` 判空 ⇒ 该柜盘点永久阻断 | 商户端审查 R2 / 2026-12-10 | 证据：`FileAttachmentService:389-400`（`MAX_EVIDENCE=5`）、唯一删除路径 `releaseSkuImageIfUnused:645-675` 只服务 SKU 图；`MerchantDevicePortalService:255`。修法：配额按本次盘点计，或提供覆盖/清理入口。**2026-12-10 修复**：配额改为只计「尚未被任何盘点记录引用」的凭证（上限 20，沿用争议侧 PENDING 口径），历史凭证全部保留可回看；盘点事件 `detail` 落凭证 URL 作为引用记录；上传按柜机加分布式锁串行化「读计数 → 写 insert」；钉测 `FileAttachmentDeviceStocktakeQuotaTest` 5 例（含锁忙 409） |
| MA-517 | P1 | fixing（2026-12-11：前端 submitDiffReason 过滤 diff=0/未录入 + picker 前置「未分类」+ 后端 400 文案不泄露差值；warehouse-stocktake 单测 25 绿 + 后端定向单测绿；未提交/未部署/未实机） | merchant-mp `pages/warehouse-stocktake` + `PUT .../stocktakes/{id}/lines/{lineId}` | 差异原因选中后**无法清空**（选项集无「未分类」），实盘改回与账面相符时原因控件隐藏但仍随请求发出 ⇒ 后端 `matchesDirection(diffQty=0, reason)` 判 false 抛 400，该行存不了、`persistUnsavedLines` 连带卡死整单完成；盲盘下该 400 文案还会泄露「差异为 0」 | 商户端审查 R2 / 2026-12-10 | 证据：`warehouse-stocktake.vue:728-731`、`:749`、`:802`；`utils/warehouse-stocktake.ts:38-50`、`:150-157`；`StocktakeDiffReason:70-87`；`WarehouseStocktakeService:239-245`。修法：diff 归零不传原因 + picker 补「未分类」 |
| MA-518 | P1 | fixing（2026-12-11：loadDevice 加 keepEvidence 参数，下拉刷新传 true 不清凭证；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/device-stocktake` | 同柜同一次盘点**下拉刷新会清空已上传凭证**（`loadDevice` 无条件 `evidenceUrl=''`）⇒ 已拍过却提交 400（拍照必填时）；页面也不回显已有凭证 | 商户端审查 R2 / 2026-12-10 | 证据：`device-stocktake.vue:124-130`、`:160-162`。修法：仅换柜/提交成功后清 + 回显或可选已有凭证 |
| MA-519 | P1 | fixing（2026-12-11：gatherError 区分 403/网络，403 单独报错不降级成 bound=false；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/device-stocktake` | `jiangyiGatherStatus` 403（权限问题）被降级成 `bound=false` ⇒ 页面报「该柜不支持在线盘点：仅将邑开门柜支持按商品盘点」，把权限问题说成柜型不支持 | 商户端审查 R2 / 2026-12-10 | 证据：`device-stocktake.vue:169-186`。修法：403 单独报错，不写 `isDoorCabinet` |
| MA-520 | P1 | fixing（2026-12-11：详情态下拉刷新前先 persistUnsavedLines，失败则放弃刷新保草稿；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/warehouse-stocktake` | 详情态下拉刷新走 `loadDetail`，它无条件清空 `detail/editRows/photos` ⇒ 现场录入中途下拉即丢失全部未保存实盘/原因/备注 | 商户端审查 R2 / 2026-12-10 | 证据：`warehouse-stocktake.vue:489-493` → `:641-643`。修法：详情态只刷单据头/照片，或先提示未保存改动 |
| MA-521 | P1 | fixing（2026-12-11 复核属实并修复：抽 isTerminalStocktakeStatus，列表账面遮蔽对齐详情 isBlindActive——盲盘未终结 DRAFT/IN_PROGRESS 一律遮总量；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/warehouse-stocktake` 列表 | 盲盘 **DRAFT** 单在列表仍显示「账面 N」（只遮 `IN_PROGRESS`），与详情页 `isBlindActive`（含 DRAFT）相反 ⇒ 盲盘账面总量从列表泄露 | 商户端审查 R2 / 2026-12-10 | 证据：列表 `warehouse-stocktake.vue:63-69` vs 详情 `:445`。修法：遮蔽条件对齐 `isBlindActive` |
| MA-522 | P1 | fixing（2026-12-11 复核属实并修复：loadPhotos 改单张 try/catch，失败只跳过保留已成功项 + 提示失败张数；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/warehouse-stocktake` | 照片串行下载，任一张失败即 `catch { photos = [] }` 清空全部且无提示，计数显示 0/5 诱导用户重复上传撞后端 5 张上限 | 商户端审查 R2 / 2026-12-10 | 证据：`warehouse-stocktake.vue:828-846`。修法：单张失败跳过并保留已成功项 + 提示 |
| MA-523 | P1 | fixing（2026-12-11：列表现价与保存响应同源 resolveUnitPriceCents（过滤 enabled=false + 折扣），传入批量 override 避免冗余 N+1；新钉测 disabledOverrideMustNotAffectListEffectivePrice 绿；未提交/未部署/未实机） | merchant-mp `pages/pricing` + `MerchantSkuPricingService` | 列表「现价」不是实际成交价：`effective = override != null ? override.priceCents : sku.priceCents`（不过滤 `enabled=false` 覆盖价、不含临期/时段/清仓折扣），而保存响应回 `resolveUnitPriceCents`（过滤 enabled + 折扣）⇒ 前端用响应覆盖行后价格跳变，下次加载再回弹 | 商户端审查 R2 / 2026-12-10 | 证据：`MerchantSkuPricingService:259-276` vs `:367-382` + `:128-148`；`pricing.vue:51`、`:356-359`。修法：两处统一口径，或 DTO 拆「覆盖价/生效价」 |
| MA-524 | P1 | fixing（2026-12-11：daily 失败先清空 daily 再 throw，不留旧区间；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/settlements` | 日汇总请求失败时 `applySettlementResponses` 在赋值前 throw，catch 只写 `loadError`（模板仅 banner）⇒ 日期 chip 已是新区间，汇总卡与批次/月结列表仍是**上一区间**金额 | 商户端审查 R2 / 2026-12-10 | 证据：`settlements.vue:437-464`、`:513-519`、模板 `:51-54`。修法：失败即作废旧数据或整页错误态 |
| MA-525 | P1 | fixing（2026-12-11：load 先 refreshMe（失败按 permUnknown）再判权限 + 失败清空当前 tab；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/settlement-detail` | ① 冷启动 `me` 仍为 null 时直接 `hasPerm` 判权限 ⇒ 误报「当前账号无结算查看权限」（同仓 bills/settlements 均先 `refreshMe`）；② 换筛选后请求失败不清空 `fees/adjustments`，错误态被 `error && !rows.length` 挡掉 ⇒ 新筛选 chip 高亮 + 旧行继续显示 | 商户端审查 R2 / 2026-12-10 | 证据：`settlement-detail.vue:156-161`、`:187-190`；`:26`、`:176-181`。修法：先 `refreshMe`（失败按 permUnknown）+ 失败清空当前 tab |
| MA-526 | P1 | fixing（2026-12-11：新增纯日期 formatDateShort，计划入账日改用不叠时区；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/settlements` | 批次「计划」时间把 `LocalDate settleAfter` 当时间戳渲染：`formatDateTimeShort('2026-12-09')`（UTC 零点 +8h）⇒ 显示不存在的「12/09 08:00」 | 商户端审查 R2 / 2026-12-10 | 证据：`settlements.vue:150-154`、`:292`；`MerchantSettlementBatchDto:10`（`LocalDate settleAfter`）；`packages/shared-uni/src/format.ts:76-81`。修法：纯日期字段走日期格式化，不带时分 |
| MA-527 | P1 | fixing（2026-12-11：statusOptions 补 PARTIAL_REFUNDED + shouldExcludeZero 放行；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/orders` | 状态 Tab 只有 全部/PAID/REFUNDED/DISPUTED/CANCELLED，缺 `PARTIAL_REFUNDED`（后端真实写入态），而列表筛选是精确等值 ⇒ 部分退款单任何 Tab 都筛不出 | 商户端审查 R2 / 2026-12-10 | 证据：`orders.vue:236-243`；`CabinetOrderMapper:360-365`、`:52`、`:229`。修法：补 Tab，或后端 status 支持集合 |
| MA-528 | P1 | fixing（2026-12-11 报表/导出侧已收口：DeviceSalesLockService.displayLockReason + admin display.ts salesLockReasonText 单源归一，admin 设备列表展示/导出、设备报表导出、商户 CSV 导出四处不再外泄 merchant-portal；MerchantSalesLockGateTest 加钉测绿；admin-vue type-check 我改的 3 文件零错误（另有 3 处既有错误在 DevicePricingCard/WarehouseView，非本轮）；未提交/未部署/未实机） | merchant-mp `pages/device-detail` | 停售把内部标识写成锁机原因并展示给商户：`reason:'merchant-portal'` 落 `salesLockReason`，页面渲染「（merchant-portal）」，同时污染报表/导出锁因 | 商户端审查 R2 / 2026-12-10 | 证据：`device-detail.vue:642-645`、`:70-74`；`DeviceSalesLockService:66-67`。修法：下发中文原因或后端按来源生成。**2026-12-10 部分修复**：商户停售锁因由后端固定写「商户停售」（不再写 `merchant-portal`），前端对历史 `merchant-portal` 做展示映射；报表/导出侧锁因口径未动 |
| MA-529 | P2 | fixing（2026-12-11：sendCmd/saveSettings 刷新后若 error.value 非空则提示「已下发/已保存，但状态未刷新」；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/device-detail` | 指令/保存后的整页刷新失败被静默吞掉：错误态要求 `error && !deviceName`，已有数据时永不渲染 ⇒ 页面保留旧锁机态（易诱发重复下发） | 商户端审查 R2 / 2026-12-10 | 证据：`device-detail.vue:7-13`、`:646-647`、`:685-713`。修法：失败提示「指令已下发，状态未刷新」 |
| MA-530 | P2 | fixing（2026-12-11：新增 AdminAuditLogMapper.findPriceHistoryByDevices 按 action+柜机前缀下推 SQL，listPriceHistory 改用；新钉测 MerchantSkuPricingPriceHistoryTest 3 例绿；未提交/未部署/未实机） | merchant-mp `pages/pricing` + `MerchantSkuPricingService.listPriceHistory` | 调价历史全局取 200 条再按商户/柜机过滤 ⇒ 大商户可能「暂无本商户柜机的调价记录」假空 | 商户端审查 R2 / 2026-12-10 | 证据：`MerchantSkuPricingService:397-401`；`pricing.vue:98-99`。修法：过滤条件下推 SQL |
| MA-531 | P2 | fixing（2026-12-11：加载失败 showError 不静默清空 + onShow 重拉走 taxLoading 门闩；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/tax` | 税号加载失败静默清空表单且无任何提示（用户可能误判「无税号」而重填覆盖）；`onShow` 重拉未置 `taxLoading` 门闩，保存可在重拉在途时发出 | 商户端审查 R2 / 2026-12-10 | 证据：`tax.vue:159-175`、`:207-231`、`:233-240`。修法：失败保留错误态 + 重拉也走门闩 |
| MA-532 | P2 | fixing（2026-12-11：删「完成并过账」死分支，confirmThen 改传 content，标题统一「提交待复核」+ 正文写清提交后不可改须运营复盘；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/warehouse-stocktake` | `title === '完成并过账'` 是死分支（唯一调用传「仅完成」）；弹窗标题「仅完成」与按钮「提交待复核」两名一事，正文只有「确认执行该操作？」未说明提交后不可改、须运营复盘 | 商户端审查 R2 / 2026-12-10 | 证据：`warehouse-stocktake.vue:886-897`、`:899-917`、`:330-333`。修法：删死分支 + 统一文案写清后果 |
| MA-533 | P2 | fixing（2026-12-11：merchant-api 加 getMerchantUserId，realname 按 userId≥1亿 隐藏表单给明确文案，不发注定 400 的请求；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/realname` | 运营号段（团队子账号同段）走实名接口必然 400「请求参数无效」，页面无专门文案也不按号段隐藏入口（前端注释已承认「软失败即可」） | 商户端审查 R2 / 2026-12-10 | 证据：`realname.vue:59-71`；`AccountService:285-291`；`MerchantTeamAdminService:289-300`（子账号 `verified=false` 属设计）。修法：入口按号段隐藏或给明确文案 |
| MA-534 | P1 | fixing（2026-12-10：源码已改 + 定向单测；未提交、未部署、未实机验证。**2026-12-12 复审发现原修法只改了 Java 侧**：`DeviceInfoMapper` 候选 SQL 仍要求 `last_heartbeat_at IS NOT NULL` ⇒ WS-only 将邑柜永远进不了候选集（生产 EG858564255060 离线 2 天仍 `sales_locked=false`、`device-presence` 每分钟「自动锁机 0 台/补报离线 0 台」、12-01 后无 DEVICE_OFFLINE）；单测把 mapper mock 掉了所以是假绿。已补：SQL 判据与 Java 逐字同源 + 新增 `DevicePresenceAutoLockSqlIT` 真库钉测（WS-only 入选 / 幽灵柜·刚离线·已锁柜不入选）；未提交/未部署） | trade-service `DevicePresenceService.autoLockLongOfflineDevices` | 将邑柜（走 WS 在线通道、无 MQTT 心跳，`last_heartbeat_at` 恒 null）离线超时**永不被自动停售**：锁机判据 `last_heartbeat_at == null` 直接跳过（V263 防幽灵设备误锁的初衷误伤 WS 通道柜机）⇒ 离线柜机仍可被下单，收款后开门/识别不可用＝资损+客诉；且因从未锁机，上线后也无从触发 `DeviceStableOnlineAutoUnlockService` 自动复机。生产唯一真实柜机 EG858564255060 实查：`last_heartbeat_at` 空、`last_offline_at` 非空、`sales_locked=false`（复现缺口） | 生产实查 / 2026-12-10 | CB-099；证据：`DevicePresenceService:305-308`（判据）、`JiangyiInternalController.setWsPresence`（WS 通道）、V263 迁移（never-heartbeat 跳过由来）。修法=判据收紧为 `last_heartbeat_at == null && last_offline_at == null`（只跳过从未有任何在线证据的幽灵设备，V263 初衷保留）；钉测 `DevicePresenceServiceTest.markStaleAutoLocksWsOnlyOfflineDeviceWithLastOfflineEvidence`。复机侧无需改（锁机上报「离线超时自动停售」`DEVICE_FAULT`，`safeToUnlock.isOfflineAutoLockTitle` 可匹配；生产 `device.offline.auto_unlock_enabled=true` 已开）。关联 MA-535 |
| MA-535 | P2 | fixing（2026-12-10：源码已改 + 定向单测；未提交、未部署、未实机验证。**2026-12-12 复审发现原修法只改了 Java 侧**：`DeviceInfoMapper` 候选 SQL 仍要求 `last_heartbeat_at IS NOT NULL` ⇒ WS-only 将邑柜永远进不了候选集（生产 EG858564255060 离线 2 天仍 `sales_locked=false`、`device-presence` 每分钟「自动锁机 0 台/补报离线 0 台」、12-01 后无 DEVICE_OFFLINE）；单测把 mapper mock 掉了所以是假绿。已补：SQL 判据与 Java 逐字同源 + 新增 `DevicePresenceAutoLockSqlIT` 真库钉测（WS-only 入选 / 幽灵柜·刚离线·已锁柜不入选）；未提交/未部署） | trade-service `DevicePresenceService.reportPersistentOfflineDevices` | 将邑柜离线不报 `DEVICE_OFFLINE` 告警：同类判据 `(onlineSince == null && lastHeartbeatAt == null)` 跳过补报 ⇒ 运维侧看不到将邑柜离线（生产 EG858564255060 最近 12-09 离线即无 `DEVICE_OFFLINE` 记录）。与停售链路独立（锁机自己上报 `DEVICE_FAULT`），不影响自动复机，但运维不可见 | 生产实查 / 2026-12-10 | CB-099 关联项；证据：`DevicePresenceService:262-268`。修法=判据同步收紧为 onlineSince/lastHeartbeatAt/lastOfflineAt 三字段皆空才跳过（与 MA-534 对称）；钉测 `DevicePresenceServiceTest.markStaleReportsPersistentOfflineForWsOnlyDeviceWithLastOfflineEvidence`；`doReport` 按 type+deviceId 去重无告警风暴、WS 重连 `setWsPresence(true)` 自动结案闭环；与 MA-534 同批等统一部署 |
| MA-536 | P1 | fixing（2026-12-11：downloadDisputeEvidence 区分绝对预签名 URL 与相对路径，新增 isAbsoluteHttpUrl/downloadPlainFile；type-check 绿；未提交/未部署/未实机） | merchant-mp `utils/merchant-api` + `pages/disputes` | 争议证据图在 MinIO 部署下**永远加载不出**（静默空白）：后端 `toMerchantEvidenceDto` 对 MinIO 下发**绝对预签名 URL**，前端 `merchantAbsUrl` 盲目拼 API 基址 → `https://api…/https://minio…` 必失败 → catch 静默返回 '' → 证据图空白、点击无反应、无提示 | 商户端审查 R3 / 2026-12-11 | 证据：`FileAttachmentService:205-215`（MinIO 绝对预签名）；`merchant-api.ts:34-36`（盲目拼基址）、`:521-537`（downloadDisputeEvidence）；C 端 `dispute-evidence.ts:90-95` 有 absoluteEvidenceUrl 正确处理。修法：绝对 URL 直接下载不加 Bearer，相对路径才拼基址 |
| MA-537 | P2 | fixing（2026-12-11：onShow 改 Promise.allSettled 两接口分别落地 + prefsLoaded 门闩，未加载成功拒绝提交；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/notify` | 提醒偏好拉取失败后点「保存」**清空商户全部提醒订阅**：后端 `doUpdateSubscribe` 是全量替换（既有偏好统一关闭再按勾选重建），前端 `Promise.all` 任一失败即吞掉、`enabledTypes` 停在 `[]`，保存提交 `[]` → 全部告警静默关停还提示「保存成功」 | 商户端审查 R3 / 2026-12-11 | 证据：`MerchantNotifyService:157-173`（全量替换）；`notify.vue:294-304`（Promise.all 吞异常）、`:253-260`（提交 enabledTypes）。修法：两接口分别落地 + 未加载成功禁止提交 |
| MA-538 | P2 | fixing（2026-12-11：DTO 加 merchantId + doUpdateProfile 单商户分支 + 403 越权拦截 + 审计只记该商户；openapi schema 补字段；前端弹层商户选择器；钉测 MerchantPortalProfileScopeTest 3 绿；未提交/未部署/未实机） | merchant-mp `pages/mine` + `MerchantPortalService` | 编辑资料回填只取 `merchants[0]`，保存却**覆盖账号下全部绑定商户**：后端 `doUpdateProfile` 遍历 allowed 全集写同一组值，多商户账号保存后 B/C 的告警联系人被静默覆盖成 A 的值 | 商户端审查 R3 / 2026-12-11 | 证据：`MerchantPortalService:440-469`（遍历全写）；`mine.vue` `openProfileEdit`（只取 [0]）。修法：带 merchantId 只改一个商户（不带=兼容旧行为）；CB-079 结论⑥ |
| MA-539 | P2 | fixing（2026-12-11：submit 进入即快照 code 全程使用 + 输入框/扫码按钮 submitting 期间禁用；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/jiangyi-capture` | 采集提交在途改条码，照片被传到**新条码**：守卫只在上传前判一次，8 张串行上传期间输入框仍可编辑 → 后几张+最终提交落到新条码（A 商品实拍图当成 B 商品采集图） | 商户端审查 R3 / 2026-12-11 | 证据：`jiangyi-capture.vue:10`（输入框未禁用）、`:202`（只判一次）、`:212/214`（每轮重读 barCode）。修法：快照条码 + 提交期间禁用输入 |
| MA-540 | P2 | fixing（2026-12-11：切周期/货柜时清空 analytics/settlement（emptyAnalytics/emptySettlement），不再回落上一口径；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/business` | 切周期/货柜后请求失败，**新标签下渲染旧数据**：`coalesceBusinessBundle` 在 analytics 失败时回落 `prevAnalytics`，而 `days`/`selectedDeviceId`/标题已即时更新；error-state 又被 `error && !topSkus?.length` 挡掉 → 商户拿错口径的营收/毛利做判断 | 商户端审查 R3 / 2026-12-11 | 证据：`business.vue:26-30`（error-state 门）、`:415-463`（load 不清 analytics）、`:465-469`（changeDays）；`business-load.ts:30-41`（回落 prev）。修法：切周期/货柜先清 analytics 或随数据存口径 |
| MA-541 | P2 | fixing（2026-12-11：金额判据改 dataFeeBasis——`deviceIndex>0 && basis==='MERCHANT'` 才显示「商户级」，DEVICE/全部设备显示真实金额；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/bills` | 流量费按柜机筛选时仍无条件显示「商户级」，**藏掉后端已恢复的 device 维度真实金额**：后端 `dataFeeBasis` 已是 DEVICE/MERCHANT/NONE 三值，L70 说明用了 basis，L57 金额却仍用 `deviceIndex > 0` 判 → DEVICE 时真实金额被藏，利润对不平 | 商户端审查 R3 / 2026-12-11 | 证据：`MerchantFinanceService:411-437`（dataFeeBasis）、`MerchantMonthlyBillDto:35`；`bills.vue:56-58`（金额仍用 deviceIndex）、`:70`（说明用 basis）。修法：`dataFeeBasis === 'MERCHANT' ? '商户级' : money(dataFeeCents)` |
| MA-542 | P2 | fixing（2026-12-11：canView 由 false 变 true 后 nextTick + walletRef.reload() 补加载；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/wallet` | 钱包页冷启动**静默空白**：`WalletPage` 初始加载在组件 `onPageShow`，而 `wallet.vue` 用 `v-if="canView"` 延迟挂载（冷启动 me=null）→ 组件在页面 onShow 之后才挂载，`onPageShow` 不触发 → `load()` 永不执行，只剩导航栏，仅下拉能救 | 商户端审查 R3 / 2026-12-11 | 证据：`WalletPage.vue:710-713`（onPageShow 加载）；`wallet.vue:2`（v-if=canView）、`:40-52`（onShow 只 refresh 不 reload）。修法：canView 成立后页面显式 `walletRef.reload()` 或不阻塞挂载 |
| MA-543 | P2 | fixing（2026-12-11：submitWithdraw 前 await refreshMerchantMe，不可知时不放行；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/line-wallet` | 线长钱包无权限门闩 + 提现权限判定早于 me 加载 → 误报「没有提现权限」：`hasPerm(me.value)` 在 me=null 时恒 false，本页无 `canView`/`onShow`/`refreshMe` | 商户端审查 R3 / 2026-12-11 | 证据：`line-wallet.vue:1-22`（无 gate/无 refreshMe）；`WalletPage.vue` submitWithdraw `hasPerm(me.value, requiredPerm)`。修法：提交前 await refreshMe（失败按权限不可知）+ 补 canView 门闩 |
| MA-544 | P2 | fixing（2026-12-11：deviceReports 失败回 null → 保留原 deviceReports 与 selectedDeviceId，不跑 pickDefaultCabinet；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/business` | 货柜列表请求失败**静默把已选货柜重置成「全部货柜」**：`deviceReports` 失败→`[]`→`pickDefaultCabinet` 把 `selectedDeviceId` 清成 ''→`analytics(days, undefined)` 变全店口径，选择器整块消失 | 商户端审查 R3 / 2026-12-11 | 证据：`business.vue:427-435`（softFallback [] → pickDefaultCabinet）、`:365-377`（清空 selectedDeviceId）。修法：列表失败时保留原 selectedDeviceId 或显式提示降级 |
| MA-545 | P2 | fixing（2026-12-11：头部按 Tab 区分——盘点 Tab 显示「近 14 天记录」对齐后端默认窗口；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/tally-records` | 头部写死「近 30 天记录」，但**盘点 Tab 实际只有 14 天窗口**（后端 `listDeviceOpsEvents` 默认近 14 天，MA-010），配货 Tab 才是 30 天 → 商户查 20 天前的盘点得「暂无盘点记录」误判没盘过 | 商户端审查 R3 / 2026-12-11 | 证据：`CompetitiveGapService:450/496`（默认 14 天）；`tally-records.vue:212`（头部写死 30 天）、`:88`（盘点无 days 参数）。修法：按 Tab 分别标注窗口或给盘点接口补 days |
| MA-546 | P2 | fixing（2026-12-11：新增 isPullOff 对齐后端三值 PULL_OFF\|REMOVE\|PULL，符号/颜色/标签统一；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/tally-records` | 历史下架行类型（REMOVE/PULL）被当成上架，**数量符号与颜色反了**：后端 `isPullOffType` 认 `PULL_OFF|REMOVE|PULL` 三值，前端只认 `PULL_OFF` → REMOVE/PULL 渲染成绿色「+N」 | 商户端审查 R3 / 2026-12-11 | 证据：`MerchantInventoryPortalService:574-577`（三值）；`tally-records.vue:248/252-253`（只认 PULL_OFF）。修法：抽 isPullOff(lineType) 对齐后端三值再决定符号/颜色 |
| MA-547 | P2 | fixing（2026-12-11：已有任务时刷新失败加非阻塞提示条，不再静默；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/replenishment` + `useReplenishmentList` | 补货任务列表刷新失败**完全静默**：catch 只写 `loadError` 不 toast（注释称横幅承载），但 error-state 被 `loadError && !allTasks.length` 挡掉 → 已有任务时刷新失败无任何 UI，轮询每 10s 静默重试 | 商户端审查 R3 / 2026-12-11 | 证据：`useReplenishmentList.ts:237-242`（不 toast）；`replenishment.vue:89-94`（error-state 门 `!allTasks.length`）。修法：去掉长度门或加非阻塞「刷新失败」提示条 |
| MA-548 | P2 | fixing（2026-12-11：prep-list/prep-generate 入口先 await refreshMe，permUnknown 时显「权限不可知」而非「无权限」；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/prep-list` / `prep-generate` | 备货两页权限判定不依赖 me 加载 → 弱网**永久误报「无补货权限」**：`canRequest=hasPerm(me.value)`，冷启动 me 必为 null，`onShow` 无 `await refreshMe()`，按钮禁用+红字谎称无权限且无重试入口 | 商户端审查 R3 / 2026-12-11 | 证据：`prep-list.vue:265`（只取 me）、`:316-322`（onShow 无 refreshMe）；对照 `self-replenish.vue:184-198`（有正确范式）。修法：入口先 await refreshMe + `!meFromServer` 显「权限不可知」 |
| MA-549 | P2 | fixing（2026-12-11：toView 按 deviceId+skuId 保留上一轮 qty（钳到新建议量）与勾选态；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/prep-list` | onShow/下拉刷新**把用户已下调的确认量与勾选全部重置**：`toView` 每次从零构造（`qty: suggestQty`、`checked: items.length>0`）→ 用户下调后切页返回/下拉即回落建议量并重新全勾，直接点确认会按建议量建任务+扣分仓库存 | 商户端审查 R3 / 2026-12-11 | 证据：`prep-list.vue:316-341`（onShow/下拉 loadAll）、`:354-385`（toView 重建）。修法：toView 按 deviceId+skuId 合并保留上一轮 qty（钳到新 suggestQty）与 checked |
| MA-550 | P2 | fixing（2026-12-11：loadCreate 按 skuId 保留 selected/qty；hydrateReceiveLines 按行键保留用户已改的实收数/批次/效期（原快照不动）；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/purchase` | 下拉/切页签**清空已选商品与已填实收数/批次/效期**：`loadCreate` 重建 `skuLines`（`selected:false, qty:0`）、`loadOrders` 每次 `hydrateReceiveLines` 重置实收/批次/效期 → 未注意直接确认收货会按全额入库（账实漂移） | 商户端审查 R3 / 2026-12-11 | 证据：`purchase.vue:386-394`（loadCreate 重建）、`:419-422`（loadOrders 重 hydrate）、`:538-554`（onShow/下拉触发）。修法：刷新按 skuId/lineId 合并保留用户已编辑字段 |
| MA-551 | P2 | fixing（2026-12-11：deviceDetail 读失败不再退回孤儿建议，保留旧草稿 + 显式报错；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/self-replenish` | 台账读取失败**静默降级成「孤儿建议」骨架，重新引入已下架 SKU**：`deviceDetail` 失败回 `null` 且 `silent:true` → `onShelfInventoryRows(null)`→null→走 `appendOrphanSuggestions`（其注释明写会灌入已下架/演示商品）→ 全勾预填，一键提交即为不在架商品建任务并扣库存 | 商户端审查 R3 / 2026-12-11 | 证据：`self-replenish.vue:232-241`（silent 降级）；`self-replenish-draft.ts:58-89`（null→orphan，注释警告）。修法：失败不静默降级，保留旧草稿并提示「在架商品读取失败」 |
| MA-552 | P2 | fixing（2026-12-11：devices() 失败保留旧列表；loadDraft 同柜刷新保留 qty/勾选、换柜重置；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/self-replenish` | 下拉刷新重置草稿；柜机列表失败**清空整张表单落到假空态**：devices() 失败→`[]`→`loadDraft` 清空 `draftLines` → 页面显示「该柜机暂无在架商品（商品已下架或柜内无台账）」假陈述，手填数量一并消失 | 商户端审查 R3 / 2026-12-11 | 证据：`self-replenish.vue:174-176`（下拉 bootstrap）、`:203-207`（devices 失败清空）、`:218`（无 deviceId 清草稿）、`:241`（重建草稿）。修法：失败保留旧 devices/草稿；loadDraft 按 skuId 合并保留已改 qty |
| MA-553 | P2 | fixing（2026-12-11：jiangyiGatherStatus 失败不再写缓存 false，下次选中重查；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/replenishment` | 将邑采集状态查询失败被**永久缓存成「非开门柜」**，台账封顶与收敛全部失效：`!== undefined` 守卫=写过一次不再查，`.catch` 把 404/超时/500 一律写 `false` → 该柜当货道柜，`increaseLineQty` 不走 headroom 封顶，操作员能把数量加到远超台账上限，提交才吃 400 | 商户端审查 R3 / 2026-12-11 | 证据：`replenishment.vue:490-505`（守卫 + catch 一律 false）。修法：仅明确 404/非将邑才兜底 false，传输类错误不写缓存 |
| MA-554 | P2 | fixing（2026-12-11：四源改静默 src（轮询不弹 toast）+ 全失败时置 error、保留旧 items、不调 setAlertsTabBadge；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/alerts` | 待办页轮询每 10 秒弹错误 toast；全源失败时落「暂无待办」假空态并**抹掉 tab 角标**：四路 `softFallback` 未传 `{silent:true}`（轮询路径会 toast），全失败时 `Promise.all` 不 reject→`error` 永不置位→`setAlertsTabBadge(0)` 对外宣称「没有待办」 | 商户端审查 R3 / 2026-12-11 | 证据：`alerts.vue:308-331`（softFallback 无 silent）、`:357-359`（items=[] → badge 0）、`:360-365`（catch 永不进）。修法：轮询路径传 silent；全失败置 error、保留旧 items、不调 setAlertsTabBadge |
| MA-555 | P2 | fixing（2026-12-11：switchTab 先清 list/listTotal 并置 loading；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/disputes` | 切 Tab 不清旧列表；权限刷新失败时旧 Tab 数据顶着新 Tab 标题常驻且不报错：`switchTab` 不清 list 不置 loading，`refreshDisputesMerchantMe` 失败只写 error 不清 list，error-state 又被 `error && !list.length` 挡 → 商户把待审工单当成已结案 | 商户端审查 R3 / 2026-12-11 | 证据：`disputes.vue:490-493`（switchTab）、`:503-521`（失败不清 list）、`:611`（列表非空不置 loading）。修法：switchTab 先清 list/置 loading |
| MA-556 | P2 | fixing（2026-12-11：卡片可见性改 `canPortalOverview && canAlerts`；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/home` + `useHomeWorkbench` | 首页「待审核争议/退款单/库存偏低/临期提醒」对无 `alerts:view` 的角色**恒为 0**（假空）：卡片可见性用 `canPortalOverview`（portal:access），四个数字却用 `canAlerts`（alerts:view）→ 有 portal:access 无 alerts:view 的角色（如客服）卡片可见全 0，点进去却能看到真实待审争议（同屏矛盾） | 商户端审查 R3 / 2026-12-11 | 证据：`useHomeWorkbench.ts:94`（canPortalOverview）、`:344-350`（四数用 canAlerts）。修法：卡片可见性改 `canPortalOverview && canAlerts` |
| MA-557 | P2 | fixing（2026-12-11：fetchHomeProfile 非静默失败改为抛出，让 load() 置 error（去权缓存仅用于展示名）；type-check/vitest 绿；未提交/未部署/未实机） | merchant-mp `pages/home` + `useHomeWorkbench` | 首页 profile 拉取失败被完全吞掉 → 降级成「只有页头+公告条」的空白页且 `error` 永不置位：`fetchHomeProfile` catch 返回去权缓存（不抛），bundle 全 softFallback → `load()` 的 catch 永不触发，所有 `canXxx`=false，卡片全消失，用户无法区分「没权限」和「网断了」 | 商户端审查 R3 / 2026-12-11 | 证据：`useHomeWorkbench.ts:241-257`（catch 吞异常返回去权缓存）、`:456-482`（catch 永不进）。修法：profile 失败把错误交给 load() 置 error（缓存仅用于展示名） |
| MA-558 | P2 | fixing（2026-12-11：refreshMe 失败时用 merchantBindingState 的 unknown 文案（不再误报「未绑定」）+ 跳过 loadOrgContext（不再清掉用户已保存的组织选择）；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/mine` | 资料加载失败被显示成「未绑定」，并顺手**清掉用户已保存的组织选择**：`me.value` 为 null 时用 `{}` 兜底 + `formatMerchantNames(undefined,'未绑定')`；`loadOrgContext` 在失败时把 merchants 当空表 → `setOrgFilter('')` 物理删除持久化组织过滤 | 商户端审查 R3 / 2026-12-11 | 证据：`mine.vue:458-471`（loadOrgContext 清 org）；onShow refreshMe 失败仍调 loadOrgContext。修法：失败跳过清理分支 + 用 merchantBindingState() 的 unknown 文案 |
| MA-559 | P2 | fixing（2026-12-11：refreshPrivacyGate 返回 Promise（mp 分支异步），login.vue await 落定后再判 showPrivacy；consumer-mp type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/login` | 隐私同意闸门在小程序端失效（异步竞态）：`refreshPrivacyGate()` 未 await 就同步读 `showPrivacy.value`，mp 分支是异步（`void shouldShowMpPrivacyConsent().then(...)`）→ `!showPrivacy` 恒真 → 未同意即 `switchTab` 进首页，且 mp 端 request 层不拦 → 同意前已发 `/merchant/me` 及首页聚合请求 | 商户端审查 R3 / 2026-12-11 | 证据：`login.vue:146-155`（未 await + 同步读）；`use-privacy-consent.ts:13-24`（mp 分支异步、H5 同步）、`:17`（mp 端 request 层不拦）。修法：跳转放到 Promise 回调里 |
| MA-560 | P2 | fixing（2026-12-11：停用走 canDisable、启用走 canEdit（对齐后端 users:disable / users:edit）；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/team` | 「重新启用」前端按 `merchant:users:disable` 判、后端按 `merchant:users:edit` 鉴：两个按钮都挂在 `canDisable` 下 → 只有 disable 权限的角色看到「重新启用」吃 403，只有 edit 权限的角色完全看不到启用入口 | 商户端审查 R3 / 2026-12-11 | 证据：`team.vue:150-163`（两按钮同门）、`:183-184`（canEdit/canDisable 分开）；后端 `MerchantPortalController` 停用 disable/启用 edit。修法：拆成停用 canDisable、启用 canEdit |
| MA-561 | P3 | fixing（2026-12-11：reset 时清空 list 并置 loading；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/splits` | 切 Tab/清定位不清旧列表，新 Tab 标签下短暂显示旧 Tab 数据：`if (!list.value.length) loading.value = true`（列表非空既不置 loading 也不清 list），资金页易被当成真实数据 | 商户端审查 R3 / 2026-12-11 | 证据：`splits.vue:261-266`。修法：switchTab/clearFocusOrder 时清 list 或置 loading |
| MA-562 | P3 | fixing（2026-12-11：refreshMe 单独 try/catch + meFromServer 判「权限不可知」，服务端态已知时继续发请求不清空；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/splits` | `refreshMe()` 失败即清空列表并整页报错，不区分「权限不可知」：`catch` 直接 `list.value=[]`+error，即使服务端态已存在、列表本可正常拉取（对照 bills/business 用 meFromServer 区分） | 商户端审查 R3 / 2026-12-11 | 证据：`splits.vue:268-293`。修法：refreshMe 失败且 meFromServer 为 true 时继续用既有权限发请求 |
| MA-563 | P3 | fixing（2026-12-11：devices() 失败保留旧列表；无权限分支补 loading=false + bill=null；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/bills` | 设备列表失败静默把已选设备回落「全部设备」；无权限分支不复位 loading：devices() 失败→`[]`→下标越界重置为 0 并重拉（口径变了）；`!canView` 分支不清 bill、不复位 loading（在途 load 的 finally 因 seq 跳过 → loading 永久 true） | 商户端审查 R3 / 2026-12-11 | 证据：`bills.vue:188-201`（loadDevices 回落）、`:228-231`（无权限不复位 loading）。修法：失败保留 deviceIndex；无权限分支补 `loading=false; bill=null` |
| MA-564 | P3 | fixing（2026-12-11：新增 groupMultiUnit，多单位时三处合计显示「多单位」不再相加；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/prep-list` / `prep-generate` | 柜级合计把不同单位 SKU 直接相加、只标第一行单位：`groupUnits` 逐项 `sum + item.qty` 不分单位，`groupUnit` 只取 `items[0].unit` → 「合计 37支」实为 20 支 + 17 瓶 | 商户端审查 R3 / 2026-12-11 | 证据：`prep-list.vue:422-424`（groupUnits）、`prep-generate.vue:240-255`。修法：按 unit 分组分别合计并各自标注 |
| MA-565 | P3 | fixing（2026-12-11：提交失败文案追加「若此前有提交超时，请先到单据核对，勿直接重提」提示；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/purchase` | 超时后改量重提会落到「两张采购单」：首次提交超时（服务端可能已建单）→ 改量重提 → 后端回放核对内容指纹不一致 409 → 前端当业务失败清幂等键 → 再点一次用新键建出第二张单 | 商户端审查 R3 / 2026-12-11 | 证据：`purchase.vue:543-544`（键生成）+ catch 对非传输错误清键；后端 `ProcurementServiceTest.createSatellitePurchaseOrder_replayRejectsPackBatchAndExpiryChanges`（409）。修法：保留键的同时记录明细指纹，改量重提显式提示核对 |
| MA-566 | P3 | fixing（2026-12-11：dueText 改用 formatDateTimeShort 统一东八区；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/alerts` | 「截止时间」用设备本地时区，与全端东八区口径不一致：`dueText` 用 `getMonth/getDate/getHours/getMinutes`，其它页走 `formatDateTimeShort`（强制 UTC+8） | 商户端审查 R3 / 2026-12-11 | 证据：`alerts.vue:205-212`。修法：改用 `formatDateTimeShort(dueAt)` 统一东八区 |
| MA-567 | P3 | fixing（2026-12-11：video 加 @error=onVideoError 提示地址过期；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/disputes` | 详情抽屉录像无 `@error`/重试，预签名过期后黑屏无提示：地址在 onDetail 一次性签发，将邑 TTL 900s，过期后小程序 video 黑屏且无错误态/重试入口 | 商户端审查 R3 / 2026-12-11 | 证据：`disputes.vue:211-220`（无 @error）；对照 `pages/video/video.vue:187-195` 有 onVideoError+重载。修法：加 @error 提示并重新拉详情换新预签名 |
| MA-568 | P3 | fixing（2026-12-11：移除恒不渲染的 lastMessage 死行；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/disputes` | 列表卡「最新消息」永不显示：模板渲染 `item.lastMessage`，但后端 `MerchantDisputeSummaryDto` 无该字段（前端自行加在类型上）⇒ 恒 undefined | 商户端审查 R3 / 2026-12-11 | 证据：`disputes.vue:59-61`；`MerchantDisputeSummaryDto`（ticketId/sessionId/deviceId/reason/status/orderId/category/deviceName，无 lastMessage）。修法：后端列表 DTO 补字段，或删该行与伪字段 |
| MA-569 | P3 | fixing（2026-12-11：已有 order 时刷新失败 showError 提示「显示的是上次数据」；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/order-detail` | 刷新失败静默保留旧快照、下拉无任何反馈：catch 有 `if (!order.value)` 守卫，已有 order 时整段跳过（不置 error、不 toast），而退款金额/状态恰是后端异步推进 | 商户端审查 R3 / 2026-12-11 | 证据：`order-detail.vue:327-331`。修法：已有 order 时用非阻塞提示「刷新失败，显示的是上次数据」 |
| MA-570 | P3 | fixing（2026-12-11：争议行跳转透传 ticketId 深链；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/alerts` | 待办「争议」行点击后丢 ticketId，落到争议列表而非该工单：`handleItem` 入参有 ticketId，但跳转 `/pages/disputes/disputes` 未透传（争议页支持 `?ticketId=` 深链） | 商户端审查 R3 / 2026-12-11 | 证据：`alerts.vue:381-400`（L399 navigateTo 无 ticketId）。修法：按 `item.ticketId` 拼深链 |
| MA-571 | P3 | fixing（2026-12-11：分页提示改「共 N 条，已加载 M 条」（消除与 hasMore 的矛盾）；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/disputes` | 列表底部分页提示自相矛盾「共 N 条，已全部加载」：`hasMore`（`list.length<total && items.length>=pageSize`）与 `listTruncated`（`listTotal>list.length`）判据不同，某页返回不足 PAGE_SIZE 时同时满足「显示行数 < total」+「已全部加载」 | 商户端审查 R3 / 2026-12-11 | 证据：`disputes.vue:74-77`；`utils/dispute-list.ts:76`。修法：两判据互斥或文案改「共 N 条，已加载 M 条」 |
| MA-572 | P3 | fixing（2026-12-11：文案按 canManage 渲染 + 无权限点击给「无成员管理权限」提示；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/team` | 停用成员行无条件显示「点击可重新启用」，无管理权限者点了没反应：`openManage` 对 `!canManage` 静默 return，但模板对 INACTIVE 行无条件渲染该承诺文案 | 商户端审查 R3 / 2026-12-11 | 证据：`team.vue:251-252`（openManage 静默 return）、`:45`（无条件文案）。修法：文案与可点态按 canManage 渲染，或点击给「无成员管理权限」提示 |
| MA-573 | P3 | fixing（2026-12-11：onShow 改 await load() 拿到真实权限后再同步开关；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/home` | `syncUseStockingList()` 在 me 加载前被权限门掉，冷启动不生效：`if (!canReplenishment.value) return` + onShow 里 `void` 调用（me 未就绪）⇒ 关闭该开关的商户冷启动首页仍显示备货单入口 | 商户端审查 R3 / 2026-12-11 | 证据：`home.vue:397-405`（门闩）、`:472`（void 调用）。修法：放到 load() 成功后或挂 canReplenishment 的 watch |
| MA-574 | P3 | fixing（2026-12-11：canSeeRevenue 改走 hasPerm 支持通配；type-check 绿；未提交/未部署/未实机） | merchant-mp `pages/devices` | `canSeeRevenue` 用数组 `includes` 绕过 `hasPerm`，通配授权时今日收入不显示：同文件 canListDevices/canReplenishment 都走 hasPerm（支持 `merchant:reports:*` 通配），它却精确 `includes` | 商户端审查 R3 / 2026-12-11 | 证据：`devices.vue:189-191` vs `:193-194`。修法：统一 `hasPerm(me.value, 'merchant:reports:view')` |
| MA-575 | P3 | fixing（2026-12-11：有列表时刷新失败保留 error（不再显式清空），旧列表不丢；consumer-mp type-check 绿；未提交/未部署/未实机） | `packages/shared-uni` `announcements`（公告页共用） | 刷新失败时错误态被 `!list.length` 挡掉，有列表时**显式清空 error** → 保留旧数据且零提示 | 商户端审查 R3 / 2026-12-11 | 证据：`announcements.ts:41-48`（else 分支 `error.value = ''`）。修法：保留旧数据的同时 toast 一次失败或加 banner |
| MA-576 | P2 | fixing（2026-12-11：4 个开关+保存按钮按 `hasPerm(me,'merchant:replenishment:request')` 禁用并给「仅可查看/网络不可知」区分文案；save/onFlagChange/onReplenishInputTypeChange 加权限守卫；**门禁 `check:mp-write-page-perm`**（调写 API ⇒ 整页需权限表达，按 merchant-api 函数→method 建表；7 例自测含真实注入；自助写 6 个函数有后端注解依据）；vue-tsc 绿、vitest 311 绿；未提交/未部署/未实机） | merchant-mp `pages/ops-config` | 保存补货配置不判 `merchant:replenishment:request` 细门——前端开关/保存按钮无权限守卫，无 request 权限者能拨动开关，点保存才被后端 403 | 商户端补审 / 2026-12-11 | 证据：`ops-config.vue:119-152`（save/onFlagChange 无 hasPerm）；后端 `MerchantPortalService.java:222-231` 强制 requirePermission，现网 view/request 同授故潜伏。修法：模板按 hasPerm 禁用开关+保存按钮，save/onFlagChange 加守卫兜底 |
| MA-577 | P3 | fixing（2026-12-11：onFlagChange/onReplenishInputTypeChange 加 `saving` 守卫 + 模板 `:disabled="saving \|\| !canConfigure"`，保存在途拨动不再被 `cfg=saved` 回滚；vue-tsc 绿；未提交/未部署/未实机） | merchant-mp `pages/ops-config` | 保存在途时仍可拨动配置开关，保存响应 `cfg.value = saved` 把在途改动静默回滚（用户拨了等于没拨） | 商户端补审 / 2026-12-11 | 证据：`ops-config.vue:119-123`（onFlagChange 只判 !cfg 不判 saving）、`:133-145`（响应 cfg.value=saved 覆盖在途值）。修法：onFlagChange/onReplenishInputTypeChange 加 `if (saving.value) return`，saving 期间禁用开关 |
| MA-578 | P3 | fixing（2026-12-11：失败文案改取后端 `reason` 去「该片」前缀后拼接（生成或上传失败 / 播放地址签发失败），无 reason 兜底「不可播放」，零片不再误报失败；vue-tsc 绿；未提交/未部署/未实机） | merchant-mp `pages/video` | 录像失败片数只按 `!playable` 计数，丢弃后端 `reason` 字段，把“播放地址签发失败”等一律显示成“生成或上传失败”，误诊误导商户报障 | 商户端补审 / 2026-12-11 | 证据：`video.vue:120`（filter(c => !c.playable)）、`:126-129`（失败文案写死）；后端 `OrderVideoClip.reason` 存在（`order-video-url.ts:74-81`）。修法：failedCount 按 reason 分桶，文案取后端 reason |
| MA-579 | P3 | fixing（2026-12-11：新增 `shared-uni/format.shanghaiDateKey` + `shanghaiParts`（含 weekday），`message-groups` 日键+「今天/昨天」改东八区；同族 8 文件 43 处（导出文件名/结算批次标题与星期/报表区间/要货批次号/活动弹窗今天键）全部改走共享口径；**门禁 `check:mp-local-date-parts`**（两棵 mp 树禁 `getFullYear/getMonth/getDate/getDay/getHours/getMinutes`，6 例自测含真实注入）；TZ=UTC 先复现红后绿；两端 vue-tsc 0 错、vitest 311+415 绿；未提交/未部署/未实机） | merchant-mp `utils/message-groups` + `pages/messages` | 消息按日分组用设备本地时区（getDate）做日桶 key，展示时间走 formatDateTimeMinute（强制 UTC+8），跨午夜消息日归属与显示日期分叉 | 商户端补审 / 2026-12-11 | 证据：`message-groups.ts:50-58`（dayKeyOfDate 本地时区）、`messages.vue:329-331`（展示 UTC+8）。修法：dayKeyOfDate 改用与 formatDateTimeMinute 同源的 UTC+8 取日 |
| MA-580 | P3 | fixing（2026-12-11：**两端共 65 处**（merchant 43 + consumer 22）全部改 `showLongError`——≤20 字仍 toast、>20 字走 modal 全文；**门禁 `check:mp-error-toast-truncation` 覆盖两棵 mp 树**（`showError` 首参含 `.message` 即红，9 例自测含两端真实文件注入）；两端 vue-tsc 0 错、vitest 311+415 绿；未提交/未部署/未实机） | merchant-mp `pages/messages` + consumer-mp 10 文件 | 消息列表加载失败直接 showError(e.message)，后端长错误（50 字级）被共享 toast 截成 19 字，商户看不到完整原因 | 商户端补审 / 2026-12-11 | 证据：`messages.vue:207-210`（catch 里 showError）；`shared-uni/notify.ts:31`（>20 字截 19 字）；已有 `showLongError`（同文件 59-77）。修法：load 失败改用 showLongError(e, “加载失败”) |
| MA-581 | P3 | fixing（2026-12-11 复核修正：只删真正不可达的 `MsgFilter.DISPUTE` 成员与 `matchBizFilter` 的 DISPUTE 分支；**不采纳「整段死代码」**——`bizTypeLabel` 的「争议」标签、`NOTIFICATION_NAVIGATORS.DISPUTE` 跳转、`OTHER` 排除表里的 DISPUTE 三处都在活路径上（争议通知仍在「全部」展示并可跳转），删了会让标签消失/点击不跳；并改为 `type MsgFilter = (typeof filters)[number]['key']`（filters as const）从类型上杜绝同类死筛选值——**用结构约束替代门禁**；vue-tsc 绿） | merchant-mp `pages/messages` | “争议”tab 已从 filters 移除，但 MsgFilter 类型/matchBizFilter/bizTypeLabel 仍留 DISPUTE 分支，深链也命中不了，整段为死代码 | 商户端补审 / 2026-12-11 | 证据：`messages.vue:87`（MsgFilter 含 DISPUTE）、`:104`/`:219`（DISPUTE 分支）；filters 数组（:89-99）无 DISPUTE；applyEntryQuery（:174）只 find filters。修法：删除 DISPUTE 死分支 |

| MA-582 | P3 | closed（2026-12-21 订正：2026-12-20 起该端点已**恢复为「首登强制改密」入口，不再删除**——`AuthInterceptor` 对 `mc` 令牌放行 `/merchant/password-change`，登录页强制改密态经 `changeMerchantPassword` 调用；删除会把 `must_change_password=true` 账号 403 锁死。控制器注释已同步改为恢复说明） | merchant-mp `pages/mine` + trade `MerchantPortalController` | 商户端改密能力下线后无替代入口：5c4b1f61 删除 `password-change` 页面/pages.json/前端端点注册，后端 `/merchant/password-change` 仍在（无权限注解的自助端点），商户登录是手机号+密码 ⇒ 现只能请管理员在团队页重置 | 商户端 R3 审阅 / 2026-12-11 | 证据：`git show 5c4b1f61`（删页面 109 行）；`MerchantPortalController.java:274` 端点仍在；前端 grep `password-change` 0 引用。二选一：① 恢复入口（复用被删页面）；② 确认永久下线 → 删端点 + 重生成 shared-types + 明确「联系管理员」文案。~~2026-12-11 已拍板 ②~~ → **2026-12-20 因首登强制改密恢复入口①**：持 `mc` 令牌账号必须能自助改密；端点、白名单、登录页强制改密态为闭环，不得按旧注释清理 |

| MA-583 | P2 | fixing（2026-12-11：`feature-flags` 加 5min TTL + `force`（10s 节流）；充值/结果页改 `{ force: true }`；补 TTL/force 两例钉测；consumer vitest 419 绿） | consumer-mp `utils/feature-flags` + `pages/recharge` / `pages/result` | 公开配置改走进程级永久缓存（`if (cache) return cache`），而缓存里含资金字段（充值/退款限额、`wechatRechargeEnabled`、`*PayLive`）⇒ 运营止血（关微信充值）或调限额后，已热缓存用户不重启小程序就一直用旧值展示并发起支付 | 消费端 R3 审阅 / 2026-12-11 | 证据：`feature-flags.ts:30` 无 TTL；`recharge.vue:535-556` 读 7 个资金字段。修法：TTL + 支付页强制刷新（单源，不在页面另写直连） |
| MA-584 | P2 | fixing（2026-12-11：`flushQueue` 改为返回同一个进行中 Promise；`report` 有积压时等补发结束再发当前事件；补顺序钉测 [1,2,3]） | consumer-mp `utils/placement-event-queue` | 已登录且有积压时 `void flushQueue(); sendNow(item)`：flush 在首个 await 处让出，**只有队首**保证先发，当前事件会抢在 `pending[1..]` 前（注释却写「按入队顺序」）⇒ 依赖到达顺序/序号的后端会乱序 | 消费端 R3 审阅 / 2026-12-11 | 证据：`placement-event-queue.ts:86`。修法：串行化「补发完成 → 发当前」 |
| MA-585 | P3 | fixing（2026-12-11：命中已存键时 `ensureIndexed` 补写索引且不清扫；补钉测「索引丢失后新建别的键不会删掉在途键」） | consumer-mp `utils/redeem-idempotency` | 命中已存键时直接返回、不维护索引；而 `sweepOrphans` 会删「不在索引里」的键 ⇒ 索引写失败/部分丢失时，在途兑换意图键会在别的兑换项新建键时被清扫 ⇒ 重试换新键 ⇒ 服务端幂等失效，重复扣积分发券（资损） | 消费端 R3 审阅 / 2026-12-11 | 证据：`redeem-idempotency.ts:89`（命中 return）、`:53`（sweep）。修法：命中也补索引 |
| MA-586 | P3 | fixing（2026-12-11：兜底混入 `Math.random()` 并注释明示「非密码学强度、池就绪即恢复 CSPRNG」；`secure-id` 单测 50 例唯一性仍绿） | consumer-mp `utils/secure-id` | 平台 CSPRNG 池未就绪时，兜底随机串由 `Date.now + 自增序号` 派生，同毫秒内可预测（幂等键可被猜到）；仅冷启动头几毫秒命中，风险有限 | 消费端 R3 审阅 / 2026-12-11 | 证据：`secure-id.ts:129-135`。修法：补熵 + 明确强度边界 |
| MA-587 | P1 | fixing（2026-12-11：新增 `amountsDiffer`；仅 `settledCents` 不同 ⇒ `LOW` + 「口径回填，无需月结调整单」，发生额不同才 `HIGH` 迟到分账；补「仅 settled 差异」钉测；`MerchantSettlementBillRebuildTest` 16 例全绿） | trade `MerchantSettlementBillService` | 结算漂移检测上线即会误报：`buildRows` 已把「已结算」判据从字面量 SUCCESS 改成 `MERCHANT_CREDITED`（含 LEDGER_ONLY/SETTLED），而 `drifted` 仍把 `settledCents` 纳入比较 ⇒ 存量已确认账单（旧快照 settled=0）在首跑被判「迟到分账 HIGH」，detail 还写「差额须走月结调整单」——运营会据此做一笔并不存在的调账 | 商户端 R3 审阅 / 2026-12-11 | 证据：`MerchantSettlementBillService.java:426`（新口径）、`:375`（settled 参与比较）、`scheduler:71`（窗口驱动）；本地库 CONFIRMED=0 故未能实证触发，属**条件触发的存量差异**。修法：区分口径回填与真迟到分账（severity+文案），复用类型避免动异常字典 |
| MA-588 | P2 | fixing（2026-12-11：`check:audit-gates` 拆为 part1(165 步/5982 字符)+part2(76 步/2747)；执行器递归展开子链；接线门禁下限 5→2 并写明原因；corepack 过时注释更正为「命令行超长」；本地实跑 241 门禁全绿） | 仓根 `package.json` + `scripts/run-audit-gates.mjs` + `scripts/check-audit-gates-wiring.mjs` | 聚合链是 241 步、8733 字符的单行命令，超过 Windows cmd 8191 上限 ⇒ 本机 `pnpm check:audit-gates` 直接「命令太长」跑不起来；逃生注释却把原因写成 corepack 路径（已过时）⇒ 新增门禁若只挂聚合链，本机无法验证 | 门禁工具链审阅 / 2026-12-11 | 证据：实测 8733 字符/241 步；`check-audit-gates-wiring.mjs:278` 旧注释。修法：拆子链 + 递归执行器（保持 CI 语义与可达性闭包） |
| MA-589 | P1 | fixing（2026-12-11：判据两处失效改结构性——Client 方法名允许小写、方法体改取匹配串自身 `{`；新增基线棘轮 R2「修完必须摘豁免」+ 扫描面下限 R3；`--self-test` 6/6 含「小写方法名」「if 开头方法体」两条真负向；trade-service 994 文件 1172 事务方法首跑出 5 处存量并逐条登记排期；未提交/未部署） | `scripts/check-tx-remote-call.mjs` + `scripts/tx-remote-call-baseline.json` | 事务内远程调用门禁**假绿**：① 方法名判据要求 `.` 后首字母大写（Java 全是 lowerCamelCase）⇒ Client 字段分支永不命中；② 方法体取「窗口内最后一个 `{`」⇒ 以 `if`/`try` 开头的方法只扫内层块、后半段远程调用被裁掉；旧 self-test 只断言「主扫描 0 违规」，属自证式假绿 | 门禁工具链审阅 / 2026-12-11 | 证据：旧 `:118` 大驼峰正则、旧 `:148` `lastIndexOf('{', m.index+500)`；修后实测 5 处命中（AdRevenueSync ×2、PayScore ×3）。修法：结构性判据 + 基线棘轮 + 补真负向夹具 |
| MA-590 | P2 | fixing（2026-12-11：`toMap` 两参数判据改按嵌套深度数顶层逗号（支持 prettier 折行）；补「折行两参数必须命中」「三参数 lambda 逗号不误报」两例；目录缺失不再静默跳过 + `MIN_JAVA_FILES=800` 扫描面下限；自测 4/4、实扫 994 文件绿） | `scripts/check-java-batch-query-safety.mjs` | 批量查询门禁两处失效：① `Collectors.toMap` 两参数正则用 `[^,)\s]+` 排除空白 ⇒ prettier 折行的主流写法全部漏判；② 扫描目录不存在时静默 `continue` ⇒ 目录改名/权限问题变成「0 文件 0 隐患 = OK」假绿 | 门禁工具链审阅 / 2026-12-11 | 证据：旧 `TOMAP_TWO_ARGS_RE`、旧 `if (!existsSync(dirPath)) continue`。修法：结构化顶层逗号计数 + 扫描面下限判红 |
| MA-591 | P2 | fixing（2026-12-11：移除整方法 `@Transactional`，二要素 vendor 核验挪到事务外；落库拆 `persistIdentityVerified` 短事务经 `self` 代理调用；`mvn -o -pl services/trade-service -am compile` 绿；未提交/未部署/未实机） | trade `LineManagerService#identityVerify` | 线长实名核验整方法 `@Transactional` 且在事务内调第三方二要素 vendor：外部核验成功而本地落库失败会留下「vendor 已核验、本地 verified=false」的不可回滚裂缝；同时事务全程占着数据库连接等外部 HTTP（F3 红线同族，MA-589 判据修好后首跑即命中） | 门禁工具链审阅 / 2026-12-11 | 证据：修前 `LineManagerService.java:302` 方法上有 `@Transactional`、`:320` 事务内 `identityVerifyClient.verify`；旧豁免条目见 `scripts/tx-boundary-channel-call-baseline.json`。修法：vendor 调用置于事务外，落库短事务 |
| MA-592 | P2 | fixing（2026-12-11：8 个门禁夹具全部由「只 import + 打印 loaded OK」换成真断言夹具——tx-remote-call 13 条 / batch-query 8 条 / n-plus-one 15 条 / device-cache 5 条 / dispute-video 5 条 / bulk-edit 6 条 / dto-rate 7 条 / perm-alignment 6 条；同批给门禁补 import 守卫，夹具 import 不再触发全树扫描；8 个门禁 test+self-test+主链实跑全绿） | `scripts/check-*.test.mjs`（8 个）+ 对应门禁导出 | 部分门禁 `.test.mjs` 是**空壳**（只有 `import {}` + `console.log('[wiring] ... loaded OK')`）：接线门禁按 sibling 文件存在即计入「带可执行夹具」，覆盖率被虚高；解析/判据退化时没有任何断言会红 | 门禁工具链审阅 / 2026-12-11 | 证据：8 个文件均为 wiring 壳（grep `wiring coverage 壳`）；`check-audit-gates-wiring` 只判 sibling 存在。修法：补真负向夹具 + 门禁尾部 main 守卫 |
| MA-593 | P2 | fixing（2026-12-11：`findMethodBodies` 改为在 `maskComments` 后的等长文本上切片；补「gate 只出现在注释里仍判红」负向；主链 2 个 resolve 方法仍全绿） | `scripts/check-dispute-video-gate.mjs` | 视频 review gate 门禁用**含注释**的方法体做 includes 判定 ⇒ resolve 方法里只要注释出现 `validateVideoReviewGate` 就算过闸，等于注释即豁免（假绿） | 门禁工具链审阅 / 2026-12-11 | 证据：修前 `:79` `const body = content.slice(...)`（content 未 mask）。修法：改用 masked 等长切片 |
| MA-594 | P3 | fixing（2026-12-11：删除 `.iterator().` 死判据（块范围只含空参数 `()`，永不可能命中）；抽出纯函数 `scanSource` 供夹具复用；`scan(dryRun)` 未用参数删除；补 main 守卫） | `scripts/check-java-n-plus-one.mjs` | 新增的 N+1 门禁三处判据卫生问题：`iterator` opener 的块范围只有 `()`（死判据，制造虚假覆盖率）；`run/scan` 无 import 守卫 ⇒ 夹具 import 即扫全树；`scan(dryRun)` 参数未使用 | 门禁工具链审阅 / 2026-12-11 | 证据：`loop openers` 第 4 条、`:191` 参数、文件尾 `main()` 无条件调用。修法：删死判据 + 导出 `scanSource` + 补 main 守卫 |
| MA-595 | P1 | fixing（2026-12-11：`flushing` 清空改挂到赋值之后（`task.then(clear, clear)` + 身份比对），空队列 flush 不再把状态钉在已完成的 Promise 上；补发失败时当前事件改为入队保序，不再插队直发；新增 3 例 vitest（含「空队列 flush 后仍能补发」回归）） | consumer-mp `utils/placement-event-queue` | **MA-584 引入的回归**：`flushing = (async () => { … finally { flushing = null } })()` 在空队列时任务同步跑完，finally 先于赋值执行 ⇒ `flushing` 永久为真；此后所有 `flush()` 直接返回旧的已完成 Promise，游客态积压**永不补发**。同时 `report` 在补发因队首失败提前结束时会立刻直发当前事件，插到未发事件前面（与注释「严格保序」相反） | 子代理审阅 / 2026-12-11 | 证据：最小复现 `flushing stuck? true`；`consumer-api.ts:199` 每次登录/续期无条件 `flush()`。修法：清空挂到赋值后 + 失败时入队保序 |
| MA-596 | P2 | fixing（2026-12-11：新增 `upgradeIfSeverityRaised`——去重命中已有 OPEN 卡时只升不降，升级时覆盖 severity/title/detail/SLA；降级复用旧卡不覆盖；补「LOW→HIGH 升级」「HIGH 不被 LOW 降级」两例，OpsExceptionConcurrencyTest 5 例全绿） | trade `OpsExceptionService#doReport` | 去重命中已有未关闭卡点直接返回旧卡，severity/title/detail 全不更新 ⇒ MA-587 的「口径回填 LOW / 真迟到分账 HIGH」分级对**已存在的卡**完全失效：同账期先落 LOW 后，第二天真有迟到分账仍显示 LOW，运营看不到该调账；反向旧 HIGH 也不会降级 | 子代理审阅 / 2026-12-11 | 证据：修前 `:113` `.map(this::toDto)` 命中即返回。修法：按严重度单向升级并覆盖文案 |
| MA-597 | P2 | fixing（2026-12-11：落库改为事务内 `requireManager` + `findByIdForUpdate` 重读用户并校验换绑，参数不再携带事务外 `UserInfo` 快照；`mvn compile` 绿） | trade `LineManagerService#persistIdentityVerified` | 短事务里用的是 vendor 调用**之前**读到的 `UserInfo` 快照整行 `updateById`：外部 HTTP 窗口内的并发资料/状态改动会被旧值静默写回；且未校验线长在窗口内是否被换绑到别的用户 | 子代理审阅 / 2026-12-11 | 证据：`identityVerify` 事务外 `selectById` → `persistIdentityVerified` 直接 `updateById(user)`。修法：事务内行锁重读 + 换绑校验 |
| MA-598 | P3 | fixing（2026-12-11：调度摘要改为「已确认账期差异 N 单（含口径回填，按异常台 severity 分级处理）」，不再统一写成「迟到分账差异」） | trade `MerchantSettlementBillScheduler` | 调度摘要把 LOW（口径回填）与 HIGH（真迟到分账）都计入「已确认账期迟到分账差异 N 单」⇒ 运营照摘要去开调整单，仍是 MA-587 要消除的误导 | 子代理审阅 / 2026-12-11 | 证据：`MerchantSettlementBillService:354` 两类都 `reported++`，`:366` 只回一个计数。修法：摘要不承诺全是迟到分账（分级以异常台 severity 为准） |
| MA-599 | P3 | fixing（2026-12-11：`METHOD_RE` 允许 `throws` 子句；能力探测豁免收窄为**零参** `is/has/get/resolve`（带参 `getPhoneNumber(code)` 必须命中）；同批给 HTTP 分支补零参 getter 豁免（`restTemplate.getMessageConverters()` 不再误报）；补 throws / 带参 getter / Rest getter / Rest exchange 四例，夹具 17 条断言、主树 1173 个事务方法仍 5 处基线） | `scripts/check-tx-remote-call.mjs` | 判据残余漏洞：① 方法签名要求 `)` 后直接 `{`，带 `throws` 的事务方法整段漏扫（实测 1 处）；② 按前缀整类豁免 `get/is/has/resolve`，带参的 `weChatMiniAppClient.getPhoneNumber(code)` 等真实远程调用会被漏报；③ HTTP 分支对零参 getter 存在误报面 | 子代理审阅 / 2026-12-11 | 证据：`MerchantReplenishmentService.java:598-600` throws 方法；`AuthService.java:289` getPhoneNumber。修法：throws 可选 + 零参豁免（Client/HTTP 两分支同口径） |
| MA-600 | P3 | fixed（2026-12-11：新增 `MIN_DTO_FILES=150` 扫描面下限 + 目录缺失留痕，与 batch-query 同口径；夹具补 2 条扫描面断言（9 条），主链 209 个 DTO 绿；**本地复验通过**（夹具 9 条 + 主链 209 个 DTO 全绿），未单独取 CI 步骤证据） | `scripts/check-dto-rate-nullable.mjs` | 与 MA-590 同族假绿：扫描目录不存在时静默 `continue`、且无文件数下限 ⇒ 目录改名/权限问题会变成「0 文件 0 违规 = OK」 | 子代理审阅 / 2026-12-11 | 证据：修前 `if (!existsSync(dirPath)) continue;`、run 无下限。修法：扫描面下限 + 留痕 |
| MA-601 | P3 | fixed（2026-12-11：TTL 过期且刷新失败时改为「有旧值回旧值、无旧值才回空表」，负缓存窗口内同样返回旧值；补「网络抖动不得把已下发资金配置打成空表」用例，feature-flags 21 例全绿；**CI 复验通过**：run 48783559605 success） | consumer-mp `utils/feature-flags` | MA-583 引入的展示回退：TTL 过期后只要一次刷新失败就 `return {}`，充值页据此隐藏微信/支付宝入口（网络抖动 ⇒ 在线充值入口闪断）；资金真闸门在服务端，UI 回上一版配置不会放行非法支付 | 子代理审阅 / 2026-12-11 | 证据：`:50` 负缓存返回 `{}`、`:59` catch 返回 `{}`。修法：有缓存回缓存 |
| MA-602 | P2 | fixed（2026-12-11：`vite.config.ts` 给 `packages/shared-dict` 拆独立 chunk（index 138.6→109.0KB）；按门禁既定流程附归因把 total 3520→3540（实测 3535.5KB）；`node scripts/build-admin.mjs` 重建产物并提交，修复 CI `static/admin 与 clients/admin-vue 源码不同步`；**CI 复验通过**：run 48783559605 admin-artifacts ✓ + bundle 预算 ✓） | `clients/admin-vue/vite.config.ts` + `scripts/check-admin-bundle-budget.mjs` + `static/admin` 产物 | 两条同源问题：① 之前 admin-vue 改源码未同步重建产物，CI `admin-artifacts` 逐字节比对报「源码不同步」；② 入口 index 逼近预算线且 shared-dict 整块 29.8KB 混在 index。归因排查（sourcemap 2824 模块）确认**零重复模块、无可删冗余依赖**，超限来自 12-01 后真实页面增长 | 子代理审阅 / 2026-12-11 | 证据：CI mismatch 产物清单；sourcemap 拆解见门禁注释 2026-12-11 校准段。修法：shared-dict 独立 chunk + 附归因校准总额 + 重建产物 |
| MA-603 | P2 | fixed（2026-12-11：CI 同 job 的 H5 产物清理步骤前置（`rm -rf …/dist/build/h5`），发布包门禁只看到小程序目录；UAT `TC-RCH-001` 断言从「当前余额」改为现行口径「可用余额」；**CI 复验通过**：run 48783559605 mini-programs ✓、e2e-h5 ✓（TC-RCH-001 转绿）） | `.github/workflows/ci.yml` + consumer-mp `tests/consumer-h5-uat.mjs` | 两处 CI 红：① `build:mp-weixin` 内联的 `check-mp-release-bundle` 要求 `dist/build` 只留 mp-weixin/mp-alipay，而同 job 前面的 H5 构建残留 `dist/build/h5` ⇒ 每次 release 构建必红；② 充值页口径早已统一为「可用余额」（recharge.vue:7），UAT 仍断言「当前余额」⇒ 页面加载正常也判 FAIL，超基线 0 | CI 推送批复验 / 2026-12-11 | 证据：CI 日志 `dist/build/ 下存在非产物目录：h5`、`TC-RCH-001` 失败明细含「可用余额」。修法：CI 构建前清理 H5 残留 + UAT 断言跟随现行文案 |
| MA-604 | P2 | fixed（2026-12-11：自测变异锚点改指实现行 ``const process = `image/resize,m_``（原锚点 `image/resize,m_` 首次命中落在注释里，mask 后等于未变异）；self-test 6/6 绿、门禁主链绿；同批把 build job 因该步骤红而未执行的其余自测全部本地实跑：status-enum-parity 53 / config-properties-binding 27 / devmock 36 / inmemory-paging 34 / scheduler-entity-save 39 / mockito 36 / target-orphans 19 / admin-table-gate 全绿；**CI 复验通过**：run 48783559605 build ✓（oss self-test 6/6，该 job 后续步骤已全部执行）） | `scripts/check-oss-thumb-param.mjs` | CI `build` job 红：`R20 P3-9 oss thumb param gate self-test` 报「变异未被咬住：appendOssProcess 不再下采样」——2026-12-10 源码在函数体内新增注释 `x-oss-process=image/resize,m_lfit,` 后，变异替换命中的是注释（`maskComments` 会把它抹成空格）⇒ 判据实际未被检验、自测恒红，且该 job 后续步骤全部跳过 | CI 推送批复验 / 2026-12-11 | 证据：`product-image.ts:29` 注释 vs `:36` 实现行；CI 步骤列表 `X R20 P3-9 oss thumb param gate self-test`。修法：变异锚点指向实现行 |
| MA-605 | P2 | fixed（2026-12-11：5 处素材桩由 `findById` 改为 `findAllById`（含 `upsert` 的未用桩），并在 `screenContent_shouldReturnRunningAllScopeCampaign` 补 `verify(findAllById, times(1))` 锁 N+1 回归；本地 AdCampaignServiceTest 25/25 绿；**CI 复验通过**：run 48783559605 build ✓（`Build & Test (trade-service)` 4101 例全绿）） | `services/trade-service/src/test/.../AdCampaignServiceTest.java` | `AdCampaignService` 的 N+1 修复（2220a31e 同批）把素材查询从逐条 `findById` 改成批量 `findAllById`，但测试桩没跟着改 ⇒ mock 返回空列表、素材全被判「不存在」⇒ CI `build` job `Build & Test (trade-service)` 4101 例中 4 例红（`screenContent`×2、`listMiniProgramBanners`×2） | CI 推送批复验 / 2026-12-11 | 证据：`AdCampaignService.java:255/308` 批量预取 vs 测试 `:94/:124/:344/:366` 仍桩 `findById`；CI 日志 `expected: <1> but was: <0>`。修法：桩同步到批量接口 + 补批量调用次数断言 |
| MA-606 | P2 | fixed（2026-12-11：脚本改用 `HOME_DIR`（`${HOME:-passwd 查表}`，再退 `/root`），不再直接引用 `$HOME`；服务器侧 `bash -n` 语法校验通过；**部署复验通过**：run 48803072024 deploy job ✓（41m17s），`.last-deployed-sha=33fb4cca`，trade×2 / device×2 / jiangyi / trade-lb 全 healthy） | `scripts/deploy-prod.sh` | CI `deploy-prod` 的 `Deploy` 步骤秒失败：`line 38: HOME: unbound variable`——自托管 runner（systemd 服务）未向 job 环境注入 `HOME`，而脚本在 `set -u` 下直接展开 `$HOME`。**服务器侧另做两项运维加固（不入库）**：runner 全局 `git config` 设 `http.version=HTTP/1.1` + `url.https://ghfast.top/https://github.com/.insteadOf https://github.com/`（跨境直连实测 ~26KB/s 且 HTTP/2 抽风；镜像 ~2MB/s，247MB pack 2 分钟拉完） | CI 部署复验 / 2026-12-11 | 证据：CI 日志 `scripts/deploy-prod.sh: line 38: HOME: unbound variable`；`Deploy` 步骤 2m40s 内失败。修法：脚本内 HOME 兜底 |

| MA-607 | P1 | fixing（2026-12-12：资金池登记下沉到 `finalizeFromChannel` 终态汇聚点，`finalizePayout` 不再重复登记；补 3 例钉测（查单收口登记 / 失败不登记 / 立即打款只登记一次），`LineWithdrawTimeoutSweepTest` 绿；未提交/未部署） | trade `LineWithdrawService` | 线长提现经「超时查单收口」落 PAID 时**不登记平台资金池流出**：`recordLinePayoutQuietly` 只在 `finalizePayout`（立即打款入口），而 `payoutQueryClosure` 直调 `finalizeFromChannel` ⇒ 单据 PAID、钱包已扣、`platform_fund_flow` 无行 ⇒ 备付虚高、`balance vs Σflow` 恒等式查不出；商户侧同族汇聚点（`MerchantWithdrawService:1095-1098`）是有登记的（违反「同族入口对齐」） | 复审 / 2026-12-12 | 证据：`LineWithdrawService:608-632` vs `:542-556`；服务器 `line_withdraw_request` 0 行（潜伏未发生）。修法：登记移入终态方法 success 分支（按 refType+refId 幂等，不会双记） |
| MA-608 | P1 | fixing（2026-12-12：渠道流水键带退款轮次（`:A{n}`，轮次 1 保持旧键形），`RechargeRefundDebit` 带回 attempt，`refundRecharge` 三处按轮取键；补 2 例钉测，`PaymentServiceTest` 绿；未提交/未部署） | trade `PaymentService` | 充值退款**第二轮**失败时回补被幂等键吞掉：扣款键带轮次（A2 真扣）、渠道流水键不带轮次（复用首轮 op）、回补键绑 op ⇒ 与首轮逐字相同 ⇒ `doChangeTracked` 幂等命中不回补 ⇒ 用户被扣两笔只补一笔 | 复审 / 2026-12-12 | 证据：`PaymentService:1237-1288`（三个键）、`:785-793`（NOT_FOUND 分支）；服务器已有 `[refund:NOT_FOUND]` 真实流水（该分支线上会走）。修法：每轮独立 op ⇒ 回补身份独立；查单器重复推进**同一 op** 仍幂等 |
| MA-609 | P1 | fixing（2026-12-12：新增 V563 加 `platform_refund_no` 并把唯一键改为 `(recon_id, platform_trade_no, COALESCE(platform_refund_no,''))`；微信解析器取「微信退款单号」列（占位 0 归一为 null），`PlatformBillLine`/实体/写入侧同步；补解析器 2 例 + `PaymentPlatformBillLineRefundUniqueSqlIT` 真库钉测；未提交/未部署） | trade 对账（V561/V563 + `WeChatBillCsvParser` + `ReconciliationService`） | V561 的 `(recon_id, platform_trade_no)` 唯一键与微信账单口径冲突：退款行的「微信订单号」沿用**原支付单号** ⇒ 同一笔交易当日退款即撞键 ⇒ `doReconcile` 整事务回滚、重跑必再失败（该日对账被永久阻断） | 复审 / 2026-12-12 | 证据：服务器明细 line 3（11-24，+300）与 line 9（11-27，−100）`platform_trade_no` 同为 `4500000388202611246670898545`；`RECON_MOCK_ENABLED=false`。修法：退款单号纳入唯一键（新键更宽，存量不变红） |
| MA-610 | P1 | fixing（2026-12-12：`order-detail.vue` 命中路径补索引（`ensurePartialRefundIndexed`）、清扫改为「keep 含本次新增项 + 索引为空/读失败不清扫」；`redeem-idempotency.ts` 的 `trackKey` 同款加「索引为空不清扫」；夹具同步改写并新增「索引丢失不清扫」用例；consumer vitest 423 绿、vue-tsc 0 错；未提交/未发布） | consumer-mp `pages/order-detail` + `utils/redeem-idempotency` | 按行退款幂等键被**自己的清扫**删掉：先写键再按旧索引 `sweepPartialRefundOrphans` ⇒ 刚写的键被判孤儿删除；索引读失败返回 `[]` 时更会清掉全部在途键 ⇒ 重试换新键 ⇒ 服务端按 `clientRefundId` 去重失效（重复退款）；积分兑换 `trackKey` 同型（重复扣积分发券） | 复审 / 2026-12-12 | 证据：`order-detail.vue:517-536`、`redeem-idempotency.ts:53-83`。修法：keep 含新增项 + 空索引不清扫 + 命中补索引 |
| MA-611 | P2 | fixing（2026-12-12：`LOCK_RE` 收紧为调用形态（`tryLock(` / `runWith*Lock(` / `\w*ForUpdate(` / `FOR UPDATE` / `lockKey(`），方法体先 `maskJavaComments` 再判据（`CONCURRENCY` 锚点仍对原文判）；夹具补 4 例（注释 ForUpdate=红、同名字段=红、SQL FOR UPDATE=绿、注释 version=红）24/24 绿、门禁在当前工作树绿；未提交） | `scripts/check-concurrency-declaration.mjs` | 2026-12-10 放宽后的 `LOCK_RE` 裸匹配 `ForUpdate`（`i` 标志、不剥注释）⇒ 被 diff 触碰的资金/库存写方法只要注释或同名字段里出现 `ForUpdate` 即判「有锁证据」放行（假绿面） | 复审 / 2026-12-12 | 证据：`:46` 旧正则、`:159-181` judge 不 maskComments。修法：调用形态 + 剥注释 |
| MA-612 | P2 | fixing（2026-12-12：缓存写入改为 `prove && rebuildRan`（真跑过重建才写），结论（inputs blob sha）没变不重写（不再每次改脏已跟踪文件），缓存加 `source: ci|local`；夹具补 3 条源码级断言 8/8 绿、`--selftest` 8 例绿；未提交） | `scripts/check-admin-artifact-pairing.mjs` | `if (prove)` 无条件写「rebuild verified byte-identical」缓存：err 为空（范围里已带产物 / 无 admin 输入）或缓存已豁免时**根本没跑 rebuild**，却把没做过的结论写进已跟踪入库文件（默认模式读它即可免检放行），且 `verifiedAt` 每次都变把仓库改脏 | 复审 / 2026-12-12 | 证据：`:296-315`；服务器上该文件 `verifiedAt 2026-12-11T04:05:52Z`。修法：真重建才写 + 结论不变不重写 |
| MA-613 | P2 | fixing（2026-12-12：服务器侧部署成功后清 `/data/apps/prod-src-*.tar.gz`、本地清 `.tmp` 归档；jiangyi-gateway 改「先 stop → 等容器退出 → 等锁 TTL(30s)+5s → 再 up」；`DEPLOY_EXPECTED_SHA` 断言 `HEAD == 目标提交`（workflow 已传 `needs.gate.outputs.target_sha`）；`bash -n` 绿、`check-deploy-compose-chain` 绿；未提交/未部署） | `scripts/deploy-prod.sh` + `.github/workflows/deploy-prod.yml` | 三条部署面问题：① 源码归档从不清理（服务器实测 15 个共 2.5G、runner `.tmp` 249M，`clean:false` 后每部署再 +~270MB）；② jiangyi 单实例锁与 `force-recreate` 竞态（实测 `RestartCount=1`，设备 WS 会话是 JVM 本地态、重启即掉线）；③ `clean:false` 复用工作区后未断言 `HEAD == target_sha`，checkout 没推进就会静默部署上一个 SHA | 复审 / 2026-12-12 | 证据：服务器 `du` 实测、jiangyi 启动日志 `another instance already holds the single-instance lock`、`SingleInstanceGuard` LOCK_TTL=30s。修法：清包 + 先停后起 + HEAD 断言 |

| MA-614 | P3 | open（2026-12-12 用户拍板：**只记录、不改判据**） | trade `DataConsistencyService#checkWalletBalanceConsistency` | 巡检 `WALLET_BALANCE` 只认 `channel='BALANCE' AND status='COMPLETED'` 的流水，验收期手工调账（`ADMIN_ADJUST`，`channel=MANUAL` / `status=SUCCESS`）不进判据 ⇒ 账户余额与「最近 COMPLETED 流水」对不上就报警。生产两条：user 100000006（余额 300 来自唯一一条手工调账 `manadj-u6-20261208074014`）、user 20（余额 1000 来自 `mantop-u20-20261209010954`，最后一条 COMPLETED/BALANCE 停在 12-08 09:52 的 300）。**两条都不是资损**，是判据盲区 | 复审 / 2026-12-12 | 证据：服务器 `payment_operation` 明细 + `user_account`；判据 SQL 在 `DataConsistencyService:807-833`。若日后要收口：把 ADMIN_ADJUST 纳入「最近余额」口径并同步补钉测与门禁夹具 |
| MA-615 | P3 | fixed（2026-12-12：按流水回写 `warehouse_inventory` 的 B-2026-12-07-A 3→0，校验「总仓=Σ流水」通过后提交） | 仓账（`warehouse_inventory` / `warehouse_movement`） | 一致性巡检报 `WAREHOUSE_LEDGER 114954265543\|100009\|B-2026-12-07-A expected=0 actual=3`。追查写入来源：两行 inventory 在 2026-12-08 11:33:24.337/340 被同时改写（B 批次→3、TEST-20261124→0）且**无任何 warehouse_movement 伴随**；0.5s 后操作员 100000008 建盘点单 #7（行 book_qty=3、bin_id 为空，读的就是刚写的值）。代码侧四条 `inventoryRepository.save`（WarehouseService:418/1736/1754/1767）均与 `recordWarehouseMovement` 同事务、盘点调账 delta=0 直接 return ⇒ **都不是写入者，判定为验收期人工改库** | 复审 / 2026-12-12 | 证据：`admin_audit_log` 380-386、`warehouse_stocktake` #4/#7/#8、`warehouse_movement` 无同时点记录。遗留未动：`warehouse_bin_stock` 仍有 TEST-20261124=3 而总仓该批次为 0（验收遗留，巡检当前不报） |

| MA-616 | P1 | fixed（2026-12-12：幂等键改 `mdr:<日期>:<sha256(商户\|渠道\|openid\|日期) 前 32 位>`（恒 47 字符）+ 单操作员/单商户异常隔离 + 补跑判据叠加「无 SENT 行」+ 失败告警 + 门禁补两条判据；47 例测试绿；**未提交/未部署**） | trade `MerchantDailyReportNotifier` / `MerchantDailyIncomeNotifyScheduler` | 商户经营日报（微信）**每日 07:30 必失败**：`client_msg_id` 明文拼接 `merchant-daily-report:12位商户号:28位openid:日期` = 74 字符 > `notification_log.client_msg_id varchar(64)` ⇒ 微信已发出后写日志整条 INSERT 失败 ⇒ 异常打断整个商户循环（第一个商户之后全员收不到）、09:40 补跑靠 FAILED 行反查而本故障一行未落库 ⇒ 报「送达 0/失败 0/跳过 0」假绿、全程零告警。CB-100 把键从 userId 换成 openId 引入（历史 SENT 行 55 字符） | 第二轮审查 / 2026-12-12 | 证据：线上 `scheduled_task.merchant-daily-report` last_result=FAILED `value too long for type character varying(64)`（12-12 07:30）、`notification_log` 无 `biz_id=2026-12-11` 日报行、补跑记录 0/0/0。用户拍板：12-11 日报**不补发** |
| MA-617 | P2 | fixed（2026-12-12：`CLOSED` 与 `ABNORMAL` 同构收口（订单落 `REFUND_FAILED`+告警 / 充值走回补）；未知终态不再「每分钟假装推进」，改报去重异常卡点；补 3 例钉测；**未提交**） | trade `WeChatRefundReconciler` | 微信退款渠道终态 `CLOSED`（退款单已关闭、钱没退）不在 SUCCESS/ABNORMAL 分支里 ⇒ 落兜底 else 只改 reason、永不落终态、每分钟重扫还计数「查单推进 1 笔」⇒ 退款永久悬挂且看起来在推进；充值退款场景即「余额已扣、钱没退」 | 第二轮审查 / 2026-12-12 | 证据：`WeChatRefundReconciler:97-148`（`REFUND_PROCESSING` 只认 SUCCESS/ABNORMAL）；同文件 `PaymentService` 把 `CLOSED` 判为可安全冲回。线上当前无悬挂单（潜伏） |
| MA-618 | P2 | fixed（2026-12-12：**不开** `refund-retry`（用户拍板，保持 DC-29/V376 口径），改在只读 `refund-query` 加「REFUND_INITIATED 超 30 分钟」只读告警；不改状态、不重发渠道；**未提交**） | trade `RefundRetryScheduler` | `refund-retry` 任务线上 `enabled=f`（V376 默认关、V522 拆频时保持关），而 `refund-query` 扫描集不含 `REFUND_INITIATED` ⇒ 渠道退款超时/进程崩溃留下的痕迹既不重发也不告警，永久悬挂 | 第二轮审查 / 2026-12-12 | 证据：线上 `scheduled_task.refund-retry enabled=f`、last_run 2026-11-27；`PaymentOperationMapper.findWechatRefundsAwaitingConfirmation` 不含该状态。线上当前 0 行（潜伏） |
| MA-619 | P2 | fixed（2026-12-12：调度补支付宝日级对账（各自 try/catch、mock 模式与未配置跳过写明）；解析器识别退款行并填 `platformRefundNo`；切分改引号感知、列数不符整行 WARN+计数；**未提交**） | trade `ReconciliationScheduler` / `AlipayBillCsvParser` | 支付宝渠道线上已启用（`ALIPAY_ENABLED=true`）但**无自动对账**（调度只跑 WECHAT，18 条对账全 WECHAT）；解析器不识别退款行/退款单号（撞 V563 唯一键会整事务回滚）；金额列在自由文本之后用朴素 `split(",")` ⇒ 商品名带逗号即读错列 | 第二轮审查 / 2026-12-12 | 证据：`ReconciliationScheduler:70` 只 `runDaily(...,"WECHAT")`；`AlipayBillCsvParser:199-221`；线上 `payment_reconciliation` 18 行全 WECHAT、账单明细 0 条支付宝。用户确认证书已配 |
| MA-620 | P3 | fixed（2026-12-12：解析首列 `yyyy-MM-dd HH:mm:ss`（Asia/Shanghai），失败回落账单日零点 + WARN；切分改引号感知并修掉「金额列缺失时 catch 里越界把整份解析带崩」；**未提交**） | trade `WeChatBillCsvParser` | 微信账单明细 `trade_time` 恒为账单日 00:00（未解析「交易时间」列）⇒ 对账明细页交易时间全错；自由文本列在金额列之后 + 朴素 split ⇒ 手续费列可能读错（`recordDailyFee` 落错、费率异常误报） | 第二轮审查 / 2026-12-12 | 证据：线上 4 行明细 `trade_time` 全 `00:00:00+08`，`raw_detail` 首列是真实时间（`2026-11-27 17:18:56` 等） |
| MA-621 | P2 | fixed（2026-12-12：8 个端点全部过 `requireWarehouseInScope`（按 closeId 的先取归属仓再过闸）；list 改**范围下推**（域受限账号的「全部仓库」= 我管的全部仓，不再 403）；**未提交**） | trade `OpsWarehouseController` 月结单段 | 月结单 list/detail/export/drift 不传 operatorId（服务方法也没有该参数），而同控制器其它仓储端点全部过范围闸 ⇒ 持 `ops:warehouse:list` 的域受限角色（`finance`/`replenisher` 已种子化）可读**全平台**月结单与 18 列财务 xlsx；写侧可对他人仓 approve/改行/CLAIM | 第二轮审查 / 2026-12-12 | 证据：`OpsWarehouseController:427-510`；线上角色 `finance`/`replenisher` 持有该码但 0 账号绑定（潜伏） |
| MA-622 | P2 | fixed（2026-12-12：新增 V564 加 `generated_by`/`generated_by_name`，生成时写入，`approve` 校验换人（存量 NULL 放行，与盘点 P1-29/V549 同口径）；**未提交**） | trade `WarehouseMonthlyCloseSheetService` + V564 | 月结单表无生成人列、`approve` 只判状态 ⇒ 单人可完成「生成→改数→审批→索赔」全链（盘点过账已强制换人，此处未对齐），事后也无法回答「谁录的」 | 第二轮审查 / 2026-12-12 | 证据：线上 `warehouse_monthly_close` 列清单无 `generated_by`；`approve:132-143` 只判状态 |
| MA-623 | P2 | fixed（2026-12-12：`list` 增 `operatorId`，指名商户走 `requireMerchantAccess`、不指名按 `allowedMerchantIds` 下推、零范围空表；**未提交**） | trade `MerchantFeeLedgerService.list` | 商户费用台账 list 无商户范围下推（同服务 `settle` 已补、rerun 已补全局闸）⇒ 域受限账号不传 merchantId 可读全平台商户费用台账 | 第二轮审查 / 2026-12-12 | 证据：`MerchantFeeLedgerService:37-43` 签名不收 operatorId；线上 `finance` 角色持有 `ops:merchant-withdraw:list` 但 0 账号（潜伏） |
| MA-624 | P2 | fixed（2026-12-12：注解与服务层同口径要求「导出码 + 列表码」双码（`Logical.AND`）；**未提交**） | trade `OpsRiskController` / `OpsCsvExportService` | 风控 CSV 导出只查 `ops:risk:export`、不查列表码 ⇒ 单独授导出码的角色可绕过 `ops:risk:list`/`ops:risk:blacklist` 导出全平台数据（导出是列表超集）；注解只挂导出码还会被 `check:permission-matrix` 判幽灵权限 | 第二轮审查 / 2026-12-12 | 证据：`OpsCsvExportService:51/69`；线上 `ops:risk:export` 仅 admin 持有 |
| MA-625 | P2 | fixed（2026-12-12：新增 V565 删 `uk_wh_movement_ref_business`、改 `uk_wh_movement_idempotency_key`（仅 `idempotency_key` 非空生效）；**未提交**） | 迁移 V552 → V565 | V552 业务组合唯一索引语义错：`BIN_INBOUND` 的 ref_id 是**本货位号**、`BIN_MOVE` 是**对端货位号** ⇒ 同一货位同 sku+批次的第二次合法入库/移库撞唯一键 500；而 bin_id 为 NULL 的主流路径（采购收货/出库/盘点）索引完全失效；`idempotency_key` 线上 5 行全 NULL（应用层未接入） | 第二轮审查 / 2026-12-12 | 证据：线上索引定义 + `WarehouseBinService:170/219-240`；V552 注释自认应用层防重「等主会话接入」。遗留：应用层幂等键未写，新索引上线后空转（防重弱于「错但有效」的现状） |
| MA-626 | P2 | fixed（2026-12-12：新增 V566 用 `COALESCE(bin_id,-1)` 表达式唯一索引替换 `ux_stocktake_line_stk_sku_batch_bin`（V524 部分索引不动）；**未提交**） | 迁移 V556 → V566 | 盘点明细唯一键含可空 `bin_id` ⇒ 未分配货位的行失去防重（PG 唯一索引 NULL≠NULL）；线上存量 2 行 `bin_id` 全 NULL | 第二轮审查 / 2026-12-12 | 证据：线上 `pg_indexes` + `warehouse_stocktake_line` 存量 |
| MA-627 | P2 | fixed（2026-12-12：去掉 `scan()`/`remind()` 方法级 `@Transactional`（单条通知自成短事务），`expire()` 保留行锁事务；**未提交**） | trade `PointsExpiryScheduler` / `CouponExpiryReminderScheduler` | 外层 `@Transactional` + 循环内 catch 吞异常 ⇒ 单条站内信落库失败把外层事务标 rollback-only，而 `finish` 是 `REQUIRES_NEW` 先提交 SUCCESS ⇒ **整批积分过期结转 + 全部提醒标记回滚但台账记成功**，每 6 小时重演（同族已在 `SessionExpireService.releaseStaleFailedSessionHolds` R19-9 修过） | 第二轮审查 / 2026-12-12 | 证据：`PointsExpiryScheduler:54/82/114-116`；`ScheduledTaskService.finish` 为 `REQUIRES_NEW` |
| MA-628 | P2 | fixed（2026-12-12：领取时写 `executed_at` 作领取时刻，新增 `findStaleProcessing`/`requeueStaleProcessing`/`deadLetterStaleProcessing`（全条件 UPDATE），调度每轮先回收再扫可执行任务；阈值 10 分钟；**未提交**） | trade `CompensationTaskScheduler` / `CompensationTaskMapper` | `compensation_task` 领取进 PROCESSING 后**无任何回收路径**（全仓只有置入与「只认 PROCESSING 才能改出」）⇒ 容器重启/OOM/DB 异常即永久卡死，`findExecutableTasks` 永不再选中，分账回退永不完成且无死信无告警 | 第二轮审查 / 2026-12-12 | 证据：全仓 grep `PROCESSING` 无回收；线上表 0 行（潜伏）。遗留：改前领取的行 `executed_at` 为 NULL 不会被回收（表空，暂无影响） |
| MA-629 | P2 | fixed（2026-12-12：查询改「游标续扫 + 队尾回绕」轮转 + 连续 FROZEN 计数告警；**未提交**） | trade `SplitReversalReplayScheduler` | 分账冲回欠账重放 `LIMIT 50` + `ORDER BY split_id` 无游标 ⇒ 命中提现冻结窗口的行返回 FROZEN 后永远排在结果集前部，累计 ≥50 行冻结欠账后其后所有欠账永久扫不到，任务仍记 SUCCESS | 第二轮审查 / 2026-12-12 | 证据：`SplitReversalReplayScheduler:69-73/136-141`；线上 0 行（潜伏）。遗留：连续 FROZEN 计数是进程内 Map（双实例/重启会丢） |
| MA-630 | P1 | fixed（2026-12-12：改**先登记后发布**（`MqttCommandPublisher.newCommandId()` + 5 参重载），登记失败即拒绝下发；**未提交**） | device-service `DeviceCommandService.openDoor` | 开门指令先发 MQTT、后写 Redis：prod 严格模式禁本地回退 ⇒ Redis 抖动时 `recordPublished` 抛 500，trade 侧 `DeviceServiceClient` 重试 3 次（`max-attempts: 3`）各发一条 OPEN_DOOR，随后会话被置 FAILED（兜账 v2 只救 CANCELLED）⇒ 门已开、货已取、无结算 | 第二轮审查 / 2026-12-12 | 证据：`DeviceCommandService:24-29`、`DeviceCommandTracker:186-208`、trade `application.yml:515-522`。线上 `device_mqtt_credential` 0 行（首台 MQTT 柜机接入即触发） |
| MA-631 | P1 | fixed（2026-12-12：ACK 判死阈值改可配 `aicabinet.device.ack-timeout-ms`，默认取 `SessionTimeouts.WATCHDOG_OPEN_TIMEOUT_MS_FLOOR`（70s），低于地板构造期失败；**未提交**） | device-service `DeviceCommandTracker` | ACK 超时硬编码 15s，早于 trade 60s 会话过期窗口 45s，且超时走 `openDoorFailed` ⇒ 会话置 FAILED（不可救）⇒ 弱网真开门被误杀成资损；将邑侧已用 70s 地板 + 装配断言钉死，MQTT 侧无任何约束 | 第二轮审查 / 2026-12-12 | 证据：`DeviceCommandTracker:43`；对照 `SessionTimeouts:20-42` |
| MA-632 | P2 | fixed（2026-12-12：心跳复核通过后补登记 + 上报在线（`registerIfMissing`）；**未提交**） | jiangyi-gateway `DeviceWebSocketHandler` | 建连时 trade 不可用 ⇒ `authorize` 的「依赖不可用」分支保持连接并返回 false，`afterConnectionEstablished` 直接 return ⇒ **连接保留但不登记**；此后心跳复核通过也不补登记 ⇒ 网关 `isOnline` 恒 false、开门恒 503，而 trade 侧已显示在线，设备有 PONG 无重连动机可长期卡住 | 第二轮审查 / 2026-12-12 | 证据：`DeviceWebSocketHandler:77-104/343-391`；线上近 12h 无 WS 建连、`last_ws_online_at` 停在 2026-12-09（潜伏） |
| MA-633 | P2 | fixed（2026-12-12：`fetchPage` 按 `params.page/size` 切片，「本页差异/本页匹配」随之变准；**未提交**） | admin-vue `views/reconciliation/ReconciliationView.vue` | 对账页后端整表返回（无 page/size）而前端不切片 ⇒ 分页器撒谎、翻页无效，且「本页差异/本页匹配」实为全量（同为整表返回的另外三页都显式切片，只此页漏） | 第二轮审查 / 2026-12-12 | 证据：`ReconciliationView.vue:395-409`；`OpsFinanceController:33-40` 返回 List。线上 18 条，>20 即现 |
| MA-634 | P2 | fixed（2026-12-12：确认框按后端同式算 `contractExpired`/clawback/reward 三分支；**未提交**） | admin-vue `views/finance/DeviceRentalView.vue` | 设备租赁「结算返还」确认框金额与后端不一致：未读 `contractYears`/`installFeeClawbackEnabled` ⇒ 满期免安装费、余额已退完时**倒扣商户余额**两条分支都不在确认框里（资金盲签） | 第二轮审查 / 2026-12-12 | 证据：`DeviceRentalView.vue:669-694` vs `DeviceRentalService:264-328` |
| MA-635 | P2 | fixed（2026-12-12：两处代提现带 `requestNo` 幂等键（商户端同口径；金额变则换键、成功清键；线长页按「线长+金额」缓存 10 分钟）；**未提交**） | admin-vue `MerchantWithdrawView.vue` / `LineManagerView.vue` | 运营台「代提现」不传 `requestNo`（后端可选幂等键，缺省每次新生成）⇒ 提交超时（结果未知）后再点一次产生第二笔真实提现；商户端同一接口始终带键 | 第二轮审查 / 2026-12-12 | 证据：`MerchantWithdrawView.vue:1333-1365`；`WithdrawApplyRequest.requestNo` 可选；`LineWithdrawService:856-861` 缺省新生成 |
| MA-636 | P2 | fixed（2026-12-12：新增 [scripts/backup-auxiliary.sh](../../scripts/backup-auxiliary.sh)（xxl-job MySQL dump + MinIO 桶镜像 + Redis RDB + 生产配置/密钥 600 归档 + 复用 OSS 异地钩子）；**密钥按用户拍板「只留本机、不上传」**（默认 `SECRETS_UPLOAD_MODE=local`，实跑断言 `cipher_entries=0 plaintext_entries=0`）；GPG 加密上传保留为可选开关（`SECRETS_UPLOAD_MODE=encrypted` + `/etc/aicabinet-backup-gpg.pub`），**加密私钥暂不删**（用户拍板）。服务器 crontab 追加「03:20 辅助备份 / 周日 04:40 恢复演练 / 周日 03:50 xxl-job 日志保留」。**实跑验证**：恢复演练 `PASS（RTO=2s，RPO≈809min，表数=190，资金守恒 ✓）`、`binlog_expire_logs_seconds=604800` 已设、加密往返 `DECRYPT_OK`；验证期产生的两个含密钥材料的 OSS 对象已**删除**（`aux-20261212-155938` 明文包、`aux-20261212-185813` 密文包，删除后 stat 均返回 404 NoSuchKey）） | 运维（`scripts/backup-*.sh` + crontab） | ① `/etc/cron.d` 那条 02:30 备份没 source 备份 env（root crontab 那条有）⇒ `BACKUP_ALERT_CMD` 为空、失败完全静默，7 天 retention 清空后即「零备份」；② 备份只覆盖 PG：xxl-job MySQL（1.3G、40 个启用任务）、MinIO、Redis、生产配置与密钥均未备份；③ `restore-drill-postgres.sh` 存在但从未调度，无恢复演练 | 第二轮审查 / 2026-12-12 | 证据：服务器 crontab/cron.d、卷大小、`/var/log` 无 drill 日志。**已知取舍**：密钥只留本机 ⇒ 宿主机故障时密钥无异地副本（用户知情选择）；加密私钥 `/root/aicabinet-backup-private-key.asc` + keyring 仍在服务器，存到服务器外后即可切 `encrypted`。遗留：binlog.000002（877MB）待自动过期后回收；日志保留当前删 0 行（全部日志在 30 天内） |
| MA-637 | P2 | fixed（2026-12-12：device-service 改 `dns_sd_configs` 逐 IP 抓取 + 新增 `jiangyi-gateway` 抓取；**未提交**，需重新部署生效） | `infra/monitoring/prometheus.compose.yml` | Prometheus 抓取盲区：device-service 双副本用静态单目标（只解析到其中一个，副本挂掉 `up==0` 永不出现 ⇒ ServiceDown 漏报）；jiangyi-gateway（柜机 WS 唯一入口）、emqx、postgres、redis、xxl-job、haproxy、gateway 全无抓取 | 第二轮审查 / 2026-12-12 | 证据：服务器 `/api/v1/targets` 只有 4 个 active；`docker ps` 双副本 |
| MA-638 | P2 | closed（2026-12-12 用户拍板：**只用邮箱即可**，不改配置；本条留档仅供后续决策参考） | 运维（alertmanager + `system_config ops.alert.*`） | 告警出口单点且无升级链：alertmanager 实际运行配置只有邮件单收件人（`feishu-alert-relay` 容器不存在），`ops.alert.email.enabled=false`、`escalation_enabled=false`、`oncall_roster` 空；资金类告警只有 `ReconciliationMismatch`，无提现/退款/备付缺口告警 | 第二轮审查 / 2026-12-12 | 证据：容器挂载的 `alertmanager.email.yml` + 线上 `system_config`。用户已知悉风险并选择保持现状 |
| MA-639 | P3 | partial（2026-12-12：**已修 10 项**——③ 商户提现渠道日额度加平台级短锁（`withdraw:channel-day:{渠道}:{yyyyMMdd}`，锁被占 409）；① 平台资金池新增「已 PAID 但无 PAYOUT 流水」**只读**日级巡检告警（不改余额、不补录）；⑤ 设备可控字符串加 `[A-Za-z0-9_-]{1,64}` 白名单（不合规丢弃+计数，不写 Redis）+ `forwardWindows` 过期清理；⑥ 审批流 `replaceNodes` 落库归一 1..n；④ `SingleInstanceGuard` Javadoc 订正（行为不动）；⑦ 盘点凭证 DTO url 指向盘点端点 + 运营可读白名单补 `REF_STOCKTAKE`；⑧ 充值页退余额状态改走 `displayLabel`（去掉「处理中」兜底）；⑨ 押金流水译名按后端真实常量 CHARGE/DEDUCT/RETURN；⑩ 临期下架导出与表格同源、兜底改 `—`；⑪ 财务「今日订单」改 `countCountable` 与营收同源。**未修 5 项**（见一句话，理由随附）） | 多处 | **未修**：② 对账切天口径不一致（渠道交易时间 vs 本地入账时刻）⇒ 跨零点假差异、重跑不自愈——修它需把渠道交易时间落库，属新功能；⑫ V520 硬编码号段判商户端（线上已有同号段消费者 100000009）——迁移已应用且判据在运行期广泛使用，改动风险大于收益；⑬ 密钥明文散落容器 env/备份 env/生产 env 且无轮换——需 KMS/轮换专项；⑭ xxl-job 日志保留——已由 MA-636 的服务器侧 cron 覆盖；⑮ `deploy-prod.yml` 未注入 `DEPLOY_HOST/USER`（依赖脚本内置默认主机）——要先在 workflow 注入 secret 才能把脚本改成「缺失即 fail」，否则会打断现有部署。其余已修项的原描述见本行历史 | 第二轮审查 / 2026-12-12 | 证据：各条源码定位（第二轮审查报告）；未修项已逐条给出不修理由与后续条件 |
| MA-640 | P2 | fixed（2026-12-12：`flows` 追加 `HttpServletRequest` 并下传 operatorId；全局账号口径不变，范围账号「全部仓库」按 `pushdownWarehouseIds` 范围下推、指名范围外的仓 403；新增 `ExternalChannelImportService#listFlowsInScope`（空集直接空列表不查库）；门禁豁免清零（`scope-gate-exemptions.json` 置空）；新增 `OpsExternalImportControllerTest` 4 例；**未提交/未部署**） | trade `OpsExternalImportController#flows` + `ExternalChannelImportService` | 外部渠道对账导入的「渠道流水」列表只按 `warehouseId` 过滤、**不下传 operatorId 也不调范围判据** ⇒ 持 `ops:warehouse:list` 的域受限账号不传仓号即可看全平台渠道流水（MA-621 同族，由新门禁 `check-scope-gate-coverage` 扫出） | 第二轮审查（门禁扫出）/ 2026-12-12 | 证据：`OpsExternalImportController:115-122`（修前）；判据沿用 `OpsWarehouseAdminService#pushdownWarehouseIds/requireWarehouseInScope` 单一真源 |
| MA-641 | P1 | fixed（2026-12-13：三个类型改短为 `PLATFORM_FUND_PAYOUT_MISSING`(28) / `WECHAT_REFUND_STATUS_UNHANDLED`(30) / `SPLIT_REVERSAL_FROZEN_STUCK`(27)，同步字典、商户端待办快照、两处测试断言与三处 report 站点；`check-exception-type-dict` 补「类型长度 ≤32」判据（字典值与 report 站点两侧）并补该门禁首份负向夹具（4 情形 5 断言，含 fail-closed），已接入 package.json；`gate-fixture-registry.json` 棘轮移出豁免 49→48） | trade `PlatformFundService` / `WeChatRefundReconciler` / `SplitReversalReplayScheduler` / `SysDictBootstrap` | 部署后 `platform-fund-daily` **每日 FAILED**：`value too long for type character varying(32)`——`ops_exception.exception_type` 是 varchar(32)，而第二轮新加的三个类型超长（33/38/34），`opsExceptionService.report` 的 INSERT 直接抛错、任务整条失败（巡检与告警都写不进去）。字典门禁原先只看「在不在字典里」，看不见列宽 | 部署后线上核对 / 2026-12-13 | 证据：`scheduled_task.platform-fund-daily last_result=FAILED` + `last_message` 含 `value too long for type character varying(32)` / `OpsExceptionMapper.insert`；`information_schema` 确认 `exception_type varchar(32)`。**教训**：新增字典值必须同时看列宽——已由门禁长度判据固化 |
| MA-642 | P1 | fixed（2026-12-14：仓档案/库存/出库/流水 4 个 tab 改走 `OpsWarehouseAdminService` 范围单一真源；出库单显式 `requireWarehouseInScope`（空白仓号原先会被后端兜底成默认仓，故也 403）；新增 5 例含「范围外仓 403 / 空白仓号 403 / 必须走 Scoped 而非直读」；**已部署（ad304a8e）**） | trade `OpsCsvExportService` | 运营 CSV 导出的仓域 4 个 tab 只查权限码（`requireWarehouseRead`=requireAnyPermission），**不过仓范围闸**，直读 `WarehouseService.listWarehouses/listInventory/listOutbounds/listMovements`；而列表侧 `OpsWarehouseAdminService` 每个入口都过 `requireWarehouseInScope` ⇒ 域受限账号导 CSV 即拿全平台数据（生产 `ops_user_merchant` 有 3 行，可利用）。`export-perm-pairing.json` 把它登记为豁免，而该门禁只验权限码配对、看不见范围闸 | 本轮审查 / 2026-12-14 | 证据：`OpsCsvExportService:125-223`（修前直读）；`OpsWarehouseAdminService:88/95/108/114/121/127/135/143/172/179/290` 每入口都有闸；`check-scope-gate-coverage` 只看形参带 warehouseId 的方法，导出走 tab 分派故漏扫 |
| MA-643 | P1 | fixed（2026-12-14：批次列表/详情/删除/外部商品/映射绑定/解绑 6 个跨仓入口对域受限账号 deny-by-default 403；`commit` 在写流水前逐仓 `requireWarehouseInScope`；新增 7 例；**已部署（ad304a8e）**） | trade `OpsExternalImportController` + `ExternalChannelImportService` | MA-640 只给 `flows` 补了闸，**同控制器其余入口全无范围过滤**：`batches`/`batch`/`products`/`deleteBatch`/`bindMapping`/`unbindMapping` 持 `ops:warehouse:list` 即可读全平台批次与外部商品；`commit` 按文件解析出的 warehouseId **直接写流水、不过闸**。批次表无 `warehouse_id` 列（仓号要到 commit 由人员归仓解析），无法按仓过滤 ⇒ 只能跨仓全局面 deny-by-default | 本轮审查 / 2026-12-14 | 证据：`OpsExternalImportController:96-154`（修前仅 flows 有闸）；`ExternalChannelImportService` 全文无 `warehouseAdminService` 调用。`check-scope-gate-coverage` 看不见「范围来自文件内容」的写入口 |
| MA-644 | P1 | fixed（2026-12-14：取单窗口下推 SQL `findByStatusAndCreatedAtBetween(PENDING, now-(callAfter+60m), now-smsDelay, 200)`；新增 2 例钉窗口跨度与「旧口径不再使用」；**已部署（ad304a8e）**） | trade `UnpaidOrderService#autoRemindUnpaidOrders` | 催缴扫集取「最旧 200 条」（`createdAt ASC LIMIT 200`），而 2026-12-07 起欠款单**挂账不关单、永久 PENDING**（`cancelSingleExpiredOrder:589-599`）⇒ 存量单调增长，超 200 后新欠款扫不到，短信窗口 [12h,13h) 与电话待办 [24h,25h) 全部失效，而 `UnpaidOrderScheduler:65` 仍 `finish(SUCCESS)`。同型根因 `d63a59ce` 已在 `SplitReversalReplayScheduler` 用游标轮转修过（MA-629），此处属纪律 1「同族入口漏改」 | 本轮审查 / 2026-12-14 | 证据：`UnpaidOrderService:372-373` + `CabinetOrderMapper:301-308`（修前）；生产当前 PENDING=0，属潜在风险而非正在发生的资损 |
| MA-645 | P2 | fixed（2026-12-14：改 `order_id` 轮转 + 队尾回绕（`scanCancelCandidatesRotating`），判据与 `SplitReversalReplayScheduler#scanRotating` 一致；新增 1 例钉「第二轮按游标查空后回绕队首」；**已部署（ad304a8e）**） | trade `UnpaidOrderService#autoCancelExpired` + `CabinetOrderMapper` | 与 MA-644 **同族同根因**：超时关单扫集固定「最旧 500 条」，被永久挂账的欠款单占满前排后，更新的超期单每轮都扫不到。按纪律 1 必须与催缴扫集同批修，否则只修一半 | 本轮审查 / 2026-12-14 | 证据：`UnpaidOrderService:330`（修前 `findByStatusAndCreatedAtBefore(PENDING, cutoff, 500)`） |
| MA-646 | P2 | fixed（2026-12-14：改 `UPDATE ... SET status='PENDING' WHERE order_id=? AND status='PAID'`，0 行即放弃并留日志；用 `UpdateWrapper` 而非 `LambdaUpdateWrapper`（后者纯单测缺 lambda 缓存会抛错）；新增 2 例含 CAS 0 行；**已部署（ad304a8e）**） | trade `SettlementOrderFinalizeService#downgradePaidAfterChargeFailure` | 终态降级非 CAS（纪律 6 点名的 TOCTOU）：`findById` 无行锁 + `save`（`updateById` 整行覆盖）把 PAID 打回 PENDING；注释自认「并发补缴已推进 COMPLETED 时绝不能打回」但读-判-写挡不住该窗口 ⇒ 迟到硬失败可把已收口单覆盖回 PENDING 并连带覆盖其它列 | 本轮审查 / 2026-12-14 | 证据：`SettlementOrderFinalizeService:305-325`（修前） |
| MA-647 | P2 | fixed（2026-12-14：过滤条件改为「快照 FROZEN **或** `frozenHoldCents(sessionId)>0`」；新增 2 例含快照丢失仍清扫与无冻结不空跑反向对照；**已部署（ad304a8e）**） | trade `SessionExpireService#releaseStaleFailedSessionHolds` | hold 读侧同族漏改：`cf985289`（AP-02）已把 `detectUnpaidBeforeCharge` 改读 `consumer_preauth_hold`，但本清扫器仍按 session 快照 `preauthStatus='FROZEN'` 过滤。AP-02 根因正是快照会被旧副本整行覆盖成 0/NONE ⇒ 这些 FAILED 会话被漏扫，冻结资金悬挂，而这里是它**唯一**的自动出口 | 本轮审查 / 2026-12-14 | 证据：`SessionExpireService:168-171` 对比 `SettlementOrderFinalizeService:354`（已读 hold 表） |
| MA-648 | P1 | fixed（2026-12-14：`NotificationDispatchOutboxScheduler` 派发后扫「15 分钟内新转 DEAD」的行，报 `NOTIFICATION_DEAD`(HIGH) 运营异常卡点，dedupScope=`notification-outbox:{id}`；refs 只带 userId（其它外键列为空，避免 payload.bizId 借位撞 FK），订单号写 detail；新增 `findDeadSince` 显式 SQL；字典登记；单条/扫描失败均隔离不影响任务成败；新增 7 例；**已部署（ad304a8e）**） | trade `NotificationDispatchOutboxScheduler` / `NotificationDispatchOutboxMapper` / `SysDictBootstrap` | 通知重试达上限转 `DEAD` 时**只 `log.error` 一行就沉底**：既无站内兜底、也无运营待办/告警。生产实证 `notification_dispatch_outbox id=25`（userId=20、`unpaid_order_dunning`、订单 1796702067410215761351、¥3）重试 9 次后 DEAD，`last_error=用户无手机号，短信渠道不可达` ⇒ 整笔催缴静默失败、无人知晓。机制上会复现：支付宝新号常无手机号 ⇒ 短信渠道必然跳过 ⇒ 到上限即 DEAD | 运行态核查 / 2026-12-14 | 证据：线上 `notification_dispatch_outbox`（现库 29 SENT / 1 DEAD）；`NotificationDispatchOutboxService#markFailed:168-179`（修前仅 markDead + log.error）。**取舍**：不改发送语义、不自动重发，只把「用户没收到」变成运营可见的待办；严格「一行一次」需加 `dead_alerted_at` 列（要迁移） |
| MA-649 | P2 | fixed（2026-12-15：空响应体 / 压缩包内无 CSV / UTF-8 与 GBK 都认不出表头 / 下载到错误响应体 一律抛 `IllegalStateException`（消息带响应体摘要），由 `runDaily` 落 `FAILED` 行 + `RECON_FAILED` 告警；「表头认得出 + 零数据行」仍按合法零交易日返回空列表；GBK 回退与逐行跳过语义不变。被钉错的 `parseDownloadedBytes_unrecognizedHeader_returnsEmpty` 改 `_throws`，新增 4 例（空体 / JSON 错误体 / 无 CSV 压缩包 / 表头在零行）；`AlipayBillCsvParserTest` 12 例 + `PlatformBillProviderContractTest` 8 例全绿；**已部署（9ac91338）****） | trade `AlipayBillCsvParser`（支付宝渠道对账） | 支付宝账单「读不懂」时静默返回空列表：空响应体直接 `List.of()`、两种编码都认不出表头只 WARN 后返回空、压缩包里没有 CSV 也返回空 ⇒ 与「当天真的没有流水」在下游完全不可区分（`ReconciliationService` 落 `EMPTY`、调度任务记 `SUCCESS`、运营台字典显示「无交易」）。生产实证 12-02~12-13 连续 12 天微信+支付宝全 `EMPTY`（订单侧全是 `pay_channel=BALANCE`，结果碰巧对），无法区分是「真无交易」还是「账单没读懂」；微信侧 `WeChatPlatformBillProvider:77-79` 对 JSON 错误体会抛错，支付宝侧无同等保护 | 本轮审查 / 2026-12-15 | 证据：`AlipayBillCsvParser:36-38/95-99/149-163`（修前）、`AlipayOpenApiClient:143-149`（下载不校验内容类型）、`ReconciliationService:343-346`（两侧空落 EMPTY）、`ReconciliationScheduler:128`（仍落 SUCCESS）。**口径**：解析层 fail-closed，失败可见性靠既有 `registerFailedRunAfterTx`（FAILED 行 + 告警）。⚠️ 遗留：微信侧 `WeChatBillCsvParser.parse` 对空体/垃圾体同样返回空（只 WARN），本轮未改（不在本条范围）；支付宝真零交易日若返回**无表头**文件会落 FAILED（按 fail-closed 优先于假绿） |
| MA-650 | P3 | fixed（2026-12-15：4 处改「热区/视觉分离」——订单 `.search-clear` 改 52rpx + `::after` 外扩 36rpx；首页 `.product-stepper` 改 `min-height:88rpx` + 上下各 `-22rpx` 外边距（占位仍 44rpx）；申诉 `.reason-chip` 改 52rpx + `::after` 只向下扩 36rpx，并给 `.reason-clear` 加 `position:relative` 防顶部被吞；争议 `.contact-link` 与首页 `.error-action` 去掉本批加的 `box-sizing:border-box`，恢复 108/104rpx。`check:mp-touch-target-ratchet` 0/0 绿 + `--selftest` 绿；**已部署（9ac91338）****） | consumer-mp 订单搜索行 / 首页商品卡步进器 / 申诉弹层快捷原因胶囊 / 争议详情联系行 / 首页错误态按钮 | 2026-12-14 热区批次（`dfabaa4d`）为让门禁可证，直接给可点元素本体补 `min-height/min-width:88rpx`、并给带 padding 的元素加 `box-sizing:border-box` ⇒ ①订单搜索行从 64rpx 撑到 88rpx、清除键变宽；②首页每个商品卡 +40rpx（步进器容器 44→88rpx）；③申诉弹层 6 枚胶囊三行约 +114rpx；④争议联系行 108→88rpx、首页错误按钮 104→88rpx（border-box 让 `min-height` 把 padding 算进去，视觉变矮变挤） | 本轮审查 / 2026-12-15 | 证据：`dfabaa4d` diff（`orders.page.css:24-35`、`index.vue:3220-3228`、`order-appeal-sheet.vue:230-248`、`dispute/detail.vue:821-833`、`HomeLanding.vue:766-779`）；同口径先例 `index.vue:2807-2822`（52rpx + `::after`）。**绘制顺序两条**：容器 `::after` 在 DOM 末尾会盖住内部按钮 ⇒ 步进器用负外边距而非伪元素；多行胶囊只向下扩（后绘制的下排接管重叠区），紧邻其下的可点元素必须定位 |
| MA-651 | P3 | fixed（2026-12-15：三处改页面级包裹层——help `.tip-card-cta` 与 login `.login-submit` 各包一层 `<view>`、recharge 把 `mock-recharge` 类并到已有 `.btn-slot` 包裹层；页面级 `min-width/min-height` 随之删除（热区由 `app-button` 自己的 `.app-btn` 88rpx 保证）；门禁 0/0 绿；**已部署（9ac91338）****） | consumer-mp 帮助页 CTA / 登录页提交按钮 / 充值页体验充值按钮 | 页面作用域样式写在 `<app-button>` 宿主上在**支付宝端静默失效**（组件根节点只带自己的 `data-v` 作用域 id，页面规则永不命中，同 `order-detail.vue:176-180` 2026-12-14 实测结论）⇒ 帮助页 CTA 的 `margin-top:20rpx`、登录页提交按钮的 `margin-top:12rpx` 在支付宝端丢失；充值页 `mock-recharge` 的 `opacity:0.82` 降级失效 ⇒ dev 构建下「体验充值」与真「微信支付」按钮外观完全一致，正是该规则要防的误认 | 本轮审查 / 2026-12-15 | 证据：`help.vue:135-141/486-492`、`login.vue:227-236`、`login.page.css:478-484`、`recharge.vue:81-94`、`recharge.page.css:227-232`（修前）；lessons #288 只覆盖「改组件内部样式」这一半，`order-detail.vue` `.action-cell` 包裹层为先例 |
| MA-652 | P2 | fixed（2026-12-15：`parse()` 前置校验——空内容（null/空白）与认不出表头一律抛 `IllegalStateException`（消息带内容摘要），`NO_STATEMENT_EXIST` 零交易日的正路仍在 provider；「表头认得出 + 零数据行」仍返回空列表；表头判据为首个非空行含「交易时间」且含「微信订单号/商户订单号」，兼容 25 列精简表头；新增 3 例（空内容 / 认不出表头带摘要 / 表头在零行）；`WeChatBillCsvParserTest` 17 例 + `PlatformBillProviderContractTest` 8 例全绿，`check:wechat-bill-skip-visibility` 绿；**未部署**） | trade `WeChatBillCsvParser`（微信渠道对账） | MA-649 同族：微信侧解析同样把「读不懂」当「当天无流水」——空内容时 `csv.split("\n")` 得到单元素数组、循环从下标 1 开始 ⇒ 直接返回空列表；垃圾体/错误页每行因列数不足被 `skipped++` 后仍返回空列表（只有 WARN）。而空列表在下游与真零交易日完全不可区分（落 `EMPTY`、任务记 `SUCCESS`）。支付宝侧 MA-649 已 fail-closed，微信侧当时只点了支付宝、留作后续 | 本轮审查 / 2026-12-15 | 证据：`WeChatBillCsvParser:26-30`（修前，无表头校验）与 `:30-35`（短行只计数）；对照 `AlipayBillCsvParser` 的 fail-closed 判据。**口径一致性**：两侧现在都只认「表头在 + 零数据行」为合法空账单；微信零交易日靠 `WeChatPlatformBillProvider` 的 `NO_STATEMENT_EXIST` 分支返回空，不靠解析层猜 |
| MA-653 | P2 | fixed（2026-12-15：新增 `PlatformBillNotProvidedException`（extends `IllegalStateException`，带响应体摘要）；`AlipayBillCsvParser` 识别 HTML/XML 错误页后抛该异常（普通 CSV 读不懂仍抛 `IllegalStateException`）；`ReconciliationService.doReconcile` 捕获后按「平台侧无数据」继续算——台账也空 ⇒ `EMPTY` 不告警，台账有交易 ⇒ 自然算出差额落 `MISMATCH` 并告警；detail 新增 `platformBillMissing` / `platformBillMissingPreview` 留证。新增 4 例（HTML⇒NotProvided、普通 CSV 仍是解析失败、平台未提供+台账空⇒EMPTY 不告警且 detail 留痕、平台未提供+台账有单⇒MISMATCH 告警）；对账相关 57 例绿；**未部署**） | trade `AlipayBillCsvParser` + `ReconciliationService`（支付宝对账） | MA-649 fail-closed 上线后**首日实测**（生产 `9ac91338`，12-15 14:30）暴露出新问题：`reconciliation` 任务落 `FAILED`、`last_message` 为「支付宝对账失败：… bytes=25 preview=`<h1>Error</h1> <p>`」，并已发告警邮件。查证：`bill.downloadurl.query` 调用**成功**（304ms 有 trace）返回了下载地址，但该地址下载回来是 25 字节 HTML 错误页；生产 11-01 以来 22 单**全部 `pay_channel=BALANCE`**（零支付宝交易），微信侧 19 天 `EMPTY` 印证零交易 ⇒ 这是「零交易日」而非故障，但支付宝不给微信那样的 `NO_STATEMENT_EXIST` 明确信号，于是从假绿（当空账单）变成每天 2 封假红（10:30 主跑 + 14:30 重试） | 部署后实测 / 2026-12-15 | 证据：生产 `scheduled_task.reconciliation`（FAILED）+ `docker logs` 里 `AlipayBillCsvParser.parseCsvBytes` 栈；`cabinet_order` 按 `pay_channel` 聚合（22 单全 BALANCE）；`payment_reconciliation` 支付宝仅 12-12~12-14 三天且全 `EMPTY`。**判据边界**：只把「下载内容是 HTML/XML」判为平台未提供账单，普通 CSV 认不出表头仍是解析失败（有反向用例如钉）；台账侧有交易时不得因「平台说没账单」就当平账 |



| MA-163 | P2 | fixed | **已修（2026-11-07）：application.yml Hikari 双层兜底——`connection-init-sql: SET default_transaction_read_only=off`（新建连接复位）+ `max-lifetime=30min`/`idle-timeout=5min`（污染连接最长存活 30 分钟自然淘汰，间歇写失败窗口从无限期压到分钟级）。复验：readOnly 扫描与写事务交替 3 轮无 25006+写冒烟 ✓。根治仍以定位漏复位的 readOnly 长事务为准（117 文件 486 处 readOnly，暂无定向证据）**；历史记录：全局写路径（Hikari 连接池） | **间歇性「cannot execute INSERT in a read-only transaction」（25006）**：UAT 实测两轮窗口（21:05-21:37、22:07-22:19）内所有 app 写随机失败（用户开门失败/consent 日志写失败/购物失败），psql 新连接与重启 trade 后立即恢复；两次重启清池均止血。疑=某 readOnly=true 事务归还连接未复位（486 处 readOnly 事务，Hikari 未配 connection-init-sql 复位），或 Testcontainers 并行压测时的状态串扰；生产同代码⇒存在同型间歇 500 风险 | ZCode UAT R1 / 2026-11-07 | rounds/R1-main-chain.md |

## 待复核线索（未入账，实跑复现后转 MA 编号）

### 线索 #R3-P3：商户端审查 R3 剩余 P3 候选（2026-12-11）→ ✅ 已逐条复核并收口（转 MA-564~575，2026-12-11）

> 来源：商户端 R3 审查（4 组并行初审）。12 条 P3 候选已**逐条读码复核**，全部转 MA 编号并入账索引表（MA-564~575），状态均为 fixing（源码已改 + 单测/门禁绿，未提交/未部署/未实机）。其中 purchase「超时重提」根因为后端契约要求（同 refNo 内容不一致即 409）非 bug，仍以 MA-565 加提示文案改进 UX。无假阳性遗留。
### 线索 #R3-P4：复核对最近修复的观察项（2026-12-11，未入账，待产品/资金口径拍板）

- **WalletPage 的 `RECENT_WITHDRAW_LIMIT = 10` 与后端硬编码耦合 → 结论：维持 P3，不改代码**。成功响应与业务性失败都会清键（`WalletPage.vue:700` / `:725`），只有「202 在途/结果未知」才刻意保留；旧单终态后会出现在 `recentWithdraws` 命中 `matched` 被清。真正滞留需同时满足「同金额 + 旧单已终态 + 被 10 条更新记录挤出窗口 + 页面不重启」，且后果是回放旧单而非第二笔扣款；根治需后端下发 `truncated` 标志，随下次接口演进处理。
- **兑换索引满额淘汰可能删在途键 → 结论：维持登记，不改代码**。`ensureIndexed` 淘汰与既有 `trackKey` 完全同款，触发前提是同一用户同时存在 `REDEEM_INDEX_MAX` 条未终态兑换意图；前端串行兑换达不到该量级。
- **`check-java-batch-query-safety` 的 `topLevelCommaCount` 不识别泛型尖括号 → 待确认，暂不修**。两参数 `toMap` 第二参数内含 `HashMap<String, Long>` 这类泛型逗号时会被当成三参数漏报；但 `<`/`>` 在 Java 里同时是比较运算符，纳入深度计数会引入更大误判面；当前主树 R2 实测 0 命中，先记录限制。
### 线索 #1：供应商对账单页面疑似不可达（R4 复核）→ ✅ 已实证并收口（D28-B15，2026-10-29）

- **来源**（当前代码，非旧文档）：
  - `clients/admin-vue/src/router/index.ts` 有路由 `warehouse-reconciliation`（`/warehouse/reconciliation`，标题「供应商对账单」，meta 无 `perm`）；
  - `clients/admin-vue/src/config/menu.ts` 的 `BASE_NAV` **没有** `warehouse/reconciliation` 条目；
  - `router/index.ts` 的 `beforeEach`：`!nav && !metaPerm` → 一律重定向 `forbidden`（fail-closed），而 `findNavByPath('/warehouse/reconciliation')` 只查 `NAV_ITEMS`，查不到。
- **实跑证实（2026-10-29，Playwright + 超管 13900000001）**：直链 `/admin/warehouse/reconciliation` → `forbidden?from=...`，页面 0 个元素；且全站 grep 无任何入口链到该路由——整页死路，**P1 成立**。
- **额外实测发现**：即使补登记 NAV_ITEMS，挂后端码 `ops:procurement:list` 仍 403——`rbac/me/nav` 的 ACTIVE 菜单表（95 行）没有任何行用该码，`isNavMenuActive` 恒 false；须挂已在 ACTIVE 表里的码（兄弟子页口径 `ops:warehouse:list`）。
- **修复**：见 [admin-vue-debt-tracker.md 十五期 D28-B15](../engineering/admin-vue-debt-tracker.md)（F5 批次）：NAV_ITEMS 补登记 + 菜单码 `ops:warehouse:list`，页内「生成对账单」由 `canList`（=后端注解码 `ops:procurement:list`）收口；Playwright 复测页面可达。R4 无需再开 MA 条目。

## 明细区块（每条一节，追加在文件末尾）

<!-- 模板：
### MA-xxx 标题
- 级别/状态：P1 / open
- 端与页面：admin `/orders`（订单管理 → 退款弹窗）
- 发现人/日期/HEAD：xxx / 2026-10-xx / `<sha>`
- 环境：本地 docker（trade:18080，admin 产物 <sha>）/ 开发者工具 mp-weixin
- 复现步骤：1) … 2) … 3) …
- 期望 / 实际：… / …
- 证据：evidence/MA-xxx-1.png（截图/请求响应/控制台）
- 源码定位：`path/to/file.ts:123`
- 联动影响：consumer-mp `order-detail` 显示 …
- 关联：AU-xxx / D-xx（旧编号，仅线索）
- 修复记录：（fixed 时填：改动、验证方式、门禁结果）
-->

### MA-001 用户分析「30 天」口径 KPI 随所选窗口漂移（active30/new30 与 active7 同源）
- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R1；修复锚 `43a4efe0` + 产物 `c3e0e44d`）
- 端与页面：admin `/user-analysis`（根因在后端 UserBehaviorAnalyticsService）
- 发现人/日期/HEAD：Qoder R1 / 2026-10-31 / `0eb90b49`
- 环境：本地 docker（trade:18080），运营超管账号
- 复现步骤：
  1) GET `/api/v2/ops/admin/growth/user-analysis?days=7`（库内两真实用户 last_order=2026-10-16/10-22，均在 30 天窗口内、7 天窗口外）→ `activeUsers7d=0, activeUsers30d=0, newUsers30d=0`，真值 active30=2、new30=2；
  2) `?days=90` 并回填 22 个 last_order=2026-08-20 的订单后探针 → `activeUsers30d=24`（真值 2，把 90 天窗口内活跃全计入「30 天」）；
  3) UI 近 7 天档 KPI 卡「活跃用户 0 / 30 天 0」。
- 期望 / 实际：`activeUsers30d`/`newUsers30d` 恒为近 30 天口径（标签写死「30 天」）/ 实际随 `days` 参数同窗：days<30 漏人（0），days>30 虚增（24）。
- 根因：`computeWindowMetrics` 只遍历 `windowOrders`（days 窗口），`active30++`/`active7++` 在同一循环对同一批用户计数 ⇒ active7≡active30≡「days 窗口活跃数」；`new30` 虽用 `since30` 比对首单，但迭代集仍是 days 窗口订单，days<30 时漏人。
- 证据：evidence/R01-useranalysis-active30-window-7d.png（近 7 天档 KPI=0/0）
- 源码定位：`services/trade-service/src/main/java/com/aicabinet/trade/service/UserBehaviorAnalyticsService.java:106-140`
- 联动影响：运营按「30 天活跃」判断大盘规模时，选 7 天档会读成 0（误判无活跃），选 90 天档读成 24（虚增 12 倍）。
- 修复记录：2026-10-31 fixed（commit 见 R1 批次）。`computeWindowMetrics` 改三窗口独立计数（7d/30d 固定 + days 窗口），订单查询取 `min(sinceWin, since30)` 并集；钉测 `summary_days7_active30AndNew30_stayFixed30dWindow`、`summary_days90_active30_notInflated_andDormantList_notTruncatedAt20`（UserBehaviorAnalyticsServiceTest，4/4 绿）；活栈容器重建后探针 days=7/30/90：active30 恒 2、new30 恒 2、orders 随窗口（0/14/14）。口径依据 CB-081。

### MA-002 沉睡名单静默截断 20 条，导出与召回弹窗按截断值显示
- 级别/状态：P3 / **fixed**（2026-10-31，Qoder R1；修复锚 `43a4efe0` + 产物 `c3e0e44d`）
- 端与页面：admin `/user-analysis`（沉睡用户表格 + 导出沉睡名单 + 召回弹窗）
- 发现人/日期/HEAD：Qoder R1 / 2026-10-31 / `0eb90b49`
- 环境：本地 docker（trade:18080）；回填 22 个 30-90 天沉睡用户（user_id 1990000001-22，已清理复原）
- 复现步骤：
  1) 回填 22 个 last_order=2026-08-20 的 PAID 订单+用户（`cabinet_order` 触发器 cutoff 2026-09-10 之前免 inventory 断言）；
  2) UI 沉睡 KPI=22，表格仅 20 行、无「仅显示前 20」提示；
  3) 点「导出沉睡名单」→ CSV 仅 20 行（前端 `s.dormantUsers` 已被截断）；
  4) 召回弹窗「目标人数 20 人」（真实 22）。
- 期望 / 实际：导出/展示口径与 KPI 一致（22 人），或明示截断 / 实际静默截 20。
- 根因：`UserBehaviorAnalyticsService.summary` 中 `if (dormant.size() > 20) dormant = dormant.subList(0, 20)`（dormantTotal 传全量，列表截 20，前端无从得知全量）。
- 证据：evidence/R01-useranalysis-dormant-truncated-30d.png、evidence/R01-useranalysis-recall-dialog-7d.png
- 源码定位：`services/trade-service/src/main/java/com/aicabinet/trade/service/UserBehaviorAnalyticsService.java:55-58`；前端导出 `clients/admin-vue/src/views/growth/UserAnalysisView.vue:257-269`
- 联动影响：召回不受影响（后端 `UserRecallService` 自行取全量、上限 1000），但运营按弹窗「20 人」核对发放数会对不上；导出名单不完整。
- 修复记录：2026-10-31 fixed。截断 20→`MAX_DORMANT_RETURNED=1000`（与 `UserRecallService.MAX_RECALL_USERS` 对齐）；回填 22 个沉睡用户复测：KPI=22、表格 22 行、导出同源。UI 回归截图 evidence/R01-useranalysis-fixed-dialog-22-full.png。测试数据已清理（0/0）。

### MA-003 召回弹窗「近 {{days}} 天沉睡名单」文案与实际固定 30-90 天窗口不符
- 级别/状态：P3 / **fixed**（2026-10-31，Qoder R1；修复锚 `43a4efe0` + 产物 `c3e0e44d`）
- 端与页面：admin `/user-analysis`（一键召回弹窗）
- 发现人/日期/HEAD：Qoder R1 / 2026-10-31 / `0eb90b49`
- 环境：同 MA-002
- 复现步骤：选「近 7 天」→ 沉睡表格仍有 22 人（固定窗口）→ 点「一键召回」→ 弹窗显示「20 人（近 7 天沉睡名单，最多 1000 人）」。
- 期望 / 实际：文案「30-90 天沉睡名单」（沉睡窗口固定，`UserBehaviorAnalyticsService` 用固定 dormantCutoff/dormantFloor，与 days 无关；后端召回同源）/ 实际按所选 days 动态拼「近 7 天」，误导运营以为召回目标随窗口变化。
- 证据：evidence/R01-useranalysis-recall-dialog-7d.png
- 源码定位：`clients/admin-vue/src/views/growth/UserAnalysisView.vue:191`
- 联动影响：纯文案；行为本身一致（前后端都用同一固定窗口名单）。
- 修复记录：2026-10-31 fixed。`UserAnalysisView.vue` 弹窗改「{{ s?.dormantUsers30d ?? 0 }} 人（30-90 天沉睡名单，最多 1000 人）」——人数取全量 KPI 字段、窗口文案写死真实口径；复测弹窗显示「22 人（30-90 天沉睡名单）」。
### MA-004 品类维度显示裸字典码「1」（销售报表 + 大屏同源）

- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R1；修复锚 `355bb308`）
- 端与页面：admin `/sales-reports`（销售报表 → 品类维度）与 `/big-screen`（品类销量榜）——同一后端方法，两页同时受影响
- 发现人/日期/HEAD：Qoder R1 / 2026-10-31 / 发现于 R1 轮内（开轮基线 `4a96b0af`；精确观测 SHA 未记，故不假装精确定位）
- 复现步骤：1) `/sales-reports` 选品类维度出报表 → 类目列显示 `1` 而非中文品类名；2) `/big-screen` 品类榜同样显示裸码
- 期望 / 实际：与消费者目录一致的中文品类标签 / 直接透出 `sku_catalog.category` 里存的 `category_code` 字典值
- 根因：`CompetitiveGapService.aggregateByCategory` 归并键取 `sku_catalog.category`（存的是 `category_code` 字典值），此前**未过 `SysDictService` 翻译**就进展示字段。
- 证据：无独立截图（缺陷与结论记在 [rounds/R01-overview.md](rounds/R01-overview.md) 的 `/sales-reports`、`/big-screen` 两节）
- 源码定位：`services/trade-service/src/main/java/com/aicabinet/trade/service/CompetitiveGapService.java`（`aggregateByCategory`，修复后构造函数多注入 `SysDictService`）
- 联动影响：任何复用该品类维聚合结果的读面（报表导出 CSV 同列）都会带裸码。
- 修复记录：2026-10-31 fixed（`355bb308`）。与消费者目录同口径经 `SysDictService` 翻中文；**未收录的历史自由文本原样透出、空值仍归「未分类」**（刻意不改成 fail-closed 报错，避免历史数据把整张报表打死）。钉测 `CompetitiveGapSalesReportTest.salesReport_categoryDim_translatesDictCodeToLabel`。回归索引见 [regression-index.md](regression-index.md)。

### MA-005 运营大屏头部在窄视口下标题与右侧信息重叠溢出

- 级别/状态：P3 / **fixed**（2026-10-31，Qoder R1；修复锚 `5a62f77e` + 产物 `0eb90b49`）
- 端与页面：admin `/big-screen`（全屏路由，头部区）
- 发现人/日期/HEAD：Qoder R1 / 2026-10-31 / 发现于 R1 轮内（开轮基线 `4a96b0af`）
- 复现步骤：1) 浏览器窗口收窄（非 1920 投屏档）；2) 头部标题与右侧时间/指标区互相压字、溢出容器
- 期望 / 实际：窄视口下不重叠（可换行/收缩）/ 绝对定位头部两坨文字打架
- 证据：`evidence/R01-big-screen.png`（修复前重叠）、`evidence/R01-big-screen-narrow-fixed-558.png`（修复后同视口档复验）
- 源码定位：`clients/admin-vue/src/views/dashboard/BigScreenView.vue`（+19 行窄视口样式）
- 联动影响：无（纯展示层）。
- 修复记录：2026-10-31 fixed。样式层收口，未动布局结构；产物随 `0eb90b49` 提交。🔴 **未解债**：无自动用例（1280/1920 双视口截图断言待 R10 补），且**严格 1920px 投屏档本轮未测**（见 R01 报告大屏节）。

### MA-006 `displayBizNo` 兜底把可读编号剥成假短号，显示的单号搜不到

- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R2；发现锚 `8e12c11f` → 修复锚 `56100ddc` + 产物 `4715e6d9`）
- 端与页面：首发 admin `/orders`（订单号列 + 详情抽屉「订单号」）；根因在三端共享函数 `packages/shared-uni/src/format.ts` 的 `displayBizNo` ⇒ **merchant-mp / consumer-mp 所有用它展示单号的位置同受影响**
- 发现人/日期/HEAD：Qoder R2 / 2026-10-31 / `8e12c11f`
- 复现步骤：
  1) `/orders` 关闭「隐藏零元单」→ 第三行订单号列显示 **`20001`**；同页 API 真值是 `E2E-TAIL-0001`（`GET /api/v2/ops/admin/orders?page=0&size=10&excludeZero=1` 实测三行：`1792659779535535992400`、`1792659650288345016481`、`E2E-TAIL-0001`）；
  2) 关键词框输入 `20001` → 查询 → 请求 `q=20001&excludeZero=1` → **共 0 条 / 空态「暂无订单」**；
  3) 输入真值 `E2E-TAIL-0001` → 共 1 条（证明不是搜索功能坏，是显示值不可搜）；
  4) 同一行「更多操作 → 复制单号」复制的是 `row.orderId`（真值，`OrderListView.vue:1134` `copyOrderId(row.orderId)`）⇒ **同一行显示与复制不一致**。
- 期望 / 实际：列表显示的单号可直接用于搜索与对账 / 显示的是剥出来的假短号。
- 根因：`displayBizNo` 末段兜底 `const digitsOnly = raw.replace(/\D/g, ''); return digitsOnly.length >= 4 ? digitsOnly : raw;`（format.ts:308-309）。对「剥完已知前缀后仍含字母」的可读编号，它取纯数字：`E2E-TAIL-0001` → `20001`（丢掉首字母 `E` 与 `TAIL` 段）；按同一条规则，本轮造数前缀 `AUDIT-R1-0001` 会被显示成 `10001`（与 SKU 编号 `10001` 撞形）。
- 证据：`evidence/R02-orders-list.png`（第三行显示 `20001`）、`evidence/R02-orders-displayid-search-miss.png`（关键词 `20001` → 暂无订单）；上述两组 API 响应
- 源码定位：`packages/shared-uni/src/format.ts:268-310`（`displayBizNo`）；调用面含 `clients/admin-vue/src/views/orders/OrderListView.vue:139+`、`components/device/DeviceRelatedRecordsTab.vue`、`components/warehouse/WarehouseMovementsTab.vue` 等
- 联动影响：任何展示 `displayBizNo(...)` 的列表/详情/弹窗（三端）都可能给出不可回查的短号；客服/运营按屏幕上的号去搜必然 0 结果。
- 关联：**项目已对该类缺陷定过性**——同文件 `shortBizNo` 的 `@deprecated` 注释（2026-09-18 起）理由就是「列表取末尾 N 位、详情页给全号 ⇒ 同一单号两处对不上，客服按列表号搜不到」。既有钉测（`clients/merchant-mp/src/utils/biz-no.test.ts`）只锁了「PD 可读单号原样」「纯数字原样」，**没有覆盖本兜底分支** ⇒ 属漏网回归面。
- 修复记录：2026-10-31 fixed（`56100ddc`）。`displayBizNo` 末段兜底由「取全部数字」改为**原样返回**——走到该分支的都是「剥完已知前缀仍含字母」的混合编号，数字段不等价于编号本身；已知前缀剥完是纯数字的（`PO-12`→`12`）约定**不动**。
  - 回归：`clients/merchant-mp/src/utils/biz-no.test.ts` 新增 3 例（`E2E-TAIL-0001`/`AUDIT-R1-0001` 原样 + `PO-12`→`12` 保持），6/6 绿；
  - 活栈复验（产物 `4715e6d9`，硬刷 ignoreCache）：`/orders` 第 9 行订单号由「20001」变 **`E2E-TAIL-0001`**，关键词输入该显示值 → 共 1 条（修复前 0 条）。证据 `evidence/R02-orders-displayid-fixed-searchable.png`。
  - 影响面：`displayBizNo` 三端 34 个文件在用；生产真实单号是纯数字（早分支原样返回），本改动只改「混合字母编号」这一类。

### MA-007 开门记录「类型」筛选只在当前页生效，结果漏数据且分页总数谎报

- 级别/状态：P1 / **fixed**（2026-10-31，Qoder R2 轮末批次；发现锚 `fc5a6bde` → 修复锚 `124e03ff` + 产物 `9637a884`）
- 端与页面：admin `/sessions` 开门记录 → 筛选行「类型」下拉（消费/补货/运维/盘点）
- 发现人/日期/HEAD：Qoder R2 / 2026-10-31 / 发现锚 `fc5a6bde`
- 复现步骤：
  1) 打开 `/sessions`「全部」→ `共 72 条`（= SQL `select count(*) from shopping_session` = 21 CANCELLED + 24 COMPLETED + 22 DISPUTED + 5 FAILED ✅）；
  2) 点「已完成」tab → `共 24 条`（= SQL 真值 ✅，服务端参数 `state=COMPLETED`）；
  3) 类型选「消费」→ UI 变 **`共 13 条`**，而网络面板显示这次查询的请求仍是 `/api/v2/ops/admin/sessions?page=0&size=20&state=COMPLETED`（**没有类型参数**）；
  4) 真值对照：`GET /sessions?page=0&size=200&state=COMPLETED` → 24 条里 `sessionKind=CONSUMER` 有 **17** 条 ⇒ 少 4 条（落在第 2 页，被页内过滤吃掉）。
- 期望 / 实际：类型筛选应服务端生效、返回该筛选下全量并可翻页 / 只过滤当前页 20 行，且把 `total` 替换成过滤后的页内条数。
- 根因：`clients/admin-vue/src/views/sessions/SessionListView.vue:465-470` —— `fetchPage` 内 `rows = rows.filter(r => (r.sessionKind || 'CONSUMER') === kindFilter.value)`，随后 `const total = rows.length < before ? rows.length : (data.total ?? 0)`。该处注释写着「本页有剔除 → total 跟过滤后（禁「共 N + 空表」#205）」⇒ **是修 lessons #205 时用「页内计数」替代，代价换成了跨页漏数据**。
- 后端侧：`AdminDashboardController.java:271-284` 的 `/ops/admin/sessions` 参数集里**没有 kind/sessionKind** ⇒ 正解需要后端加参数 + mapper 过滤 + 前端把 `kindFilter` 进 query，并 regen openapi/shared-types（预检 `openapi-regen` 门禁会拦，见记忆坑：改 Controller 加参数必须 regen）。
- 联动影响：`useListCsv` 的 `pickSelected(crud.displayItems)` 同源 ⇒ **导出也只含当前页过滤结果**；`stuckOnly`/滞留置顶等其它页内过滤若与类型叠加，同样受本页内过滤语义影响。
- 证据：`.tmp` 探针（API 24 条中 CONSUMER=17）+ UI 三次观测（72 / 24 / 13）与请求 URL 记录；截图见 `evidence/R02-sessions-*.png`
- 关联：lessons #205（「共 N + 空表」旧缺陷，本次是其反向代价）；与 MA-006 同属「界面显示值 ≠ 可回查真值」类。
- 门禁化候选：PLAN 台账新增一条 —— **列表页客户端 `rows.filter(` 出现在 `fetchPage` 内即红**（除显式 allowlist），强制「筛选必须服务端化」。这条 R2 抓到两次（MA-006 是显示层，本条是取数层），值得钉。
- 修复记录：2026-10-31 fixed（`124e03ff` + 产物 `9637a884`）。
  - **同源做法**：新增 `support/SessionKind`（类型名 + 幂等键前缀的唯一字面量源），`DeviceValidationService` 的三个谓词改读同一批常量，mapper 条件也从这里取 ⇒ 没有把规则抄成第二份 SQL 字符串（铁律 16）。
  - 筛选进 `SessionFilterCriteria.sessionKind`，条件与 Java 判定顺序等价（OPS > RESTOCK > STOCKTAKE > CONSUMER）；🔴 取反一律写 `key IS NULL OR key NOT LIKE ...`——`NOT LIKE` 对 NULL 求值为 NULL，直接 `notLikeRight` 会把**没有幂等键的消费者会话整批判掉**（IT 里专门钉了这条）。
  - `/sessions` 与 `/sessions/export` 均加 `kind` 参数，未知值 **400**（不静默忽略筛选）；导出审计留痕带上 kind，事后能还原拖的是哪一类。`openapi.ts` 同批 regen（+2 行）。
  - 前端：`kind` 进 query，删掉 `fetchPage` 内的 `rows.filter(...)` 与「页内条数顶替 total」逻辑。
  - 验证腿（四腿齐）：① `SessionKindFilterSqlIT` 真库 2/2 绿（SQL 过滤结果逐个等于 `sessionKind()`、四类之和=全表、NULL 键留在 CONSUMER）；② 既有 `DeviceValidationServiceSessionKindTest` 3/3 绿；③ API 真值：已完成∩消费 **17**（RESTOCK 4 + STOCKTAKE 3 + OPS 0，四类之和=24=已完成全量）；④ 活栈 UI 重建产物后：**共 17 条 / 17 行**，请求 `?state=COMPLETED&kind=CONSUMER`，console 0 error。

### MA-015 一致性巡检对「无批次历史订单」误报 MISSING_SALE

- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R6；发现锚 `d5c22e8c` → 修复锚 `（本批）` + 容器重建后巡检复跑）
- 端与页面：admin `/consistency` 数据一致性 → 巡检规则 `checkCrossLinkMissingSale`（CROSS_LINK/A）
- 发现人/日期/HEAD：Qoder R6 / 2026-10-31 / 发现锚 `d5c22e8c`
- 复现：页面 `未通过 5`，其中 2 条为 `SALE|1792659779535535992400` / `SALE|1792659650288345016481`，文案「已付有货且柜机有批次账本，但缺少 SALE+ORDER 库存流水」。
- 真值：两单 2026-10-22 支付，`cabinet_order_line.batch_no` **为空**（当时无批次，走无批次扣减，`inventory_deducted=true`）；该柜批次账本 `device_sku_lot` 最早 2026-10-26 建立 ⇒ **下单时刻不可能有 SALE 批次流水**；全库 `inventory_movement` 中 `SALE` = 0 条（只有 ADJ/SELL_OFF/RESTOCK）。
- 根因：规则只判断「设备现在存在批次账本」，未要求「订单行本身带批次」（`DataConsistencyService.checkCrossLinkMissingSale:1207-1224`）。
- 期望 / 实际：只对「从批次中扣减的销售」要求 SALE 流水 / 历史无批次订单被永久判红，检测器噪音会让人不信这张表。
- 证据：上述 SQL 真值 + 规则源码
- 源码定位：`services/trade-service/src/main/java/com/aicabinet/trade/service/DataConsistencyService.java:1207-1224`
- 关联：与 [[project-real-cabinet-settlement-test]] 的真柜结算时序一致（先有订单、后建批次）。
- 修复记录：2026-10-31 fixed。`checkCrossLinkMissingSale` 的「缺 SALE 流水」分支增加前提
  `EXISTS (SELECT 1 FROM cabinet_order_line bl WHERE bl.order_id = o.order_id AND COALESCE(bl.batch_no,'') <> '')`
  ——只有「从批次扣减」的销售才可能产生批次流水；并加注释说明历史无批次订单的时序。
  - 规则 SQL 前后对比（真库）：旧规则命中 **2** 条（正是那两笔 10-22 订单）→ 新规则 **0** 条，其余订单不受影响（库里只有这 2 笔 PAID）。
  - 活栈验证：容器重建后调用 `POST /consistency/run` → `failCount = 3`（仅剩三条争议 CROSS_LINK），SALE 误报消失；记录表状态 FAIL 5 → **3**。
  - 说明：MA-016 已于 2026-11-16 按推荐修复（识别类无单争议合法，规则排除 `category=RECOGNITION`）。

### MA-018 字典同名标签 8 组（下拉重复项）

- 级别/状态：P3 / **open（门禁已加，清理方向待拍板）**
- 端与页面：admin 各页字典下拉（首见 `/feedback` 状态筛选「已回复」出现两次）
- 发现人/日期/HEAD：用户 2026-10-31 指出 → Qoder R7 全量排查 / 锚 `c433222e`
- 复现：`/feedback` 状态筛选出现「已回复」两次；全量 SQL 扫出 **8 组**同 type 同 label 的 ACTIVE 项。
- 根因：`SysDictBootstrap` **刻意**为历史数据保留了兼容别名（两套词表并存），例如
  `split_status` 同时种 `WECHAT_SUBMITTED`/`SUBMITTED`（都叫「已提交」）、
  `session_kind` 把 `SHOPPING`（其实是 `session_state` 的值）也种成「消费」。
  这不是散落手工数据；只在**下拉选项**层表现为重复。
- 门禁（已上线）：`DictLabelUniquenessIT`（Testcontainers + Flyway 全量迁移后断言 ACTIVE 字典无同名标签，
  棘轮白名单 8 组双向校验：新增重名红 / 清单多余红），已登记 `check-docker-tests-guarded`（job=integration）。
  首次实跑证据：`实际：{enable_status|停用=…, feedback_status|已回复=HANDLED,REPLIED, …}`。
- 清理方向（待拍板）：
  A. 清理式：每组定规范值，旧值停用/删除 + 迁历史数据（历史标签可能掉回裸码）；
  B. **选项层收敛（推荐）**：字典保留全部值用于历史渲染，只在「下拉选项」返回规范值（配 canonical 清单）——不动数据、不丢历史标签。
- 规范值证据：feedback→HANDLED（UserFeedbackService:118 写）、ops_alert→RECON_MISMATCH（ReconciliationService:216/283）、
  restock_line→PULL_OFF（ReplenishmentService:82/1705，读取端仍兼容 PULL/REMOVE）、split_status→WECHAT_*（RevenueSplitService:27）、
  warehouse_movement→MANUAL_INBOUND（WarehouseService:261）。
- 修复记录：（待选题后填）

### MA-017 短信验证码校验非原子，并发可双花

- 级别/状态：P3 / **fixed**（2026-10-31，Qoder R7；发现锚 `04d946c7` → 修复锚（本批））
- 端与接口：consumer `POST /api/v2/auth/login`（及后台重置密码同链路）→ `SmsCodeService.verifyCode`
- 复现（代码判据 + 钉测）：旧实现 `findTopBy...` 读出未用码 → `entry.setUsedAt(now); save(entry)`，两步之间无行锁/无条件更新 ⇒ 两个并发请求都能读到未用、都判定成功。
- 影响：同一手机号同一码可在并发窗口内被消费两次（例如两个登录请求同时换取会话）；不改余额/资金，故定 P3。
- 修复：新增 `SmsVerificationCodeMapper.markUsedIfUnused(id)`（`UPDATE ... SET used_at=now WHERE id=? AND used_at IS NULL`，返回是否抢到）；`verifyCode` 成功分支改为条件抢占，抢不到 ⇒ 判失败但**不计失败次数**（避免误烧新码）；mock 码分支的 `markLatestUsed` 同改。
- 钉测：新增 `SmsCodeServiceTest` 4 条（正确码走原子消费 / 并发已消费不计失败 / 过期码标记已用 / 第 5 次错码烧码），4/4 绿。
- 说明：dev 的 `SMS_MOCK_CODE` 会让配置的万能码短路校验（仅 mock 开启时生效，生产由 `ProductionStartupValidator` 禁止），故双花的活栈复现需关 mock-code；本轮以钉测为判据。

### MA-016 争议「已结案但无关联订单」误报（2026-11-16 已修）

- 级别/状态：P3 / **fixed**（2026-11-16 按推荐修；原 2026-10-31 wontfix 作废）
- 端与页面：admin `/consistency` → `checkCrossLinkDispute`
- 现象：`DSP|…`「争议已结案但缺少关联订单」；dev 实查 **8 条**全部是 `category=RECOGNITION` 的识别超时争议（`items=[]`、`resolution_items=[]`、本次未扣款），会话本就无订单，属合法无购买形态。
- 规则：`RESOLVED/CLOSED` 且会话无订单 ⇒ 记 CROSS_LINK；原判未区分识别类合法无单。
- 修复：`checkCrossLinkDispute` 的「结案缺单」分支增加 `UPPER(COALESCE(d.category,'')) <> 'RECOGNITION'`；`OPEN` 且订单已 PAID 的分支不动；dev 8 条不再判 CROSS_LINK。
- 真栈验证（2026-11-16 22:55，重建镜像后）：`data-consistency` SUCCESS，不一致总数 **19→11**；8 条 `DSP|…` 全部转 `FIXED`。
- 原拍板（2026-10-31）：规则保持原样、3 条演示数据人工处理；**2026-11-16 用户改判**：按推荐修，避免 `/consistency` 永久挂合法红掩盖新问题。
- 旁证：同批的另一条对齐差异（`payment_reconciliation` 2026-10-05 BALANCE，diff 500 / 未匹配 1，`detail.demo=true`）也由用户定为「人工平账留痕」——已执行：status→MATCHED、diff/unmatched 归零，原始值写入 `detail.manualClose`（`originalDiffCents=500`、`originalUnmatched=1`、`by=R6-audit`）；页面复验「批次总数 7 / 差异 0 / 匹配 7」。

### MA-014 「账务明细」默认只查近 7 天且不交代，空态误导

- 级别/状态：P3 / **fixed**（2026-10-31，Qoder R6；发现锚 `ecf45bb2` → 修复锚 `87e6beb1` + 产物 `56d58377`）
- 端与页面：admin `/fund-bills` → 账务明细 tab
- 发现人/日期/HEAD：Qoder R6 / 2026-10-31 / 发现锚 `ecf45bb2`
- 复现：账期选择器留空（默认）打开账务明细 → `共 0 条` + 「暂无流水」；API `GET /ops/admin/fund/ledger?page=0&size=20` → `total=0`，而加 `fromDate=2026-10-01&toDate=2026-10-31` → **total=6**（3 笔订单 × 实付/通道费/商户入账三类分录）。
- 根因：`FundBillService.listLedger` 默认窗口 `now-7d → now`（:332-333），页面 `range` 默认 null 且只提示「支持跨月，单次不超过 90 天」，**没写默认窗口**；账期留空时没有任何线索指向「7 天」。
- 期望 / 实际：留空应交代窗口（或在空态里给出「试试选账期」）/ 静默只看 7 天，看起来像没数据。
- 证据：上述两次 API 对照（0 vs 6）
- 源码定位：`services/trade-service/src/main/java/com/aicabinet/trade/service/FundBillService.java:332-333`；`clients/admin-vue/src/views/finance/FundBillView.vue:42,460-462`
- 关联：MA-010（14 天窗口）同族；不改变默认行为，只补交代。
- 修复记录：2026-10-31 fixed（`87e6beb1` + 产物 `56d58377`）。账期提示补「留空＝『账务明细』只看近 7 天」；空态分三态（有搜索词 / 未选账期 / 已选账期）分别给文案。**后端默认窗口一行未动**（7 天是既定行为，放宽需另行拍板）。
  - 活栈复验：提示文本与空态文本均按预期渲染；再加 10 月账期可看到 6 条分录（与 `wallet_ledger` 的 SPLIT 150/350、通道费合计 ¥0.03 对上）。

### MA-013 打印预览纸张在窄视口溢出、不居中

- 级别/状态：P3 / **fixed**（2026-10-31；发现锚 `5fd3e04a`（用户在 R4 实测中指出）→ 修复锚 `1f18d352` + 产物 `a3aa3097`）
- 端与页面：admin `/print`（采购收货单 / 拣货单预览）
- 复现：内置浏览器 702px 打开 `/print?type=picking&outboundId=15` → 纸张右侧被截、页面横向滚动；`margin: 24px auto` 因内容宽（720+80）> 视口而失效，视觉上贴左。
- 根因：`.print-sheet { width:720px; padding:32px 40px }` 未计入内边距、无上限收缩。
- 修复：`box-sizing:border-box; width:min(720px, calc(100% - 32px))` + `@media (max-width:760px)` 收紧内边距；`@media print` 原有 100%/margin:0 规则不动（打印纸面不受影响）。
- 验证（无头 Playwright 两个宽度）：702 → 宽 670、左右各 16、无横向滚动；1600 → 宽 720、左右各 440；均 `centered=true`。证据 `evidence/R04-print-centered-702.png` / `-1600.png`。
- 关联：R4 批 2「/print 打印单据」维度 5。

### MA-012 投放计划「关键词」为前端本页过滤，行数与总数不符

- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R3 门禁批；发现锚 `423bdfe4` → 修复锚 `bb68e077` + 产物 `cb031e79`）
- 端与页面：admin `/ad-campaigns` 投放计划 → 关键词
- 发现人/日期/HEAD：Qoder R3（新门禁 `check:list-filter-server-side` 首扫）/ 2026-10-31 / 发现锚 `423bdfe4`
- 复现步骤：`AdCampaignsView.vue:312-325` fetchPage 里 `const items = kw ? (data.items||[]).filter(matchKeyword) : …`，`total` 仍 `Number(data.total)`；若某关键词只命中第 2 页的行，则列表为空但底部仍显示「共 N 条」；若命中当前页 3 行，则显示 3 行 + 「共 20 条」。
- 期望 / 实际：关键词服务端过滤、`total` 与命中集合一致 / 只过滤当前页且总数不联动。
- 根因：同 MA-007/MA-011（注释「关键词沿用前端过滤（只作用于当前页，与原 displayRows 行为一致），total 仍取服务端值」）。
- 证据：代码判据 + 门禁首扫输出
- 源码定位：`clients/admin-vue/src/views/growth/AdCampaignsView.vue:322-324`
- 关联：MA-007 / MA-011；门禁 `scripts/check-list-filter-server-side.mjs`（本轮落地）
- 修复记录：2026-10-31 fixed（`bb68e077` + 产物 `cb031e79`）。`/ops/admin/ad/campaigns` 加 `q`（匹配 活动名称/状态值）与 `status`（精确）参数，条件进 SQL；前端关键词进 query、中文状态标签先翻成值再作为 `status` 传（保住「按标签搜」），删除本地 `matchKeyword` 与页内过滤。
  - 验证：API `?q=RUNNING` → `total=1 items=1`（与 SQL `ad_campaign` RUNNING=1 一致）、`?q=点击` → 0；容器重建 + openapi regen（+4 行）；admin 产物重建；console 0 error。
  - 同批落地门禁 `check:list-filter-server-side`（自测 9 条断言 + 棘轮白名单 3 条 + 聚合链接线），**本条是该门禁首扫抓到的**——即「先有门禁再有修复」，后续同类写法在 CI 直接红。

### MA-011 设备运维「关键词」为前端本页过滤，跨页搜不到且总数谎报

- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R3；发现锚 `54b807dd` → 修复锚 `f9bdf3f6` + 产物 `2bf02669`）
- 端与页面：admin `/device-ops` 设备运维 → 关键词
- 发现人/日期/HEAD：Qoder R3 / 2026-10-31 / 发现锚 `54b807dd`
- 复现步骤：列表 `size=50`、总 54 条 ⇒ 第 2 页只有 4 条；输入一个只命中第 2 页事件的 ID/详情关键词 → 后端仍只返回第 1 页 50 条，前端在这 50 条里 `.filter()` ⇒ **0 条**，且 total 被替换成 0。
- 期望 / 实际：关键词应服务端过滤、可命中全量窗口内事件 / 只在当前页里搜。
- 根因：`DeviceOpsMonitorView.vue:241` `filterByKeyword(rows)` + 取数处「有剔除时 total 跟可见行一致」（注释引 lessons #205/#208）；后端 `/device-ops/events` 当时没有关键词参数。
- 证据：代码判据 + MA-007 同族实测（同一台机、同样的页内过滤写法）
- 源码定位：`clients/admin-vue/src/views/devices/DeviceOpsMonitorView.vue:241`（修复后该方法删除）
- 关联：MA-007（`/sessions` 类型筛选同族）；R2 提出的门禁候选 `check:list-filter-server-side` 正是为这类设的。
- 修复记录：2026-10-31 fixed（`f9bdf3f6` + 产物 `2bf02669`）。`/device-ops/events` 加 `q`（匹配 事件ID/设备编号/标题/详情，mapper 里 `LIKE` + `CAST(event_id AS TEXT)`），前端关键词进 query 并**删除 `filterByKeyword` 与「页内条数顶替 total」**。
  - 活栈/API 验证：取放宽窗口下**第 2 页首条事件 ID（69）**做关键词 → `total=1`（修复前这种只在第 2 页的事件必然 0 条）；
  - 同批实测中文关键词 `设备离线`：API 14 天窗口内 27 条 = SQL `title LIKE '%设备离线%' AND created_at > now()-14d` 27 条（终端直接 curl 中文会因 GBK 编码得 0，必须用 UTF-8 编码发请求——这条也记进交接注记）。

### MA-010 设备运维列表后端写死 14 天窗口，前端不交代也不可改

- 级别/状态：P2 / **fixed（含 from/to 参数）**（2026-10-31，Qoder R3；发现锚 `e326601f` → 修复锚 `7dce0f04` 文案 + `f9bdf3f6` 参数 + 产物 `2bf02669`）
- 端与页面：admin `/device-ops` 设备运维（事件列表）
- 发现人/日期/HEAD：Qoder R3 / 2026-10-31 / 发现锚 `e326601f`
- 复现步骤：
  1) 打开 `/device-ops` → 分页器 `共 54 条`；
  2) SQL 真值：`select count(*) from device_ops_event` = **100**（类型分布 OFFLINE 45 / NO_SALES 28 / FAULT 21 / AISLE_AUDIT 6，且 `device_id` 全部能在 `device_info` 找到 ⇒ 不是孤儿行）；
  3) 筛选项只有 类型 / 级别 / 设备 / 关键词，**没有任何时间范围控件**；页面 hint 只说「与交易异常分流…事件 ID 默认升序」，不提 14 天。
- 期望 / 实际：要么在页面上写明窗口、要么给出可改的时间范围 / 静默截断，运营以为「共 54 条」就是全部运维事件。
- 根因：`CompetitiveGapService.listDeviceOpsEvents`（:376-380）把查询窗口硬编码成 `Instant.now().minusSeconds(86400L * 14)` ~ `now()`，controller `/device-ops/events` 也没有 from/to 参数（`OpsGapFeaturesController.java:183-195`）。
- 证据：`.tmp/r3-device-ops.json`（`paginationTotal=共 54 条` + 请求 `?page=0&size=50&sortDir=asc`）+ 上述 SQL；截图 `evidence/R03-device-ops-pass.png`
- 源码定位：`services/trade-service/src/main/java/com/aicabinet/trade/service/CompetitiveGapService.java:376-380`
- 联动影响：`/device-kpi` 的「离线事件」是**另一条口径**（今日上海时区新建的 `DEVICE_OFFLINE` 异常数，实测 2 = SQL 2 ✅ 正确），两者别混；商户端理货记录-盘点复用同一查询（CB-050 注释）⇒ 也受同一 14 天窗口影响。
- 关联：与 MA-008 同族（口径不交代）；与 MA-009（截断不交代总数）同族。
- 修复记录：2026-10-31 fixed 档 A（`7dce0f04` + 产物 `8a7c9418`）。页面 hint 追加「仅统计近 14 天事件（后端固定窗口，更早事件本页不返回，故『共 N 条』不是全量）」。活栈复验：文案已渲染、分页仍 `共 54 条`、console 0 error（`evidence/R03-device-ops-pass.png`）。
  - **用户拍板（2026-10-31）：加 from/to 参数**，已落地（`f9bdf3f6`）：`/device-ops/events` 新增可选 `from`/`to`，**两者都空时仍回落既有 14 天默认窗口** ⇒ 商户端理货-盘点（CB-050 同一查询）行为不变。前端加「时间」daterange，右端取当天 23:59:59.999。
  - 活栈验证：选 2026-10-01~10-31 → 请求带 `from=2026-09-30T16:00:00.000Z&to=2026-10-31T15:59:59.999Z`，列表 `共 80 条`；不选 → `共 44 条`；同刻 SQL `all=80 / within14d=44` **完全一致**。
  - 🔴 集成踩坑：Element Plus daterange 默认 v-model 回 **Date 对象**，而代码按 `number` 判 `Number.isFinite` ⇒ 一开始永远不带 from/to；加 `value-format="x"` 才通（已修 `0c5d76b6` 系列）。
  - 同轮澄清：`/device-kpi` 的「离线事件」是**另一条口径**（今日上海时区新建的 `DEVICE_OFFLINE` 异常数），实测页面 2 = SQL `created_at >= 2026-10-31 00:00+08` 的 2 ✅ 正确，与本条无关，别混。

### MA-009 设备详情「关联单据」截断 8 条且无总数、无段级查看全部入口

- 级别/状态：P3 / **fixed**（2026-10-31，Qoder R3；发现锚 `2b4046a3` → 修复锚 `3f877459` + 产物 `34068cd0`）
- 端与页面：admin `/devices/:id` → 关联单据 tab（`DeviceRelatedRecordsTab.vue`）
- 发现人/日期/HEAD：Qoder R3 / 2026-10-31 / 发现锚 `2b4046a3`
- 复现步骤：
  1) 打开将邑测试机详情 `EG943322621391`（SQL 真值：`shopping_session` 62 条、`cabinet_order` 8 条）→ 关联单据 tab；
  2) 「最近开门记录」「最近订单」两张表各渲染 8 行（共 16 行），**页面上没有任何地方说明开门记录其实有 62 条**；
  3) 想查全量只能自己想去 `/sessions` 再按设备筛——段级没有跳转入口，只有行级（点某条会话号才跳 `/sessions?deviceId=…&sessionId=…`）。
- 期望 / 实际：截断要同时给出总数与查看全部入口 / 只写「最近」，运营会以为该柜就这 8 次开门。
- 根因：`useDeviceRelatedRecords.ts:25-45` 两张表都按 `page=0&size=8` 取数，但**同时把 `total` 存进了 `sessionTotal` / `orderTotal`**；父页 `DeviceDetailView.vue:1215-1216` 只拿这两个总数判断「是否全空」，模板里从未渲染 ⇒ 数据在手却没用。
- 证据：`.tmp/r3-detail.json`（将邑柜 关联单据 rows=16）+ 上述 SQL 真值；截图 `evidence/R03-device-detail-related.png`（修复后）
- 源码定位：`clients/admin-vue/src/components/device/DeviceRelatedRecordsTab.vue:30,131`（两个 `section-title`）
- 联动影响：`/devices` 列表页的「关联记录」入口同组件 ⇒ 一并受益。
- 关联：与 R2 MA-007 同族（截断/口径不交代），但本条是**展示层缺交代**，非取数错误。
- 修复记录：2026-10-31 fixed（`3f877459` + 产物 `34068cd0`）。段级标题同行加「共 N 条 · 查看全部」，**仅当 `total > 已渲染行数` 才出现**（不截断就不显示），点击复用组件既有的 `open-sessions` / `open-orders` emit，不新增跳转实现。
  - 活栈复验（真 Chrome 1600）：将邑柜「最近开门记录」显 **共 62 条 · 查看全部**，点击落 `/admin/sessions?deviceId=EG943322621391` 且列表 `共 62 条`（深链两页都支持）；
  - 负向判据同测：同柜「最近订单」8 条未截断 ⇒ **不显示链接**；演示柜 2 条会话 ⇒ 两段都无链接；
  - 证据 `evidence/R03-device-detail-related.png`；console 0 error。

### MA-008 「离线设备」在设备报表与工作台是两个口径，报表侧不交代口径

- 级别/状态：P2 / **fixed**（2026-10-31，Qoder R3；发现锚 `35804dd5` → 修复锚 `7ad59bbc` + 产物 `c4ccfde9`）
- 端与页面：admin `/reports` 设备报表 KPI「离线设备」 vs `/dashboard` 运营工作台待办「离线设备」
- 发现人/日期/HEAD：Qoder R3 / 2026-10-31 / 发现锚 `35804dd5`（由 R1 遗留的**线索 #2** 转正）
- 复现步骤：
  1) 工作台读 `GET /api/v2/ops/admin/workbench-bundle` → `offlineDevices` = **3**；
  2) 设备报表 KPI 读 `GET .../reports/devices?online=OFFLINE&page=0&size=1` → `total` = **5**（`DeviceReportView.vue:554-561`）；
  3) SQL 真值：`select count(*) from device_info where online_status<>'ONLINE'` = **5**；再加 `and lifecycle_status='DEPLOYED'` = **3**；lifecycle 分布 = DEPLOYED 3 / INBOUND 1 / RETIRED 1（当前 5 台设备**全部离线**）。
- 期望 / 实际：两处数字都「对」，但同名 KPI 差 2 且报表侧只有 hint「点击筛选离线」，不交代是**含未投放/已退役的全量** / 运营按工作台数找报表数对不上，会当成数据缺陷。
- 根因（两侧都是刻意的，不许「顺手对齐」）：`OpsWorkbenchQueryService.countOfflineDevices`（:631-637）显式 `filter(isDeployedDevice)`，注释写明「仅投放柜离线（避免 INBOUND 孤儿柜抬高『离线设备』）」；设备报表的列表本来就是全设备台账，其 KPI 沿用列表口径。
- 证据：`.tmp` 探针（API 两侧 total 3 vs 5）+ 上述 SQL；截图 `evidence/R03-reports-offline-kpi.png`
- 源码定位：`clients/admin-vue/src/views/reports/DeviceReportView.vue:436-440`（hint 未标口径）、`services/.../OpsWorkbenchQueryService.java:631-643`
- 联动影响：商户端工作台 `MerchantWorkbenchQueryService` 也各有一套离线计数口径（R9 点验，不在本条范围）。
- 关联：R1 线索 #2（本条即其转正）；先例＝R1「缺货建议 tab 恒空」按档 A 纯文案落地（`24e2a900`）。
- 修复记录：2026-10-31 fixed（`7ad59bbc` + 产物 `c4ccfde9`），**档 A 纯文案**（沿用 R1「缺货建议 tab」先例）。`deviceReportOfflineHint` 由「点击筛选离线」改为「全量口径（含未投放/已退役柜；工作台只算投放柜）· 点击筛选离线」。
  - 两侧计数逻辑**一行未动**：工作台只算 DEPLOYED 是 `OpsWorkbenchQueryService.countOfflineDevices:631-643` 注释写明的刻意设计（避免 INBOUND 孤儿柜抬高），报表列表本就是全设备台账 ⇒ 不许顺手对齐。
  - 活栈复验（真 Chrome 1600）：报表 KPI 文本渲染出全量口径说明且值=5，同一会话工作台=3；证据 `evidence/R03-reports-offline-kpi.png`；console 0 error。
  - 顺带印证 R2 删夹具后的新基线在报表页同步生效：累计营收 ¥5.00、订单 13。

### 线索 #2：设备报表 vs 工作台「离线设备」同词两口径（R1，未复现未领号）→ ✅ 已复现并转正为 MA-008（2026-10-31）

- **来源**（R01 会话，2026-10-31）：设备报表 `/reports` 显「离线设备 5」（全部设备），工作台 `/admin` 显「离线设备 3」（疑 deployed/投放柜口径）。同词不同数，运营无法判断哪个是真。
- **未复现原因**：dev 库设备行会随环境变动，两处取数函数体未逐行比对，按入账前提（实跑复现才入账）暂不领号。
- **下一步**：读两处取数函数体 + `device_info` 行数/lifecycle 分布，判定是缺陷还是口径差；若为口径差，按「汇总行=全集、子集列表」惯例加口径标注而非对齐（参考记忆规则：negation/口径类先查权威模型）。

### MA-020 后台把可逆还原的登录口令常驻 localStorage，且「记住」默认开启（P1，档 B 已修）

- 级别/状态：P1 / **fixed**（2026-11-02 用户授权「按你的推荐做」后落档 B；发现锚 `911ebf4b` → 修复锚 `b2da3814`）
- 修复记录：`LoginView` 不再 `btoa` 写 `admin_password`、口令框恒空、勾选项改名「记住账号」；`api/auth-storage.ts` 登出一律删 `admin_password`/`admin_remember_password`；登录页 `onMounted` 也删一次（覆盖「从不登出」的用户）。
  证据：`clients/admin-vue/src/api/auth-storage.test.ts` 3 例（勾选着也删 / 手机号照旧保留 / 取消勾选照旧清手机号）全绿；admin 产物已由 CI 保真重建提交（`d913c59f`→`b2da3814` 之后的产物批）；活栈复验见 R09 轮报告「值守期落地记录」。
- 端与页面：admin `/login`（+ 登出清态 `api/auth-storage.ts`）
- 发现人/日期/HEAD：Qoder R8 / 2026-11-01 / 发现锚 `911ebf4b`
- 复现步骤：
  1) 未登录打开 `/login`：勾选项唯一、默认「√ 记住账号密码」，口令框初始长度 0（A-1「不预填演示口令」仍成立）；
  2) 用 `13900000001` 登录一次；
  3) 读 `localStorage`：`admin_password` 存在，`atob(admin_password) === 本次登录口令`（探针判据 `true`），`admin_remember_password="1"`，`admin_phone` 同在；
  4) 登出（保持勾选）再读：值仍在（[auth-storage.ts:87-89](file:///D:/ai-generated%20code/ai-cabinet/clients/admin-vue/src/api/auth-storage.ts#L87-L89) 只在取消勾选即 `'0'` 时清）。
- 期望 / 实际：期望凭据不由页面脚本持有；实际是「任何 admin 源上的 XSS / 任何有 storage 权限的扩展 / 任何能开 devtools 的人」一步还原明文口令并可重放登录，而这个后台管提现、分账、改价。
- 根因/沿革：[LoginView.vue:291-309](file:///D:/ai-generated%20code/ai-cabinet/clients/admin-vue/src/views/LoginView.vue#L291-L309) 注释自认「base64 编码（便利性混淆，非安全边界）」。2026-10-22 的拍板主题是「两勾选合并为一个」，并未评估凭据在浏览器侧可逆留存这一层 ⇒ 本条不是推翻那次拍板，而是补上它没覆盖的风险面。
- 证据：`.tmp/r8-login.mjs` 探针输出（键名 + 判据，未打印口令）；截图 `evidence/R08_login-fresh.png`
- 三档与推荐：A 保持现状（须把注释/hint 改成「明文可逆存本机」，别再写「非安全边界」）；**B 推荐**——应用不再写 `admin_password`、进页即清历史值，勾选改名「记住账号」，口令交给浏览器密码管理器（体验等价、凭据进 OS 级保管、脚本读不到；改动面 LoginView 两处 + auth-storage 一处，无迁移无后端）；C 折中 sessionStorage（关标签即失，XSS 窗口仍在，代码比 B 多收益比 B 小）。
- 关联：rounds/R08-system.md 待拍板 #3；同页正向结论（勾选项、忘记密码弹窗、验证码）均无缺陷。

### MA-021 4 个前后端零引用的页面权限码以 ACTIVE 留在权限表＝幽灵菜单（P2，已修）

- 级别/状态：P2 / **fixed**（2026-11-01，Qoder R8 批 2；发现锚 `911ebf4b` → 修复锚 `55bac20f`）
- 端与页面：admin `/menus` 菜单管理、`/roles` 角色权限树（数据源同一张 `ops_permission`）
- 复现步骤：
  1) `select perm_code,status,perm_type from ops_permission where perm_code in ('ops:ad:campaign:list','ops:bigscreen:view','ops:sku-vision:list','ops:vision:list')` ⇒ 四行 `C / ACTIVE`；
  2) 全仓（排除 node_modules/dist/target/db-migration/docs）检索这四个码 ⇒ **0** 命中；`menu.ts` 里只剩解释性注释（:35、:188、:441），侧栏 56 个 `NAV_ITEMS.perm` 全集不含它们；
  3) 菜单管理页（`rbacPermissionsIncludeInactive`）把它们显示成启用中的页面；角色编辑树（`RoleManageView.vue:402` 取 `rbacPermissions` 即 ACTIVE 全集）可把它们勾给角色——当前分别有 2/4/3/2 个角色持有。
- 期望 / 实际：期望「勾了=能打开」；实际勾了既不放开页面也不放开接口。
- 根因：H51 那轮修「导航码 ≠ 后端校验码」时只改了前端一侧，被换下的行没处理（V154/V170/V144/V14-V109 种子原样 ACTIVE）。
- 修复记录：`V421__retire_phantom_page_perms.sql` 置 **RETIRED 不删行**（V386 `ops:session:upload` 先例：授权行与审计历史保留，`OpsPermissionMapper` 两条读查询带 `p.status='ACTIVE'` ⇒ 即刻失效）。
  - 实跑证据：dev 库事务内 dry-run（`BEGIN` → 迁移体 → `ROLLBACK`）得 `UPDATE 4`，四行 ACTIVE→RETIRED，同前缀 `ops:vision:export` 未误伤；迁移幂等（`AND status <> 'RETIRED'`），空库顺序无新依赖（纯 DML，不动历史迁移）。
  - **判据不同、刻意保留**（勿顺手对齐，已写进迁移头）：`ops:operlog`(290)/`ops:pricing:view`(718) 各带一个在用 F 子节点（`ops:operlog:export`、`ops:pricing:edit` 前后端均有实引用）；`ops:nav:*` 7 个 M 目录行按设计不进代码（侧栏分组由「有无可见子页」推导，`config/sidebar.ts:176-184`）；`ops:recognition-demo:view` 由两条门禁按 V138 显式豁免，去留属 R8 待拍板 #1。
  - 权限矩阵正向同轮全绿：56 个导航码逐个都有 ACTIVE C/M 行（0 缺失、0 INACTIVE）。
- 后续建议（本轮未做，避免脏树期加 CI 红面）：把「反向」判据做成静态门禁——新迁移里 INSERT 的 C/M 码必须出现在导航 perm / 后端字面量 / 被引用的 F 子节点的父行 / 后续 RETIRED 语句之一。当前 `check-menu-permissions`、`check-frontend-perm-codes` 只查正向。

### MA-022 dev 端内嵌看板恒 404，与同页「在线」判定自相矛盾（P3，已修）

- 级别/状态：P3 / **fixed**（2026-11-01，Qoder R8 批 2；发现锚 `911ebf4b` → 修复锚 `55bac20f`）
- 端与页面：admin `/devops` DevOps 中心、`/observability` 日志中心
- 复现步骤：vite dev（`:3100`）登录后开这两页 ⇒ console 分别 1 条、6 条 404，全落在 `/devops/grafana/d/ai-cabinet-*`；同页四张卡却显示「Grafana 看板 · 在线」。
- 根因：在线探针是**后端**发起（`DevOpsHubService` 打 `aicabinet.devops.grafana-url`，容器网络内可达），而 iframe 用**浏览器同源路径** `/devops/grafana/…`；vite `server.proxy` 原先只有 `/api` ⇒ dev 下该前缀由 vite 直接 404。
- 生产形态不是缺陷（已实证）：带 htpasswd 凭据 `curl http://127.0.0.1/devops/grafana/d/ai-cabinet-overview/…` → **200**（网关 Basic + Grafana 自身登录，`GF_AUTH_ANONYMOUS_ENABLED=false`、网关剥 `Authorization`，见 `infra/gateway/nginx-full.conf:167-192`）。
- 修复记录：[vite.config.ts:60-68](file:///D:/ai-generated%20code/ai-cabinet/clients/admin-vue/vite.config.ts#L60-L68) 增 `/devops` 代理，默认 `http://127.0.0.1:13000`（compose 已发布该端口，root_url 含子路径故无需 rewrite），可用 `VITE_DEV_DEVOPS_TARGET` 覆盖；不动生产链、不写凭据。
  - 实跑证据：另起临时 dev（`:3199`，不动在跑的 `:3100`）后 `GET /devops/grafana/api/health` → **200**（改前同路径 404）。
  - 该文件不参与打包（只影响 dev server），故本轮不需重建 admin 产物。
- 关联观察（未领号）：`/observability` 六个 iframe 一次全挂（`v-for` + `v-show`，刻意换切页即时性），代价是打开即并发 6 个看板查询——留 R10 横切面评估「首次访问才挂载」。

### MA-023 会员折扣在「商品卡」与「订单账」两层都不现身（P2，展示侧已修 / 记账侧待拍板）

- 级别/状态：P2 / **展示侧 fixed、记账侧待拍板**（2026-11-01，Qoder R9 批 1；发现锚 `55bac20f` → 修复锚 `a96b57c8`）
- 端与页面：consumer-mp `pages/index/index` 商品卡（原价/活动价）+ 三端订单优惠拆解（`cabinet_order.member_discount_cents`）
- 真值链（同一笔真单 `1793498414728440537903` 逐源钉）：
  `sku_catalog.price_cents` **350** →（会员 98 折，`MemberService.applyMemberPriceDiscount:377-395`）→ **343** →（活动 4 `SKU_REDUCE reduce_cents=100`）→ **243**；
  订单行 `unit_price_cents=243 / activity_discount_cents=100`，订单头 `total=243 / paid=243 / member_discount=0 / coupon_discount=0`；
  排除其它定价来源：`device_sku_price` 无该 SKU 行、`near_expiry_price_cents` 为空。
- 子缺陷 ①（展示侧，已修）：商品卡的 `priceCents` 下发的是**目录价**，而 `activityPriceCents` 按**会员后价**再减 ⇒ 卡面「原价 ¥3.50 / ¥2.43 罐 / 活动价」三者减不平（差 0.07 无处解释）；非活动商品同样「显示 3.50、结算 3.43」。
  - 修复：`DeviceCatalogService:97-110` 的 `priceCents` 改为本用户无活动时的应付单价（会员价；`NearbyDeviceService` 走 `listProducts(deviceId)` → `userId=null` → 原价透传，不受影响）。
  - 单测：`DeviceCatalogServiceTest.listProducts_priceCentsIsWhatThisUserPaysWithoutActivity` 钉 `priceCents=343`、`activityPriceCents=243`、差额=100；整类 **8/0/0**（surefire `tests="8" failures="0" errors="0"` 实取）。
  - 🔴 运行时复验未做（dev 容器仍是旧 jar）——不谎报已上线；重建后重跑 `.tmp/r9-consumer-walk.cjs` 看卡面三数即可。
- 子缺陷 ②（记账侧，待拍板）：`cabinet_order.member_discount_cents` **全仓无写入者**（`grep setMemberDiscountCents` 在 `main/java` 0 命中），恒 0；而 `DataConsistencyService:1557-1580` 的对账式 `lineSum − coupon − member = payableFromLines` 正在读它 ⇒ 会员折扣在账面上完全隐身，商户分账与按比例退款读的是账面金额，拿不到这一层。
  - 为什么不当轮修：这是**资金字段语义 + 巡检规则联动**（一旦补值，PAID_GROSS_MISMATCH / ORDER_AMOUNT 两条规则可能从「平」变「不平」），按本程序既定边界与记忆规则（资金须数字实证）应单独一批做：结算写入该列 → 巡检口径复核 → 三端明细加「会员优惠」行 → 非零钉测 + `money-recheck.sql` 四层互证 + 留痕。
- 证据：卡面三数取自 automator 文本快照（`pages/index/index` 渲染节点：`活动价 | 原价 ¥3.50 | ¥2.43/罐`）+ 上述 SQL/API 逐源取值，见 rounds/R09-miniprograms.md 批 1 表。
  🔴 取证缺口：`evidence/R09/pages_index_index.png` 存下来的是**落地页**（同路由被第二次访问覆盖，购物态未留图）——不拿它对价格下结论，重建后的复验轮补图。
- 关联：CB-082 v1 的活动价展示链（本轮把「原价可减出实付」补为硬判据）；R8 MA-020 同属「三端明细可解释性」族。



### MA-039 补扣链缺「活动单禁券」闸（少收一张券面额）
- 级别/状态：P1 / **fixed（钉测 + 活栈实证，含无活动对照腿）**（2026-11-02，Qoder 三端审计；修复锚 `05ec42c8` + 产物 `f3f078ce`）
- 端与页面：消费者 `POST /api/v2/orders/{id}/pay` 与 admin 待支付「代收」（同一 `markPaid` 链）
- 发现人/日期/HEAD：Qoder 三端审计（轨 A1） / 2026-11-02 / `285bb48e`
- 期望 / 实际：CB-082 拍板「活动价与券二选一，活动优先」⇒ 活动价单补缴仍自动选最优券再减一张
- 源码定位：`UnpaidOrderService.applyBestCouponForCollect`（主链闸在 `SettlementOrderFinalizeService:84`）
- 触发链（静态推演）：结算余额不足 → PENDING（活动单本就不带券）→ 充值 → `collectByUser` → `markPaid`
- 修复记录：补 `activityDiscountCents > 0 ⇒ 不选券、清券字段、应付=活动价小计`；钉测 `UnpaidOrderConcurrencyTest.collectByUser_activityOrder_doesNotStackCoupon`
- 活栈实证（2026-11-02，`scripts/e2e-activity-unpaid-collect.ps1` 腿 1）：真柜模拟购物 → 余额不足转 PENDING
  → 充值后 `POST /api/v2/orders/{id}/pay` ⇒ `coupon_id` 仍 NULL、券抵扣仍 0、渠道实扣 486、余额 5000→4514、
  那张 ¥2 无门槛券仍 UNUSED；**对照腿**（停掉活动、同人同档券）补缴时券被照常选中并核销
  （486 = 700 − 14 − 0 − 200）⇒ 证明「不复用」是活动闸的效果，不是券不够格
- ⚠️ 订正：**报告原稿的第二半「补扣时覆写 gross 毛额列」是误报**——`originalAmountCents` 是 `@TableField(exist=false)` 瞬态字段，全仓无 `original_amount_cents` 列，`gross_amount_cents` 唯一写入点在 `SettlementOrderSupport`；真实缺陷另立 **MA-040**（lessons #379）

### MA-040 活动单转 PENDING 把活动优惠一起还原（待支付金额虚高）
- 级别/状态：P2 / **fixed（钉测 + 活栈实证）**（同上批）
- 现象：`clearCouponSelection` 用 `originalAmountCents` 还原「折前应付」，而活动单的该值是**活动前**合计 ⇒ PENDING 落库 total = 活动价 + 活动优惠（例：应 1026 落 1176），风控事件与催缴短信同源
- 修复记录：改为按 `total + couponDiscount` 还原；钉测 `SettlementOrderFinalizeAmountTest` 两例（券单/活动单）
- 活栈实证（同脚本腿 1 直接读库）：PENDING 落库 `total_amount_cents=486`，恒等式
  `gross 700 − member 14 − activity 200 − coupon 0 = 486` 成立；修复前这里会落 700（虚高 200，
  催缴短信与风控事件同源虚高）

### MA-041 admin 新建调拨表单缺有效期、批次标注可空（写路径整条断）
- 级别/状态：P1 / **fixed（代码 + 产物 + 活栈 UI 实证）**
- 端与页面：admin `/warehouse/fulfillment` 仓储履约 → 仓间调拨 tab → 新建调拨
  （⚠️ 路由不是 `/warehouse/transfers`：`clients/admin-vue/src/router/index.ts:13` 的 `ROUTE_TAB_SUB` 把 `transfers` 映射到 `fulfillment`，`/admin/warehouse` 直接落地 `/admin/warehouse/master`）
- 现象：MA-038 只把后端收紧成「批次/有效期必填否则 400」，弹窗无有效期控件、批次 placeholder「可空」、payload 从不发 `expiryDate` ⇒ 任何填写组合都 400；台账 MA-038 的「活栈实证」是 API 直调，UI 路径没复验
- 修复记录：`WarehouseTransferDialogs.vue` 补有效期日期控件 + 批次必填 + 两列 `form-grid`（顺带收 MA-058）；`useWarehouseTransfers.ts` 校验 + payload 透传 `expiryDate`
- 活栈 UI 实证（2026-11-02，Playwright 驱动本机真 Chrome + localhost/admin，8 判据全过）：
  A1 弹窗有「有效期」必填项 / A2 `form-grid` 两列（`396.005px 396.005px`）/ A3 批次占位符已不含「可空」/
  B1 批次留空被前端拦下（toast 出现且 `posts=0`，不发 POST）/ C1 创建请求发出 /
  C2 payload 带 `batchNo=B-VERIFY-20261102` + `expiryDate=2027-01-31` / C3 后端 `http=200 code=0` /
  C4 UI 提示「调拨单已创建」并刷新列表（transferId=7）
- 回归脚本：`scripts/verify-warehouse-transfer-form.mjs`（跑完自动 `POST /transfers/{id}/cancel` 收尾，库里只留序列烧号）
  截图 `docs/module-audit/evidence/MA-041-transfer-form-created.png`

### MA-042 清库脚本仍 DELETE 两张已 DROP 表
- 级别/状态：P1 / **fixed**（脚本级；下一次清库链跑批即验证）
- 证据：`cleanup-test-data.ps1` 单事务 + `ON_ERROR_STOP=1`，`revenue_share_detail`（1 处）与 `promotion_device`（2 处）已被 V431 DROP ⇒ 首条即 relation does not exist
- 影响面：`BROWSER_FULL_UAT_PLAN`/`BROWSER_MIN_UAT`/`MASTER_TEST_PLAN`/`docs/uat/FULL_TEST_SESSION_PROMPT.md` 等跑批文档都依赖该脚本
- 修复记录：删三处引用并注明 V431；复查 V431 全部 11 张表 ⇒ 脚本已无第四处；历史 `docs/uat-screenshots/2026-09-12/wipe-business.sql` 加「勿重跑」头
- 门禁候选（未做）：删表后自动扫 scripts/docs 引用——AU-186/FS-15 同型第三次

### MA-043 争议改单按当前活动重定价 + 旧券照折（双折）
- 级别/状态：P2 / **fixed（钉测 3 例）**
- 拍板（用户 2026-11-02 授权按推荐）：**成交即定价**——改单沿用原单每行的活动决策（`activity_id` + 每件减额），原单没活动的行不捡新活动，只有新增 SKU 按当前规则定价；此时订单级仍走「活动优先禁券」
- 竞品依据：Shopify 官方草稿单 price lock（未锁定才跟目录最新价）+「编辑订单后部分折扣不会重新计算」
- 修复记录：`SettlementOrderSupport.applyItemsToOrder(order, items, preserved)` + `preservedActivityFromLines`，`SettlementConfirmDisputeService` prepare/finalize 两处都传；`recalculatePayableAfterLineChange` 补活动禁券闸
- 活栈实证（2026-11-02 腿 1b）：结案后的活动单（单价 243 / activity_id=4 / 活动留档 200）先把活动 STOP，
  再重开争议工单 CONFIRM **同一份 items** ⇒ 走「已有订单」的改单分支：total 486 不变、行三列逐字不变、
  `payment_operation` CHARGE COMPLETED 仍 1 条（补差 0 ⇒ 未二次扣款）；按当前活动重算会跳到 686
- 活栈实证·腿 5（2026-11-03 补齐，同一单同一次 CONFIRM 里 items=100013×2 + 100014×1）：
  原行 `2|486|1` 逐字不变（活动 4 已停仍守 243/件），新增行 `unit_price=293 / activity_id=6`（343 会员价再减 50）
  ⇒ 两半口径同时成立；`total=779=行合计`、`coupon_id=NULL`（新增行命中活动 ⇒ 订单级仍禁券）、
  补差走 `ADJUST_CHARGE|293` 一条且余额 4514→4221 恰等于新行金额
- ⚠️ 判据曾假红两次：① `seed-demo-data.ps1` 的 `fallbackSkuId` 会随在售面变化改挑 SKU（腿 5 给 100014 建账面后
  整轮错位）⇒ 现在 $Sku 以**夹具活动的目标 SKU** 为准；② 改单补差是 `ADJUST_CHARGE` 不是 `CHARGE`

### MA-044 活动限购 check-then-act 可并发穿透
- 级别/状态：P2 / **fixed（单测 + 真库 IT）**
- 现象：`withinUsageLimits` 只读计数无锁；结算锁粒度是 `session:settle:{sessionId}`，同账号两柜并发可双吃活动价；代码里也无「单用户只允许一个进行中会话」约束
- 修复记录：新增 `resolveUnitPriceForOrder`（结算/改单链按 activityId 升序锁活动行，锁随外层事务提交释放；展示链不加锁），计数排除本单 `countOrdersForActivityExcluding`；钉测 `PromotionPricingServiceTest` + `PromotionPricingMapperIT` 真库两断言

### MA-045 部分退款「渠道成功、本地收尾失败」后 409 死路
- 级别/状态：P2 / **fixed（钉测 1 例 + 活栈实证）**
- 活栈实证（2026-11-02 腿 4）：2 件的活动单先退 1 件（`PARTIAL_REFUNDED`、已退 243），再**原样重复同一笔**
  退款请求 ⇒ 第二次返回成功而非 409「请勿重复提交」；`REFUND COMPLETED` 仍 1 条、`refunded_cents` 仍 243
  （未被二次摊薄）。注：1 件的单会直接退成 `REFUNDED`，被上层「订单已退款」前置闸拦下，走不到幂等恢复分支
  ⇒ 复现夹具必须买 2 件退 1 件
- 活栈实证·落点②③（2026-11-03 补齐，**状态级注入**：拿一次真实成功退款后的库状态往回倒，不往生产码塞故障钩子）：
  ①全完成后同参重放 ⇒ 200 幂等、金额与已退累计不变；
  ③行/库存留在退款后、状态回 PAID、已退归 0、标记保留 ⇒ 重放只补 finalize，收敛回基准态、`REFUND COMPLETED` 仍 1 条；
  ②行/库存/应付全部回退到退款前并抹掉 `[LOCAL_PREPARED]` ⇒ 重放重跑 prepare+finalize，
    行只扣一次（`1|243|1`）、库存只回补一次（`9|9`）、渠道零二次调用。
    每一落点还顺带钉住「可售批次 == 汇总账面」的自洽判据
- 现象：C04 注释承诺「同参安全重试」，实际 `refundOrder` 对 COMPLETED 幂等键返回 false ⇒ 直接 409，本地 total/行/status 永远补不上（钱已在远端退掉）
- 修复记录：按行集指纹反查已完成流水（`findCompletedRefundByFingerprint`）→ 恢复本地 prepare/finalize；prepare 与 `payment_operation.reason` 的 `[LOCAL_PREPARED]` 标记**同事务**写入，重试见标记即只补 finalize，避免重复扣行；无法判定时保留 409 交人工

### MA-046 分账重试调度器把微信 HTTP 包进外层事务 + 坏行中断整批
- 级别/状态：P2 / **fixed（单测 1 例；分账未启用 ⇒ 启用当天看一轮日志）**
- 订正：报告原例「receiver 缺失的行排队头」不成立——`recordSplit` 对 receiver 为空的商户直接落 `LEDGER_ONLY`，不会进 `WECHAT_FAILED` 队列；真机制是「无逐行 catch ⇒ 一条抛异常整批回滚」+「>20 条永久失败行占满 top20 窗口」
- 修复记录：调度器与三个批方法去 `@Transactional`；HTTP 全部移到事务外（`applyReturnOutcome`/`persistSplit` 短事务走 self 代理）；逐行 try/catch + 跳过行留日志；`WeChatProfitSharingRetryIsolationTest` 钉「一条坏行不得让其余行未执行」

### MA-047 支付分回调漏免登录白名单
- 级别/状态：P2 / **fixed（钉测 + 活栈实证，本地与服务器双验）**
- 活栈证据：修后 `POST /api/v2/payment/payscore/notify` = **400**（缺 `Wechatpay-*` 头，说明已进控制器），对照 `/api/v2/orders` = 401（其余端点未放宽）；本地 `:18080` 与服务器 `:8180` 各测一次
- 修复记录：`WebConfig.AUTH_EXCLUDE_PATTERNS` 提为常量并登记 payscore 路径；`AuthWhitelistTest` 用控制器真实映射反查白名单（防新增回调端点漏登记）
- 前置依赖：整链仍未接通（`PAYSCORE_SERVICE_ID`/`PAYSCORE_PERMISSION_NOTIFY_URL` 未配 ⇒ 真实签约恒 501）

### MA-048 V431 删表守卫是环境依赖的（部署前置检查）
- 级别/状态：P2 / **fixed（runbook 项，不改代码）**
- 机制：V222 曾向 `revenue_share_detail` 补最多 5 行演示数据；V431 逐表 `count(*)>0` 即 RAISE（fail-loud 设计如此）⇒ 从未清库的存量库部署时启动阻断
- 实测现状：本机 dev `max(version::int)=434`、服务器 V433（11 张表 DROP 前均 0 行）⇒ **本轮无任何清库/改数待办**；检查只对将来的新生产库生效
- 修复记录：`DEPLOYMENT_CHECKLIST §3.1.4` 补逐表 count SQL + 点名该表 + 写明「不得为了过迁移注释守卫」

### MA-065 缺 Wechatpay 请求头冒 500（MA-047 落地后活栈新挖）
- 级别/状态：P3 / **fixed（钉测 1 例 + 活栈复验）**
- 现象：全局只映射了 `MissingServletRequestParameterException`，没映射 `MissingRequestHeaderException` ⇒ 渠道探测/漏带头就落通用 500「系统繁忙」并刷 ERROR
- 修复记录：`GlobalExceptionHandler.handleMissingHeader` → 400 + 头部名；`d09e4865`

### MA-066 欠款转待支付把事务标成 rollback-only（争议确认必 500、整链回滚）
- 级别/状态：P2 / **fixed（钉测 4 例 + 活栈实证）**
- 来源：MA-039/MA-040 活栈资金链复现时挖出（非原报告条目）
- 现象：余额不足用户走「争议确认 CONFIRM 生成订单」这条链，`finalizeOrder` 内 `chargeOrder` 扣款失败被吞掉转 PENDING，
  但提交时抛 `UnexpectedRollbackException: marked as rollback-only` ⇒ HTTP 500，订单/工单/风控事件/通知**整链回滚**，
  运营台反复点确认都失败（活栈两次实测：traceId 3655c048ccbe、4269c229eea7）
- 根因（两处叠加，缺一不成立）：
  1. `BalanceLedgerService.change` 用**编程式** `TransactionTemplate`（无 `noRollbackFor` 概念），回调里抛出的
     412 `ResponseStatusException` 会把**参与**的外层事务标成 rollback-only；
  2. `chargeOrder` 只声明 `noRollbackFor = BalanceInsufficientException`，而账本抛的是 `ResponseStatusException` ⇒
     跨代理边界时按默认规则同样标 rollback-only（F1-B 的「信号链不毒化事务」只覆盖了 `captureForCharge` 那一支）
- 修复记录：账本在回调内收下「余额不足」412、事务与锁退出后再抛（`BalanceLedgerServiceTest` 2 例：
  `insufficientBalance_participatingTxIsCommittedNotRolledBack` 断言 `commit` 被调、`rollback` 从未被调；
  `otherLedgerFailure_stillRollsBackParticipatingTx` 反向钉住其它异常仍回滚）；
  `OrderPaymentService.changeBalanceForCharge` 把该 412 折成 `BalanceInsufficientException`
  （`OrderPaymentSelectedChannelTest` 2 例；`GlobalExceptionHandler` 仍映射 412 ⇒ HTTP 口径不变）
- 同型第三例：审计 P1-1（`runWithOrderPaymentLock` 原样穿透两种类型）、BUG-007（412 前置校验挪到动账之前）

### MA-067 「待支付不占券」只改了内存对象（coupon_id 悬空留在库里）
- 级别/状态：P2 / **fixed（钉测 1 例 + 活栈实证）**
- 现象：`SettlementOrderFinalizeService.clearCouponSelection` 把 `couponId` 置 null、抵扣清零、应付还原，
  随后 `orderRepository.save(order)`。但**扣款失败转 PENDING**这一支里订单已在 `finalizeOrder` 早期 insert 过 ⇒
  `BaseTradeMapper.save` 走 MP `updateById`，**null 字段被跳过** ⇒ 库里 `coupon_id` 仍是那张券，
  而 `user_coupon` 仍 `UNUSED`、`coupon_discount_cents` 已归 0（2026-11-02 活栈实测：PENDING 行 total=343、券抵扣=0、coupon_id=4）
- 影响：①订单显示「用了券」但券其实没收（`admin` 优惠拆解列/消费者单详情同源）；
  ②`recalculatePayableAfterLineChange`、`applyProportionalRefundPayable` 都读 `order.getCouponId()` 重算券抵扣
  ⇒ 对一张从未核销的券再折一次 = 少收/多退；③补扣 `applyBestCouponForCollect` 见 coupon_id 非空就直接按旧券折，
  跳过「门槛 + 设备范围」重选（实测腿 2 恰好折了同一张 ¥2 券，金额正确纯属同额巧合）
- 修复记录：新增 `CabinetOrderMapper.clearOrderCouponSelection`（显式 UPDATE 置空 coupon_id/券抵扣并写回应付），
  两支「已 insert 后转 PENDING」的收尾统一走 `markPendingAndDropCoupon`；`clearCouponSelection` 的 javadoc
  明写「只改内存对象，已 insert 的订单必须再走 markPendingAndDropCoupon」；
  钉测 `SettlementOrderFinalizeAmountTest#chargeFailPending_issuesExplicitCouponClearUpdate`
  （stub 券选中→扣款 412 ⇒ 断言显式 UPDATE 被调用且金额是还原后的 343）
- 活栈判据：`scripts/e2e-activity-unpaid-collect.ps1` 腿 2 直接断言 PENDING 行 `coupon_id IS NULL`
- 遗留数据：修复前生成的 PENDING 单可能留悬空 coupon_id；上线后只读判据
  `SELECT count(*) FROM cabinet_order o JOIN user_coupon c ON c.coupon_id=o.coupon_id WHERE o.status='PENDING' AND c.status='UNUSED'`

### MA-148 布尔型「资金动作开关」在审计总开关关闭时零留痕
- 级别/状态：P3 / **fixed（钉测 1 例 + 活栈实证）**
- 来源：给争议自动免单做后台旋钮时自查发现（编号原取 MA-068，与并行会话撞号后改 148）（`docs/P3_4_DISPUTE_AUTO_WAIVE_DESIGN.md §8`）
- 现象：`SystemConfigService.recordChangeIfEnabled` 只在 `ops.config.audit.enabled` 为真、或键在
  `FUND_GUARDED_KEYS` 时才写 `system_config_history` + `admin_audit_log`。dev 库里该开关是 **false**（实测），
  而 `dispute.auto_waive.enabled` 这类布尔键**加不进** `FUND_GUARDED_KEYS`：那个集合同时挂
  `validateFundKeyValue`（`Long.parseLong`），写 `"true"` 会当场 400
  ⇒ 「谁把自动免单打开了」这条最该追责的信息，历史与审计两边都查不到
- 与 lessons #319 的关系：那轮删掉的是**没有活消费者的** `ALWAYS_AUDITED_KEYS`；本键是真实需要强制留痕的
  第一个布尔资金开关 ⇒ 只留「一个集合 + 一个条件」，不重建值域白名单那套
- 修复记录：新增 `AUDIT_FORCED_SWITCH_KEYS = {dispute.auto_waive.enabled}`（**只管留痕，不做值校验**），
  `recordChangeIfEnabled` 判断加上该集合；钉测 `SystemConfigFundKeyGuardTest#upsert_auditForcedSwitchKey_auditExplicitlyDisabled_stillLeavesHistory`；
  活栈 `scripts/verify-auto-waive-knob.mjs` K5：审计开关=false 的当前库里，开关键写两次 ⇒ 历史与审计各 +2，
  同时对照普通调参键 `dispute.auto_waive.hours` 仍 0 条（按设计，非本集合的键继续受总开关约束）
- ⚠️ 未做（刻意）：没有把审计总开关本身改成默认开——库里那行 `false` 是既有环境事实，
  要不要在 dev/线上打开它是另一件事（要动就得连带说明「所有参数写入都会进审计表」的量级影响）

### 本批口径说明（2026-11-02 三端审计）
- 报告标题 **P1×3 / P2×6 / P3×18**；明细可数的 P3 只有 16 条，已按 MA-049…MA-064 + MA-065 全部入账，**差的 1–2 条 P3 明细报告里没展开**（需原作者补出后另行领号，不并入现有号）。
- 两条报告结论被复核订正：MA-039 的「gross 覆写」段（误报，见 lessons #379）、MA-046 的「receiver 缺失坏行」例（机制换掉，见 lessons #380）。

### MA-068 盘点凭证上传缺设备归属校验（跨商户写）
- 级别/状态：P2 / open
- 端与页面：`POST /api/v2/merchant/devices/{deviceId}/stocktake-evidence`
- 源码定位：`MerchantPortalService.java:278-283` → `FileAttachmentService.uploadDeviceStocktakeEvidence:375-414`（只校验非空/张数/大小/图片类型，按 refType=DEVICE_STOCKTAKE 直落）
- 复现推理：商户 A（有 merchant:slots:edit）对商户 B 的 deviceId POST multipart → 200，照片挂进 B 的盘点凭证链（photoStocktake 强制凭证政策可被跨租户污染）；同 Controller 其余设备写端点全过 requireDevicePack，本端点连读路径 streamStocktakeEvidence:286-293 都有 requireDeviceAccess，唯独上传漏。
- 修法方向：uploadStocktakeEvidence 补 `requireDevicePack(userId, deviceId, FIELD)` 一行收口。

### MA-069 线长佣金参数无界直落（持续性资金乘数）
- 级别/状态：P2 / open
- 端与页面：`POST /api/v2/ops/admin/line-managers`、`PATCH /{managerId}`
- 源码定位：`LineManagerController.java:52-63` + `LineManagerService.java:129-130,187-191`；资金落点 `LineCommissionJob.doPostCommissionTx:186-204`
- 复现推理：rateBps=50000（GMV 5 倍佣金）/负 fixedCents 均可入库，佣金按日真实入钱包；对照先例=商户钱包调账 ±1 亿分限幅（WalletAdjustRequest javadoc）。负数被 Job `commission<=0` 兜住、修改有审计，判校验缺失非设计。
- 修法方向：create/update 对 rateBps 限 [0,10000]、fixedCents 限 [0,上限]，超限 400。

### MA-070 「组织与点位」权限码双轨（AND/OR 混用，删比改松）
- 级别/状态：P2 / open
- 端与页面：admin `/org-sites`（OpsOrgController.java:43-107）
- 源码定位：`OrgService.java:26,80,115,154,191`（AND 强制 ops:device:*）vs `:209 deleteNode requireAnyPermission("ops:org:edit", device:edit)`（OR）；SiteContractService:84,119 同形
- 复现推理：只授 `ops:org:*` 的角色（V170 语义）→ 页面 403、增改 403、DELETE 成功；无提权面（收紧方向），属一致性/可用性缺陷。
- 修法方向：服务层统一 requireAnyPermission（与 delete、与 OpsRbacController:182 双轨先例一致）。

### MA-071 ~ MA-081（P3，明细从简，锚 rounds/R12-write-surface.md 批 1 战果）
- MA-071 RBAC 三个整删整插分配端点重复 ID → DuplicateKey 500（OpsRbacService.java:361-375,622-630,670-688；修法 LinkedHashSet 去重）
- MA-072 运营改密/2FA confirm/disable 三处零审计（OpsRbacService:558-570、OpsTwoFactorService:108-128,157-182）
- MA-073 提现 APPLY 动作无审计 + 运营代提低于阈值自动打款分支操作者不可归因（MerchantWithdrawService:230-257,424-494；LineManagerController:106-114 submitter 恒 null）
- MA-074 补货员钱包 payout 打款标记无操作者审计（OpsStaffWalletController:47-66）
- MA-075 线长 PATCH 换绑 userId/改名/改手机不进审计，longVal 不校验用户存在（LineManagerService:145-166,168-199）
- MA-076 商户补货配置与开票税务资料两处配置写无审计（CompetitiveGapService:301-328、InvoiceService:174-204）
- MA-077 收款账户 ownerType 无白名单、未知值落只读权限分支可写（OpsPayoutAccountController:52-103）
- MA-078 merchant.status 自由串直落（MerchantService:151-152 + V15 列定义；白名单归一 + @Size(16)）
- MA-079 字典类型硬删无内置类型门槛，联动 resolveNodeType fail-open（SysDictService:251-265,76-80）
- MA-080 组织节点 upsert 缺父级存在性/祖先环校验，环致子树从 tree() 静默消失（OrgService:114-149；对照 DepartmentService:100-114,263-275）
- MA-081 bind-openid 重复绑定 500 而非 409（AccountController:78-87、AccountService:222-229、V301 唯一索引；mock-only）

### MA-082 营销域运营写面审计留痕整体缺失（15 端点合并登记）
- 级别/状态：P3 / open
- 位置：CouponService.java:77-214（模板/发券）、PromotionService.java:42-149（活动/上下架）、PromotionPlacementService.java:70-84（展示位）、MediaAssetService.java:91-182（素材）
- 证据：五服务零 appendLog（grep 证实）；同域 AdCampaignService.java:156-200 四处全有 AD_CAMPAIGN_*；争议域 DisputeService 三处全有。判「漏网」依据：同包兄弟服务都是后加功能统一落审计，非「营销域约定不审计」。
- 修法方向：照 AdCampaignService 模式补 COUPON_DEF_UPSERT/COUPON_ISSUE/PROMOTION_LAUNCH/STOP/PLACEMENT_REPLACE/MEDIA_ASSET_DELETE 动作码。

### MA-083 ~ MA-089（P3，明细从简，锚 rounds/R12-write-surface.md 批 2）
- MA-083 BatchIssueCouponRequest/IssueCouponRequest 零校验注解（common-core dto；修法 @NotNull + @Size(max=1000)）
- MA-084 MediaAssetService.java:148-150 status trim+toUpperCase 直落（白名单 ACTIVE/INACTIVE + @Size(16)）
- MA-085 PromotionService.java:44-56 activityType/budgetCents 原样落库；:162-166 `budget>0 &&` 负数 fail-open（白名单归一 + @Min(0) + 钉「0=不限」口径）
- MA-086 AdCampaignService.java:136-137,149-150 无 endAt.isAfter(startAt) 校验（对照 PromotionService:112-115）
- MA-087 CreateCouponRequest/UpdateCouponRequest/UpsertAdCampaignRequest/UpsertMediaAssetRequest/CreateSessionRequest.idempotencyKey 补 @Size 对齐列宽
- MA-088 PaymentService.java:387,451 refund_id 空白时应告警 return 或键改 orderId+refundId（:451 现态键塌缩）
- MA-089 ApplyBalanceRefundRequest.java:8 @Max(500_000) 与 BalanceRefundService.java:133 可配置上限二选一对齐

### MA-090 机器账单分成比例无界（持续性资金乘数，P2）
- 级别/状态：P2 / open
- 端与页面：`PUT /api/v2/ops/admin/machine-payee-bills/config/{deviceId}`（ops:device:edit）
- 源码定位：`MachinePayeeBillService.saveConfig:151-159`（整 body 直落零校验）→ `upsertShareBill:79,94`（bps 仅拦 ≤0，`gmv*bps/10000` 直出账）；V356 `share_bps INT` 无 CHECK
- 复现推理：PUT config `{shareBps:50000,...}` → 200；`POST /generate?billMonth=2026-10` → SHARE 账单=GMV×5，且每个后续账期持续生效。三处兄弟先例（SiteRentSplitService.java:72-74 / FundBillChannelFeeRateTest / SiteRentBill.allocate）都有闸，判漏网非设计。
- 修法方向：saveConfig 校验 shareBps 0..10000、electricAmountCents≥0、enabled∈{0,1}、payeeName 非空；可加 DB CHECK 兜底。

### MA-091 ~ MA-099（P3，明细从简，锚 rounds/R12-write-surface.md 批 3）
- MA-091 OpsMerchantFeeLedgerController.java:57-65 + MerchantFeeLedgerService.java:39-57 + MachinePayeeBill settle：补 operatorId 透传 + settled_by 列或 appendLog（SiteRentBill V309 现成范式）
- MA-092 InvoiceService.java:130-161（issue/reject 无 issuedBy 无 appendLog）+ MachinePayeeBillService.java:52-64 + ReconciliationService.java:117-127（operatorId 传而不用）
- MA-093 PlatformFundService.java:127-131,154-162 recharge 前置 amountCents<=0→400；Controller Map 取参 DTO 化（3dd6152f 有先例）
- MA-094 OpsMachinePayeeBillController.java:44-46 改用 FeeBillMonthResolver.requireValid + 未来账期守卫
- MA-095 MemberLevelAdminService.java:66-99：min/max≥0 且 min<max、pointsRate≥0、priceDiscountPct 0-90 对齐读侧、status 白名单、levelCode/Name @Size
- MA-096 PointsRedeemService.java:166-181：pointsCost≥0、stockTotal≥0、couponDefId 非空且存在且 ACTIVE
- MA-097 RiskControlService.java:167-173 removeBlacklist 补 recordEvent("BLACKLIST_REMOVE", by=operatorId)；顺手 addBlacklist 校验 userId 存在/expiresAt 未来
- MA-098 对齐 MA-082 修法：MEMBER_LEVEL_UPSERT/POINTS_REDEEM_UPSERT/USER_RECALL/NOTIFY_* 补 appendLog
- MA-099 UserRecallService.java:42-93：召回幂等键（请求体传入+短窗去重）或 per-user 限频；body 解析包 400

### MA-100 线路成员佣金参数无界零审计（资金分配参数，与 MA-069/090 同族第三例）
- 级别/状态：P2 / open
- 端与页面：`PUT /api/v2/ops/admin/line-routes/{routeId}/members`（ops:replenishment:edit）
- 源码定位：`OpsLineRouteController.java:74-81`（@RequestBody 无 @Valid）→ `LineRouteAdminService.upsertMember:105-122`（三佣金字段直落）；消费链 `LineCommissionJob.java:218-323`（`gmv*bps/10000` → `staffWalletService.creditIfAbsent(...,"COMMISSION",...)` 入可提现钱包，:318）
- 主会话复核（2026-11-03）：已亲自读源码确认零校验 + creditIfAbsent 直入钱包属实。
- 复现推理：PUT 写 commissionRateBps=1000000 → 次日回扫按该 bps 全额入钱包。G2-13 先例：LineManagerService 对同类参数已落 before/after appendLog——本端点漏网。
- 修法方向：bps 0~10000、perUnitCents≥0 设上界、basis/role 白名单（MANAGER/STAFF · GMV/RESTOCK_QTY）、userId 存在校验、变更落 before/after 审计；建议与 MA-069/MA-090 一次同模式收口（三处「佣金/分成参数无界」）。

### MA-101 外部导入同账期多批次重复 commit（数据灌入口静默污染）
- 级别/状态：P2 / open
- 端与页面：`POST /api/v2/ops/admin/external-import/batches/{batchId}/commit`
- 源码定位：`ExternalChannelImportService.java:294-299`（只挡同批次重提交）；V347 无 (channel_code, period_label) 唯一约束；消费侧 `WarehouseMonthlyCloseService.flowBySku:426-444` 无条件 Integer::sum
- 主会话复核（2026-11-03）：已亲自读源码确认 commit 闸只判 batch.status。
- 复现推理：preview→commit(batch1)→再 preview 同渠道同账期→commit(batch2)→流水翻倍、月结盘点/外调列翻倍；COMMITTED 不可删 ⇒ 只能三倍重导。
- 修法方向：commit 前查同 channel+period 已 COMMITTED 批次则 409（或显式 supersede 作废旧批留痕）+ partial unique index 兜底。

### MA-102 ~ MA-114（P3，明细从简，锚 rounds/R12-write-surface.md 批 4）
- MA-102 WarehouseTransferService.doCancel:222-237 补 operatorId + WH_TRANSFER_CANCEL appendLog
- MA-103 WarehouseMonthlyCloseSheetService:157-185,341-372 + ReplenishmentService:1601-1634 套锁+FOR UPDATE（或 @Version）
- MA-104 OpsReplenishmentController.java:59-63 + DeviceInventoryDto 补 @NotBlank/@Min(0)
- MA-105 OpsProcurementController.java:132-142 注解 OR 与服务端单权限二选一对齐
- MA-106 WarehouseTransferService.java:174-206 校验 reported lineId ∈ 本单行
- MA-107 SlotTemplateService.apply:130-201 补 assertNotDoorCabinet + requireDevice
- MA-108 OpsLineRouteController.java:40-56 缺必填 400 化 + managerId 存在性
- MA-109 WarehouseService.binStockChange:379-395 补 requireManagedOutboundWarehouse 或注释豁免依据
- MA-110 RepairTicketService.java:271-275 + OpsExceptionService.java:255-264 列宽截断（255/512/1000 三级）
- MA-111 UserFeedbackController.java:43-50 新增 ops:feedback:delete 码 + 软删或 appendLog
- MA-112 OpsExceptionController.java:111-115 marker 常量化统一英文格式（recordAction:413/resolveByAction:432 同改）
- MA-113 RepairTicketController.java:88-101 assignee 显式 null 判断 + ticketIds try/catch 400
- MA-114 外部导入 personOverride @Size(60) + 维修单 title/remark @Size（并入 MA-087/110 批次修）

### MA-115 OTA 固件发布/下架零归因（全仓最高危运维动作）
- 级别/状态：P2 / open
- 端与页面：`POST /api/v2/ops/admin/ota/releases`、`POST .../{releaseId}/unpublish`
- 源码定位：`OpsOtaController.java:33-45` → `OtaService.publishRelease:69-103`（operatorId 收下后全文未用）、`unpublishRelease:106-120`；`OtaRelease` 无 operator 字段（V9 无列）
- 主会话复核（2026-11-03）：grep OtaService 全文 appendLog/logChange 0 命中，属实。
- 修法方向：publish/unpublish 双端 appendLog（OTA_PUBLISH/OTA_UNPUBLISH）或补 operator_id 列；与 MA-116 一批修。

### MA-116 数据一致性修复零归因 + 证据覆写
- 级别/状态：P2 / open
- 端与页面：`POST /api/v2/ops/admin/consistency/{recordId}/fix`（ops:consistency:fix）
- 源码定位：`DataConsistencyService.java:1440-1467`（fixInconsistencyDetailed 无 operatorId 参数）、`:1453-1458`（error_message 覆写）、`:1604-1618`（tryAlignHeaderToPayable 直改订单头）、`:1743-1761`（fixPaymentAmount 触发真实退款）；`:176 logChange` 全仓零调用
- 主会话复核（2026-11-03）：grep 仅剩 logChange 定义 1 处（零调用点），属实。
- 修法方向：data_consistency_record 补 fixed_by + fix 链传 operatorId + appendLog；error_message 改追加不改写（保留原始不一致描述）。

### MA-117 ~ MA-125（P3，明细从简，锚 rounds/R12-write-surface.md 批 5）
- MA-117 JiangyiOnboardingService.java:62-369、JiangyiClassMappingService.java:34-45、JiangyiModelSyncService、JiangyiGatherService.java:142-328、SkuJiangyiLinkService.java:256-430 五服务零 appendLog；优先 tenant-domain/class-mapping/deleteInJiangyi/shelf 四类（范本 JiangyiDeviceOpsService.java:68-206）
- MA-118 OpsDeviceRentalController.java:49-57,119-132 longOrNull/intOrNull catch 后静默 null（改 DTO+@Valid 或至少 warn/400）
- MA-119 DeviceMqttCredentialService.java:54-80 + DeviceHttpCredentialService.java:52-79 签发前补 deviceMapper.selectById（404）
- MA-120 DeviceInternalController.java:73-87 → DeviceEnvService.java:39-52,90-99 各指标物理界（湿度 0-100 等），越界照 updateSignal 口径静默丢
- MA-121 JiangyiInternalController.java:407-422 register 补档案存在闸；:343-362 status/source 白名单归一
- MA-122 AnnouncementController.java:41-60 Map 改 DTO + targetScope 白名单(ALL/CONSUMER/MERCHANT) + priority 白名单 + @Size
- MA-123 AnnouncementService.java:144-199 三端点补 operatorId + appendLog；publish/archive 状态机或钉注释
- MA-124 DataConsistencyService.java:1445-1450 doFix 入口拒绝非 FAIL 记录；:1743-1761 fixPaymentAmount 检查 refundOrder 返回值
- MA-125 OtaService.java:71-92 发布前同渠道版本比较拒降级/同版 409、channel 白名单、grayPercent 1..100、presignTtl 上限

### MA-126 @Positive 校验失败误报「不能为空」（R17 活栈实测发现）
- 级别/状态：P3 / open
- 端与页面：`POST /api/v2/ops/admin/merchant-wallets/{id}/withdraw`（实测）——全仓所有用 @Positive 的 DTO 字段同面
- 源码定位：`ApiMessages.java:245-268`（formatValidationFieldError：非 CJK 消息走 RANGE_MIN_PATTERN → @Positive 的 "must be greater than 0" 无 "or equal to" 不匹配 → 落末尾兜底 label+"不能为空"）；对照 :259-261 的 2026-10-23 生产实证注释（修的就是 @Min/@Max 同款误导）
- 复现：活栈实测 amountCents=0 与 -500 均回「amountCents不能为空」（应「必须为正数」类文案）；`WithdrawApplyRequest` 用 @NotNull @Positive。
- 修法方向：RANGE_MIN_PATTERN 扩形式（"must be greater than 0" → 「必须为正数」），或改用 @Min(1)/@Positive(message=中文)；补 ApiMessagesTest 钉测。

### MA-127 ~ MA-136（P2，证据与修法锚 rounds/R16-cross-end-static.md）

- MA-127 活动行铺开：merchant order-detail.vue:38-45/orders.vue:109-121、admin OrderListView.vue:481-491/977-987、dispute-amount-note.ts:39-52 按 MA-024 同款摊开+类型补字段（merchant `OrderDetail` 与 admin `OrderAmountInput` 补 activityDiscountCents）。
- MA-128 merchant order-detail.vue:198-218 chargedCents 改以支付流水为源（total+refunded 或读模型下发 ledger charged），与钱包/分账基数 paidAmountCents 对齐；后端 original 重写语义需注释拍板（SettlementOrderSupport.applyProportionalRefundPayable:246）。
- MA-129 与巡检折后式（DataConsistencyService:1626）一起拍板：①部分退不动 member/activity 留档（回退 MA-049 等比缩）靠 gross−各档−已退=实付；②读面新增「剩余毛额」推导。二选一后页面基准同步改。
  ✅ 已选 ② 并按**零后端字段**落地（`d8ff932c`）：「剩余毛额」不落读模型，由前端四列恒等式算出，见上方批次F 块的订正。本条**状态以索引行 fixed 为准**，此处只留拍板前的选项原文。
- MA-130 tally-records.vue:169-176,234 改 displayLabel('restock_line_type'/'replenishment_task_status')（与 useReplenishmentDisplay.isPullOffType 反判口径统一）。
- MA-131 DeviceRentalView.vue:55,433-446 键改 VOID + UNPAID 词与费用账单字典族统一。
- MA-132/133/135：字典三处（迁移+基线+SysDictBootstrap）补 COMMISSION_CLAWBACK/WITHDRAW_FEE/STAFF_*/WITHDRAW_PAYOUT/DAILY_INCOME/FEE_REMINDER（DictLabelUniquenessIT 同 type 禁重名）；LineRoutesView.vue:232 改 displayLabel。
- MA-134 SysDictBootstrap:312-313 补 2 值 + mp purchase-display.ts 对齐措辞或改 displayLabel。
- MA-136 warehouse-stocktake.ts:61-71 改 displayLabel（若「录入/过账」是商户侧刻意话术则改字典两源）。

### MA-137 ~ MA-146（P3，明细从简，锚 rounds/R16-cross-end-static.md）

- MA-137 packages/shared-types/src/index.ts:402-438 补两字段或切别名；门禁「手写接口 vs 生成物 diff」。
- MA-138 scripts/check-no-inline-money-math.mjs:16-18 DIRS 加 composables（.ts）；存量 3 处迁 centsToYuanNumber。
- MA-139 MerchantWithdrawView.vue:255 改三态（== null → 未结算）。
- MA-140 基线+DB 补 SPLIT_REV=分账冲正；mp 本地 map 收敛到字典。
- MA-141 择词统一两源（SPLIT_REVERSE）。
- MA-142 shared-dict 注释钉「DISPUTE 分受众话术」口径。
- MA-143/144/145 字典两源对齐批量回补（一批迁移+基线 PR 全收）。
- MA-146 repair CLOSED 死值删除或状态机补齐；内联漂移顺手改。

### MA-147 全额退不返还已核销券（矩阵 E2E 实测，P2）
- 级别/状态：P2 / open
- 端与页面：消费端/运营端全额退（DisputeService.executeFullRefund → SettlementService.waiveAndRefund）
- 源码定位：`SettlementWaiveRefundService.java`（全文 0 处 coupon 引用，已 grep 实证）；券返还唯一写侧 `CouponService.settleAfterPartialRefund:566-585`（newSubtotal<=0 分支）+ 修复用 `releaseStaleUsedCouponsForOrder:606-618`——两条都不在 waive 链上
- 实测证据：R17 矩阵 E2E（SettlementComboMatrixE2ETest，Testcontainers 真 PG 全链）——券单（AMOUNT_OFF 200）全额退 200/200 对平、分账 VOIDED、钱包冲平，但 user_coupon.status=USED 未返还；测试内已按「已知行为」钉住断言（修复后翻转为 UNUSED 即回归位）
- 修复方向：waiveAndRefund（或 finalizeFullRefundTicket 前）补 `couponService.settleAfterPartialRefund(order, oldSubtotal, 0)` 等价调用（复用返还+预算释放幂等）；补钉测「全额退券返还 UNUSED」



## 批次A/B 收口留痕（2026-11-03，逐条回源码复核后修）

> 前置纪律：80 条 open 全部派复核（8 路并行）+ 主会话对**每一条将修的证据**回读源码。
> 复核三态与订正见本节末尾，未经回读的台账描述一律不直接开修。

### 批次A｜资金参数无界 + 越权写 + 重复 commit（5 条 P2）

- **MA-069 线长佣金 / MA-090 机器账单 shareBps / MA-100 线路成员三列**——同族同修：新增单源
  `support/CommissionParamBounds`（bps 0..10000、分/件 0..5000，越界 400 指名道姓），
  三处写侧全部改走它；`FIXED_CENTS_MAX` 刻意**不做成参数配置旋钮**（理由写进类注释：
  分成系数长期生效，宁可改代码留评审，不给线上手滑的口子）。
  防复发门禁 `check:commission-param-bounds`（棘轮双向 + 锚点「写侧文件 <5 即红」，
  SiteRentSplit/SiteRentBill 两处自带闸的先例进白名单并写原因）。
- **MA-100 还含零留痕**：增/改/删成员三条动作全部落 `LINE_ROUTE_MEMBER_*` 审计，改前/改后同串对比。
- **MA-068 盘点凭证跨租户写**：`uploadStocktakeEvidence` 补 `merchantScopeService.requireDeviceAccess`
  （与同文件回看面 `streamStocktakeEvidence` 同规）。钉测用「归属闸抛 403」证明它在写文件**之前**跑。
- **MA-101 同渠道同账期重复 commit**：commit 前置查同 (channelCode, periodLabel) 的 COMMITTED 兄弟批次，
  命中即 409。**刻意未加 DB 唯一索引**：现网可能已有重复 COMMITTED 行，
  带数据依赖的迁移必须先看 count 再决定（判据待跑，见「待办」）。
- 附带收口：**MA-075**（换绑 userId/改名静默落库 → 审计条件从「三字段」收成整张快照 + userId 存在性 400）、
  **MA-077**（未知 ownerType 兜到只读码 `ops:finance:view` 即可写收款账户 → 白名单，
  写侧只认 LINE_MANAGER/MERCHANT，PLATFORM 保留只读；`ops:finance:edit` 这个码在本仓不存在，勿臆造）、
  **MA-108**（幽灵 managerId 400 + routeName/remark 按列宽 400）。

### 批次B｜零归因两条（P2）

- **MA-115 OTA 发布/下架**：`operatorId` 原来收下即弃（服务内 3 处命中全是签名），现落
  `OTA_PUBLISH`/`OTA_UNPUBLISH` 审计，detail 带 version/channel/grayPercent/checksum 前 12 位。
  **无需迁移**——走现成 `admin_audit_log`；台账原文「表无列」半句不准：`ota_release` 有
  `created_at`/`published_at`，缺的只是 operator 列。
- **MA-116 一致性修复**：Controller 原来连 operator 都不取。现 `fixInconsistencyDetailed(operatorId, recordId)`
  + `CONSISTENCY_FIX` 审计；`error_message` 从**整值覆盖**改为**追加**（列是 TEXT，
  巡检当时的成因得以保留）。**MA-124** 同批：FIXED 记录不再重放；两处 `refundOrder` 的返回值开始被检查
  （false = 幂等跳过/渠道未确认，原来照样回报「已退多收 X 分」= 假成功）。

### 复核三态与台账订正（本批涉及）

| 状态 | 条目 | 订正内容 |
|---|---|---|
| 复核**不成立** | MA-081 | 撞 `uk_user_wx_open_id` 抛的是 DuplicateKeyException（DataIntegrityViolation 子类），已被全局映射成 409，不是 500 → 撤账 |
| 口径过期 | MA-084 / 087 / 096 / 104 / 107 / 108 / 113 / 122 / 125 | 「→500」在 2026-11-02 `GlobalExceptionHandler` 补 `DataIntegrityViolation→409`、`IllegalArgumentException→400` 之后不再成立，实际是 409/400（话术泛化是真问题，500 不是） |
| 部分成立 | MA-071 | 重复 ID 撞复合主键的出口已被 409 通道还原；残留的是「整请求失败」而非「500」 |
| 部分成立 | MA-133 | `STAFF_COMMISSION_DAILY`/`STAFF_WITHDRAW` 是 **refType 不是 entryType**；真缺项是 `WITHDRAW_PAYOUT` + 整个 `wallet_ref_type` 类型从未入库 |
| 部分成立 | MA-134 | 「ensureMissingDictItems 永不自愈」措辞不准，实为「自愈目录本身缺这 2 值」；admin 靠 baseline 兜底不显裸码 |
| 部分成立 | MA-143 | 基线↔bootstrap 实差 **14** 值（非 15） |
| 措辞订正 | MA-115 | 「表无列」→ 缺的是 operator 列，时间列有 |
| 新增领号 | **MA-149** | 复核时挖出的台账外同族：`AdminDashboardController.java:517/:527` 注解 `OR{ops:sku:edit, ops:sku:import}`，但 `OpsCatalogAdminService.java:115/:140` 只认 `ops:sku:edit` —— `ops:sku:import` 是 V106 已授角色的真码，死分支可达（比 MA-105 更可能被踩到：只授「导入商品」的运营建/改商品恒 403） |

### R17-FINAL 终局报告数字订正（台账现算）

- 台账 **148** 行（MA-001~148 无断号），不是 146：漏算 MA-148。
- 第一波 MA-001~067 = **67** 条（不是 66）；其中 fixed 65 条，另 2 条非 fixed：
  MA-016 `wontfix（用户拍板）`、MA-023 展示侧已修/记账侧随 MA-029 闭合 ⇒「已全部修复」应作「已无 open」。
- open 80 条级别是 **P2×19 / P3×61**（不是 18/62）。差的正是 **MA-135**
  （notification_biz_type 缺 DAILY_INCOME/FEE_REMINDER，P2）——它被「家族6 字典回填 MA-130~134」漏在族外，
  **按族批量修就会真漏一条 P2**。

### 验证（本批）

- 钉测：`CommissionParamBoundsTest` 4 例、`MachinePayeeBillConfigGuardTest` 7 例、
  `LineRouteMemberCommissionGuardTest` 8 例、`OtaReleaseAuditTest` 2 例、
  `MerchantPortalConcurrencyTest` +1（MA-068）、`DataConsistencyServiceTest` 46→47（含不重放）全绿。
- 门禁：`check:commission-param-bounds` 绿（5 个写侧文件：3 走单源、2 白名单），
  并接入 `check:audit-gates` 聚合链（`check-audit-gates-wiring` 自报 87 引用全有定义、101 脚本全接线）。


### 批次C｜全额退返还券（MA-147，P2）

- **修法**：`SettlementWaiveRefundService.finalizeWaiveRefund` 在 `setStatus(REFUNDED)` 之后、
  `save` 之前调 `CouponService.settleAfterFullRefund(order)`。**单源不变**——新方法只是
  `settleAfterPartialRefund(order, 0, 0)` 的具名包装（全额退本就是它的 `newSubtotal <= 0` 分支），
  不在 waive 侧抄第二遍返还逻辑；预算回补仍**以 activity_id 为条件**（无活动的券不回补）。
- **顺序是硬约束**：结清会清 `coupon_id` 并把抵扣归零，若放在 save 之后就只改内存不落库
  （MyBatis-Plus 只在 save 时取值，lessons #384 同源）。钉测用 `InOrder` 把这个顺序钉死。
- **对端会话预留的回归位已翻转**：`SettlementComboMatrixE2ETest` 原来把 `USED` 钉成
  「已知行为」并注明「修复后翻转此断言」；本轮翻成 `UNUSED` + 新增「订单头 coupon_id 必须为 NULL」，
  同时保留它对分账冲正/钱包净额归零的断言。该矩阵是 Docker 守卫件（`check:docker-tests-guarded` → build job），
  由 CI 跑，本地不重跑。
- 顺带证实：`releaseStaleUsedCouponsForOrder`（一致性修复在用）只治「错绑/未生效」的脏券，
  不覆盖正常全额退 ⇒ 不能拿它当 MA-147 的修法。

#### MA-147 二版：一版修复被自己加的真库断言抓住（同批撤销门禁豁免）

- 一版只做了内存清列（`setCouponId(null)` + `save`）——**Docker 组合矩阵跑到这条新断言就红了**：
  `MA-147：券返还后订单头不得再挂 coupon_id，实际=6`。根因还是 MyBatis-Plus `updateById` 跳 null
  （lessons #384），`user_coupon` 已回 UNUSED 而 `cabinet_order.coupon_id` 原封不动。
- 二版把显式 SQL 放进**清列动作的归属点本身**：`CabinetOrderMapper.clearOrderCouponColumns`
  （只清券列、**不动应付**），由 `CouponService.settleAfterPartialRefund` 的 `newSubtotal<=0` 分支调用 ⇒
  waive 与「退到零行」两条路径都覆盖，不在调用方各抄一遍。矩阵件复跑：1 testcase / 0 failure，
  打印实证 `couponBack=UNUSED` 且断言 `coupon_id IS NULL`。
- 🔴 **这条缺陷曾被门禁的豁免条目掩护**：`check-mybatis-null-clear` 的 CouponService 条目写着
  「DB 清列由 `SettlementOrderFinalizeService.clearCouponSelection` 调用链负责」——那句只对
  扣款失败转 PENDING 那条链成立。已把该文件的**整条豁免撤销**（改完靠 `clear[A-Z]` 缓解判定自然通过），
  并在门禁头部写进豁免纪律：理由里声称「别处会清」必须覆盖**全部**调用链，否则就是给缺陷发通行证。


### 批次C′｜复核判为「P3 名义但实碰钱/鉴权」的那批（先于展示类收口）

- **MA-119 设备凭据签发**（鉴权面）：`requireDeviceId` 只验「12 位数字」，不验设备存在 ⇒
  手滑一位就签出一条 ACTIVE 孤儿凭据并把明文 secret 回显。HTTP 与 MQTT 两个签发服务同修
  （`requireDeviceExists` → 404），钉测 1 例（`issue_unknownDevice_rejectedWithNotFound`）。
- **MA-085 活动预算/类型**：`budgetCents < 0` → 400（负数会让 reserveBudget 的 `budget > 0` 整体跳过，
  used_cents 无上限推进 = 资金闸失效）；`activityType` 必填 + 入库前归一大写（判定侧
  `equalsIgnoreCase` 看着没事，`PromotionActivityMapper:30` 的 `IN ('SKU_REDUCE',...)` 是精确匹配，
  存小写该活动静默退出定价面）。钉测 4 例（含「0 = 不限额」仍放行）。
  **残留**：完整 activityType 白名单没做——词表实测至少含非 SKU 的 `FULL_REDUCE`（既有测试在用），
  盲列白名单会打断真实类型，需先拍板词表。
- **MA-093 平台资金池**：`recharge` 补「必须 > 0」，负数不再以充值语义扣余额、也不再绕过
  `adjust` 的「必须填原因」闸。**残留**：`OpsPlatformFundController` 的 `(Number) body.get("amountCents")`
  仍是裸取参（传字符串 → ClassCastException），DTO 化留待与 MA-104/108 同族一起收。
- **MA-088 微信退款同步幂等键**：回调缺 `refund_id` 时原来照入账，键退化成常量
  `"channel-refund-sync:null"` ⇒ 不同订单的第二笔命中同键时余额不扣、单据照涨（幽灵余额）。
  现在**拒绝入账 + 发 `WECHAT_REFUND_SYNC_MISSING_REFUND_ID` 告警**转人工。
  🔴 **键格式刻意不动**：微信会重投通知，老库已存在旧键流水，改字面量会让部署后的重投被当新键重复扣一次
  （与「锁 key 字面量不可改」同源）。
- **MA-118 押金登记裸 Map**：`longOrNull/intOrNull` 原来吞掉 `NumberFormatException` 返回 null，
  「填了但填错」与「没填」不可区分 ⇒ 月退额静默丢失、`contractYears` 静默落默认 5 年，
  而商户余额已经真扣。现按字段名 400（`monthlyRefundCents/refundStartMonth/expireRewardCents/`
  `installFeeDeductCents/contractYears` 五个入参全覆盖）。**残留**：Controller 未 DTO 化（同 MA-093 残留并入同族批）。
- **MA-089 退款上限双口径**：`ApplyBalanceRefundRequest` 去掉了 `@Max(500_000)`——Bean 校验先拦会让
  DC-6 的 `BALANCE_REFUND_MAX_CENTS` 只能收紧不能放宽，与充值侧（纯配置）矛盾。
  已核实 `@Max` 不进 OpenAPI 生成物（springdoc 不导出 bean-validation 的 maximum），**无需 regen shared-types**。

### 批次F｜四项拍板落地（用户 2026-11-03 授权「按你的推荐做」；其中一项我推翻了自己的推荐）

- **MA-070 组织/点位权限双轨（档 A：服务层按注解放宽）**：`OrgService` 树读(:80) 与三处写(:115/:154/:191)
  从单码 `ops:device:*` 改为 `requireAnyPermission(org:*, device:*)`，与本类 `deleteNode` 既有口径对齐；
  `SiteContractService.doUpsert` 同修（原「删比改松」的方向反常由此抹平）。
  效果：只持 `ops:org:edit`/`ops:org:list` 的角色从此**能**管组织节点——这是**扩权**，故须（且已）明示拍板。
- **MA-105 采购审核（收窄注解）**：`OR{ops:procurement:edit, ops:finance:view}` 收成单码
  `ops:procurement:edit`。行为等价（服务端本来就只认这个码，持 finance:view 者原先也是 403），
  只是不再向权限配置者 advertise 一个永远做不到的动作。**不给只读码挂写动作**是这里的取舍。
- 🔴 **MA-149 我推翻了自己的推荐**。推荐时的前提是「导入岗被死分支挡在自己的活外」；
  取证后该前提**不成立**：`ops:sku:import` 在**全仓没有任何导入端点用它把关**（V106 只建了按钮码），
  三处 OR 里唯一下方判据真生效的是 `GET /skus/barcode-lookup`（纯读代理、服务层不再二次判码）。
  所以：建/改商品两处**收窄注解**（行为等价），**条码查询保留 OR**（收窄它会真打断该岗）。
  没有按原推荐去放宽服务层——那等于凭错的证据给一个按钮码扩写权限。
- **MA-085 类型闭集补齐**：权威源不是猜的，是字典 `promotion_type` 九值（V180 种子 + OBS-006 补
  NEW_USER/POINTS；dev 库实测在用 DISCOUNT/NEW_USER/POINTS/SKU_REDUCE，既有用例另用 FULL_REDUCE）。
  `PromotionActivityValidator.SUPPORTED_TYPES` 落该闭集并在 `validateForSave` 首判；
  钉测 3 例（四个真实字典值不被自己拦死、`AMOUNT_OFF`（券类型）被拒、空白类型被拒）。
- **MA-101 补最后一道防线 V435**：部分唯一索引 `(channel_code, period_label) WHERE status='COMMITTED'`。
  照 V431 先例**先 count 重复组 → >0 就 RAISE EXCEPTION**（fail-loud），而不是让 PG 抛无上下文违例；
  索引兜的是**并发双提交**（服务层 409 兜顺序重放）。
  前置取证：本机 dev 库 `external_import_batch` **0 行**；其它库上线判据写进
  `docs/DEPLOYMENT_CHECKLIST.md §3.1.5`（重复组非 0 要先人工并账，**勿注释守卫、勿删历史批次**）。
- **MA-129 拍板选 ②**（当时写成「读模型新增『剩余毛额』列 + consumer 拆解块加一行『剩余合计』，
  **不动资金算式**」——选 ① 要回退两处等比缩并重新回归「预估==写侧」，风险直接把展示问题变成资损面）。
  🔴 本块已被 `d8ff932c`（同日 14:56）的落地**订正**：最终**没有新增后端字段**，剩余毛额由前端四列恒等式
  （实付+券+会员+活动）在 `clients/consumer-mp/src/pages/order-detail/order-detail.vue` 的
  `remainingGrossCents` 里算出 ⇒ openapi 形状不变，原记「状态仍是 open、须与 MA-127/128 同批做
  **shared-types regen**」的前置**不成立**（索引行 MA-129 = fixed 才是终态）。


### 批次G｜「级别标低了的」资金/权限面（3 条）

- **MA-083 批量发券（代码已修，**regen 欠账未清 → 任务 #25**）**：`BatchIssueCouponRequest` 补 `@NotNull/@NotEmpty/@Size(max=1000)`。
  原来裸 List 直接进 `userIds.stream()` ⇒ null 即 NPE→500；万级 id 单事务逐张持
  `coupon_def` 行锁且**逐张占用活动预算**（发券即 reserve）。
  🔴 关键取证：`packages/shared-types/src/generated/openapi.ts` 里
  `maximum/minimum/maxItems/maxLength` **0 命中** ⇒ springdoc 不导出 bean-validation ⇒
  ~~加 DTO 校验注解不需要 regen shared-types~~ 🔴 **此句已被 CI 证伪（教训 #394）**：`@NotNull/@NotEmpty` 会改 TS 类型（required=去掉 `?`）⇒ **必须 regen**；只有 `@Min/@Max/@Size` 这类数值/长度界不进类型 ⇒ 无形状差。
- **MA-096 积分兑换**：`adminUpsert` 原样落库 ⇒ `pointsCost` 为负时 `available < cost` 恒假，
  随后 `available - cost` 给会员**倒增积分**（反复刷 = 持续铸分）。写侧闸：pointsCost/stockTotal/
  sortOrder 非负、couponDefId 必填且券模板必须存在**且 ACTIVE**（挂停用券 = 用户一点就失败）、
  status 收成 ACTIVE/INACTIVE 并归一。
- **MA-111 反馈硬删**：原来「持查看码 `ops:feedback` 就能物理删用户原文」且全类零留痕。
  现删侧与 `reply()` 同闸只认 `ops:feedback:reply`，删前落 `USER_FEEDBACK_DELETE`，
  detail 只记 type/status/是否已回复/正文长度（不落 content 与 contactInfo——审计表面向全员可读）。
  ⚠️ 落码时我一次批量替换把 `GET /feedbacks` 也收窄成了回复码（只持查看码者连列表打不开），
  已当场回退那一处。教训：按字符串批量改注解必须逐处核对 HTTP 方法。

- **钉测已补齐（批次 N）**：MA-083/096/111 + 前批 088/093/118 六条由「只有代码级证据」升级为断言型用例，
  明细见文末「批次 N」。过程中两处自纠值得下轮沿用：① 别把「想要的行为」当「现状」写断言
  （我先写了「0 分兑换被拒」，实读实现只拦负数 ⇒ 删例）；② 字符串长度别心算
  （`contentLength` 我写 15、实际 17，靠断言失败才发现）。
- **MA-091 / MA-103 本轮未动**：091 需 Controller→Service 的 operator 透传与 V355 `settled_by` 取舍；
  103 是双挂索赔台账/双建任务的锁改造（照 `WarehouseTransferService:256-259` 范式）。排下批首站。

### 批次I｜审计族前两条 + 一条门禁设计缺陷的受控收口（MA-097 / MA-074 / 豁免通道）

- **MA-097 黑名单解除归因**：`addBlacklist` 记 `BLACKLIST_ADD`（带 by），`removeBlacklist` 连
  operatorId 都不接、零事件 ⇒ 被收买的账号可以**无声放行作弊用户**，事后查不到谁解的。
  现在行锁内删成功后记 `BLACKLIST_REMOVE`（detail 带 by）；两个调用方本就持有 operatorId，
  直接透传，**不留兼容重载**。
- **MA-074 补货员钱包出账归因**：`payout` 是真金销账，此前全类零留痕。审计放在 controller
  （与 `OpsPayoutAccountController` 同范式，不动 `payoutIfAbsent` 签名——那条线还有调度器调用方）。
  🔴 **幂等命中（applied=false）刻意不留痕**：那笔出账首次标记时已记过，重放再记等于审计里
  凭空多出一次出款。钉测 2 例分别钉「标记成功必留痕（含 requestNo）」与「幂等命中不留痕」。
- 🔴 **撞出一条门禁设计缺陷并受控修掉**：`check-openapi-regen-required` 把「变更行里含
  `@PathVariable/@RequestBody`」当成形状改动，而**往参数表里插一个服务端形参必然替换掉那一行**
  （git 连被替换的旧行也算变更行）；spec 里根本没有 `HttpServletRequest` 这类参数 ⇒ 净差恒为空，
  而代码 `s.covered = delta.length > 0 && ...` 把空净差判为「未覆盖」⇒ **这类改动结构性不可通过**。
  审计族有半数都要加 operator 参数，等于整族被堵死。
  此前 `OpsLineRouteController` 也加过 request 参数，只是恰好和 MA-083 的 DTO regen 挤在同一次
  推送里才过 CI —— 不是它被正确放行了，这点必须说清。
- **修法=受控豁免，不是放宽判据**：新增 `scripts/openapi-regen-exemptions.json`，三条硬约束
  ①**只对 controller 生效，DTO 永不豁免**（`@NotNull` 改 required 不产生新 property key，
  正是 MA-083 那次真该 regen 的情形）；②登记的 endpoint 字面量必须仍在该文件源码里（条目漂移即失效）；
  ③基线与当前的**映射签名**（HTTP 方法注解+路径+返回类型）逐条相等 ⇒ 挪路由/改响应类型一律拒绝豁免。
  7 条用例钉住（`check-openapi-regen-required.test.mjs`）：未登记仍红、登记后绿、改路径红、
  改返回类型红、条目漂移红、DTO 试图豁免红，且原有红/绿/回归/fail-closed 用例零退化。

### 批次J｜P2 清零：字典回填 7 条 + 跨端金额展示 3 条

**字典族（MA-130~136，7 条）**
- **V436 迁移**补齐「后端在写、字典没有」的 7 个值（`COMMISSION_CLAWBACK`/`WITHDRAW_FEE`/
  `WITHDRAW_PAYOUT`/`DAILY_INCOME`/`FEE_REMINDER`/`PENDING_APPROVAL`/`REJECTED`），
  并新建 `device_rental_bill_status`；`SysDictBootstrap` 与 `packages/shared-dict` 同批同步
  （新库/存量库/运行期自愈三条路径同一套词），dist 已重建。
- 🔴 **V436 我自己写错两处，被 fresh-DB Flyway 链抓出**（静态门禁看不见 SQL 语义）：
  ① `VALUES` 只有 4 列却 `SELECT v.remark`（语法错）；② 更关键——全新库里
  `purchase_order_status` 等 **dict_type 行根本不存在**（只由运行期 `SysDictBootstrap` 自愈补出），
  而 `sys_dict_data` 有 FK 指向 `dict_type` ⇒「迁移先跑、类型还没建」必然 FK 违约。
  现在四个类型一律 insert-if-absent。`DictLabelUniquenessIT`（V1→V436）1/1 绿。
- **MA-131 是功能性缺陷**：admin 把作废写作 `VOIDED`，后端常量是 `VOID` ⇒ 状态裸码 +
  「已作废」筛选值传到 mapper 的 `eq(status)` 后**恒查空**。改 `displayLabel` + 新字典类型。
- **前端三处删自造 map 改单源**：商户理货记录（`PUT_ON` 是页面发明的键，后端写 `RESTOCK`）/
  商户盘点状态（待录入/录入中/已过账 vs admin 草稿/盘点中/已调整）/ 运营线路页 `entryType` 裸码。
  盘点状态未知值原样露裸码，现兜底「未知」。

**跨端金额展示（MA-127/128/129，3 条）**
- **MA-128**：商户明细「已扣」原来优先取 `originalAmountCents`，而部分退后该列被后端重写成
  「剩余折后行合计」（`SettlementOrderSupport.applyProportionalRefundPayable`），前端再减一次已退
  ⇒ 半退单显示**实收 ¥0.00**（真实净收 ¥1.21）。改为恒等式：已扣 = 当前应付 + 已退；实收 = 当前应付。
- **MA-127**：`activityDiscountCents` 后端一直下发，但手写 `OrderReadModel` 缺这一列 ⇒
  merchant-mp 全端 0 引用、admin 明细只列券/会员，而列表优惠列含活动 ⇒ 同一单列表与明细对不平。
  补类型 + 三处展示（admin 明细、mp 明细、差额说明）。
- **MA-129**（拍板②）：部分退后 member/activity 等比缩而 gross 不缩 ⇒「合计 − 各档」比实付多一截。
  有退款时显示「剩余商品合计 = 实付 + 券 + 会员 + 活动」——**不新增后端字段**，
  因此不需要 openapi regen；改后端加「剩余毛额」列会为一行展示付出一次 regen 成本。

### 批次K｜审计族 2 条（MA-072 / MA-073）

- **MA-072 运营账号动作**：他人重置有 `OPS_OPERATOR_RESET_PASSWORD`，而**自助改密零留痕**、
  2FA 开/关也不记 ⇒ 账号接管链（改密 → 开关 2FA → 操作）在审计页上断了一截。
  三处各补一条事件，detail 不落任何密码/secret/恢复码材料。
- **MA-073 提现申请**：这是提现全族唯一无留痕的动作（审核 REVIEW / 打款 PAYOUT / 取消 CANCEL 都有）。
  商户链与线长链的**两个分支都补** APPLY 事件：待审核分支（进审批流前）与「低于阈值自动通过」分支
  （该分支不落 review 记录，只有这条审计能回答「谁提的」）。
  线长侧 `apply()` 原把 `submitterUserId` 传 null ⇒ 现从 controller 的 `operator(request)` 透传；
  **controller 签名未变**（已有 request 形参），因此无需 openapi regen。
- **残留（显式）**：`executePayout(requestId)` 仍不带操作者——自动打款分支的归因靠
  「申请事件 + 审批事件」两步串起来；调度/重试路径本就无人工操作者（应记 system）。
  若要逐笔打到「谁触发了这次打款」，需要给 executePayout 加 operator 形参并贯穿 3 个调用点，
  属独立小批（不是本条的阻塞项）。

### 批次L｜财务留痕两条（MA-092 部分 / MA-076 部分），各自把残留写清

- **MA-092 开票链**：`InvoiceService` 补 `AdminAuditService`——`issue`/`reject` 是财务凭证动作，
  此前**全类零留痕**。detail 记 `orderId`（`InvoiceRequest` 没有 merchantId 字段，按实体实际字段来）。
  **残留**：同一族的「对账重跑（`ReconciliationService.runDaily` 先删旧 recon+行再重建）」仍未留痕，
  且 `OpsFinanceAdminService`（机器账单出账/结清）也未动。
- **MA-076 税务资料**：保存含**银行账号**（PII），现只记「谁改的 / 新建还是修改 / 账号后四位 / 公司名」，
  不落完整账号与税号（审计表面向全员可读）。
  **残留**：同条的另一半 `CompetitiveGapService`（商户补货配置）本轮**刻意未动**——构造器 20 个参数、
  4 处调用点（其中一处是 20 个 null 字面量），为一条留痕把改动面扩到 5 处，收益与风险不成比例。
  下批单做该条，届时把 `CompetitiveGapConcurrencyTest` / `CompetitiveGapSalesReportTest` /
  `CompetitiveGapServiceDeviceScopeValidationTest` / `MerchantPortalConcurrencyTest` 四处一并补 mock。

> 🔴 **本轮操作失误（不是代码问题）**：我在后台全量套件仍在跑时又启动了定向 `mvn`，两个进程同时写
> `target/classes`，导致那次全量出现 30 failures + 323 errors，错误全是
> `class redefinition failed` / `NoClassDefFoundError` / `Could not modify all classes`（Mockito/ByteBuddy 类加载态被并发改写）。
> 已按纪律重跑 `mvn -pl services/trade-service -am clean test` 单独验证，结论以那次为准。
> 教训与 #390 同源：**同一模块内任何时刻只能有一个 mvn**。

### 批次 M｜MA-103 真并发 IT（含反向对照）

- 新增 `CloseClaimAndExpiryTaskRowLockSqlIT`：Testcontainers PG + Redis，两条腿各起 2 线程、同一闸门外放行打**同一行**。
- 判据（有锁态）：`inventory_write_off`（按本次 claimNo）恰 1 行、`replenishment_task` 中 `notes LIKE 'from-expiry:<taskId>%'` 恰 1 条；两个结果**必为 1 成功 + 1 个 409**（409 由服务层「已处置/已处理」判据给出，不是时间错开的运气）；行状态 CLAIM + `claim_write_off_id` 回写、告警 RESOLVED + `resolved_at`。实测 2/2 绿。
- **反向对照（证明这条 IT 能抓缺陷，不是同义反复）**：临时把两处读改回无锁 `selectById`（其余逻辑不动）重跑 ⇒ **两条腿同时红**，原文 `同一盘亏行挂出多笔索赔台账 … expected: <1> but was: <2>`、`同一条临期告警双建补货任务 … expected: <1> but was: <2>`——正是台账写的双挂本体。改完立即 `git checkout --` 复原（已核：`NEGATIVE-CONTROL` 计数 0，工作树该两文件无残留）。
- 播种教训：`pull_off_task.device_id` 有 FK，而 V2 的演示设备在后续清库迁移里已被删 ⇒ 首跑 `DataIntegrityViolation`。IT 自播 device/sku/warehouse（`ON CONFLICT DO NOTHING`），不依赖演示数据。

### 批次 N｜六条「代码级修复」补断言型钉测（2026-11-03 晚）

| 缺陷 | 新用例 | 钉住什么 |
|---|---|---|
| 083 | `CouponRequestDtoValidationTest`（5 例，Validator 直校 DTO） | `couponDefId` 缺失、`userIds` null **与空数组分别**被拒、1001 拒（文案含 1000）而 **1000 必须放行**（否则上限=永远发不出去） |
| 096 | `PointsRedeemServiceTest` 新增 4 例 | title/pointsCost/stockTotal/sortOrder/couponDefId 五条 400 分支各带**指名声**、`券模板不存在：2`、非 ACTIVE 被拒；status ` inactive `→INACTIVE、null→ACTIVE；每条都验 `save` 从未被调用（**校验必须先于落库**） |
| 088 | `PaymentServiceTest` 新增 2 例 | 缺 `refund_id` 与**空白串**都走同一道闸：不抛（仍 204 终止重投）+ 告警 `WECHAT_REFUND_SYNC_MISSING_REFUND_ID` + `balanceLedgerService.change` 与 `findById` **一次都不调** |
| 093 | `PlatformFundServiceTest` 新增 1 例 | 负数/零「充值」400 且**码不许漂**、`adjustBalance`/`insert` 零调用（含控制器缺字段→0L 这条链路） |
| 111 | `UserFeedbackConcurrencyTest` 新增 2 例 | 服务层只认 `ops:feedback:reply`；审计 detail **逐字等值**且不含手机号；再用反射钉控制器注解字面量（403 由切面抛，注解漂回查看码即红） |
| 118 | `OpsDeviceRentalControllerDepositBodyTest`（4 例，新建） | 非整数 `monthlyRefundCents`/`contractYears` 400 且服务不被调；**反向锁**：空白串与键缺席仍按 null 放行（防「顺手收紧」打断老前端）；字符串数字照收且**按声明顺序**到达服务层 |

- 顺带修掉一处「测试写坏源码」的操作失误：批量 `Edit` 替换时把 `PointsRedeemServiceTest` 审计用例的收尾断言吃掉了，补回后原断言仍在。
- 另记一次工具层自伤：用 `node -e` 对整个 ISSUES.md 做正则时 `[^】]*` 字符类**跨行**吞掉 1127 行；`git checkout --` 复原后改为逐行精确替换（改前后都跑了一次行数/行数账/open 计数核对）。批量文档改写禁用可跨行的字符类。

### 批次 O｜MA-146 三条残项收口，其中一条**原判定被源码推翻**（2026-11-03 深夜）

| 残项 | 处置 | 判据（全部现取，非引用台账措辞） |
|---|---|---|
| repair_ticket_status.CLOSED | 种子去值 + `V438` 删库行 | `RepairTicketService.STATUSES={OPEN,IN_PROGRESS,DONE,CANCELLED}`、转接表无边、`git log -S "CLOSED" -- RepairTicketService.java` 零命中 ⇒ 任何版本都写不出该值；dev 库 `repair_ticket` **0 行** ⇒ 删字典行不会造出「值在库里、标签没了」的历史行 |
| enable_status 基线 DRAFT/STOPPED | **不删**（订正为刻意分叉）+ 钉测 1 例 | 我按台账「冗余」动手删过一次，随即被消费方推翻：`PromotionsView.statusLabel` 用 `displayLabel('enable_status', …)` 渲染活动状态，而 `PromotionService:61` 建单即写 DRAFT、`:158` 写 STOPPED，库/种子只有 3 值 ⇒ 这两键是唯一译名来源。删掉的后果是活动列表「草稿/已停止」洗成「未知」 |
| consumer feedback 未知态兜底「处理中」 | 改显「—」，且未知态不再套 pending 黄条 | `feedback.vue:153` 原写法会把空状态/未知码洗成看似正常的进度；`displayLabel` 的兜底串就是给调用方决定「未知显示什么」的地方，传进度词等于自我掩盖。人工判据 = 「我的反馈」列表行右侧状态文字 |

- 新钉测两条都是**先跑红再改绿**的：
  - `DictLabelUniquenessIT#repairTicketDictValues_mustMatchStateMachineWritableStatuses`（真库全链 V1→V438）：注回种子的 `STATUS_CLOSED` ⇒ `Tests run: 2, Failures: 1` 且红的正是这条；撤注后 `tests=2 failures=0`。多值=幽灵选项、少值=新状态没标签，两个方向一起拦。
  - `dict-options-aliases.test.ts` 新例：从基线删掉 DRAFT/STOPPED ⇒ `1 failed | 6 passed`；补回 ⇒ 7 例全绿。
- 活的共享 dev 库里 **CLOSED 那一行仍在**（本轮按铁律未对 18080 栈跑迁移）⇒ 后台筛选此刻仍看得见「已关闭」，新库/CI 由 V438 收敛；重部署后自动消失，判「还是灰的/还有」先比容器镜像与 V438 提交先后。
- 台账核对：149 行、open=0 未变；MA-146 由 `fixed（部分…）` 转全量 `fixed`，并把「活库未迁移」写进残留列。

### 批次 P｜权限矩阵专项落地成门禁（2026-11-03 深夜，补 regression-index 里那条「待补」）

**判据方向先说清，只拦一侧**：切面是 OR（注解任一码即放行），服务层是 AND（路径上每道 `require*` 都得满足）。
⇒ 真缺陷形态 = **注解里存在某个码 X，而路径上某道校验不接受 X**：只持 X 的人「前端看得到按钮、点下去必 403」，正是 MA-070/105/149/111 那一族。
反方向（注解比服务窄）是刻意双门的常见形态，本门禁只记 info 不判红——把两侧都判红会逼出一堆无意义的对齐改动。

`scripts/check-permission-matrix.mjs` 实树数字：629 处注解 / 598 绑到方法 / **196 个端点两侧都有校验**，其中 **12 条**命中幽灵码形态，全部登记进 `scripts/permission-matrix-exemptions.json`。
豁免通道带三条硬约束（不是「登记了事」）：上限 12 **只许减不许加**；条目缺 `family/reason/ask` 即红；登记的端点一旦不再冲突就报「清单腐烂」并拒绝。
负向用例 13 条：`node scripts/check-permission-matrix.test.mjs`。其中两条专门钉本轮自己踩的坑：

1. **CRLF 偏移漂移**：按 `lines[k].length + 1` 累加行首偏移，在 CRLF 文件里每行少算 1 字符 ⇒ 方法体切片整体错位 ⇒ 服务层校验被读丢，「两侧都有校验」从 196 掉到 119。**这类退化不会报错，只会安静地少查 77 个端点**，所以必须留 CRLF 与 LF 同判的用例。
2. **跨行签名绑定**：`public X create(\n @RequestBody ..\n) {` 必须仍能绑对，否则同一个坑换个形式再来一遍。

#### 12 条按族归类，每族只问一个问题

| 族 | 端点 | 现状（可证部分） | 两档与爆炸半径 | 我的推荐 |
|---|---|---|---|---|
| A RBAC 柜机范围子码「能改看不到」 | `OpsGapFeaturesController#userDevices`、`OpsRbacController#userRoles`、`OpsRbacController#userMerchants` | 写侧 `CompetitiveGapService:129` 是 `requireAnyPermission(operatorId, "ops:rbac:assign:device", PERM_OPS_RBAC_ASSIGN)` 两码都收；三个**读**端点服务层只收 `ops:rbac:assign` ⇒ 子码角色一进用户详情就 403 | ① 读端点并受子码（与写侧同形）：只放开「看范围/角色/商户」，不碰任何写面；② 注解删子码：承认子码角色不该看这三面，代价是它连自己刚改的范围都查不到 | **① 读侧并受**——与写侧同形、零写面变化 |
| B 字典导入角色单条补录被拒 | `SysDictController#upsertType`、`SysDictController#createItem` | 注解 `{ops:dict:edit, ops:dict:import}`，服务层只认 `ops:dict:edit` ⇒ import-only 用户单条补录 403 | ① 服务层并受 import：等于给 import 角色两个单条写面（真扩权）；② 注解删 import：批量导入角色永远只能批量 | **②**，但前提是「import 角色只有批量入口」确实是有意的——我手里没有第二处证据，所以这条要你确认而不是我替你定 |
| C 写/导出路径按**读码**上闸 | `OpsGapFeaturesController#createPhoneVerify`、`#updatePhoneVerify`、`#deletePhoneVerify`、`#exportStockHealth` | 注解是写码（edit/delete/export），服务层只认 `ops:phone-verify:list` / `ops:user:list` / 三个 list ⇒ 服务层对写侧形同虚设，真正的门只剩注解 | ① 服务层换成对应写码：写侧闸门在服务层真正成立；今天「持写码但不持那把读码」的人会被放行，集合确实变大（属修方向性缺陷，但仍需知情）；② 保持现状：双门继续，写侧继续只靠切面 | **①**——这是「写侧缺闸」，不是权宜对齐；因涉及放宽一批人，必须你点头 |
| D 单码双门三例（本意各差一句话） | `MerchantPortalController#saveMyOpsConfig`（注解 view，服务要 request）、`AdminJiangyiController#shelveLearnedProduct`（注解 device:edit + 服务连道要 pricing:edit 与 replenishment:edit ⇒ 三码齐才能上架）、`OpsOrgController#siteContracts`（注解 org:list，服务要 device:list） | 三例的共同点：注解只有那一个码，**删掉就空**（=把双门拆成单门=扩权），所以只能改服务层或确认本意 | 每例一句话即可定：配置保存该认 view 还是 request？上架到底要几码？组织页的站点合同按 org 域还是 device 域？ | 待你给口径；A、C 两族我可以先落地 |

- 本批**未改任何 Java/前端行为**：只加门禁脚本 + 负向用例 + 豁免清单 + package.json 接线（聚合链 90 ⇒ 92，全绿）。
- 台账 149 行、open=0 不变；regression-index 里 MA-070/105/149 那行的「待补」已换成可执行命令。
- 遗留（下一轮候选，本批不动）：402 个端点是 `no-service-check`（有注解、服务层无校验）。多数是「只靠切面保护」的正常读接口，但**其中 POST/PUT/DELETE 那一档**如果也零服务层校验，就是另一类缺陷（切面被绕过=直接调用即长驱直入）。收窄到写方法再测一次才有意义。

### 批次 Q｜权限矩阵 12 条按拍板落地（2026-11-04，用户：「四族待拍板 按照你的推荐做」）

先把**测量误差**认掉：批次 P 的 12 条里，`AdminJiangyiController#shelveLearnedProduct` 是我自己的假阳性。
`JiangyiShelfService.shelve` 的两道 `requirePermission` 分别包在 `if (priceCents != null)` / `if (quantity != null)` 里，
属合法的「按字段分权」，而首版把方法体内所有校验当成恒需 AND。⇒ 门禁加了分支判定（`condRanges`：按 `{` 前配对括号的关键词判 if/for/while/switch/else；
`->` 与 try/finally 视为恒执行），并补两条**能失败**的负向用例（同一道校验放进 `if` ⇒ 绿；拿出来 ⇒ 红）。负向用例 13 ⇒ 15。

| 族 | 落点（按符号，行号会漂） | 改法 | 谁被放宽 / 谁不受影响 |
|---|---|---|---|
| A | `CompetitiveGapService#getUserDeviceScope`、`OpsRbacService#getUserRoles`、`OpsRbacService#getUserMerchants` | 三个读端点从 `requirePermission(PERM_OPS_RBAC_ASSIGN)` 改为 `requireAnyPermission(PERM_OPS_RBAC_ASSIGN_DEVICE, PERM_OPS_RBAC_ASSIGN)`，与写侧 `assignUserDeviceScope` 同形；子码字面量收进常量，写侧那条裸串一并换掉 | **放宽**：只持 `ops:rbac:assign:device` 的角色现在能看到自己负责的范围/角色/商户（此前一进用户详情就 403）。零写面变化 |
| B | `SysDictController#upsertType`、`SysDictController#createItem` + `SysDictService#upsertType`、`#upsertItem` | **推荐被新证据推翻并当场订正**：我原本推荐「注解删 `ops:dict:import`」，理由是「import 角色走批量入口」。查同仓惯例后反转——`AnnouncementController:40`、`CouponController:58`、`AdminDashboardController:554`、`OpsExternalImportController:54/72/97` 四处都是 create/upsert 端点**同时**认 `:edit` 与 `:import`。CSV 导入正是逐行走这两个端点（前端 `importPerm` 已经把按钮给了 import 角色），所以正解是**服务层并受 import**，注解保持 `{edit, import}` 不动 | **放宽**：只持 `ops:dict:import` 的角色现在真能导入字典类型/词条（此前前端按钮可见、每一行都在服务层 403）。**不放宽改与删**：PUT `/dict/{type}/items/{id}` 与 DELETE `/dict/types/{t}` 的注解仍是单码 `ops:dict:edit`，服务层虽然 `(edit OR import)`，有效门 = 注解 ∧ 服务层 = edit ⇒ 导入角色改不了也删不了既有项 |
| C | `CompetitiveGapService#recordPhoneVerify`、`#updatePhoneVerify`（→ 要 `ops:phone-verify:edit`）、`#deletePhoneVerify`（→ 要 `ops:phone-verify:delete`）、`DeviceAssetService#stockHealth`（OR 集里补 `ops:stock-health:export`） | 写/导出路径的服务层校验从「读码」换成对应写码（导出那条是补码，因为它同时服务 `/reports/stock-health` 读端点，换掉会把读面打断） | **放宽**：持写码但不持 `phone-verify:list`/`user:list` 的人现在能在服务层过闸（此前只靠注解单门，服务层形同虚设）；持 `stock-health:export` 的人能导出 |
| D | `SiteContractService#listPage` | `requirePermission("ops:device:list")` → `requireAnyPermission("ops:org:list", "ops:device:list")` | **放宽**：组织角色（`ops:org:list`）现在能读站点合同列表。`SiteContractService#list` 无调用方，未动 |
| 保留 | `MerchantPortalService#saveMyOpsConfig` | 不动。双门（注解 `merchant:replenishment:view` 粗门 + 服务层 `request` 细门）是拍板结果；注解只剩一个码，删到空=拆门=扩权 | 无变化。javadoc 里同时订正了原来「权限 merchant:replenishment:list 由控制器校验」这句与两侧实现都不符的旧注释 |
| 保留 | `JiangyiShelfService#shelve` | 不动（批次 P 的判定作废：分支权限合法）。`AdminJiangyiController#shelveLearnedProduct` 从豁免清单里移除，靠分支判定自然通过 | 无变化 |

- 豁免清单从 12 条降到 **1 条**，`MAX_EXEMPTIONS` 默认值同步从 12 收到 1（下次谁想加豁免，必须先改这一行并在台账写理由）。
- 权限矩阵本身不再是「待补」：`node scripts/check-permission-matrix.mjs` + 15 条负向用例进聚合链（92 道）。
- 验证腿：定向小测（受影响服务/控制器的全部用例）→ 聚合链 93 道 → 15 条门禁负向用例 → 全量 `clean verify` + `pre-push-ci-preflight`。
  本轮全量在**独立 worktree** 跑：共享 `services/common/common-core/target/*.jar` 被同机另一个 mvn 构建（jacoco fork）占用，
  `clean` 删不掉 ⇒ 在主树连跑两次都是 `Failed to delete`（构建失败，不是代码失败）。跑完的数与命令记在 `regression-index.md` 本批行里。

### 批次 R｜权限矩阵规则 2：写端点必须能归入一种授权类别（2026-11-04，用户「按照你的推荐做」）

**要拦的失效面不是批次 Q 那一族**，而是它看不见的那一侧：规则 1 只遍历「已经有注解的端点」，
所以**新增一个没有任何门的写端点，规则 1 永远不会响**。这轮把这条补上。

判据（可推导优先，推不出来才要求显式声明）：

| 类别 | 怎么判出来 | 今天条数 |
|---|---|---|
| `ops-perm` | 方法/类上有 `@RequiresPermissions`，或方法体/本类私有门里有 `require*Permission*`，或它调用的服务方法带校验 | 324 |
| `machine-token` | 完整路径以 `/internal/` 开头（`WebConfig` 把 `/internal/**` 交给 fleet-key 拦截器，三条设备路径走一机一密） | 31 |
| `pre-auth` | 命中 `WebConfig.AUTH_EXCLUDE_PATTERNS`（默认拒绝 `/api/v2/**`，只有这张表放行；表是**读源码现取**的，不是我抄的清单） | 18 |
| `dev-only` | 类上有 `@ConditionalOnProperty(mock-enabled)` / `@Profile`——生产这个 bean 根本不存在（`ProductionStartupValidator` 拒 mock-enabled） | 3 |
| `unclassified` → 基线 | 上面都推不出来 ⇒ 必须在 `scripts/permission-matrix-unclassified-writes.json` 里有 `{ep, category, reason}` | **37** |

- 全量：**413 个写动词处理器**（POST/PUT/PATCH/DELETE，GET 不计）。锚点 `MIN_WRITE_HANDLERS=200`：识别数掉一半即红。
- 37 条基线里 36 条是 `self-service`（消费者/商户/运营账号只能改自己的数据，主体一律取自 `AuthInterceptor.ATTR_USER_ID`），1 条 `unverified-write` ⇒ 新登记 **MA-150**（`DeviceController#adPlay` 打点不带主体、可换 deviceId 绕去重；口径见该行——我们是流量主收益侧，不是花钱投放）。
- 基线只许减：`UNCLASSIFIED_CAP=37` 写死在脚本里；清单条目一旦能自动归类就报「腐烂」；缺 `category/reason` 或 category 不在允许集合 ⇒ fail-closed。
- 🔴 **明确不覆盖的轴**：`self-service` 只声明「授权类别」，**不证明归属校验**。IDOR（服务层到底有没有按 userId 过滤 orderId/sessionId）是另一条轴，本门禁不判——批次 Q 的 C 族已经见过「服务层拿读码当写门」这类形态，说明这条轴值得单独立项，但不在本批范围。

#### 我这轮先造了假阳性，两条都记下来

1. **跨行注解**：`@RequiresPermissions(value = {...},\n        logical = ...OR)` 的尾行既不以 `@` 开头也不是注释，
   按「只吞 @ 行」的回溯会从那里断掉 ⇒ `OpsExternalImportController` 的 5 个端点被我误报成「没门」。
2. **私有门与换名**：`OpsPayoutAccountController` 的 create/disable/setDefault 走本类私有方法 `requireOwnerPermission(...)`，
   我的正则只认 `require(Any)?Permission` ⇒ 又是假阳性；`AdminDashboardController#collectUnpaidOrder` 同族。
   修法：正则放宽成 `require[A-Za-z]*Permission`，并加**同文件一跳展开**（深度上限 3，命中即算有门）。

⇒ 49 条初测里 12 条是我自己的解析噪声；剩下 37 条才进基线。规则 2 的负向用例共 6 条：
裸写端点必红、补注解必绿、`/internal/**` 必绿、`@ConditionalOnProperty` 必绿、基线腐烂必红、基线超上限必红。
（另修了一个自己写的洞：上限原来默认 `unclearedRaw.length` ⇒ 「往里加条目」永远不红。）

- 验证腿：21 条负向用例全过；聚合链 93 道（含 `check:permission-matrix` 与 `-negative`）；台账 150 行、open=1（就是 MA-150）。

### 批次 S｜活动展示位打点补齐（2026-11-04，用户：「首页、开门前/关门后都可能有活动」+「按你的节奏做」）

先纠我自己两处口径错误（都记进教训）：

1. 我第一版把这件事定性成「曝光可被刷，加 `user_id` 归因」。用户举例问的其实是**「多少人享受了 8 折」**——那个数的权威根本不在打点表，
   而在 `cabinet_order.promotion_id + activity_discount_cents`（今天就查得出，本批未动）。
2. 我随后断言「开门前/关门后没有活动位」——**又错了**：那两个位置是存在的，只是走的是 CB-082 的**弹窗**
   （字典 `promotion_placement_position` = `BANNER / POPUP_BEFORE_OPEN / POPUP_AFTER_CLOSE`，DTO `MarketingPopupDto`），
   我当时只 grep 了轮播组件名。⇒ 真实缺陷是「弹窗位有渲染、零打点」（MA-151），不是「位置不存在」。

**落地的东西**

| 面 | 改动 |
|---|---|
| schema | `V439` 给 `ad_play_event` 加三列 `activity_id` / `position` / `user_id`（各带索引）+ 两条守卫式回填：`device_id ~ '^MP-U[0-9]+$'` 的行把号填进 `user_id`、这些行 `position` 补 `BANNER`；`device_id` 原样保留不改历史报表 |
| 后端 | `AdCampaignService.recordPlacementEvent(userId, position, activityId, campaignId, assetId, type)`：**小程序事件 `device_id` 留 null**（不再伪装成柜机号）；去重键改为 `subject × position × activity × campaign × asset × type`，其中小程序 subject=`U{userId}`（**按人去重**）、设备侧仍是 deviceId；设备/柜机屏路径（position/activity 皆空）**逐字保持旧键格式**，不让 60s 窗口内在途键失效（有专测钉） |
| 校验 | `ConsumerMarketingService.recordPlacementEvent`：位置必须在字典集合内、`activityId` 与 `campaignId` 至少一个、活动必须存在且 ACTIVE ⇒ 否则 400；位置判据复用 `PromotionPlacementService.isKnownPosition`（不再抄第二份字面量集合） |
| API | 新端点 `POST /api/v2/marketing/placement-events`（`// authz: self-service` 声明，未登录 401）；`openapi.ts` 与端点改动**同批 regen**（门禁要求） |
| 小程序 | banner 组件改走新口并带 `position='BANNER'`；`index.vue` 开门前弹窗、`result.vue` 关门后弹窗各补 `IMPRESSION`（展示时）与 `CLICK`（点 CTA 时）；上报失败从 `.catch(() => {})` 改为 `console.warn` 留痕（仍不打扰用户） |

**新增 9 例钉测**（两类合计 27 例全绿）：按人落库且 `device_id` 为 null、同用户重复被吞/换用户各算一次、同用户不同位置各算一次、设备侧键格式与去重兼容、位置未知 400、两 id 全缺 400、活动缺失/停用 400、位置大小写归一并委派、banner-only 不查活动表。

**顺带挣到的两条证据**：为出 spec 而起的一次性 postgres 上，全新空库 V1→**V439** 严格升序跑通、三列确实存在（`max(version::int)=439`）；
🔴 这里刻意**没有**用共享 dev 库/18080 容器：`DemoDataService` 与 `SysDictBootstrap` 无开关，boot 上去会把演示数据「ensure」回来，污染 peer 刚清过的台账（我自己记着的坑）。

**这批明确没做**：不设任何配额/阈值（0 行真实数据下阈值只能是猜的死旋钮）；ROI 报表的「按位置分桶 + 人均/单用户最大次数」两列留下一批（那要动 admin 源码并重建产物）。
MA-150 保持 open，**但定性被我下一轮推翻**（原话「确认仍无调用方 ⇒ 死写面」是错的，见批次 T 小节的订正）：
`/api/v2/devices/{deviceId}/ad-play` 是在用的——`clients/consumer-mp/src/components/device-ad-banner.vue:174/:191/:204`
经 `consumerApi.reportAdPlay`（`utils/consumer-api.ts:659`）上报，组件挂载点在 `pages/index/index.vue:53`
（`v-if="deviceId && adBannerVisible && !marketingSlotVisible"`，与 CB-082 营销轮播互斥兜底）。我漏判的原因：只 grep 了
包装名 `deviceAdPlay` 在 `.vue` 里的命中，没 grep 方法名 `reportAdPlay` ⇒ 结论作废，**不能按死代码删**。
缺陷本体不变：任何登录用户都能给**任意已存在的设备**写曝光/完播/点击（`device_id` 有 FK 指向 `device_info`，
所以只能伪造成真柜号、不能凭空造号），而去重键 `(device, campaign, asset, type)` 不含人 ⇒ 换 assetId/eventType 就多计。
三档待拍板：A 取登录主体写 `user_id` 并要求该 deviceId 与调用者有活动/近期会话（最小，归因+伪造一起关掉，前端不动）；
B 让该组件改走批次 S 的 `/placement-events`（写面收敛成一个口，但要给 COMPLETE 定语义）；
C 只有「开门页设备投放位」整个功能决定下线，才连带删端点 + `reportAdPlay` 包装 + `ConsumerEndpoints.deviceAdPlay`。

### 批次 T｜活动位效果按展示位分桶 + 两条真库底线（2026-11-04，用户：「我们没有柜机屏幕，做 ROI『按 position 分桶 + 人均/单用户最大次数』」+「首页和开门前应该是同一个，按照你的节奏做」）

这一批先被真库推翻了两件事，都进台账（MA-152 / MA-153），再谈新功能：

1. **批次 S 的弹窗位打点其实一条都没进过库**。`ad_play_event` 的 `campaign_id` / `device_id` 自 V191 起都是
   `NOT NULL`，而弹窗位按设计只有 `activity_id` ⇒ 每次 `POST /placement-events` 都在 DB 层炸
   `NotNullViolation`；MP 侧 `.catch(e => console.warn(...))` 把它降成一行日志，真机上看不出任何异常。
   9 例单测全绿是因为 mapper 是 mock——**MyBatis-Plus 生成的 INSERT 从未被任何数据库执行过**
   （同型第三次撞上：`WithdrawClaimForPayoutSqlIT`、教训 #329/#330/#396）。
2. **批次 S 的 openapi.ts 是坏的**：460 个中文全被写成双重编码乱码，形状门禁看不见，CI 的
   `起 jar → 抽真 spec → git diff` 才红。批次 S 的**形状**没问题（按现抓 spec 重打后「非注释删除行 = 0」），
   坏的只有编码。⇒ 乱码本体由并发会话 `569ac0a6` 用 latin1 反解还原、并给**生成侧**加防线；本批补的是**产物侧**哨兵（`check-openapi-types.mjs` 扫生成物，`check-openapi-types.test.mjs` 9 向钉住）+ 批次 T 新形状的 regen。

**落地的东西**

| 面 | 改动 |
|---|---|
| schema | `V440`：`campaign_id` / `device_id` 放开 NOT NULL，并补 `ck_ad_play_subject CHECK (campaign_id IS NOT NULL OR activity_id IS NOT NULL)`——放开非空是为了让两类主体各自成立，底线改由 CHECK 守，不留「谁都能塞一行无主事件」的口子 |
| 后端 | `AdPlayEventMapper.aggregatePlacementsSince`（按 位置×主体×主体id 汇总曝光/已归因人数/点击/未归因行）+ `peakExposurePerUserSince`（两层 group-by，先 (位,主体,人) 再取人级最大，只统计 `user_id IS NOT NULL`）；`MarketingRoiService#placements(days)` 把两趟结果并成 `PlacementEffectRowDto`，窗口钳在 7–90 天 |
| API | 新端点 `GET /api/v2/ops/admin/growth/marketing-roi/placements?days=`（注解 `ops:marketing-roi:view`，服务层同名 `requirePermission` ⇒ 两侧都有门）；`openapi.ts` 与端点**同批**由现抓 spec 重打 |
| 后台 | `MarketingRoiView.vue` 主表下加「活动位效果（按展示位）」表：位置/主体/曝光次数/曝光人数/人均曝光/单用户峰值/点击次数/未归因行，取数失败只在本表位置提示不连带主表（`useCrudTable` 的 `errorMessage`）；位置译名走字典 `promotion_placement_position`，主体名缺失回落 `#id`。**首版直接写裸表格标签被 `check-admin-table-gate` 拦下**（该闸 CI-only ⇒ 本地预检全绿、CI 红），改成第二套 `useCrudTable`+`CrudTable`，并把 `gate:admin-tables` 接进聚合链（94→95） |
| 真库钉测 | `PlacementEffectSqlIT` 2 例（一次性 Testcontainers 空库 V1→440）：① 三新列经 mapper 写进可读回、`position` 在 PG 里同时是函数名所以列引用必须实测、未归因行不进 `COUNT(DISTINCT user_id)`、峰值取人级最大（2 而非总次数 4）、ACT/CAM 两套主体名各取各表；② **反向**用例——两主体全空的行必须被 `ck_ad_play_subject` 拒掉，并把约束名断言进去（防止红在别的约束上） |
| 浏览器真验 | throwaway 三件套（自建 jar :18099 + 一次性 PG :25433 + 一次性 Redis :26379 + vite :3210，共享 18080/15433/6379/3100 全程未动）播种后断言：`开门前弹窗｜新品8折·弹窗活动｜4｜2｜2.0｜2｜1｜1` 与 `轮播横幅｜新品8折·广告计划｜1｜1｜1.0｜1｜0｜0`，两张 `.crud-table`、零 console/pageerror（截图 `.tmp/ui-placements-1104.png`）。踩到隔离栈老坑：vite 代理把 `Origin` 改写成 `http://localhost` ⇒ 后端 CORS 恒 403，要 `VITE_DEV_ORIGIN=http://localhost:5173`（允许列表里有） |

**为什么必须自播两个主体**：`campaign_id` 有 FK 指向 `ad_campaign`（V217 加的，建表迁移里看不到），
`activity_id` 没有 FK——弹窗行只靠服务层「活动必须存在且 ACTIVE」拦，DB 层不兜底。首跑先撞
`asset_id` 的 FK（V217，指向 `media_asset`），本用例不测素材维度，留空即可。

**这批明确没做**：不动 `/api/v2/devices/{deviceId}/ad-play`（MA-150 仍 open；用户已授权删除的前提「零调用方」经复核不成立，见上一段订正）；
不给弹窗位设任何配额/阈值；不改 banner 位的主体口径（banner 仍挂 `AdCampaign`）；
**活栈那一轮已跑（2026-11-04 12:3x，共享 dev 栈）**：为应用 V438–V440 用 origin tip 重烤了 trade 镜像
（`infra/docker-compose.full.yml` + `win-ports.yml`，Flyway 把 dev 库从 V434 一路升到 **V440**，
`ad_play_event` 现有 `activity_id/position/user_id` 三列 + `ck_ad_play_subject`，`/v3/api-docs` 里两条新路径都在）。
消费者口令登录后打 6 条用例：开门前曝光/点击、关门后曝光各 200，未知位置 400、无主体 400、未登录 401；
库里回读 `POPUP_BEFORE_OPEN / IMPRESSION / user=10001 / device=NULL / activity=6` 等 **3 行**（`device_id` 全 NULL，
即不再伪装柜机号），随后按 `event_id > 基线最大号` 圈定删干净、行数复原到基线 0。探针：`.tmp/live-placement-round-1104.mjs`。
**小程序 UI 那一腿也已跑绿（2026-11-04 12:5x，微信开发者工具 + automator 0.12.1，auto 端口 9422 避开 peer 的 9420/9421）**。
前提确认：dev 库 `promotion_placement` 里原本**一条 `POPUP_*` 投放行都没有**（只有 activity 6 的 BANNER），
所以弹窗接口恒回空数组、组件不渲染 —— 这是**数据没配**，不是代码缺口。经用户授权临时插一条一次性
activity（`SKU_DISCOUNT`/ACTIVE/ALL）+ 一条 `POPUP_BEFORE_OPEN` 投放行，登录后进首页实测 6 项全过：
① `.promo-popup-mask` 与关闭按钮渲染出来（截图 `.tmp/mp-popup-1104.png`）；② 展示即报 `IMPRESSION` 落库，
行形态 `POPUP_BEFORE_OPEN / user=10001 / device=NULL`；③ 点图片报 `CLICK` 落库；④ 后台读面
`GET …/marketing-roi/placements` 回 `{position:POPUP_BEFORE_OPEN, subjectKind:ACTIVITY, exposureCount:1, exposureUsers:1, clickCount:1, exposurePerUser:1, maxExposurePerUser:1, unattributedCount:0}`，
主体名取到临时活动名；⑤ 三项计数在 finally 里删净复原（activity 5 / placement 1 / 事件 0，与播种前逐项相等）。
🔴 **我在这轮写下的「图片没出图」是误判**：截图里那块蓝色就是 asset 7（`promo-banner-blue-750x300`）的内容，
`GET /api/v2/media/ad-assets/{id}` 匿名与登录都是 200 + `image/png`。⇒ 该轮证的既包括结构/链路也包括素材渲染。
探针 `.tmp/mp-popup-ui-round-1104.mjs`。

**dev 已配一条常驻弹窗投放（用户授权，2026-11-04 13:0x）**：走运营真实顺序
建活动 → 配展示位 → 上架（**顺序不能反**：`PromotionPlacementService` 对 ACTIVE 活动直接 409「请先停止再编辑展示位」，
而 `launch` 又要求先有 BANNER）。结果 activity **11**「开门前弹窗演示（dev 常驻）」ACTIVE + placement 11(BANNER/asset 4) +
placement 12(**POPUP_BEFORE_OPEN**/asset 5，750×1000)；消费者读面 `/marketing/popups?position=POPUP_BEFORE_OPEN` 拿到该条，
小程序模拟器里弹窗带图渲染（`.tmp/mp-popup-live-1104.png`，src=`…/ad-assets/5`）、`IMPRESSION` 与 `CLICK` 落库、
`device_id` 仍为 NULL。库里现有 2 行是**有意的演示数据**，别再当残留删掉；脚本 `.tmp/dev-config-popup-placement-1104.mjs`、
`.tmp/mp-popup-live-check-1104.mjs`。
automator 0.12.1 的 `page.data(array)` / `page.text()` / `page.path()` 都不可用 ⇒ 判据一律走 DOM 选择器 + 库里行。

### 批次 U｜MA-150 A 档落地 + IDOR 轴第一轮（2026-11-04，用户：「MA-150 那就选 A」「IDOR 轴按照你的推荐做」）

| 面 | 改动 |
|---|---|
| 归因 | `DeviceController#adPlay` 从 `AuthInterceptor.ATTR_USER_ID` 取登录主体（空则 401；该路径不在 `AUTH_EXCLUDE_PATTERNS` 里，未登录本来到不了）；`recordPlayEvent` 新增 5 参重载，写 `user_id` + `position=BANNER` |
| 去重 | 归因分支的键改为**按人**：`U{userId} × BANNER × - × campaign × asset × type` ⇒ 旧结论「换 deviceId 即绕开 60s 窗口」不再成立。设备凭据口（`/internal/v1/…`）走 4 参重载，逐字保留旧键格式（键格式一变会让窗口内在途键失效，等于放开一次重复上报） |
| 一列两义 | `MarketingController#adEvent` 不再写 `device_id="MP-U"+userId`，改传 `deviceId=null` ⇒ 与批次 S/V439 的口径一致（小程序流量不伪装成柜机号）；`device_id` 为空时跳过设备范围校验（没有柜可校） |
| 死口 | `AdPlayEventDeduplicator` 的 4 参 `tryAcquire/release` 与私有 `dedupKey(String,…)` 删除：MA-150 后生产无调用方，留着就是「谁都能再走一遍不带人的去重」的诱惑。`AdPlayEventDeduplicatorTest` 22 处改用 `deviceKey()` 夹具（position/activityId 皆空 ⇒ 仍走旧格式），钉「旧格式没因改口而漂移」 |
| 测试 | `AdCampaignServiceTest` 新增 5 例：写 user_id+position 且保留 deviceId、同人换柜机只记 1 行、不同人各记、device_id 为空仍落库且不伪装、4 参重载保持旧语义。合计该类 25 例、去重类 6 例全绿 |
| 活栈复验 | dev 镜像重烤到批次 U 后实测：同一消费者用**两个不同柜机号**各报一次 ad-play ⇒ 库里只新增 **1 行** `BANNER / user=10001 / device=500909625160`（改前会是 2 行且无 user_id/position）；未登录报 ad-play → 401。探针 `.tmp/ma150-live-check-1104.mjs` |
| dev 演示数据 | 新增常驻投放「柜机位打点验证（dev 常驻）」（campaign 3，RUNNING/ALL/CABINET_SCREEN + item asset 4）。原因：campaign 1 的 `ad_campaign_device` 是空的，SPECIFIC 范围会把事件**静默丢弃**，不新建就验不到归因。**与 activity 11 一样是有意保留的演示数据，别当残留删** |
| 门禁 | `permission-matrix-unclassified-writes.json` 里 ad-play 条目 `unverified-write → self-service`，reason 重写为「归因已落 + 残余是刷量倍率」；条目总数 37 不变（上限 37），矩阵计数 630/599/196 不变 |

**IDOR 轴第一轮**（13 条带路径 id 的 self-service 写端点）：12 条服务层确有归属闸，但只有 1 条有「非本人必须失败」的用例 ⇒ 登记 MA-154。
两点要留着别忘：① 「记录不存在/锁忙」的用例**不等价于**归属用例，前者换 id 也会失败但原因不同；② `ad-play` 的 `{deviceId}` 与调用者无归属关系是**有意**的（柜机不是用户所有），要不要收成「近期开过这台柜」是产品决定，本批不动。
另记一条取证卫生：子代理第一轮读到的部分行号是我并发修改前的版本（它自己在报告开头标注了这点）⇒ 它的结论我逐条回读当前工作树复核后才入台账。

### 批次 V｜MA-158 报修频控按档①落地（2026-11-04，用户：「好的」= 授权我推荐的档①）

台账本轮唯一由我这条线留下的 open（MA-158）收口 ⇒ 该行转 fixed。**注意**：说「open 归零」前必须现算——同一时段并发会话在 R18 线上另开了 MA-157/MA-159（状态写作 `**open**` 加粗，用 `^open` 粗匹配会漏判），那两条不由本批判定。

| 面 | 落点 |
|----|------|
| 后端 | `ApiRateLimitService.assertFaultReportAllowed(userId)`（新动作常量 `fault_report`）复用既有小时窗口与 `enabled` 总开关；`DeviceFaultReportService:109` 在**抢 (user,device) 锁之前**调用 ⇒ 被拒的重复上报不占锁、不落行（告警层另有 `DEVICE_FAULT:{deviceId}` + OPEN/PROCESSING 去重，见 MA-158 行的订正） |
| 配置 | `RateLimitProperties` 新增 `maxFaultReportsPerHour`（默认 **10**，非正数回落默认，与其他五档同形）；`application.yml` 落 `max-fault-reports-per-hour: ${RATE_LIMIT_FAULT_REPORTS_PER_HOUR:10}` ⇒ 线上可调、可整开关掉 |
| 维度取舍 | **没有**做设备维度计数器（否掉我自己在台账里写的 `(userId, deviceId)` 候选）：同一台真坏的柜机会有多名消费者各报一次，按设备共用计数器会把后来者误拦。这条理由写进 `RateLimitProperties` 类注释，防后来人「顺手对齐开门的双计数」 |
| 契约 | 无形状改动：429 走既有 `ResponseStatusException`，全仓控制器**没有任何一处**用 springdoc 标注过 429 ⇒ 不需 regen（预检 `openapi-regen` 亦判无形状差） |
| 测试 | `ApiRateLimitServiceTest` 7→9（键名钉 `aicabinet:rate:fault_report:{userId}`、超限 429 且不回写计数）；`DeviceFaultReportConcurrencyTest` 1→3（超限 ⇒ 429 且 never tryLock / never save / never 推告警；正向对照 ⇒ 未超限照常落单并释放锁，同时让「闸被删掉」因未消费桩 + verify 立刻红）；`RateLimitPropertiesBindingTest` 四向补新键。定向跑 9+3+4+3 全绿 |
| 连带改动 | record 多一个组件会连坐构造点：本次改 9 处 `new RateLimitProperties(...)`（3 个测试类 + 绑定测试的钳位用例） |
| 证据边界 | 档②「同一未结案工单幂等合并」**已复核撤下**（不需要：重复告警本就被 `OpsExceptionService` 的 OPEN/PROCESSING 去重挡住，行级合并只省一张无读面表的行数）；`/fault-report` 的**归属**面本来就正确，本批没动。**活栈复验走了隔离栈**（2026-11-06）：干净 worktree（HEAD）构建 jar + 临时 PG/Redis + 18100 端口，**9/9 通过**——报修前 10 次 200、第 11 次 429、只落 10 行工单、告警只加 1 条（顺带实测坐实了告警层的柜机去重），同轮复验批次 T 弹窗位落库与批次 U 按人去重/未登录 401；共享 dev 容器**仍未升级**（重建会把并发会话在制品整棵烤进去），升级属「部署」不属验证 |

### MA-160 组合腿重复扣（R17 批 3 收口，P1，锚 `d7b37278`）

- **怎么判死的（不是推测）**：批 2 补扣链腿已在 E2E 造出「冲抵 300 → PENDING」这个真实前置态；而补缴换渠道
  是**已上线入口**——consumer-mp 结算页有支付方式选择器并真传值（`clients/consumer-mp/src/pages/order-detail/order-detail.vue:820-824`
  → `POST /api/v2/orders/{id}/pay` body.channel，`OrderController.java:77-85`）。前端给了入口＝产品已承诺该码可用，
  后端不认它就是缺陷。不传 channel 的自动决策腿同样命中（`OrderPaymentService.java:171` 先试免密）。
- **口径分叉的事实**（行号为修复锚 `d7b37278` 之后，复核请优先按符号 grep）：余额腿 `applyBalanceCharge:466`
  按「应付 − `netCompletedCents`」扣；渠道腿 `chargeWithSelectedChannel:231`（显式）与 `submitChannelCharge:305`（流水）
  都按「应付全额」。而 `PaymentOperationMapper.java:117-120` 自己写着
  漏算冲抵行的后果就是「按全额重复扣」，`UnpaidOrderService.java:381-383` 注释亦称「补扣只收差额」
  ⇒ 判为实现与既有拍板不一致，不是「补缴即重新全额收」的商业决策。
- **修**：新增单源原语 `OrderPaymentService.remainingChargeCents(order)`，三条腿共用；差额 ≤0 不再向渠道发起扣款；
  `recordPayScoreOrder` 痕迹行改记**实扣差额**（否则 payscore_order 比微信账单虚高）。
- **刻意保留不对齐的一腿**：`tryCompleteWeChatPayScore` 仍按全额完结支付分订单——免密会话开门时
  `ConsumerPreauthService.freezeForOpen` 的 `passwordFreeReady` 早退、根本不冻钱包 ⇒ 净入账恒 0，全额即差额。
  理由已写进该方法 javadoc，后来者勿「顺手对齐」。
- **测试**：`OrderPaymentChargeInvariantTest` 4→6 例（组合腿 + 差额=0 边界）。组合腿用例修前必红
  （`expected: <40> but was: <100>`），修后 6/0；trade-service 全量 2762/0。
- **原记「未闭合：MA-161…拆分退款需另拍板」已过期**（2026-11-06 对账订正）：MA-161 A1+A2 均已落地——按渠道实扣额截断、
  其余退钱包，且拆腿单的幂等键按毛额派生防重试换键双退。判据见 MA-161 行（`8382d814`，已随 `129dceaa` 进主线并推
  `origin/dev`）。本批 MA-160 自身结论不受影响。

| MA-167 | P2 | fixed | 运营台调账审批 tab（MA-166 修复的 UI 面） | **tab 恒空**：前端 filter 读 `inbox.tasks`，ApprovalInboxDto 实际键=`pendingTasks`（本地断言 shape 拍脑袋，TS 拦不住）⇒ 有待办也显示暂无数据；Chrome DevTools 走查实测抓到（角标 3 vs tab 空）。修复=键名对齐（04e68d7a） | ZCode UI 走查 R10 / 2026-11-07 | 浏览器实测（inbox fetch 对比） |
| MA-166 | P2 | fixed | **已修（afcf3d83）：POST /merchant-withdraws/wallet-adjustments/{bizId}/review（复用 completeApproved/Rejected）+ 运营台提现页「调账审批」tab（inbox 过滤 PENDING+通过/驳回）；活栈回归：调账建实例→运营审→财务审→APPROVED 全绿；驳回=留痕不自动冲回（提示人工评估）** | 大额调账审批（MERCHANT_WALLET_ADJUST） | **审批实例无产品内审批入口=永久死待办**：调账 ≥¥500 触发 start() 建实例+approval_task+站内信+inbox 红点，但全栈无审批动作路径（`merchant-withdraws/{id}/review` 只查提现单表→400；OpsApprovalInbox 把该 bizType 跳转 /merchant-withdraw 页，该页无调账实例卡片/按钮；无业务回调）⇒ 实例永久 PENDING、待办清不掉；调账资金本身已即时生效（事后留痕语义），审批纯属形式但永久挂起 | ZCode UAT R9 / 2026-11-07 | R9-E 新增审批流端到端测试（E5a 全入口 400+前端 grep） |
| MA-165 | P1 | fixed | **已修（afcf3d83）：UpsertMerchantRequest/MerchantDto 补 legalPerson+businessLicenseUrl（不传不清空）+ MerchantSplitsView 表单两字段 + shared-types；活栈回归：无资质拒→API 写入→DB 落库→提现过闸 PAID 全绿** | 商户提现链 | **资质前置字段全栈无写入路径=提现功能死锁**：`WithdrawEligibilityService` 要求 `legal_person`+`business_license_url` 非空才允许发起提现，但两字段无任何合法写入途径（管理端 `UpsertMerchantRequest` 不暴露、商户门户无表单、后端无 setter 调用）⇒ 第一个真实商户提现必被「资质不完整」拦截且无法自救；须补管理端/门户资质编辑面或放宽前置 | ZCode UAT R9 / 2026-11-07 | R9-D 审批遍历（D4b 被拦+全仓 grep 无写入方） |
| MA-164 | P1 | fixed | **已修（b010ed13 修复 AI 早于 R9 报告 11 分钟合入主线，UAT 镜像陈旧致误报 open）+ 2026-11-07 UAT 镜像重建后活栈复验：reconciliation SUCCESS（匹配 1 笔 MATCHED）+ 审计 operator=0**；教训=up -d 单 -f 丢 uat override 连回主库、镜像 15:28 vs 修复 15:39 差 11 分钟 | reconciliation 每日对账 job | **定时上下文写审计崩 500**：`runDailyReconciliation` 无操作者，写 `admin_audit_log`(RECONCILIATION_RUN) 时 operator_id=NULL 撞 NOT NULL → 整个对账事务回滚，**每日 01:30 对账必失败**（UAT 实测：diffCents=0 对账算平仍崩，`scheduled_task.last_result=FAILED`；上线即每日红） | ZCode UAT R9 / 2026-11-07 | .tmp 调度 sweep（scheduled_task.last_message 全栈报错） |


### MA-163 Hikari 连接池只读状态污染（间歇性写失败，P2）
- 级别/状态：P2 / open
- 现象：UAT 空库实测，app 写操作随机报 `cannot execute INSERT in a read-only transaction`（SQLSTATE 25006）；同一时刻 psql 新连接写成功；`default_transaction_read_only=off`、库/角色级无覆盖、postgres 容器零重启。
- 时间窗：21:05-21:37（用户三次开门失败、consent 写失败）、22:07-22:19（购物失败）；两次 `force-recreate trade-service` 后立即恢复，写探针 3/3 绿。
- 定位方向：①全仓 486 处 `@Transactional(readOnly = true)`——Spring 的 DataSourceUtils 会调 `Connection.setReadOnly(true)`，归还时 Hikari 理应复位（resetBits 含 READ_ONLY），但若某条路径绕过（如事务模板外手动借还、或 MyBatis-Spring 与 Hikari 版本组合的复位缺口）即污染；②窗口与 Testcontainers 并行全量测试时间重合，需排除压测串扰。
- 修法方向：Hikari 显式 `connection-init-sql: SET default_transaction_read_only=off`（每连接借出即复位，兜底任何污染源）+ 复现用例（并发 readOnly 读 + 写穿插，断言写永不 25006）。
- 实测证据：`.tmp` 心跳/探针脚本与 trade 日志 21:05-21:37、22:07-22:19 段。

---

### R12 审计批次（2026-11-11，基线 `3ed314bf`）

| ID | 级 | 状态 | 端/页面 | 一句话 | 发现人/日期 | 关联 |
|----|----|------|---------|--------|-------------|------|
| MA-168 | P1 | fixed | 门禁 `check-seq-success-path-guard` | 只扫 `clients/admin-vue/src`，merchant-mp（≈20 文件）/consumer-mp（≈8 文件）同型 seq 守卫无门禁保护；本轮手动复核发现 jiangyi-capture.vue 缺守卫（MA-173）恰证盲区 | 会话内审计 R12 / 2026-11-11 | 修复：`TARGET_DIRS` 扩至三端；`--self-test` 三态验证通过（红 1/绿 0/注释陷阱 0/同行await红 1） |
| MA-169 | P2 | fixed | merchant-mp `device-detail.vue` saveSettings + `MerchantDevicePortalService` | opsRemark 双端缺陷：前端 `|| undefined` 丢键 + 后端 `if(request.opsRemark()!=null)` guard + `updateById` NOT_NULL 跳 null ⇒ 运维备注永不可清 | 会话内审计 R12 / 2026-11-11 | R4-E5 家族 + M01 家族；修复：前端 `?? undefined` + 后端 `lambdaUpdate().set(opsRemark,null)` 显式清列；21 后端测试全过 |
| MA-170 | P2 | fixed | admin-vue `SkuListView.vue` saveSku + `OpsCatalogAdminService` | operationScope `|| undefined` 丢键 + `trimToNull`→null→`updateById` 跳 ⇒ 经营归属永不可清（空=未分类是合法值） | 会话内审计 R12 / 2026-11-11 | R4-E5 家族 + M01 家族；修复：前端 `?? undefined` + 后端 `clearExplicitlyBlankColumns` 补 operationScope |
| MA-171 | P2 | fixed | admin-vue `VisionMappingView.vue` saveMapping + `AdminJiangyiController` | textName `|| undefined` 丢键 + `blankToNull`→null→`upsert` update 跳 ⇒ 映射文本名永不可清 | 会话内审计 R12 / 2026-11-11 | R4-E5 家族 + M01 家族；修复：前端 `?? undefined` + 后端 `upsert` update 分支后 `lambdaUpdate().set(textName,null)` 显式清列 |
| MA-172 | P2 | fixed | 后端系统性 + admin-vue `useDeviceAsset.ts`/`MerchantSplitsView.vue` | M01 家族 75+ 处：`setX(blankToNull/trimToNull)`+`save/updateById` ⇒ UPDATE 路径可清空字段永不可清；前端 `|| null` 进一步丢键 | 会话内审计 R12 / 2026-11-11 | R11 B-N1 只修 1 处，漏 75 处；本轮修复 admin-vue 前端 `|| null`→`?? null`（useDeviceAsset 6 字段 + MerchantSplitsView 3 字段），后端 3 处显式清列（MA-169/170/171），`check:mybatis-null-clear` 门禁通过 |
| MA-173 | P3 | fixed | merchant-mp `jiangyi-capture.vue` loadState | `loadState()` 无 seq 守卫；`scan()`/`onLoad` 均调它，连续扫两个不同条码 → 第一个迟到响应覆盖第二个状态 | 会话内审计 R12 / 2026-11-11 | MA-168 门禁盲区实证；修复：`stateLoadSeq` 递增序号 + `requestedCode` 快照，只有最新请求才写入 |
| MA-174 | P2 | fixed | admin-vue 系统性：6 视图 `|| null` UPDATE 表单 | R12 修了 `useDeviceAsset.ts`+`MerchantSplitsView.vue` 但漏 6 处：ScheduledTaskView/ApprovalConfigView/ProfileView/WarehouseMonthlyCloseSheetsView/CouponsView/AdCampaignsView 的 PUT/PATCH 表单 `|| null` + 后端 M01 ⇒ 可清空字段永不可清 | 会话内审计 R13 / 2026-11-11 | R4-E5 家族在 `|| null` 变体上的系统性扩散；修复：前端 5 处 `?? null` + 后端 5 处 `lambdaUpdate().set(null)` 显式清列；CouponService 已有 `writeNullableColumns`，`activityId` 豁免 |
| MA-175 | P3 | fixed | trade-service `MachinePayeeBillService` | `settle()`/`saveConfig()` 缺 `@Transactional` + 无 `findByIdForUpdate`/分布式锁 ⇒ 并发结算同一账单审计双写、并发保存同一设备配置丢失更新 | 会话内审计 R16 / 2026-11-11 | 机具点位账单层；**已修 51a75d3e**（@Transactional+FOR UPDATE 行锁+settle 幂等闸+3 钉测）——R23-C/MA-226 抓出台账状态漂移后汇审订正 |
| MA-176 | P2 | fixed | trade-service `InventoryLotService.doAddRestock` | R18-2 同族残留：既有批次路径仍「读→算→绝对 save」（`setQuantity(get+delta)`→save），分布式锁失效窗口内后写者把并发扣减覆盖回旧值（账面虚高）；全部调用点虽在 `runWithDeviceLotLock` 内，但 P-1 既定标准=原子 UPDATE 免锁免疫 | R23-A / 2026-11-15 | 修：`doAddRestock` 已有批次改走 `increaseQuantityAtomic(lotId, delta)` + `updateStatusAndSlotById(lotId, resolveLotStatus(lot), null)`（照抄同文件 `doRestoreToBatch` 的 R18-2 配方）；slot 传 null 保持原值、status 仍无条件重算（与修前 save 行为一致）。新建批次仍一次 INSERT 写入 quantity。新增 `InventoryLotRestockAtomicityTest` 3 例（已有批次必须原子累加且 `save` 零调用 / 新建仍 INSERT / 传 delta=7 而非绝对量 17）。相关 20 例含 `InventoryConsistencyR18IT`、`InventoryDeductAtomicityIT` 真库 IT 全绿。三态负向：退回绝对 `save` ⇒ 2 红，还原 md5 逐字节一致 | 修复：b20435c3 |
| MA-177 | P3 | fixed | trade-service V24 `device_sku_lot` | 无 (device_id,sku_id,batch_no) 唯一键（V24:24 只建普通索引），R18-4 upsert 只收口聚合表 ⇒ 并发建档可产生重复批次行 + `syncAggregateInventory` 首建竞态 DKE | R23-A / 2026-11-15 | 修：`V483__uq_lot_device_sku_batch.sql` 建 `uq_lot_device_sku_batch(device_id,sku_id,batch_no)`。拍板前置核查：dev 库 `GROUP BY ... HAVING count(*)>1` 实测 **0 行**（全表 13 行）⇒ 无需清理直接建键；batch_no 允许 NULL 时 PG 唯一索引视 NULL 互异，不影响无批次号历史行。迁移三门禁 OK | 修复：dac8776f |
| MA-178 | P2 | fixed | trade-service `ConsumerPreauthService` | 预授权第二来源 `device.deposit_cents` 的**「无业务上界」半条**：`Math.min(Integer.MAX_VALUE,…)` 不在 `CommissionParamBounds` 族、写侧仅钳负（OpsDeviceAdminService:607-609）⇒ 可写荒谬押金并冻结消费者余额；另半条「0=关闭是否压倒设备押金」拆至 MA-294（P3 待拍板） | R23-A / 2026-11-15（2026-11-15 合并轮拆分并上调 P2） | 修：`CommissionParamBounds.requirePreauthCents`（与全局 `checkout.preauth_cents` 共用 `PREAUTH_CENTS_CEILING`=¥1万），写侧 `OpsDeviceAdminService` 超界 400、读侧 `ConsumerPreauthService` 超界存量 warn 后回落配置默认（不再 `Math.min(Integer.MAX_VALUE,…)`）。单测：`CommissionParamBoundsTest` +1（0/上界/超界/负/null）、新建 `ConsumerPreauthServiceTest` 3 例（正常采用/超界回落/恰在上界）。三态负向：读侧退回 `Math.min(Integer.MAX_VALUE,…)` ⇒ 超界用例红 | 修复：fde5a9c5 |
| MA-179 | P3 | fixed | trade-service `SystemConfigService` | `platform.fund.plan.buffer_yuan`/`recon.tolerance_yuan`（:202/:204）不在 FUND_GUARDED_KEYS/FUND_KEY_CEILINGS；经 8c4e7981 换 YuanFen 后超两位小数配置从静默取整变为备付/核对任务抛错 | R23-A / 2026-11-15 | 修：新增 `SystemConfigService.FUND_YUAN_KEYS`（buffer_yuan 天花板 ¥10 万 / tolerance_yuan ¥1 万，单位分）——两键是**元单位**（可 ≤2 位小数），不能进 FUND_GUARDED_KEYS（Long.parseLong 整数校验会 400 掉合法小数）；`validateFundKeyValue` 加元键分支：形态 `\d+(\.\d{1,2})?` + 换算分后 ≤ 天花板。读侧 YuanFen.toCents 既有 | 修复：dac8776f |
| MA-200 | P3 | fixed | scripts `check-menu-permissions`/`check-frontend-perm-codes` + V421 | `ops:recognition-demo:view` 豁免空转（页面已删 c498c653、menu.ts 零引用）且 V421:24「去留属 R8 待拍板」漂移出两份拍板台账（拍板项丢失） | R23-B / 2026-11-15 | 修（拍板执行）：识别演示页已随 c498c653 删除、全仓零引用 ⇒ 两条门禁的 V138 ALLOWLIST 空转豁免删除（menu 豁免 1→0、frontend 同步清空）；**V482** 把 `ops:recognition-demo:view` 置 RETIRED（与 V421 同口径：授权行留痕、ACTIVE 读面收窄）；R8 漂移的拍板项回填 `PENDING_DECISIONS_R23` 第 ⑬ 条。两门禁实跑 OK、迁移三门禁 OK | 修复：fea2c0e7 |
| MA-201 | P3 | fixed | scripts `check-feature-flags.mjs` | R2 消费者判据 `otherJava.some(t=>t.includes(...))` 用未剥注释/字符串的裸匹配（潜在死开关假绿形态；探针实测当前 0 单文件键，无现行假绿） | R23-B / 2026-11-15 | 修：R2 消费者判定抽 lib——`maskCommentsOnly`（等长空格**只剥注释、留字符串字面量**：`@Value`/`map.put` 是真实消费者，全剥会造成反假绿）+ `findConsumerlessFlags` 纯函数；main 门禁三份文本先剥注释再判定。sibling 夹具 +5（注释提到不算 / 字面量算 / 限定名算 / scs 裸常量名算 / deprecated 跳过）⇒ 9 项全过。当前 0 假绿（判定后 consumerless 不变），判据为未来防线 | 修复：fea2c0e7 |
| MA-224 | P2 | fixed | admin-vue `views/system/OrgSitesView.vue` + trade `SiteContractService` | 站点合同日期清空失效：前端 `startDate/endDate \|\| null` 吞空串（:1164-1165）+ 后端已加载实体 set null → `updateById` 跳 null（:118-121/:128）+ status 按 null 重算 ACTIVE 与旧日期分叉；M01 清列家族新点位 | R23-C / 2026-11-15 | 修：更新合同时 `updateById` 之外补 `update(null, Wrappers.<SiteContract>lambdaUpdate().set(可空列, request值))`，显式写 null（MyBatis-Plus 全仓无 FieldStrategy）。**前端 `startDate || null` 本身正确、未改**——问题在后端跳 null。`status` 仍按请求 endDate 重算，与清列后的 DB 一致。单测 `SiteContractServiceTest` +1（验 `update(isNull(), any())` + status=ACTIVE）；按既有范式注册 `SiteContract` 的 lambda 缓存。三态负向：删清列 wrapper ⇒ 该用例红 | 修复：fde5a9c5 |
| MA-225 | P3 | fixed | admin-vue `DeviceJiangyiCapture/Restock` 两面板 | 轮询无代际守卫（MA-173 同族 admin 侧复发，跨端单边）：迟到响应覆盖新 sessionId/historyNo，终态命中还会停掉新单轮询 | R23-C / 2026-11-15 | 修：`DeviceJiangyiCapturePanel` / `DeviceJiangyiRestockPanel` 轮询加**代际守卫**（MA-173 admin 侧同族）——stopPoll/startCapture/doSubmit 各自递增 pollGeneration；响应回来先验 `gen!==pollGeneration`（RestockPanel 另验 historyNo 未变）否则丢弃，迟到响应不得覆盖新 sessionId/historyNo、不得误停新单轮询。admin 产物随批 14 重建提交 | 修复：56c9072d |
| MA-226 | P3 | fixed | docs/module-audit/ISSUES.md | MA-175 台账状态漂移：代码已修（51a75d3e）台账仍 open——台账「状态字段」漂移新形态 | R23-C / 2026-11-15 | 已随 R23 汇审同批修正 MA-175 行（本条即登记即销）；**关联 C38c** |
| MA-260 | P2 | fixed | trade-service 定时任务 | XXL 逃生门模式缺兜底：**仅 `platform-fund-daily` / `device-rental-daily` 两个托管 key 无 `@Scheduled` 回退**（资金日检告警+欠租锁柜静默停摆）；trade 其余 41 处注解在原位，全 38 key 无回退的说法已订正（2026-11-15 合并轮复核：真实注解 43 处/37 文件）；无门禁覆盖此缺口；时区侧 12 cron 实测零漂移 | R23-D / 2026-11-15（合并轮订正）（≡ R23X-02） | **用户拍板不实现**（2026-11-15 批 14）：`platform-fund-daily` / `device-rental-daily` 已在 `XxlJobManagedTasks.KEYS`（:66-67）+ `ScheduleZones.MAX_SILENCE_BY_TASK`（26h）+ `ScheduledTaskStaleMonitor`→`OpsAlertDispatcher` 告警链 ⇒ 停摆可见；拍板项 ①（补 `@Scheduled` 双保险）落选——双调度器带来双跑去重复杂度。**2026-11-16 用户改判：开发期可改 ⇒ 已补两处 `@Scheduled` 回退（08:10/08:20，zone 同全局；XXL=true 时 `tryBegin` 让位，不双跑），钉测 `ManagedFundTaskScheduledFallbackTest`；staging 模板钉 `XXL_JOB_ENABLED=false`。此前 wontfix 结论作废。** | 证据：dac8776f 批 14；2026-11-16 修复见本批 |
| MA-261 | P3 | fixed | docs `SCHEDULED_TASK_MANAGEMENT` | 台账数字漂移第 4 次：§五:267 仍「运营台 32 行=31 托管+1 看护」，实测 44 注册/38 XXL 托管/44 @Scheduled | R23-D / 2026-11-15 | 修：§五回填实测口径——trade 侧 `@Scheduled` 44 处 / **38 个 XXL 托管 key**（XxlJobManagedTasks）+ Spring 常驻看护；并加「数字以实测为准，禁止凭记忆改」注记（台账数字漂移第 4 次后的根因约束） | 证据：dac8776f 批 14 |
| MA-262 | P1 | fixed | trade-service `MerchantWithdrawService`/`LineWithdrawService`/`WalletEngine` | 打款失败已解冻后「取消」再解冻：FAILED 不区分是否已释放，`releaseFrozen` 无 ref 幂等；另一在途单冻结额被吃掉后其打款成功回滚（钱出账、余额未扣） | R23 合并轮 C01（R23Q-01） | 亲验 :728-732/:465-477、WalletEngine:323-336、V379:87；修法：解冻 ref 幂等 | 修复：3f9fb891 + 9d3245dd（汇聚点判据：`releaseFrozen` 按 `held = |FREEZE|-|RELEASE|-|PAID|-|FEE|` 幂等空转/夹取，`consumeFrozenSplit` 加 ref 级 412 闸防吃他单冻结；无流水退回账户级旧口径。首版按 `-Σamount` 合并算错——真库 ref=1（FREEZE -1000/PAID -994/FEE -6，frozen 终为 0）会算成仍占用 2000，已由 9d3245dd 改正并加例钉住；7 例单测 + 负向 4 红/1 红两态；真库核对 held 全 0、over_released_refs=0 ⇒ 存量无多发） |
| MA-263 | P1 | fixed | trade-service `JiangyiOrderVideoService` + `AdminJiangyiController` | `playUrls(id)` 无对象级授权：方法不含 operatorId，任一持 `ops:device:video`（role 2）可遍历 id 取任意柜机预签名录像 | C02（R23Q-02） | 亲验 :194-200 / :128-133；V339 授 role 2；修法：requireDeviceAccess；**同族 AU-062**（列表侧回原始实体含对象键，`AUDIT_LEDGER_2026-10-13.md`，待 DC-11 拍板）——修时必须一并定 DC-11，只补 requireDeviceAccess 会留下列表侧 | 修复：d8e9b0c5（R23 修复批 1，`OpsDeviceScopeInterceptor` + 方法内闸） |
| MA-264 | P1 | fixed | trade-service `OpsDevicePricingService` | 改价/重置**全文件无设备范围**（三个入口都缺，含读面）：`listPricing` 可跨商户列举别家柜机 SKU 价，`updatePricing` 可改范围外商户价，`resetPricing` 可清空覆盖价；`ops:pricing:edit` 授 role 2（V350） | C03（R23Q-03） | 亲验 **:75 读 / :101 写 / :196 重置**（原写 :57-63 是构造器，2026-11-15 已订正）；对照 OpsDeviceAdminService:511-514 有 requireDeviceAccess；**同族 MA-068** | 修复：d8e9b0c5（R23 修复批 1，`OpsDeviceScopeInterceptor` + 方法内闸） |
| MA-265 | P1 | fixed | trade-service `DeviceHttpCredentialController/Service` | 设备 HTTP 凭据签发/吊销无设备范围，响应回明文 secret ⇒ 可冒充任意设备调内部端点 | C04（R23Q-04） | 亲验 **Controller:47-53 签发 / :66-70 吊销**（原写 :46-53 是 `record IssuedCredential`，已订正）、Service:54-58；V118:21 授 operator；**同族 MA-068** | 修复：d8e9b0c5（R23 修复批 1，`OpsDeviceScopeInterceptor` + 方法内闸） |
| MA-266 | P1 | fixed | trade-service `FundBillService` + `OpsGapFeaturesController` | 日毛利锁固化只要求 `ops:finance:view`；零范围 `sumScoped` 返回 0；`@TableId=bizDate` upsert 覆盖全局日行 | C05（R23Q-05） | 亲验 :409-442 / :565-575；V118 授 finance | 修复：d8e9b0c5（R23 修复批 1，`OpsDeviceScopeInterceptor` + 方法内闸） |
| MA-267 | P1 | fixed | scripts `check-write-endpoint-attribution.mjs` | 方法声明解析盲区：返回类型含限定名（`ApiResponse<com.x.Y>`）缺 `.`、注解与签名同行只从下一行扫 ⇒ 477 注解只解析 455，漏 22 端点/9 文件；基线 `totalEndpoints=455` 与坏解析器输出逐字相等（自证陷阱） | C06（R23X-01） | 亲验：独立计数 477/98 控制器；AdminJiangyi 21 vs 27；修法：补 `.` + 同行扫描 + 重种 477 | 修复：dc6fa1df（`declNameOf` 抹注解后取 `(` 前末标识符，窗口 12 行且从注解本行起扫，`findMethod` 同源；**新增「写注解数==解析端点数」不变量**——不再靠解析器自种的基线自证；重种 477/255/222，maxUnattributed 215→222 属纠偏；夹具 34 项含合成三形态+全仓对账，三态负向各红一次）；同批修 openapi 重生成门禁同族盲区（OpsException 11 端点返回类型不进签名）⇒ **MA-297** 记录新暴露的 7 个无审计端点 |
| MA-268 | P2 | fixed | trade-service `WarehouseMonthlyCloseService` | 月结期初盘点取 `prevLabel`，与同文件「本期期初在 periodLabel」矛盾；仅上期未关账（`prevFromSheet=false`）时触发 | C07（R23Q-06，原 P1 降） | 修：`flowStocktakeBySku(periodLabel, wh)`（原 `prevLabel`），删掉不再使用的 prevLabel 变量。导入口径是「N 期末盘点填下一账期」⇒ 本期期末在 nextLabel，上期期末（=本期期初）在 periodLabel；取 prevLabel 会拿到上期期初的旧盘点，且仅在上期未关账、走外部流水兜底时触发。新增 `WarehouseMonthlyCloseOpeningLabelTest` 2 例：捕获 lambda wrapper 参数钉住第一次查询用 `202610` 而非 `202609`；端到端（本期 42 / 上期 99 / 下期期末 7）断言 `openingQty=42`。纯单测需 `TableInfoHelper.initTableInfo` 注册 4 个实体、读参数前先 `getSqlSegment()` 填充 paramNameValuePairs。三态负向：改回 prevLabel ⇒ 2 红（`MPGENVAL1=202609` / `expected:<42> but was:<99>`），还原 md5 一致 | 修复：e1911a38 |
| MA-269 | P2 | fixed | trade-service `PaymentService#syncChannelSideRefund` + `BalanceLedgerService#changeTracked` | 微信手工退款同步：去重与 `refunded_cents` 累加跨两事务，同 `refund_id` 并发重投双记；后续合法退款被虚高已退额拒绝 | C08（R23Q-07，原 P1 降） | 亲验 :477-505 / :867-880；**同族 MA-088**（同点位幂等键，已 fixed——MA-088 封顺序重投，本条是并发残余）。修：`change(` 的「先查幂等键」是快速通道，检查与写入不在同一临界区 ⇒ 增加 `changeTracked(…)` 返回 `AppliedChange{operation, applied}`（`applied=false` = 幂等键已存在、本次未扣款），退款同步只在 `applied=true` 时推进单据；`change(` 保留原签名并委托（33 处调用方零改动）。未选「订单行锁包住整段」（违反 `BalanceLedgerService` 的锁序约定：Redis 锁必须在 DB 事务之外）与「新建 claim 表」（要迁移+清理策略，而账本流水本就是永久事实）。门禁 `check-payment-callback-silent-trace` 增 ②b：`syncChannelSideRefund` 方法体内禁用 `balanceLedgerService.change(`、必须 `changeTracked(` + `.applied()`；自测 11→13 变异。单测 35→36、全量 3108；三态负向：闸改 `if (false)` ⇒ 1 Error（新用例）命中、还原 md5 逐字节一致。残留：`applied=false` 与「上次扣款成功后 finalize 前进程死掉」信号不可区分 ⇒ 该窗口重投不补推进（与修前同，归 MA-270 对账面） | 修复：d8c849eb 【2026-11-16 B3 专项关联】refund_flow 记 refundNo+渠道执行方式 ⇒ finalize 半段丢失的单可逐笔回放核对（配合 REFUND_FLOW_VS_ORDER_MISMATCH 巡检）；MA-284 判据保持账本口径不变
| MA-270 | P2 | fixed | trade-service `DataConsistencyService` + 巡检 | 退多收不回算分账；巡检无 `split.gross ≠ netCents` / `PAID+refunded>0` 判据；dev 库实锤 1 笔（1793669053437918137747 多记 293 分） | C09（R23Q-08/09） | 修：`refundOverchargeIfNeeded` 退多收成功后调 `adjustSplitAfterPartialRefund(refreshed, full)`（重读订单拿最新 refunded，回算失败不谎报「没退」）；新增巡检 `REVENUE_SPLIT_REFUND_STALE`（gross 必须 = `max(0,(paid>0?paid:total)-refunded)`，式子照抄 `CommissionBaseCalc.netCents`）。**台账原第 2 项「PAID+refunded>0」并进这一条而非单列**：`refundOrder` 全路径不改状态 ⇒ 该形态是常态，单列会全库假阳性且永远消不掉（状态机不迁移另登记 MA-300）。该类型仅巡检不自动修（回算=冲正商户钱包，与 PAID_GROSS_MISMATCH 同档）。🔴 真库实证：判据精确命中实锤那 1 笔（expected=293 / actual=586），对照组「7 行有退款分账中 6 行自洽」⇒ 不是靠没数据才绿；回算后判据归零，dev 库该行已修（gross 586→293、merchant 586→293，`failure_reason` 留痕）。单测 85→88、全量 3122 | 修复：37b5927a |
| MA-271 | P2 | fixed | mapper `CabinetOrderLineMapper.xml` + `MerchantFinanceService` | 商户月账单退款按订单 `created_at` 分日，跨月退款进不了当月/会改历史月 | C10（R23Q-10） | 修：`selectMerchantBillRefundsByDay` 改按 `COALESCE(refunded_at, created_at)` 过滤+分桶（`refund_time` 是零写入死列）；加 `refunded_cents > 0`（与原 SUM/FILTER 等价，少扫）。新增 `MerchantBillRefundDaySqlIT` 4 例（跨月归退款月/历史月不改写/未退款不列/老数据兜底）。三态负向：退回 `created_at` ⇒ 跨月那 1 例红；IT 真库 4/4 绿。**残留**：同一订单多次部分退款时 `refunded_cents` 是累计值、`refunded_at` 只记最后一次 ⇒ 整笔归最近一个月（修前是整笔归下单月）；精确到笔需退款流水表，当前数据模型没有 | 修复：6a8a21b2 【2026-11-16 B3 专项（95089a90）】退款流水表 refund_flow（V485）落地——逐笔 refunded_at 分日，多次部分退款各自归月；存量聚合回填（BACKFILL_AGGREGATE）归月口径与切换前等价；月账单 SQL 切流水分桶（c1/c2/c3 口径逐字不变）；新一致性判据 REFUND_FLOW_VS_ORDER_MISMATCH 兜漏埋点/双记；RefundFlowServiceTest 4 例 + IT 4 例绿；dev 真栈巡检 0 命中。【2026-11-16 复核：5min 时间窗是缓解不是幂等 ⇒ V490 `refund_flow.idem_key` 真幂等（渠道 `NO:<refundNo>` / 本地 `LOCAL:<orderId>:<method>:<退款后累计已退额>`），5min 查询删除；同单同额第二笔合法退款累计额不同 ⇒ 键不同；RefundFlowServiceTest 7 例（含重放/同额第二笔）绿；dev V490 已应用（列 + partial unique index 在位）；退款流水巡检排除 FAILED 单】
| MA-272 | P2 | fixed | trade-service `MerchantFinanceService` | 月账单流量费读已停用的 `device_data_fee_bill`（默认 false）；日扣实际写 `merchant_fee_ledger`，租金也不计 ⇒ 利润虚高 | C11（R23Q-11） | 修：全量视图改读 `merchant_fee_ledger` 的 DATA 行（`sumAmountByMerchantsAndTypeAndMonth`）——日结批的真实动作是扣钱包+写该台账，而原读的 `device_data_fee_bill` 开关默认关闭 ⇒ 恒 0。**单设备视图维持原数据源**：费用台账只有「商户×日」粒度、无 device 维度，无业务依据前不按销售额分摊（自创口径会让商户对账对不上）⇒ 缺口登记 MA-299。顺带把费用类型字面量收口到 `MerchantFeeLedger.FEE_TYPE_REN/DATA`（与零引用的 `CabinetConstants.FEE_TYPE_*=SITE_RENT/DATA_FEE` 不是同一套）。单测 5→7；三态负向：全量分支退回出账表 ⇒ 1 红 | 修复：4039f98d |
| MA-273 | P2 | fixed | trade-service `SiteRentBillService` | 场地租金出账不看合同 startDate/endDate，未生效/已到期仍出账（对外付款） | C12（R23Q-12） | 修：新增 `isContractEffectiveInMonth`（**null=不限**，与 UI「起租：暂无 / 到期：不限」一致，历史合同没填日期不会因加判据而停付）；手动出账租期外 400 并区分「未起租/已到期」，批量与定时跳过（不掐断整批）。**有交集即整月出账，月内部分覆盖不按天折算**（首月是否折算属商务约定，UI 与旧系统都无折算语义，本条不动金额）。单测 7→11 + 新增 5 条入口级用例（钉「入口真的调判据」，纯静态用例证不了）；三态负向：判据恒 true ⇒ 6 红，还原 md5 逐字节一致 | 修复：ebd0a54b |
| MA-274 | P2 | fixed | trade-service `OrderPaymentService` | `chargeOrder` 在 DB 事务内发渠道 HTTP，同时持会话行锁+库存行锁；Redis 锁 60s 无续租 | C13（R23Q-13） | 修（心跳半）：`runWithOrderPaymentLock` 挂 `LockHeartbeat`（租约 60s / 心跳 20s=租约/3，复用 `renew` 三态），渠道 HTTP 长持锁不再到点被第二实例接管双跑；LOST 记 ERROR 停心跳（双跑风险可见不停活）。**残留（如实）**：渠道 HTTP 仍在 DB 事务内——完全搬出需重构双阶段+渠道结果对账，风险面大；H41 CHARGE_PENDING 痕迹已兜「无痕双扣」，锁续租消除「锁过期双跑」这半；专项批次处理事务外重构。`LockHeartbeatTest` 2 例（周期续租 / LOST 封顶） | 修复：dac8776f 【2026-11-15 批 15 Phase A】实测拓扑后落地：结算主流程本就**无事务包裹**（SettlementOrderFinalizeService 全文件 0 个 @Transactional），旧注解让 chargeOrder 自开事务、把订单行锁横跨渠道 HTTP ⇒ 已去事务化（与 refundOrder 三段式同构：痕迹两腿 REQUIRES_NEW 自提交；其余写自动提交，幂等键兜重放）。支付套件 58/58 含真库 IT；形态钉（两重载无注解 + REQUIRES_NEW）；三态负向 1 红。**Phase B（另行专项）**：①调用方自带事务的补缴路径（collect/collectByUser）HTTP 期间仍持调用方行锁——需把补缴流程同样拆段；②真正的「结算拆三段 + 库存扣减补偿语义」仍属大改，需专门设计评审。【2026-11-16 B1-B1：①已落——`collect/collectByUser` 去 `@Transactional`，prepare(tx1)/渠道 HTTP 事务外/finalize(tx2)；`ChargePlan` 强制余额/渠道腿；余额不足保持整段回滚（拍板 A）；全量 3183/0/0。B1-B2 UNKNOWN reconciler 待实施（拍板 A：痕迹补 attempted_channel+charge_cents）】。【2026-11-16 B1-B2 已落：V491 加 attempted_channel/charge_cents，ChargePendingReconciler（V492 登记）2min 静默查单——SUCCESS 先记 CHARGE 流水再 tx2 收口、FAILED 终结痕迹、UNKNOWN 下一轮 + 15min 告警；旧痕迹无元数据不自动。全量 3196/0/0；真栈弱网 pg_locks 回归仍待跑】
| MA-275 | P2 | fixed | trade-service `PayScoreOrderNotifyService` | 订单态通知读-判-写无锁/无版本，DONE 可被迟到 EXPIRED 覆盖并误记欠款 | C14（R23Q-14） | 修：`handleOrderNotify` 的「setOrderState+updateById」改 `transitionOrderState` 乐观 CAS（`update ... where payscore_order_id=? and order_state=快照态`）；CAS 0 行 ⇒ 重读现值、对现值重放 paid-evidence 判据再试（≤3 次），仍丢 ⇒ 放弃本次投递交渠道重投（宁可少跑分支不可倒退状态）；现值已等于目标态 ⇒ 幂等退出。新增 3 例并发用例（CAS 输给 DONE 丢催缴 / 迟到 DONE 自愈 CAS 回 DONE / 同态重投幂等退出）；顺带暴露 `PayScoreOrderNotifyTest` 顺序依赖假绿（缺 lambda 缓存）并补 `@BeforeEach` 注册。三态负向：退回无条件落库 ⇒ 3 红 | 修复：e6cfefe9 |
| MA-276 | P2 | fixed | trade-service `RevenueSplitService` | `recordSplit` 锁在事务内、提交前 unlock；DKE catch 后同事务重查必 25P02 | C15（R23Q-15） | 修：「事务包住锁」→「锁包住事务」。`recordSplit` 去 `@Transactional`（持锁），经 `self(@Lazy)` 代理进 `doRecordSplitInTx`（**REQUIRES_NEW**——防调用方外层事务把提交点拖后），提交完才 unlock；DKE catch 的同事务重查（PG 必 25P02）改走 `findSplitAfterRace`（REQUIRES_NEW）。注解形态钉 1 例（recordSplit 无注解 / 内层 REQUIRES_NEW / 兜底 REQUIRES_NEW）；32 例既有用例经 mock-self 委托全绿。如实边界：外层事务在 recordSplit 返回后回滚时，分账行/入账流水会留存（creditIfAbsent 幂等键兜住重放 + REVENUE_SPLIT_* 巡检兜底），已在 javadoc 写明。三态负向：复挂 @Transactional ⇒ 形态钉 1 红 | 修复：e6cfefe9 【2026-11-16 批 16 修订：REQUIRES_NEW→REQUIRED】CI 全量 E2E 实锤批 13 回归——结算编排外层事务先建 cabinet_order（未提交）再 recordSplit，REQUIRES_NEW 独立事务看不见未提交订单行 ⇒ FK 必炸（双 E2E 红）。REQUIRED：join 外层保 FK 可见（硬约束）、无外层自开保锁横跨提交；重复防护交唯一键等待+DKE 兜底（findSplitAfterRace REQUIRES_NEW 在此形态下才真正有用）。副产品：fail_reason 256→1024（V484，存量 155 贴脸）+ transition 截断（RSE reason 实测 1218 字符溢出把原始异常掩盖成 409）。四套件 36/36 绿；负向回注 ⇒ 形态钉 1 红。【2026-11-16 复核：补真库验证 `NestedSavepointBehaviorTest`（PG16 + 真 `DataSourceTransactionManager` + mapper 真 INSERT 撞唯一键）2/2 绿——NESTED 内 DKE 回滚后外层事务仍可 SELECT/提交、回滚保留已提交行；`insertSplitNested` 注解形态断言 NESTED。mock-self 单测不再作为唯一证据】
| MA-277 | P2 | fixed | trade-service `DeviceTempPlanService`/`JiangyiDeviceOpsService` | 温控 applyNow / 将邑 closeDoor·reboot 无设备范围（跨商户运维） | C16（R23Q-16） | 静态读；修法：补 requireDeviceAccess；**同族 MA-068 家族**（与 MA-263/264/265 同根，建议加门禁规则一次关类） | 修复：d8e9b0c5（R23 修复批 1，`OpsDeviceScopeInterceptor` + 方法内闸） |
| MA-278 | P2 | fixed | trade-service `OpsFeeBillJob` | 「流量费月结开关」同时门控 `siteRentBillService.autoGenerate`，默认 false ⇒ 场地租金不再自动出账；开关文案只写流量费 | C17（R23Q-23，交叉复核新增） | 修（拍板拆开关）：`feebill.site_rent.auto_generate.enabled`（默认 **true**，租金月结常态运行，租期校验由 MA-273 把关）与 `feebill.auto_generate.enabled`（默认 false，仅流量费，已日扣属对账用途）拆为两键；两键全关才 SKIPPED。新增 `OpsFeeBillJobTest` 3 例 | 修复：dac8776f |
| MA-279 | P2 | fixed | admin-vue `DashboardView.vue` | LOW_STOCK 按钮判据 `actionTargetPath` 指 `/replenishment`（ops:replenishment:list），跳转 `goAction` 指 `/stock-health`（ops:stock-health:list） | C21（R23X-04） | 修：`actionTargetPath` 的 `LOW_STOCK` 从 `/replenishment` 改 `/stock-health`（与 `goAction` 实际跳转同源），`REPLENISHMENT` 保持 `/replenishment`。`check-approval-action-path-nav` 增规则 E：逐 case 比对两个 switch 的路径，抽 `scripts/lib/dashboard-action-path.mjs`、新建 sibling 夹具 8 项、接进命令串、移出 exempt ⇒ 夹具 90/147、豁免 57/69。三态负向：LOW_STOCK 判据改回 `/replenishment` ⇒ 门禁报「判据=/replenishment 跳转=/stock-health」红 | 修复：fde5a9c5 |
| MA-280 | P2 | fixed | scripts `check-mp-scoped-hash.mjs` + ci.yml | 门禁无产物即 SKIP/exit0；CI 在 :750 跑聚合链、mp-weixin 构建在 :847/858 ⇒ 恒零覆盖 | C22（R23X-05） | 真栈实证（CI run 43698709479 / mini-programs job 132764842835）：聚合链 `09:21:12` 输出 `SKIP：未找到产物目录`；而 `09:23:25`/`09:23:37` 两侧 release 构建内嵌的 `check-mp-scoped-hash.mjs dist/build/mp-weixin` 各输出 OK（secrets 已配、构建真跑）⇒ 真实覆盖来自构建内嵌调用，聚合链那条是冗余空跑。修（**不改 ci.yml 顺序**）：无产物且无显式参数时不再 SKIP，改验两个 `build:mp-weixin` 都内嵌带路径的产物级检查（缺一侧即红）；有显式参数却无产物 ⇒ 红；有产物时保持原哈希比对。新增 `MP_SCOPED_HASH_ROOTS` 供夹具复刻干净检出。夹具 9 项接进命令串并移出 exempt ⇒ 覆盖 89/147、豁免 58/69。两处三态负向各 1 红，还原 md5 一致。**残留**：`dist/dev/mp-weixin`（watcher 产物）CI 里不存在、不检查，只有本地能查——属刻意，dev 产物不入库 | 修复：c481a5ad |
| MA-281 | P2 | fixed | jiangyi-gateway `SessionWatchdog` + trade `SessionExpireService` | 70s ≥ 60s 无代码强制；超时置 FAILED，兜账只救 CANCELLED | C23（R23X-06） | 修：新增 common-core `SessionTimeouts`（同源常量 `TRADE_OPENING_EXPIRE_SECONDS=60` / `WATCHDOG_OPEN_TIMEOUT_MS_FLOOR=70s` + 两个装配期断言）。watchdog 构造器低于地板抛、`SessionExpireProperties` 紧凑构造器达到地板抛（60~70s 兜账窗口吃光即拒绝启动）；`defaults()` 兜底 90→60（10s 时代遗留，2026-11-12 拍板后 yml 已是 60，这里没跟上——同批顺带对齐）。watchdog 测试「15s 仍可配」对照用例与新契约冲突 ⇒ 改写为「低于地板装配期拒绝 + 高于地板仍可配」（4→5 例）。契约测试 `SessionTimeoutsContractTest` 6 例；三态负向：地板断言 no-op ⇒ 1 红 | 修复：e6cfefe9 |
| MA-282 | P2 | fixed | scripts 元判据 | 只认 `--self-test`，5 个 `--selftest` 门禁（artifact-pairing/door-cabinet-slot-copy/mp-emoji/mp-touch-target/stocktake-chain）仍在 exempt 67/69 | C24（R23X-07） | 修：元判据 `evaluateFixtureCoverage` 改认两种参数拼法 × 两种可执行入口（`--self-test`/`--selftest` × `selfTest(`/`process.argv.includes(...)`；src 已剥注释）。实跑报出 **7 个**豁免陈旧（比台账记的 5 个多 `check-env-placeholders` / `check-scheduled-task-trybegin`，它们用 `--self-test` + argv 内联块），逐个实跑 `node ... --self?test` 全绿后全部移出 exempt ⇒ 夹具覆盖 80→87、豁免 67→60。**MA-291 同提交**：闭包 `reached.add(name)`→`add(m[1])` 并抽 `extendReachability` 纯函数。wiring.test 15→20 项；两处三态负向各命中一条断言，还原 md5 一致；门禁 OK「197 个 check-*.mjs 全部已接线」 | 修复：b8dd8b59 |
| MA-283 | P2 | fixed | scripts `check-admin-banner-ratchet.mjs` | BASELINE=52 vs `--print` 实测 49，3 个免费名额且只判单向 | C25（R23X-08） | 修：`BASELINE` 52→**实测 49**（`--print` 实测 85 个 .vue / 49 个 el-alert），并补**双向判据**：`total<baseline` 同样红 ⇒ 基线必须始终等于实测，删了横幅就得同步下调（棘轮只降不升，不再留免费名额）。抽纯函数 `bannerRatchetProblem` + 导出 `BASELINE` + `import.meta` 守卫；新建 `check-admin-banner-ratchet.test.mjs`（8 项，含「基线必须恰好等于实测」），接进 `check:admin-banner-ratchet` 命令串并移出 exempt ⇒ 覆盖 88/147、豁免 59/69。三态负向：删低于基线判据 / 基线回 52 各 1 红，还原 md5 一致 | 修复：86aa27b7 |
| MA-284 | P3 | fixed | trade-service 回调 | 回调先占位后入账，失败不释放；充值有 5min 清扫自愈≈35min，退款同步无同频兜底 | C27（R23Q-17 ≡ R23X-03） | 修（退款侧同频兜底）：新增 `alertRefundSyncNotAdvancedOps`（挂 `autoCancelExpired` 清扫腿，与 CHARGE_PENDING 同频）——`findRefundSyncNotAdvanced`（@Select：RECHARGE_REFUND 流水合计 > 订单 refunded_cents）⇒ HIGH 告警「退款同步未推进单据」，只告警不自动修（补推进须逐笔核对渠道结果，与 MA-269 残留边界同档）。充值侧 H13+清扫、支付分腿 REFUND_INITIATED+RefundRetryScheduler 既有；本条补微信手工退款腿 | 修复：dac8776f |
| MA-285 | P3 | fixed | trade-service `DeviceRentalService` | 租机押金登记/扣款无 requireDeviceAccess；当前仅 admin 持 ops:rental:manage（不可利用） | C28（R23Q-18） | 静态读；修法：补闸防扩权 | 修复：d8e9b0c5（R23 修复批 1，`OpsDeviceScopeInterceptor` + 方法内闸） |
| MA-286 | P3 | fixed | trade-service `MerchantDailyIncomeNotifyScheduler` | 月租 `rentCents/daysInMonth` 逐日整数截断，每台每月少收 0~29 分 | C29（R23Q-19） | 修：月租逐日 `rent/daysInMonth` floor 改**余数按日序分摊**——当月第 n 天（n≤余数）收 base+1 分，全月合计恰等于月额，任何一天偏差至多 1 分且方向只多不吞（月中新增设备也不会多收前几日）。`MerchantDailyIncomeNotifySchedulerTest` 期望 422→423（10-15 日 ≤ 余数 18）并写明分摊语义 | 修复：dac8776f |
| MA-287 | P3 | fixed | trade-service `MerchantSettlementBillService` vs `MerchantFinanceService` | 结算单按 split.created_at 归月、月账单按 order.created_at 归月，跨月补缴差一笔 | C30（R23Q-20） | 修（拍板归月同源）：`doRebuildMonth` 窗口改按**订单 created_at** 查订单集合、split 按 orderIds in 取——跨月补缴的 split 归下单月，与商户月账单（selectMerchantBillSalesByDay 按订单 created_at）同源；重建即真相，历史月按新口径重算（deleteStaleRows 兜残留）。注入 CabinetOrderMapper；RebuildTest 三主流程用例补订单桩 | 修复：dac8776f |
| MA-288 | P3 | fixed | jiangyi-gateway `DeviceReportController` | `response != null` 即注销 CLOSE watchdog，accepted=false 也算成功 | C31（R23Q-21） | 修：`forwarded = response != null` → `response != null && response.accepted()`——仅 PROCESSED 才注销 CLOSE watchdog，DUPLICATE/REJECTED 响应不再误注销 300s 兜底（真没送达的会话保留超时兜账） | 修复：dac8776f |
| MA-289 | P3 | fixed | trade-service `RevenueSplitService` | `runWithOrderSplitLock` 把 IllegalStateException 包成 500 而非 409 | C32（R23Q-22） | 修：`runWithOrderSplitLock` 在 `ResponseStatusException` 透传之后、`Exception` 包 500 之前，新增 `IllegalStateException` ⇒ `ResponseStatusException(CONFLICT)`。分账不存在/记录已变更/仅 LEDGER_ONLY 可确认完结 都是可预期的状态竞争，界面应看到 409+原因而非「服务器错误」。单测 `RevenueSplitServiceTest` +1；三态负向：删该 catch ⇒ 断言 409 红 | 修复：fde5a9c5 |
| MA-290 | P3 | fixed | docs `PROJECT_KNOWLEDGE` | 规模数字未回填：379/V385 vs 实测 474/V481（另 controllers 111、门禁 194、check:* 156） | C38a（R23X-13） | 修：规模数字实测回填——Flyway 迁移 379→**476** 个脚本 / 最新 V385→**V483**（批 14 当日实跑 `ls V*`），「回填时点」写明；其余数字（controllers/gates）随后续批次按同一实测口径维护 | 证据：dac8776f 批 14 |
| MA-291 | P3 | fixed | scripts `check-audit-gates-wiring.mjs` | 传递闭包 `reached.add(name)` 应为 `m[1]` ⇒ 规则 4 no-op | C39（R23X-09） | 修：传递闭包 `reached.add(name)` → `reached.add(m[1])`（旧写法把引用者自己再加一遍，被 `pnpm check:xxx` 引用的脚本永远不可达 ⇒ 规则 4 的间接接线判据 no-op）。抽成导出纯函数 `extendReachability`，sibling test 用合成脚本图 `root→mid→leaf` 验传递真的发生；负向注入旧写法 ⇒ 断言「传递闭包没把 leaf 加进 reached」红。与 MA-282 同提交 | 修复：b8dd8b59 |
| MA-292 | P3 | fixed | trade-service `SystemConfigService` | `FUND_KEY_CEILINGS` 4 值不在任何门禁判据内，改成 999999999L 仍绿 | C40（R23X-10） | 修：新门禁 `check-system-config-fund-ceilings`——FUND_KEY_CEILINGS 4 条（键→天花板常量逐字钉死）+ FUND_YUAN_KEYS 2 条 + 元键校验分支 + 「元键不得混进 FUND_GUARDED_KEYS」，换值/删条目/塞未评审键都红；sibling 夹具 5 项（台账原缺陷形态「改成 999999999L」列为负向用例）；接进命令串 | 修复：48bb2cb6 |
| MA-293 | P3 | fixed | scripts `check-admin-artifact-pairing.mjs` | 两处 fail-open：merge-base 失败即 SKIP 绿；mb==head 即 OK | C41（R23X-11） | 修（push 侧）：CI push 事件注入 `github.event.before`（env `ADMIN_PAIR_CI_BEFORE`）⇒ 权威直连范围 `before..HEAD`，引用缺失必红（解两处 fail-open）；范围决策抽 `scripts/lib/admin-pairing-base.mjs` 纯函数 + sibling 夹具 7 项（fail/skip/ok-empty/proceed 三态）。**PR 语义仍留**：PR 事件无 before、检出是 merge commit，维持旧语义待一次含该门禁的 PR run 点验（批 10 复核过 39228287044 当时无此门禁） | 修复：48bb2cb6 【2026-11-15 批 15 Phase B：PR 侧实锤，彻底关闭】开 docs/pr-scope-check 分支提 PR#13 （run 43730244115，mini-programs job 日志）：`[check-admin-artifact-pairing] OK：范围 a4897e92..fb68fbbe 共 3 文件` ⇒ **PR 检出（fetch base ref）下 merge-base 返回真分叉点、mb≠head**，旧语义在 PR 侧本来就正确；「mb==head 恒绿」只发生在 push 检出（checkout 把 origin/dev 指向 HEAD），已由 ADMIN_PAIR_CI_BEFORE 修复。两处 fail-open 至此全部闭合，无需再改 PR 语义。PR#13 为占位分支，取证后关闭不并
| MA-294 | P3 | fixed | trade-service `ConsumerPreauthService` | 「全局 `checkout.preauth_cents=0` 关闭预授权」对配了 `device.deposit_cents` 的柜机不生效（设备分支先返回）——语义分层待拍板：若拍板「0 应压倒一切」则把 `fromDb==0` 判据提到方法最前；否则补配置页互斥文案 | C42（R23X-12 后半） | 修（拍板：0 压倒一切）：全局 `checkout.preauth_cents=0` 判据前移到 `resolvePreauthCents` 最前——「运营关闭预授权」压倒设备押金分支；`ConsumerPreauthServiceTest` +1（全局 0 + 设备押金 50 万 ⇒ 0）。-1（未配置哨兵）语义不变 | 修复：dac8776f |
| MA-295 | P2 | fixed | trade-service `OpsReplenishmentAdminService` / `ReplenishmentService` | 补货路线 / 履约任务 / 到期下架三个分页收下 `operatorId` 后丢弃：`deviceId` 不过数据范围，不传即返回全量（跨商户可枚举） | C43（R23X 修复期新发现） | b1764c72：三个分页 + `#inventory` 全部改集合下推（`pushdownDeviceIds`），旧单值重载删除；同批资费/租机账单、理货台账、在途分页、两个导出面同修；基线 7→5 条 |
| MA-296 | P2 | fixed | trade-service `InTransitService` / `TallyLedgerService` | 领货未上柜分页不接收 `operatorId`；理货台账自拼 SQL 的 WHERE 只有时间窗 + `assignee>0`，不带设备范围 ⇒ 域受限账号看全平台 | C44（R23X 修复期新发现） | b1764c72：`listInTransitPage` 收集合下推；台账补 `t.device_id IN (?,…)`，空集直接空页；负向三态：空集降级成不过滤 ⇒ 单测红 |
| MA-297 | P3 | fixed | trade-service 4 个运营写端点 | C06 修完才看见的审计留痕缺口：`OpsExceptionController` 三个危险动作（`cancel-session:55`/`retry:69`/`manual-resolve:105`）与 `SystemConfigController:96` `alert-test` 探测均无可达业务 `appendLog`；同批新入册的另 3 个（`AccountController` 2 个消费端签约、`DemoDataInternalController:31`）按既有口径不计（消费端 8 端点全 0 归因、内部端点无操作者） | C06 附带（R23X-01 解析面修正后暴露） | 修：四个运营写端点补 `admin_audit_log` 留痕（与异常动作表 recordAction 并行）——cancel-session（含 sessionId）/ retry / manual-resolve（resolutionType）/ SystemConfig alert-test；OpsExceptionController 注入 AdminAuditService，守卫测试同步 | 修复：dac8776f |
| MA-298 | P3 | fixed | trade-service `MerchantInventoryPortalService#listInventory`（`lowStockOnly` 分支）+ 同文件 `#listExpiryAlerts` | `lowStockOnly` 且不传柜号时走 `findLowStockLimit(500)`（**全局**窗口）再在内存 `filter(inDeviceScope)` ⇒ 域受限商户自己的低库存行被别家的行挤出窗口（B13 家族：上限设在过滤之前）；同文件的临期告警 `findByStatusOrderByCreatedAtDesc("OPEN", 500)` 同款（且计数走带范围的方法，数字与列表互相打架） | C43 同族（2026-11-15 补范围时撞见） | 修：范围分支前移到 `lowStockOnly` **之前** ⇒ 直接 `findByIdDeviceIdIn(allowed)`，低库存判据统一留 `SkuStockLevel`（**刻意不用** `findLowStockByDeviceIds`：多收 `'DEPLOYED'` 生命周期 + 自带 LIMIT 500，两处都会改可见行——已写进注释）；`listExpiryAlerts` 改用既有带范围入口 `findByStatusAndDeviceIdInOrderByCreatedAtDesc("OPEN", allowed, 500)`。门禁 `check-workbench-scope-pushdown` 新增该文件判据（分支顺序 + 无范围入口零调用 + 正向锚点），夹具 5→7；单测 11→14、全量 3107；三态负向：`allowed != null && !lowStockOnly` 注入 ⇒ 1 红、还原逐字节一致；报告 §10 | 修复：030fda55 |

| MA-299 | P3 | fixed | trade-service `merchant_fee_ledger` 表 + 月账单单设备视图 | 费用台账粒度是「商户×日×费用类型」、**没有 device_id**，而商户月账单支持按柜机筛选 （`merchant-mp/pages/bills/bills.vue` 的 `deviceIndex`）⇒ 单设备视图的流量费无法从真扣台账归集。MA-272 修「全量视图读停用表」时有意保留单设备读 `device_data_fee_bill`（开关默认关闭 ⇒ 恒 0），没有按销售额分摊（无业务依据，自创口径会让商户对账对不上） | MA-272 修复期发现（2026-11-15） | 修（拍板 ②）：商户账单按柜机筛选时流量费 KPI 显示「**商户级**」而非误导性 0，账单口径行加「流量费为商户级，不按柜机分摊」说明（merchant_fee_ledger 无 device 维度，拒绝按销售额自创分摊口径）。①加列+回填方案留待流量费分摊确有业务需求时再拍 | 修复：56c9072d 【2026-11-16 B4 专项（770a7b8b）】merchant_fee_ledger 加 device 维度（V486；V487/488 修唯一约束——旧约束是独立索引形态，DROP CONSTRAINT no-op 教训入档）；DATA 逐台落行（源头本就逐台计收，零分摊口径）；单设备视图改读 ledger + dataFeeBasis 信号（DEVICE/MERCHANT/NONE）；bills.vue 按 basis 展示；dev 真栈：单设备 777/DEVICE、全量 2011/MERCHANT 实锤
| MA-300 | P3 | fixed | trade-service `OrderPaymentService#refundOrder` | 该方法全路径只写 `refunded_cents` / `refunded_at`，**从不迁移订单状态**；部分退款后订单仍是 `PAID`（dev 库 1793669053437918137747 即如此），而 `PARTIAL_REFUNDED` 只有 `SettlementPartialRefundService` / `DisputeService` 会显式设置 ⇒ 同一件事两套状态口径，`CommissionBaseCalc.COUNTABLE_STATUSES` 里三个状态并存 | MA-270 修复期发现（2026-11-15） | 拍板：**不迁移状态**——`refundOrder` 保持只写 refunded_cents/refunded_at（PAID+refunded 是常态），资金正确性已由净额口径闭环（MA-270 adjustSplit + REVENUE_SPLIT_REFUND_STALE 巡检）；状态迁移会与 SettlementPartialRefundService / DisputeService / BalanceRefundService 等 6 条自带 setStatus 的调用链打架，收益仅 UI。已在 refundOrder 写「勿顺手补状态迁移」注释（dac8776f） | 修复：dac8776f |
| MA-301 | P2 | fixed | `AdminJiangyiController` | activate/deactivate/bind/confirmActivate 无成功路径 admin 审计（token 发放/厂商路由变更） | S9 重扫 2026-11-16 | 控制器补 `AdminAuditService.appendLog`（JIANGYI_DEVICE_*）；AdminJiangyiControllerTest 同步；归因 264→279 |
| MA-302 | P2 | fixed | `OpsRbacService#updateMyProfile` | 运营自助改绑手机/资料无 admin 审计 | S9 重扫 2026-11-16 | 补 `OPS_PROFILE_UPDATE`（只记变更布尔，不落手机/邮箱原文）；OpsRbacServiceGuardTest 的 lambda 列缓存初始化 |
| MA-303 | P2 | fixed | `ProcurementService.persistNewPurchaseOrder` | 采购建单（运营/商户分仓）成功后无审计 | S9 重扫 2026-11-16 | 补 `PURCHASE_ORDER_CREATE`（供应商/仓库/行数） |
| MA-304 | P2 | fixed | `ProcurementService.doCreatePurchaseReturn` | 采购退货扣仓/应付回退无审计 | S9 重扫 2026-11-16 | 补 `PURCHASE_RETURN_CREATE`（采购单/退货额） |
| MA-305 | P2 | fixed | `OpsProcurementController#payPayable` | 供应商应付付款无审计（SupplierPayableService 0 处 appendLog） | S9 重扫 2026-11-16 | 控制器成功路径补 `SUPPLIER_PAYABLE_PAY`；OpsProcurementControllerTest 同步 |
| MA-306 | P2 | fixed | `OpsGapFeaturesController#solidifyMargin` | 财务保证金固化无审计（FundBillService 0 处） | S9 重扫 2026-11-16 | 控制器补 `FINANCE_MARGIN_SOLIDIFY`（bizDate/locked） |
| MA-307 | P2 | fixed | `CompetitiveGapService` phone-verify | 验证记录新增/修改/删除无可追审计 | S9 重扫 2026-11-16 | 补 `PHONE_VERIFY_CREATE/UPDATE/DELETE`（不落手机号原文） |
| MA-308 | P2 | fixed | `MerchantWarehouseStocktakeController` | 盘点完成/完成并过账改库存但无审计 | S9 重扫 2026-11-16 | 控制器补 `WAREHOUSE_STOCKTAKE_COMPLETE(_ADJUST)` |
| MA-309 | P2 | fixed | `MachinePayeeBillService` | 运营手动出账无审计（定时任务无操作者） | S9 重扫 2026-11-16 | 新增 `generateMonthly(operatorId,month)` 补 `MACHINE_PAYEE_BILL_GENERATE`；控制器传操作者 |
| MA-310 | P3 | fixed | trade-service 25 个 P3 写端点 | S9 P3：商户盘点证据/改密/将邑手机采集/争议领取/补货证据/通知绑定、盘点建单改行取消、线路主数据、温度计划、外部导入预览、机器账单配置、SKU 图/运营头像等无成功路径审计 | S9 2026-11-16 | 控制器/服务补 `appendLog`；归因 279→304（477/304/173）；文件见 fix commit |
| MA-311 | P0 | fixed | trade-service `OrderPaymentService#finalizeChargePending` + `payment_operation` 唯一索引 | V239 的**全表**唯一索引 `uk_payment_operation_gateway_trade_no` 与 H41/G1 的「事务外痕迹行」冲突：扣款成功后 `finalizeChargePending` 把渠道单号写到 FINALIZED 痕迹行，而同号 COMPLETED 资金行已存在 ⇒ 更新撞唯一索引、接口 409、订单停 PENDING，但渠道侧已扣款；退款链同族（REFUND_INITIATED 痕迹行与 COMPLETED 退款行共用 `deterministicRefundNo`，重试必须同号）。mock 路径跳过 CHARGE_PENDING 痕迹，全部单测/IT 恒绿未覆盖 | 隔离本地 UAT 真栈（5s 慢渠道桩）2026-11-17 | 修：V494 重建该索引，唯一性只约束 `status='COMPLETED'` 资金行；真库 IT `PaymentOperationGatewayNoIndexIT` 3/3（扣款痕迹+资金同号可共存、退款痕迹+资金同号可共存、两条 COMPLETED 同号仍被拦）。真栈证据：修前 run2 5.46s→409 `duplicate key ... uk_payment_operation_gateway_trade_no`、订单 PENDING 且痕迹+资金同号；修后 run3 5.14s→200 `PAID/WECHAT/UAT-SLOW-1`、痕迹 FINALIZED、资金 COMPLETED、payscore DONE 100；两轮在途 1.5s/3.5s 采样 `cabinet_order` 的 `pg_locks` 均为 0。修复：本批 V494 |
| MA-312 | P2 | fixed | scripts `check-status-enum-parity.mjs` | V493 扩枚举采用「DROP + 重建同名约束」后 CI `R20 P3-1 status enum parity gate` 恒红：门禁只认首定义的 16 个批迁移，且 `COMPETITOR_REF` 强制整段等于 `CB-\d{3}`（仓内迁移头普遍带中文括注，V490/V493 均被误判非法） | CI push 43992638736（build job）2026-11-17 | 修：门禁登记 V493，并允许「同一文件内第 N 次重建前必须有第 N 次 DROP」的显式重建（无 DROP 的直接重名、ADD 后 DROP、一次 DROP 放行多次重建仍红）；`COMPETITOR_REF` 解析改为取前缀 3 位编号（`CB-9999` 因数字边界仍判非法）；清单 `payment_reconciliation.migration` 指向 V493；self-test 50 项含新增「未 DROP 重名」「CB-9999」负向用例。本地 `node scripts/check-status-enum-parity.mjs` 与 `--self-test` 均绿 |
| MA-313 | P1 | fixed | trade-service `WalletEngine#releaseFrozen` / `#consumeFrozenSplit` | **MA-262 在并发下复活**：`@Transactional` 把 `runWithWalletLock` 包在事务内，Redis 锁在 `finally` 释放而提交发生在方法返回**之后** ⇒ 解锁早于提交；而 `held` 是在 `reload`（`findByIdForUpdate`）**之前**读的，第二个同 ref 请求读到第一个尚未写入的流水 ⇒ 夹取形同失效，照样把别的在途单冻结释放/扣掉。`uk_wallet_ledger_ref`（V388）**显式排除** `ref_type='WITHDRAW'`，DB 唯一键不兜这一类 ⇒ 顺序本身就是唯一判据 | 2026-11-17 对抗验证轮（另一 AI 把它列在「未核实」并写成「靠行锁兜底」，我逐行读 `WalletEngine.java:346-372/395-420/499-516` + `V388:89` 后判为成立且低估） | 修：`releaseFrozen`/`consumeFrozenSplit` 一律先 `reload`（拿行锁）再算 `held`，javadoc 写明「顺序即判据、不得调换」；`WalletWithdrawFreezeIdempotencyTest` +2 条 InOrder 钉测；**负向控制实测**：把两处顺序换回原样 ⇒ 恰好这 2 条红（`Tests run: 9, Failures: 2`），复原后 9/9 绿 |
| MA-314 | P2 | fixed | trade-service `WeChatPayNotifyService` / `AlipayNotifyService` / `PaymentService` 三条回调链 | R23X-03 旧账（本轮落地）：验签通过后立刻占 nonce/notify_id 槽位，**入账抛异常不归还** ⇒ 微信 10 分钟、支付宝 **24 小时**内所有重投被判重放，「钱到了没入账」只能等查单兜底/人工；对照 `NotificationDispatchListener.releaseDispatchMark` 有释放 | 2026-11-17 对抗验证轮复核 R23X-03 后按建议修 | 修：新增 `releaseNonce` / `releaseNotifyId`（删除失败只记日志、不改写原异常），`handleWeChatNotify`/`handleWeChatRefundNotify`/`handleAlipayNotify` 把「已验签后的入账」抽成独立方法并在 RuntimeException 分支归还后原样抛出；`PaymentServiceNotifyNonceReleaseTest` +3（错一次归还、**已处理但不入账的分支不归还是硬要求**、支付宝 24h 那族归还；silent-trace 门禁要求原文件每个 @Test 必须 assertDoesNotThrow，失败传播型用例独立成类），原 silent 类 11/11 绿 |
| MA-315 | P1 | fixed | trade-service `AdminJiangyiController#setTenantDomain` → `JiangyiOnboardingService#setTenantDomain` | 越权写：端点只挂 `ops:device:edit`，`operatorId` 仅用于审计、**无任何数据范围判定**；`OpsDeviceScopeInterceptor` 只拦路径含 `{deviceId}` 的端点，本路径没有 ⇒ V8/V118 让 role 2（运营）持有 `ops:device:edit`，即可调厂商云 `/platform/tenant/setDomain` 把**全平台**将邑柜的上报地址与 WS 目标整体切走（domain 只校验 `/jiangyi/api` 尾段）。旧报告 MA-117 只补了审计留痕，没看范围 | 2026-11-17 对抗验证轮（新发现，逐行核 `AdminJiangyiController.java:207`、`JiangyiOnboardingService.java:150-180`、`V118:21`、`OpsDeviceScopeInterceptor.java:48`） | 修：服务层加 `merchantScopeService.isGlobalScope(operatorId)` 全局闸（与拦截器同口径、显式 admin），null 操作者一并 403；控制器 javadoc 记「功能码 ≠ 数据范围」；`JiangyiOnboardingTenantDomainTest` +2（域受限 403 且**厂商调用与 SystemConfig 都不许动**、null 403），全类 6/6 绿。厂商侧是否二次校验域名未证（记 ⑮ 关联，不影响本条判定） |
| MA-316 | P2 | fixed | trade-service `OpsDeviceRentalController#deposits` / `#depositEvents` + `DeviceRentalService#listDeposits` / `#listDepositEvents` | 越权读：两个读端点只挂 `ops:fund:list`，服务层 `selectList(null)`（押金全平台行）/ 按 `depositId` 直查事件（可自增枚举）；`ops:fund:list` 经 V125 从 `ops:order:list` 传播给 role 2 ⇒ 域受限账号能读任意商户押金金额与事件。对照：写侧 `registerDeposit/deduct/settle` 都有 `requireDeviceAccess`、月租账单已 `pushdownDeviceIds`（C43/C44 同族收口）——**漏的正是读面** | 2026-11-17 对抗验证轮（新发现；核 `OpsDeviceRentalController.java:39/45`、`DeviceRentalService.java:422-428`、`V125:177-185`、`V118:23`） | 修：`listDeposits(operatorId)` 走新 mapper `findScoped(pushdownDeviceIds(operatorId, null))`（null=不限 / 空集=空表，契约与 `DeviceRentalBillMapper#searchPage` 逐字一致）；`listDepositEvents(operatorId, depositId)` 先取押金行、按该行设备 `requireDeviceAccess`，未知 ID 404 不再静默空表；旧无参重载**直接删除**（不留「收了 operatorId 再丢掉」的门）；`DeviceRentalServiceTest` +6（含空集不查表、越权 403 前不读事件），全类 34/34 绿 |
| MA-317 | P2 | fixed | admin-vue `router/index.ts` beforeEach + `/print` | 前端权限面被绕：守卫只读 `meta.perm \|\| nav?.perm`，而 `/print`（隐藏页）在 `menu.ts` 声明的是 `perms` **数组**（OR）⇒ `requiredPerm` 恒空、第二条判据又以 `nav?.perm` 为前提 ⇒ 任意登录用户地址栏直开 `/admin/print`；侧栏 `canAccessPath` 会拦但那条路不经过守卫。路由注释还写着「ops:warehouse:list 在 beforeEach 校验」=没实现的说法。后端 `PrintView` 调的接口另有权限码，故只算前端越权 | 2026-11-17 对抗验证轮（新发现） | 修：判定逻辑抽成纯函数 `router/nav-access.ts#decideNavAccess`（未登记 / 功能码 / `canAccessNav`），守卫无条件调用 `canAccessNav`（store 里早已实现 perms OR + 菜单停用判定）；新增 `nav-access.test.ts` 7 例（perms-only 无码 ⇒ denied、命中一个 ⇒ ok、有码但菜单停用 ⇒ denied 等），admin vitest 152/152、`vue-tsc + vite build` 绿、产物已重建配对 |
| MA-318 | P2 | fixed | 部署面：已应用迁移改写范围 + 回滚文案 | 上一轮只报 V485，**范围小了**：`V466/V470/V473`（`f3d4a3a1` 11-13）与 `V483`（`531708dc`）同样是「原位改写已应用迁移 + `MIGRATION_IMMUTABLE_EXEMPT`」，而该头只是本仓门禁豁免、**Flyway 不认** ⇒ 任何应用过旧版的环境启动即 checksum mismatch。另 `deploy-prod.sh` 结尾写「回滚=git checkout 旧 SHA 重跑本脚本」是**错的**：旧树缺已应用的新迁移，会被自己的 `flyway-drift-check` 红（`flyway-drift-check.mjs:112`），且仓内无 down 迁移 | 2026-11-17 对抗验证轮 | 修（文档/脚本，无业务码）：`DEPLOYMENT_CHECKLIST` §7 列全 5 个豁免迁移 + 逐环境 `flyway_schema_history` 对账 SQL + repair runbook（含 locations 必须同时带 `db/migration` 与 `db/seed`）；补 V494 条目与「低峰执行/回滚前先清同号行」；§91 高水位由 V447 现算回填 V494（`PROJECT_KNOWLEDGE` §2 的 476/V483 同步改 487/V494）；`deploy-prod.sh` 回滚提示改写成三档（仅代码回退 / 镜像回退+库只向前 / 破坏性迁移只能恢复快照并说明丢数据后果） |
| MA-319 | P3 | fixed | admin-vue 7 个文件的 `Math.round(v * 100)`（金额） | 与 §6.1「表单按元录入、写回前 `yuanToCents` 转分」的单源约定不一致：`yuanToCents` 用 `toFixed(2)` 拆位，`Math.round` 用浮点乘法 ⇒ `2.675 元` 一处 267、一处 268（差 1 分）；`DeviceRental/LineManager/LineRoutes` 甚至同一文件里两种写法并存 | 2026-11-17 对抗验证轮（子代理报 7 处，我逐处分类后实为 11 处金额 + 2 处非金额） | 修：金额站点全改 `yuanToCents(...) ?? 0`（`DeviceAssetDeploymentCard` 的两个 setter 保留 `undefined` 语义，非法输入不再落 NaN）；**费率/百分比换算刻意不动**（`commissionRateBps`、大屏比例条不是金额）；`yuan-to-cents-baseline.json` 55→43（5 个文件条目销账、2 个下调），门禁 + self-test 26 项绿 |
| MA-320 | P2 | fixed | trade-service `OpsTwoFactorService#verifyChallenge`（`POST /api/v2/auth/admin-2fa/verify`） | 2FA 动态码校验**无账号维度失败计数**：challenge token 是密码登录发的，密码过了之后可以对着 6 位 TOTP 穷举（只有 IP 级 api-rate-limit 兜），而 MA-072 把 2FA 定为「账号接管最后一道门」 | 2026-11-17 对抗验证轮（子代理列在「未核实」，核为成立） | 修：复用 `LoginThrottleService` 同一份按手机号预算（新增只读 `isLocked`，与密码登录失败合并计数，换入口不换配额）——先判锁定 429、错一次 `recordFailure`、成功 `clearFailures`；整个校验包进 `runWithTwoFactorLock` 且**刻意去掉 `@Transactional`**（只有一次读 + Redis 计数，不重蹈 MA-313 的「锁在事务内」）；`OpsTwoFactorServiceTest` +3（错码计数 / 锁定后不再试 TOTP / 成功清零） |
| MA-321 | P2 | fixed | consumer-mp `pages/index/index.vue`（`finishSession`） | 会话结束后查询订单：`totalCents = order?.totalAmountCents ?? 0` —— 查询**成功**但订单未落单（接口返回 null/空对象）或金额字段缺失时被兜成 0，`showBillToast(0)` 弹「本次未消费」，与资金事实相反；旁边注释自己写着「null = 金额未知，不能当 0 元说本次未消费」 | 2026-11-17 复核（另一 AI 报 P2；上一轮我标「未证实」，本轮按代码路径成立） | 修：抽 `utils/session-bill.ts#resolveSessionBill`（缺字段/空串/非有限数 ⇒ null，明确的 0 才返回 0），index.vue 改调；`session-bill.test.ts` 4/4（null/缺字段/空串/非数 ⇒ null、字符串 0 ⇒ 0） |
| MA-322 | P2 | fixed | trade-service `ProductionStartupValidator#isStrictProfile` | 弱默认密钥 + 校验只有 strict（prod/staging）才跑：`application.yml:142/162` 的 dev 默认 JWT/内部 key 在 `uat`/空 profile 下不校验，SMS/cookie/库密码也不校验 ⇒ 误用非 strict profile 即等于全站鉴权可伪造 | 2026-11-17 对抗验证轮（子代理报 P2，本轮核为成立） | 修：`isStrictProfile = prod || staging || !dev/test`（`stagingMode` 仍单独 strict；dev/test 保留本地默认），未知/空 profile 一律 fail-closed；`ProductionStartupValidatorTest` +2（uat+默认密钥 ⇒ 拒 JWT_SECRET；dev+默认 ⇒ 放行），16/16 绿 |
| MA-323 | P1 | fixed | trade-service `ScheduledTaskService#markSkipped` | 跳过了也刷新 `last_run_at`：超期看护的唯一判据就是它，而「锁忙 / 让位给 XXL / 任务停用」三种跳过都走 `markSkipped` ⇒ **只要任务还在被调度，它就永远显示「刚刚执行过」**。2026-09 两次全量停摆（执行器注册 404、调度中心层漏部署）正是这个形态：内置调度每轮 skip、时间戳一路刷新、看护 0 告警，直到人工发现业务数据不对 | 2026-11-17 R23 收敛轮（J1） | `9f0da9c2`：删 `setLastRunAt(now)`，跳过只落 `lastResult=SKIPPED`；`ScheduledTaskServiceTest` +3（不推进时间戳 / 从未跑过仍保持 null / 停用任务不刷） |
| MA-324 | P1 | fixed | trade-service `ScheduledTaskStaleMonitor.SPRING_RESIDENT_TASK_KEYS` | `charge-pending-reconcile`（扣款回执对账，2 分钟一次）**三样都齐**——V492 有 seed 行、`ScheduledTaskRegistry` 有注册、`ScheduleZones` 有 10 分钟阈值——唯独既不在 XXL `KEYS` 也不在 Spring 常驻名单 ⇒ 看护扫不到它。它是「渠道已扣款、本地仍 PENDING」的唯一自动收口点，停跑既无告警也不影响任何测试（既有门禁的覆盖方向都是「清单→下游」，从不问「注册表里的 key 有没有人看护」） | 2026-11-17 R23 收敛轮（J2） | `9f0da9c2`：补进名单；新增 `scripts/check-scheduled-task-watched.mjs`（R1 @Scheduled→看护 / R2 注册表→看护 / R3 名单不得缩水），删掉该行即红、还原即绿 |
| MA-325 | P1 | fixed | trade-service `ScheduledTaskService` 租约心跳 | ①只校验「执行标志是否还是自己这一代」，**不校验持锁线程是否还活着** ⇒ 线程被强杀后剩余续租次数仍替一个不存在的执行者续租；②续租上限 120 次 × 租约/3 ≈ **6.6 小时**，线程一卡死全集群 6.6h 都在 `lock busy` 里空转，表现与「任务没接线」完全一致 | 2026-11-17 R23 收敛轮（J3） | `9f0da9c2`：`leaseHolders` 改存 `Thread`，心跳按 `inspectRenewalGuard` 三态判定（同线程存活 / 标志消失 / 线程已终止）；上限 120→12（600s 租约 ≈ 40 分钟，月结租约 1800s 仍留 2.5h）；`ScheduledTaskServiceTest` +1 钉三态 |
| MA-326 | P1 | fixed | trade-service `ReconciliationScheduler` + `ProductionStartupValidator` | 对账调度被配置关闭时，日任务照跑但 `finish("SUCCESS")` ⇒ 运营台显示「每天正常」，**实际一笔没对**；而它对「渠道已扣/本地未记」是唯一日级收口点。生产 profile 对此开关也没有任何启动期约束 | 2026-11-17 R23 收敛轮（J9 + 启动断言） | `9f0da9c2`：关闭分支改落 `SKIPPED` 并打印告警级日志（仍推进 `last_run_at`，因为这是有意关闭而非停摆）；prod 启动期硬拒 `RECON_SCHEDULED_ENABLED=false`（staging 保持可关）；`ProductionStartupValidatorTest` +1 负向 + 6 处夹具补桩 |
| MA-327 | P1 | fixed | 部署面：`feishu-alert-relay` / `deploy-prod` 密钥前置校验 | `FEISHU_WEBHOOK_URL` 为空时桥对**每次投递返回 503**，而 relay/alertmanager/prometheus 全部「健康」⇒「没收到告警」被所有人读成「一切正常」。这是本项目最忌的形态：告警规则 24 条在产、评估也在跑，唯独送不出去，且没有任何一处会红 | 2026-11-17 R23 收敛轮（N-04） | `9f0da9c2`：relay 健康检查把 `/health` 的 `configured` 纳入判据（未配置即 unhealthy，`docker ps` 可见）；`check-prod-env-secrets.sh` 对空 webhook 判红，仅显式 `ALERTS_DISABLED_ACK=1` 放行并打印横幅；self-test 增 2 例（空值必红 / 显式知情必绿），7 红 + 2 绿逐条命中 |
| MA-328 | P1 | fixed | trade-service `DeviceValidationService#ensureRestockDoorAllowed`（`POST .../ops/replenishment/door/open`，deviceId 在 body） | 运营代开补货门只看「是不是运营」：`OperatorAuth.isOperator` 命中即放行，**不校验这台柜机在不在他的数据范围里**。而 `OpsDeviceScopeInterceptor` 只拦 `{deviceId}` 路径变量、deviceId 在请求体 ⇒ 闸完全失效：任一持 `ops:device:edit` 的域受限运营可对**任意商户**的柜机物理开门（补货开门会真下发开门指令，门后是别人的货） | 2026-11-17 R23 收敛轮（F2 / N-01） | `d37a02e5`：闸补在唯一收 operator 身份的位置——`isOperator` 分支内调 `requireDeviceAccess(operatorUserId, deviceId)`；**商户补货员分支刻意不加**（该路径已由任务归属绑定到同一台柜机，加范围判会误伤商户补货员）；`DeviceValidationServiceTest` +1 负向（域外运营 ⇒ 403，且必须早于读设备/会话，否则「先下发再拒绝」） |
| MA-329 | P2 | fixed | trade-service `DeviceRentalService#generateBill/markPaid/voidBill/generateAll` | 租机账单四个写入口只有功能码 `ops:rental:manage`、没有数据范围：`generateBill` 的 deviceId 在 body（拦截器看不见），`markPaid`/`voidBill` 的 billId 是自增主键（可枚举）且改的是**账态**，`generateAll` 直接 `deviceMapper.selectList(null)` 给**全平台**柜机造应收——域受限运营点一次「全量出账」即跨商户造账 | 2026-11-17 R23 收敛轮（F2 / N-05） | `d37a02e5`：三入口按 bill→deviceId 反查后过闸（放在状态判断之前）；`generateAllInternal` 按 `allowedDeviceIds` 收窄（null=不限=内部任务，空集=一台不出）；`DeviceRentalServiceTest` +5（出账越权 403 且不拿锁不落库 / markPaid 越权不改账态 / voidBill 越权不改账态 / 全量出账只出范围内 / 内部任务不被收窄） |
| MA-330 | P2 | fixed | trade-service `InventoryOpsService#writeOff` / `#stocktakeAdjust` | 报损与盘调都收了 `operatorId` 却**从不调范围闸**，而二者直接改库存真值（报损扣减+留流水、盘调按实盘覆盖）——deviceId 同样在 body。等于任一持 `ops:replenishment:edit` 的域受限运营可把别家商户的货扣掉/改掉，且流水只记柜机、不记「谁越权」 | 2026-11-17 R23 收敛轮（F2 / N-06） | `d37a02e5`：设备侧报损（`deviceId` 非空那支）与盘调在**拿锁之前**过闸（仓库侧报损走另一套仓储范围，不在此闸内）；`InventoryOpsConcurrencyTest` +2（两种越权各断言 403 且未触库存/流水/锁） |
| MA-331 | P2 | fixed | trade-service `DeviceHttpCredentialService#issue` + `DeviceHttpCredentialController` | ①**静默轮换**：对已有凭据直接换 secret，而明文只在签发响应里回一次 ⇒ 运营点一次「签发」就把现场设备推进 401（表现为「柜机静默掉线」，只能事后倒查）；②`revoke` 把 `secret_sha256` 清成空串，而复签判据是「有没有 hash」⇒ 吊销后重新签发掉进 insert 分支撞 `device_id` 主键 **500**（吊销→复签是常规运维动作） | 2026-11-17 R23 收敛轮（F2 / L-09） | `d37a02e5`：`issue` 增 `explicitRotate`，撞上已生效凭据且未显式 `{"mode":"rotate"}` 一律 409（Controller 的 `mode` 字段此前只喂审计文案，现已传入服务）；行是否已存在决定 UPDATE/INSERT（吊销行同样走 `clearRevocationAndRotate`）；`DeviceHttpCredentialServiceTest` +3（静默轮换 409 且不动库 / 吊销后复签走 UPDATE 不 insert / 全新设备仍 insert） |
| MA-332 | P2 | fixed | `scripts/check-ops-device-scope.mjs`（R5 新增） | 门禁候选集只从「路径变量 + `@RequestParam`」建，**deviceId 进 `@RequestBody` 就整批落在判定面之外** ⇒ 上面四条越权全部在「门禁全绿」下存活。这是门禁自身的缺陷而非漏配：判据贴错了责任边界（铁律 84③） | 2026-11-17 R23 收敛轮（F2） | `d37a02e5`：新增 R5——扫 `/api/v2/ops` 下写端点的 `@RequestBody` DTO（record 组件 / `private String deviceId` / `List<String> deviceIds` / 全限定名），≤4 跳无 scope 即红，候选集 <8 报「扫描面塌了」；首跑暴露 9 条，其中 5 条补闸（补货台账直写·路线规划·建议建单 + 广告投放 2 条）、4 条语义例外（新建柜机 / 演示一键跑通 / 授范围 / 组织归属）登记基线并写清兜底；`verify-ops-device-scope-gate` 加 S9（注入 body-deviceId 端点必红）与 S10（把报损的闸退回必红），S1–S10 全过、零残留 |
| MA-333 | P1 | fixed | trade-service `OrderPaymentService#submitChannelCharge` / `#finalizeChargePending` + `UnpaidOrderService` | **渠道已扣、本地无账，且证据被自己洗白**：渠道返回成功后**就地**调 `finalizeChargePending`，而它是 `REQUIRES_NEW`（独立提交，不管外层成不成）。主结算链（`SettlementSettleOrchestrator#processRecognitionResultInTx` 那个大事务）后续任一步——分账 / 订单状态 / 余额腿——抛错回滚后：钱在渠道被扣（已发生）、本地账回滚（已发生）、痕迹行却是 `FINALIZED`。而 `hasChargePending` 只认 `CHARGE_PENDING` ⇒ 巡检扫不到、`CHARGE_PENDING_STALE` 不响、用户重试换 `orderId` **再扣一次**（计划原文 ①/BR5） | 2026-11-17 R23 收敛轮（F3a） | `14af61dd`：①成功段改走 `settleChargeTraceAfterCommit`——有活动事务时注册 `afterCommit`（回滚则回调不执行、痕迹保留 PENDING 可被收敛），无活动事务时（补扣链，渠道 HTTP 已在事务外）**刻意不收口**、归 `finalizeCollected` 自己收；带单号就地收口一律禁止，「无单号」（渠道判回落余额、一分钱没扣）允许就地收口以免回落单全量误报；②存量兜底：`hasUnsettledCharge`（痕迹 FINALIZED + 带渠道单号 + 订单侧无 COMPLETED 的 CHARGE 流水）+ `findSettledButUnbooked` + `alertChargeSettledButUnbookedOps`（`CHARGE_SETTLED_NOT_BOOKED` / HIGH，接进 `autoCancelExpired` 巡检链与异常字典），只告警不自动修；③痕迹行补写 `user_id` 让告警能定位到人；④新门禁 `check:charge-trace-after-commit`（收口时机/助手语义/判据与出口成对），负向=还原旧写法即红、md5 零残留还原即绿；`OrderPaymentChargeInvariantTest` 26/0（+5） |
| MA-334 | P1 | fixed | trade-service `SettlementService#runWithSessionSettleLock` / `SettlementWaiveRefundService#runWithSessionSettleLock` | 会话结算锁 `tryLock(..., 60, 5)` 固定租约、**全程无续租**，而持锁段含 DB 行锁 + 落单 + 渠道 HTTP，可到分钟级 ⇒ 60s 到点锁过期、第二个实例接管同一会话**双结算/双扣款**。更隐蔽的是同一把 `session:settle:*` 锁有**两份独立实现**（主结算链与豁免退款链各一份），只修一处另一处仍会双跑（计划 F3 ⑨） | 2026-11-18 R23 收敛轮（F3b-1） | `3af7b9eb`：两条链都接 `LockHeartbeat`（60s 租约 / 20s 续租）；`stop(heartbeat)` 严格早于 `unlock`（否则心跳还在续时锁已易主，会去解别人的锁）；拿锁失败**不启心跳**（无锁续租会把别人的 TTL 顶长）；`LockHeartbeat` 加具名线程构造（3 参保留兼容）便于 jstack 区分两条链；`SettlementSessionSettleConcurrencyTest` +3（两链各验 start + stop 早于 unlock、拿锁失败零心跳） |
| MA-335 | P1 | fixed | trade-service `SessionOpenService#persistConsumerOpeningSession` / `ConsumerPreauthService#freezeForOpen` | 冻结与结算用**两套判据**：开门时按扫码渠道的「免密就绪」（`isPasswordFreeReady(userId, entryChannel)`）决定跳过余额冻结，结算时却按「本次会话是否真有微信支付分单」（`hasOpenWechatOrderForSession`）。只有支付宝签约的用户从支付宝码进来时 `skipFreeze=true`，但建单只认微信支付分 ⇒ **根本不会有支付分单**，结算回落余额时账户里一分钱没冻过 ⇒ 应收落空（计划 F3 ⑧ 的冻结半） | 2026-11-18 R23 收敛轮（F3b-2） | `3af7b9eb`：把 `openServiceOrderForShopping` 挪到冻结判据**之前**，再用 `hasOpenWechatOrderForSession(sessionId)` 的返回值作为 `skipFreeze` 唯一来源，与结算侧 `shouldCompleteWeChatPayScore` 读同一张 `payscore_order`；建单失败抛 412、开门事务整体回滚，不存在「没建单却跳过冻结」；开发测试通道从不建单 ⇒ 恒冻结；`SessionOpenFreezeCriterionTest` 3/0（支付宝码无单仍冻 / 有单才跳过 / 建单早于判据） |
| MA-336 | P2 | fixed | `scripts/check-tx-boundary-channel-call.mjs`（新增） | 没有静态判据拦「在 `@Transactional` 方法体里调渠道 HTTP」这种形态：外部事实先提交、本地随后回滚，靠 F3a 的痕迹巡检才发现得了；而新增这类调用时无人拦。纯运行期用例无法穷举事务边界（铁律 75） | 2026-11-18 R23 收敛轮（F3 配套门禁） | `34827fc9`：新增 R1（事务方法体含 1 跳 self 调用，出现渠道客户端/资金调用即红）/ R2（基线条目修完必须摘，否则「不再命中」判红，棘轮只降不升）/ R3（方法数 <100 或命中 <5 报扫描面塌陷）；客户端字段名从字段声明反查以支持 `client` 这类短名与全限定类型；`isXxx` 本地能力探测豁免；真树首跑 1100 个事务方法 / 6 处存量逐条带理由登记；负向=真实注入 `chargeOrder` 即红（含 file:line）→ 还原 md5 一致 → 绿，sibling 夹具 13 断言覆盖三规则；已接 `check:audit-gates`（153 门禁） |
| MA-337 | P1 | fixed | trade-service `InventoryService#doDeductForOrder` / `InventoryLotService#doDeductFefo` | 批次判据是**设备级**而不是 SKU 级：`deviceUsesLotLedger(deviceId)` 只要该柜有任意一批货，就对**所有 SKU** 强制 FEFO。于是同柜里「汇总台账有货、该 SKU 一条批次都没有」的历史补货/演示/早期数据，结算时 FEFO 直接 409——用户买了货、柜门开了却结不了账；若在汇总侧补扣又会与批次真值分叉（计划 F4 BR9/BR10） | 2026-11-18 R23 收敛轮（F4） | `66355c32`：扣减改按「柜+SKU」判——`hasLotForSku`（有批次行含售罄/过期，FEFO fail-closed）或 `rawAggregateQuantity>0`（裸库存仍走 FEFO）；`doDeductFefo` 在持锁段内、读批次之前调 `materializeUntrackedInventory` 把裸库存并成 `LEGACY-OPENING` 再扣，避免并发双并；`check:inventory-sku-ledger` 三条规则（R1 禁回设备级判据 / R2 按 SKU 判据与汇总裸量同时在位 / R3 补建早于读批次）已接 `check:audit-gates`，真树注入 R1+R2 红→还原 md5 一致→绿；测试 3241/0，`InventoryServiceTest` 9/0（+2）、`InventoryLotConcurrencyTest` 3/0（+1），原 I1 用例判据同步改 SKU 级 |
| MA-338 | P2 | fixed | trade-service `OrderPaymentService` / `PayScoreOrderNotifyService` | CHARGE 流水幂等键含**可变的 orderId**：`CHARGE:<orderId>:<amount>`。渠道扣款成功但本地后续失败后，用户重试会生成新 orderId，绕过幂等键再次扣款（F6/J10，也是 F3b 拆段的前置——不先修这条，拆段后的 PENDING 重点会真双扣） | 2026-11-18 R23 收敛轮（F6 前置） | `c09ef21d`：新键 `CHARGE:S:<sessionId>:<amount>`（同一 session 只一个订单，sessionId 才是「这次购物」的稳定身份）；**双读旧键**兼容历史 COMPLETED 单，无 sessionId 的老单沿用旧形态；DONE 回调与 reconciler 全部走同一 helper 并双读；`check:charge-idem-session-scoped`（R1 新键形态 / R2 旧键不得写入 / R3 双读 / R4 回调同源）+ 夹具 6 断言，真树注入即红、还原恒绿；`OrderPaymentIdempotencyTest` 17/0（+2：不同 orderId 同 session 不双扣、旧键双读） |
| MA-339 | P1 | fixed | trade-service `PayScoreService#openServiceOrderForShopping` / `payscore_order` 表（V74） | 开门期建支付分单时**不写 `order_id`**，而实库该列 `NOT NULL` + FK 到 `cabinet_order`（docker `information_schema` 实查 `order_id\|NO`）。`PAYSCORE_ENABLED` 默认 false 掩盖了它；生产一旦开启微信支付分免确认，每次开门 insert 违约、被包成 412「微信免密确认失败」——功能等于不可用。根因是 V74 的建表假设「先有订单再建支付分单」，与官方 CB-064「开门前创单评估风险金」时序相反 | 2026-11-18 拍板（方案①：放开 NOT NULL，保留 FK、不改成结算时才建单——后者会让未过评估的用户先进柜） | `c09ef21d`：新增 `V496__payscore_order_opening_nullable.sql`（`-- COMPETITOR_REF: CB-064`，迁移在事务内实测可执行且可回滚）；结算 `completeWechatOrderForSession` 仍回填 orderId；新增 `PayScoreOrderMapper#findUnlinkedBefore` + `UnpaidOrderService#alertStaleUnlinkedPayscoreOrders`（接 `autoCancelExpired`，>2h 未关联报 `PAYSCORE_ORDER_UNLINKED`/HIGH，只告警不自动取消）；异常字典与商户端待办快照同步；`check:payscore-order-link` R1/R2/R3 + 夹具 5 断言，真树把 DROP 改 SET 即红、还原恒绿；`COMPETITOR_BENCHMARK` CB-064 补决策记录；全量测试 3244/0 |
| MA-340 | P1 | fixed | `scripts/deploy-prod.sh` / `infra/docker-compose.production.yml` | 生产 compose 链只有 `apps` profile，**没有叠加 `docker-compose.xxljob.yml`**；而 `production.yml` 里的 `xxl-job-mysql`/`xxl-job-admin` 都带 `profiles:["xxljob"]` ⇒ 换机重建后调度中心与调度库根本不启动，38 个托管任务（含资金/对账）静默停摆 | 2026-11-18 R23 收敛轮（F7/J11） | `442fabc7`：三处 compose 命令补 `-f infra/docker-compose.xxljob.yml`，sha256 指纹表同步；`check-deploy-compose-chain` 加「必须含 xxljob overlay」判据，夹具补第 8 条，真树摘掉 overlay 即红→还原绿 |
| MA-341 | P1 | fixed | `docs/TROUBLESHOOTING_GUIDE.md` / `scripts/devops/flyway-repair/ValidateCheck.java` / `scripts/deploy-staging.ps1` / `check-shared-dist-fresh` 盲区 | ①排障文档库名写成 `ai_cabinet`（实际 `aicabinet`），PITR 教人用 `pg_restore --time=`（该参数不存在，照抄必失败），且 25 处代码围栏被控制字符 `\x08` 污染成 `` `\x08ash ``、1 处 `echo` 缺 e；②`ValidateCheck` 打 `VALIDATE=FAIL` 却 exit 0 ⇒ 部署脚本当成功；③staging 先起栈再 check-env、健康检查超时静默继续跑 e2e；④`check-shared-dist-fresh` 对 `tracked.length===0` 直接 continue，误删已跟踪 dist 也会绿 | 2026-11-18 R23 收敛轮（F8/L-01 L-02 + 失败语义） | `442fabc7`：文档库名/PITR 改为「基础备份还原临时库 + WAL recovery_target_time + 验证后切库」，控制字符围栏与 `cho` 全部修复；ValidateCheck catch 补 `System.exit(1)`；staging 的 check-env 前移 + 超时 `exit 1`；新增 `check:shared-dist-tracked` 区分「未跟踪」与「显式 gitignore」（R0 扫描面下限防全跳过假绿）；新增 `check:doc-commands` R1–R4 钉住库名/--time/退出码/顺序，真树注入错库名即红→还原绿 |
| MA-342 | P1 | fixed | trade-service `SessionService#cancelPayScoreOrdersQuietly` | 会话取消只按 `orderId` 找支付分单，而 V496 后**开门期支付分单没有 orderId**（out_order_no 才是 sessionId）⇒ 取消会话时漏掉未支付单，微信侧订单可能继续扣款，本地只剩孤儿单 | 2026-11-18 R23 收敛轮（F6/BR6，V496 连带） | `df9d7cb4`：改按 `findByOutOrderNo(sessionId)` 查，并合并按 orderId 的结算后单、按 payscoreOrderId 去重；两个取消入口（主动取消/终止）都走新签名；`SessionServiceRecoveryTest` +1（无 orderId 也按 sessionId 取消并落 CANCELLED）。同一轮新增的 `PAYSCORE_ORDER_UNLINKED` 巡检作为第二道防线 |
| MA-343 | P2 | fixed | trade-service `RefundRetryScheduler#exhaustOverdue` | 退款痕迹创建超 30 分钟无终态就直接置 `REFUND_FAILED` 转人工，**置失败前不查渠道**：渠道可能已退款成功只是本地没收到回调 ⇒ 误标失败后运营按「未退」重复退款，二次资损 | 2026-11-18 R23 收敛轮（F6/BR4） | `df9d7cb4`：置失败前调 `OrderPaymentService#queryInitiatedRefundStatus`——SUCCESS 走 `retryFromInitiatedTrace` 闭环；UNKNOWN（瞬断/未配置）本轮跳过、不置失败；其余才标记。`RefundRetrySchedulerTest` 9/0（+2） |
| MA-344 | P2 | fixed | `infra/xxl-job/seed_aicabinet_jobs.sql` | `profitSharingRetryJob` 与 `merchantDailyIncomeNotifyJob` 配 `executor_fail_retry_count=2`：两者都含不可回滚的外部动作（分账入账、商户通知），调度器失败重试会越过业务幂等口径重复执行 | 2026-11-18 R23 收敛轮（F6/BR7） | `df9d7cb4`：两任务重试次数 2→0，改由任务自身幂等 + 下一轮定时扫描收敛；注明只影响新初始化调度库、存量库需运维同步改并存证；`check:retry-window` R3 钉住 |
| MA-345 | P2 | fixed | trade-service `CompensationTaskScheduler#processTask/finishCompensationTask` | 扫描拿到的是几秒前的 `PENDING` 快照，处理时无条件 `save(PROCESSING)`、收尾无条件 `save(status)`：另一实例已终结的任务会被**复活成处理中**，或把 `COMPLETED` 覆盖成 `FAILED`。多实例部署下是必然发生，不是理论竞态 | 2026-11-18 R23 收敛轮（F5/J5） | `0cd3bd58`：领取/收尾/退避重排改 `claimIfPending` / `finishIfProcessing` / `rescheduleIfProcessing`（`WHERE status=期望态`），0 行即整体放弃、不碰后续副作用；`CompensationTaskSchedulerTest` 8/0（+1 已领取跳过） |
| MA-346 | P2 | fixed | trade-service `OrderPaymentService#markRefundFailed` / `RefundRetryScheduler#touch` | 痕迹置失败原「读状态→判→写」：两个实例可同时通过判断，各发一次 `REFUND_RETRY_EXHAUSTED` 告警；`touch` 无条件 `updateById` 会把已闭环/已失败的痕迹改回 `REFUND_INITIATED` 时间戳，静默复活中间态 | 2026-11-18 R23 收敛轮（F5/J6） | `0cd3bd58`：新增 `failIfInitiated` / `touchIfInitiated` 条件更新，0 行直接跳过；`RefundRetrySchedulerTest` 9/0、`OrderPaymentRefundRetryTraceTest` 7/0（断言改条件更新） |
| MA-347 | P2 | fixed | trade-service `MerchantSettlementBillService#doRebuildMonth/deleteStaleRows` | 已 `CONFIRMED` 的商户结算单在月度重建时**照旧刷新金额**（只冻结了 status），「本月无 split」时还会被整行删除。已对过账的金额被静默改写、已确认事实被抹掉，商户对账时拿不到一致口径（计划 F5/BR12） | 2026-11-18 R23 收敛轮（F5） | `0cd3bd58`：`CONFIRMED` 行金额与存在性一起冻结（重建跳过、清理跳过），跨月退款改走调整单；`MerchantSettlementBillRebuildTest` 7/0（原「刷新金额」用例改为冻结，+1 CONFIRMED 不删） |
| MA-348 | P2 | fixed | trade-service `SessionService#doForceCancelForOperations` | 运营强杀会话只校验「有没有未收口扣款痕迹」，不校验关联订单状态：会话已 `PAID`/`PENDING`/`DISPUTED` 时直接置 `CANCELLED`，留下「钱收了、会话取消」的无主单，事后无法从会话侧追溯（计划 F5/BR17） | 2026-11-18 R23 收敛轮（F5） | `0cd3bd58`：强杀前查关联订单，`PAID`/`PENDING`/`DISPUTED` 一律 409，要求先在订单页退款/关单/补扣；`REFUNDED`/`FAILED` 不拦；`SessionServiceRecoveryTest` 8/0（+1 强杀拒绝） |
| MA-349 | P2 | fixed | trade-service `WarehouseMonthlyCloseSheetService#exportXlsx` | 月结导出表头与单元格都缺「退货」列，而 `WarehouseCloseSheetLineDto.returnQty` 一直有值 ⇒ `期初+采购+调入−外调−补货−退货=期末` 这条恒等式在导出的 Excel 里**无法复算**，财务只能回代码翻口径（计划 F4/BR11） | 2026-11-18 R23 收敛轮（F4） | `d9cbbad5`：补「退货」列（位置在机器补货与损耗之间），导出变 19 列；`WarehouseMonthlyCloseSheetServiceTest` 断言列数与列名位置，防止后人加列时再次错位 |
| MA-350 | P2 | fixed | trade-service `DeviceRentalService#refundMonthlyDeposits` | 押金按月退还时，若余额提前退到 0（剩余不足一月 `unit`），状态仍停在 `HELD`：月退任务此后每月空转、押金永远不会结清，运营台上一直是「未结清」（计划 F4/BR16） | 2026-11-18 R23 收敛轮（F4） | `d9cbbad5`：判据改为「期满 或 余额归零」都落 `SETTLED`；**期满奖励只在期满时发**（余额提前退完不发奖）；结清改 `WHERE status=HELD` 条件更新，避免覆盖更晚状态；`DeviceRentalServiceTest` 39/0 |
| MA-351 | P2 | fixed | trade-service `SettlementOrderFinalizeService` / `SettlementSettleOrchestrator` / `SettlementService` | 主结算链整段在一个 `@Transactional` 里：落单+扣库存+渠道 HTTP+分账/券/会话。渠道慢时 `shopping_session`/订单行锁被钉住；异常回滚后重试换 orderId 会再扣（F6 已堵键，但不能靠兜底）。计划 F3/J4 的核心 | 2026-11-18 R23 收敛轮（F3b，用户拍板接受 PENDING 语义） | `973caf60`：`finalizeOrder` 只编排；`prepareSettlement`（REQUIRES_NEW）落单/扣库存/绑券；`finalizePaidSettlement`（REQUIRES_NEW）冻结/券/分账/会话/会员；`settleAsPending`（REQUIRES_NEW）承接失败与不确定；痕迹 `finalizeChargePending` 移到 finalize 提交之后（失败保持 PENDING 交 F3a 巡检）；识别服务只产出决策，编排器 `decideRecognition` 短事务；`settleManual` 去外层事务、重复判定收进 prepare；`check:settlement-split` R1–R5 真树注入即红 |
| MA-352 | P2 | fixed | trade-service `SettlementConfirmDisputeService#prepareConfirmDispute` | 争议首扣腿与主链同构：`prepareConfirmDispute` 的 `@Transactional` 包住「无订单则 finalizeOrder」⇒ 渠道 HTTP 期间持会话行锁；改单准备与首扣混在同一事务，无法单独收窄 | 2026-11-18 R23 收敛轮（F3b/J8） | `973caf60`：`prepareConfirmDispute` 去事务，无订单直接走拆段后的 `finalizeOrder`；有订单才进 `prepareAdjustInTx`（REQUIRES_NEW）做 forUpdate 与纯计算；`SettlementConfirmDisputeTest` 9/0、`SettlementSplitBoundaryTest` 3/0 钉住「finalize 失败不 finalize 痕迹 / 余额不足落 PENDING / 成功后才收口」 |
| MA-353 | P1 | fixed | trade-service `PaymentOperationMapper#findStaleChargePending` | 方法只有声明、**没有 @Select 也没有 XML**（F3a 引入）：`ChargePendingReconciler` 每轮调用必抛 `Invalid bound statement (not found)`，被调度器的「Unexpected error in scheduled task」日志吞掉 ⇒ 扣款痕迹对账从来没真正跑过，F3a 的「存量已扣未记账可被捞出」实际未生效（本地 E2E 实测） | 2026-11-18 R23 收敛轮（F3b 联调暴露） | `709f3681`：补 `SELECT * FROM payment_operation WHERE operation_type='CHARGE' AND status='CHARGE_PENDING' AND created_at < #{cutoff} ORDER BY created_at ASC LIMIT #{limit}`；同一提交移除 `SettlementSettleOrchestrator` 2 参 `processRecognitionResult` 残留的 `@Transactional`（它把 REQUIRES_NEW 又包回外层，子事务等外层行锁 ⇒ Hikari connection leak、E2E 卡死 40 分钟）；修复后 `ConsumerE2ETest` 11/0、1m15 |
| MA-354 | P2 | fixed | trade-service `DataConsistencyService#fixInconsistencyDetailed` | 一致性修复整段 `@Transactional`，`applyFix` 的「退多收」直接调 `refundOrder`：渠道 HTTP 期间持有记录 + 订单行锁；更糟的是退款成功后若 marking FIXED 失败，记录停在 FAIL，运营再点一次会**重复走退款**（refundOrder 虽有幂等键，但依赖键形态与重试窗口） | 2026-11-18 R23 收敛轮（F3 最后一项） | `48d33cee`：拆成 `applyFixInTx`（REQUIRES_NEW，只做 DB 修复 + 收集 RefundIntent）→ `doRefundOutsideTx`（事务外 refundOrder + 分账回算）→ `markFixedInTx`（REQUIRES_NEW）；退款未确认时**不 mark FIXED**、记录留 FAIL 可重试；`fixPaymentAmount` 的 inline 退款改为统一登记；`check:settlement-split` R6 钉住，真树注入 @Transactional 即红；`DataConsistencyServiceTest` 89/0（+1 退款未确认保留 FAIL） |
| MA-355 | P2 | fixed | trade-service `DeviceRentalService#settle` | 满期免安装费只在「押金已按月退完」分支生效；租满 N 年但余额未退完时仍按登记值扣安装费，与「满期免安装费」口径不一致（计划 F4/BR18，2026-11-18 用户拍板「满期免安装费」） | 2026-11-18 R23 收敛轮（F4 拍板） | `f0b2cbeb`：`contractExpired` 时任何分支 `fee=0`、返还额=余额全额；未满期仍按登记值扣；`DeviceRentalServiceTest` 40/0（+1 满期余额未退完免安装费） |
| MA-356 | P2 | fixed | trade-service `WarehouseMonthlyCloseSheetService#doClaim` | 月结 `expected` 是损耗前应有，`gap` 已含四类损耗量，索赔按 `gap×单价` 全额——与「损耗列」关系没有文字口径，后人很容易再加一次抵扣导致同一批货两次追责（计划 F4/BR15） | 2026-11-18 R23 收敛轮（F4 拍板「维持全额」） | `f0b2cbeb`：`doClaim` 注释明确「索赔=差异全额，损耗列只展示不抵扣」；`WarehouseMonthlyCloseSheetServiceTest` +1（gap=-3、rock=1、expired=2 ⇒ claim 仍 1500 分）。**期初唯一键不新增**：核查确认 V483 已有 `uq_lot_device_sku_batch(device,sku,batch)`，且该迁移明确禁止自动合并重复行，故不采纳「迁移自动去重」 |
| MA-357 | P1 | fixed | `scripts/check-prod-env-secrets.sh` / `infra/.env.production.example` | `BACKUP_REMOTE_CMD` 是「可选」：生产漏配时备份只有本机副本，机器/磁盘故障会连同备份一起丢，而部署日志全绿、无人发现（计划 F7/L-04；F7 四项运维取证之一） | 2026-11-18 R23 收敛轮（F7） | `23267eb9`：改为 fail-closed——留空即判红、中止部署；确知只留本地必须显式 `BACKUP_LOCAL_ONLY_ACK=1`（打横幅留痕）；env 示例同步；self-test +2（空值红 / 知情绿）并接入 `check:audit-gates`（`check:prod-env-secrets`），CI 每轮跑自测 |
| MA-358 | P1 | fixed | 生产服务器备份运维（`/var/backups/aicabinet` / crontab） | 生产服务器**没有任何备份 cron**，最新备份停在 2026-11-06，已 12 天无新备份；同时 `BACKUP_REMOTE_CMD` 未配置，全部副本只在本机同盘。任何一次误删/盘故障都是不可恢复的（F7/L-04 取证时实测） | 2026-11-18 F7 取证 | 已手工补跑一次（1,214,005B，`20261118-172213`）；安装每日 02:10 cron：`cd /data/apps/ai-cabinet && /bin/bash scripts/backup-database.sh >> /var/log/aicabinet-backup.log 2>&1`（原 crontab 为空）；证据见 `docs/module-audit/R23/EVIDENCE-F7-2026-11-18.md` §3 |
| MA-359 | P1 | fixed | 生产备份异地归档（`BACKUP_REMOTE_CMD`） | 备份仅本机副本，不满足异地要求；服务器未装归档工具、凭据此前未授权。部署侧已改为 fail-closed（`23267eb9`）。| 2026-11-18 F7 取证 | `efc4e1f7` + 线上配置：复用 `ai-cabinet-by` 的 `backups/aicabinet/*`，RAM 只授该前缀 Put/Get/Delete；子账号只有 AssumeRole ⇒ 脚本换临时凭据再传，endpoint 走内网；实测本地 1,214,016B = 远端 `Content-Length 1214016`（17:58:12），证据见 `EVIDENCE-F7` §3 |
| MA-360 | P1 | fixed | trade-service `DeviceQrService` / `WeChatMiniAppClient` + admin 设备详情 | 柜门二维码只出**普通链接二维码**（`https://<host>/o/<deviceId>`），微信扫它必须靠公众平台「扫普通链接二维码打开小程序」的前缀规则 + 校验文件；校验文件是 `docker cp` 进 gateway 容器的，一重建就丢 ⇒ 实测 `/o/aHNmrbOhxm.txt` 404，扫码只落 302 短链、拉不起小程序，而后台照样「下载成功」，运营贴的是一张扫不动的码 | 2026-11-19 用户实测「扫码打不开」 | 改小程序码：`WeChatMiniAppClient#getWxaCodeUnlimited`（scene=deviceId、check_path=false、512px、响应首字节 `{` 判失败体）+ `DeviceQrService#wxacodeFor` + `GET /devices/{deviceId}/wxacode.jpg`（失败 503 不降级）+ 后台预览/下载改走该端点；小程序端 `parseLaunchOptions` 的 scene 分支（f030f09f）已就位；门禁 `check:admin-qr-uses-wxacode`（跨端契约 + 注释先脱敏 + 8 项夹具）；单测 `DeviceQrServiceTest`+3、`WeChatMiniAppClientWxaCodeTest`+2 |
| MA-361 | P1 | fixed | 小程序构建链（consumer-mp / merchant-mp） | `build:mp-weixin` 与 `build:mp-weixin:dev` **共用输出目录** `dist/build/mp-weixin`：跑过 dev 构建后从同一目录上传，线上 API 基址就是 `http://127.0.0.1:8080`（`api-base.ts` devFallback），真机全站失败而构建日志全绿；另 `inject-miniapp-env.mjs` 同时写 dist/dev 与 dist/build ⇒ release 构建把 dev 产物 `urlCheck` 翻成 true、dev 注入把待上传包翻成 false，两边互相污染 | 2026-11-19 线上事故（用户报「真机访问不了电脑的 localhost」） | `mark-mp-build-kind.mjs` 在构建末尾写 `dist/build/.build-kind`（放 mp-weixin 上一级，不进上传包）；`check-mp-release-bundle.mjs` 三条判据（标记必须是 release / 无带 scheme 的回环基址 / appid+urlCheck）接两端构建脚本，并在聚合链按「无产物跳过」跑；`inject-miniapp-env` 按 mode 分派只改本次产出目录；门禁带 10 项夹具 |
| MA-362 | P1 | fixed | trade-service `DeviceQrService` / `CabinetOpenLandingController` / `QrProperties` + admin 设备详情 + `infra/docker-compose.production.yml` | **MA-360 结论有误，本条纠正**：柜门码用普通链接二维码本身不是缺陷——`/o/{deviceId}` 按 UA 分流，微信支 302 到 URL Link（实测 `https://wxmpurl.cn/xxx` 秒开小程序），302 是设计而非失败；校验文件 404 只影响公众平台「扫普通链接二维码打开小程序」这条**未启用**的配置项。改成小程序码反而制造真缺陷：小程序码只有微信能扫，支付宝扫到「无法识别二维码」，等于把已开通的支付宝渠道（`ALIPAY_ENABLED=true` + 商户号在位）关掉。同时暴露真缺口：支付宝支落点 `normalizedConsumerH5Base()` 未显式配置时兜底为「同主机 +:3002」，生产无该端口、消费者 H5 从未部署 ⇒ 支付宝扫码恒「无法打开网页」 | 2026-11-19 用户指出「开门柜都是贴二维码的，你放这个支付宝怎么办」；三 UA 实测：微信 302 → `wxmpurl.cn`（通）/ 支付宝 302 → `https://cabinet.easygovm.com:3002/…`（端口未监听）/ 浏览器 200 引导页 | ①主码回退普通二维码：admin `loadQr`/`downloadQr` 改回 `deviceQrPng`，「微信小程序码」降为次要按钮（`downloadWxaCode`）；②`QrProperties#hasConsumerH5()` 识别未配置，支付宝支不再 302 到死端口，改为「请用微信扫码」引导页（`alipayUnavailablePage`）；③`docker-compose.production.yml` 补 `CONSUMER_H5_BASE` 透传（键名以 `application.yml` 的 `${CONSUMER_H5_BASE:auto}` 为准，带 `QR_` 前缀不生效）；④门禁 `check-admin-qr-uses-wxacode` 判据**就地反转**（主码必须普通码 + 落地页双支齐备，12 项夹具）；⑤单测 `DeviceQrServiceTest`+2 钉 `hasConsumerH5` |
| MA-363 | P1 | fixed | consumer-mp（`manifest.json`/`package.json`/`consumer-api.ts`/`recharge.ts`/`money-ui-contracts.ts`）+ trade-service（`PaymentService`/`AlipayPayClient`/`AlipayOpenApiClient`/`AlipayMiniProperties`/`CabinetOpenLandingController`/`PaymentController`/`ApiMessages`）+ `infra/docker-compose.{apps,full,production}.yml` + `scripts/inject-alipay-mp-env.mjs` + 门禁 `check-alipay-mp-wiring` | 支付宝端此前只有**壳小程序**（芝麻先享审核载体，两页占位），消费者购物链路只有 H5 一条路且已被否。补齐 mp-alipay 全链路前，支付宝内扫码实际走不通：①`consumer-mp` 未装 `@dcloudio/uni-mp-alipay`，manifest 无 `mp-alipay` 节点；②`ensureConsumerAuth` 只有 MP-WEIXIN+H5 分支，支付宝端落回 `#ifndef MP-WEIXIN` 的 `return false`（扫码进来永远未登录）；③后端只有 `alipay.trade.wap.pay`，小程序里提交 HTML 表单会被支付宝客户端拦截（白屏，无报错）；④落地页 ALIPAY 支只会给「请用微信扫码」；⑤产物 `mini.project.json` 会写 `touristappid`（能编译、模拟器能跑、真机不能上传），且无任何检查 | 2026-11-19 本地实测：`uni build -p mp-alipay` 成功产出 241 文件；产物 grep 到「支付宝授权登录」/`tradePay`/`MINI_APP`，且无 `wx.openBusinessView` 残留；微信产物无 `getAuthCode`/`tradePay`（两端无交叉污染）；`AlipayPayClientMiniTest` 4/4、`money-ui-contracts.test.ts` 11/11、门禁夹具 15 条断言全过；**充值支因用户确认「小程序支付产品受商户资质限制无法开通」而搁置（2026-11-19）**，`isConfigured()` fail-closed 未配不误放行，替代验证口径见 `docs/ALIPAY_MINI_APP_LAUNCH.md` §四 | ①装 `@dcloudio/uni-mp-alipay@3.0.0-4010520240507001` 同版本平台包，manifest 加 `mp-alipay` 节点，新增 `build:mp-alipay[:dev]`（含 appid 注入）；②`alipayAuthCode()` 直调 `my.getAuthCode` 并**按 `authCode` 字段取值**（支付宝原生字段不是 `code`，按 code 取恒 undefined 且无报错），`ensureConsumerAuth` 增 MP-ALIPAY 静默登录分支；③新增 `AlipayMiniProperties`（`aicabinet.alipay.mp`，独立 app_id）与 `AlipayPayClient#createMiniPay`（`alipay.trade.create` + `buyer_id` + `product_code=JSAPI_PAY`），`PaymentService` 按 `payScene=MINI_APP` 分流并 fail-closed（不退回 wap），幂等重放优先还回同一 `trade_no`；④前端 `invokeAlipayTradePay` 走 `my.tradePay` 并按 resultCode 翻中文，充值页支付宝分支改走 `payScene=MINI_APP`；⑤落地页 ALIPAY 支改为「先小程序（`alipays://` 承接页，失败给搜索兜底）、后 H5」；⑥门禁 `check-alipay-mp-wiring`（8 类判据 + `maskComments`，15 条负向夹具）接入 `check:audit-gates`；⑦`ALIPAY_MP_ENABLED`/`ALIPAY_MP_APP_ID` 三份 compose 透传 |
| MA-364 | P1 | fixed | `packages/shared-uni/src/qrcode.ts` + `clients/consumer-mp/src/pages/index/index.vue` + 门禁 `check-alipay-mp-wiring` | 支付宝「关联普通链接二维码」的扫码码值走 `options.query.qrCode`（微信走 `q`），且**只进 App 启动参数、页面 `onLoad` 拿不到**；`parseLaunchOptions` 只认 `q` ⇒ 支付宝扫码进小程序后 `deviceId` 恒空 ⇒ 停在首页、开不了门，且**无任何报错**（MA-363 曾断言「支付宝同参同名 q」，该断言错误） | `launch-options.test.ts` 6 条（微信 q / 支付宝 qrCode 未编码 / 已编码 / 带参 / 两字段皆无 / 地址无柜机号）；负向：把分支回退成只认 `q` 后 3 条支付宝用例红、恢复后 6/6 绿（md5 `ffc50985614c9b7a9f4bca42a2365aa0`）；门禁夹具 19 条断言 | ①`parseLaunchOptions` 同时解析 `q` 与 `qrCode`，`qrCode` 分支兜底 `channel=ALIPAY`（地址不含渠道词，否则 entryChannel 记账落空）；②`index.vue` 在 `onLoad` 参数无 deviceId 时用 `uni.getLaunchOptionsSync().query` 兜底；③门禁加判据 7（q/qrCode 同处解析 + ALIPAY 兜底）与判据 8（getLaunchOptionsSync 兜底），负向夹具 +4 条 |
| MA-365 | P1 | fixed | infra/gateway（`nginx.conf`/`nginx-full.conf`/`mp-verify/`）+ `infra/docker-compose.yml`、`docker-compose.full.yml` | 支付宝「关联普通链接二维码」的校验文件是 **32 位 md5 + `.html`**（内容就是那串 hash），与微信的 `*.txt` 不同种；nginx 只有 `^/o/*.txt$` 直出 ⇒ `.html` 落到 `/o/` 的 proxy_pass 后 404，支付宝「发起确认」必失败。另：微信校验文件此前是 `docker cp` 塞容器，重建即丢，生产 `https://cabinet.easygovm.com/o/aHNmrbOhxm.txt` 实测 **404（146 字节 nginx 页）**，微信回查会「取消发布」 | 起临时 nginx 容器（挂真实 conf + mp-verify）实测四个 URL：`/o/<hash>.html`、`/<hash>.html`、`/o/aHNmrbOhxm.txt`、`/aHNmrbOhxm.txt` 全部 200，body 逐字节正确（html→text/html、txt→text/plain）；`/o/EG858564255060` 返回 502（打到 upstream）证明柜门路径未被静态劫持；`nginx -t` 两份 conf 均 syntax ok | ①校验文件入库 `infra/gateway/mp-verify/` 并持久挂载（`docker-compose.yml` 与 `.full.yml` 两条，hunk 单拆不夹带并发改动）；②`nginx.conf`/`nginx-full.conf` 增 `/o/<32hex>.html` 与根目录 `/<32hex>.html`（`try_files $uri /o$uri` 回落到单挂载点），根目录单段 `.txt` 同样回落；③正则可含 `{32}` **必须加引号**（不加时 `nginx -t` 报 `unknown directive "32}\.html$"`——实测踩到）；④`mp-verify/README.md` 补齐支付宝表单字段与两条 URL 口径 |

| MA-366 | P2 | fixed | `infra/prometheus/alert_rules.yml` + 门禁 `check-ops-alert-channels` / `verify-ops-alert-channels-drift.py` | 离线率告警的 `$value` 是 `(总数-在线数)/总数`，注解却写「在线 {{ $value }} 离线」⇒ 生产恢复邮件实收「在线 100% 离线」；summary 写死「超过 20%」在恢复邮件里又读成「恢复：超过 20%」。**表达式没算错**，是文案把离线率写成在线率，且恢复通知复用同一份注解 | 2026-11-20 用户截图生产邮件（开始 11-19 10:09:09、恢复 11-20 09:39），与规则表达式逐字对账定性 | ①注解改「离线率 {{ $value \| humanizePercentage }}」、summary 改中性「设备离线率过高（阈值 20%）」；②门禁加 R14e（逐告警块扫注解、先脱敏注释）+ 3 条负向夹具；③同轮修历史负向用例失效两处：R7 因注释提到 CHANNELS 假绿（加 `maskComments`）、R13 的 profile 锚点被 11-19 SMTP 改造冲掉致该用例从未跑到；A/B **45/45** 全过、还原字节一致 |

| MA-367 | P2 | fixed | `clients/consumer-mp/src/components/HomeCartBar.vue` + 门禁 `check-shopping-action-bar` | 真机购物页（门已开/购物中）底部动作条用 `max-width:58% + flex-wrap:wrap`，三个控件被挤成「请关门／刷新状态」一行、「未出账单?」单独掉到第二行右对齐，看起来像漏排的第三个主按钮 | 2026-11-20 用户真机截图，原话「这个购物页的按钮布局有问题呀」 | **采纳（按字面换形态，不是删按钮）**：取消宽度上限 + `flex-wrap: nowrap` 强制单行，收紧 chip/按钮内边距；「未出账单?」去掉描边降为弱化文字链（仍保 88rpx 热区），主次分明。新增 `check-shopping-action-bar`（真树绿 + 四种注入红：wrap 复辟／重加 58% 上限／删求助按钮／ghost 降级消失）+ 10 项夹具，已接 `check:audit-gates`；prettier 与 `check:mp-touch-target-ratchet` 通过 |

| MA-368 | P1 | fixed | `PointsRedeemService` + 门禁 `check-readonly-tx-write-call` | 真机积分明细页两接口 500（追踪号 `046be09544ac`）：`summary`/`pointsLog` 标 `@Transactional(readOnly = true)`，却在无会员行时 `orElseGet(createMember)`；`createMember` 的 `SELECT … FOR UPDATE` 在只读事务被 PG 拒绝（生产栈实锤 `cannot execute SELECT FOR UPDATE in a read-only transaction`）。新账号无 member 行 ⇒ 必炸，前端 Promise.all 两接口同挂，页面只给「系统繁忙」 | 2026-11-20 用户真机截图 + 生产 trace 日志（`046be09544acd0cc35ade440107029f1`） | **采纳最小修复**：两个方法改可写事务（与同构的 `ConsumerMemberFacade.profile` 一致，保留按需建档语义）；`PointsRedeemServiceTest` +1 钉事务属性，11/11 绿；新增 `check-readonly-tx-write-call`（只读事务内出现 `createMember(` 即红，4 项夹具、真树 2010 个 Java 文件全绿）接 `check:audit-gates`。🔴 生产需重建 trade-service 镜像才生效，当前线上仍是旧 jar |

| MA-369 | P2 | fixed | `clients/consumer-mp/src/pages/messages/messages.vue` + 门禁 `check-subscribe-banner` | 真机点「去开启」并同意微信订阅授权后，toast 提示「已开启」，但消息中心横幅仍显示「开启微信消息提醒／去开启」。判据只看 `wechatSubscribeEnabled` + 模板 id，与用户是否已授权无关，等于永久劝开；微信又不提供订阅状态查询接口 | 2026-11-20 用户真机截图（10:40）原话「开启后还是显示这个」 | **采纳（按字面修横幅）**：以 `requestSubscribeMessage` 的 `accept` 回执为唯一权威信号，按模板 id 本地记账（换模板自动恢复提示；拒绝不记账、横幅仍可点）；展示判据排除已授权、accept 分支写账并持久化、load 时读账。记忆周期为**自己的设计判断**（无产品规格）。新增 `check-subscribe-banner` 门禁（真树绿 / 四种注入红，10 项夹具）接 `check:audit-gates`；type-check 通过 |

| MA-370 | P1 | fixed | `db/migration/V497__restore_member_level_rules.sql` + `ConsumerMemberFacade` + `pages/member/index.vue` + 门禁 `check-member-level-rules` | 真机会员中心降级：等级显示英文 `NORMAL`、进度条写「已达最高等级」、「等级说明」标题下整段空白。生产 `member_level_rule` **0 行**（V344 清演示数据时把这张功能配置表整表 DELETE，且排在 V79/V99/V283 种数据之后）；空表使 `ConsumerMemberFacade.profile` 的 `current == null` ⇒ 等级名回退成编码、`next == null` ⇒ 假装最高档、`levels` 空数组 ⇒ 等级说明空白，`calculateMemberLevel` 亦恒落 NORMAL（会员价折扣与升级体系整体失效） | 2026-11-20 用户真机截图 + 生产库实查（`select … from member_level_rule` 返回 0 行）与 `V344` §5 逐行对账 | **采纳（补配置 + 双层兜底，不是只改文案）**：①V497 backfill 幂等补回 4 档（口径与 V79/V99 原始种子逐字一致，含 `min_points`/`points_rate`，`min_recharge` 按 V283「消费门槛一半」），已存在的行完全不动；②`ConsumerMemberFacade` 在 `current == null` 时也走 `displayLevelName` 回退中文（不再下发编码）；③前端档位未配置时不渲染进度条与「等级说明」空段、不再谎称「已达最高档」；④新增 `check-member-level-rules` 门禁（清空后无补回／漏档位／名字非中文一律红，4 项夹具）接 `check:audit-gates`，`ConsumerMemberFacadeTest` 3/3 绿且回退注入即红（A/B 已验、还原字节一致）。🔴 生产需部署 trade-service 才执行迁移 |

| MA-371 | P1 | fixed | `services/trade-service/.../AuthService.java`（`loginOrCreateByOpenId`/`bindAuthorizedPhone`）+ `AuthServicePhoneAndTwoFactorTest` + 门禁 `check-wx-phone-bind` | 用户「登录时授权了手机号」，个人中心仍显示「登录手机号未绑定」。`wxLogin` 已用 phoneCode 向微信换出真实手机号并传给 `loginOrCreateByOpenId`，但该方法**命中既有 openid 账号时直接 `tokenFor` 返回**，形参 `phoneNumber` 在该分支从未被读取 ⇒ 值整段丢弃，库里一直是游客占位符 `wx{userId}`，前端按「非 11 位手机号」判未绑定（`verify.vue`）。影响面是**所有先微信登录、后补授权手机号的老用户**——一度授权成功后也不会有任何变化 | 2026-11-19/20 用户两次真机截图 + 生产库实查：`select user_id, phone_number from user_info where wx_open_id is not null` 返回 7 个账号**全部** `wx1..wx7` 占位符，无一真手机号 | **采纳（补齐绑号，且不做静默账号合并）**：①openid 命中分支改走 `bindAuthorizedPhone`：占位符才覆盖为真手机号并落 `phone_verify_log`（channel=`WECHAT`，V224 字典口径）；②已有真实手机号时**不换绑**（换绑=账号所有权变更，须独立入口+风控）；③授权号已被其他 userId 占用 ⇒ 409 拒绝抢占（否则撞 `idx_user_phone` 或产生双账号歧义）；④取行锁 `findByIdForUpdate` 后复判，防并发双账号抢同一号；⑤不透传 `verified`——该字段是实名二要素结果，手机号授权≠实名。新增 `check-wx-phone-bind` 门禁（真树绿 / 五种注入红 / 注释不误判，13 项夹具）接 `check:audit-gates`；`AuthServicePhoneAndTwoFactorTest` 15/15 绿（新增 4 条：补绑/不换绑/409/无授权不动）。🔴 生产需部署 trade-service 后，老账号需**再点一次**一键登录才会补上手机号 |
| MA-372 | P1 | fixed | `db/migration/V498__jiangyi_device_current_txt_url.sql` + `JiangyiModelSyncService.confirmModelByTxtUrl` + `JiangyiDeviceDto`/`AdminJiangyiController` + `clients/admin-vue/src/views/vision/VisionMappingView.vue` + 门禁 `check-jiangyi-txt-url-default` | 将邑柜机「识别不了、不能结算」：后台复核闸口（结算前置）必填「模型名 + classes 地址」，但设备开机回执 `receiveCurrentTxtUrl` 上报的地址只进 `log.info` 不落库，厂商 `getModelFileByApi` 对出厂预置模型又返回空数组 ⇒ 运营既无候选也无从得知该填什么，闸口事实上走不通（不是点错）。复核通过后设备端仍要 `classes_version` 与映射一致才放行，缺任一即为 `MAPPING_UNVERIFIED` fail-closed 转 DISPUTED | 2026-11-20 用户排查（加了雪碧并挂接后仍无法识别结算）+ 设备回执实抓：`txtUrl` 指向 OSS `jianyidev.oss-cn-chengdu.aliyuncs.com`，HTTP 200 拉到 69 行 classes.txt（sha256 前 12=`39f575653e84`，classId 29=雪碧） | **采纳（设备事实上报即业务输入，不是排障日志）**：①`current_txt_url` 落库（V498），回执处无条件写入，`absoluteTxtUrl` 拼绝对地址，失败只 warn 不阻断主链；②DTO/控制器透出，识别映射页进页用 `binding.currentTxtUrl`/`modelName` **仅在输入框为空时**兜底填入，不覆盖人工值、换柜清空；③`AICABINET_JIANGYI_MODEL_SYNC_ALLOWED_HOSTS` 补进 `infra/.env.production`（此前只改了 `infra/.env`，生产走 `--env-file .env.production` 未带过去 ⇒ 拉取恒 400，见 lessons#439）；④新增 `check-jiangyi-txt-url-default`（23 断言，6 种注入变红）钉「回执→列→DTO→视图」四段；⑤`JiangyiModelSyncServiceTest` 40/40（新增 3 例） |
| MA-373 | P2 | fixed | `services/common/common-core/.../util/DisputeConsumerCopy.java` + `clients/consumer-mp/src/utils/dispute-copy.ts` + 门禁 `check-dispute-vendor-tail` | 消费者订单详情出现厂商技术噪音：「｜设备原文：classesVersion=null verifiedVersion=null」。前端 `stripVendorTail` 只覆盖本地拼装（fallback）分支；后端 `reviewCopy` 把带尾巴的 `reason` 直接派生 `consumerReviewDetail`，而前端对派生字段原样信任 ⇒ 剥离在新响应路径上整段失效 | 2026-11-20 用户真机截图：消费者订单里看到「设备原文」 | **采纳（同一字符串两种受众，必须在生成侧切分）**：①`reviewCopy` 先 `stripVendorDetail(reason)` 再派生，完整 `reason` 仍留 `DisputeTicketDto` 供后台/详情；②消费侧对派生字段再剥一道（传输不可信），`title`/`detail` 都过；③补 `check-dispute-vendor-tail` 静态门禁（后端 raw 必须先剥 + 前端两字段必须剥 + 真树绿 / 三注入红 / md5 零污染，12 断言）；④`DisputeConsumerCopyTest` 6/6 |
| MA-374 | P1 | fixed | `WeChatMiniAppClient.buildSubscribeBody` + `WeChatMiniAppProperties.resolveMiniprogramState` + `application.yml`/`docker-compose.apps.yml` + 门禁 `check-wx-subscribe-state` | 订阅消息（消费者催付、商户补货/设备异常/日结）请求体里 `miniprogram_state` **硬编码 `"developer"`** ⇒ 真实用户点开消息跳**开发版**，普通微信用户无权限打开，消息等于白发；该项当时**没有任何环境变量入口**（不是误配，是配置项缺失），要改必须重编镜像 | 2026-11-20 排查「服务号能否替代小程序订阅消息」时读源码发现（`sendSubscribeMessage` 请求体第 5 个键）；微信文档 `subscribe/send` 该字段仅 developer/trial/formal 三值，默认 formal | **采纳（提为配置，默认 formal）**：①`WeChatMiniAppProperties` 增 `miniprogramState` + `resolveMiniprogramState()`，非法/缺省一律回落 `formal`（宁可按线上版落地，不能落到用户打不开的版本），大小写归一；②请求体抽出 `buildSubscribeBody` 便于单测直接钉值；③`application.yml` 走 `${WECHAT_MINIPROGRAM_STATE:formal}`，`docker-compose.apps.yml`/`full.yml` 透传（否则改 .env 容器里仍为空，同 466930d7 型坑）；④新增 `check-wx-subscribe-state`（真树绿 / 五注入红 / 注释不误判，15 断言，含 MA-375 的消费者模板判据）接 `check:audit-gates`；`WeChatMiniAppClientSubscribeBodyTest` 6/6。体验版验收期可 `WECHAT_MINIPROGRAM_STATE=trial`，验收完改回 formal。🔴 生产需重建 trade-service 镜像才生效 |
| MA-375 | P1 | fixed | `UnpaidOrderService`（催付模板取值）+ 门禁 `check-wx-subscribe-state` 规则⑤ | 消费者催付订阅消息取 `weChatMiniAppProperties.subscribeTemplateId()`（**商户**模板），而消费者与商户是两个独立 appid、模板 id 不通用 ⇒ 微信 `subscribe/send` 回 400（`invalid template_id`），`sendSubscribeMessage` 只 `return false`，页面上只留一句「催付发送失败…已记审计」，运营看不出是模板配错还是用户没订阅 | 2026-11-20 排查 MA-374 时同链发现（`UnpaidOrderService:154` 与 `ExternalNotificationDispatcher` 的消费者模板取值不一致） | **采纳（改取值，保留回退）**：改 `resolveConsumerTemplateId()`——消费者模板缺省时该方法自身回退商户模板，既有单组配置部署行为不变；门禁加规则⑤（跟踪 `x = …subscribeTemplateId()` 变量进入消费者调用实参即红，同一文件商户/消费者分变量写法不误判） |
| MA-376 | P2 | fixed | `clients/admin-vue/src/views/vision/VisionMappingView.vue` + 门禁 `check-jiangyi-review-quantity-recovery` | 将邑「识别映射复核」的「拉取差异」必然先失败一次：厂商模型档案的 quantity 是脏数据（实测 EG858564255060 声明 1 类、其 classes.txt 实有 69 行），而表单类目数初值 1、进页兜底与「从模型带出」都按档案填 ⇒ 运营看到表单「都填好了」直接点就撞「classes 行数 69 ≠ 模型 quantity 1」，只有去数文件行数才知道该填几。结算闸口本身没错（fail-closed 拦的是「编号对、商品错」），是没人能填对输入 | 2026-11-20 用户按 MA-372 指引复核 EG858564255060 时实测报错（报错文案自带真实行数 69，但界面无出口） | **采纳（把真值送回输入框，不放宽判据）**：①失败分支解析后端「classes 行数 N」，回填「类目数」后**自动重跑一次**（只读 GET，无副作用），提示「classes 文件实有 N 行，类目数已按文件校正（原填 X）」；②请求抽成 `requestReviewPlan(quantity)`，首次与校正后复用；③`行数 == quantity` 仍由 `JiangyiClassesParser` 判定，前端不得把 quantity 置 0（0 = 跳过校验）或跳过请求；④新增 `check-jiangyi-review-quantity-recovery`（真树绿 / 五注入红 / md5 零污染，14 断言）接 `check:audit-gates`，判据自身负向验证：改坏「回填」判据 → 夹具 exit=1，还原 md5 一致、exit=0 |
| MA-377 | P1 | fixed | `MerchantDailyReportNotifier`（新）+ `MerchantDailyReportProperties`（新）+ `MerchantDailyIncomeNotifyScheduler` + `SystemConfigService.merchantPublicConfig` + `V499__merchant_settlement_daily_report_copy.sql` + `clients/merchant-mp/src/pages/notify/notify.vue` + 门禁 `check-merchant-daily-report` | 商户「每天知道昨天卖了多少」这条需求只有站内信在走：`NotificationService.notifyMerchant` 传 `userId=null`，而 `send()` 对**外部渠道**的前提是 `userId != null` ⇒ V168 给 `merchant_settlement` 配的 `WECHAT_SUBSCRIBE,SMS` 从未发出过一次；站内信文案又只有「本期结算 X 元已入账」，没有成交笔数与客单价，商户看完只知道钱到了、不知道卖得好不好 | 2026-11-20 用户看竞品服务号「经营报告通知」卡片后确认需求：「我们的商户不是都有邮箱，他们需要每天快捷的知道今天的销售额」 | **采纳（只给日报单点接通道，不改 `notifyMerchant` 全局）**：全局改等于一次性给补货/争议/费用催缴全部打开短信+微信，属不可控群发变更。做法：①`MerchantDailyReportNotifier` 按 `ops_user_merchant` 反查该商户全部操作员，`MiniAppTarget.MERCHANT` 逐个发（消费者 token 发商户 openid 必 40003）；②模板 id/落地页/三个关键词名全部走 `aicabinet.merchant-daily-report`（env 可改，换模板不用发版），`configured()==false` 显式跳过不调微信；③幂等按「操作员 × 商户 × 日期」且查询带 `channel`——站内信那条日志不再把微信日报挡掉，两个渠道各自补发，同一操作员管理多个商户也不会互相抑制；④`aggregateSales` 一次算出销售额+笔数（含 0 元分账行，否则客单价虚高），站内信与微信同一份数字；⑤V499 文案补 `{orders}/{avg}`，门禁规则 G 钉死「文案占位符必须有同名参数」，防商户看到字面量 `{orders}`；⑥门禁 `check-merchant-daily-report`（21 断言：真树绿 / 五注入红 / 注释不误判）接 `check:audit-gates`。**后续变更**：2026-11-26 服务号认证后已按 MA-438 接入经典模板消息，本条原“暂不采纳服务号”的判断已被新方案替代；日报幂等维度同时补齐 merchantId，门禁 43 项断言。 |
| MA-378 | P1 | fixed | `JiangyiMappingAutoBindService`（新）+ `AdminJiangyiCatalogController`（挂接/新增到将邑两个写入口）+ `SkuJiangyiLinkDialog.vue` + `JiangyiMappingAutoBindServiceTest` | 商品页「将邑挂接」只写 `sku_jiangyi_link`（SKU ↔ 将邑商品），柜机侧「识别编号 → SKU」的映射行仍要人工去「识别映射」页逐行挂 SKU 并启用。缺这一行时该柜 floor-goods 行集为空 ⇒ 设备上报 `thirdPid` 恒 0 ⇒ thirdPid 主路径没有输入、退回 classId 兜底而兜底查的是同一张表 ⇒ fail-closed 转人工。运营上新一件商品要跨两个页面、点十几次，且不知道漏了哪步 | 2026-11-20 用户提出「能不能新增商品→上架→在商品那里点挂接就完事」。代码核实：`JiangyiFloorGoodsService:86-93` 下发行集 = 本设备 ACTIVE 且已挂 SKU 的映射行、`:122` 的 thirdPid 由该行 → SKU → 挂接反算；`JiangyiShelfWriter:94-116` 早已实现「按识别名找唯一行 → 自动挂 SKU + 置 ACTIVE」，但其所属 `JiangyiShelfService` **全仓无调用点**（无 Controller、`endpoints.ts` 无对应端点、前端零调用）⇒ 该自动能力从未生效 | **采纳（把已写好但没接线的判据接到人工挂接动作上）**：①新增 `JiangyiMappingAutoBindService`，按识别名在各 BOUND 柜机映射里找**唯一**行——空行（复核预生成的 DISABLED 行）→ 挂 SKU + ACTIVE，同 SKU 的停用行 → 启用，冲突／已挂别的 SKU／该柜无此识别名一律跳过并回传原因；②挂接成功后自动执行，`PUT /skus/{skuId}/jiangyi-link` 与「新增到将邑」返回 `{link, autoBind}`（前端原先不读返回值，包装向后兼容）；③识别名优先取挂接行 `jiangyi_text_name`，缺失时查 §4.4.2 可学习名单并顺手回填，厂商读面不可用只降级成「本次不自动挂」不阻断挂接；④只写 `sku_id`/`status`，不动 `class_id`/`text_name` ⇒ 复核戳继续有效；`class_id < 0` 的负哨兵行（V400 腾位）排除，否则会被重新点亮成旧编号的错映射；⑤前端弹窗顶部回显「已挂到 N 台／原本已生效／需人工处理」明细。**不采纳**：放宽或跳过 V400 复核闸口（重训后编号平移会让柜机拿错编号扣钱）；也不把自动挂接塞进 `autoRebuild` 自动档（那条路没有操作人，「自动档不碰已有行」的边界不动）。🔴 生产需重建 trade-service 镜像 |
| MA-379 | P2 | fixed | `MerchantDailyIncomeNotifyScheduler`（`mergeDeviceMerchants` / `merchantIdsWithDevices`）+ 门禁 `check-merchant-daily-report` 规则 I + `MerchantDailyIncomeNotifySchedulerTest` | MA-377 的日报继承了一条旧口径「0.00 不发」（2026-10-14 拍板，`aggregateSales` 只保留合计 >0 的商户），而生产至今 `cabinet_order` = 0 单、每日都是零成交 ⇒ 两个任务都在 `salesByMerchant.isEmpty()` 处直接返回，商户**永远收不到任何一条**日报，且分不清「今天确实没生意」和「通知坏了/没生效」，MA-377 的通道等于装了没通水 | 2026-11-20 用户定完零销售口径时实查生产数据发现（AI 自查，非用户报障） | **采纳（有柜机的商户每天必发，0 元也发）**：①商户集合扩成「昨日有销售 ∪ 名下有柜机」（`mergeDeviceMerchants`，0 成交补 `DailySales(0,0)`），00:20 站内信与 07:30 微信必须同集合，否则「站内信有、微信没有」又是一笔对不上；②范围只按 `device_info` 枚举——没柜的商户每天收一条 0 元是纯噪音，`merchantIdsWithDevices()` 单点持有该判据，费用日扣也复用同一集合；③`aggregateSales` 口径**不动**（仍是「有成交」视图，扩集合只在调度器这层做），避免影响其它调用点；④门禁规则 I 钉住四件事——两个任务都过 `mergeDeviceMerchants`、扩集合必须 `putIfAbsent` 且补的是 0/0（防「扩集合空转」）、覆盖范围必须来自设备表，夹具从 21 断言加到 36（八种注入红）。**改判记录**：2026-10-14「0.00 不发」的出发点是不打扰，但它的实际后果是收款方无法区分「没生意」与「系统坏了」，且竞品早间经营报告在零成交日也照发，故改判。**不采纳**：给全平台商户（含无柜）发 0 元日报；也**不采纳**把「零成交」做成「当天不发、攒到有成交再发」——那会变成一条突然出现的历史汇总，商户更看不懂 |
| MA-380 | P1 | fixed | `JiangyiGatherDtos.JiangyiStdSku` + `JiangyiGatherClient.stdSkuList` + `JiangyiMappingAutoBindService`（识别名取数重写） + `SkuJiangyiLinkService.StdSkuView` + `SkuJiangyiLinkDialog.vue` + 两个测试类 | MA-378 的自动补挂上线后，生产上每次挂接都返回「该商品在将邑侧还没有识别名」，69 行映射一条都挂不上——看起来像厂商数据缺失，实际是**取错了数据源**：识别名读的是 §4.4.2 `learnableProducts`（`getPageData + gatherStatus=training`），那份名单只含走过扫码采集流程的条目；运营在商品页挂的是人工建档/标准库既有商品，在这份名单里恒为空 ⇒ 自动补挂在生产上等于没接 | 2026-11-20 用户在后台连挂 1018、2211 两次均无生效，查 `sku_jiangyi_link.jiangyi_text_name` 仍为 null、映射行零 SKU；读厂商回包实证：`stdSku/getList` 的回包**本来就有 `textName`**（`JiangyiStdSku` 早期漏解析），且 `barCode` 入参可精确命中（`id` 入参无效，实测被忽略返回全库前 20 条）| **采纳（改成标准商品库取识别名）**：①`JiangyiStdSku` 补 `textName` 字段并在 `stdSkuList` 解析；②取数顺序＝按挂接行 `bar_code` 精确查 → 按 `jiangyi_name` 模糊查后用 `id` 精确命中（我方与厂商条码不一致时的兜底，生产 100009 正是此情形）→ 才退回可学习名单；两个查询词都空时不发起查询（`getList` 无词会返回全库分页，必挂错行）；③挂接弹窗搜索结果逐条显示识别名，无值时红字「未训练进模型，挂了也认不出」，让运营当场挑对同款；④识别名取不到／不在模型里时，文案点名识别名并给出两条真实出路（改挂同款另一条 / 让厂商加类目），不再含糊说「还没有识别名」。**生产实证**：雪碧 330ml 在厂商库有两条且识别名不同——1018→`kkkl_xb_qsnmw_pttz_330ml`（模型第 29 行）、2211→`xb_xbqsnmwqs_330ml`（模型 69 行里没有），挂 2211 永远挂不上，这正是用户踩的坑。**不采纳**：按 `stdSkuName` 直接写 `sku_id`（厂商认为这是什么 ≠ 我方按哪个价结算，挂错即错扣款，沿用 §5.5.3 拍板）；也不放宽 V400 复核闸口；【2026-11-20 文案修订 72dd02b7】结果文案把「已生效」台数并入「已挂到 N 台」并直接带柜机编号（原「已挂到 0 台，另有 1 台原本已生效」被运营误读为没挂上），新增钉住该场景的用例
| MA-381 | P1 | fixed | `JiangyiModelSyncService.confirmModelByTxtUrl` + `revokeVerificationIfModelDrifted`（新）+ `JiangyiModelSyncServiceTest` | 🔴静默错钱窗口：`receiveCurrentTxtUrl` 开机回执命中不到 SENT 的 classesTextUrl 时纯 no-op——厂商直推/恢复出厂换模型后，设备跑**新**类表而复核戳仍指**旧** `mapping_verified_version`，若新类表与旧映射行集恰好兼容（同类目数量），按旧映射编号扣款 = 认 B 扣 A 且无任何告警 | 2026-11-20 用户令「重读将邑新旧对接文档并优化整体流程」，对照代码审计全链路发现（命中不到分支的 no-op 注释自 V498 起就标着「不触发撤销」） | **采纳（漂移撤戳）**：命中不到 SENT 时拉取上报 txtUrl 算 classesVersion 指纹与 `mapping_verified_version` 比对——不符 ⇒ `clearMappingVerification` + warn `jiangyi current model DRIFT`（转回 MAPPING_UNVERIFIED，人工重新复核）；一致 ⇒ info 留痕（厂商确曾推过同模型）；拉取失败**不撤**只 warn（fail-open 保复核戳：撤戳代价是整柜停摆待人工复核，不应因一次网络抖动触发，复核重做入口现成）。**不采纳**：命中不到一律撤戳（把「厂商推了无关模型」与「推了新模型」混为一谈，误伤率不可控） |
| MA-382 | P2 | fixed | `JiangyiRecognitionTimeoutService.causePhrase` + `JiangyiRecognitionTimeoutCauseTest` | MISS 告警 `causePhrase`「上报的 classId 未挂到我方 SKU」措辞误导：识别归一化是 thirdPid（`sku_jiangyi_link`）优先、classId 兜底，两条通路未命中**同落此分支**——生产 100009→664 直挂后实报走 thirdPid，告警却指向 classId 挂接，排障方向被带偏 | 2026-11-20 将邑全链路审计（对照 `RecognitionNormalizer` 确认双通路同分支） | **采纳（改中性归因，不动门控）**：改「上报的识别结果未命中我方挂接与映射」，保留「识别超时」前缀满足 T7 自动免单门控判据；单测断言同步。只动文案不动判定逻辑 |
| MA-383 | P2 | fixed | `JiangyiLearningLibraryService`（收缩）+ 删 `JiangyiLearningLibraryServiceTest` + `DeviceUnknownPathController` 头注释（O4） | 两处陈旧残留：①12B.8 旧学习链整链退场（learning-library UI/端点已删）后，`JiangyiLearningLibraryService` 类体残留 270 行死代码（view() + 6 record 全仓无调用点），只有 `isMappingVerified` 仍被 `JiangyiFlowSummaryService` 引用；②`DeviceUnknownPathController` 头注释「资金前缀（order/**、orderProduct/**、device/pokerOrder/**）刻意失败」与 10-22 双前缀显式注册矛盾（`addRecognitionGoodsToOrder`/四拼写 `uploadErrorOrder`/`floor` 两拼写等已显式实现，显式映射优先于 catch-all，行为正确注释待同步，接口清单 §11 ④） | 2026-11-20 将邑全链路审计同轮发现 | **采纳（收缩+同步，不改行为）**：①服务收缩为仅剩 `isMappingVerified` 的 final 工具类，javadoc 记录退场缘由；删除只钉 view() 的测试类（6 个 @Test 无一钉 isMappingVerified）；②头注释列全量已实现面并明确「资金前缀保护仅指未显式实现的剩余路径」，接口清单 §3 顶部 ⚠️ 闭环。纯死代码/注释，无运行时行为变化 |
| MA-384 | P2 | fixed | `JiangyiMappingAutoBindService`（逐柜复核态回显）+ `DeviceNote.mappingVerified` + `SkuJiangyiLinkDialog.vue`（待复核标记 + 上架提示）+ 门禁 `check-jiangyi-autobind-verified-hint` | 用户复核两处可改点：①自动补挂不判该柜是否已复核，逐柜明细把「已挂上」显示成功，但未复核柜的识别仍被结算侧整单转 DISPUTED（`JiangyiShelfWriter:91` 有 `isVerified` 闸、autoBind 原来没有），运营不知还要去识别映射页复核；②自动补挂不校验 SKU 上架状态，`floor-goods` 跳过非在售 SKU 但 classId 兜底仍能按 SKU 价结算（既有口径，非本次引入） | 2026-11-21 用户复核 MA-378/380 挂接即生效流程时提出（原话「两个可改点，都不涉及资金安全」） | **采纳①②，拒绝第三条（autoRebuild 用设备自报 currentTxtUrl 首次盖戳）**：①注入 `JiangyiMappingReviewService`、逐柜调 `isVerified`（与 ShelfWriter 同源），`DeviceNote` 加 `mappingVerified` 字段，前端对 BOUND/ALREADY 且 false 显示红色「待复核」tag；查询异常按未复核处理（fail-closed 展示）。②弹窗加「先上架，再挂接」提示，不改任何判定。③🔴**拒绝**——autoRebuild 现用「我方下发时的 classes 指纹」（`expectedClassesVersion`）双重确认才盖戳，设备自报 URL 只是「设备自称在跑什么」，无第二来源交叉验证；换成自报等于厂商推什么认什么、拆掉 V400 资金闸（`autoRebuild` 结尾无条件 `stampMappingVerified`）。建议保留人工盖戳、把差异预览做成进页零点击自动带出，省机械动作不省「人看一眼」。门禁 `check-jiangyi-autobind-verified-hint`（13 断言：真树绿/八种注入红/字节零污染）接 `check:audit-gates`；`JiangyiMappingAutoBindServiceTest` 16/16（+2：未复核标记/已复核不标记+查询失败 fail-closed） |
| MA-385 | P2 | fixed | `WeChatMiniAppProperties` + `UnpaidOrderService` + `ExternalNotificationDispatcher` + `JiangyiMappingAutoBindService` + `JiangyiMappingReviewService` + `JiangyiLearningLibraryService`（委托壳）+ `JiangyiFlowSummaryService` + `VisionMappingView.vue` + 门禁 `check-consumer-template-and-tx-scope` | 用户复核提交说明后报四条与实码不一致：①MA-375 只修一半——`resolveConsumerTemplateId()` 在消费者模板空时回落商户模板，而 `.env.production.example:89` 消费者模板默认为空 ⇒ 仍把商户模板发给 CONSUMER 触发微信 400；`UnpaidOrderService` 还塞 `mock-unpaid-template` 假 id 记成「已发送」，门禁⑤只抓直接调 `subscribeTemplateId()` 抓不到间接回落。②P3-4 `autoBind` 整方法 `@Transactional` 内调厂商 HTTP，慢响应占数据库连接。③P3-6 复核态判据两份实现（`JiangyiLearningLibraryService.isMappingVerified` vs `JiangyiMappingReviewService.isVerified`）。④P3-3 `VisionMappingView.load()` 无差别清空表单，筛选栏回车也清掉已选模型/classes 地址 | 2026-11-21 用户复核 MA-375/377/379 等批次时对源码逐条取证（原话「看看是不是」），四条全部实测成立 | **采纳四条纯缺陷修复（都不碰资金语义）**：①消费者模板 fail-closed——空/空白返回 null 不回落商户模板，`UnpaidOrderService` 去假 id 改为跳过微信+消息报出未配置（短信兜底本来就在），`ExternalNotificationDispatcher`  likewise 打 warn；3 条钉测。②`autoBind` 去方法级 `@Transactional`，厂商 HTTP 查询移到事务外，DB 写入用 `TransactionTemplate` 短事务（循环体抽 `doAutoBind` 私有方法，lambda 内不能用 continue）。③判据合并到 `JiangyiMappingReviewService.isMappingVerified`（status 复用它），残留类改委托壳不删文件（历史 fix-batch 登记 4f4d1c42 声明过该文件，删除会让「登记文件在仓内不存在」门禁对历史批次误红）。④`load(resetForm=false)`，仅换柜 `applyDeviceFromRoute`/`onDeviceChange` 传 true。门禁 `check-consumer-template-and-tx-scope`（18 断言：真树绿/六种注入红/零污染）接 `check:audit-gates`（178 门禁）；相关单测 45/45。**本批不含**需决策项：P2③生命周期过滤（催缴口径待定）、P3-2 指纹归一（迁移兼容待定）、P2②订阅模板类型（待用户查生产配置） |
| MA-386 | P2 | fixed | `MerchantDailyIncomeNotifyScheduler`（拆生命周期口径）+ 门禁 `check-merchant-report-lifecycle` | 用户复核 P2③：`merchantIdsWithDevices()` 全表扫 `device_info`，只判 merchant_id 非空，而 lifecycle_status 取 `INBOUND\|IDLE\|DEPLOYED\|RETURNING\|RETIRED`（V127:15）⇒ 只剩入库未投放/已退役柜的商户也每天收到 0 元站内信 + 07:30 微信推送 | 2026-11-21 用户复核提交说明时逐条取证（`MerchantDailyIncomeNotifyScheduler.java:294` 全表扫 + V127 枚举值对账） | **采纳 B 方案（口径分开，不共用集合）**：新增 `merchantIdsWithOperatingDevices()` 排除 INBOUND/RETIRED，只给日报 `mergeDeviceMerchants` 用；费用 `chargeAndCheckAllMerchants` 仍用 `merchantIdsWithDevices()` 全表——退役柜欠费按资产归属照催，排除退役柜不得连带停催缴。IDLE/RETURNING 算在运营（尚未入库/空闲在场）。**不采纳**「在方法里直接加过滤」的简改：会和费用催缴共用一个集合，silent 停掉退役柜催缴。门禁 `check-merchant-report-lifecycle`（7 断言：真树绿/四注入红/零污染）接 `check:audit-gates`（179 门禁）；调度器测试 24/24（+2：退役/入库不发、IDLE/RETURNING 照发） |
| MA-387 | P3 | fixed | `scripts/check-fix-batch-coverage.mjs`（删除豁免加「条目自述删除语义」）+ `fix-batch-registry.json`（4f4d1c42 条目补 why）+ 用例 `check-fix-batch-coverage.test.mjs` | 用户复核 P3-5：删除豁免只认「被声明的文件在本 commit diff 里是 D 状态」，**不要求条目本身是删死代码**——撤销一个功能时 commit 必然带 D 文件，于是任意别的条目只要把同批被删的文件写进自己的 `files`，就能绕过「文件必须在仓内存在」这道锚点（幽灵文件检查形同虚设）；负向用例只覆盖「声称删除但 diff 没有」，这一面完全没被钉住 | 2026-11-22 用户复核（`check-fix-batch-coverage.mjs:61` 原 `if (!existsFn(norm) && !deletedFiles.has(norm))`） | **采纳双条件**：D 文件 **且** 条目自述含删除语义（`id`/`why` 的「删/下线/移除/退役/清理/remove/delete/retire」）才豁免，且要求该文件真在本 commit diff 里（`present.has`）；同时把「条目 why 也参与判定」写进入口。存量 92 批扫出唯一命中 = `4f4d1c42` 的 MA-383（删 learning-library 死代码+钉住它的用例，铁律 62 合法），给该条目补 `why` 说明。用例 16→17 断言（3b 改成带删除语义的条目 + 新增 3d「挂 D 文件但无删除语义 ⇒ 红」）。负向实证：删掉 MA-383 的 why ⇒ 门禁 FAIL 并打出新判据文案；还原后 md5 `e87f0b0c` 与注入前逐字节一致、门禁回绿。**不采纳**「每条登记显式加 `deleted:true` 字段」：要给 92 批 400+ 条目逐条补字段，且字段与 id/why 一样是自述，收紧收益不抵改动面 |
| MA-388 | P3 | fixed | `JiangyiModelSyncService`（`scheduleDriftCheck` 异步+同柜去重、`setDriftCheckExecutor` 测试缝）+ `JiangyiDeviceMapper.clearMappingVerificationIfStill` + 门禁 `check-jiangyi-receipt-offload` | 用户复核 P3-1：`confirmModelByTxtUrl` 命中不到 SENT 时**同步**调 `revokeVerificationIfModelDrifted`，后者要拉一次 OSS classes.txt（档位 3s 连接 + 10s 读）；这条链另一端是网关的单线程守护线程 `DeviceInfoController.txtConfirmExecutor` ⇒ 一台柜机慢网把后续所有柜机的确认转达排到队尾，整站停电恢复后几十台同时开机时，靠后的柜机 SENT→CONFIRMED 迟迟不落地，可能先被下发看门狗判超时（模型白下发一次）。附带：拉取窗口内运营若复核通过盖了新戳，无条件 `SET version=null` 会把新戳抹掉 | 2026-11-22 用户复核（`JiangyiModelSyncService.java:500` 同步调用 + `DeviceInfoController.java:184-189` 单线程 executor 注释） | **采纳「异步+去重+条件撤戳」**：①漂移检测挪到 `driftCheckExecutor`（单线程 daemon，与网关侧同款做法，不引入新基础设施），`driftChecksInFlight` 做同柜在途去重、`finally` 摘键（漏摘＝该柜机此后永不检测漂移＝静默 fail-open，用例专门钉这条）；②撤戳改条件更新 `clearMappingVerificationIfStill(deviceId, verifiedVersion, at)`——带「比对时那一版」谓词，0 行即说明窗口内被并发复核换掉，放弃并留 warn（与「定时清扫禁拿快照直写状态」同族）。测试 45/45（+3：条件撤戳真调、0 行放弃不覆盖、异步+同柜去重+跑完摘键）；用例把 executor 换成 `Runnable::run` 才不会让「never 撤戳」类断言假绿。门禁 `check-jiangyi-receipt-offload`（14 断言：真树绿/7 注入红/零污染）接 `check:audit-gates`（180 引用）。**不采纳**「同 URL 跳过检测」省掉这次拉取：厂商在同一路径重发新类表正是要撤戳的主场景，跳过等于把静默错钱窗口重新打开；也**不采纳**在网关侧加线程（同一柜机两次回执会并发，且避不开 trade 侧窗口） |
| MA-389 | P2 | fixed | `services/trade-service/.../payment/ProfitSharingCapPolicy.java`（新，判据单源）+ `WeChatProfitSharingService.prepareSubmit`（唯一出口 fail-closed）+ `SystemConfigService`（键 `fund.profit_sharing.receiver_max_percent`，资金键守卫 + 天花板 100 + 强制留痕 + seed）+ `ops/feature-flags.json` + 用例 `WeChatProfitSharingServiceReceiverCapTest`（5 断言）+ `WeChatProfitSharingServiceZeroRateTest`（正向档位改 80%/20%） | 微信分账「单接收方比例」上限未校验：本仓分账模型是「商户作为接收方拿走 `gross − platform`」，而渠道对单接收方有比例上限（CB-032 记的 30% 仅 ⚪ 旁证）。`platform_rate_bps` 一旦配成现实档位（5%），接收方占比 95% ⇒ 请求必被拒 ⇒ 批量分账失败、钱卡在待分账态 | `WeChatProfitSharingService.java:124-133`（原注释自认「全额分账是否被允许未实证」）；`RevenueSplitService.java:191-192`（`merchantShare = gross - platform`）；`DemoDataService.java:329`（演示商户就是 1000bps=10%） | **采纳「提交出口 fail-closed + 运行期可调上限」**：① 新增单源判据 `ProfitSharingCapPolicy.exceedsCap(接收方, 毛额)`，禁止各处手写比例算术；② 闸与 `merchantCents<=0` / `platformCents<=0` 同级、**在 out_order_no 落库之前**（不发请求的行不该产生幂等键）；③ 超限**不发请求、状态不动**（仍 ACCRUED=未提交，翻 WECHAT_FAILED 等于谎称已试过）、原因写 `failure_reason`（运营台「失败原因」列可见）；④ 上限走 SystemConfig 默认 30、可运行期调，0/越界回落 30 而**不是**「不限制」（与提现族相反，填 0 等于关闸）。**不采纳**「写入侧拦 `platformRateBps`」：接收方占比 = 1 − 平台抽成，要让接收方 ≤30% 得让平台抽成 **≥70%**，拦配置会把现实档位（5%）全否掉，属产品拍板而非缺陷修复；**也不采纳**把建账改成「rate>0 一律 LEDGER_ONLY」——`RevenueSplitServiceTest` 十余处用例钉着「platform>0 ⇒ ACCRUED 走分账」这一设计，改它等于偷偷换出款通道。另订正复核文档一处错判：`UpsertMerchantRequest.platformRateBps` 本就有 `@Min(0) @Max(10000)` 且 `MerchantAdminController:47` 有 `@Valid`，写入侧不是「无范围校验」。**仍开放**：CB-032 的比例真值需微信书面确认；要让 rate>0 真能出款，须拍板走持牌分账或改钱包+转账 |
| MA-390 | P3 | fixed | `DevicePresenceService`（删 `OFFLINE_AFTER_MINUTES` 常量，改 `offlineThresholdMinutes()` 运行期解析 + 一次扫描只解析一次）+ `SystemConfigService`（键 `device.offline.threshold_minutes` + `DEFAULT`/`MAX` 常量 + seed）+ `ops/feature-flags.json` | 心跳超时判离线的阈值写死 2 分钟，改一次要发版；同族的 `device.offline.auto_sales_lock_minutes` 早已可配，两者口径不一致会让运营误以为「把锁机调小就能更早判离线」 | `DevicePresenceService.java:28`（原 `private static final long OFFLINE_AFTER_MINUTES = 2`）、用点 `:144 / :226 / :229` | **采纳「配置化 + 读侧 clamp」**：① 一次扫描只解析一次阈值（扫描途中改配置不会让同一批设备用两个 cutoff，造成「前面判离线、后面判在线」）；② 消息文案与告警正文改用同一值，不再出现「配置 2 分钟、告警说 2 分钟」的错位；③ 读侧 0/负数/>30 分钟一律回落 2 —— 阈值填 0 或极大值会让「离线」永不成立，是 fail-open，**不采纳**提现族那种「0=不限制」语义（设备状态判定没有「不限制」的合法含义）。默认值不变（2 分钟），行为对现网零变化 |
| MA-391 | P3 | fixed | `WithdrawPolicyResolver.merchantSettleUnlockHour()`（新，收敛既有 `settle_unlock_hour` 读取）+ `MerchantWithdrawPayoutService.modeInfo()` / `LineWithdrawPayoutService.modeInfo()`（`note` 补到账口径 + `settleUnlockHour` 结构化字段） | 资金 #10「无到账时效/截单配置」：面板只讲手续费，运营对「多久到账、几点截单」只能猜 | `MerchantWithdrawController.java:107`（打款是运营审核后**逐单**发起）、`MerchantWithdrawService.java:909-925`（`settle_unlock_hour` 管「T+1 后几点可提」，非「多久到账」） | **有意不同（不加开关，改口径展示）**：取证推翻了原建议——① 到账时效已有半套：`settle_unlock_hour`（CB-035）决定「T+1 后几点起可申请提现」；② 「截单」在本系统**无对象可拦**：没有批量出款窗口，加一个 cutoff 开关就是没人消费的死开关（正是 `check-feature-flags` R2 要抓的「能关但关了个空气」）。故在打款模式真值提示里写清：结算 T+1、次日 X 点起可提、审核后由通道随即发起、到账快慢由通道决定、本系统不设截单。文案里明确「无批量出款窗口」以免运营误以为有批处理时点 |
| MA-392 | P2 | fixed | `scripts/lib/openapi-surface.mjs`（新，纯函数判定）+ `pre-push-ci-preflight.mjs`（触发面扩展+OPENAPI_DRIFT_ACK 强制显式决策+夹具随预检同跑）+ 夹具 `openapi-surface.test.mjs`（7 断言） | 本地 openapi 假绿面：preflight 触发判据只认 Controller/common-core/generated 三种路径名，trade-service 内部 API 模型（如 `JiangyiMappingAutoBindService.DeviceNote` 这种 service 内嵌 record）改形状不触发任何本地检查——springdoc 按返回类型图反射进 spec，本地无 jar 无真值 ⇒ 2026-11-22 实炸：MA-384 加 `DeviceNote.mappingVerified` 后本地 178 门禁全绿、CI #1479 起真 jar 抓 /v3/api-docs 才红。另实测控制器文本 **0/289** 引用内嵌 record 名 ⇒ 交叉引用判据无覆盖力，只能强制显式决策 | 2026-11-22 门禁健康专项审查（ci.yml #1479 事故复盘） | **采纳「形状载体改动⇒强制显式决策」**：trade-service src/main 非控制器 Java 改动且文件含 record 声明或位于 /dto/ 路径、同批未动 shared-types/generated ⇒ 红并给两条出路（重生成类型 / `OPENAPI_DRIFT_ACK=1` 留痕确认无形状变化）；无形状信号⇒warn 提醒。噪声校准：origin/dev 近 60 提交 FIRE=11/WARN=3/不触发=46（约每 5-6 笔一次 ACK，可接受）。夹具含 MA-384 事故形态复现。**不采纳**「@Schema 内容判据」：全 trade-service 零 @Schema（springdoc 反射生成，注解不存在）；**也不采纳**「record 名×控制器文本交叉」：0/289 命中已证伪 |
| MA-393 | P3 | fixed | `check-readonly-tx-write-call.mjs`（判据两层化：Tier A 无歧义 MP 写 API + Tier B 写入语义大驼峰族减显式在内存白名单）+ 夹具 4→11 断言 | 只读事务写库类门禁只匹配 `createMember(` 一个方法名（MA-368 的实例形态）——下次有人在 readOnly 事务里调 `saveX/insertX/updateX` 不会红，MA-368 同类复发无防线 | 2026-11-22 门禁健康专项审查（`check-readonly-tx-write-call.mjs:40`） | **采纳两层判据**：Tier A=`.insert/.insertBatch/.insertOrUpdate/.updateById/.deleteById/.saveOrUpdate/.saveBatch`（方法名只存在于落库层，零误报无白名单）；Tier B=`create/save/insert/update/delete/remove/upsert/persist/store+大驼峰` 减**校准白名单**——全仓 2019 文件实测唯一真实命中族是月结导出 POI 建表（createSheet/createRow/createCell/createCellStyle/createFont）与 List.removeIf，白名单只收实证名。夹具 11 断言（注入写入形态红/可写事务绿/白名单绿/白名单不豁免同体其它写入族红）。门禁全树 2019 文件绿 |
| MA-394 | P3 | fixed | `check-migration-reviewed-gate.test.mjs`→`check-migration-safety.test.mjs`（改名对齐）+ `ci.yml` 引用 + `check-migration-safety.mjs`/`check-flyway-seed-separation.test.mjs` 注释同步 + `package.json`（`check:mp-template-comments` 接夹具）+ `gate-fixture-registry.json`（exempt 57→55 / seedExempt 69→65 / fixtureMap+1）+ `fix-batch-registry.json`（O-2 why 定案） | R23-B 三条仍开卫生项 + 1 死件：O-1 seedExempt 留 2 条陈旧快照（commission-param-bounds/feature-flags 早已自带 sibling 夹具且不在 exempt）；O-2 ddbfc438 豁免 why 是「协同处理中先防阻塞」的临时口径（协同早已结束）；O-3 `check-migration-reviewed-gate.test.mjs` 是旧门禁名遗留（正主是 check-migration-safety）；`devops/verify-mp-template-comment-drift.mjs` 全仓零引用（其宿主门禁在 exempt 无 fixtureMap）——「存在但没接线」的负向验证脚本 | 2026-11-22 门禁健康专项审查 | **采纳四项全收口**：O-3 改名+4 处引用同步（改名使 check-migration-safety 获得 sibling 夹具 ⇒ 元门禁咬出其 exempt 陈旧 ⇒ 同批移出，棘轮只减）；死件夹具实测**仍是活的**（注入红/还原绿/逐字节一致）⇒ 接进 `check:mp-template-comments` 链内先跑 + fixtureMap 登记 + 移出 exempt；O-1 两条 seedExempt 陈旧项移除；O-2 why 改定案语气。元门禁复验：聚合链 181 引用全接线、夹具覆盖 122/177（+3）、豁免 55/69 |
| MA-395 | P3 | fixed | `check-ops-alert-channels.mjs` 增 R15–R18（email 双配置栈；负向注入 5/5 红→还原绿+md5） | alertmanager「门禁读 A、运行跑 B」：4683c5d7 把运行配置切到 alertmanager.email.yml（compose 启动 sed 渲染 .tpl），原 alertmanager.yml 只挂成 gate.yml 供门禁校验飞书版——**运行侧从此零门禁**，622ad811（compose command 裸 $ 被 compose 插值致容器自退）正是从这个盲区带炸上线的 | 2026-11-22 门禁健康专项审查 + 提交质量审查（4683c5d7 双配置绕门禁） | **采纳运行侧全判**：R15a 三挂载缺一即红（gate.yml/email.yml→.tpl/email.tmpl）；R15b entrypoint 6 个 SMTP 变量必须 `"$${VAR:?…"` 双美元 fail-loud + sed 渲染段禁单 $SMTP + 必须从 .yml.tpl 渲染并以渲染产物启动；R16 占位符双向对齐（email.yml 的 __SMTP_X__ ↔ sed 清单，单侧漂移=占位符字面量进运行配置）；R17 密码卫生（smtp_auth_password_file 指针 + 禁明文 auth_password + chmod 644——uid 65534 实测坑）；R18 模板闭环（templates 引用=挂载路径、引用的 template 名必须在 email.tmpl 有 define、send_resolved、route.receiver∈receivers）。full.yml 与 apps.yml 两份同构 compose 都判；apps.yml 覆盖由 fail-closed 解析下限保证（生产文件不做破坏性注入） |
| MA-396 | P2 | fixed | `check-status-write-cas.mjs`（新，F5 类级棘轮）+ `status-write-cas-baseline.json`（65 站点种子）+ 夹具 7 断言 + `check-status-cas.mjs`（判据前等长脱敏注释）+ 其夹具 5→6 断言（含注入非空转守卫） | F5 状态机条件写入只有实例级钉死（check-status-cas 钉 5 文件 9 处），trade-service 另有大量服务在钉死集外调 updateById——同族缺陷已实际复发一次（MA-388 无条件撤戳覆盖并发复核，靠人工复核抓到而非门禁）；且 check-status-cas 判据对原文裸字符串判定无注释剥离（铁律 84① 违例面：注释里的 CONFIRMED/PAID 会被当真实判据） | 2026-11-22 门禁健康专项审查（12+ 文件在钉死集外实测） | **采纳类级棘轮**：非控制器 Java 方法体（花括号配平+单行方法识别+脱敏注释）内「setStatus/setState/setVersion 与 updateById/update 共现」=嫌疑站点，键=路径#方法名（行号漂移免疫）；基线 HEAD 种子 65 站点（`g 940 文件`），新站点未登记红（改条件写或带 why 登记安全形态）/修复后不摘牌红（只减不增）/哑登记红；门禁级注入 A/B 实测（新文件红→删绿、摘牌红）。存量 65 站点逐点复核（补 why/改条件写）入后批派工。**不采纳**「记录型 baseline 只升不降」：修掉必须摘牌才符合棘轮语义。旧门禁 #5：evaluate 入口对 5 份源码等长脱敏（顺带修「注释含花括号破坏配平」），夹具 6 断言含双向脱敏负向 + 非空转守卫（第一版正则未转义/形参不匹配导致注入空转，被守卫抓回重写——铁律 2 实训） |
| MA-397 | P3 | fixed |`PaymentOperationMapper` MA-284 告警 SQL 的关联键依赖 `reason` 尾部 `#orderId` | 充值退款同步告警 SQL 用 `substring(p.reason from '#([^#]+)$')` 反解 orderId，但落库前 `reason` 经 `TextTruncate.safeTruncate(…,128)`——reason 本体接近 128 字符时 `#orderId` 被截掉，该行永远 JOIN 不上，这类单的告警兜底静默失效（告警-only 非资金路径） | 2026-11-22 后台复核（`PaymentService.java:1160` + `PaymentOperationMapper.java:324` 双侧实读） | 已修：写入侧先截 base 再拼「 #orderId」尾缀（`rechargeRefundReasonWithOrderId`），128 上限内保证尾缀完整；用例 `PaymentServiceReasonSuffixTest` 3/3（长 reason 保尾缀 / 已含 orderId 不变 / emoji 不切半）。未改表：契约本就是尾缀反解 |
| MA-398 | P3 | fixed |`MerchantFinanceService` 月账单单设备 dataFeeBasis 兜底 selectCount 漏 `device_id IS NULL` | 770a7b8b 流量费按柜机归集后，单设备无逐台行时的兜底查询按 (merchant, DATA, 日期窗) 计数、未加 `.isNull(deviceId)` ⇒ 同商户**其它柜机**的逐台行会把本应 NONE 的 basis 误判成 MERCHANT（前端显示「商户级」，金额仍 0，仅信号失真） | 2026-11-22 后台复核（`MerchantFinanceService.java:310-316` 实读确认无 isNull） | 已修：兜底计数加 `.isNull(MerchantFeeLedger::getDeviceId)`；用例 `getMonthlyBill_singleDevice_fallbackCountExcludesOtherDevices` 捕获 wrapper 断言 SQL 含 `device_id IS NULL`（去掉 isNull 即红）；`MerchantFinanceServiceTest` 8/8 |
| MA-399 | P3 | fixed | `docs/TROUBLESHOOTING_GUIDE.md`（9 处 ` `sql` 单反引号断围栏 → ```sql`） | 442fabc7 自称修了 25 处围栏但漏净：HEAD 仍留 9 处单反引号开栏（渲染破损，照抄会把「sql」当命令首行） | 2026-11-22 后台复核（grep `^`sql` = 9 实证） | 脚本化修复 9 处（12 开/12 闭配平复核），diff 仅 9 行 |
| MA-400 | P3 | 复核不成立（撤账） |`scripts/backup-offsite-oss.sh` 自检 canary 写**真实备份 key** + 远端对象陈旧 7 字节 vs 本地 8 字节 | ① `--self-test` 上传 canary 到 `oss://ai-cabinet-by/backups/aicabinet/aicabinet.dump`——与每日真实备份同 key（`efc4e1f7` 分层 key 设计下 fixed key 语义存疑），自检会覆盖真实「latest」对象；② 2026-11-22 晚实测稳定失败：上传 8 字节后远端读到 7 字节（早间预检同门禁绿）⇒ 远端对象被外力改写或 STS 写路径落他处，需 OSS 侧人工核实（可能顺带暴露 prod 备份 job 异常） | 2026-11-22 晚 pre-push 预检红（独立复跑 2 次稳定复现） | 2026-11-23 复核撤账：自测全程用**假 ossutil + 假凭据**（`$tmp/bin/ossutil`），不连真实 OSS；「远端 7 字节」是自测**故意**的负向夹具（`Content-Length:7`），不是线上对象。当时真正的红因是 Windows 商店桩 `python3` 解析假 STS 失败 ⇒ AssumeRole 绿路径被误判；提供可用 python3 后自测即绿（2 绿 3 红，exit 0）。建议的 `_selftest` 前缀隔离已随 MA-405 落地 |
| MA-401 | P2 | fixed | `scripts/check-tz-pinned.mjs` 扫描面走进 `.tmp` 沙箱 ⇒ 聚合链假红 + Dockerfile 计数翻倍 | `walkDockerfiles` 只跳 `node_modules/target/.git/dist`，`.tmp`（门禁负向用例的整树副本、历史完整 clone）照走：沙箱回收「子进程退出后搬移仍在飞」⇒ `statSync` 撞 ENOENT 崩溃（2026-11-22 聚合链实测退出码 1，报的是 fs 错误而非判据违规）；另 `.tmp/r23-neg`、`.tmp/verify-ext2/clone` 两份 clone 让「15 个 Dockerfile / 12 个 JVM 容器」翻倍计数 | 2026-11-22 pre-push 预检红（`.tmp/gate-failure-check_tz-pinned.log` 栈顶即 `walkDockerfiles`），单跑立绿 ⇒ 竞态而非判据 | 排除 `.tmp` + `readdir`/`statSync` 两处容错（条目遍历窗口内消失视为不可见）；用例 7 改用生产 `walkDockerfiles`（原为测试内影子 walk，修复永远测不到），新增用例 8 钉住排除面——注入「移除 .tmp 排除」⇒ 用例列出 11 个 `.tmp` 下 Dockerfile 报红，还原后 md5 一致、9 项全过 |
| MA-402 | P1 | fixed | `scripts/devops/verify-mp-template-comment-drift.mjs` 在无 `.tmp` 的新检出上 ENOENT ⇒ CI audit-gates 恒红 | `.tmp` 是 gitignore 的 ⇒ runner 上**根本不存在**该目录，`copyFileSync(TARGET, BACKUP)`（BACKUP 落在 `.tmp/` 下）直接 `ENOENT: copyfile … -> .tmp/orders.vue.template-comment-backup`；本机因 `.tmp` 常驻（3.9G 历史产物）而恒绿 = 典型「本机绿、CI 红」，且报的是 fs 错误、看着像 runner 环境抖动 | 2026-11-22 CI run 45037911316 `mini-programs / Audit regression gates` 红：`gh api …/actions/jobs/137255637392/logs` 取到栈顶 `verify-mp-template-comment-drift.mjs:62`；本地最小树（只拷脚本 + orders.vue、无 `.tmp`）稳定复现同一 ENOENT ⇒ 判为真缺陷而非环境 | 备份前 `mkdirSync(dirname(BACKUP), { recursive: true })`；同类风险升级成判据：`check-gate-runtime-hygiene` 新增判据 3（`scripts/devops/verify-*.mjs` 写 `.tmp` 前必须有 `mkdirSync`，含 `const X = join(root, '.tmp/…')` 别名解析）——注掉该行注入实测门禁变红并指名文件，还原后 md5 一致（`9240e4da…`） |
| MA-403 | P1 | fixed | `trade-service` `AdminDeviceOpsService` / `DeviceServiceClient` | 将邑车队运维指令**假成功**：`requestOpsCommand`/`requestSetTargetTemp` 无将邑分支、一律发 MQTT，而将邑柜只连 jiangyi-gateway 的 WS（V16 下行 17 条无自检/温控消息）⇒ 商户端「重启」回「已下发」后 15s ACK TIMEOUT、柜机零动作；将邑侧 `reboot`(§4.3.2.1)/`closeDoor` 其实早已实现且真机验过 | 2026-11-23 复核 `BUSINESS_GAP_RECHECK` 时实证（`DeviceServiceClient` 只对开门做了 `isJiangyi` 分支；`JiangyiGatewayClient` 有 reboot 但通用运维入口不走它） | 单源能力表 `JiangyiCommandCapability`（GATEWAY/PLATFORM_ONLY/UNSUPPORTED）+ 两条指令出口 fail-closed + `AdminDeviceOpsService.reboot` 转 `JiangyiDeviceOpsService`（复用「进行中业务」闸与审计）+ 自检/设温明确拒绝、温控计划写入侧拒启用 + 营业锁对将邑不下发伪造 LOCK；门禁 `check:jiangyi-command-capability`（15 断言夹具，真树绿 + 6 注入红）；用例 `AdminDeviceOpsServiceJiangyiOpsTest`/`DeviceServiceClientJiangyiGuardTest`/`JiangyiCommandCapabilityTest` |

| MA-404 | P2 | fixed | trade-service `FileAttachmentService` / `MerchantAdminController` / `MediaController` + admin「商户与分账 · 编辑商户组织」 | 营业执照资质是手贴 URL 文本框：运营没有图床 ⇒ 字段恒空 ⇒ 提现资质门禁（法人+执照非空）恒拦代提现 | 2026-11-23 用户提出「URL 文本框反人类，改成上传组件」；复核 `WithdrawEligibilityService.requireMerchantQualified` 只判非空 | 新增 `POST /api/v2/ops/admin/merchants/license-upload`（`ops:merchant:edit`）+ `BUSINESS_LICENSE` 命名空间（5MB、jpg/png/webp/gif、sha256 去重）+ 专属读取 `/api/v2/media/business-licenses/{id}`（运营会话）；前端 el-upload + 缩略图 + 自动回填 URL；`FileAttachmentOperatorReadTest` 四守卫；活栈实传 200、预览 200、同图去重单行 |

| MA-405 | P3 | fixed | `scripts/backup-offsite-oss.sh` 自测 | 自测用例依赖宿主 `python3` 解析 AssumeRole STS：Windows 商店桩导致绿路径假红（「本地恒红」的真正成因），且负向用例的 ERROR 输出易被误读成线上故障 | 2026-11-23 复核 MA-400 时定位（假 ossutil 不连 OSS；PATH 注入 shim 后自测转绿） | 夹具内提供假 `python3`；自测统一 `OSS_BACKUP_PREFIX=backups/_selftest`（即便误用真 ossutil 也不会写到真实备份 key）；负向区前打印「预期负向用例」提示；本地无 shim 实跑 exit 0（2 绿 3 红） |

| MA-406 | P1 | fixed | trade-service `ReconciliationScheduler` / `scheduled_task` | 微信日结对账在 01:30 拉「昨天」账单必失败：微信 tradebill 次日 09:00 后才生成，服务器 11-23 01:30 `last_result=FAILED`（`bill_date=2026-11-22` 微信 500）⇒ 日终对账从未跑通、B6 验收被拦 | 2026-11-23 服务器实读 `scheduled_task.last_result/last_message` + `docker logs` 栈（`ReconciliationService.runDaily:155`） | 主跑改 10:30、14:30 重试（`runDaily` 按 date+channel 幂等，重跑只更新主行）；registry 描述 + V503 同步运营台频率；`scheduled-task-seed/trybegin`、`migration-safety/number-order` 全绿；部署后用 `POST /api/v2/ops/admin/reconciliation/run?date=2026-11-22` 重跑验证 MATCHED |

| MA-407 | P1 | fixed | trade-service 微信商家转账 / 商户端钱包 | 微信提现通道原为骨架（`isReady()` 恒 false），B5 无法真实出款；旧版企业付款已停止新商户开通 | 2026-11-23 商户平台开通「商家转账」场景 1005 佣金报酬、接口 IP、运营账户充值；代码复核三通道均未实现 | 新增 `WeChatTransferClient`/`WeChatPayoutChannel`：CONFIRM 用户确认收款（`transfer-bills` + `package_info` + 商户端「去确认收款」+ 回调/查单）与 AUTHORIZED 白名单免确认；线长端建单前拒绝确认模式；幂等 `out_bill_no`、错误码分类、限额/审计；38/38 测试绿；服务器已部署且 WECHAT ready=true |
| MA-408 | P1 | fixed | trade-service 微信支付回调验签 | 新商户 API 安全只提供微信支付公钥（`/v3/certificates` 404），原验签器只支持平台证书且回调只读 `Wechatpay-Serial` ⇒ 真充值可能扣款成功但回调无法验签入账 | 2026-11-24 新商户 1573719961 实测 `/v3/certificates` 返回 `RESOURCE_NOT_EXISTS`；`pub_key.pem` 为 RSA2048 PUBLIC KEY | 验签器支持 `BEGIN PUBLIC KEY`（`X509EncodedKeySpec`）；支付/退款/支付分/商家转账五个回调入口接受 `Wechatpay-Public-Key-Id`；公钥仍配 `WECHAT_PLATFORM_CERT`、auto-fetch=false；正反向用例验证 |
| MA-409 | P2 | fixed | `WeChatTransferClient`（终态白名单唯一真值源）+ `WeChatPayoutChannel`（查单裁决/免确认兜底方向）+ `MerchantWithdrawService.handleTransferNotify`（回调收口）+ 门禁 `check-wechat-transfer-channel` 第⑩组判据与 2 条新负例 + package.json | 微信转账单据「终态」判定有三份手抄副本，其中两份把 CANCELING 当终态失败：官方 4012716434 逐字标注「转账撤销中……需查单确认撤销的转账单据状态（**非终态**）」⇒ 渠道撤销进行中、本地就落 FAILED 释放冻结（撤销失败继续转账时=双重支出）。同根缺陷：免确认分支对「非成功且不在途白名单」的状态（含 CANCELING 与任何未知/缺失 state）兜底 rejected——方向反：不确定态必须兜底 Pending。另发现门禁 package.json 写 `__selftest` 而脚本只认 `--selftest` ⇒ 5 条负向自测在聚合链里从未真正执行（MA-282 同族拼写空转，负例全红是谎报） | 2026-11-24 深查 MA-407 提现链（复核代理发现 + 官方文档逐字取证确认） | **采纳「白名单唯一真值源」**：新增 isSuccessState/isTerminalFailState（终态白名单 SUCCESS/FAIL/CANCELLED；非终态 ACCEPTED/PROCESSING/WAIT_USER_CONFIRM/TRANSFERING/CANCELING 与未知/缺失 state 一律保持 PAYING）；三消费点（查单裁决 adjudicateDefiniteFailure / 巡检 queryBill / 回调 handleTransferNotify）全部改走真值源，不得再抄字面量；免确认分支兜底方向反转为 Pending（顺带修掉复核代理发现的「AUTHORIZED 模式未知态误判」）。门禁第⑩组判据（真值源引用 + CANCELING 全仓禁入 + 回调收口必须走真值源）+ 2 条新负例 + **修 __selftest→--selftest 空转**（负向自测首次真正进链执行，7 条负例全红实证）。单测：通道层 23 例全绿 + Service 回调层新增 5 例（官方 state 全集逐个路由 + CANCELING 保持 PAYING 回归钉 + 重复回调幂等）。**残留**：FAILED 释放 → 查单收口的间隙由 weChatQueryClosure/巡检兜底（窗口=巡检周期）；CANCELING 触发前提=商户平台人工撤销（本系统未实现撤销 API），自然流不触发。**关联备忘（零实害）**：V502 邀请券模板置 INACTIVE 与「已发券不回收」口径矛盾（生产 issued_count=0），邀请功能 Step 2 清理前需统一口径 |

| MA-410 | P2 | fixed（已部署 59a505b5；待运行库复测） | trade-service `UserConsentLogService` / `UserConsentLogMapper` | 同意日志在只读事务内 INSERT，数据库报 `cannot execute INSERT in a read-only transaction`，同意审计静默失败 | 2026-11-24 真实充值/下单日志多次出现 `UserConsentLogMapper.insertIgnoreConflict` PSQLException 25006；充值入账不受影响 | `recordPrivacyConsent` 改 `REQUIRES_NEW`，refreshSession 保持只读；注销路径仍加入外层写事务，避免与 UserInfo 行锁/FK 检查互锁。补传播行为、只读入口、幂等写入与失败不阻断登录用例 |
| MA-411 | P2 | fixed（已部署；待 B6 实账验证） | trade-service 充值入账 / 平台资金对账 | 充值按毛额足额贷记用户余额，但微信按 0.6% 净额结算；系统未单独记录充值渠道费，B6 现金对账会差渠道费 | 2026-11-24 微信基本账户流水：¥3 充值 +3.00/手续费 -0.02（单号 `4500000388202611246670898545`）、¥20 充值 +20.00/手续费 -0.12（单号 `4500000567202611246185848128`）；用户余额分别足额 +3/+20，`payment_operation` 无费用流水；`FundBillService` 60bps 估算只覆盖订单 | 本地已改：新增 `ChannelFeeLedgerService`，日终按账单实结手续费写 `payment_operation.channel_fee` 支出；无费用列时按正数毛额×配置 bps 估算，重跑只补差额/冲回，不删历史；`payment_reconciliation.detail` 增 `channelFeeLedgerCents/channelFeeLedgerSource/cashNetCents`。主对账仍按账单毛额对账，手续费单列，避免把费用重复扣进订单净额；待部署后跑 2026-11-24 B6 验证 ¥0.14 |

| MA-412 | P2 | fixed（已部署 59a505b5；待真机复测） | trade-service `InventoryOpsService.stocktakeAdjust` | 批次账本柜机（含开门柜）调用整机盘点直接 409「请使用货道盘点」，但开门柜无货道且 lot 服务支持 SKU 盘点，运营无法清零幽灵库存 | 2026-11-24 `EG858564255060/100009` 实物为空、账面 1，`POST /inventory/stocktake` 返回 409；只能改走报损 `OTHER/SHRINKAGE` 清账 | 删除永不可达的 lot 409 闸门，SKU 实盘以 lot 可售量为基准委托 `InventoryLotService.stocktakeAdjust`，delta=0 也同步汇总；保留照片/范围/版本守卫。补批次增减与零差值同步用例 |
| MA-413 | P2 | fixed（已部署 59a505b5；待实单复测） | trade-service `WarehouseService` / `WarehouseBinService` | 货位库存只由「入库到货位」写入，出库/签收不扣减对应 `warehouse_bin_stock`；真机上柜后总仓已扣、货位页仍显示原数，运营会看到与实物不符的货位库存 | 2026-11-24 task 4 真机补货 3 件：`warehouse_inventory=0`、`device_sku_inventory=3`、`device_sku_lot=3`、RESTOCK +3，而 `A-01/TEST-20261124` 货位仍为 3 | V506 为出库行增加 bin_id；规划时按已有货位库存优先分配，发运按 bin+sku+batch 行锁扣减，取消未签收回仓恢复；未分配货位的总仓库存仍不写货位账。补分配、发运、取消与边界契约用例 |
| MA-414 | P2 | fixed（已部署 59a505b5；待体验包复测） | merchant-mp `WalletPage.vue` / 提现策略读面 | 商户端提现下限写死 `minAmountCents: 100` 与提示「最低提现 ¥1.00」，不读服务端 `merchant.withdraw.min_cents`；运营后台调低到 10 分后，小程序仍拦 ¥0.10，前后端策略分叉 | 2026-11-24 B5 将服务端下限改为 10 分，商户端仍显示/校验最低 ¥1；源码 `WalletPage.vue:496` 固定 100、`:503` 固定文案 | 后端公开配置下发商户/线长真实下限，前端按角色读取；缺失时不伪造默认、不客户端预检，交后端裁决。补 10 分、0=不限制、缺失/非法值用例 |
| MA-415 | P3 | fixed（已部署；待邮件复测） | trade-service `PlatformFundService` | 平台资金池未登记时，打款前发「未登记」告警，打款成功后再发「打款未入账」告警；同一缺失事实重复推送，且后一条标题容易让人误以为提现失败 | 2026-11-24 提现单 2 已 PAID 到账，仍收到「平台资金池未登记（打款未入账）」；`platform_fund_account` 实际 0 行。商户平台实查基本账户 22.86、运营账户 1.00；官方口径商家转账从运营账户出资，资金池只应记运营账户 | 本地已改：打款前文案明确「不影响放行」，到账后不再重复告警；定向回归绿。运营账户 1.00 已登记；待部署后复核邮件 |
| MA-416 | P3 | fixed（已部署；待新体验包目检） | merchant-mp `WalletPage.vue` | 已 PAID 的提现仍把「低于审核阈值自动通过」审核备注用红色错误样式常驻；确认收款入口在旧体验包中缺失，用户找不到待办 | 2026-11-24 真提现到账截图：¥1 行已打款仍显示红色备注；旧 dist/build 无 `requestMerchantTransfer` | 本地已改：PAID 隐藏审核备注，失败/驳回才用错误色；确认按钮改品牌色主按钮且仅 PAYING+WECHAT 显示；282/282 单测+type-check+build 绿，待新体验包目检 |
| MA-417 | P2 | fixed（已部署；待 A6 真机复测） | trade-service 识别结算 / 争议收口 | 用户空手关门后，设备空结果被按「识别超时」转 DISPUTED/OPEN EMPTY，未按 A6 预期自动结 0 元单；资金与库存虽未错，但正常空手场景制造人工争议 | 2026-11-24 会话 `1795494991073740983701` DISPUTED，争议单 `1795495008029476045062` OPEN/EMPTY，reason=识别超时（设备回传识别结果为空）；余额 2050 不变、库存 2 不变 | 本地已改：`VisionRecognitionResultDto/RecognitionOutcome` 增 `explicitEmpty`；将邑仅在 `forms=[]` 时透传该标志并走正常 edge-results，`forms=null`、映射未命中、无回包仍 fail-closed；结算侧明确 0 件自动零结，普通空结果仍受 `settlement.empty_auto_complete` 控制。正反回归覆盖显式空数组、缺报、真超时与矛盾入参；待部署后复测 A6 |
| MA-418 | P2 | fixed（已部署；待提现复测） | admin `PlatformFundView` / trade `PlatformFundService.normalizeChannel` | 资金池渠道是自由文本，后端只 trim+toUpperCase，不把中文「微信」归一为 `WECHAT`；登记成功但提现按 `WECHAT` 查不到，仍会误报未登记 | 2026-11-24 用户登记运营账户 1.00 后，`platform_fund_account.channel='微信'`，而提现通道为 `WECHAT` | 用户拍板后台保持中文：前端固定「微信/支付宝/银行」选项，后端中文别名与 WECHAT/ALIPAY/BANK 双向兼容、拒绝未知值；存量中文账户无需改数据，补别名/未知渠道正反用例。本地实现与定向回归已完成，待部署验证提现不再误报 |
| MA-419 | P1 | fixed（已部署 59a505b5；待实单验证） | trade-service 商户提现备付恢复 | 运营账户余额不足时提现失败/被台账拦截后，只能人工重新打款；用户忘记操作就会长期卡单 | 2026-11-24 用户要求每小时自动恢复，且资金足够才执行；实时余额接口实测 NO_AUTH，老系统也无服务商 APIv3 凭证 | 新增 `withdraw-funding-retry` 每小时任务与 V504 重试状态列；自动重试跳过本地台账硬门，由渠道结果裁决，复用原幂等键；NOT_ENOUGH 排下一小时，其它失败停止重试，PAYING 不重复出款；正反用例覆盖成功/余额不足/非资金失败/手工拦截 |
| MA-420 | P2 | fixed（已部署 59a505b5；待 B6 验证） | trade-service 微信资金账单 / 平台资金池 | 资金池依赖人工登记；账单下载还缺 APIv3 签名与哈希校验，直接 GET download_url 会 401，可能把下载失败误当对账通过 | 2026-11-24 `/v3/bill/fundflowbill?account_type=OPERATION` 申请返回 200，裸下载返回 401；签名下载后 SHA1 校验通过并取得真实运营账户 CSV | 补齐账单下载 Authorization + SHA1/SHA256 校验；新增运营账户资金账单解析/每日对账，按账单期末余额与本地同期余额比较，差异自动写审计调整；基本账户不混入；实时余额 NO_AUTH 明确留痕，不承诺已实时同步 |
| MA-421 | P2 | fixed（已部署 59a505b5；待真机复测） | consumer-mp 通知授权 / trade `NotificationService` | 消费者消息中心与微信推送均被反馈无效；站内信原先受偏好闸控制且外部失败只 WARN，授权又放在结果页，无法覆盖刚产生的账单 | 2026-11-24 运行库 order_paid/recharge_success 模板 ACTIVE，已有 IN_APP 日志，但用户侧仍未感知；代码确认偏好先于 IN_APP、结果页才请求一次性订阅 | 站内信先落库且偏好只控外部渠道；消息中心/未读只统计 IN_APP；微信失败写 FAILED 留痕；充值前与开门前点击上下文先请求订阅；服务号认证后作为后续推送补充，不替代站内信 |
| MA-422 | P0 | fixed（代码；待部署复测） | trade `ExternalNotificationDispatcher` / `notification_log` 状态约束 | 外部通知失败写 `FAILED`，但 V477 与运行库 `chk_notification_log_status` 只允许 `SENT`；未绑 openid、模板缺失、微信拒发都会触发，失败日志 INSERT 自身抛错并可能回滚主业务 | 2026-11-25 服务器 jar 字节码含 `saveFailedLog→FAILED→setStatus`；真库约束 `CHECK (status='SENT') NOT VALID`；当前 14 条日志均 SENT，仅说明失败分支尚未触发 | 待修：失败留痕状态/字段模型与 DB 约束对齐，确保通知失败不反噬主事务；补真库约束与业务行为测试 |
| MA-423 | P1 | fixed（代码；真库代理测试通过） | trade `UserConsentLogService.recordPrivacyConsent` | `REQUIRES_NEW` 内 catch SQL 异常不能挽救已 aborted 的 PostgreSQL 事务，代理提交仍可能抛错并阻断登录/续期 | 源码 :33-50；现有 `UserConsentLogServiceTest` 直接 new Service，未走 Spring 事务代理 | 待修：把异常兜底移到事务代理边界或改为可回滚的独立旁路；补真实 Spring 代理+PostgreSQL 失败测试 |
| MA-424 | P1 | fixed（代码；待真实账单复测） | trade `WeChatFundBillService` / `ReconciliationScheduler` | 无资金流水日缺 `download_url` 抛错，且与退款推进同 try，导致整轮对账 FAILED 并跳过 PROCESSING 退款查单 | 源码 `WeChatFundBillService:27-29`、`ReconciliationScheduler:68-84` | 待修：无账单作为显式软结果返回，退款推进独立 try/finally；补 NO_STATEMENT_EXIST/缺 download_url 行为测试 |
| MA-425 | P2 | fixed（代码；单测通过） | merchant-mp `WalletPage.vue` / `merchant-config.ts` | 提现下限 computed 依赖普通模块缓存变量，异步刷新配置不会触发重算；首次为空后提示/校验长期缺失或陈旧 | `WalletPage.vue:293-300,584-587`；`merchant-config.ts:11,62-68` | 待修：配置缓存响应式化或刷新后显式触发版本；补挂载时 Promise 未完成、返回后提示更新测试 |
| MA-426 | P2 | fixed（代码；单测通过） | trade `BalanceRefundService.apply` | 动态退款 min/max 先于幂等重放查询；原请求已受理但响应丢失后，运营调整限额会使同键重放 400，拿不到原单状态 | `BalanceRefundService.java:129-143,178-187` | 待修：同键重放查询前置于动态限额校验；补限额变化后同键同金额重放测试 |
| MA-427 | P2 | fixed（浏览器 computed style 已验证） | admin `main.css` / 表格滚动条 | `.crud-table__table` 缺 `scrollbar-gutter:stable`，行数跨阈值时可用宽度会变；服务器另观测到滚动条淡入淡出，但项目已全局隐藏表格内 EP 滚动条，可见抖动源需 computed style 复核 | `main.css:1870-1875,2278-2282`；服务器 9 页实测 /devices 146、/orders 61 次相关 class/style 写入 | 待修：先补 stable gutter；固定 DPR/视口复测 `display/transition`，确认可见滚动条后再关闭对应 opacity transition，并扩防抖门禁 |
| MA-428 | P3 | fixed（2026-12-05，WorkBuddy AI） | 本机 SSH 专用密钥 | `aicabinet-prod.pem` 曾为 644 且 `~/.ssh/config` 无对应 Host，默认 SSH 仍只尝试被拒的 id_rsa/id_ed25519 | 2026-11-25 只读协商验证；2026-12-05 复核：Windows 上 POSIX `chmod 600` 不改变 OpenSSH 实际判据（ACL），故改用 `icacls /inheritance:r /grant:r cwx:(R)` | 已收紧 ACL 为仅本用户可读，并新增 Host `ai-cabinet-prod`（HostName/User/IdentityFile/IdentitiesOnly yes）；实测 `ssh ai-cabinet-prod` 不带 `-i` 直连成功 |
| MA-429 | P0 | fixed（代码；待部署复测） | `scripts/deploy-prod.sh` / 最终 A+B、trade×2 拓扑 | 发布链未叠 `prod-managed/ha`，只现场构建 trade/jiangyi，健康检查固定单容器；device-service 不构建。第二副本失败可假绿，应用机承担构建负载，设备服务易留旧镜像 | 2026-11-25 源码 + 服务器实测：trade/jiangyi 镜像 11-24，device 镜像 10-13；部署目录无 .git | 最终形态改用 CI 不可变镜像 + registry，按 service label 枚举副本健康；验收 trade 2/2 healthy、停一副本零错误、A 无 Maven/Node 构建 |
| MA-430 | P0 | fixed（代码；待真实 OSS 上传） | `scripts/backup-database.sh` / `backup-offsite-oss.sh` / 服务器 cron | 异地备份钩子权限 0664，02:10 执行连续 Permission denied；本地 dump 成功但异地归档未更新 | 2026-11-20 至 11-25 每天失败；OSS 20261119 存在 1,214,057B，20261120/20261125 不存在；Git 模式 100644 | 钩子改可执行或显式 bash 调用；部署后 test -x + 真实上传 smoke；补备份新鲜度/对象存在性告警与隔离恢复演练 |
| MA-431 | P0 | fixed（2026-11-26 已部署并运行态验收） | `ReconciliationScheduler` / Prometheus 告警 | 对账失败只写 scheduled_task 不重抛，Micrometer outcome 仍为 SUCCESS；`ScheduledTaskExecutionFailed` 规则存在但无法触发，形成“持续失败零告警” | 修复锚 `8549e6b8`，部署锚 `da6f089b`；两副本类字面量均在位。11-26 10:30 自动对账因微信账单 500 失败，Prometheus 规则 firing、Alertmanager 收到 `task_key=reconciliation` critical，邮件通知累计 14、失败 0；多副本抓取修正见 MA-465 | 失败计数与告警链已闭合；微信账单接口 500 仍导致当日对账失败，告警正确指向 `scheduled_task.last_message`，待渠道恢复后补跑 |
| MA-432 | P1 | accepted（风险接受；2026-12-03 拍板） | jiangyi `DeviceTokenController.issueToken` | 设备 token 仅校验可枚举 SN、BOUND、authEnabled；连续签发只告警不拒绝，SN 泄露可伪造设备 JWT 与 OSS 上传凭证 | 源码 :62-99；固件反编译（smali）实证 token 请求仅发 `{deviceSn}` 无逐设备 secret（`JIANGYI_GATEWAY_DESIGN.md:115`、`COMPETITOR_BENCHMARK.md:1594` 列为反例） | 🔴 固件只认可枚举 SN、改不动 ⇒ 服务端无法根治。来源 IP 限制会误伤 4G/动态 IP 的真机（可用性风险 > 安全边际）。拍板：正式风险接受，保留「激活制 + 突发签发告警」运营面防线；放量后推厂商升级固件加 per-device secret 才是根治（`JIANGYI_GATEWAY_DESIGN.md:259` 已列为二期待厂商确认项）。方案见 `docs/MA-432_MA-436_REMEDIATION_PLAN.md` |
| MA-433 | P1 | fixed（配置；待双客户端 IP 复测） | `infra/gateway/nginx-full.conf` 限流 | 限流键 `$binary_remote_addr` 在容器内看到宿主代理 IP，所有用户共享桶；XFF 未通过 real_ip 还原 | 源码 :1-2,44-85；服务器请求 remote_addr 为宿主代理 | 只信任宿主代理，配置 set_real_ip_from + real_ip_header；用两个客户端 IP 验证桶独立 |
| MA-434 | P1 | fixed（隔离假死测试 12/12；待部署） | `infra/gateway/nginx-full.conf` 多副本路由 | 仅 Docker DNS 轮询，无 readiness/主动健康摘除；副本启动中、假死或滚动替换会窗口性 502/超时 | 源码 :41-53；2026-11-25 运行容器 `nginx -T` 仍为 `set $trade_upstream trade-service:8080`，无 `proxy_next_upstream`/`max_fails`/`health_check`；隔离双副本假死测试 12 请求中 6 次超时 | 引入 LB/主动健康检查；只读请求有限重试，写请求禁盲重试；停一副本持续压测，错误率满足 SLO |
| MA-435 | P1 | fixed（代码，2026-12-05，WorkBuddy AI；已部署 e2db77c6） | `RedissonConfig` / `ScheduledTaskService` 锁续租 | 原问题：Redisson 固定单机 redis://，REDIS_SSL 未接线；锁 LOST/续租上限只停心跳，不停止任务体，存在双跑风险 | 复核：`RedissonConfig.redisAddress` 已按 `spring.data.redis.ssl.enabled` 生成 `rediss://`；失锁已 `stopLeaseAndInterrupt`（interrupt 持锁线程+停心跳），长任务 9 处 `ensureLeaseHeld()` 批间自停 | 本轮补最后一段：新增 `leaseAborted` 一次性标记，`finish` 读到即把结果改写为 FAILED 并保留原文（防「失锁后仍记成功」）；`ScheduledTaskServiceTest` 16/16 绿（含 3 条新用例）。已随 trade 镜像 `e2db77c6` 部署，trade 2/2 healthy。Sentinel/Cluster 属托管形态改造，当前单机+密码不触发，列为二期 |
| MA-436 | P1 | fixed（代码；单实例锁已落地，2026-12-03） | jiangyi WS `DeviceWebSocketHandler.sessions` | WS 会话仅存 JVM Map（identifier→WebSocketSession）；扩副本后 HTTP 下发与 WS 建连可能落不同实例，开门/模型下发静默失败 | DeviceWebSocketHandler:60（sessions 为 ConcurrentHashMap）；CommandTracker / device DeviceCommandTracker 已 Redis 跨实例（此前审计口径过宽） | 🔴 单实例进程无法自我感知「是否被 scale」⇒ 用 Redis SETNX 单实例锁守卫：新增 `SingleInstanceGuard`（启动 acquire 抢锁 + 10s 续租 + owner 比对释放），第二个实例抢不到锁 fail-loud 拒绝启动，把「scale 后静默坏」变「启动即拦」。默认开启，可 `aicabinet.jiangyi.single-instance-lock-enabled=false` 关闭（须先完成跨实例路由）。负向测试 `SingleInstanceGuardTest`（6 用例）+ `ProductionStartupValidatorTest` 全绿 |
| MA-437 | P1 | fixed（示例与门禁已改） | `infra/docker-compose.ha.yml` / `docs/HIGH_AVAILABILITY.md` | HA 示例命令只叠 base+apps+ha，未叠 production/prod-managed，按文档误用会继承 dev profile、mock=true、弱库/Redis 口令 | 源码 ha.yml:7-11；apps.yml:88-97,234-236 | 示例强制叠 production 与 --env-file，并校验 prod/mock=false；补静态门禁 |
| MA-438 | P1 | fixed（双端已部署；4 类真发通过，2 类待枚举审核） | `WeChatOfficialAccountBindingService` / `ExternalNotificationDispatcher` / `MerchantDailyReportNotifier` / `MerchantWithdrawService` | 两个外部通知开关均为 false，当前只落站内信；未授权/不看站内信用户无法被有效触达 | 2026-11-25 服务器 DB 实测。2026-11-26 新服务号「前海易购售卖机」后台确认具备经典模板消息；已核实并配置 6 套模板（消费成功/账单结算/退款成功/提现成功/提现失败/售后处理），V514 OAuth 绑定 + R__seed_service_account_notification_templates 通知模板种子已落代码；服务器 AppID/AppSecret/redirect-uri/6 个模板 ID/品牌名已配置并启用 | 消费者与商户真机绑定均成功；消费成功、退款成功、提现成功、商户日报已真发 `errcode=0`。提现失败与售后处理模板的枚举值仍在微信审核，审核通过后补 0 值真发。独立复核另修复：任意相关模板配置即可绑定、售后两条结案路径补通知、外部通知改事务提交后发送 |
| MA-439 | P1 | fixed（代码，2026-12-05，WorkBuddy AI；已部署验证 activated=0） | 设备在线状态 / Alertmanager | 唯一设备 OFFLINE、last_heartbeat_at=NULL；DeviceAllOffline 与 DeviceOfflineRateHigh 自 11-24 持续 firing | 2026-12-05 复核：`device_info` 仅 EG858564255060 一台，online_status=OFFLINE、last_heartbeat_at=NULL —— 该柜从未激活，却被「全量设备」分母算成 100% 离线，且永远不会自愈 | 新增 `cabinet_devices_activated_count`（last_heartbeat_at 非空，`DeviceInfoMapper.countActivated`）；两条告警改用 activated 分母/前置（activated=0 不算故障）；运维页离线率卡片同口径。部署后实测：`cabinet_devices_activated_count=0`、`cabinet_devices_count=1`，Prometheus `/api/v1/alerts` 为空（两条离线告警已恢复），规则 health=ok |
| MA-440 | P1 | fixed（代码/配置，2026-12-05，WorkBuddy AI；已部署验证） | A/B 跨主机 MQTT | 原记录「effective broker 仍为明文 tcp」 | 2026-12-05 实测：device-service `MQTT_BROKER=ssl://cabinet.easygovm.com:8883`、`MQTT_ALLOW_TCP=false` | 撤 TCP 豁免：删除 `MQTT_ALLOW_TCP` 透传与 validator 豁免分支（新增负向用例「留旧变量也不放行」+ 前后空格用例）、EMQX `EMQX_LISTENERS__TCP__DEFAULT__ENABLE=false`、删除 1883 端口映射。部署后实测：`emqx ctl listeners` → `tcp:default enable=false running=false`、`ssl:default running=true`；重建 EMQX 后 device-service 的 pub/evt 两连接均重连 `ssl://…:8883` |
| MA-441 | P2 | fixed（2026-12-05，WorkBuddy AI 实测复核） | 测试服务器主机与产能 | 原记录：4 核 15GiB、reboot-required、10 个安全升级、根盘 78%、UFW inactive | 2026-12-05 实测：`docker builder prune` 释放 14.33GB（/data 44%→29%，53G→67G 可用）；`apt-get install --only-upgrade` 两包后待升级数=0；`/var/run/reboot-required` 不存在；UFW active；根盘 18% | 磁盘/补丁/防火墙三项已收口；**4 核 vs 目标 8 核属云侧规格差异**，需换机型时另行申请（代码/运维侧无动作）。不再有两项违规 |
| MA-442 | P2 | fixed（代码+真库约束测试） | `platform_fund_flow` 幂等约束 | 只有普通 ref 索引，真库唯一索引仅主键；PAYOUT/资金账单重复补录可重复改余额 | V341:49-51；服务器 pg_indexes 实测；2026-11-25 重复分组探针 0 行 | 对 PAYOUT + ref_id、资金账单业务 ref 建 partial unique 并 ON CONFLICT 幂等；并发重复请求只产生一条流水/一次余额变化 |
| MA-443 | P2 | fixed（代码；单测通过） | `PayScoreService.resolveChargeChannel/chargeWeChatPayScore` | 自动渠道解析只看用户旧协议字段，不看渠道实时 readiness；免密未开通/已关闭时可能抛错而非按注释回落余额 | 源码 :716-731,764-786；服务器 PAYSCORE_ENABLED=false、CHECKOUT_BALANCE_ONLY=true，当前路径已隔离 | 将 runtime readiness 纳入解析，或免密不可用时强制 CHECKOUT_BALANCE_ONLY；补旧协议用户回归 |
| MA-444 | P2 | fixed（代码；负向单测通过） | `ProductionStartupValidator` / `WebConfig` CORS | prod 只拒 localhost，未拒 `*`/非 HTTPS，且允许 credentials 跨域 | 源码 Validator:384-393、WebConfig:123-127；当前 CORS_ORIGIN=https://cabinet.easygovm.com | prod 拒通配符、空协议、非 HTTPS origin；补配置负向测试 |
| MA-445 | P2 | fixed（代码；日志脱敏测试通过） | `WeChatOfficialAccountClient` 日志 | 模板发送失败直接记 openId 与上游响应体，个人标识和上游内容长期落日志 | 源码 :62-68 | 掩码 openId，仅记 errcode/requestId/errorType；补日志脱敏测试 |
| MA-446 | P2 | fixed（服务器已生效，2026-12-05，WorkBuddy AI；已部署验证） | 宿主 nginx vhost / 公网探针 / 容器加固 | vhost 不在仓内、公网探针 warn-only；宿主无 HSTS/CSP 且泄露 nginx 版本；业务容器无 cap_drop、只读根文件系统 | 部署后实测：公网 `curl -sI` → `200`、`Server: nginx`（无版本）、HSTS 1 条；`docker inspect` → gateway `CapDrop=[ALL] CapAdd=[CHOWN SETUID SETGID NET_BIND_SERVICE]`、trade `CapDrop=[ALL]`、两者 `no-new-privileges` | ① vhost 入仓 `infra/gateway/host-nginx-cabinet.easygovm.com.conf` 并已 reload；② `deploy-prod.sh` 公网探针 warn-only→硬失败（/o 200 + HSTS + 无版本号）；③ 5 个业务容器 `cap_drop: ALL`+`no-new-privileges`，gateway 因 nginx 需 chown/setuid 补回 4 项最小能力（首次部署实测 Restarting 循环后修正）。`read_only` 暂未开：JVM 日志写 /app/logs 且 promtail 采该路径（有意不同） |
| MA-447 | P2 | fixed（2026-12-05，WorkBuddy AI 复核收口） | `AMAP_WEB_KEY` / 行政区划解析 | 原记录：Key 未配置，已登录后台调用行政区划会 503 | 2026-12-05 复核：容器 env `AMAP_WEB_KEY=` 空；`AmapGeocodeService.ensureConfigured` 抛 **409 CONFLICT**（非 503，`AmapGeocodeServiceTest` 两处断言钉住）；`AddressPicker.regionReady` 探测失败即隐藏省市区级联、保留纯文本地址 | 按「未配 Key＝功能关闭」收口：级联入口自动隐藏、地址仍可手填、解析坐标按钮不可用；后端返回可诊断的 409。配置有效 Key 后无需改代码即恢复 |
| MA-448 | P2 | fixed（脚本 + 实跑演练，2026-12-05，WorkBuddy AI） | 备份恢复与托管 PG 适配 | 备份脚本固定 docker exec 本机 PG，未提供 DB_URL 直连与托管 PG 方案；仓内无自动恢复演练 | 2026-12-05 服务器实跑 `scripts/restore-drill-postgres.sh /data/backups/aicabinet-20261205-023001.dump`：187 表全恢复、**RTO=2s**、**RPO≈1082min**、`cabinet_order=4 / payment_operation=41 / wallet_ledger=30 / order_revenue_split=4` 行、分账守恒违规 0；演练库用后自动 DROP | ① `backup-postgres.sh` / `backup-database.sh` 支持 `DB_URL` 直连（宿主 pg_dump，托管 PG 场景唯一可行路径，容器模式保留为回退）；② 新增恢复演练脚本：隔离库恢复 + 表数/关键表非空/资金守恒三验收 + RTO/RPO 输出，失败即非零退出 |
| MA-449 | P0 | fixed（代码+定向单测） | `ReplenishmentService.completeTask` / `WarehouseService.cancelShippedDeviceLines` | 出库作废回仓后任务仍可完成：`shipForSelfPickup` 对 CANCELLED 只跳过补发运，随后仍把待上架行写入柜机；CANCELLED 任务本身也未拒完成，形成仓柜双增 | ReplenishmentService:1041-1062,1154-1159；WarehouseService:1117-1139 | 完成前拒绝 CANCELLED 任务与已作废出库；状态白名单+CAS；补仓/柜/在途三层守恒测试 |
| MA-450 | P1 | fixed（代码+单测） | `BalanceRefundService.markRefundFailedAndReverse` | 首轮部分失败已用 `BALANCE_REFUND_REVERSAL:<requestNo>` 冲回；续退重新补扣后再次失败仍复用同键，账本幂等空转，用户余额被扣但渠道未退 | BalanceRefundService:529-532,591-594；BalanceLedgerService:109-115 | 冲回幂等键按续退轮次/切片派生；补“首轮部分成功→续退再次失败”资金不变式测试 |
| MA-451 | P1 | fixed（V507/V510+真库 IT 5/5） | `ProcurementService.receivePurchaseOrder/createPurchaseReturn` | 多次部分收货把订单仓和行批次覆盖成最后一次值；退货只按最后仓/批扣，跨仓跨批时要么整单失败要么误扣他货 | ProcurementService:433-437,483-505,572-575 | 建收货批次台账，退货按收货分配逐仓批扣减；补二次部分收货+退货真库 IT |
| MA-452 | P1 | fixed（真库并发 IT 3/3） | `WarehouseMonthlyCloseSheetService.updateLine/approve` | updateLine 读 DRAFT 后 approve 可提交 APPROVED，随后 recalcSheetTotals 用旧实体 updateById 把 status=DRAFT 写回，审批锁静默失效 | SheetService:123-131,195-203,249,278；requireSheet:568-573 无行锁/CAS | approve/updateLine 均行锁或条件 UPDATE；0 行立即放弃；补并发 approve/edit 测试与索赔孤儿检查 |
| MA-453 | P1 | fixed（状态机+续跑回归） | `OrderPaymentService.finalizeLiveOrderRefund` / `WeChatRefundReconciler` | 微信退款 PROCESSING 已记 COMPLETED、累加 refunded_cents 并完成券/分账冲正；后续 ABNORMAL 只改 reason+告警，不撤销本地退款及下游冲正 | OrderPaymentService:1294-1305；WeChatRefundReconciler:67-77 | 渠道终态回退必须同步本地退款额、券预算、分账与订单状态；补 PROCESSING→ABNORMAL 全链测试 |
| MA-454 | P1 | fixed（终态 CAS+单测） | `RevenueSplitService.voidSplitOnFullRefund` / `WeChatProfitSharingService.refreshSplitStatus` | 全额退后分账 VOIDED，但刷新端点不排除 VOIDED；微信原单 FINISHED/PROCESSING 会被 applyRemoteState 覆盖为 WECHAT_SUBMITTED，作废态与收入统计复活 | RevenueSplitService:248-256；WeChatProfitSharingService:528-543,595-603 | 刷新对 VOIDED/REVERSED 终态 fail-closed；条件 UPDATE 防回退；补终态刷新测试 |
| MA-455 | P2 | fixed（预算单测） | `CouponService.settleAfterPartialRefund/releasePromotionBudgetIfAny` | 券面额 500、实抵 200 时核销已释放 300；全额退又按面额释放 500，used_cents 被多减 300，可吞掉同活动其他券预算 | CouponService:625-627,663-667,732-744；PromotionService:191-205,241-252 | 全额退按实际抵扣/剩余占用释放；补连续预算金额断言（核销→全额退→其他券） |
| MA-456 | P2 | fixed（事务边界门禁） | `MerchantService.refreshWeChatProfitSharing` | 外层 @Transactional 包裹分账行锁与 `refreshSplitStatus` 微信 GET；网络超时会长期持锁占连接，阻塞退款作废与补偿 | MerchantService:291-307；WeChatProfitSharingService:536-548 | 移除外层事务，HTTP 在事务外，落库走短事务；扩展跨服务事务边界门禁 |
| MA-457 | P2 | fixed（失败传播测试） | `ExternalNotificationDispatcher.sendSms` / `NotificationDispatchListener` | 阿里云模板与 webhook 回退均失败时 dispatcher 只 WARN 不重抛；listener 正常提交 offset 且保留 24h 去重键，Kafka 重试/DLT 均不触发 | ExternalNotificationDispatcher:71-78,109-128；NotificationDispatchListener:45-66 | 渠道失败必须落失败痕迹并重抛；补 dispatcher→listener 集成测试，失败释放去重键 |
| MA-458 | P2 | fixed（先登记+NX+单测） | jiangyi `ModelPushController` / `DeviceWebSocketHandler` / `SessionWatchdog` | 先 sendModelUpdate 后 register；WS updateModelSure 若在两者之间到达，completeByDevice 找不到 pending，10 分钟后 watchdog 将已应用模型置 FAILED 并撤销复核戳 | ModelPushController:65-72；DeviceWebSocketHandler:145-152；SessionWatchdog:156-170 | 先登记后发送或发送/登记原子化；回执早到可缓存/补登记；补交错时序测试 |
| MA-459 | P2 | fixed（最大余数+设备归属测试） | `WarehouseMonthlyCloseService.outboundLineByMovement/restockDetail` | 同一 (outboundId,skuId,batchNo) 多出库行被 Map 最后一行覆盖；每条流水都取末行 remainder，导致上柜数、领而未上和跨设备归属失真 | WarehouseMonthlyCloseService:307-318,356-377 | 同键多行合并并按设备/数量分配 remainder；补同键多行基数测试 |
| MA-460 | P1 | fixed（代码；双实例真库测试通过） | `SysDictBootstrap` / `sys_dict_type`、`sys_dict_data` 唯一键 | 空库双副本冷启动时种子采用先查再插，两个实例可同时读到空集并争同一主键/唯一键；后到实例抛 duplicate key 退出，启动窗口内只剩一半容量 | SysDictBootstrap:52-74,83-107,111-130；V65:2-22 主键/唯一键；2026-11-25 独立 PostgreSQL 两事务均读到 0，随后一个 INSERT 成功、另一个 `sys_dict_type_pkey` 冲突；隔离双副本实测第二实例退出 | 整段种子加 PostgreSQL advisory lock，或类型/数据项全部 `INSERT ... ON CONFLICT DO NOTHING` 并保持 sort 确定性；补双实例同时启动空库 IT，验证两副本均 ready |
| MA-464 | P1 | fixed（部署链+门禁；当前运行态已恢复） | `scripts/deploy-prod.sh` / Prometheus bind mount | 部署解包替换宿主机配置文件 inode，运行中容器仍挂旧 inode；新告警规则已落盘但 Prometheus 继续加载旧文件，SIGHUP 也无法生效 | 发现锚 `da6f089b`；宿主 `alert_rules.yml` inode 5243258/15507B，容器 inode 5243215/14809B；`promtool` 在容器内见 24 条、宿主见 25 条；人工只重建 Prometheus 后规则加载，trade/Alertmanager ID 与时序卷未变。修复锚=当前工作树：部署时显式重建 prometheus/alertmanager，并等待 ready 与规则名加载 | 部署链已在源码修复；`check-operational-p0-p1-contracts` 增 MA-464 负向夹具，`bash -n` 通过；下次真实部署仍需复核监控容器 ID 与规则加载结果 |
| MA-465 | P1 | fixed（运行态+门禁；修复锚未提交工作树） | `infra/monitoring/prometheus.compose.yml` trade 抓取 | 两副本共用一个 `trade-service:8080` static target，Prometheus 无法区分实例；某副本失败时若未被抓取，失败计数与告警可能缺失 | 发现锚 `da6f089b`；两副本各计数 1，但 activeTargets 仅 1 条；改 DNS SD 后两 IP 目标均 up，指定副本 `1→2` 后规则 firing、Alertmanager 收到告警 | trade 抓取使用 `dns_sd_configs` 逐 IP 发现；`check-operational-p0-p1-contracts` 增 MA-465 正向与负向夹具 |
| MA-466 | P1 | fixed（已部署 1db528b2；11-25 补跑 EMPTY 0/0，MA-431 活跃告警 0） | `WeChatPlatformBillProvider` / `ReconciliationService` | 零交易日微信 tradebill 返回 400 `NO_STATEMENT_EXIST`「请求的账单文件不存在」，Provider 用 `get()` 把一切非 2xx 当故障抛异常，对账任务 FAILED 并持续触发 MA-431 告警；资金账单路径（`WeChatFundBillService`）早已把同错误码当空账单 | 2026-11-26 实证：11-25 全天零交易（DB 三表无记录），10:30/14:30/手动补跑均失败，日志 `Caused by: HttpClientErrorException$BadRequest: 400 {"code":"NO_STATEMENT_EXIST","message":"请求的账单文件不存在"}` | Provider 改 `getWithStatus()`：仅微信明确返回 `NO_STATEMENT_EXIST` 时返回空列表，任意 HTTP 404 仍 fail-closed，避免网关/路由故障伪装成零交易；其它错误码带 code/message 抛出。`PlatformBillProviderContractTest` 覆盖契约④⑤⑥（8 用例全过）。2026-11-27 部署 `1db528b2` 后由运营后台重跑 11-25：API 200、`reconId=6` 不变、`completed_at` 更新、平台/本地/差额均 0、状态 `EMPTY`；trade 日志实见 `no statement date=2026-11-25 status=400`，Alertmanager 对账活跃告警 0 |
| MA-467 | P2 | fixed（2026-11-28 货位全链路；真库 IT 3/3） | trade `WarehouseService.adjustStocktake/returnPurchaseStock` / `WarehouseTransferService` / `WarehouseBinService` | 货位账只接通「入库到货位」和 MA-413 的出库/取消腿；整仓盘点过账、采购退货、跨仓调拨发运/收货仍只改总仓 `warehouse_inventory`，不扣减或恢复 `warehouse_bin_stock`。货位入库 5 件后盘点实盘 0（或调拨发运/采购退货 5 件），总仓变 0 而货位页仍显示 5；货位移库还能继续搬动这批不存在的库存。总仓真值仍限制出库，故当前定为 P2 账实/作业错误，非直接超卖资损 | `WarehouseService.java:312-323,334-370`；`WarehouseTransferService.java:143-147,206-210`；对照 `WarehouseService.java:982-1017` 的出库货位扣减与 `WarehouseView.vue:1058` 的「合计可能小于批次库存」承诺。设计沿革：`3466e724`（D28-A4）明确货位是独立局部账、不保证与总仓对账；MA-413 只补出库腿。2026-11-27 本机只读 SQL：`warehouse_bin=0`、`warehouse_bin_stock=0`，尚无实际脏数据，缺陷在启用货位后可达 | 先拍板「货位要做全链路位置账，还是降级为仅出库辅助账」。若做全链路：退货/调拨/盘点必须明确来源货位并在同事务扣减，不能猜；补「同仓+SKU+批次货位合计不得超过总仓」巡检及三条负向测试。若降级：禁止用货位页指导移库/退货，并撤掉易误解的库存展示。关联 MA-413、D28-A4 |
| MA-468 | P2 | fixed（2026-11-28 可用量扣减+预留巡检；定向/真库回归） | trade `WarehouseService.returnPurchaseStock/deductWarehouseStock` / `WarehouseTransferService` / `WarehouseOutboundLineMapper` | 非出库扣减不尊重 DRAFT/PICKED 出库预留：`deductWarehouseStock` 只比较 `inv.quantity >= qty`，采购退货与跨仓调拨发运复用该原语，未扣减 `sumAllocatedQty`。最小例：总仓 10、已规划出库 8，仍可退货 5 或调出 5，账面剩 5<预留 8；后续出库发运报「仓库库存不足」，已拣货/待补货任务被卡住。出库自身消费预留时不能直接套同一判据，需区分「消费预留」与「其它扣减」 | `WarehouseService.java:312-323,383-400,1615-1625`；`WarehouseTransferService.java:143-147`；预留真值 `WarehouseOutboundLineMapper.xml:6-17` 明确统计 DRAFT/PICKED 且未取消行；分配侧 `WarehouseService.java:1465-1467` 已用 `quantity - allocated`，退货/调拨侧没有。2026-11-27 本机只读 SQL：DRAFT 出库 16 单/预留 44 件，当前无 `reserved_qty > warehouse_qty` 组，尚未出现实际阻断 | 在同一总仓批次锁内拆两条语义：出库发运消费自己的预留；采购退货/调拨发运按 `quantity - sumAllocatedQty` 检查可用量，不足即 409 并提示先取消/调整出库。补「总仓 10、预留 8、退货 5 拒绝且库存不变」与「退货 2 成功」成对测试，并覆盖调拨发运；增加 `reserved_qty <= warehouse_qty` 巡检 |
| MA-469 | P2 | fixed（2026-11-28 全行取消判定+作废签收巡检） | trade `WarehouseService.maybeFinalizeOutboundCancellation` / `ReplenishmentService.cancelEmptyTask` | 按设备取消未签收出库时，只要其它设备行已 RECEIVED/PARTIAL，`noOpenHandover` 就为 true，整张出库单被错误置为 CANCELLED。最小例：同一出库单 A 柜已签收、B 柜取消后，A 行仍 RECEIVED/PARTIAL，但单头 status=CANCELLED；后台/导出把真实完成的一腿也显示为整单作废，后续按单状态判断会把它当已作废单。库存数量本身不重复扣加 | `WarehouseService.java:1151-1166`：`noOpenHandover` 只排除 null/READY/IN_TRANSIT，RECEIVED/PARTIAL 反而促成整单 CANCELLED；调用点 `ReplenishmentService.java:1503-1505`。对照 `WarehouseService.java:1344-1351`：正常签收后单头仍为 SHIPPED，交接状态才 RECEIVED/PARTIAL。2026-11-27 本机只读 SQL：CANCELLED 出库 8 单，含 RECEIVED/PARTIAL 行的 0 单，尚无实际脏单 | 只有全部有效设备行都 CANCELLED 才把单头置 CANCELLED；仍有 RECEIVED/PARTIAL 行时保持 SHIPPED，并按全行重算 handover_status（全部 RECEIVED→RECEIVED，否则 PARTIAL）。补「A 已签收+B 取消」与「全部取消」成对状态测试，并加单头 CANCELLED 不得含已签收行的一致性巡检 |
| MA-470 | P2 | fixed（2026-11-28 批次行锁+聚合唯一键；真库唯一键 IT） | trade `ExternalChannelImportService.commit` / `external_channel_flow` | 同一 PARSED 批次并发提交两次时，两个事务都在入口读到 PARSED、各自插入聚合流水，再把同一 batch 行更新为 COMMITTED；`updateById` 还是无条件更新，后到事务不会因状态已变而放弃。V435 的 `(channel_code,period_label) WHERE status='COMMITTED'` 唯一索引只约束不同批次，同一 batch 行更新为同一键不冲突；流水表也无 batch+仓+SKU+操作类型唯一键。结果月结 `flowBySku` 对该批次数量求和两次，盘点/外调/客情用水静默翻倍 | `ExternalChannelImportService.java:302-324` 入口无 `FOR UPDATE`/CAS；`:403-434` 先插 flow 后无条件更新 batch；`V347__external_channel_flow.sql:79-97` 只有主键和普通索引；`V435__external_import_committed_unique.sql:39-42` 只覆盖不同批次的渠道账期。现有 `ExternalChannelImportServiceTest` 只有顺序 `commitRejectsAlreadyCommitted`，无并发/真库用例。2026-11-27 本机只读 SQL：`external_import_batch=0`，尚未产生重复流水 | 入口改为 `findByIdForUpdate`，或先执行 `UPDATE ... SET status='COMMITTED' WHERE batch_id=? AND status='PARSED'` 并以影响行数=1 作为提交权闸；同时给 `external_channel_flow` 增加 `(batch_id,warehouse_id,sku_id,op_type)` 唯一键兜底。补双事务同批次并发 IT：仅一个事务提交成功、流水只一份、另一个 409/回滚。关联 MA-101 |
| MA-471 | P3 | fixed（2026-11-28 显式清空差异原因；定向回归） | trade `WarehouseStocktakeService.updateLine` | 盘点行已有差异原因时，把实盘改回账面数量或显式清空原因，`line.setDiffReason(null)` 后 `updateById` 跳过 null，数据库旧原因仍在。最终出现 `diff_qty=0` 但 `diff_reason` 非空的自相矛盾数据，违反 `StocktakeDiffReason.matchesDirection(0, reason)=false`；不影响库存金额，但追责统计/复核展示会读到过期归因 | `WarehouseStocktakeService.java:208-216`；MyBatis-Plus 无 FieldStrategy，`updateById` 跳 null；`StocktakeDiffReason.java:70-76` 明确零差异不得带原因。现有测试未覆盖原因清空。2026-11-27 本机只读 SQL：`diff_qty=0 AND diff_reason IS NOT NULL` 为 0 行，尚无实际脏数据 | 保存后用 LambdaUpdateWrapper 在 diffReason 为 null 时显式 `.set(diffReason,null)`；补「已有原因→改零差异」和「显式清空原因」两条回归，断言读回 null。关联 M01 清列家族 |
| MA-472 | P2 | fixed（2026-11-28 重名/多仓歧义阻断，预览区分原因；定向回归） | trade `ExternalChannelImportService.resolveWarehouse` / `WarehouseMapper.findFirstActiveByManagerUserId` | 外部导入按人员姓名归仓时存在静默歧义：同名用户查询 `LIMIT 2` 后直接 `findFirst`；即使姓名唯一，只要该用户负责多个 ACTIVE 仓，也按仓号取第一仓。两种情况下整批数量都可能记到错误分仓，月结/外调/客情用水统计随之错归，而预览不会把它列进 unresolvedPersons，运营看不到歧义 | `ExternalChannelImportService.java:280-297`；`WarehouseMapper.java:27-36` 明确多仓取第一；`user_info.name` 无唯一约束，`warehouse_manager` 支持一人多仓。现有测试只覆盖单用户单仓。2026-11-27 本机只读 SQL：重名用户组 0、管理多个 ACTIVE 仓的用户 0，尚无实际错归数据 | 姓名命中 0 个=未归仓，>1 个=歧义；唯一用户但负责多个 ACTIVE 仓同样判歧义，必须在 `personWarehouseOverrides` 显式选仓后才允许 commit。预览清单区分「未找到」与「多个候选」，补同名双用户/一人多仓负向测试和显式覆盖正向测试 |
| MA-473 | P2 | fixed（2026-11-28 仓库行锁后再读负责人；锁顺序定向回归） | trade `WarehouseService.upsertWarehouse/syncManagers` | 仓库编辑先普通读取 warehouse 与负责人集合，随后 `save` 才取得行锁；实体无 version。并发「改名称（managerUserIds=null）」与「改负责人」时，改名称事务会把旧 `manager_user_id` 派生列覆盖回去，而 `warehouse_manager` 已是新集合，造成主责人列与唯一真相不一致；并发两次改负责人则会整表 delete/insert 后写覆盖，先提交的授权被无声撤销。权限判断读集合不受派生列影响，但月结/主责展示及审计前后值会错 | `WarehouseService.java:1989-2026`：读 previousManagers 在 save 前且无 FOR UPDATE；`Warehouse.java` 无 `@Version`；`syncManagers:2061-2070` 整表重写。现有 `WarehouseServiceTest` 只覆盖顺序保存。2026-11-27 本机只读 SQL：`warehouse.manager_user_id` 与 `warehouse_manager` 首行不一致 0 仓，尚无实际脏数据 | 更新入口先 `SELECT ... FOR UPDATE` 锁仓库行，再读负责人集合、校验、保存与整表同步；或给 warehouse 加 version 做 CAS。补双事务「改名称 vs 改负责人」与「两组负责人并发」IT，断言派生列=集合首项、后到请求 409 或明确合并。关联 V412/CB-070 |
| MA-474 | P2 | fixed（2026-11-28 稳定 requestId+仓/操作人唯一键；并发真库 IT 6/6） | trade `WarehouseService.inbound` / `POST /ops/admin/warehouse/inbound` | 手工入库没有客户端请求键/幂等记录，`refNo` 可空且无唯一约束。请求已被服务端提交但响应超时或网络断开时，运营重试会再建一张入库单并再次执行 `addWarehouseStock`，库存和流水同时翻倍；前端 `saving` 只能防同一页面双击，防不住失败后的重试 | `WarehouseService.java:235-266` 每次直接 insert inbound + 逐行加库存；`WarehouseInboundRequest` 只有 warehouseId/refNo/notes/lines；V26 的 `warehouse_inbound.ref_no` 无唯一索引；`useWarehouseEntityDialogs.ts:326-353` 失败后允许原表单重试。2026-11-27 本机只读 SQL：`warehouse_inbound=0`，尚无重复入库 | 请求增加稳定 `requestId`，服务端按 requestId+operator/仓做幂等并回放原 inboundId；或对非空 refNo 建 `(warehouse_id,ref_no)` 部分唯一键并保留明确重复校验。补「首次成功但响应丢失→同 requestId 重试只加一次库存/只留一张单」集成测试 |
| MA-475 | P1 | fixed（2026-11-28 代码+真库 IT 3/3） | trade `SupplierPayableService.pay` / admin `useWarehouseEntityDialogs.savePay` | 后台「付款登记」请求实际不传 `idempotencyKey`，后端也允许 null；服务端已登记但响应超时后，运营重试会再插一条 `supplier_payment` 并再次增加 `paid_amount_cents`，把同一笔线下付款重复核销。数据库唯一索引只覆盖非空 key，挡不住当前 UI 路径；这是资金台账虚增，不是展示问题 | `useWarehouseEntityDialogs.ts:275-280` 只传 amountCents/notes；`PaySupplierRequest.idempotencyKey` 无 @NotBlank；`SupplierPayableService.java:150-159,173-202` null 时直接落新付款；V208 唯一索引为 partial `WHERE idempotency_key IS NOT NULL AND <> ''`。现有测试只覆盖显式 key 重放。2026-11-27 本机只读 SQL：`supplier_payable=0`、`purchase_return=0`，尚无重复付款 | UI 为每次打开付款弹窗生成稳定 requestId，重试原请求必须复用；后端将幂等键设为必填并校验归属/金额一致。不得截断超长 key 造成碰撞；补「响应丢失后同键重试只留一条 payment、paid_amount 只加一次」集成测试 |
| MA-476 | P1 | fixed（2026-11-28 用户拍板拒绝已付退货；真库回滚 IT） | trade `ProcurementService.createPurchaseReturn` / `SupplierPayableService.recordReturn` | 采购退货不检查应付是否已付。已付 100 元后退货 20 元时，`amount_cents` 从 100 降到 80，`paid_amount_cents` 仍为 100，`balance()` 被 `Math.max(0,...)` 截为 0，状态仍 PAID；系统既不生成供应商退款/应收，也不保留 20 元超额信贷，等于供应商应退的钱从账上消失。库存与退货单已真实回滚，形成单边资金损失 | `ProcurementService.java:390-450` 只看订单 RECEIVED/PARTIAL_RECEIVED 与可退数量，不查 payable；`SupplierPayableService.java:251-274` 向下截断 amount 后 refresh/CLOSED；`balance:363-365` 钳 0 隐藏超付；V159 无 `paid_amount_cents <= amount_cents` 约束。现有测试只覆盖未付款退货。2026-11-27 本机只读 SQL：`paid_amount_cents > amount_cents` 为 0 单，尚无实际损失 | 拍板二选一：已付款后退货直接拒绝并提示走退款流程；或支持负余额/供应商应收并生成可追踪退款/credit entry。无论哪种，都不能继续钳 0 静默关闭；补「已付 100→退货 20」真库测试，断言明确拒绝或留下 20 元应收 |
| MA-477 | P2 | fixed（2026-11-28 回放指纹覆盖件装/批次/效期/单价；定向回归） | trade `ProcurementService.createSatellitePurchaseOrder` | 商户采购幂等回放声称校验内容，实际只比对 supplierId + `skuId→orderedQty`，不比对 packQty、批次、生产日期、效期。同一 refNo 下把件装数从 1 改成 24，或换批次/效期后重试，会静默返回旧采购单；用户以为新规格已下单，实际仍按旧规格采购和换算库存 | `ProcurementService.java:195-222`：requestedLines/existingLines 仅 merge skuId+orderedQty；`persistNewPurchaseOrder:861-875` 实际保存 packQty/batch/production/expiry 快照。现有 `createSatellitePurchaseOrder_replaysSameClientRequestNo` 只构造 SKU+数量，未覆盖其它字段。2026-11-27 本机只读 SQL：`purchase_return=0`，采购回放尚无实际错单证据 | 回放指纹覆盖 supplier、每行 skuId、orderedQty、packQty、batchNo、productionDate、expiryDate（服务端目录单价如参与订单快照也应纳入版本判断）；不一致 409 并要求换 refNo。补「仅改 packQty/批次/效期」三类负向回放测试 |
| MA-478 | P1 | fixed（2026-11-28 keyset 游标；真库 501 条 IT） | trade `InventoryLotService.scanExpiryAlerts` / `DeviceSkuLotMapper.findForExpiryScan` | 临期/过期扫描每轮固定取到期日最早的 500 条，但查询状态集包含 ON_SALE/NEAR_EXPIRY/BLOCKED；前 500 条处理后会变成 NEAR_EXPIRY/BLOCKED，下一轮仍满足条件并再次占据同一批 500 条。没有游标/排除已处理批次，后续过期批次可能永久扫不到，保持 ON_SALE 被消费者购买。批量上限不构成安全边界，反而形成饥饿 | `InventoryLotService.java:649-660` 单次 500 无循环；`DeviceSkuLotMapper.java:122-132` 按 expiry_date ASC LIMIT 500，未排除已 BLOCKED/已有 OPEN 任务；`ExpiryAlertScheduler.java:25-35` 每小时重复同一查询。现有测试只验证状态更新不覆盖 quantity，未覆盖 >500。2026-11-27 本机只读 SQL：90 天内有库存候选 0、过期未 BLOCKED 0，尚无实际漏扫 | 改为游标分批直到追平，或扫描优先级只取「状态仍 ON_SALE 且无 OPEN 任务」的候选并把 BLOCKED 排除出限量查询；补 501 条夹具，断言两轮后第 501 条也被 BLOCKED/建任务。增加「最早 500 条长期不消费导致后续过期」监控 |
| MA-479 | P2 | fixed（2026-11-28 OPEN 任务部分唯一键+冲突回读；并发真库 IT） | trade `InventoryLotService.createPullOffTaskIfAbsent/ensureOpenPullOffTask` | 下架任务采用「先查 OPEN 再 insert」，`pull_off_task` 只有主键和普通索引，没有 `(lot_id,status)` 唯一约束。定时扫描与运营手动建任务并发时会各自查到空集并插入两条 OPEN；之后扫描的 `selectOne` 还可能因同 lot 多行 OPEN 抛 TooManyResults，重复任务会造成重复下架/补货作业 | `InventoryLotService.java:706-719,725-755`；V24 建表只有 `idx_pull_off_open(status,device_id)`，无 lot 唯一键；`PullOffTaskMapper.findByLotIdAndStatus:70-72` 使用 selectOne。MA-103 只锁「已存在任务」的消费入口，管不到建单竞态。2026-11-27 本机只读 SQL：OPEN 任务 1，同 lot+status 重复组 0，尚无实际重复 | 对非空 lot_id 建 `(lot_id,status)` 部分唯一索引并改 insert-on-conflict，或按 lot 行锁后重查；`findByLotIdAndStatus` 改列表读取兜底历史重复。补「扫描与手动并发只留一条 OPEN」真库测试 |
| MA-480 | P1 | fixed（2026-11-28 设备锁内重读；真库旧快照 IT） | trade `DataConsistencyService.fixInventoryMismatch/fixInventoryOrphanLot` | 库存一致性修复直接使用巡检记录里的 `actualValue` 旧快照回写汇总，不在设备库存锁内重读当前批次。巡检后若发生销售/补货，旧记录仍可被修复：例如巡检时批次合计 5，随后卖出 1 并同步汇总=4，运营点旧记录的修复会把汇总重新写成 5，凭空造出可售库存。`INVENTORY_ORPHAN_LOT` 虽在修复时重算，但重算与 upsert 之间也无设备锁，存在同类竞态 | `DataConsistencyService.java:1920-1931` 用 consistencyRecord.actualValue 直接 UPDATE；`:1934-1956` 查 lot 后直接 upsert；`applyFix:1584-1587` 无新鲜度/设备锁校验。MA-124 只防 FIXED 重放，未防「巡检后业务已变化」。2026-11-27 本机只读 SQL：INVENTORY_MISMATCH 仅历史 FIXED 25 条、当前汇总≠批次组 0，尚无实际幽灵库存 | 修复入口按 deviceId 获取设备库存锁，锁内重算当前批次合计并对比记录快照；若已变化则拒绝修复并要求重新巡检。两条库存修复都走 `InventoryLotService.syncAggregateInventory` 同源原语；补「巡检 5→销售到 4→修复旧记录」竞态测试，断言汇总仍为 4 |
| MA-481 | P3 | fixed（2026-11-28 V528 仅清理无分配/流水的 PO-DEMO-001；不伪造收货） | dev 演示采购单 `PO-DEMO-001` / `purchase_receive_allocation` | 本地 dev 有一条真实不变量偏差：采购行 line_id=1 已收 120 件、pack_qty=1，但收货分配台账 0 行；也没有对应 PURCHASE_RECEIVE 流水。根因是 V222 演示种子直接写 RECEIVED 订单和行，未走收货服务；V510 只能从 warehouse_movement 回填，因此跳过。当前退货会 fail-closed 报「收货分配缺失」，不会误扣库存；V344 生产演示清理会删除该单，所以不构成生产资损 | 2026-11-27 只读 SQL：`purchase_order_line line_id=1 / PO-DEMO-001 / expected=120 / allocated=0`；V507/V510 均已成功；V222:218-230 为种子来源；V344:120-130 生产删除该单。其余跨表检查：总仓流水、货位上限、出库预留、在途交接、应付流水、月结公式、RECEIVED 调拨数量均为 0 异常 | dev 清理脚本删除该演示采购单，或补一套一致的演示收货流水+分配；不要直接补一条无来源分配来掩盖。新增 dev 种子不变量检查：RECEIVED/PARTIAL_RECEIVED 采购行必须满足 `received_qty*pack_qty = Σallocation.received_qty`。关联 MA-451 |
| MA-482 | P1 | fixed（代码+定向回归；已合并 dev） | trade `SettlementOrderFinalizeService` / `SessionExpireService` / `ChargePendingReconciler` | 渠道已扣款但 finalize 失败的会话可能被超时任务建成「暂未扣款」争议。prepare 阶段已把订单置 PAID 并提交，但 session.orderId 要到 finalizePaidSettlement 才绑定；若分账等 finalize 步骤失败，会话留在 SETTLING 且 orderId 为空。ChargePendingReconciler 可把订单补成 PAID，却不会回绑会话；10 分钟后 SessionExpireService 不查订单/扣款痕迹，直接按「识别超时，本次暂未扣款」建争议单。结果真实已付款订单同时挂开放争议，后续可能被免单/再退款 | `SettlementOrderFinalizeService.java:149-155,199-201`；`SettlementSplitBoundaryTest.java:84-94` 已钉住 charge 后 finalize 失败；`UnpaidOrderService.java:595-623` 对账只 finalizeCollected，不绑会话；`SessionExpireService.java:247-355` 对 SETTLING 无订单/CHARGE_PENDING 检查并写死未扣款文案。2026-11-27 只读 SQL：DISPUTED 且存在 PAID/PARTIAL_REFUNDED 订单且 fail_reason 含「暂未扣款」=0，尚无实际病例 | SETTLING 超时升级前按 session_id 查订单和 CHARGE_PENDING：有订单/在途扣款时不得走「未扣款」争议，应转人工核对已扣未记账或绑定补收口；finalize/reconcile 成功后必须回绑 session.orderId。补「charge 成功→finalize 失败→对账 PAID→超时」全链测试，断言不生成未扣款争议 |
| MA-483 | P2 | fixed（2026-11-28 生命锁心跳+按会话反查订单；定向回归） | trade `SessionService.runWithSessionLifeLock` / `SessionSettleService.completeAsyncRecognition` | 会话生命周期锁固定 60 秒、无心跳，却包住整个识别结算与渠道 HTTP。内层 session:settle 锁有续租，但不会续外层 session:life；渠道超过 60 秒后外层锁易主，运营强杀/超时任务可进入。强杀时 session.orderId 尚未绑定，CHARGE_PENDING 与已产生订单两道闸都看不到，可能把 SETTLING 置 CANCELLED，而原请求随后仍扣款并收口，形成已付款+已取消会话 | `SessionService.java:633-645` 固定 tryLock(60,5) 无心跳；`SessionSettleService.java:151-169` 生命锁内调用结算；`SettlementOrderFinalizeService.java:97-123` 渠道 HTTP 位于 prepare 与 finalize 之间；`SessionService.java:437-464` 强杀只靠 session.orderId 查闸。当前无 SETTLING 会话或对应异常单 | 给 session:life 加与 session:settle 同款心跳，或把生命锁缩小到每个短事务/状态迁移，渠道 HTTP 期间只持 settle 锁；强杀前再按 session_id 反查订单与扣款痕迹。补「渠道阻塞 65s→强杀/超时并发」测试，断言锁仍被持有或操作被拒绝 |
| MA-484 | P3 | fixed（2026-11-28 REFUND_KEPT 移至 finalize；失败重试只留一条） | trade `SettlementWaiveRefundService.buildWaiveRefundPrep/applyWaiveInventoryPolicy` | 仅退款不回库的 REFUND_KEPT 零数量审计在 prepare 事务就写入，早于渠道退款。退款失败或响应丢失后重试会再次 prepare 并再写一条同 orderId 的 REFUND_KEPT；库存数量不变，但审计流水重复，按流水统计「仅退款件数/次数」会虚增 | `SettlementWaiveRefundService.java:102-125,180-202` 在 prepare 调 recordRefundKeptGoods；`InventoryLotService.java:485-499` 每次直接 insert，无订单+SKU 幂等；full waive 无 partial refund 的 prepared 指纹保护。2026-11-27 只读 SQL：REFUND_KEPT 总行 0、同 ref_id 重复 0，尚无实际重复 | 把 REFUND_KEPT 移到 finalizeWaiveRefund 与 REFUNDED 同事务，或按 orderId+skuId+batchNo 做幂等 upsert/查重；补「退款失败→同参重试只留一条 REFUND_KEPT」测试。关联 MA-045 退款重试族 |
| MA-485 | P1 | fixed（代码+定向回归；已合并 dev） | trade `SettlementPartialRefundService.partialRefund/resumeLocalPartialRefund` / `OrderPaymentService.findCompletedRefundByFingerprint` | 组合支付（渠道腿+余额腿）按行部分退的重试指纹只返回一条 COMPLETED 退款流水，且该流水金额是单腿金额，不是总退款额。渠道腿通常最后写入，因此重试拿到 channelAmt：若本地 prepare 尚未跑，`completed.amount != refundCents` 后同键重放被 409，钱已退但本地行/状态/分账未收尾；若 prepare 已跑，catch 用 channelAmt 调 resume，返回给调用方的退款额小于真实退款额。自动 RefundResume 上下文虽存总额，但人工/同步重试路径仍复现 | `SettlementPartialRefundService.java:79-118,153-190`；HEAD `OrderPaymentService.java:966-983` 按指纹取最新一条、不聚合各腿；`:1274-1288` 余额腿写 base:BALANCE、渠道腿写 base，两条金额分别为 balanceLeg/channelAmt；`:1384-1387` 渠道流水只累加 channelRefundCents。现有 `OrderPaymentComboRefundLedgerSqlIT` 只测 prepare 拆腿，未测部分退失败重试。2026-11-27 只读 SQL：组合单 0、指纹部分退流水 10，尚无实际病例 | 指纹查询改为返回同指纹全部 COMPLETED 腿并校验/汇总金额，或从 refund_context 读取调用方传入的总額；重试一致性判据必须用「请求总额」而非最新单腿金额。补「组合单退 500=渠道400+余额100→finalize 失败→同参重试」IT，断言只本地收尾一次、返回 500、不再 409/不少退 |
| MA-486 | P1 | fixed（代码+定向回归；已合并 dev） | trade `WalletEngine.reverseCreditAllowNegativeIfPresent` / `MerchantWithdrawService.finalizePayout/finalizeFromChannel` | 分账冲正允许余额扣成负数，但不检查也不调整 frozen。若商户余额 100、提现冻结 100，退款冲正 100 后余额=0、frozen=100；提现渠道已出款后 `consumeFrozenSplit` 因 balance<gross 抛 412，@Transactional 把 PAID/钱包扣减一起回滚，单据留在 PAYING，形成「渠道钱已出、本地资金账未扣」的资损。同步打款与回调/查单两个终态入口都复用该消费原语 | `WalletEngine.java:273-294` 直接 balance-amount、frozen 原样写回；`:392-425` consume 要求 balance>=gross 且 frozen>=gross；HEAD `MerchantWithdrawService.java:807-825,868-905` 先 CAS PAID 再 consumeFrozenSplit，异常会回滚终态。当前无 frozen>balance 账户、无 PAYING 单，尚未实际发生 | 冲正前若 frozen>0 必须拒绝/转为人工处理，或在同一钱包锁内按明确规则释放对应冻结并留痕；渠道出款后的资金扣减应使用独立、不可因余额不足回滚的已出款账本处理。补「余额100+冻结100→分账冲正100→提现成功回调」测试，断言不出现 PAYING 钱已出 |
| MA-487 | P2 | fixed（2026-11-28 主体实现；11-29 补确认竞态锁与提交前持锁；定向 11/11；未部署） | trade `RevenueSplitService` / `MerchantSettlementBillAdjustmentService` / `MerchantFinanceService` | 已 CONFIRMED 月结被冻结，但跨月退款/补差只改 split，原账单永久虚高且无调整链 | 原 `MerchantSettlementBillService` 仅注释提到调整单，无实体/服务/入口；当前尚无实际错账 | V529 新增独立不可变调整单与追加审计，引用原 bill、正负金额、原因和来源；退款/补差在 split 变更前生成 PENDING 调整，复用 `SETTLEMENT_BILL_ADJUSTMENT` 审批链，终审通过才计入原月结净额；同键重放不新增、内容冲突 409，申请/审批校验权限与商户范围且禁止自审。单测覆盖跨月、幂等、审批与越权；真库 IT 覆盖不可变触发器、唯一键和汇总；admin 新增「月结调整单」查询/申请/审批页，OpenAPI 统一 regen；11-29 补：生成调整单与月结重建共用 `settlement-bill:rebuild:<month>` 锁，两处锁均持到事务提交，关闭“读到未确认→并发确认→漏调整”窗口；尚未部署 |
| MA-488 | P1 | fixed（11-29 补在途/失败兄弟片状态收敛；定向 9/9；未部署） | trade `BalanceRefundService.runChannelSlices/markRefundFailedAndReverse` | 余额退款多切片执行中，前一切片返回 PROCESSING/UNKNOWN（钱在途）、后一切片确定失败时，失败路径把 `req.amount - succeededCents` 全部冲回余额，并把所有非 SUCCEEDED 切片标 FAILED，其中包含仍在途的前一切片。若前一切片随后渠道成功，用户已拿回余额，又会收到渠道退款；后续 `confirmChannelSliceSuccess` 还因切片已 FAILED 拒绝确认，形成双退且无法自动收敛 | `BalanceRefundService.java:437-497` processing 与 failure 可同时存在；`:685-719` reverseCents 只扣 succeeded，未排除 processing，并把 processing 标 FAILED；`:521-535` 仅 PROCESSING 可确认成功。现有 `BalanceRefundSliceProbeTest` 只覆盖单切片三态，未覆盖「processing + 后片失败」。2026-11-27 只读 SQL：余额退款申请 1 条 PENDING_REVIEW、切片 0，尚无实际病例 | 失败冲回必须按切片状态计算：只冲回确定 FAILED/NOT_FOUND 的金额，PROCESSING/UNKNOWN 保持扣款并在途；有在途切片时申请保持 PROCESSING，不得整体 FAILED。回调成功仍可确认在途片。补两切片「S1 PROCESSING + S2 FAILED」测试，断言只冲回 S2、S1 后续成功不双退；11-29 再补兄弟片状态收敛：在途片成功且有失败兄弟片时转 PARTIAL 保留续退入口，一片失败但仍另有在途片时保持 PROCESSING，禁止提前重划切片 |
| MA-489 | P2 | fixed（45971670；定向/全量测试） | `OpsAlertDispatcher` / `PaymentService` / `OrderPaymentService` | 取消充值补入账、充值退款异常、全额退款发票红冲、退款痕迹耗尽等运营告警仍在业务事务内同步外呼；回滚前可能误报，慢 Webhook 会拉长订单/充值行锁 | 审计定位：`PaymentService.doCreditRecharge`、`OrderPaymentService.prepareOrderRefund/finalizeLiveOrderRefund/markRefundFailed`；两服务共 9 处同构调用 | 统一改 `sendAfterCommit`：有真实事务只注册提交后回调，无事务立即发送；回调异常隔离。`OpsAlertDispatcherTest` 钉未提交不发、提交后发、异常不冒泡；支付/退款定向回归通过 |
| MA-490 | P2 | fixed（代码+全量测试；未提交） | `NotificationService` / `NotificationDispatchOutboxService` / `notification_log` | 通用通知站内信无稳定 client_msg_id，重放会重复落库；outbox 虽已有稳定键，但拿锁前读状态，两个提交后回调可同时发送 | `NotificationService` 原随机/空 client_msg_id；V514 仅普通索引；`dispatchRow` 锁内未重读 | 站内信使用 `inapp:`+128 位语义键并 `INSERT ON CONFLICT DO NOTHING`，V521 建 partial unique；outbox 键按受众/人/商户/模板/业务类型/业务 ID 收敛，无 bizId 才退回文案；锁内重读 SENT。重放、文案变化、并发回调测试通过 |
| MA-491 | P2 | fixed（45971670；定向测试） | `ExternalNotificationDispatcher` / `AliyunSmsSender` | 微信成功、短信失败时整包重试会重复发微信；阿里云超时/5xx/响应不明确后直接回落 webhook，可能同一条短信双发 | `dispatchSuccessful` 整包重试；`sendViaAliyunTemplate` catch 所有异常后 return false | 按 channel+clientMsgId 查询 SENT 日志，仅补发失败渠道；阿里云区分明确拒收与结果不明确，仅拒收可回落 webhook，超时/5xx/非 JSON 保持原渠道重试。部分渠道重试、模糊超时不回落、明确拒收回落三组测试通过 |
| MA-492 | P2 | fixed（45971670；门禁/定向测试） | `MerchantDailyReportNotifier` / `MerchantDailyIncomeNotifyScheduler` | 服务号日报分支不检查业务总开关；微信发送 false 后不落 FAILED，调度仍记 SUCCESS，运营无法区分未发与失败 | `officialReady` 只看服务号模板；失败直接 continue；`sentToday` 未限定 SENT，补失败日志后还会挡重试 | 服务号与小程序都受 `enabled` 控制；返回 sent/failed/skipped，失败落 FAILED 且只对 SENT 去重；早间任务按失败人数落 FAILED。日报门禁扩到 55 项断言，含开关绕过、失败无日志、假成功、失败挡重试负向用例 |
| MA-493 | P1 | fixed（f224a72c；定向/全量测试） | `NotificationDispatchProducer` | 异步 Kafka 发送丢弃 `CompletableFuture`，Broker 拒绝/超时仍打印 published；outbox 会把消息标 SENT，通知永久丢失。仅在 `notify.async-enabled=true` 时可达 | `NotificationDispatchProducer.java:28-34` 原实现 send 后立即 log，不等待 Broker ACK | `publish` 同步等待 ACK，默认 5 秒超时；中断恢复线程标记，Execution/Timeout/序列化/运行时失败全部抛给 outbox 记 FAILED 并重试。新增生产端测试覆盖 ACK 成功、Broker 失败、超时 |
| MA-494 | P1 | fixed（f224a72c；定向/全量测试） | `NotificationDispatchListener` / Redis 去重槽 | 先占 24h 键再投递；进程崩溃或释放失败后，重投被当重复消息正常 ACK，既不重试也不进 DLT。旧键只有“存在=已处理”单态，无法区分处理中与已完成 | `NotificationDispatchListener.java:45-82` 原 `setIfAbsent("1")` + 失败 `delete`；删除失败仅日志，offset 仍提交 | 改 owner UUID + `PROCESSING`(5min)/`DONE`(24h) Lua 状态机：仅 DONE 跳过；PROCESSING 未过期抛错触发 Kafka 重试/DLT；TTL 到期可重新抢占；markDone 原子延长 TTL；release 用 owner CAS，旧请求不能删新请求槽。8 个监听器用例覆盖首次、重复、处理中、失败释放、释放失败、markDone 失败、claim 失败 |
| MA-495 | P1 | fixed（f84a82c3；全量测试/预检通过） | Flyway `V516–V518` / 测试服务器 `flyway_schema_history` | 本批迁移推送后，另一会话已将 `V516 shopping_session_physical_open_confirmed` 部署到测试服；本批也占用 V516，直接部署会 checksum 冲突。若删掉对方文件还会触发已应用迁移本地缺失 | 服务器实测 `515 official identity multi role binding`、`516 shopping session physical open confirmed checksum=313295881`；本批 V516–V518 尚未在目标服务器应用 | 本批迁移纯内容顺延为 V519–V521；原样补回服务器已应用 V516；不可变性门禁只对精确 from/to 且内容不变的未应用迁移开放例外，编号门禁只对已应用低号精确登记开放例外；负向用例验证错目标/删除/内容变化仍红 |

| MA-496 | P1 | fixed（2026-11-29 部署 `4787ca8a` 并重跑 `reconId=8`：MATCHED 2/0、diff 0） | trade `WeChatBillCsvParser` / `ReconciliationService` / `PaymentOperationMapper` | 微信 ALL 型交易账单的 `REFUND` 行把退款金额放在 0 基第 16 列，当前解析器固定读第 12 列「应结订单金额」；退款行该列为 0，导致渠道账单少记退款本金。2026-11-27 对账 ID 8 实证：平台 +100、本地账本 0、差额 +100、未匹配 1；原始账单明确 `REFUND/SUCCESS`、退款金额 1.00。跨期充值退款还引用原充值单号，旧单号不在当日充值集合，也会造成假未匹配 | `WeChatBillCsvParser.java:35-54`；`payment_platform_bill_line line_id=7 raw_detail`；`payment_operation RECHARGE_REFUND BR3-S1 rechargeOrderId=1795485933600304532723` | 退款行改读第 16 列并记负向金额；对账匹配集合加入窗口内充值退款的原充值单号，支持跨期退款；补解析负向金额与跨期单号匹配测试。2026-11-29 重跑 `reconId=8` 已 MATCHED：platform/ledger/diff=0、matched 2/unmatched 0、明细 2 条，审计 `RECON_RUN_MANUAL` 落库 |

| MA-497 | P2 | fixed（已部署 `82355ee6`；WAIVE 通知重试 SENT） | 微信服务号售后/提现失败模板 / `ExternalNotificationDispatcher` | 2026-11-28 真实售后结案后用户收到通知，但只有订单编号、商品名称、订单金额，没有处理结果。模板 `const7` 传完整结果说明仍 47003；提现失败 `const4` 的「备付金不足/银行卡拒收」也未过审。实测微信已过审枚举可发：售后「处理中/已退款/已关闭」，提现失败「账户信息有误/其他原因」；「提现次数超限」已添加但未审核，接口仍 47003 | `ExternalNotificationDispatcher.java:240-270`；热修复 `82355ee6` 已部署 trade 双副本；WAIVE outbox 重试后 `WECHAT_OFFICIAL/SENT`（2026-11-28 22:14:28）；提现首次备付阻塞只登记不通知，符合 1 小时后重试设计 | 保留模板：售后 KEEP/ADJUST/CONFIRM→已关闭，WAIVE→已退款，新建→处理中；提现失败账户/银行卡→账户信息有误，其余→其他原因；次数枚举审核通过前不得直接下发。补映射回归 46/46 与真机重试验证 |

| MA-498 | P1 | fixed（已部署 `7f999465`；2026-11-30 真机 no-pull PASS） | jiangyi-gateway `DeviceReportController.openDoubleDoorError` / `CommandTracker` | 设备回 `openDoubleDoorError {orderNo:null,doorPosition=D}` 并语音提示「设备维护中」时，网关只记审计日志；此前解锁 ACK 已把会话推进到 SHOPPING 且 `physical_open_confirmed=false`，页面误显「门已开」，会话卡住并冻结 ¥20。2026-11-30 09:24 真机实证：门实际未开、无订单/扣款/库存变化，账户 frozen=2000；人工按 pullFailed 回收后释放 | `DeviceReportController.java:473-478` 原实现只 log；`DeviceWebSocketHandler.java:163-170` ACK 完成 OPEN tracker；`SessionOpenService.java:139-148` 已有 pullFailed 守卫但网关未调用。会话 `1796001854335575988211` | 网关按设备保留 15 秒最近 OPEN 会话索引；无 orderNo 的拒绝报文反查并 `postOpenFailed(...,pullFailed=true)`，成功后出队。trade 既有守卫保证已物理开门/非消费者会话不被误杀。`CommandTrackerTest` 15/15、`DeviceAuthIT` 16/16、网关 verify 178+26 全绿；静态契约门禁新增 4 条负向。16:37 真机开门不拉门：会话 `1796027834970587844644` 自动 FAILED、physical_open_confirmed=false、PREAUTH_RELEASE 2000，冻结归 0，无订单/扣款/库存变化 |

| MA-499 | P2 | fixed（代码+3 条回归；待部署） | admin `DeviceDetailView` 商品卡片覆盖价输入 | 设备详情商品卡片直接把 `overridePriceCents` 绑到 `el-input-number` 且 `precision=0`，没有“元”单位标注；运营输入 `300` 会被当作 300 分保存（¥3.00），与旁边 ¥2.50 基准价展示极易误读。专门「点位定价」卡已正确做元→分换算，此卡片漏对齐 | `DeviceDetailView.vue:473-483` 原实现；`DevicePricingCard.vue:34-53` 为正确范式；2026-11-30 真机覆盖价 300 分落库并完成购买 | 商品卡片改为 `centsToYuanNumber` 回显、`yuanToCents` 写回、`precision=2`，placeholder 标“覆盖价（元）”；新增 3 条源码契约回归，admin 全量 164/164 与生产构建通过。待部署后浏览器复验 |

| MA-500 | P1 | fixed（代码+16 项定向测试；待部署复测） | trade `DevicePresenceService.setWsPresence` / `markStaleDevicesOffline` | 将邑柜 WS 断开时只把 `device_info.online_status` 改为 OFFLINE；离线巡检只扫描 ONLINE 候选，导致已经 OFFLINE 的 WS 柜永远不创建 `DEVICE_OFFLINE` 异常、不发商户/运营通知。2026-11-30 18:09:46 真机离线，至 20:24 已超过 2 小时；`device-presence` 每分钟 SUCCESS 但摘要恒为“标记离线 0 台”，当天异常记录 0、未决 DEVICE_OFFLINE 0 | `setWsPresence(false)` 原实现只写状态；`markStaleDevicesOffline` 原实现仅处理 ONLINE→OFFLINE | 新增 `findOfflineUpdatedBefore`，巡检对持续离线超过阈值的 WS 柜补报 `DEVICE_OFFLINE` 并走现有通知冷却；瞬时断网仍不立即告警。`DevicePresenceServiceTest` 15/15、`DevicePresenceConcurrencyTest` 1/1、trade 全量 3814/3814。待部署后验证存量离线柜补报、开机自动结案与异常工单链 |

> ✅ **2026-11-28 不可变月结调整单（MA-487）**：用户拍板实现独立调整单。V529 新增调整/追加审计表与数据库不可变触发器，退款/补差自动生成待审批调整，财务终审通过才进入原 CONFIRMED 月结净额；新增 ops 查询/申请/审批 API 与 admin「月结调整单」页面，商户月结 DTO 增加已审批调整与净额。尚未部署。

> ✅ **2026-11-29 WA-001～005 / MA-487～488 复核修复**：提现回调改走 `self.finalizeFromChannel` 启用事务；按行退款新增稳定 `clientRefundId`，前端持久化待请求号，查询/幂等/续跑按操作号隔离，合法同 SKU 同数量第二次退款不再被第一次吞掉；新增通知 DLT 终态监听与 `NOTIFICATION_DLT` 告警，Kafka 门禁区分业务主题重抛与 DLT 告警后 ACK；WS 每条上行和下行前复核 token 过期/吊销/绑定状态，失效立即关闭；设备 `forms=[]` 不再绕过空车策略，生产默认进争议；MA-488 补在途/失败兄弟片状态收敛；MA-487 生成调整单与月结重建共用账期锁并持锁到提交。trade 全量 3735/3735、gateway 全量 186/186、shared-types build、admin/consumer type-check、退款契约、两端生产/开发构建及完整 `check:audit-gates` 190 引用通过；尚未部署。

> ✅ **2026-11-28 货位全链路位置账（MA-467）**：用户拍板做全链路位置账。V524 为退货、调拨、盘点、报损和库存流水增加货位来源/目标字段；退货必须显式 sourceAllocationId+sourceBinId，调拨发运/收货分别显式 fromBinId/toBinId，盘点按货位拆行并保留无货位历史只读行，仓库报损同样必须选货位。总仓与货位在同事务同减同增，错仓货位 fail-closed；真库 IT 3/3 验证退货、盘点与错仓拒绝，admin 增加来源/目标货位选择。迁移与代码尚未部署。

> ✅ **2026-11-28 第二批资金/库存 P1 修复批次（MA-475/476/478/480）**：MA-475 供应商付款改为前后端稳定幂等键、服务端行锁内回放与 `ON CONFLICT DO NOTHING`，真库顺序重试/并发重试均只留一条付款；MA-476 按用户拍板拒绝任何已付款采购退货，真库验证库存、收货分配、退货单与应付流水全部回滚；MA-478 改 `(expiry_date, lot_id)` keyset 游标连续追平，真库 501 条证明后续过期批次不再饥饿；MA-480 两条库存修复统一持 `inv:<deviceId>` 锁并在锁内重读批次合计，旧快照变化即拒绝，真库验证汇总保持销售后的新值。源码提交 `f6e41263`，竞品对照 CB-089～091，契约门禁 `check-operational-p0-p1-contracts` 同批扩展。

> ✅ **2026-11-25 代码修复批次**：MA-422/423/424/425/426/427/429/430/431/433/434/437/442/443/444/445/460 已改代码并有定向测试、隔离真库/双后端或浏览器 computed style 验证；新增 `check-operational-p0-p1-contracts` 与 `check-early-defect-contracts` 门禁。状态中的“待部署/待运行态”仍须在目标栈复测，不能把本地通过外推为上线通过。

> ✅ **2026-11-25 残留修复批次（MA-449–459）**：已三方合并回主工作树；主树 trade-service 全量单测 **3520/3520**、jiangyi-gateway **172/172**，退款/采购/月结真库 IT **10/10**；`check-ma449-459-contracts` 扩展至 MA-463（1 正向 + 18 负向 + 1 注释反例），状态 CAS、并发声明、事务边界、回调契约、Mapper XML、Docker 测试接线门禁均通过。新增 V510/V511/V512：采购收货分配回填、退款续跑上下文、`payment_operation.status` 16→32（`REFUND_PROCESSING` 实长 17）。**未提交、未推送、未部署**；运行态仍需在目标栈复测。

> ⏳ **待配置前置检查（非已修缺陷，不占 MA 号）**：商户日报微信模板 `WECHAT_MERCHANT_DAILY_REPORT_TEMPLATE` 在 `infra/.env.production` / `.env` **均未配置**（`application.yml:224` 默认空，`MerchantDailyReportProperties.configured()==false` ⇒ `MerchantDailyReportNotifier:109` 跳过，当前生产微信日报从未发出）。用户复核 P2② 提示：微信**一次性订阅一次授权只能发一条**，若该模板是一次性订阅（零售类通常拿不到长期订阅），配了模板后第一天发成功、之后每天 43101，而 `MerchantDailyReportNotifier` 只记 WARN、调度摘要显示「送达 0 人」，商户端无提示（页面 `notify.vue:95` 却写「每日推送」）。**配置模板前必须**：①确认模板在微信公众平台是长期订阅（是→直接用）；②若一次性→商户端启动时补授权请求，**或**把 `notify.vue:95` 文案改为「每次授权推送一条」，避免承诺无法兑现。模板类型只能从微信后台查，代码无法判断。


> **S9 证据补正（2026-11-16）**：D 类 **41 个端点** = P2 16 个端点（9 个条目，MA-301..309）+ P3 25 个端点（MA-310）；此前把「P3 32」当端点数属条目/端点混算，按本行现算为准。剩余未归因是 B/C 解析器盲区与语义豁免，不是审计缺失。
> **B 解析器收紧（2026-11-16）**：provider 访问器链（含换行/2 级聚合器）→ +15；同名重载 all-bodies + `this.private(...)` + 失败路径类派生修正（有业务审计的类不再整类排除）→ +11；OpsRbac assignRoles/assignMerchants 经人工复核显式归因（服务层 `replaceUserRoles`/`assignMerchants` 直接 `appendLog`，锁 lambda/重载解析盲区；名单 2 条 + 钉测，非泛化豁免）→ +2。gate **477/332/145**；**S9 B 清零**，C 19 语义豁免仍显式在册。：本表已占用 **MA-262…MA-300**（R23 合并轮补登 33 条 + 修复期新发现 MA-295/296/297/298/299/300）。第三路对抗验证报告 EXT1 §6 的「保留段 MA-280…299」有 8 个号与本表重叠（如 MA-280：本表=mp-scoped-hash，EXT1=提现二次解冻）⇒ **EXT1 让号到 MA-295 起**；其 `R23I-01…22` 一律读作四端轮 `R23Q-01…22`（`R23I-*` 在独立轮旧编号里另有含义）。
>
> **同族关联总览（防重复排期）**：
> - 数据范围越权族：MA-263/264/265/277 ↔ **MA-068 家族**（已按 `requireDeviceAccess` 修过同类）⇒ 修复批 1 应同时落静态门禁，否则复发第 4 次。
> - 视频权限口径：MA-263 ↔ **AU-062**（`AUDIT_LEDGER_2026-10-13.md`，列表侧对象键，待 DC-11）。
> - 退款链：MA-269 ↔ **MA-088**（幂等键/顺序重投）；MA-270 ↔ **MA-124**（同一 fix 端点）。
> - 数字漂移族：MA-261/MA-290 + MA-226（已 fixed）。

> **2026-11-22 复核不成立撤账（后台复核报告两条，HEAD 实读证伪）**：①「V485 回填直插可空 merchant_id 进 NOT NULL」——现 HEAD 回填 SQL 已带 `COALESCE(o.merchant_id,'UNKNOWN')`（V485:43），且 prod 11-19 起多次部署 trade healthy 证明迁移已应用无撞；②「validateFundKeyValue 溢出绕过天花板」——S3-3b 单源化后走 `YuanFen.toCents`，其内部是 `movePointRight(2).longValueExact()`（YuanFen.java:31），截断转换已不存在。

## 2026-12-05 UI 审查新发现（消费者端公告详情 404 死路）

| ID | 级 | 状态 | 端/页面 | 一句话 | 源码定位 | 修法建议 |
|----|----|------|---------|--------|----------|----------|
| MA-501 | P2 | fixed（2026-12-05：shared-uni `notFound` 分型一处修两端 + 4 例钉测） | consumer-mp `pages/announcements/detail`（公告详情） | 带 id 打开一条服务端不存在的公告时，页面给「公告不存在」+「重试」，而重试读的还是同一个 id ⇒ 必然再 404；MA-035 只收了「没带编号」那一侧 | `clients/consumer-mp/src/pages/announcements/detail.vue:6-12`；`packages/shared-uni/src/announcements.ts:98-110`（`missingId` 判定单点，两端共用） | 把「缺参」与「服务端 404 / 已下线」分开：404 时给「返回公告列表」或指路文案，不给重试；改 `packages/shared-uni` 后须重烤 dist（`check:shared-dist-fresh`） |

### MA-501 明细

- 级别/状态：P2 / **fixed（2026-12-05，shared-uni `notFound` 分型一处修两端 + 4 例钉测）**
- 端与页面：consumer-mp `pages/announcements/detail`（微信端实测；支付宝端同源码同页，未单独取图）
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / `12ac3260`
- 环境：微信开发者工具 + `miniprogram-automator`（`cli auto --project` 指向消费者壳，`--auto-port 9421`）；注入消费者 token 后 `reLaunch`；API 指向 `https://cabinet.easygovm.com`
- 复现步骤：
  1) `GET /api/v2/announcements/9900000001` → **404** `{"code":404,"message":"公告不存在"}`（远端公告表 0 条，该 id 属本地环境造数）；
  2) `reLaunch('/pages/announcements/detail?id=9900000001')` → 页面显示「公告不存在」+「重试」；
  3) 点「重试」→ `load(9900000001)` 仍是同一 id，结果不变，永远 404。
- 期望 / 实际：不可恢复的 404 应给「返回公告列表」或指路（与 MA-035 的缺参分支一致）/ 实际给「重试」，按钮承诺做不到
- 证据：`docs/module-audit/evidence/RUI01-consumer-announcements-detail-404-retry.png`（详情 404 + 重试）；`docs/module-audit/evidence/RUI01-consumer-announcements-list-empty.png`（列表空态，佐证问题不在列表数据）
- 源码定位：`clients/consumer-mp/src/pages/announcements/detail.vue:6-12` 的 `v-if="!missingId"` 分支；`packages/shared-uni/src/announcements.ts:98-110` 的 `missingId` 只在「未传 id」时置 true
- 判级依据：不涉资金/数据/主流程阻断，属「文案与交互承诺不符」类体验缺陷 ⇒ P2（`docs/module-audit/README.md` 级别表「P2 体验/样式/文案缺陷」）
- 关联：**MA-035**（同族；上一轮只覆盖「没带公告编号」，本条补「带了 id 但服务端不存在/已下线」）。两端共用 `useAnnouncementDetail` ⇒ 改一处修两端
- 修复记录：2026-12-05，执行人：WorkBuddy AI。判据单点落在两端共用的
  `packages/shared-uni/src/announcements.ts` `useAnnouncementDetail`：新增 `notFound` ref，
  catch 里读 mp 请求层挂在错误对象上的 `status === 404`（`createMpApiError` 实锤）置位，
  load 重开时复位；404 ⇒ notFound=true（不可恢复），非 404（网络/5xx/无 status）⇒ false（保留重试）。
  两端 UI 各自消费：consumer-mp `detail.vue` 404 分支换「该公告可能已下线，可返回列表查看其他公告」
  +「返回公告列表」按钮、隐藏重试（与 MA-035 缺参分支同构）；merchant-mp `detail.vue` 的
  `error-state` 同步 `:show-retry="!missingId && !notFound"` + 指路文案 + slot「返回公告列表」（新增 `goList`）。
  注：shared-uni 无 dist（exports 直指 src），无需重烤；`check:shared-dist-fresh` 跑过确认。
  钉测：`clients/consumer-mp/src/composables/use-announcement-detail.test.ts` 4 例
  （404 置位 / 网络+500 不置位 / 成功不复位 / 先 404 后成功复位），`vi.hoisted` 桩 uni storage。

## 2026-12-06 四端 UI 审查修复批（DuMate《UI_REVIEW_2026-12》· 小程序两端）

> **来源**：`docs/UI_REVIEW_2026-12.html`（DuMate 产出；两份报告随本批入库，此前只在本地）。同期的验收报告 `docs/UI_ACCEPTANCE_2026-12.html` **经核实主体可信，但有 3 处现状已变 + 6 处与事实不符，勿直接当验收结论用**。
> **级别口径**：审查报告自评的 P0 / P1 全部是「样式 / 文案 / 交互承诺」类缺陷，按本目录 README 级别表（P0＝资金算错 / 数据损坏 / 安全 / 整模块不可用）入账为 **P2**；优化建议为 P3。
> **复现与验收环境**：微信开发者工具 + `miniprogram-automator`（`cli auto --project` 指向 release 产物壳，端口 9431 / 9432）。**产物必须是 release 构建**（`pnpm --filter @aicabinet/<端> build:mp-weixin`：appid 真值、`urlCheck=true`、无回环基址），API 指向模拟生产测试服务器 `https://cabinet.easygovm.com`。修后共拍 30 页 80 张逐页核对，未发现回归。支付宝端没有自动化截图口，只做到「构建通过 + 源码核对」，**需在支付宝 IDE / 真机肉眼复认**。
> **防回潮**：`scripts/check-ui-review-202612-contracts.mjs`（74 条判据 + 79 条负向夹具 + 4 条注释反例 + 逐条覆盖核对），已接 `check:audit-gates`。
> **推送留痕（2026-12-06）**：推送 dev 前预检 `exit 1`，仅剩 3 项后端门禁红——`check:write-endpoint-attribution`（OpsSettlementBillController 新写端点未入基线；SiteRentBillController 归因 4/4 → 3/4）、`check:status-write-cas`（`MachinePayeeBillService#voidBill` 未登记）、`check:consistency-rule-fixtures`（`checkPlatformFundIdentityConsistency` 未登记）。三项在不含本批的 `origin/dev b83a75a9` 上复跑报错一致，属 dev 既有（结算 / 账单域 §10 批次），本批零新增；**用户知情后明确同意推送**（「按推荐，现在推」）。三项由其归属会话处理，本批未动后端代码与基线。
> **竞品对照**：CB-094（顶栏避让与吸顶）、CB-095（金额用色）、CB-096（退款入口与二次确认）。

| ID | 级 | 状态 | 端/页面 | 一句话 | 源码定位 | 修法 |
|----|----|------|---------|--------|----------|------|
| MA-502 | P2 | fixed（2026-12-06：代码 + release 实拍；待部署） | 两端 55 页共用 `app-nav-bar`；merchant `pages/devices`、`pages/home` | 自定义顶栏是 `position: relative`，随页面一起滚走：长页滚动后正文穿进状态栏与胶囊区，标题被裁、返回键被顶出屏幕 | `packages/shared-uni/src/components/app-nav-bar.vue`（`.app-nav` 基础规则） | 小程序端 `fixed` + 等高占位 `.app-nav-holder`；页面内吸顶元素偏移取 `readNavMetrics().total`；工作台加顶部遮罩 |
| MA-503 | P2 | fixed（2026-12-06：代码 + release 实拍） | consumer `pages/order-detail`、`pages/result` | 「商品合计」正红、「实付」品牌青绿、已退款单的 ¥0.00 也是红色；结果页实付品牌色、商品行微信绿——红/绿/青同时承担强调与语义 | `order-detail.vue` 的 `.total-amount`、`.total-row.pay .total-amount`；`result.vue` 的 `.amount`、`.line-amt` | 合计 / 实付 / 商品行一律 `--text-primary`（层级靠字号字重）；退款额 `--color-pos` |
| MA-504 | P2 | fixed（2026-12-06：代码 + 16 例单测 + release 实拍） | consumer `pages/order-detail`、`pages/result` | 全宽正红实心「立即退款」比主按钮更抢眼；确认弹窗不写金额，也不写钱退到哪里 | `order-detail.vue` 退款按钮；`clients/consumer-mp/src/utils/money-ui-contracts.ts` | 降为红描边 `danger-outline`；确认文案写明退款金额与「按本单支付方式原路退回」 |
| MA-505 | P2 | fixed（2026-12-06：代码 + 支付宝端构建通过；待真机复认） | 两端所有自绘顶栏页（支付宝端） | 支付宝端原生导航栏已带返回键，自绘返回键又画一个 ⇒ 两个返回键叠加 | `app-nav-bar.vue` 返回键 `v-if` | `#ifdef MP-ALIPAY` 内 `nativeBack = true`，自绘返回键不渲染 |
| MA-506 | P2 | fixed（2026-12-06：代码 + release 实拍） | consumer `order-detail` / `dispute/detail` / `result` / `messages/official-account-bind`；merchant `tally-records` | 缺参 / 订单不存在还给「重试」（重试读的还是同一个空参数），或用红字横条；错误态多套写法并存 | 各页错误分支 | 统一共享 `error-state` 并分型：缺参给出口、未登录给「去登录」、404 不给重试 |
| MA-507 | P2 | fixed（2026-12-06：代码 + release 实拍） | consumer `pages/dispute/detail` | SLA 超时的步骤没有警示色；「本次未计费商品」像个空标题；「联系客服」看不出可点 | `detail.vue` 时间线与底部联系区 | 超时步骤橙色圆点 + 橙色说明；无明细改整句；联系行加箭头并补足 88rpx 热区 |
| MA-508 | P2 | fixed（2026-12-06：代码 + release 实拍） | 共享 `app-underline-tabs`（consumer `orders`、merchant `alerts` / `messages`） | 横向标签行溢出时右侧被硬裁，用户不知道还能横滑 | `app-underline-tabs.vue` | 滚动态右缘加渐隐提示（量到最后一个标签才出现，`pointer-events: none`） |
| MA-509 | P2 | fixed（2026-12-06：代码 + release 实拍） | merchant `bills` / `order-detail` / `alerts` / `settlements` / `business` | 金额语义色四套并存：账单「利润额」恒红、订单详情同页三种金额色、结算与经营主数字青绿而钱包黑 | 各页金额样式 | 利润额仅负数标红；订单详情合计行统一中性；告警统计按语义取色；结算 / 经营主数字与钱包同为中性深色 |
| MA-510 | P3 | fixed（2026-12-06：代码 + release 实拍） | 两端 11 页 | 文案 / 层级 / 主次小项：盘点页 tab 显示占位数字、导出说明是开发者口径、柜机详情 KPI 缺单位、帮助页提示卡对比度不足、我的页资料卡重复余额、充值页退余额入口与支付按钮抢眼等 | 见明细 | 逐项见明细 |
| MA-511 | P3 | fixed（2026-12-06：7 小项全部定性，① 两端裸阶值归零） | 两端 | 审查报告里未采纳的体验建议（间距栅格、消息日报聚合、问号图标、空态形态、余额页大号余额用色等） | 见明细 | 采纳 ①/2/3/4/6；不采纳 5；有意不同 7。① mp 983 处迁 `--gap-*`、admin 856 处迁 `--space-*`，裸阶值两端归零，`check:ui-spacing-ratchet` 基线 0/0 钉住 |
| MA-512 | P3 | fixed（2026-12-06：源码 + 本地实跑 + 门禁绿） | trade 退款读模型 + consumer 退款确认弹窗 | 按行退款的确认弹窗无法显示预估金额：服务端只有按比例摊分的内部计算，没有对外预估接口 | `RefundPolicyService.estimatePartialRefundCents` | 新增只读预估端点 `POST /api/v2/orders/{orderId}/refund/estimate`，前端按行分支取服务端预估；失败降级不写金额 |
| MA-654 | P0 | fixed（2026-12-15：旧学习链已随 §12B.8 整链退场，网关残留已清） | jiangyi-gateway → trade `/internal/v1/jiangyi/gather-finish-notify` | 复核结论：不是漏接。2026-11-09 §12B.8 已删除 trade 旧学习链（`JiangyiGatherService`、票据写入/采集锁、internal 端点），但网关 `GatherNotifyController` + `TradeInternalClient.gatherFinishNotify` + 免鉴权白名单 + 回调/写入登记残留未删。已删除上述残留并同步登记表 | 评审反馈 / 2026-12-15 复核 | §12B.8 |
| MA-655 | P1 | open（2026-12-16 P0 三连验证实测发现，待修/放行评估） | trade `SystemConfigService`（多实例部署：trade-service ×2 + trade-lb） | 配置缓存 `configCache` 是单 JVM 本地 Map（TTL 30s），`upsert/delete` 只 `remove(key)` 处理写入的那一个实例；另一实例最长 30s 返回旧值 ⇒ 改开关/资金阈值/回滚后窗口期内多实例行为不一致。实测：`consumer.coupon_entry.enabled` true→false 后连续 6 次 `GET /api/v2/public/consumer-config` 返回 `true,false,true,false,true,false`，35s 后 8/8 回 `false`；`checkout.preauth_cents` 同窗口也可能读到旧值 | P0 开关三连验证 / 2026-12-16 | `SystemConfigService.java:689-754,1043,1064`；证据 `output/testing/P0-2026-12-16-switch-verify/06-coupon-cache-staleness.json`；建议改 Redis 共享失效/版本号或取消本地缓存 |
| MA-656 | P1 | fixed（2026-12-17 部署 0e103bb0 复测：preview/映射/提交/失败行 errors 均通过；批次详情计数残留另挂 MA-659） | trade `ExternalImportBatch` / `ExternalChannelImportService`（运营台「库存与盘点 → 渠道对账导入」） | 外部导入 `POST /api/v2/ops/admin/external-import/preview` 对任意有效文件必 500：`external_import_batch` 的 4 个 JSONB 列收到 String 参数，PostgreSQL 报 `column "unmapped_products" is of type jsonb but expression is of type character varying`（prod `SPRING_DATASOURCE_URL` 无 `stringtype=unspecified`）⇒ 预览/映射/提交整条导入链路不可用；事务回滚未留脏数据 | W2 B22 实测 / 2026-12-17 | `ExternalImportBatch.java:34-44`（JSONB String 字段缺 `@TableField(typeHandler = JsonStringTypeHandler.class)`，对照 `DisputeTicket.java:37-40`/`PromotionActivity`）；证据 `output/testing/2026-12-17-W2-B22/B22-external-import-evidence.json`、`b22-server-log-trace.txt`。修法：4 字段补 `JsonStringTypeHandler`（或全局注册 JSONB handler）；另 `ExternalChannelImportService.preview:137-140` 仅 rows 为空才拼接 `parsed.errors()`，混合有效+失败行时会静默丢弃失败行（ExternalImportBatchDto 无 errors 字段），修 500 后需补失败行报告复测 |
| MA-657 | P1 | fixed（2026-12-17 部署 0e103bb0 复测通过：选项字符串 19 位精确、后台 UI 保存提交精确 ID） | 运营台「营销 → 优惠券/活动 → 指定线长投放」配置页 | 线长编号为 19 位雪花 ID（活库 `1796633000000000001` > 2^53-1），选项接口 `GET /api/v2/coupons/definitions/line-managers`、`GET /api/v2/ops/promotions/line-managers` 按 JSON number 返回；admin-vue 用 number 承接（`:value="m.managerId"`），`JSON.parse` 丢精度为 `1796633000000000000`，提交保存被后端 400「所选线长不存在或已停用：1796633000000000000」⇒ 后台无法通过 UI 配置线长范围券/活动；同一后端接口用精确 ID 字符串调用可成功（配置/回显/运行时均通过） | W2 B15 实测 / 2026-12-17 | 源码：`clients/admin-vue/src/views/promotions/CouponsView.vue:336-341,575-581`、`PromotionsView.vue:400-412,615`；后端 `LineManagerOptionDto` JSON 输出未加引号；证据 `output/testing/2026-12-17-W2-B15/B15-line-scope-config-runtime.json`（uiDefect）、`B15-05/06` 截图（UI postData `scopeManagerIds:[1796633000000000000]` → 400）。修法：选项接口把 managerId 序列化为 String（返回/接收 string Long）或前端全程用字符串 token/BigInt-safe 解析，保存按字符串提交；补 >2^53 回归用例 |

### MA-502 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + release 实拍；待部署测试服务器）**
- 端与页面：consumer-mp 21 页 + merchant-mp 34 页（全部使用 `<app-nav-bar>` 的页面）；另含 merchant `pages/devices`（筛选栏吸顶）与 `pages/home`（工作台头图）
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 复现（修前）：订单详情、审核详情、我的、帮助中心等长页往下滚 → 顶栏整体滚出视口，正文顶进状态栏；返回键不可见
- 修后实测：`.app-nav` 的文档坐标 `top` 恒等于页面 `scrollTop`（order-detail 滚 111 → top=111；mine 滚 540 → top=540；balance 滚 805 → top=805），即始终贴在视口顶。修前是 `position: relative`，按同一测法该值应恒为 0（未单独实测，以留存截图为准）
- 证据：`evidence/RUI03-consumer-order-detail-bottom-sticky-nav.png`、`evidence/RUI03-consumer-mine-bottom-sticky-nav.png`、`evidence/RUI03-merchant-home-scrolled-top-guard.png`
- 源码定位：`packages/shared-uni/src/components/app-nav-bar.vue`；`packages/shared-uni/src/status-bar.ts`；`clients/merchant-mp/src/App.vue`；`clients/merchant-mp/src/pages/devices/devices.vue`；`clients/merchant-mp/src/pages/home/home.vue`
- 判级依据：返回键被顶出屏幕＝页面级操作不可达，但不涉资金 / 数据 ⇒ P2
- 关联：MA-505（同一组件）、CB-094
- 修复记录（2026-12-06，执行人：ZCode）：
  1. `app-nav-bar.vue`：外层加 `.app-nav-holder`（高度取 `readNavMetrics().total`，占住文档流）；`/* #ifndef H5 */` 块里 `.app-nav { position: fixed; top: 0; left: 0; right: 0 }`；`/* #ifdef H5 */` 块里 `.app-nav-holder { display: contents }`（H5 桌面「手机框」模式下 `fixed` 会相对浏览器窗口定位，保持文档流）。
  2. `status-bar.ts`：新增 `readNavMetrics()`（胶囊矩形推导 paddingTop / rowHeight / sideMin / total，`total = max(76, paddingTop + rowHeight)`）与 `NAV_MIN_HEIGHT_PX`，顶栏高度单源。
  3. `merchant-mp/src/App.vue`：全局直接子选择器 `.page-root > .app-nav` / `.page > .app-nav` → 指向 `.app-nav-holder`（文档流里占位的是它）。
  4. `pages/devices/devices.vue`：筛选栏（全仓唯一 `position: sticky` 元素）小程序端 `top` 由 0 改为 `readNavMetrics().total`（贴在固定顶栏下方）。`filtersStyle` 只声明一次：条件编译对 vue-tsc 不可见，两段各声明一次 TS2451 必红。
  5. `pages/home/home.vue`：新增 `.dash-top-guard`（`fixed`、`z-index: 20`、品牌渐变），滚动时盖住穿到顶栏下方的头图；H5 隐藏。审查报告说的「工作台首屏静态即被遮」经留存图核对是滚动穿透（那张「首屏」图距到底只差约 100px），由本条一并解决。
  6. 回归面排查：全仓 `fixed` 元素 15 处层级均无冲突（弹层遮罩 `z-index ≥ 90` > 顶栏 20）；`alerts.vue` / `devices.vue` 外层遗留的 `.nav-place` 旧占位与新占位同源同高，未动。
- ⚠️ 待复认：支付宝端 `position: fixed` 表现需在支付宝 IDE / 真机肉眼确认（无自动化截图口）。

### MA-503 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + release 实拍）**
- 端与页面：consumer-mp `pages/order-detail`（全状态）、`pages/result`
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 修前：「商品合计」正红、「实付」品牌青绿；已退款单「剩余商品合计 ¥0.00 / 实付 ¥0.00」用红色强调一个 0；结果页「实付金额」品牌色、商品行微信绿
- 修后：合计 / 实付 / 结果页实付与商品行 `--text-primary`（层级靠字号字重）；退款额 `--color-pos`
- 证据：`evidence/RUI03-consumer-order-detail-paid.png`、`evidence/RUI03-consumer-result-neutral-amount.png`
- 源码定位：`order-detail.vue` 的 `.total-amount`、`.total-row.pay .total-amount`、`.info-value.pos`；`result.vue` 的 `.amount`、`.line-amt`、`.info-value.pos`
- 判级依据：纯样式语义缺陷 ⇒ P2
- 关联：MA-509（商户端同口径）、CB-095
- 决策依据：2026-12-05 用户拍板「金额中性深色为主（已退款用正向绿，红色只作警示）」
- 修复记录（2026-12-06，执行人：ZCode）：上述五个规则改为令牌色；结算结果页是同一笔订单金额的另一入口，同批对齐。余额页 / 充值页的大号余额仍为品牌色，不在审查清单与拍板范围内，归 MA-511 待拍板。

### MA-504 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + 16 例单测 + release 实拍）**
- 端与页面：consumer-mp `pages/order-detail`、`pages/result`
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 修前：底部按钮顺序为 青绿实心「再去本柜购物」→ 全宽正红实心「立即退款」→ 三个描边按钮；不可逆资金操作是页面上视觉权重最高的元素。确认弹窗只写「将立即全额退款；是否回库由平台规则判定。是否继续？」，没有金额，也没有钱退到哪里
- 修后：「立即退款」为红描边（卡底色 + 红字红描边，`app-button` 新增 `danger-outline`）；确认文案由 `refundConfirmContent` 统一生成——
  - 全额、回库规则未定：`退款金额 ¥3.00，将按本单支付方式（余额）原路退回；是否回库由平台规则判定。是否继续？`
  - 全额、回库 / 不回库：在「并把本单商品回库（适用于没拿/误识别）」与「但库存不回库（货已拿走/仅退款）」之间取其一
  - 按行：`将退款所选 2 行商品，款项按本单支付方式（余额）原路退回；…是否继续？`——**不写金额**（没有预估接口，见 MA-512）
- 证据：`evidence/RUI03-consumer-order-detail-paid.png`
- 源码定位：`order-detail.vue`（退款按钮 `variant`、`refundRouteLabel`、`orderRefundConfirmContent` 入参）；`result.vue`（`resultRefundConfirmContent` 调用）；`packages/shared-uni/src/components/app-button.vue`；`clients/consumer-mp/src/utils/money-ui-contracts.ts`
- 判级依据：资金操作入口的视觉权重与确认信息缺失，但资金动作本身的服务端校验完整 ⇒ P2
- 关联：MA-161（按渠道拆腿退款，决定「去向」能写到多细）、MA-512（按行预估）、CB-096
- 口径核实（只读源码）：消费者全额退款额 = 服务端 `netCompletedCents`（Σ 已完成 CHARGE / ADJUST_CHARGE / PREAUTH_CAPTURE − Σ REFUND），与详情页 `totalAmountCents`（`OrderPaymentLedger.apply`：charged − refunded）同源同公式 ⇒ 前端直接取 `order.totalAmountCents`，不自算。「去向」只写到支付方式：退款按每笔入账流水的渠道拆腿，读模型只有一个 `payChannel`，组合单前端分不出各腿，因此不在前端推断到账账户。
- 修复记录（2026-12-06，执行人：ZCode）：新增 `refundRouteText` / `refundAmountClause` / `refundConfirmContent`，`resultRefundConfirmContent` 改为委托后者（两页同一份）；服务端没给金额或渠道时不硬凑。单测 `money-ui-contracts.test.ts` 16 例全过（新增 4 组：全额带金额去向的精确字符串 / 金额·渠道缺省不硬凑 / 按行不写金额且不含 ¥ / 结果页与详情同一份）。

### MA-505 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + 支付宝端构建通过；待真机复认）**
- 端与页面：consumer-mp 支付宝端所有自绘顶栏页（余额明细、订单等）
- 发现人/日期/HEAD：DuMate UI 审查补报（2026-12-05 20:49）/ 基线 `95988871`
- 修前：支付宝端原生导航栏自带返回键，自绘顶栏又画一个 ⇒ 两个返回键左右错位叠加
- 证据（修前）：`evidence/RUI02-alipay-balance-double-back.png`、`evidence/RUI02-alipay-orders-double-back.png`
- 源码定位：`app-nav-bar.vue` 返回键的 `v-if`
- 判级依据：视觉重复，不影响返回 ⇒ P2
- 关联：MA-502（同一组件）
- 修复记录：`let nativeBack = false`，`// #ifdef MP-ALIPAY` 块内置 `true`，自绘返回键 `v-if="!hideBack && !nativeBack"`。同一变量只声明一次（条件编译对 vue-tsc 不可见）。

### MA-506 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + release 实拍）**
- 端与页面：consumer `pages/order-detail`、`pages/dispute/detail`、`pages/result`、`pages/messages/official-account-bind`；merchant `pages/tally-records`
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 修前：入口没带编号或订单不存在时，订单详情与审核详情也给「重试」（重试读的还是同一个空参数）；结果页只有一行红字、没有任何出口；公众号绑定页是手写空态；盘点记录页是顶部红字横条
- 修后：五页统一用共享 `error-state`，按原因分型——缺参 / 不存在：不给重试，给「返回订单列表」「回首页 + 查看订单」「返回上一页」或指路文案；未登录：按钮写「去登录」；网络 / 5xx：保留「重试」
- 证据：`evidence/RUI03-consumer-order-detail-not-found.png`、`evidence/RUI03-merchant-tally-missing-param.png`
- 源码定位：`order-detail.vue`（`loadNotFound` / `goOrders`）；`dispute/detail.vue`（`missingParam` / `needLogin` / `abortReload`）；`result.vue`（`errorUnrecoverable` / `retryLoad`）；`official-account-bind.vue`；`tally-records.vue`（`goBack`）
- 判级依据：「重试」承诺做不到属交互承诺不符 ⇒ P2
- 关联：MA-501、MA-035（同族：不可恢复的错误不给重试）
- 修复记录（2026-12-06，执行人：ZCode）：各页新增分型标记，404 按 mp 请求层挂在错误对象上的 `status` 判定；四页手写的 `class="err"` 红字样式删除。

### MA-507 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + release 实拍）**
- 端与页面：consumer `pages/dispute/detail`
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 修前：超时未处理的步骤「账单审核中」与正常步骤同色；无商品明细时只显示「本次未计费商品」，像个空标题；「联系客服」只有一行字，看不出可点
- 修后：超时步骤橙色圆点 + 橙色「已超时，加急处理中」；无明细显示整句「本次审核结果没有商品明细，最终扣款以下方金额为准」；「联系客服 / 邮箱」带箭头，整行 88rpx 热区
- 证据：`evidence/RUI03-consumer-dispute-overdue-contact.png`
- 源码定位：`dispute/detail.vue`（`reviewStepOverdue` → `step.overdue`、`.tl-dot.overdue`、`.tl-detail.overdue`、`.empty-lines`、`.contact-link`）
- 判级依据：样式与文案缺陷 ⇒ P2
- 修复记录（2026-12-06，执行人：ZCode）：箭头类挂在内层 `<text>` 上、外层 `.contact-link` 只留 `min-height: 88rpx`——热区门禁按「可点元素的每个类」计数，两个类都挂在外层会 +1 判红。

### MA-508 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + release 实拍）**
- 端与页面：共享组件 `app-underline-tabs` 的滚动态——consumer `pages/orders`，merchant `pages/alerts`、`pages/messages`
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 修前：标签总宽超过屏宽时右侧被硬裁，没有任何「还能横滑」的提示
- 修后：右缘 88rpx 渐隐条，只在最后一个标签超出容器时出现（`onMounted` 与标签数变化时量一次，滚动时节流重量）
- 证据：`evidence/RUI03-consumer-orders-tabs-edge-fade.png`
- 源码定位：`packages/shared-uni/src/components/app-underline-tabs.vue`（`.wx-tabs-shell`、`.wx-tabs-edge`、`measureEdge`）
- 判级依据：可发现性缺陷 ⇒ P2
- 修复记录（2026-12-06，执行人：ZCode）。`check:mp-tabs-layout` 已规定 ≥5 项的标签必须用 `layout="scroll"`，本条补的是 scroll 形态的溢出提示。

### MA-509 明细

- 级别/状态：P2 / **fixed（2026-12-06；代码 + release 实拍）**
- 端与页面：merchant `pages/bills`、`pages/order-detail`、`pages/alerts`、`pages/settlements`、`pages/business`
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 修前：账单「利润额 ¥0.00」恒红；订单详情同页三种金额色（顶部色块青绿、「已扣」灰、「实收」黑）；结算对账与经营分析主数字青绿、钱包可用余额黑——四套并存
- 修后：利润额与按日利润仅负数（亏损）标红；订单详情顶部金额与各合计行统一 `--text-primary` + 等宽数字；告警统计按语义取色（审核＝品牌色、故障＝红、库存＝橙、临期＝中性灰）；结算对账与经营分析主数字改中性深色，与钱包 / 账单 / 订单详情同色
- 证据：`evidence/RUI03-merchant-alerts-kpi-colors.png`、`evidence/RUI03-merchant-settlements-neutral-hero.png`
- 源码定位：`bills.vue`（`.kpi-profit .kpi-value.neg`、`.day-profit` / `.day-profit.neg`）；`order-detail.vue`（`.sum-val`）；`alerts.vue`（`.kpi-card.{dispute,offline,stock,expiry} .n`）；`settlements.vue` 与 `business/business.page.css`（`.hero-amount`）
- 判级依据：红色语义被「利润额」占用会掩盖真正的异常 ⇒ P2
- 关联：MA-503（消费者端同口径）、CB-095
- 说明：结算 / 经营主数字改中性深色是 CB-095「金额中性深色」原则的延伸适用（用户拍板的原则，非竞品对照的直接结论），层级靠字号字重。经营分析页「全店待结算」仍为橙色（待办语义，与告警统计「库存＝橙」同口径）。

### MA-510 明细

- 级别/状态：P3 / **fixed（2026-12-06；代码 + release 实拍）**
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 判级依据：优化建议 ⇒ P3
- 逐项：
  1. merchant `tally-records`：tab 标签在数据加载前显示 `配货（{{ restockTotal }}）` 这类占位 → 未加载时只写「配货」「盘点」。
  2. merchant `orders`：导出说明「导出仅按『柜机』筛选（状态 / 时间 / 关键词只影响列表）」是开发者口径 → 「导出范围为所选柜机的全部订单，不受状态、时间、关键词筛选影响」；筛选行改横向 `scroll-view`，窄屏不被折行。
  3. merchant `device-detail`：KPI「今日订单量」缺单位 → 「今日订单量(单)」；最近上线 / 离线无值时一个写「无」一个留空 → 统一「暂无」。
  4. consumer `help`：提示卡白底与正文同色、正文用 `opacity` 淡化 → 品牌浅底 + 边框，标题深色、正文 `--text-muted`；CTA 降为描边。
  5. consumer `policy`：小节标题与正文同字号 → 标题 `--font-size-lg`，正文 `--text-muted`。
  6. consumer `mine`：资料卡右上角与下方「可用余额」行重复展示余额 → 撤掉资料卡那一处，相关三条死样式一并删除。
  7. consumer `member`：进度 0.55% 时进度条肉眼不可见 → 大于 0 且小于 2% 给 2% 最小可见宽度（数值文案仍如实）；权益区「积分加速」「消费升级」与其它入口重复 → 撤掉两行。
  8. consumer `recharge`：「申请退余额」排在首屏主区块、提交按钮是红色实心，「返回我的」是描边 → 退余额整体挪到「充值记录」之后、提交改描边，「返回我的」改文字按钮。逻辑零改动。
  9. consumer `marketing`：轮播只有一张图仍显示指示点 → `:indicator-dots="banners.length > 1"`。
  10. consumer `balance`：流水收入与支出同色 → 收入 / 退款入账 `--color-pos` + 等宽数字。
  11. consumer `points/redeem`：手写空态 → 共享 `<empty-state>`。

### MA-511 明细

- 级别/状态：P3 / **fixed（2026-12-06：① 两端裸阶值归零；2/3/4/6 已收口；5 不采纳；7 有意不同）**
- 端与页面：两端
- 发现人/日期/HEAD：DuMate UI 审查 / 2026-12-05 / 基线 `95988871`
- 判级依据：优化建议且涉及取舍 ⇒ P3
- 内容（审查报告提出；逐项落结论）：
  1. 间距栅格未落地 ⇒ **采纳（已落地）**：mp 端 983 处落在 8/16/24/32rpx 阶上的 padding/margin/gap 字面量迁到 `--gap-xs/sm/md/lg`（81 文件）；admin 端 856 处落在 4/8/12/16/20/24/32/40px 阶上的同类字面量迁到 `--space-1..8`（103 文件）。两端裸阶值归零，`check:ui-spacing-ratchet` 基线 0/0（只减不增 + 双端负向夹具）钉住；admin 产物已按容器保真重建随批提交。
  2. consumer `orders`：列表到底后底部留白偏大（`.list-foot` 160rpx，来历不明）；19 位订单号小灰字可读性 ⇒ **采纳**：留白改 24rpx + 安全区（原生 tabBar 不占页面视口），单号提一档对比度并等宽；订单详情长编号加 `.info-value.mono` 基线对齐。
  3. merchant `messages`：同一天的「经营日报」多条平铺，未按日聚合；`orders` 订单卡 6 行信息密度偏高 ⇒ **采纳**：新增 `utils/message-groups.ts` 按日聚合（同名通知并成一行、正文逐条保留、每条都标已读），订单卡零散状态行并为 2～3 条行内片段。
  4. merchant `business`：「全店待结算 ?」「AI 经营洞察 ?」用问号图标承载解释，移动端没有 hover ⇒ **采纳**：`help-tip` 加 `hover-class` + 80ms + 品牌色按下反馈。
  5. merchant `splits` 空态形态与其它页不一致；consumer `mine` 头像用姓氏占位、tabbar 红点挂载位置 ⇒ **不采纳**：逐项复核不成立——分账空态本就是共享组件标准形态；消费者端无消息标签，红点挂「我的」唯一合理；两端一致的首字头像设计，账户无头像字段。
  6. consumer `balance` / `recharge`：大号余额仍是品牌色 ⇒ **采纳**：与 MA-503 订单金额同一口径，改 `--text-primary` + 等宽数字，层级靠字号字重。
  7. 登录页微信绿 ⇒ **有意不同**：维持不改（2026-11-03 令牌语义拍板，且符合微信品牌规范）。
- 修复记录（2026-12-06，执行人：WorkBuddy 接手批，锚 `342b9f8a` / `63f726de` / `fdf992e4` / admin 间距批）：2/3/4/6 已落地并有 `check-ui-review-202612-contracts` 判据钉住；5/7 为不采纳 / 有意不同，不需代码改动；① 两端 1839 处已迁令牌、裸阶值归零并由 `check:ui-spacing-ratchet` 钉住，本条 7 小项全部定性 ⇒ 销号 fixed。

### MA-512 明细

- 级别/状态：P3 / **fixed（2026-12-06：源码 + 本地实跑 + 门禁绿）**
- 端与页面：trade 退款读模型 + consumer 退款确认弹窗（按行分支）
- 发现人/日期/HEAD：ZCode（修 MA-504 时发现）/ 2026-12-05 / 基线 `95988871`
- 修前：按行退款的金额由服务端 `RefundPolicyService.estimatePartialRefundCents` 按比例摊分（含券分摊），只有内部计算、没有对外预估接口 ⇒ 前端确认弹窗写不出「退款金额」，只写行数与去向。
- 修后：只读端点 `POST /api/v2/orders/{orderId}/refund/estimate`（`OrderController` → `OrderService.estimateMyRefund`，归属校验防 IDOR，复用 `settlementService.estimatePartialRefundCents`）；新增 `RefundEstimateDto`，`clients/consumer-mp` endpoints / `consumer-api` 接入，按行确认弹窗取服务端预估；**预估失败时降级为不写金额，绝不前端自算**。
- 证据：`packages/shared-types/src/generated/openapi.ts` 由重建 trade 镜像抓 spec 后 `gen:api-types` 生成（新增 52 行）；`money-ui-contracts.test.ts` 语义改「有预估写金额、无预估降级」；`check-ui-review-202612-contracts.mjs` 的 MA-512 后端同源判据 + 负向夹具。
- 验证：consumer vitest 245/245、merchant vitest 302/302、两端 vue-tsc、format、UI 契约门禁 82 负向全命中；`permission-matrix` 已声明 `authz:`，写端点归因基线重种为 499 端点 / 352 归因 / 147 未归因。
- 关联：MA-504
- 修复记录（2026-12-06，执行人：WorkBuddy 接手批，锚 `63f726de` / `502da592`）：补齐另一 AI 未竟的后端预估接口与前端接入，台账同批销号。

### 核实不成立（不领号）

以下各条以审查报告自带截图或源码反证，记录在此避免下一轮重复提：

1. **订单详情底部按钮贴底**：`.page-body` 已有 `calc(48rpx + env(safe-area-inset-bottom))`，报告截图未开安全区模拟。
2. **商户「我的」页最后一行被 tabBar 压**：留存到底图里「退出登录」完整可见，底部 padding 与其它 tab 页一致。
3. **柜机详情「☆」纯图标无文案**：真实态显示「☆ 设为常驻柜」，且代码带 `aria-label`。
4. **返回图标两套**：公众号绑定页是 `web-view` 页，用微信原生导航栏，不可自绘，不属于样式漂移。
5. **商户工作台「首屏静态即被遮」**：是滚动穿透，已并入 MA-502 修复。
6. **`UI_ACCEPTANCE` 里的「3 处现状已变 + 6 处与事实不符」**：见上一轮核实结论，不重复展开。

**防回潮**：`pnpm check:ui-review-202612-contracts`。
| MA-658 | P2 | fixed（2026-12-17 部署 0e103bb0 复测通过） | 运营台「概览 → 销售报表 / 财务毛利 / 设备报表 / 库存健康」与「增长风控 → 补货员效率/理货台账」 | 报表口径不一致 + 自助补货不计量：①同日同数据销售报表 dim=PRODUCT revenue=600/refunded=600/net=0，dim=DEVICE revenue=600/refunded=410/net=190（DB 今日 5 单全 REFUNDED 实付=退款=410，净值应为 0）；②今日营收口径：/stats 与设备报表=5 单/410 分，销售报表=600 分，财务 /finance/report 与 /finance/stats=0 单/0 分；③售后退款后毛利未回冲：/finance/report 与销售报表 dim=PRODUCT 今日 cogs=1200、grossMargin=-600（6 件全退款仍计成本）；④商户自助补货任务文件 1119（route_id=1119、assignee_user_id=NULL、COMPLETED，line23 RESTOCK qty4 applied=true）因 assignee 为空被 /replenishment-report/staff 与 /tally-records 排除，真机补货 4 瓶无法在补货效率/理货台账体现；库存健康 stockout=1/low=1/nearExpiry=0 与 DB 一致（通过） | W2 B9 实测 / 2026-12-17 | 证据 `output/testing/2026-12-17-W2-B9/B9-report-consistency-api.json`、`B9-report-consistency-summary.json`、`B9-01-admin-sales-reports.png`、`B9-02-admin-stock-health.png`；源码线索：`SalesReportService`（dim 退款口径）、`OpsFinanceAdminService`（退款回冲/今日口径）、`ReplenishmentStaffReportService.java:51-64` 与 `TallyLedgerService.java:58-84`（`assignee_user_id` 为空即跳过）；`MerchantReplenishmentService.selfInitiateTask:544-551` 未设置 assignee。修法：统一净营收/退款/COGS 口径并补维度一致性单测；自助补货按发起人/操作人归属写 assignee 或报表按 audit/notes 归属；复测时核对 `B9-report-consistency-api.json` 四项断言。**2026-12-17 已修；已部署 0e103bb0 复测通过**：`CabinetOrderLineMapper.xml` 销售报表各维改用实付/应收按行金额分摊（尾差归末行）−实际退款、成本仅计 `COALESCE(COUNTABLE_STATUSES)`，`CompetitiveGapService` 毛利=净营收−成本；财务 TOP 改走 `financeSkuBreakdown*`（可计状态+净额），全退单不再入榜；`MerchantReplenishmentService.selfInitiateTask` 写 route/task assignee，`ReplenishmentStaffReportService` 与 `TallyLedgerService` 对历史 `self-initiated by user <id>` notes 兜底归属（任务 1119 可见）；销售/财务/设备报表页面 HelpTip 明确标注净额对账 vs 趋势毛额，保留 FinanceReportService 净额口径与设备趋势毛额设计。**2026-12-17 代码审查后补修**：OpenAPI 生成类型同步 4 个 DTO 形状；后台导入页消费并展示 `errors` 失败行；销售报表营收/退款仅纳入可计状态+REFUNDED（排除 PENDING/CANCELLED/FAILED，避免有营收无成本），成本仍仅计可计状态；销售报表表格/KPI/CSV 毛利率分母改为净营收。补修后受影响后端单测 51/51 通过、`vue-tsc --noEmit` 通过、OpenAPI/mapper/内联金额/平台毛利门禁通过；2026-12-17 生产复测：销售报表 PRODUCT/DEVICE 一致（5 单/实付 410/退款 410/净营收 0/成本 0/毛利 0），财务今日 0/0/0 且 TOP 空，库存健康 stockout=1/low=1/nearExpiry=0，自助补货任务 1119 进入补货员效率（用户 100000007 完成 3 单）与理货台账（operator=100000007、qty=4）；设备趋势毛额 5 单/410 分按 HelpTip 设计保留；2026-12-17 生产复测：销售报表 PRODUCT/DEVICE 一致（5 单/实付 410/退款 410/净营收 0/成本 0/毛利 0），财务今日 0/0/0 且 TOP 空，库存健康 stockout=1/low=1/nearExpiry=0，自助补货任务 1119 进入补货员效率（用户 100000007 完成 3 单）与理货台账（operator=100000007、qty=4）；设备趋势毛额 5 单/410 分按 HelpTip 设计保留 |
| MA-659 | P2 | fixed（2026-12-17 部署 3188b9d8 复测通过：批次详情/列表按当前映射重算） | trade `ExternalChannelImportService` / 运营台「仓储履约 → 渠道对账导入」 | 批次详情/列表 `rowsMapped`/`rowsUnmapped`/`unmappedProducts` 是 preview 时落库的静态快照，绑定/解绑外部商品映射后不刷新：复测中完整映射 2 个外部商品后 `GET /api/v2/ops/admin/external-import/batches/{id}` 仍返回 `rowsMapped=0, rowsUnmapped=3, unmappedProducts` 旧清单；后台 `refreshPreviewState()` 正依赖该接口，绑定后预览卡片仍显示待处理 3 行，「确认提交入流水」按钮按 `rowsMapped===0` 保持禁用；绕过 UI 直接 `POST /commit` 因服务端用 `hasMappingNow` 动态校验可成功，但后台 UI 正常路径被阻断 | W2 B22 修复复测 / 2026-12-17 | 证据 `output/testing/2026-12-17-W2-B22/B22-external-import-evidence.json`（步骤 15/19：afterFirstMapping/afterAllMapping 均 rowsMapped=0/rowsUnmapped=3，步骤 20 commit 成功）；源码 `ExternalChannelImportService.java:482-485,604-628`（getBatch/listBatches 直接返回持久化统计）、`ExternalChannelImportTab.vue:424-430,525-532,603`（绑定后重新 GET 批次详情并据此禁用提交）。修法：getBatch/listBatches 以当前 parsedRows+mapping 重算映射态（复用 computeMappingState + loadCurrentUnmapped），并补单测 |
