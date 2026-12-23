# 分仓补货落地（对照 easygo，小步）

> 来源：2026-10-04 会话（补货员与公司不在一地、仓在补货员附近）。  
> **不要**把商户要货当天作业入口；**不要**一次抄旧系统整包。

## 现场口径（easygo）

1. 仓跟人走：补货员/线长手机号绑一个分仓。
2. 采购进自己的仓：申请 → 审核 → 货送到该分仓。
3. 每天补柜不申请要货：缺货量 = 货道额定 − 当前库存；到柜开门改库存。
4. 月结：该仓应有 vs 实盘 vs 本月上柜件数。

## 本仓现状

| 步 | 状态 |
|---|---|
| 3 的闸门 | **已做**：商户要货无 `outboundId` 显示「待备货」，不出现「去补货」 |
| 1 人绑仓 | **已做**：`warehouse.manager_user_id`（**V302**）；后台「仓库概览」可看/可改负责人。省略 `managerUserId` 不改绑人；`0` 清空 |
| 1 柜机归线 | **已做**：`device_info.home_warehouse_id`（**V303**）；列表/新建/资产页可选所属仓。省略字段不改；空串解绑 |
| 2 采购进分仓 | **已做**：日常采购只入已指定负责人的仓；补货员小程序「我的 → 采购入库」提交到本人分仓（不走 `ops:procurement:edit`） |
| 3 日常从仓到柜 | **出库已接所属仓**：规划路线/接要货生成出库时按柜机 `home_warehouse_id` 扣库存；无所属仓或混仓拒绝；无出库仍不「去补货」 |
| 4 月结一张表 | **已做（件数）**：库存与盘点 →「月结」；应有=上期+入库+调入−退货−调出−上柜；实盘取本月最近完成盘点；与结算 GMV 分开 |

## 推荐顺序（仍按此写，禁止并行铺开）

1. **人绑仓**：仓库 `manager_user_id`；后台编辑仓库时选择负责人。
2. **采购进分仓**：收货仓默认负责人的仓；无负责人则禁止当日常入口。
3. **日常从仓到柜**：缺货建议 → 出库 → 补货任务；无出库不「去补货」（闸门已在）。
4. **月结一张表**：应有 = 上期 + 采购入库 + 调入 − 调出 − 上柜 − 损耗；再对实盘。

要货只留给商户喊缺货，不是补货员每天入口。

## 保存约定（人绑仓）

- 后台编辑仓库会带 `managerUserId`：正数绑定，`0` 或清空下拉则解绑。
- CSV 导入不带该字段 → 后端当作「不改」，避免把已绑人冲掉。

## 保存约定（采购进分仓）

- 指定 `warehouseId`：仓必须存在且 `manager_user_id` 非空，否则中文错误拒绝。
- 不指定仓：取当前操作人作为负责人的第一家 `ACTIVE` 仓；没有则拒绝。**禁止**再落到无主默认中心仓。
- 后台新建采购下拉只列已绑负责人的仓；默认当前登录人的仓，否则当前筛选仓，再否则第一家有负责人的仓。
- 补货员小程序「采购入库」：`GET/POST /api/v2/merchant/satellite-purchase/*`，仓强制为当前人 `manager_user_id` 的 ACTIVE 仓；无仓拒绝。要货入口仍独立。
- 待收货单可在「单据」里确认收货（批次/到期日必填），库存入本人分仓；不能收别人的仓。

## 保存约定（日常从仓到柜）

- 规划补货路线生成出库：未指定仓时用柜机 `home_warehouse_id`；同一路线柜机必须同一所属仓。
- 仓必须已指定负责人，否则不能日常出库。**禁止**落到无主默认仓。
- 商户「缺货巡柜」只看缺口，不把要货当天作业入口；要货入口仍在柜机详情。
- 补货员日常采购走「采购入库」，不要货。

## 保存约定（月结一张表）

- 后台「库存与盘点 → 月结」：须选仓库和月份（上海时区）。
- 应有不含盘点调整；损耗单独列；实盘来自本月最近一次 COMPLETED/ADJUSTED 盘点。
- 只计件数，不写金额，不进结算 GMV。

## 月结对齐财务口径（2026-10-13 用户拍板）

**盘点节奏**：月末最后一天全盘（如 31 号），把柜机货全部拉空一起盘总库存——实盘来源可靠，每月 1 日自动生成上月月结草稿时取到的就是月末完成的盘点。

**字段对照（财务现行 18 列 ↔ 系统字段）**：

| 财务字段 | 系统字段 | 备注 |
|---|---|---|
| 库存月份 / 分仓名称 | yearMonth / warehouseName | 已有 |
| 商品sku / 商品全称 | skuId / skuName | 已有 |
| 上期盘点 | openingQty | 已有 |
| 采购入库 | purchaseInQty | 已有（satellite-purchase） |
| 仓库调入 / 仓库外调 | transferInQty / transferOutQty | 已有 |
| 机器补货 | restockQty（上柜） | 已有 |
| 摇机损耗 / 过期损耗 / 客情用水 / 费用抵扣 | **待拆：损耗单列 → 四列** | 过期损耗可从过期调整流水归集；其余见下 |
| 仓库应有 | expectedQty | 公式加扣四类损耗 |
| 实际盘点数 | countedQty | 已有（月末全盘） |
| 差异 | gapQty | 已有 |
| 单价 | **待加列**（= 目录采购成本） | 现在只落金额不落单价 |
| 金额 | gapAmountCents | 已有 |

**损耗四类的来源设计**：
- **客情用水**：不走手工补录——补货任务加「补货目的」类型（正常补货 / 客情用水），从分仓出库时带类型，月结按类型归集出「客情用水」列（例：5 月 1 日给某柜补客情水 20 瓶 = 一条客情类型的补货任务）。领用可追溯，月末自动汇总。
- **过期损耗**：从已有过期/盘点调整流水自动归集。
- **摇机损耗 / 费用抵扣**：财务在月结草稿阶段手工补录（草稿行可编辑，生成后、审批前填写）。

**自动生成**：xxl-job 托管任务 `warehouse-monthly-close`（每月 1 日 02:00，上海时区），为每个 ACTIVE 仓生成上月草稿；已审批（APPROVED）仓/月跳过，DRAFT 重生成（幂等）。**系统只算差异明细（件数+金额），不做任何扣款动作**——财务核对后线下实际扣钱；CLAIM 处置进索赔台账仅为挂账。

**与旧系统（easygo）对照**：旧系统 opt_stock_record_daily 按 SKU×天记应有/实际，盘点=改实际数，差异线下算、无自动扣款——本方案保留「线下扣钱」口径，差异计算与台账化比旧系统强。

## 要货下线、自主补货上线（2026-10-13 用户拍板，修正上文「要货只留给商户喊缺货」等旧结论）

**拍板**：要货（申请→运营审批）整链下线——商户端页面/入口、后端 6 端点、`merchant_replenishment_request(_line)` 表（**V346** DROP）全部删除。理由：补货员异地有自己分仓，日常补货不该「向仓库喊一声」走审批；旧系统（easygo）也无要货概念。

**替代能力 = 自主补货**：`POST /api/v2/merchant/replenishment/self-initiate`（权限沿用 `merchant:replenishment:request`），无审批直接生效：校验柜机 `home_warehouse_id` 负责人 → 建路线+PENDING 任务 → 有库存则生成出库并出补货明细，**无可用库存直接拒绝（2026-12-23 收口：所有商品必须先采购入库/调拨入库，取消 RESTORM 草稿行兜底，禁止无出库单上架）** → 审计 `MERCHANT_SELF_REPLENISH`。商户小程序「发起补货」页（`pages/self-replenish`）明细按缺货/销量建议预填，提交后直达补货任务。

**门禁**：`scripts/check-merchant-endpoints.mjs` 拒绝式清单钉死 `pages/request`、`replenishment/requests` 字面量（能红已负向验证）；后端端点半边由 check-openapi-types 钉住。上文第 17/21/31/43/50 行关于「要货入口保留/待备货」的表述**就此作废**，勿再引用。

## 柜机非补货入口收紧（2026-12-23 混合模式，V589）

- **可售来源白名单**：采购/调拨入库（仓库出库 → 补货任务完成）、原订单退款回库、经审批的盘盈凭据。其他入口不得直接增加柜机可售库存。
- **盘盈 = 调整单 + 审批**：开门柜盘点盘盈（`MerchantDevicePortalService.submitDoorStocktake`）、运营盘点（`InventoryOpsService.stocktakeAdjust`）、后台手工调库正向差额（`AdminDashboardService.upsertDeviceSkuInventory` / `OpsReplenishmentAdminService.upsertInventory`）均先写 `inventory_adjustment` 并发起 `INVENTORY_ADJUSTMENT` 审批（禁止提交人自审；定义未配置/停用直接 409，不生成孤儿单）。审批通过后生成 `GAIN-<docNo>-<id>` 盘盈凭据批次入可售库存，同时留原因、凭证、成本快照（`sku_catalog.unitCostPerPieceCents`）、审批人/备注与前后值审计；驳回或未通过前库存不变。同一柜×商品同时只允许一张待审批盘盈单（部分唯一索引兜底）。
- **盘盈原语 Fail-closed**：`InventoryLotService.stocktakeAdjust` 对 `delta > 0` 直接 409，必须走 `InventoryAdjustmentService.requestGains`；盘亏/持平仍即时按 FEFO 落账（`ADJ/STOCKTAKE`）。后台减库存仍走 `pullOff` FEFO 报损。
- **退款回库限额**：`InventoryService.restoreForOrder` 先经 `InventoryLotService.restoreFromDeductedBatches`，按 `inventory_movement`（`ref_type=ORDER`、`ref_id=orderId`）还原原扣减批次和「原扣减 − 已回库」余量，最多补回原扣减数量，跨批次 FEFO 扣减按原批次分别回补；无扣减流水的历史订单才走旧兜底。
- **审批入口**：运营后台审批待办（`/api/v2/ops/admin/approvals/inbox`）对 `INVENTORY_ADJUSTMENT` 支持内联通过/驳回；审批接口 `POST /api/v2/ops/admin/inventory-adjustments/{docNo}/review`，列表 `GET /api/v2/ops/admin/inventory-adjustments`。

## 仓库手工入库审批（2026-12-23，V590）

- **不再直增库存**：后台「其他入库」（`POST /warehouse/inbound`）与「入库到货位」（`POST /warehouse/bins/stock/inbound`）提交时只校验并落 `warehouse_inbound_adjustment` 待审批单，发起 `WAREHOUSE_INBOUND` 审批流（`approval_definition.no_self_approval=TRUE`，节点 `PERM ops:warehouse:edit`，禁止提交人自审；定义未配置/停用直接 409 整单回滚）。提交返回 `WarehouseInboundApprovalDto`（含 `docNo`/`status=PENDING`）。
- **审批后落账**：审批通过且流程全部节点完成后，`WarehouseInboundApprovalService.review` 先以条件 UPDATE（`WHERE status='PENDING'`）占位，再按提交快照 JSON 在同一事务调用 `WarehouseService.inbound` / `WarehouseBinService.inboundToBin` 落仓库/货位库存；落账失败整事务回滚，审批单保持 PENDING。驳回或多节点未走完前库存一分不动。
- **审批入口**：审批待办对 `WAREHOUSE_INBOUND` 支持内联通过/驳回；接口 `POST /api/v2/ops/admin/warehouse/inbound-adjustments/{docNo}/review`；待办跳转 `/warehouse/stock`。后台两个入库弹窗改为「提交审批」并提示审批通过后入账。
- **幂等**：其他入库同提交人 + `requestId` 复用返回原单号（内容不同 409）；货位入库同仓同内容已有 PENDING 单时复用原单，避免重复提交叠加入库。

