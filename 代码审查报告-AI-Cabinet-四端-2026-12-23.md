# AI Cabinet 四端审查报告（2026-12-23 · 无采购补货专项 + 增量）

- 审查日期：2026-12-23
- 审查基线：HEAD `03e22961`（2026-12-22）＋ 工作区未提交改动 85 个文件（+2703 / −572），含 2026-12-23 针对库存来源的 P0 收口
- 审查范围：**后台**（`clients/admin-vue` + `services/*`）· **消费者小程序**（`clients/consumer-mp`，含 `mp-alipay` 构建）· **商户小程序**（`clients/merchant-mp`）
- 前序成果复用：`代码审查报告-AI-Cabinet-四端-2026-12-22.md`（69 条）及其模块子报告（`.dumate/review/merchant-replenishment.md` 等）
- 方式：代码级追踪（入口 → 出库 → 库存原语 → 审批过账），只读，未修改任何源码

---

## 一、总体结论

**"没采购也能补货"这条属实，且不是单点 bug，是三段叠加出来的口子；今天工作区的改动把三段都堵上了，主链路判定为已闭合，但闭合后的新流程还有 2 条中危会卡住业务。**

成因链是三段：① 12-21 提交 `32917618` 把"扫码无任务 → 临时补货"做成商户端主路径；② 后端临时补货在分仓无可用库存时走 `seedDraftRestockLines` 直接落"待上架"行，建议任务在无主仓时也落草稿行；③ 库存原语 `upsertInventory` 允许直接改写 `quantity`。三段任意一段成立，货就能凭空进柜机台账，成本与仓库库存都对不上。

今天的三处收口分别对应：临时补货无出库单直接 400（`MerchantReplenishmentService.java:570-580`）、建议任务强制主仓 + 出库单（`ReplenishmentService.java:2030-2048`）、库存原语禁止直写数量且正增量走盘盈审批（`ReplenishmentService.java:295-330`、`AdminDashboardService.upsertInventory`）。加上提交与完成两道"按 SKU 累计守恒"闸（`ReplenishmentService.java:863/1202/1275`）与手工入库审批（`V590`），四条入口只剩采购/调拨入库、原单退款回库、审批通过的盘盈三类合法来源。

**闭合后真正要排期的是 2 条中危**：

1. **审批节点单人死锁**：盘盈/入库审批节点只挂一个 `PERM`，且定义强制 `no_self_approval=TRUE`。单运营账号（小商户、单仓单人）提交后，唯一有权限的人正是提交人，审批永远无人可批，库存永久停在"待审批"。
2. **补货量口径前后不一致**：建任务判"有没有缺口"用低库存/ROP 口径（`suggestForDevice(dev)`），出库分配却按"补满货道"口径（`suggestForDevice(..., true)`）。出库量会成为任务行数量与上架上限，缺口 1 件也可能发出满货道的量。

另有 5 条低危/建议，集中在"减库存不可逆但无确认""存量任务收口""审批人看不到单据明细"。

---

## 二、问题统计

| 类别 | 🔴 严重 | 🟠 中 | 🟡 低 | ℹ️ 建议 | 合计 |
|---|---|---|---|---|---|
| 无采购补货专项 | 0 | 2 | 3 | 2 | 7 |
| 最近提交与增量 | 0 | 0 | 2 | 1 | 3 |
| 四端业务逻辑 | 0 | 1 | 3 | 1 | 5 |
| 合计 | **0** | **3** | **8** | **4** | **15** |

判定口径：🔴 = 可直接造成资损或全链路不可用；🟠 = 会造成业务卡死、多发货或不可逆误操作；🟡 = 特定条件下出错、可人工兜底；ℹ️ = 口径/体验/幂等建议。

---

## 三、专项：没采购为什么能补货

### 3.1 旧链路（漏洞成立的原因）

| 环节 | 旧行为 | 证据 |
|---|---|---|
| 商户扫码 | 扫到不在任何任务中的商品 → 直接进"临时补货"，填数量即可提交，不需要采购单/补货任务 | 提交 `32917618` 改 `useReplenishmentScan.ts`、`self-replenish.vue` |
| 后端兜底 | 分仓无可用库存时 `tryCreateOutboundFromLines` 返回 null → `seedDraftRestockLines` 落"待上架"任务行，等于"没领货也能上架" | 工作区 diff 删除的 `ReplenishmentService.seedDraftRestockLines` 调用分支 |
| 建议任务 | 设备未绑主仓时同样落草稿行，不要求出库来源 | 同上（`createTaskFromSuggestion` 旧分支） |
| 库存原语 | `upsertInventory` 允许把 `quantity` 直接写成任意值（无批次柜），后台/将邑上架都走它 | `ReplenishmentService.java:295-330` 改造前逻辑 |
| 完成校验 | 只按任务行数量入账，不校验这些货是否真的从仓库领出 | `completeTask` 旧实现 |

结论：这条链上"实物在柜"与"账面有来源"之间没有任何一处强制绑定，补货员可以只凭扫码把货记进柜机，仓库库存不动、采购应付不增、成本不进账。

### 3.2 现在的闸门（已核实闭合）

| 入口 | 闸门 | 证据 |
|---|---|---|
| 建议任务 | 必须绑主仓，否则 400；随后按路线建出库单，无可用库存直接 409，不再落草稿行 | `ReplenishmentService.java:2030-2048` |
| 临时补货 | `outboundId == null` 直接 400"请先完成采购入库或调拨入库" | `MerchantReplenishmentService.java:570-580` |
| 出库分配 | 只按仓库真实可用库存 FEFO 分配；0 行即删单返回 null，不产生空出库单 | `WarehouseService.java:826-834, 891-918` |
| 清单提交 | RESTOCK 行必须落在本任务出库单内，且"已上架 + 本次 ≤ 出库量" | `ReplenishmentService.java:863, 1275` |
| 任务完成 | 再次按累计守恒校验；无出库单且有未上架 RESTOCK 行直接 409 | `ReplenishmentService.java:1191-1202` |
| 库存原语 | 无批次柜 `quantity` 必须与当前一致，只能改容量/阈值；有批次柜强制以批次汇总为准 | `ReplenishmentService.java:295-330` |
| 后台/将邑正向调库 | 正增量落 `inventory_adjustment` 调整单并起审批，通过前库存不动 | `InventoryAdjustmentService.java:89-125`、`V589:1-68` |
| 盘盈 | 盘点盘盈行同样走调整单，返回 `pendingGainLines`/`pendingApprovalDocNo` | `MerchantDevicePortalService.submitDoorStocktake`、`device-stocktake.vue:427` |
| 手工入库 | 其他入库/入库到货位先落待审批单，通过后才写库存 | `WarehouseInboundApprovalService`、`V590:1-60` |
| 审批自审 | 定义 `no_self_approval=TRUE`，`completeApproved` 按定义列强制禁自审 | `V589:50-55`、`V590:48-53`、`ApprovalWorkflowService.java:708-719` |

**判定：四条补货入口（建议、临时、盘点盘盈、后台调库）与手工入库都已要求"有来源"，柜机库存不再能被纯前端操作写大。** 但下面 7 条是闭合的代价或漏网。

---

## 四、专项残留问题

### S-01 🟠 审批节点只挂单一权限，单运营场景永久无人可批

- 证据：`V589__inventory_adjustment_approval.sql:55`（`PERM / ops:replenishment:edit / ANY`）、`V590__warehouse_inbound_adjustment_approval.sql:53`（`PERM / ops:warehouse:edit`）、`ApprovalWorkflowService.java:708-719`（禁自审）。
- 触发：某仓/某商户只有一名拥有该权限的运营（小商户、单仓单人很常见）。提交人就是唯一审批人 → 实例一直 PENDING；`findAnyPendingAssignee` 没有回退到上级/超管的兜底，`inbox` 只按 assignee 查任务。
- 影响：盘盈/入库单永久挂起，柜机实物与可售库存长期不一致，且没有任何告警提示"这张单没人能批"。
- 建议：节点改 `ROLE` 或"申请人上级"；或提交时校验"除提交人外至少一名可达审批人"，否则直接拒绝并提示配置；再加"待审批超 N 小时无处理人"告警。

### S-02 🟠 判缺口与出库分配口径不一致，可能成倍多发货

- 证据：`ReplenishmentService.java:2010`（`warehouseService.suggestForDevice(dev)`，fillToPar=false，低库存/ROP 触发）对比 `WarehouseService.java:898`（`suggestForDevice(task.getDeviceId(), true)`，补满货道）；任务行数量取的是出库行数量（`ReplenishmentService.java:634-660`）。
- 触发：柜机只缺 1 件但货道 PAR 差额 10 件 → 任务判"有缺口"成立，出库单按 10 件分配，任务行 10 件，上架上限也变 10 件。
- 影响：仓库按满量发货、补货员领多、柜机容量被撑（货道柜按货道容量拦、开门柜按台账容量拦，可能出现"领了却上不了"的余货挂在补货员手里）；占用分仓可用库存，挤压其他柜机补货。
- 建议：两处统一口径——要么建任务也用 fillToPar=true 并把差额作为任务量，要么出库分配回落到任务建议量（以任务行为上限，`allocateFefoToOutbound` 传入任务行数量）。

### S-03 🟡 存量任务被新闸门卡住，只能逐单取消重建

- 证据：`ReplenishmentService.java:1191-1202`（无出库单 + 未上架 RESTOCK → 409）、`1802-1809`（仅已上架行禁止取消）。
- 触发：上线时处于 PENDING/IN_PROGRESS、没有 `outbound_id`、带未上架 RESTOCK 行的任务（旧链路生成的）。
- 影响：补货员在现场提交清单/完成都会 409；虽可取消（未上架），但要逐单操作，路线级取消也要求各任务"可空取消"，批量场景仍会卡。
- 建议：提供一次性数据迁移/批量取消脚本，或对新闸门加"历史任务白名单 + 强制走盘盈审批"的过渡分支；上线公告写清操作路径。

### S-04 🟡 减少库存即时生效且不可逆，无审批、无二次确认

- 证据：`InventoryAdjustmentService.java:120`（负向直接 `lotService.pullOff(...)`）、`AdminDashboardService.upsertInventory`（target < current 即扣）、`DeviceDetailView.vue:628-634`（"当前库存"输入框，仅一行提示文案）。
- 触发：后台把"当前库存"改成 0（想清空输入框、或误触）→ FEFO 报损直接落账，无审批、无撤销、无二次确认。
- 影响：与正向"盘盈必须审批"不对称；一次误操作即销毁库存，且只有审计日志可查。盘点盘亏也走同一路径。
- 建议：负向差额同样落"报损/盘亏单"，至少要求原因 + 二次确认；或把"当前库存"改为只读展示，调减走独立"报损"入口。

### S-05 🟡 盘盈待审批期间实物在柜、系统不可售，商户也查不到进度

- 证据：`MerchantDevicePortalService.submitDoorStocktake`（盘盈行进调整单，不即时入可售）、`device-stocktake.vue:427`（单号只在提交响应里赋值，`loadDevice` 刷新即清空）。
- 触发：商户盘点后盘盈，审批未通过；或审批长期无人处理（见 S-01）。
- 影响：柜里有货但消费者买不到（系统按可售库存扣减/展示）；商户关掉页面后无法知道单号与状态，只能反复盘点或找平台。
- 建议：设备库存接口回传"待审批盘盈数量/单号"，商户端在设备详情与库存页常驻展示；审批通过/驳回推送消息。

### S-06 ℹ️ 货位入库审批无 requestId，仅靠"PENDING + payload"去重

- 证据：`WarehouseInboundApprovalService.submitManualInbound:68-90` 强制 `requestId` 并按 `(submitter, requestId)` 重放原单；`submitBinInbound:113-135` 不要求 `requestId`，只用 payload hash 与 `V590:38-40` 的部分唯一索引（仅 `status='PENDING'`）防并发。
- 触发：货位入库审批通过后，前端重试/网络重发同一内容，会生成第二张待审批单（内容相同）。
- 影响：系统无法区分"合法二次入库"与"重试"；运营若未核对，可能重复入库。风险低于其他条，但货位入库是高频手工动作。
- 建议：货位入库也统一要求 `requestId`（表字段已具备），或在通过后把 payload hash 记入短期去重表。

### S-07 ℹ️ 盘盈成本只存快照，未形成成本凭证

- 证据：`V589` 的 `cost_cents` 只在提交时快照；`InventoryAdjustmentService` 通过后调用 `addRestock` 只写数量/批次，未生成金额流水。
- 影响：盘盈入库的账面成本与实际采购成本不对应；财务做毛利率/库存价值时，盘盈部分只有数量没有金额归属。
- 建议：明确口径（盘盈按 0 成本 or 按快照成本入账），并在库存流水/财务凭证落一条对应记录。

---

## 五、最近提交与未提交改动审查

本轮实际复核的提交：`32917618`（临时补货主路径）、`1ae274d1`（首登强制改密）、`03e22961`（争议录像互斥/异常中心）。逐行 diff 未覆盖项见第八节。

### C-01 🟡 32917618 把"无任务临时补货"做成主路径，前端没有库存预检

- 证据：该提交只改商户端 6 个文件（`useReplenishmentScan.ts`、`self-replenish.vue`、`self-replenish-submit.ts` 等），未加"分仓是否有库存"的前置查询；后端今天才补 400。
- 影响：商户扫完码、选商品、填数量、提交，才收到"分仓暂无可用库存，请先完成采购入库"；现场网络差时体验接近"白忙一场"。
- 建议：进入临时补货前查一次分仓可用库存并置灰/提示；提交失败文案带"去采购入库"的跳转。

### C-02 🟡 首登强制改密的链路正确，但"临时密码短信"是单点依赖

- 证据：`1ae274d1` 改 `LoginView.vue` / `OperatorManageView.vue`；改密成功后强制登出重登（`auth.changeMyPassword` 后清空并提示用新密码登录）。
- 影响：短信通道失败/延迟时，账号处于"知道账号、拿不到临时密码"的半状态；后台若没有"重发/重置临时密码"入口，只能再走忘记密码。
- 说明：本轮未核对后端短信发送与重发接口，按"待核"处理，不作为已确认缺陷。

### C-03 ℹ️ 争议录像闸方向正确，失败语义需要确认

- 证据：`03e22961` 新增 `scripts/check-dispute-video-gate.mjs`（80 行）与前端 `buildDisputeVideoAck`（`money-ui-contracts.ts:70-80`），有录像必须 `videoReviewed`、无录像必须 `noVideoAck`，互斥。
- 待核：`hasVideo` 的判据来自会话 `video_uri`；若录像查询超时/失败被当作"无录像"，运营勾"确认无录像"即可结案。需要确认查询失败是 fail-closed 还是回落无录像。

---

## 六、四端业务逻辑问题

### E-01 🟠 后台对盘盈/入库审批是"盲批"：没有明细页，跳转还落到错误页面

- 证据：后端有列表端点（`InventoryAdjustmentController.java:29-37`），前端也登记了 `AdminEndpoints.inventoryAdjustments`（`endpoints.ts:816-821`），但**全前端没有任何页面消费它**（仅在 `OpsApprovalInbox` 用 `inventoryAdjustmentReview`）；`OpsApprovalInbox.vue:261-288` 的 `resolvePath` 对 `INVENTORY_ADJUSTMENT`/`WAREHOUSE_INBOUND` 无分支，fallback 到 `/replenishment?tab=requests`（补货申请页，与单据无关）。
- 影响：审批人只能看到"库存盘盈调整单 DOC-xxx"标题，点"通过"即入账；数量前后值、原因、凭证、成本快照全部看不到。这正是 12-22 报告"信息不足的确认面"的同类问题，但这次直接动库存。
- 建议：加一个只读的"库存调整单"页（列表 + 明细抽屉），审批入口跳该页；至少在审批确认弹窗里展示前后值/差额/来源/凭证缩略图。

### E-02 🟡 商户端看不到"待审批盘盈"，盘盈状态与实物脱节

- 证据：`device-stocktake.vue:61, 427`（只在提交响应里存 `pendingApprovalDocNo`）；设备库存接口返回的 `pendingApproval` 字段只有后台 `DeviceDetailView` 消费（`grep pendingApproval` 仅命中后台与 generated types）。
- 影响：商户盘点后看到"已提交待审批"，刷新即失去线索；设备库存页仍显示旧数量，商户会误以为盘盈失败而重复盘点。
- 建议：设备库存/盘点页展示"待审批 +N（单号）"，并提供状态刷新。

### E-03 🟡 后台"减少库存"入口与盘盈审批不对称，误填即清零

- 同 S-04，从后台端看：`DeviceDetailView.vue:628-634` 的"当前库存"仍可直接编辑，提示只有一行小字；`submitInventory`（`:1286-1305`）对 `pendingApproval` 有提示，但对"减库存即时生效"没有任何确认弹窗。
- 建议：前端在 `quantity < 当前值` 时强制二次确认（列出差额与影响），或在页面上把该字段改成只读。

### E-04 🟡 支付宝端的 appid 依赖构建期注入，缺配会让产物不可用

- 证据：`clients/consumer-mp/src/manifest.json:15` 的 `mp-alipay.appid` 为空串；`.env.production.example:4-6` 明确"不配 `MP_ALIPAY_APPID` ⇒ `build:mp-alipay` 直接失败（产物会是 touristappid）"；本机 `.env.development.local:10` 有值。
- 影响：这比"静默用 touristappid 上传"安全，但发布流水线必须显式配置，否则构建失败或只能在模拟器跑；12-22 报告关于"支付宝端 app_id 选择依赖部署"的结论仍需在部署侧确认：登录换取 user_id 用的是小程序 appid 还是网页应用 appid。
- 建议：CI 增加 appid 非空断言；部署清单写明"小程序应用 appid ≠ 网页应用 appid"。

### E-05 ℹ️ 消费者端会话代际守卫已修，长轮询封顶仍未复核

- 证据：`use-session-poll.ts:103-135, 204-208` 已有 `pollGeneration` 守卫，迟到响应不会覆盖新会话——12-22 报告 C-01 判定**已修复**。
- 未复核：C-02（10 分钟封顶后无法恢复）本轮未取证，保留 12-22 结论待复核。

---

## 七、修复优先级

| 优先级 | 事项 | 理由 |
|---|---|---|
| P0（上线前） | S-01 审批人可达性校验/兜底 | 盘盈和手工入库会永久卡住，且无告警 |
| P0（上线前） | E-01 审批明细页/弹窗 | 直接动库存的审批不能盲批 |
| P1 | S-02 统一缺口与出库口径 | 多发货、库存占用、现场余货 |
| P1 | S-03 存量任务迁移/批量取消 | 上线当天补货员会被 409 挡住 |
| P1 | E-03 / S-04 减库存二次确认或改报损单 | 不可逆误操作 |
| P2 | S-05 商户端待审批展示、S-06 幂等、S-07 成本口径、E-02、E-04、C-01 预检 | 体验与账务一致性 |

---

## 八、未覆盖与待核项

1. 12-19～12-22 其余提交（`cc95af23` 多柜同步异步、`58d81e36` 退款幂等、`91c72e0c` 告警/导入/迁移闸门）未逐行复核，沿用 12-22 报告结论（其列 3 条多柜同步中危本轮未见对应改动）。
2. 争议录像闸后端 `DisputeService.validateVideoReviewGate` 的失败语义（C-03）未取证。
3. 成本/财务记账链路（盘盈、报损、采购入库金额）未取证，S-07 按"待确认"处理。
4. 未运行编译、单测或 E2E；本报告结论全部来自静态代码与 diff 阅读。
5. 审批流程"驳回后重新提交"路径未复核（`ApprovalWorkflowService.start` 有 REJECTED 重启分支，但新单据是否允许重新提交未验证）。
