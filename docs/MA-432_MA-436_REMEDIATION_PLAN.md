# MA-432 / MA-436 修复结论（已定稿）

> 状态：已定稿（2026-12-03 拍板）
> 依据：`docs/module-audit/ISSUES.md` 行 1646 / 1650，源码逐行核对 + 固件反编译结论
> 决策人拍板：MA-432 风险接受、MA-436 落地 Redis 单实例锁

---

## 结论先行

| 问题 | 等级 | 最终结论 | 落地动作 |
|---|---|---|---|
| MA-432 设备 token 可伪造 | P1 安全 | **正式风险接受**（固件只认可枚举 SN，服务端无法根治） | 不写代码；台账 + 本文档留痕 |
| MA-436 WS 会话 JVM Map | P1 一致性 | 当前单实例下风险不成立，但需**防误扩** | ✅ 已落地 Redis 单实例锁守卫 |

---

## 一、MA-432：设备 token 签发缺第二因子 → 风险接受

### 1.1 漏洞本质（已确认）

`DeviceTokenController.issueToken` 的签发判定链是 `SN 非空 → trade.deviceBySn(SN) 命中 → status=BOUND → authEnabled=true → Redis 限频 → 签发 JWT`。

SN 是**出厂可枚举标识**，`authEnabled` 是**运营台布尔开关**，二者都不携带秘密。知道一个「已激活」设备 SN 的攻击者，可拿到该设备 JWT + OSS 上传凭证，伪造识别结果（影响结算）。

### 1.2 为什么无法根治（决定性证据）

固件反编译（smali 逐行）已实证：**将邑固件调 token 只发 `{deviceSn}`，没有逐设备 secret 字段**。三条独立证据：

1. `JIANGYI_GATEWAY_DESIGN.md:115`：固件 `getToken()` 请求打 `COMMON_URL`，`?token=` 是 `Constans.TEST_TOKEN` 客户端快照，整个换取链无 secret 字段；
2. `COMPETITOR_BENCHMARK.md:1594`：将邑 V16 被明确列为**反例**——「设备仅凭出厂 deviceSn 换 token，无逐设备 secret、无防重放」（对照腾讯微卡、乐摇摇、酷点等均有一机一密）；
3. `JIANGYI_GATEWAY_DESIGN.md:259`：审计 A1 已把「固件是否支持 per-device secret」钉为**二期待厂商确认项**。

### 1.3 为什么放弃「来源 IP 限制 + 收紧拒绝」

这两个缓解手段会**误伤真机**：柜机走公网/4G，来源 IP 是运营商动态分配，不固定。加 IP 白名单很可能把现场柜机挡在门外（静默掉线、顾客付不了款），这比安全洞本身更疼、更难排查。而「收紧异常签发拒绝」同样可能误拦柜机**正常重启换 token**（token 7 天过期要重新领）。

**权衡结论：用真实的可用性风险，去换一个「是否真会被打」尚不确定的安全边际，不划算。** 当前单机试运营攻击面极小（一两台柜），正式风险接受是理性选择。

### 1.4 保留的运营面防线

- **激活制**：`authEnabled=false` 的设备一律 403 拒发（SN 仿冒先撞这一层）；
- **突发签发告警**：同 SN 10 分钟窗口 >2 次签发触发 HIGH 告警；
- 二者是「概率防御」，不是身份证明，但足够覆盖试运营阶段。

### 1.5 根治路径（放量后）

放量到几十上百台、结算金额大了，最优解是**推厂商升级固件加 per-device secret**（SN+secret 双因素，复用我方已有的 `DeviceHttpCredentialService`），而不是服务端打补丁。此项已列在 `JIANGYI_GATEWAY_DESIGN.md:259`，待厂商确认。

---

## 二、MA-436：WS 会话 JVM Map → 已落地防误扩（Redis 单实例锁）

### 2.1 现状与部署形态（已核实）

- `DeviceWebSocketHandler.sessions`（identifier→WebSocketSession）是 JVM `ConcurrentHashMap`；
- `CommandTracker`（指令 ACK 追踪）和 device-service 的 `DeviceCommandTracker` 早已 Redis 跨实例——残留的只有「WS 连接本身」这个 Map；
- 部署编排：jiangyi-gateway **无任何多副本配置**，下发路径是 `trade → HTTP → jiangyi-gateway 单实例 → JVM Map 查 WS → 下发`，WS 与下发同进程。

**结论：当前单实例下风险不成立。真正风险是「将来有人 scale 导致静默坏」。**

### 2.2 关键设计认知

单实例进程**无法自我感知**「是否已被 scale 成多副本」——必须靠外部共享信号。所以「检测到多实例就拒绝」在进程内做不到，必须用 Redis 共享锁。

### 2.3 落地实现（已完成）

新增 `SingleInstanceGuard` 组件 + 接入 `ProductionStartupValidator`：

| 组件 | 职责 |
|---|---|
| `SingleInstanceGuard` | 启动 `acquire()` 用 Redis SETNX 抢单实例锁；`@Scheduled` 10s 续租（TTL 30s）；`@PreDestroy` 用 owner 比对 Lua 释放 |
| `ProductionStartupValidator` | 严格 profile 下调用 `guard.acquire()`，抢不到锁 fail-loud 拒绝启动 |

**语义**：
- 第一个实例抢到锁 → 正常启动；
- 第二个实例抢不到 → 抛异常拒绝启动（把「scale 后静默坏」变「启动即拦」）；
- 默认开启；确需多实例须先完成跨实例路由，再显式 `aicabinet.jiangyi.single-instance-lock-enabled=false` 关闭；
- Redis 不可达 / 关闭开关 → 不误杀（dev 联调安全）。

### 2.4 测试（门禁铁律 #4：负向验证已做）

- `SingleInstanceGuardTest`（6 用例）：抢到锁放行 / 抢不到锁拒绝 / 关闭开关不触碰 Redis / Redis 不可达不误杀 / 续租用 setIfPresent / 释放用 owner 比对删除；
- `ProductionStartupValidatorTest`（7 用例）：原有 4 项拒绝 + 新增 guard 依赖注入后仍全绿；
- 全模块 198 测试 `BUILD SUCCESS`。

---

## 三、改动清单

| 文件 | 改动 |
|---|---|
| `services/jiangyi-gateway/.../config/SingleInstanceGuard.java` | 新增：单实例锁守卫（acquire/renew/release） |
| `services/jiangyi-gateway/.../config/ProductionStartupValidator.java` | 注入 guard，严格 profile 下 acquire() 失败即拒启 |
| `services/jiangyi-gateway/.../config/SingleInstanceGuardTest.java` | 新增：6 用例负向验证 |
| `services/jiangyi-gateway/.../config/ProductionStartupValidatorTest.java` | 更新构造签名 + guard mock |
| `docs/module-audit/ISSUES.md` | MA-432 → accepted、MA-436 → fixed，补证据与修法 |
