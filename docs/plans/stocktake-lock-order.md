# 整仓盘点锁序与报损口径 —— 方案文档（#82 / #78）

> 来源：`docs/CODE_REVIEW_2026-12.html` §11 仓库与补货域（第五轮补审）#82、#78。
> 状态：**方案，未落地**（本批不改任何代码；涉及的三个文件是主会话并行区禁改文件）。
> 成稿：2026-12-06。

---

## 一、#82 整仓盘点过账：锁序死锁窗口

### 1.1 现状

整仓盘点的「过账」（复盘调整）链路：

- 入口 `WarehouseStocktakeService.adjust`（`WarehouseStocktakeService.java:305-307`）：
  `@Transactional` 事务先开，`runWithStocktakeLock`（盘点单 Redis 锁
  `warehouse:stocktake:{id}`）在**事务内**取/放。
- `doAdjust`（:309-374）在**同一个事务里遍历全仓所有 DIFF 行**（行序 =
  `findByStocktakeIdOrderByLineIdAsc`，即 line_id 序，**未按 sku/batch 排序**），
  逐行调用 `WarehouseService.adjustStocktake`（`WarehouseService.java:364`）：
  - 每行取瞬时 Redis 批次锁 `warehouse:stock:{wh}:{sku}:{batch}`
    （`runWithStockLock`，:2026-2040，**调用返回即在 finally 解锁**）；
  - 然后取 `warehouse_inventory` 行 FOR UPDATE（:371-372）+
    `warehouse_bin_stock` 行 FOR UPDATE（:383-386）。
  - Redis 锁是每行瞬时的，但 **DB 行锁跨行累积、一直持到整单事务提交**。

对照发运链路 `WarehouseService.doShipOutbound`（:1009-1067）：
出库单 Redis 锁 → 明细行**按 `(skuId, batchNo)` 排序**（:1037-1043，P2-7 修复）
后逐行取 `warehouse_inventory` 行锁 + `warehouse_bin_stock` 行锁。

### 1.2 风险

1. **PG 行锁死锁窗口（主风险）**：盘点过账按 line_id 序取行锁，发运按
   (skuId,batchNo) 序取行锁。两个事务对同一仓的重叠批次交叉持锁时
   （整仓盘点过账 vs 并发发运、或两张盘点单并发过账），双方各持对方要的下一行，
   触发 PG 死锁检测、一方被中止 500。P2-7 只修了发运侧同序，盘点侧从未参序。
2. **锁在事务内（§04 MA-276 同族，与 §10#70 同型）**：`runWithStocktakeLock`
   在事务内取锁、事务提交前解锁，防重窗口与 SiteRentBillService 原缺陷相同。
3. Redis 瞬时锁 + 跨行 DB 锁的混合态：Redis 批次锁保护不了「整单过账」这个
   临界区——它只在单行内有效，行与行之间锁已释放而 DB 行锁还攥着。

### 1.3 方案（两步走，顺序不能反）

**第一步（低风险，纯排序）**：`doAdjust` 在遍历前把待过账 DIFF 行按
`(skuId, batchNo nullsLast, binId)` 排序（nullsLast 对齐 P2-7 的
`Comparator.nullsLast(naturalOrder())`），再逐行过账。

- 效果：同单多行、以及与发运并发时，行锁获取顺序全局一致 ⇒ 消除 PG 死锁窗口。
- 代价：行处理顺序变化（对结果无影响——每行独立过账，行间无顺序依赖）。
- 波及文件：`WarehouseStocktakeService`（主会话并行区，待接入）。

**第二步（结构，锁挪出事务）**：对齐 DisputeService `runWithOrderLockOnly` 范式
（锁最外层、事务在内）：

- `adjust` 去掉 `@Transactional`，改为「无事务外壳取盘点单 Redis 锁 →
  `self.` 代理调用 `REQUIRES_NEW` 事务方法」；同法处理 `complete`/`cancel`。
- 顺手把「每行瞬时 Redis 锁」升级为**整单预取**：进事务前按排序结果
  全量 `tryLock` 涉及批次的 stock 锁集合（任一失败即整体 409 释放重试，
  all-or-nothing），过账全程持锁、finally 统一释放——消除「行间锁真空」，
  也让 Redis 锁与 DB 行锁的持有窗口对齐。
- 不建议直接上「仓库级单锁」：整仓过账持仓库锁会把并发发运/收货全部串行化，
  盘点低频但过账事务长（全仓行数），颗粒度太粗；批次集合预取足够。

**验证建议**：并发集成测试——同一仓「盘点过账 × 发运」双线程对同一批批次
交叉行序，修复前可复现死锁 500，修复后双双成功或一方 409。

---

## 二、#78 盘点差异无金额、不进报损台账

### 2.1 现状

同一物理事实（「货少了」）在系统里有两条互不相通的口径：

- **盘点差异**：`WarehouseService.adjustStocktake`（:364）把账面直接对齐实盘，
  写 `warehouse_movement` STOCKTAKE 流水——**不落 `inventory_write_off`、
  无任何金额**（`WarehouseStocktakeService.java:336` 侧只有 diffQty/diffReason 分类）。
- **报损链路**：`InventoryOpsService.writeOff`（`InventoryOpsService.java:85-149`）
  落 `inventory_write_off` 台账 + `cost_cents` 货值（仓库侧 V313；货值口径
  §11#85 已修为「批次入库实价 latestUnitCostCents 优先、目录价回落」）。

后果：报损台账、日毛利固化里的 `writeOffCents`（`FundBillService.doSolidifyMargin`
读 `sumCostCentsBetween`）都**看不见盘点差异**——整仓盘亏 100 件货，损耗报表不动、
毛利不减、无法追责，财务总损耗口径分裂。

### 2.2 方案 A（推荐：盘亏自动生成报损台账行）

盘点过账时，`diffQty < 0` 且 diffReason 属于「实损类」（DAMAGE / EXPIRED /
LOST 等可映射到 `InventoryOpsService.WRITE_OFF_REASONS` 的分类；
MISENTRY_LOSS 等「记账错误」类**不生成**——那是账错了不是货没了，强行进报损
会二次计损）：

1. 过账事务内同步生成 `inventory_write_off` 行（warehouse 侧，binId 取盘点行），
   `ref_type='STOCKTAKE_LINE'`、`ref_id=stocktakeLineId`；
2. 货值复用 §11#85 口径：批次入库实价优先（`latestUnitCostCents`），无入库记录
   回落目录价并在 remark 注明；
3. 防重：需要 `inventory_write_off` 加 `(ref_type, ref_id)` 部分唯一索引（新迁移，
   历史行 NULL 不受检）——`line.status=ADJUSTED` 是应用层防重，行级 selected
   重过账场景需要 DB 兜底；同 #70，不可改已应用迁移。
4. 口径切换说明：`writeOffCents` 从切换日起含盘点差异，**历史日不回算**
   （同 P1-39 的 formula_version 纪律）；报表文案需同步说明「报损台账含盘点盘亏」。

### 2.3 方案 B（声明式，不生成台账行）

不动链路，只在报表/文档显式声明「报损台账只含主动报损，盘点差异单列，
两者之和才是总损耗」。

- 代价为零，但损耗追责与索赔（对齐 #77 调拨在途损耗的诉求）依旧无载体，
  且「两个数相加才对」这类口径最容易在下一个需求里被忘掉。
- 若产品/财务拍板「盘点差异不进报损」，选 B 并把口径写进
  `InventoryOpsService` 与报表页注释，防止下一次口径分裂。

**需人工判断**：A/B 选型 + 「实损类 diffReason → WRITE_OFF_REASONS」映射表
（现两套分类词表不同名，需业务逐词确认，不是纯技术决策）。

### 2.4 落地顺序建议

#82 第一步（排序）→ #82 第二步（锁挪出事务）→ #78 方案 A（依赖过账链路
已稳定，且新迁移要加 `inventory_write_off` 唯一索引，避免同批改两次同链路）。
