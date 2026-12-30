# 部署清单（Staging / Production）

与 [PRODUCTION.md](PRODUCTION.md) 互补：本文是可勾选的上线步骤。

---

## 1. 本地 / 演示（已完成能力）

| 步骤 | 命令 |
|------|------|
| 启动全栈 | `cd infra && docker compose -f docker-compose.yml -f docker-compose.apps.yml --profile apps up -d --build` |
| 完整 E2E | `.\scripts\verify-step1.ps1 -Build` |
| Phase A 效期/补货 | `.\scripts\e2e-inventory-phase-a.ps1` |
| Phase B 仓配 | `.\scripts\e2e-warehouse-phase-b.ps1` |

**演示数据（Flyway V25）：** 6 款 SKU（分类+占位图）、CAB-001 柜内库存、WH-DEMO-001 仓库批次。

**小程序：** 开发者工具勾选「不校验合法域名」以便加载 `placehold.co` 商品图；上线前改为 OSS/CDN 并配置 downloadFile 白名单。

---

## 2. Staging 预发

```powershell
copy infra\.env.staging.example infra\.env.staging
# 编辑 JWT / INTERNAL / POSTGRES 等密钥，以及「将邑接入」段（见下 §2.1）

.\scripts\deploy-staging.ps1
```

包含：
- `docker-compose.staging.yml`（`SPRING_PROFILES_ACTIVE=staging`，SMS mock，mock 支付关闭）
- `verify-step5.ps1 -CheckEnv` 校验
- 可选 E2E：inventory + warehouse

### 2.1 将邑接入验证（识别=端侧单轨，2026-10-11）

**env（`.env.staging` 的「将邑接入」段，模板已入 `.env.staging.example`）**：

| 变量 | 来源 | 缺失后果 |
|------|------|----------|
| `JIANGYI_JWT_SECRET` | 自生成 ≥32 字节 | 设备 token 签发 503（fail-closed） |
| `JIANGYI_TENANT_ID` / `JIANGYI_SECRET` | 将邑售后 | 入驻（setDomain）失败 |
| `JIANGYI_MERCHANT_MOBILE` / `JIANGYI_MERCHANT_PASSWORD` | 商户后台账号 | 采集/模型/商品库 API 全部不可用 |
| `JIANGYI_PUBLIC_BASE_URL` | 固定公网域名（勿用穿透域名） | **域名自钉失效**：`domainConfig/*` 三端点一起回 404，设备继续用将邑云 HTTP base（设计文档 §5 拍板 A） |
| `JIANGYI_OSS_*` 五项 | 阿里云 RAM（子账号只授 `AliyunSTSAssumeRoleAccess`；直传角色 `jiangyivideoupload`，权限=Put/Get/Delete 限 `ai-cabinet-by/jiangyi-video/*`） | STS 签发失败→视频上传不可用 |

**验证顺序**（部署后逐条）：

1. `docker compose ps` → `jiangyi-gateway` Up（apps 基座自带，nginx `/jiangyi/`、`/websocket/` 依赖它）。
2. 未配 secret 冒烟（可选）：临时注释 `JIANGYI_JWT_SECRET` 重建后 `POST /jiangyi/api/token/openDoorDeviceStatus` 应 **503**；恢复后对未登记 SN 应 **404**、对已绑定设备 **200** 且拿到 token——fail-closed 三态即闭环。
3. 运营后台「设备详情→将邑」：SN 登记 → setDomain（domain=`https://<域名>/jiangyi/api`，socketUrl=`wss://<域名>/websocket/device/`——**尾段 `/device/` 与尾斜杠都不能少**，固件按 `socketUrl + identifier + ?token=` 直拼，缺 `/device/` 即 404；留空则按 `JiangyiOnboardingService.deriveSocketUrl` 自动推导）→ 设备通电后 WS 在线（`/internal/v1/jiangyi/devices/{id}/routable`）。
   - 🔴 **顺序不可颠倒**：设备是在**已持有合法 token 之后**才轮询 `domainConfig/*`（实测 token → status → domain，同 base 同 token）。先钉域名、设备 yet 无我方 token ⇒ 从厂商云切到我方再吃 401，比不切更难查。
4. **域名自钉冒烟（拍板 A，配了 `JIANGYI_PUBLIC_BASE_URL` 才做）**：一键跑 `pnpm jiangyi:day1-check`（=`node scripts/jiangyi-day1-check.mjs`，**纯只读探测**，可用 `--base=` 指 dev 子域）；手工口径同脚本：带合法设备 token `POST /jiangyi/api/domainConfig/getConfigStatusByIdentifier` 应回 `{"status":null,"msg":null,"data":1}`（**注意 status/msg 是 null，不是 200**——照抄云侧怪形态；该值在固件里是 `USE_TYPE` 设备使用模式，见设计文档 §5 语义修订），`POST /jiangyi/api/domainConfig/getConfigDomainByIdentifier` 应回 `data` = `https://<域名>/jiangyi/api`（尾段自动补、幂等；**每次开机都会调，是首切硬前置**），`POST /jiangyi/api/domainConfig/getConfigSocketUrlByIdentifier` 应回 `data` = `wss://<域名>/websocket/device/`（由同一 host 推导；**迁移链交接端点**——首次切到我方时设备问的是厂商云，此端点不是首切硬前置，但三端点共用同一开关，部署应带全，避免半开）。未配该变量时三端点**一起 404** = 预期不启用，不是故障。
   - 🔴 **首切真正的前置是前两条在 prod 在线**：`getToken`→`getConfigStatus`→`getConfigDomain` 是每次开机的必经链（真机 log3 实测顺序），旧 jar 缺任何一条都会让已切到我方的新固件吃 404 走未实测回落。第三条（socketUrl）只在「拉回域名≠`COMMON_URL` 且 prefs `url`/`socketurl` 任一为空」的迁移链里被调，且请求打的是 `COMMON_URL`（设备当前服务器）——首切时=厂商云，真机 4 份 logcat 检索为 0 次调用；它在我方被再次换域时才是关键（此时设备问的才是我们）。版本与部署仍应三端点齐全（半开只有坏处）。部署前 `git status --porcelain` 必须干净（含新文件已提交）。
   - 脚本的判据解释：**不带 token 也得先探**——三条路由门（`/jiangyi/api/**`、catch-all、`/websocket/` 握手）全回 401 才证明入口 nginx 把设备面两条路送到网关；此时若自钉已配却回 404/502，说明钉的是死地址。
   - 域名更换（花生壳 → 正式域名）**只改 `JIANGYI_PUBLIC_BASE_URL` 一行**，无需改代码；但改完必须重跑本条冒烟，并确认 `infra/.env.production`（`deploy-prod.sh:111` 的 `--env-file`，仓库只有 `.example`）已同步换值。
   - 🔴 **部署前的 archive 陷阱**（`scripts/deploy-prod.sh:43-49/57`）：干净性判定是 `git status --porcelain | grep -v '^??'`——**未跟踪文件不拦**，而打包用 `git archive HEAD` 只含已提交内容。⇒ 新增的 Java 文件（如 `DomainConfigController` / `DeviceCompatController` / `DeviceUnknownPathController`）若忘了 `git add`+commit，**部署会照常成功但跑的是没有自钉的旧类**（现网表现为真机拉 `domainConfig` 吃 catch-all 404，与"配置没生效"极像）。部署前 `git status --porcelain | grep '^??'` 必须为空。
5. 采集→学习→模型：识别入驻页发起采集 → 将邑 App 采样本 → commitTraining → 回调 `gather-finish-notify` 应 200/202 →「识别映射」页预生成映射→核对→激活→模型下发→设备回执 CONFIRMED。
6. 全链购物： JiangyiDeviceSimulator（或真机）token→getDetail→WS→开门→上报→`COMPLETED`+扣款+扣库存；识别映射未命中的 classId 应转 DISPUTED（fail-closed）。
7. 视频：触发异常单视频上传 → OSS `jiangyi-video/` 出对象 → 争议详情 `videoPreviewUrl` 可播（预签名读路径）。
8. staging 特性：`AICABINET_MOCK_ENABLED=false` ⇒ **未登记将邑的柜机消费开门 409**「仅支持将邑柜机」（批1 生产门禁生效的实证）。

**Staging 与 dev 差异：**

| 项 | dev | staging |
|----|-----|---------|
| Mock 登录验证码 | 123456 | SMS mock 8099 |
| AICABINET_MOCK_ENABLED | true | false |
| 识别 | 无云端识别（将邑端侧） | 无云端识别；jiangyi-gateway 必配 `JIANGYI_JWT_SECRET` |

---

## 3. Production 生产

```powershell
copy infra\.env.production.example infra\.env.production
# 填写全部 WECHAT_* / SMS / OSS / 强密钥

.\scripts\deploy-production.ps1   # 仅校验，不自动部署
```

### 3.1 部署前必查

- [ ] `SPRING_PROFILES_ACTIVE=prod`
- [ ] `JWT_SECRET` / `INTERNAL_API_KEY` / `JIANGYI_JWT_SECRET` ≥ 32 字符，非默认值
- [ ] **首次部署（空库）**：`AICABINET_OPS_ADMIN_PHONE` / `AICABINET_OPS_ADMIN_PASSWORD` 已配；启动日志出现「初始运营超管已创建」，且该手机号+密码能登录运营台。库中已有运营账号时自动跳过（不改密码、不提权），创建成功后从环境移除 PASSWORD
- [ ] 短信（2026-10-20 起）：`SMS_PROVIDER=aliyun` 且 `SMS_ALIYUN_ACCESS_KEY_ID/SECRET/SIGN_NAME/TEMPLATE_CODE` 已配（签名=深圳前海易购科创智能设备，验证码模板 SMS_512651638 变量须 `${code}`）；已用真实手机号实发一条验证码收通（不得再依赖 prod-server 的 mock 容器，已移除）
- [ ] 微信支付 API v3 证书与 notify URL HTTPS
- [ ] 小程序 `WECHAT_MINIAPP_ID` / `SECRET`
- ✅ **异地备份（2026-11-18 已验证）**：`BACKUP_REMOTE_CMD=/data/apps/ai-cabinet/scripts/backup-offsite-oss.sh`，凭据放 `/etc/aicabinet-backup.env`（`600`，cron 里 `set -a; .` 注入）。RAM 只授 `ai-cabinet-by/backups/aicabinet/*` 的 Put/Get/Delete（将邑视频那套只授 `jiangyi-video/*`，直接复用会 403；子账号仅 AssumeRole，脚本换 STS 临时凭据、内网 endpoint）。实测本地 1,214,016B = 远端 `Content-Length 1214016`（17:58:12），每日 02:10 cron 双份落地；证据 `docs/module-audit/R23/EVIDENCE-F7-2026-11-18.md` §3 / MA-359。2026-11-19 同一命令已写进 `infra/.env.production` 以通过部署期 fail-closed 校验。
- [ ] PostgreSQL 备份；Flyway 已到本分支高水位 **V494**（**487** 个迁移脚本 / 最新号 **V494**，2026-11-17 隔离 UAT 与 `mvn verify` 双处实测；上一版本文写 V447 已过期 47 个号，V490–V494 是退款流水幂等键、渠道扣款痕迹列、对账 `EMPTY`、资金索引收窄）。**号一律现算，别信本文写的数字**：`ls services/trade-service/src/main/resources/db/migration | sed -n 's/^V\([0-9]\+\)__.*/\1/p' | sort -n | tail -1`）。全新库启动日志逐条 Migrating 到该号；已在该版本的老库启动时不再有 Migrating 行属正常。已在旧水位（如 V402/V405）的库跑本版镜像会**严格升序**补齐中间所有号，不属倒挂。**编号序与倒挂兜底见 §3.1.3，部署前必查**
- [ ] 将邑面：`JIANGYI_JWT_SECRET` 已配（≥32 字节）；`JIANGYI_OSS_ACCESS_KEY_ID/SECRET/ROLE_ARN/REGION/BUCKET` 已配；`JIANGYI_PUBLIC_BASE_URL` 指向固定公网域名（勿用花生壳穿透）；OSS `jiangyi-video/` 生命周期规则已建（§3.1.1）
- [ ] MinIO/OSS 桶策略、CORS、视频生命周期（**OSS 侧见 §3.1.1，必配**）
- [ ] **资金类定时任务的开启状态已逐条确认**（V376 起默认关；2026-10-17 拍板**上线当天两条都保持关**，见 §3.1.2）
- [ ] EMQX TLS（设备 MQTT）
- [ ] Gateway HTTPS、CORS 仅运营域名

### 3.1.1 OSS 交易录像生命周期（`jiangyi-video/` 前缀，必配）

> ✅ **已于 2026-10-12 在 `ai-cabinet-by` 桶实际创建**（规则名 `jiangyi-video-expire-90d`：前缀 `jiangyi-video/`、修改时间 90 天数据删除、碎片 30 天删除）。生产环境若换桶，须在新桶重建同规则。

背景：CB-024 起，将邑柜机经 STS 直传的交易录像落在私有桶 `ai-cabinet-by`（`oss-cn-shenzhen`）的 `jiangyi-video/` 前缀下，运营侧经服务端预签名读（CB-029）。对象**只增不减** ⇒ 必须用 OSS **生命周期规则**兜底清理。

- 🔴 **不要写成应用侧定时任务**：生命周期规则是**桶级配置**，由 OSS 服务自身执行，**不消耗我方角色权限**（与 `jiangyivideoupload` 是否有 `oss:DeleteObject` 无关），零代码零 UI。见铁律 #68。
- 路径：**OSS 控制台 → `ai-cabinet-by` → 数据管理 → 生命周期 → 创建规则**

| 规则项 | 取值 | 说明 |
|---|---|---|
| 应用前缀 | `jiangyi-video/` | 只作用于将邑录像，不碰桶内其它对象 |
| 过期删除 | 对象创建后 **90 天**（2026-10-12 定稿，见下） | 到点自动删除；⚠️ OSS 在规则生效后**次日**执行，非精确定时 |
| 历史版本 | 不启用 | 桶未开版本控制 |
| 碎片过期 | 30 天（2026-10-12 实建值） | 清理分片上传失败的残留碎片 |

**N 定稿 = 90 天**（2026-10-12）：设备端视频保留策略已实锤——**视频保留 1 个月 / 设备本地存储 64GB**（`JIANGYI_GATEWAY_DESIGN.md §7.6`）。OSS 与设备保留期**解耦**：OSS 只存已上传的**异常单**视频（正常单只留柜机本地，超 1 个月随设备清理消失且不可回拉）。90 天是**自己的设计判断**：覆盖常见资金争议/审计 90 天追溯窗口；桶内仅异常单录像，存储成本可忽略，取值可随业务窗口调整。若抽检要求 >1 个月且需覆盖正常单 ⇒ 先改 §4.2.13 为**全量上传**，再相应调大本值。

> 角色 `jiangyivideoupload` 的 `oss:DeleteObject` 权限（2026-10-11 已开通）**只**服务于「运营手动删单条」这类**服务端**调用——该能力**当前未开放**（无对应业务需求；且删对象会让 `jiangyi_order_video` 台账地址变死链，须同步处置台账）。保留期清理**一律走本生命周期规则**。

### 3.1.2 资金类定时任务默认关闭（V376；上线当天**保持关**）

> DC-29（2026-10-16 用户拍板「靠运营台手动开」）：三条「无人开启就会自己动钱」的路径改成了显式启用。
> §12 待拍板 #8（2026-10-17 用户拍板）：**`refund-retry` 与 `deposit-monthly-refund` 上线当天都保持关闭**
> （两种 `seed_env` 下实测种子行均为 `enabled=false`，无需迁移）。开启是**上线后的独立运营决策**，
> 下表「不开的后果」就是这个决策的代价，必须读完再决定，不要靠记忆。
> 机制：`ScheduledTaskService#tryBegin` 见到 `scheduled_task.enabled=FALSE` 直接跳过（跳过原因 `task disabled`
> 在运营台执行记录可见），所以**关的是数据行，不是代码**；运营台「定时任务」页可一键启停。

| 任务 key | 干什么 | 不开的后果 | 何时该开（拍板后仍要逐条确认） |
|---|---|---|---|
| `refund-retry` | 每 60 秒扫 `REFUND_INITIATED` 痕迹：查单优先、同号重发（渠道幂等）、超 30 分钟置 `REFUND_FAILED` + HIGH 告警 | 🔴 **渠道退款失败/进程中断后无人闭环**——本地痕迹永挂，只剩 T+1 金额对账兜底；商户/消费者看到的「退款中」不会自己变终态 | ⚠️ 此处与 2026-10-17 拍板有张力：审计建议是「生产一上线就该开」，当前定的是**上线当天先关**。⇒ 微信退款凭据就绪、且确认试点期有真实退款流量后，**由运营在定时任务页显式开**，并在下面勾选项留痕 |
| `deposit-monthly-refund` | 每月 1 日 01:30 按柜把押金分期退回商户余额 | 押金不自动退还，须运营手动退（对齐老系统「人工点退押金」形态）——试点柜少时人工可控 | 确定要跑「按月自动退还」商业模式时再开（V360/CB-044 拍板项）；开之前先核对押金台账 `device_rental_deposit` |
| `device_rental_deposit.install_fee_clawback_enabled` | 押金已按月退完且未满合同年数时**倒扣商户余额**安装费（可挂负） | 撤机时不追回安装费（少收钱，不会多扣商户） | 逐柜显式开：当前**运营台登记表单未暴露该参数**，只能由登记接口显式传 `installFeeClawbackEnabled=true` |

- [ ] 已就 `refund-retry` 作出「开/关」决定并记在这里：\_\_\_\_\_\_\_\_（决定人 / 日期）
- [ ] 已就 `deposit-monthly-refund` 作出「开/关」决定并记在这里：\_\_\_\_\_\_\_\_（决定人 / 日期）

- 验证：`GET /api/v2/ops/admin/scheduled-tasks` 或运营台页面看 `enabled`；迁移侧 V376 末尾有零残留断言（没关上就 fail 迁移）。
- dev/staging 同状态（迁移不分环境，凭据可能是真的就不该自动跑）；要测退款闭环 ⇒ 运营台打开该任务再测，测完按需关闭。

### 3.1.3 Flyway 编号序与「倒挂」兜底（V398/V399/V401 低于 V400/V402，部署前必查）

> 背景：V398/V399/V401 的号**低于**已发布的 V400/V402（400/402 先发、修 P0 序列漂移那批后补）。
> 仓内原先没开 `spring.flyway.out-of-order`（默认 false）⇒「跑过 400/402、缺 398/399/401」的库
> 下次启动直接 `Validate failed … Detected resolved migration not applied to database: 398` 起不来
> （2026-10-24 本机用真实库实测 rc=1，三个号逐个点名）。
> 现行处置（任务 #40，2026-10-24）：`application.yml` **常开** `spring.flyway.out-of-order: true`,
> 风险态库启动时把待补的旧号按 `[out of order]` 补跑（pending 之间仍是升序），checksum 校验照旧；
> **不依赖任何部署 env**，也**不改已发布文件**——改名会让已应用旧号的库反过来命中
> `applied migration not resolved locally`，改内容则 checksum 漂移，两者都是用一个隐患换另一个。
> 实证：`aicabinet_fix1024`（history 仅 400/402）在不给任何 `FLYWAY_*` 覆盖的情况下用本版 jar 启动 ⇒
> 3 条 `[out of order]` + `Successfully applied 3 migrations` + `Started TradeServiceApplication`。

部署前**对每一个要部署的库**执行（只读）：

```sql
SELECT version, success, installed_rank FROM flyway_schema_history
WHERE version IN ('398','399','400','401','402') ORDER BY installed_rank;
```

| 查询结果 | 含义 | 本版镜像启动后应看到 |
|---|---|---|
| 无 400/402 行（最高号 ≤397 或空库） | 按序补齐，不受影响 | 逐条 Migrating 到 `402`，**没有** `[out of order]` |
| 有 400、402，缺 398/399/401 | **风险态**（历史遗留） | 3 条 `[out of order]` + `Successfully applied 3 migrations` |
| 398–402 五行齐全且 `success = t` | 已一致 | 无 Migrating 行 |

- [ ] 部署前已对目标库执行上表查询并留档（结果：**\_\_\_\_\_\_\_\_\_\_**）
- [ ] 部署后 `docker logs <trade-service>` 里**没有** `Validate failed`；出现 `[out of order]` 时条数与上表吻合
- [ ] 部署后再查一次上面那条 SQL：398–402 均为 `success = t`
- 🔴 已发布过的迁移文件**不得改名、不得改内容**；新增迁移号必须**大于当前最大号**（推送前 `check:migration-number-order` 与预检会拦）

### 3.1.4 V431 删表前置检查（逐库必查）

> V431 会先逐表 `count(*)`，任何一张 >0 就 `RAISE EXCEPTION` 拒绝删除（fail-loud，设计如此）。
> 「11 张均 0 行」只在跑过清库脚本的本机 dev 成立；V222 曾向 `revenue_share_detail` 补最多 5 行演示数据，
> 从未清库的存量库可能仍有行 ⇒ 部署时 Flyway 启动阻断。**不要为了过迁移去注释守卫**。

> 仅对**尚未应用 V431**的库执行；已到 V431+ 的库这些表已不存在，跳过本节（Flyway history 查 `431` 是否 success 即可）。
>
> **现状（2026-11-02 实测/留痕）**：本机 dev `max(version::int)=434`、服务器测试环境 `120.25.246.179` V433（见
> `docs/archive/EMPTY_TABLES_DISPOSITION_2026-11-02.md`）——两者都已越过 V431，**本节对现有环境无待办**；
> 只有将来新建生产库、或从 V431 之前的备份重建时才需要跑。

```sql
SELECT 'data_discrepancy' AS t, count(*) FROM data_discrepancy
UNION ALL SELECT 'data_quality_check', count(*) FROM data_quality_check
UNION ALL SELECT 'idempotency_key', count(*) FROM idempotency_key
UNION ALL SELECT 'payscore_contract', count(*) FROM payscore_contract
UNION ALL SELECT 'promotion_device', count(*) FROM promotion_device
UNION ALL SELECT 'rate_limit_record', count(*) FROM rate_limit_record
UNION ALL SELECT 'revenue_share_detail', count(*) FROM revenue_share_detail
UNION ALL SELECT 'revenue_share_rule', count(*) FROM revenue_share_rule
UNION ALL SELECT 'sys_oper_log', count(*) FROM sys_oper_log
UNION ALL SELECT 'user_login_log', count(*) FROM user_login_log
UNION ALL SELECT 'wechat_binding', count(*) FROM wechat_binding;
```

- [ ] 已对目标库执行上表并留档（结果：**\_\_\_\_\_\_\_\_\_\_**）
- [ ] **`revenue_share_detail` 行数已单独确认**（V222 演示数据的已知命中点）；>0 时先人工定处置（备份/迁移/确认可删），
      不得直接注释 V431 守卫
- [ ] 部署后 `docker logs <trade-service>` 无 `拒绝删除 ...` 异常；Flyway 到 V431 及以后

### 3.1.5 V435 外部导入唯一索引前置检查（逐库必查）

> V435 给 `external_import_batch` 加**部分唯一索引** `(channel_code, period_label) WHERE status='COMMITTED'`
> （MA-101：同渠道同账期提交两份会让月结 `flowBySku` 的无条件 sum 把盘点/外调数量翻倍，且 COMMITTED 批次不可删）。
> 索引本身不判存量数据——**若库里已有重复的 COMMITTED 组合，Flyway 迁移会直接失败并阻断启动**。
> 2026-11-03 取证：本机 dev 库 `external_import_batch` 共 0 行 ⇒ 本机无风险；服务器测试库与其它库上线前必须跑下面的计数。

```sql
-- 判据：返回 0 行才可直接上线；非 0 行需先人工并账（保留一份、其余批次状态改为作废并留痕），再上线
SELECT channel_code, period_label, count(*) AS committed_batches,
       string_agg(batch_id::text, ',' ORDER BY batch_id) AS batch_ids
FROM external_import_batch
WHERE status = 'COMMITTED'
GROUP BY channel_code, period_label
HAVING count(*) > 1;
```

> 服务层已先在 `commit` 前拦同渠道同账期的兄弟批次（409），索引兜的是并发双提交；
> **不要为了过迁移去注释索引或删历史批次**——删批次等于抹掉月结取数的来源。

### 3.1.6 部署前存量数据预检（V660/V662/V668-V671，逐库必跑，已自动化）

> 2026-12-30 残留第 5 项：V660 手机号唯一索引、V662 按 `sku_id` 回填品类快照、
> V669/V670 新 CHECK、V671 `VALIDATE`、V668 幂等键唯一索引此前只在迁移头注释里
> 写「部署前扫描」，从未真扫。现已落成只读脚本 `scripts/devops/pre-deploy-data-precheck.sql`
> 并接进 `scripts/deploy-prod.sh` **[4b/7]**（checksum 漂移对账后、构建前，红=中止，
> 无跳过开关）；走 deploy-prod.sh / deploy-prod workflow 部署时自动真扫目标库，
> 不需要人工另跑。绕开 deploy-prod.sh 手工部署时，必须先按脚本头注释的命令
> 对目标库手工执行一遍。
>
> - 覆盖：[1] V660 重复真实手机号（谓词与索引一致，占位/空值/已删除不阻断，样本脱敏）
>   [2] V662 `sku_id` 重复与受影响订单行 [3] V671 两表状态脏值（VALIDATE 必挂项）
>   [4] V669 `repair_ticket.source` / `device_fault_report.status` 脏值
>   [5] V670 分账非负列负值 / `batch_refund.reason_code` 脏值
>   [6] V668 `purchase_return` 幂等键重复。列尚不存在（水位低于对应迁移）记 SKIP。
> - **判据：阻断项 = 0（`PRECHECK PASS`）才可部署**；任一 BLOCKER 部署中止。
>   WARN（如带前缀的非标准手机号、NULL 状态）不阻断，但须在部署记录留痕排期。
> - 处置一律人工确认，脚本不自动修数据：重复手机号逐组核对合并双档或改号/注销
>   误占档；重复 `sku_id` 确认目录真值行后合并（V662 已应用过的库还要核对订单行
>   `category_snapshot`）；状态/CHECK 脏值逐条确认业务含义后订正，资金列负值先核账。
>   处置后重跑预检至 PASS 再部署；**不得为过迁移注释掉索引/CHECK 或批量改脏值**。
> - 改 V660 谓词、V662 回填口径或 V669-V671 值域时，必须同步改预检脚本对应段。

- [ ] 本次部署日志含 `[4b/7]` 且 `PRECHECK PASS`（手工部署则已对目标库手工跑过并留档：结果 **\_\_\_\_\_\_\_\_\_\_**）

### 3.2 部署命令

```bash
cd infra
docker compose -f docker-compose.yml -f docker-compose.apps.yml \
  --env-file .env.production --profile apps up -d --build
```

> **`infra/docker-compose.prod-server.yml` 已入库（AU-185，2026-10-19 拍板「入库+预检」）**：
> 旧定性（A3，2026-10-16）是「服务器侧维护、不入库、不该有副本」——已被本拍板取代。
> 文件内容自生产服务器实取（**纯拓扑无密钥**，密钥全走 `.env.production`），入库基线
> sha256 `1b038520…` 注记在文件头。此后**改动一律走 git**（可评审、可复现），每次部署
> 由 tar 解包以仓库版本收敛服务器副本；`deploy-prod.sh` 在本地 [0/6] 与服务器 [4/6]
> 两处预检该文件存在，并把 sha256 指纹打进部署日志。门禁
> `check:deploy-compose-chain` 拒绝「deploy-prod.sh 引用了仓库里不存在的 -f 文件」。

### 3.3 部署后冒烟

1. `GET /actuator/health` → UP  
2. 运营后台登录 + 仪表盘  
3. 仓库页可见 WH-DEMO-001 库存  
4. 小程序：商品列表、开门购物 E2E（真 SMS/支付沙箱）  
5. Prometheus/Grafana（可选）

---

## 4. 数据库迁移版本

| 版本 | 说明 |
|------|------|
| V24 | Phase A 批次/效期/补货行 |
| V25 | 演示 SKU + 柜内库存 |
| V26 | Phase B 仓库 WMS + 出库绑定路线 |

---

## 5. 回滚

1. 停止 apps：`docker compose ... down`  
2. 恢复 PostgreSQL 快照（迁移不可逆时需还原库）  
3. 回退镜像 tag：`IMAGE_TAG=<previous> docker compose ... up -d`

---

## 6. 相关脚本

| 脚本 | 用途 |
|------|------|
| `deploy-staging.ps1` | 预发一键 compose + E2E |
| `deploy-production.ps1` | 生产 env 校验 + 人工清单 |
| `verify-full.ps1` | 本地 Maven + Docker 全量 |
| `init-staging-env.ps1` | 初始化 staging env 文件 |
### Production hard gates

- [ ] If `PAYSCORE_LIVE_CHARGE_ENABLED=true`, configure a real `PAYSCORE_CHARGE_GATEWAY_URL` and `PAYSCORE_CHARGE_GATEWAY_API_KEY`.
- [ ] `MQTT_CLIENT_ID` is unique per environment, and `MQTT_USERNAME` / `MQTT_PASSWORD` are non-empty with a password length of at least 16 characters.
- [ ] Prometheus scrapes `device.command` metrics and shows published / ack_success / ack_failure / ack_timeout.

### Step 4 production readiness gate

Run this before staging sign-off and before every production release candidate:

```powershell
.\scripts\verify-step4.ps1 -ProductionReadiness -SkipRuntime
```

When trade-service and device-service are already running, remove `-SkipRuntime` and add the abnormal smoke check:

```powershell
.\scripts\verify-production-readiness.ps1 -BaseUrl http://localhost:8080 -DeviceUrl http://localhost:8081
.\scripts\run-step4-abnormal-smoke.ps1 -BaseUrl http://localhost:8080 -DeviceUrl http://localhost:8081 -InternalApiKey $env:INTERNAL_API_KEY
```

For one-command Docker startup plus runtime smoke:

```powershell
.\scripts\start-docker-step4.ps1 -Build
```

Equivalent command from `infra/`:

```powershell
.\up.ps1 -Build -Smoke
```

The Step 4 gate must verify:

- [ ] Admin static bundle exists and `clients/admin` build passes.
- [ ] Trade targeted tests cover reconciliation mismatch rerun and replenishment outbound exceptions.
- [ ] Device command tracker tests cover ACK timeout, duplicate ACK, late ACK, and terminal status transitions.
- [ ] `device-service` compiles with the current common module.
- [ ] Ops workbench exposes stale sessions, reconciliation mismatches, split exceptions, and in-transit overdue counters.
- [ ] Reconciliation run/detail API returns a traceable `reconId`, `detailJson`, and bill lines.
- [ ] Device command status API returns a trackable command state for open-door commands.

## 7. 上线前残留 gate（2026-11-16）

> 规则：任何一项不能勾选，必须显式写「接受 + 理由 + 复审时点」并留痕；不允许静默遗留。

- [ ] **Flyway 已应用迁移被原位改写（MA-318 范围订正，2026-11-17）**：仓内共有 **5 个已应用迁移带 `MIGRATION_IMMUTABLE_EXEMPT` 头**——
      **V466 / V470 / V473**（S14 死语句复核，`f3d4a3a1` 2026-11-13 改）、**V483**（存量重复预检，`531708dc` 改）、
      **V485**（回填 `COALESCE(merchant_id,'UNKNOWN')`，`c63d3bf7` 改）。该头**只是本仓 `check:migration-immutable`
      的豁免标记，Flyway 不认**：凡是应用过改写前版本的环境，启动时 `validate-on-migrate` 必报
      `Migration checksum mismatch`。**逐环境**跑
      `SELECT version, checksum, script FROM flyway_schema_history WHERE version IN ('466','470','473','483','485')`
      与 `node scripts/flyway-drift-check.mjs` 对账，不一致先 `flyway repair`
      （`scripts/devops/flyway-repair/README.md`；locations 必须同时含 `db/migration` 与 `db/seed`）。
      dev 已 repair；部署链在 build 之前有 drift-check 硬拦（`deploy-prod.sh` §[4/7]），**不要绕过它**。
- [ ] **新迁移**：V491（`payment_operation` 渠道/金额列）、V492（`charge-pending-reconcile` 登记行）、V493（对账 `EMPTY` 状态）、
      **V494**（`uk_payment_operation_gateway_trade_no` 收窄为只约束 `status='COMPLETED'` 资金行，MA-311 资金 P0 修复）随 jar 应用；
      `scheduled_task` 该行存在且首跑 SUCCESS。V494 是**热表 DROP+CREATE 索引**（`LOCK_RISK: high`，Flyway 事务内不能 CONCURRENTLY）
      ⇒ 生产低峰执行；**回滚前必须先删掉「审计痕迹行与资金行同号」的行**，否则旧全局唯一索引建不回来。
- [ ] **V494 真渠道验证（2026-11-17 仍未完成）**：V494 只在本机隔离 UAT 的 5s 渠道桩 + 真库 IT 上验证过；**真实 PayScore/支付宝协议 + 一笔小额真实订单扣款**未跑（真渠道才会暴露网关报文/超时/拒付形态）。代码侧修复本身是 DB-only（索引只约束 COMPLETED 资金行），但上线前不得宣称「资金链真渠道已验证」；具备真实协议与测试用户后按「合成 PENDING 订单 + 小额渠道扣款 → PAID + 痕迹 FINALIZED + 资金 COMPLETED 同号」复跑并留证。
- [ ] **调度**：staging `XXL_JOB_ENABLED=false`（无 admin 时 Spring 回退）；生产 `XXL=true` + admin + seed；`ChargePendingReconciler` 是 Spring 常驻（不进 XXL），`platform-fund-daily`/`device-rental-daily` 已有 `@Scheduled` 回退。
- [ ] **网络暴露**：dev 80/花生壳隧道只留 dev；生产入口只走 nginx 443，无 dev 端口/隧道映射。
- [ ] **Secret**：生产 env 无 dev JWT/内部 key/支付 mock；引导超管密码建号后移除。
- [ ] **R19-2（产品拍板）**：不赠送免费券/赠送金；上线前确认无赠送活动、无赠送余额（否则必须实现冲回）。
- [ ] **R22 §8.4**：`EMPTY`（无交易）状态已随 V493 + shared-dict/admin 产物上线；运营台能与 MATCHED 区分。
- [ ] **MA-016**：识别类无单争议不再误报（`category=RECOGNITION` 排除）；`/consistency` 的 DSP 红点归零。
- [ ] **真渠道 UAT**：慢渠道 `pg_locks`（B1）、退款/补缴/对账真实回归；R22-7 真机连点 start；T-JY-DOC-8 厂商文档。
- [ ] **S9 端点级归因**：D 类 41 端点已修（MA-301..310）；B 29 全部清零（`{id}` 8 + provider 15 + 重载/this/失败类 10 + OpsRbac 2 条人工复核显式归因）；归因 304→332（baseline 477/332/145）；剩余 C 19 语义豁免 + 非 S9 面 126 条（设备/网关/内部等），不得把盲区当审计缺失。

**已知接受（不在 gate 内，但复核时须确认未变）**：MA-016 原 wontfix 已被 2026-11-16 修复取代；MA-300 维持「退款不改状态」；R19-5 仅 dev 保留；R22 §8.4 已改 EMPTY。

## 8. 下次部署前必做：Flyway repair（2026-12-25，≤V631 已应用迁移被改注释）

> **原因**：测试服已应用到 **V631** 后，WorkBuddy 又原位改写了若干 ≤V631 迁移文件
> （补 `MIGRATION_KIND` / `ROLLING_COMPAT` 等头注释声明；后续同类注释订正若再改
> ≤V631 文件，漂移集合还会扩大）。Flyway checksum 按**文件全文**计算，纯注释改动
> 同样改变 checksum；测试服 `flyway_schema_history` 里存的是改写前的值。
> 不 repair 就部署新 jar，`validate-on-migrate` 会报 `Migration checksum mismatch`
> 并拒绝启动——这不是新迁移 V632+ 的问题，不要去改 V632+ 或关 validate 绕过。
> V632–V634 尚未在测试服应用，改它们不产生漂移、无需为它们 repair。

**执行顺序（下次部署测试服前，一次做完；所有 ≤V631 注释改动合并冻结后再跑，
不要改一批 repair 一批）：**

- [ ] **先证明漂移只是注释**：在工作树对每个被改的 ≤V631 文件看 `git diff`，
      逐 hunk 确认只有 `--` 注释行变化、无 DDL/DML 语句变化。**有任何非注释
      hunk ⇒ 停下，不要 repair**——repair 会把 checksum 对齐到新文件、掩盖
      「已应用的 DDL 与文件不一致」，正解是新增一条修正迁移。
      （2026-12-25 本条落档时无法在此核 git diff，纯注释一事**尚未核实**，
      本步就是补这个核实，不可跳过。）
- [ ] **停旧副本/停写**，并备份台账：
      `CREATE TABLE flyway_schema_history_bak_20261225 AS TABLE flyway_schema_history;`
      记录 repair 前 `SELECT count(*), count(*) FILTER (WHERE type='DELETE') FROM flyway_schema_history;`
- [ ] **预检点名漂移集合**（权威判据，不靠手写清单）：
      `node scripts/flyway-drift-check.mjs`，或按 `scripts/flyway-repair-precheck.mjs`
      头注释设 `FLYWAY_REPAIR_DB_*` 环境变量跑预检；期望它报出 checksum 漂移版本，
      与上一步 git diff 的文件集合对得上。对不上（多出没改过的文件）⇒ 停下排查。
- [ ] **repair**：按 `scripts/devops/flyway-repair/README.md` 跑 `Repair.java`，
      两个坑必须避开——① `-Dseed.env=` 必须等于测试服实际 `SEED_ENV`
      （漏传/传错则 repair「成功」但重启照旧 mismatch）；
      ② locations 必须同时含 `db/migration` 与 `db/seed` 两目录
      （漏 `db/seed` 会给已应用的 R__ 种子写 `type='DELETE'` 历史行、静默改历史）。
      期望输出 `REPAIR_OK`。
- [ ] **repair 后对账**（只看 `REPAIR_OK` 不算完）：
      `type='DELETE'` 行数与 repair 前一致（不得增加）；跑 `ValidateCheck.java`
      （同样带 `-Dseed.env=`）期望 `VALIDATE=PASS`；再正常部署新 jar，
      启动日志应为 `Successfully validated N migrations` 后应用 V632+。
- [ ] 部署验证通过后删除备份表 `flyway_schema_history_bak_20261225` 并在本节勾选留痕；
      此后**禁止再原位改 ≤V634 已应用迁移**（含纯注释），声明订正只许写新迁移或文档。

> 本节只适用于已应用过改写前版本的**测试服**（及同类 dev 库）。将来生产若已应用
> 某版本，禁止用改历史文件 + repair 的方式订正注释，见
> `scripts/devops/flyway-repair/README.md`「什么时候不要用它」。
