# 四端「空壳」审计手册（D1/D2/D3/B + 运行态漂移）

> 2026-12-01 首次全量四端审计的判据、盲区与误判史沉淀。复用前先读「总原则」。
> 脚本：`scripts/audit/{d1-writeonly-config-scan,d2-fake-column-scan,d3-half-shell-scan,ghost-field-scan,shell-scan}.mjs`（非门禁，手动跑）。
> 门禁：`scripts/check-runtime-drift.mjs`（preflight 5.5 节，代码 + DB schema 双漂移比对）。
> 详细证据与勘误全记录：仓库外 `.tmp/D2-fake-table-report-20261201.md`、`.tmp/D3-half-shell-report-20261201.md`（会话产物，已过期可删，教训已入 lessons-learned #525–529）。

## 0. 总原则（每条都是从误判里换来的）

1. **「读取面全集 = 后端业务读 + 四端前端消费」。** 配置存后端、前端消费是标准模式；
   只扫后端 Java 会把跨端配置判成假控件（#525：useStockingList 控制商户端首页入口）。
2. **资源名搜索抓不到跨层转发。** 商户端 → 商户代理 → ops 接口，路径形态完全不同（#526）。
   「零引用接口」定性前先查代理/网关层。
3. **响应缺 key ≠ 字段不存在。** `@JsonInclude(NON_NULL)` 省略 null；前端 `v-if`/`||`/`??`
   守卫说明作者本就预期可空（#527）。
4. **运行态滞后有两面：代码镜像 + DB schema。** 迁移写在代码里、没跑到库，查表结构的
   结论全部失真（#528：据旧 schema 删了正确功能列，当日 revert）。
5. **判据必须自检。** 注入已知样本（假字段能检出 / 已知合法样本不报），还原后归零——
   恒绿与恒红同害。
6. **候选 ≠ 结论。** 每条候选必须逐层深挖（转发层 → 守卫 → NON_NULL → 迁移状态 →
   Service 层守卫）后才可定性。首日 5 个「真发现」最终 4 个被推翻（#529）。

## 1. 判据总览与选择

| 判据 | 抓什么 | 依赖 | 耗时 | 盲区 |
|---|---|---|---|---|
| 静态空壳（shell-scan） | 死按钮/硬编码/占位页 | 无 | ~10s | 语义层空壳全抓不到；首轮 2154 条噪音，修判据后仍 36 条全误报——**只当筛子** |
| D1 假控件（v2） | 有 UI 但零消费的配置字段 | 无 | ~30s | 只覆盖「配置类 DTO」；消费在非代码处（文档约定）仍漏 |
| D2 假表格 | 列字段 vs 接口真实响应 key | dev server + 登录态 + 数据 | 80 页 ~5min | NON_NULL 省略（已修：守卫识别）；**数组为空的表无法判定**（需造数）；一页多表可能匹配错数组 |
| D3 半空壳 | 后端写接口前端零引用 | 无 | ~20s | 跨层转发盲区（已勘误）；「前端调了但按钮被 v-if 收起」抓不到 |
| B 幽灵字段 | 前端字段 ∉ 契约∪表列∪本地声明 | 无 | ~30s | 真值含 openapi 全部 DTO ⇒「DTO 有、表无」掩盖（那类需 D1 动态改值验证） |
| 运行态漂移（**门禁**） | 代码/DB schema 落后于运行态 | docker | ~5s | 镜像 tag 必须带 commit sha（`:local` 跳过） |

**决策顺序**：跑 D3 + B + D1（便宜、纯静态）→ 跑 D2（要环境）→ 对候选逐条深挖 → 动态改值验证只做最后筛剩的少数。

## 2. 各判据要点与已修判据 bug（改判据前先看，别再踩）

- **D2 v1→v3 的三次推翻**：全局 key 收集 → 按数组分组 → CrudTable 重合度匹配（≥60%）。
  已知陷阱：`el-button-group` 被 `\b` 误匹配；属性内 `x > 0` 让 `indexOf('>')` 截断标签；
  一版登录态过期时页面不发业务请求 ⇒「数组为空」全是假的——**页面健康检查必须先行**
  （「权限加载失败/重新登录」字样 → 该页 SKIP 并单独告警，结论标注「不完整」）。
- **D1 v1→v2**：绑定正则的行尾锚 `\s*$` 会漏 `v-model="x">`；「未分类行」不得计入真读
  （多行 DTO 构造参数行）；`MerchantDeviceSettingsDto` 的 tempXxx/firmwareVersion 是
  **设备状态快照**而非配置——「无 UI」对它们是正常形态，不是缺陷。
- **B 判据**：只扫模板表达式（`{{ }}` 与绑定属性值），全文扫会把英文单词当字段名。
  自检方式：注入 `row.zzzGhostFieldXyz` 必须检出，还原后归零、md5 一致。
- **D3**：排除 `/internal/**`、`notify|callback|webhook` 回调；索引必须含
  `packages/shared-api/src`（漏了会把登录接口判成零引用——自检样本就是它）。

## 3. 运行态漂移门禁（check-runtime-drift）

- 判据：镜像 tag 里的 commit sha vs HEAD（代码滞后）；migration 目录最高 V 号 vs
  `flyway_schema_history` 最高版本（schema 滞后）。
- 分级：滞后且区间含后端/迁移改动 ⇒ error；仅前端/文档 ⇒ warn；
  **默认只 WARN，`--strict`（preflight --full）才 exit 1**——硬阻断会逼人绕过门禁。
- 首跑实测：运行镜像落后 HEAD 256 个提交；schema 检查在 V523 事故后上线。
- 环境不可用（docker 缺失 / 无容器）⇒ SKIP exit 0，不拦 preflight。

## 4. 造数要点（让「数组为空」的表可判定）

- id 用 `8888` 前缀 18 位数字：兼容 `Long.parseLong`，不与真实雪花 id（1793xxx）冲突，整批可清理。
- `cabinet_order.session_id ↔ shopping_session.order_id` 是**循环外键**且不可延迟：
  先插 session（`order_id` 置 NULL，该列可空）→ 插 order → `UPDATE` 回填。
- 幂等：开头按前缀 DELETE 三表；结尾 SELECT 核对行数。
- 造完必须「SQL 真值 vs 接口返回」双向对账（如今日订单数、营收分）——证明数据被业务逻辑消费。
- 覆盖策略：按**要测的页面所属域**逐域造（订单域已通；钱包/结算/仓储/营销/设备运维未造），
  不做全量——每域都要摸外键与状态机，全量成本不成比例。

## 5. 已确认的真发现（2026-12-01 终账）

| 发现 | 处置 |
|---|---|
| 商户「联系人」列恒空 | ✅ `merchant.contact_name` 列早就在库里，实体/DTO 漏映射——补齐 + 改值验证 |
| 余额退款「用户/审核人」列恒兜底 | ✅ 11-28 已修但镜像停在 11-23——重建镜像即愈（促成了漂移门禁） |
| 备货类型/理货模式 radio 零消费 | ✅ 已下线（worktree 批次） |
| `POST /auth/admin-login` | **保留**：有节流锁定 + TOTP + 运营校验，与 admin-password-login 防护相当（少一层可配置的图形验证码），删除收益为零 |
| `commercial-flow/run` | 保留：AU-124 双保险守卫（mockEnabled + StartupValidator） |
| `bind-openid` | 保留：mockEnabled 守卫到位 |
