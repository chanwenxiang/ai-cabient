# ISSUES 复核表（`fixing` 的 P0/P1）

> 复核日期：2026-12-16
> 依据：`docs/testing/PRE_PRODUCTION_TEST_PLAN_2026-12.md` §15.2 复核手段
> 环境：测试服务器 `https://cabinet.easygovm.com`（SSH `ai-cabinet-prod`），profile `prod`，部署 SHA `e2643a1ff27f3dcc4420c36b741dae25dc4706ae`（`.last-deployed-sha` + 容器镜像 tag），数据库 `aicabinet@V578`
> 仓内基线：HEAD `da096af7`（仅比 `origin/dev`/部署 SHA 多 1 个文档提交）；修复源码与部署版本一致
> 复核范围：`ISSUES.md` 中状态含 `fixing` 的 **P0 4 条 + P1 21 条 = 25 条**

## 一、复核方法与口径

1. **找提交**：`git log --all --grep=MA-xxx`；无 MA 编号提交的条目用 `git log -S<修复特征标识> -- <文件>` 定位引入提交。
2. **是否合并主干**：`git branch -r --contains <sha>`（`origin/dev`）+ `git merge-base --is-ancestor <sha> e2643a1f`（0=是部署 SHA 祖先）。
3. **是否已部署**：服务器 `.last-deployed-sha` 与 `docker ps` 镜像 tag 均为 `e2643a1f`；后端修复在该 SHA 内即视为已部署；**小程序端修复仅在源码内，release 包尚未上传微信/支付宝平台**，需真机/automator 实测前先上传体验版。
4. **是否实测**：计划要求证据路径为 `output/testing/<runId>/...`。本轮只完成 P0 前置（脚本/登记表/只读基线/路由探测），**尚未执行业务测试，25 条均无实测证据**。
5. **源码核实**：对每条修复特征做了当前 HEAD 源码命中检查（如下表结论）。

## 二、复核结论总览

- **源码已提交并进入主干/部署**：**25 / 25**（修复提交全部是 `origin/dev` 与部署 SHA `e2643a1f` 的祖先）。
- **有实测证据**：**0 / 25**（`output/testing/` 尚未产生对应证据；不采信「单测绿」替代业务实测）。
- **结论**：25 条全部**不能标 `fixed` 关闭**，维持 `fixing`，统一列入「待实测 / 上线阻塞清单」；其中 4 条 P0（MA-513/514/515/516）实测通过前**不得放行**。
- **状态差异提醒**：`ISSUES.md` 内多条仍写「未提交 / 未部署」，与实际 git 历史不符（实际均已提交并部署到 `e2643a1f`）；仅在 `ISSUES_RECHECK.md` 记录，未回写 `ISSUES.md`（避免未实测就改台账状态）。

## 三、逐条复核表

| MA 号 | 级别 | 提交 SHA | 是否合并主干 | 部署 SHA | 实测证据路径 | 结论 |
|-------|------|----------|--------------|----------|--------------|------|
| MA-513 | P0 | `2e13e25b` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（商户争议详情下发可空核验判据 + `videoReviewed/noVideoAck` 回传）；**未实测**→维持 fixing；需测商户结案 KEEP/WAIVE/CONFIRM 三路径与缺勾选 400 |
| MA-514 | P0 | `2e13e25b` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`WalletPage` 202 在途提示、保留 `pendingRequestNo`、`payoutPending` 禁重复提交）；**未实测**→维持 fixing；需实测提现 202 在途再点一次不生成第二笔 |
| MA-515 | P0 | `2e13e25b` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`applyMerchantSalesLock` / `requireMerchantLockOwnership` / `salesLockOwnedByMerchant` + 前端平台锁置灰）；**未实测**→维持 fixing；需测平台锁/欠租锁解锁 409、商户停售→恢复售卖正常 |
| MA-516 | P0 | `2e13e25b` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`MAX_PENDING_EVIDENCE=20`、`countUnreferencedDeviceStocktakeEvidence`、分布式锁串行化）；**未实测**→维持 fixing；需测第 6 张/被引用凭证保留/并发上传 |
| MA-517 | P1 | `2220a31e` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（picker 前置「未分类」、`persistUnsavedLines` 与差异归零不传原因）；**未实测**→维持 fixing |
| MA-518 | P1 | `1008215c` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`loadDevice(autoOpen, keepResult, keepEvidence)` 下拉保凭证）；**未实测**→维持 fixing |
| MA-519 | P1 | `1008215c` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`gatherError: 'forbidden' \| 'network' \| null`，403 不降级成 `bound=false`）；**未实测**→维持 fixing |
| MA-520 | P1 | `f1d0f895` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（详情态下拉先 `persistUnsavedLines` 失败放弃刷新）；**未实测**→维持 fixing |
| MA-521 | P1 | `1008215c` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`isTerminalStocktakeStatus` / `isBlindActive` 列表与详情同口径遮蔽）；**未实测**→维持 fixing |
| MA-522 | P1 | `1008215c` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`loadPhotos` 单张失败跳过并保留已成功项 + 失败提示）；**未实测**→维持 fixing |
| MA-523 | P1 | `2220a31e` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（列表现价改走 `resolveUnitPriceCents` 同源 + 钉测 `disabledOverrideMustNotAffectListEffectivePrice`）；**未实测**→维持 fixing |
| MA-524 | P1 | `1008215c` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（settlements 日汇总失败先清空不留旧区间）；**未实测**→维持 fixing |
| MA-525 | P1 | `2220a31e` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`settlement-detail` 先 `refreshMe` + `permUnknown`，失败清空当前 tab）；**未实测**→维持 fixing |
| MA-526 | P1 | `1008215c`（`829ce7a9` 同文件） | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`formatDateShort` 纯日期格式化，批次「计划」不再带时分）；**未实测**→维持 fixing |
| MA-527 | P1 | `1008215c` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`orders` 状态 Tab 补 `PARTIAL_REFUNDED` + `shouldExcludeZero` 放行）；**未实测**→维持 fixing |
| MA-528 | P1 | `2220a31e` + `829ce7a9` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`DeviceSalesLockService.displayLockReason` + admin `salesLockReasonText`，商户/报表/导出不再外泄 `merchant-portal`）；**未实测**→维持 fixing |
| MA-534 | P1 | `d63a59ce` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`DevicePresenceService` 判据 `lastHeartbeatAt==null && lastOfflineAt==null`；`DeviceInfoMapper` SQL 同源注释；`DevicePresenceAutoLockSqlIT` 存在）；**未实测**→维持 fixing |
| MA-536 | P1 | `2220a31e` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`isAbsoluteHttpUrl` / `downloadPlainFile` / `downloadDisputeEvidence` 区分绝对预签名 URL）；**未实测**→维持 fixing |
| MA-587 | P1 | `866e3d89` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`amountsDiffer` 区分口径回填 `LOW` 与迟到分账 `HIGH`）；**未实测**→维持 fixing |
| MA-589 | P1 | `bb7ba55f`（`a38bfd6a` 登记） | 是（origin/dev） | `e2643a1f` | 本机门禁复跑通过（非业务实测，`output/testing` 无证据） | 源码/基线已核实（`check-tx-remote-call.mjs` test 19 断言 + `--self-test` 6/6 + 主扫描 1011 Java/1190 事务方法无新增）；**业务实测不适用（门禁工具链条目）**→建议复核人确认可关闭，仍待签字 |
| MA-595 | P1 | `bb7ba55f` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`placement-event-queue.ts` `flushing` 清空挂到赋值后 + 空队列 flush 回归用例）；**未实测**→维持 fixing |
| MA-607 | P1 | `d63a59ce` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`LineWithdrawService.finalizeFromChannel` 内 `recordLinePayoutQuietly` 终态汇聚登记）；**未实测**→维持 fixing |
| MA-608 | P1 | `d63a59ce` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`rechargeRefundIdempotencyKey(..., attempt)` 带退款轮次 `:A{n}` + `RechargeRefundDebit`）；**未实测**→维持 fixing |
| MA-609 | P1 | `d63a59ce` | 是（origin/dev） | `e2643a1f` | 无 | 源码已核实（`V563__platform_bill_line_refund_no.sql` + 微信/支付宝解析器 `platformRefundNo`）；**未实测**→维持 fixing |
| MA-610 | P1 | `a362b072` | 是（origin/dev） | `e2643a1f`（小程序未上传） | 无 | 源码已核实（`ensurePartialRefundIndexed`、索引为空不清扫）；**未实测**→维持 fixing |

## 四、上线阻塞清单归口（未实测前）

- **P0 阻断（4 条，实测通过前不得放行）**：MA-513、MA-514、MA-515、MA-516。
- **P1 待实测（21 条）**：MA-517/518/519/520/521/522/523/524/525/526/527/528/534/536/587/589/595/607/608/609/610。
- **实测归属建议**：
  - merchant-mp 端页面类（517/518/519/521/522/524/525/526/527/528/536）：W3 商户运营，需用最新 release 包上传体验版后实测；
  - consumer-mp（595/610）：W2 消费者交易；
  - 后端资金/对账/任务类（587/607/608/609/534）：W4 财务对账 / W8 非功能；
  - 门禁类（589）：本机门禁链与 CI 已复核，待测试负责人签字确认；
  - P0（513/514/515/516）：分别归 W3（商户端争议/提现/柜机详情/盘点）与接口层验证，优先安排。

## 五、备注

- **MA-654**：已不在 `fixing` 列表（2026-12-15 fixed，旧学习链已退场；当前 `services/` 零 `gather-finish-notify` 命中；`check:jiangyi-gather-chain` 已建并绿）。
- 本表只做 P0 阶段逐条复核；业务实测完成后在对应条目回填 `output/testing/<runId>/...` 证据路径，再由复核人决定是否将 `ISSUES.md` 状态改为 `fixed`。
