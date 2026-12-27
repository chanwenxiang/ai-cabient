#!/usr/bin/env node
/**
 * 后端依赖 CVE 扫描（OSV 全树 + 钉扎包）。
 * 用法：node scripts/audit-backend-deps.mjs
 * 豁免逻辑自测（不跑 Maven/OSV）：node scripts/audit-backend-deps.mjs --self-test
 * 可选：SKIP_MVN=1 仅扫 pom 钉扎；FULL=0 跳过 dependency:list
 *
 * 完整 NVD（需 NVD_API_KEY，首次下载库较慢）：
 *   mvn -Powasp-depcheck -DskipTests verify
 */
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import https from 'node:https';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const FULL = process.env.FULL !== '0';

// 豁免清单（风险接受留痕）：每条必须写明①不可利用依据 ②「是否临时」③跟进动作。
// 新增豁免须同步 docs/PROJECT_KNOWLEDGE.md §12 Changelog（旧注指向的 docs/CODE_AUDIT 已归档）。
//
// 🔴 豁免范围（2026-12-27 外部审查整改）：旧实现只按 advisory ID 全局豁免——同一
// advisory 若将来命中另一个包（或 ini4j 经别的链进入别的服务），会被静默一并放行。
// 现在每条豁免必须同时绑定 packages（Maven 坐标 groupId:artifactId，据各条注释
// 实测命中包核定；pc63/cqhh 注释未写命中包，按受影响类所在 artifact
// spring-webmvc 核定，若 OSV 实际命中其它坐标，匹配失败会以 mismatch 明示红灯，
// 届时须人工复核再扩 packages，不得预先放宽）；可选 modules 进一步限定服务模块
// （dependency:list 只有扁平清单、无传递链，故链级只能做到模块级）。
// 🔴 复评期限：每条豁免带 expires（2026-12-27 统一设为 +90 天 = 2027-03-27；
// 「长期风险接受」同样到期复评，不得无限期）。到期未复评脚本在扫描前直接红，
// 复评后更新 expires 并在注释补复评结论；问题已消除则删条目。
const WAIVERS = [
  // GHSA-pc63-qcmh-9cmg / CVE-2026-47884：XsltView 样式表路径穿越 → SSRF + 远程代码执行（CVSS 9.8）。
  //
  // ① 不可利用依据（结构性，非配置性）：
  //    利用需三个条件同时成立——(a) 应用使用 XsltView；(b) 存在 /** 映射且会触发视图渲染；
  //    (c) 视图名未被显式指定。本项目三条全部结构性不满足（2026-10-06 实测）：
  //      · ViewResolver / XsltView / InternalResourceView / configureViewResolvers 全仓零命中；
  //      · 唯一沾「Resource」的 AdminUiController:44-58 是 addResourceHandler("/admin/**") +
  //        自定义 PathResourceResolver，返回静态文件 Resource，不产生视图渲染，与本攻击链无关；
  //      · 全部对外接口为 @ResponseBody REST，admin 静态产物由该 ResourceHandler 转发，
  //        不经 Spring 视图层。
  //    ⇒ 只要保持「纯 REST + 静态资源转发」架构（不引入 Thymeleaf/Freemarker 等视图渲染、
  //      不引入 XSLT 处理），本 CVE 无法被触发。
  //
  // ② 是否临时：**否**。这不是「等补丁」的临时缓解——Spring Framework 6.2 与 Boot 3.5 的
  //    OSS 支持已于 2026-06-30 结束，且 3.5 是 3.x 末版（无 3.6）。6.2.20/6.2.21 确实存在，
  //    但**仅商业支持分发**（实测 Maven Central 与 alimaven 均无该版本），6.2 线不会再有 OSS 补丁。
  //    本项目已明确决策：**不采购商业订阅、不升级 Boot**，故本条为长期风险接受。
  //
  // ③ 跟进动作（触发式，非排期式）：
  //    · 若将来引入视图渲染（Thymeleaf/Freemarker）或 XSLT 处理（如 XML→PDF 报表转换）
  //      → 本 CVE 立即由「结构性不可达」转为「可利用」，**必须先行处置**（不得先上线后补）；
  //    · 若将来因其他原因升级到 Boot 4.x（Framework 7.0.9+）→ 撤销本豁免并复验；
  //    · 若安全审计/客户合规要求清零所有 high+ → 本条为唯一阻碍，需重新评估上述决策。
  //    2026-10-06 风险接受（决策：不订阅、不升级；接受结构性不可达 + 长期无补丁）。
  {
    id: 'GHSA-pc63-qcmh-9cmg',
    packages: ['org.springframework:spring-webmvc'],
    expires: '2027-03-27'
  },
  { id: 'CVE-2026-47884', packages: ['org.springframework:spring-webmvc'], expires: '2027-03-27' },

  // GHSA-j9f9-w8pj-32f8：Spring MVC/WebFlux 在「SSE + 视图片段」下渲染流被破坏（CVSS 9.8，C/I/A 全高）。
  // 2026-10-08 OSV 首次命中（advisory 2026-08-27 发布，仅在 OSV 全树扫到 spring-webmvc 6.2.19）。
  //
  // ① 不可利用依据（结构性，非配置性）：
  //    触发需三个条件同时成立——(a) 应用使用 SSE（SseEmitter / ReactiveSseEmitter）；
  //    (b) SSE 响应里渲染「视图片段」（fragment）；(c) 走 Spring 视图层。本项目三条全部不满足
  //    （2026-10-08 全仓 grep 实测）：
  //      · SseEmitter / ServerSentEvent / text/event-stream / webflux / reactor-core
  //        在 src/ 下**零命中**（唯一 reactor-core 命中是 docs/evidence 下 2026-09 的历史
  //        classpath 探测文本，非代码）；未引入 spring-boot-starter-webflux；
  //      · 无任何视图片段渲染（同上一条豁免：ViewResolver/XsltView 全仓零命中）；
  //      · 全部对外接口为 @ResponseBody REST + admin 静态资源转发，不经视图层。
  //    ⇒ 保持「纯 REST + 静态资源转发」架构则本 CVE 不可达。
  //
  // ② 是否临时：**否**。OSV 数据面实测 affected = Framework 6.2.0–6.2.19 与 7.0.0–7.0.8，
  //    **唯一修复版本是 7.0.9**（6.2 线无 fixed 事件）。6.2 OSS 已于 2026-06-30 EOL 且 3.5 是
  //    3.x 末版，故 6.2 线不会再有 OSS 补丁。与上一条同族：出路只有①升 Boot 4/Framework 7.0.9+
  //    ②Broadcom 企业订阅③第三方 backport，本项目决策为**不订阅、不升级**。
  //
  // ③ 跟进动作（触发式，非排期式）：
  //    · 若将来引入 SSE（SseEmitter / WebFlux 响应流）**或**引入视图渲染 → 本条立即转为
  //      「可利用」，**必须先行处置**（不得先上线后补）；
  //    · 若升级到 Boot 4.x（Framework 7.0.9+）→ 撤销本豁免并复验；
  //    · 与 GHSA-pc63-qcmh-9cmg 同为「Framework 6.2 EOL 线」风险，两条须一并复评。
  //    2026-10-08 风险接受（决策：不订阅、不升级；接受结构性不可达 + 该线无 OSS 修复）。
  {
    id: 'GHSA-j9f9-w8pj-32f8',
    packages: ['org.springframework:spring-webmvc'],
    expires: '2027-03-27'
  },

  // GHSA-549f-4rpc-3rw9 / CVE-2026-59281：Spring Framework 反射型 XSS via EscapedErrors（CVSS MODERATE，
  // AV:N/AC:L/PR:N/UI:R/S:C/C:L/I:L/A:N）。2026-12-03 OSV 首次命中（advisory 2026-08-27 发布，
  // 仅在 OSV 全树扫到 spring-web 6.2.19）。
  //
  // ① 不可利用依据（结构性，非配置性）：
  //    触发需三条件同时成立——(a) 应用对 Errors 实例开启 HTML escaping（Spring 视图层 <form:errors>
  //    标签机制）；(b) 用无参 Errors.getFieldErrors()/getFieldError() 渲染字段错误；(c) 走 Spring
  //    视图层渲染到 HTML。本项目三条全部结构性不满足（2026-12-04 实测）：
  //      · ViewResolver / Thymeleaf / Freemarker / XsltView / ModelAndView / InternalResourceView
  //        在 services/*/src/main/java 下零命中，全部对外接口为 @ResponseBody REST + admin 静态
  //        资源转发，不经视图层 ⇒ HTML escaping 与视图渲染均不存在；
  //      · 唯一一处 getFieldErrors()（GlobalExceptionHandler:134 handleValidation）只是取 field /
  //        defaultMessage 经 ApiMessages.formatValidationFieldError 格式化中文文案，再进
  //        ApiResponse.error() 由 Jackson 序列化成 JSON 返回；Jackson 按 JSON 语义转义，不产生
  //        HTML 上下文，且响应 content-type 为 application/json（非 text/html）。
  //    ⇒ 保持「纯 REST + 静态资源转发 + JSON 序列化」架构则本 CVE 无法被触发。
  //
  // ② 是否临时：**否**。OSV 数据面实测 affected = Framework 6.2.0–6.2.19，6.2 线唯一 fixed=6.2.20
  //    为「Enterprise Support Only」（Maven Central 实测 6.2 线最高 6.2.19，无 6.2.20）；唯一开源
  //    修复是 7.0.9（Boot 4.x 线）。6.2 OSS 已于 2026-06-30 EOL 且 3.5 是 3.x 末版，6.2 线不会再
  //    有 OSS 补丁。与上两条同族：出路只有①升 Boot 4/Framework 7.0.9+ ②Broadcom 企业订阅
  //    ③第三方 backport，本项目决策为**不订阅、不升级**。
  //
  // ③ 跟进动作（触发式，非排期式）：
  //    · 若将来引入视图渲染（Thymeleaf/Freemarker）或对 Errors 开启 HTML escaping 渲染 → 本条立即
  //      转为「可利用」，**必须先行处置**（不得先上线后补）；
  //    · 若升级到 Boot 4.x（Framework 7.0.9+）→ 撤销本豁免并复验；
  //    · 与 GHSA-pc63-qcmh-9cmg / GHSA-j9f9-w8pj-32f8 同为「Framework 6.2 EOL 线」风险，三条须一并复评。
  //    2026-12-04 风险接受（决策：不订阅、不升级；接受结构性不可达 + 该线无 OSS 修复）。
  {
    id: 'GHSA-549f-4rpc-3rw9',
    packages: ['org.springframework:spring-web'],
    expires: '2027-03-27'
  },

  // GHSA-53cv-4frm-9p27 / CVE-2026-47889：Spring Framework Jetty reactive adapter 响应 Cookie 丢 SameSite 属性。
  // 2026-12-23 CI run 51333890253 首红（OSV 将 spring-web 6.2.x 纳入 affected）。
  //
  // ① 不可利用依据（结构性，非配置性）：
  //    漏洞点位于 spring-web 的 Jetty 12 Core 响应式适配器（WebFlux 客户端/服务端适配层），
  //    必须运行时加载 Jetty 12 Core 组件并由 WebFlux 经 Jetty 适配器收发 Set-Cookie 才触发。
  //    本项目三条全部结构性不满足（2026-12-23 实测）：
  //      · trade-service（191 个）与 device-service（76 个）runtime dependency:list 中
  //        `org.eclipse.jetty:*` 与 `spring-webflux` jar 数为 **0**（仅含 reactor-core 字节码依赖，
  //        非 Jetty 适配器；reactor-netty / jetty-client 均不在树）；
  //      · services/*/src/main/java 对 Jetty 客户端工厂、web.reactive 响应式栈、WebFlux
  //        关键字 grep 零命中；HTTP 出站统一走 RestClient + SimpleClientHttpRequestFactory
  //        （HttpURLConnection，OutboundHttp 单源构造）；
  //      · 对外接口全部为 Servlet MVC @ResponseBody JSON，不经 WebFlux 响应式 Cookie 序列化器。
  //    ⇒ 只要保持「不引入 spring-boot-starter-webflux / Jetty 反应式客户端」则本 CVE 无代码路径可触发。
  //
  // ② 是否临时：**否**。GitHub Advisory 与 OSV 数据面实测 Framework 6.2 线 fixed=None
  //    （Maven Central 6.2 线 OSS 最高 6.2.19），唯一开源修复版本为 Framework 7.0.9（Boot 4 线）。
  //    6.2 OSS 已于 2026-06-30 EOL，与上方 GHSA-pc63-qcmh-9cmg / GHSA-j9f9-w8pj-32f8 /
  //    GHSA-549f-4rpc-3rw9 同族：项目既定决策为不采购商业订阅、不为此升 Boot 4。
  //
  // ③ 跟进动作（触发式）：
  //    · 若将来引入 Jetty 12 响应式适配器或 WebFlux（含 WebClient 切 Jetty reactor 适配）→ 立即撤豁免并先升级；
  //    · 若升级到 Boot 4.x（Framework 7.0.9+）→ 删除本豁免并复跑本门禁。
  //    2026-12-23 风险接受。
  {
    id: 'GHSA-53cv-4frm-9p27',
    packages: ['org.springframework:spring-web'],
    expires: '2027-03-27'
  },
  { id: 'CVE-2026-47889', packages: ['org.springframework:spring-web'], expires: '2027-03-27' },

  // GHSA-qrf8-rpgm-gx6r / CVE-2026-59414：Spring Boot EndpointRequest/PathRequest 尾斜杠路径归一化致授权绕过（CRITICAL）。
  // 2026-12-23 CI run 51333890253 首红（OSV 2026-12 更新 affected 把 spring-boot-autoconfigure /
  // actuator-autoconfigure 列入，因此 12-22 CI 尚未命中这两个 autoconfigure 坐标）。
  //
  // ① 不可利用依据（结构性，非配置性）：
  //    触发前提是应用用 Spring Security 授权链（HttpSecurity + SecurityFilterChain）以
  //    EndpointRequest / PathRequest 工厂构造 URL RequestMatcher 并依赖其做鉴权匹配。
  //    本项目四条全部结构性不满足（2026-12-23 实测）：
  //      · 运行时依赖树无 `spring-security-web`、`spring-security-config`、`spring-boot-security`
  //        jar（唯一 security 坐标是 `spring-security-crypto` 密码哈希库，不含任何 Filter/Matcher 链）；
  //      · `EndpointRequest`、`PathRequest`、`SecurityFilterChain`、`HttpSecurity` 在
  //        services/*/src/main/java **零命中**（从未实例化任何受影响匹配器）；
  //      · 本仓权限判权不走 URL 字符串匹配器：`PermissionAspect.java:25` 用 AOP
  //        `@Before("@annotation(requiresPermissions)")` 按 Handler 方法/类上的注解判权限，
  //        外加 HandlerInterceptor 登录态校验——尾斜杠归一化差异无法剥离方法上的权限注解；
  //      · Spring Security FilterChainProxy 不在容器中，任何尾部斜杠请求仍由 MVC HandlerMapping +
  //        上述 AOP/Interceptor 双闸处理。
  //    ⇒ 只要保持「不引入 spring-boot-starter-security FilterChain 且不拿 EndpointRequest/PathRequest
  //      做 URL 鉴权」则本 CVE 无法被触发。
  //
  // ② 是否临时：**否**。GitHub Advisory 与 OSV 数据面实测 Boot 3.5 线 fixed=None（Maven Central
  //    3.5.x 最新版即 3.5.16）；开源修复只在 4.0.10 / 4.1.3（Boot 4 线）。Boot 3.5 OSS 支持已结束，
  //    与上方多条 6.2/3.5 EOL 线豁免同一风险接受决策（不订阅、不为单条不可达 CVE 强升 Boot 4）。
  //
  // ③ 跟进动作（触发式）：
  //    · 若将来引入 spring-security FilterChain 并使用 EndpointRequest/PathRequest 匹配器（或 actuator
  //      端点改走 Security 匹配器鉴权）→ 本 CVE 立即转为高危可利用，**必须先升 Boot 到修复线再上线**；
  //    · 若升级到 Boot 4.0.10+/4.1.3+ → 删除本豁免并复验。
  //    2026-12-23 风险接受。
  {
    id: 'GHSA-qrf8-rpgm-gx6r',
    packages: [
      'org.springframework.boot:spring-boot-autoconfigure',
      'org.springframework.boot:spring-boot-actuator-autoconfigure'
    ],
    expires: '2027-03-27'
  },
  {
    id: 'CVE-2026-59414',
    packages: [
      'org.springframework.boot:spring-boot-autoconfigure',
      'org.springframework.boot:spring-boot-actuator-autoconfigure'
    ],
    expires: '2027-03-27'
  },

  // GHSA-cqhh-73qg-8434 / CVE-2026-59313：Spring MVC 函数式端点 SSE 流损坏。2026-12-24 CI OSV 新命中。
  // ① 不可利用依据：触发需函数式 Web 框架（RouterFunction/ServerResponse）+ SSE 流响应；本项目为注解式
  //    @ResponseBody REST + 静态资源转发，无 SSE（SseEmitter/text/event-stream 零命中，见上方
  //    GHSA-j9f9-w8pj-32f8 豁免 2026-10-08 实测），无函数式端点代码路径。
  // ② 是否临时：否。6.2 线 last_affected=6.2.19 无 OSS fixed，唯一开源修复 7.0.9（Boot 4 线）；
  //    与上方 Framework 6.2 EOL 族同一决策（不订阅、不为单条不可达 CVE 强升 Boot 4），长期风险接受。
  // ③ 跟进：引入 SSE 或函数式端点前必须先处置/撤豁免；升 Boot 4.x（Framework 7.0.9+）时删除本豁免复验。
  //    2026-12-24 风险接受。
  {
    id: 'GHSA-cqhh-73qg-8434',
    packages: ['org.springframework:spring-webmvc'],
    expires: '2027-03-27'
  },
  { id: 'CVE-2026-59313', packages: ['org.springframework:spring-webmvc'], expires: '2027-03-27' },

  // GHSA-96vf-qc2m-7q49 / CVE-2026-59282：Spring 数据绑定无界列表增长 DoS（spring-beans）。2026-12-24 CI OSV 新命中。
  // ① 不可利用依据：触发需用 Spring 数据绑定把用户供给的属性路径应用到目标对象（@ModelAttribute 表单绑定 /
  //    WebDataBinder / BeanWrapper 直绑）；本项目全部对外接口为 @ResponseBody JSON（Jackson 反序列化 DTO），
  //    不走表单数据绑定（2026-12-24 核查：GitHub 代码搜索 @ModelAttribute/WebDataBinder/BeanWrapper 零命中，
  //    该索引 incomplete_results=true 故仅作旁证；结构性依据为上方多条豁免已实测的纯 REST 架构）。
  // ② 是否临时：否。6.2 线 last_affected=6.2.19 无 OSS fixed，唯一开源修复 7.0.9（Boot 4 线）；
  //    与上方 Framework 6.2 EOL 族同一决策，长期风险接受。
  // ③ 跟进：引入 @ModelAttribute 表单绑定/WebDataBinder/BeanWrapper 处理用户输入前必须先处置/撤豁免并做
  //    全仓 grep 复核；升 Boot 4.x（Framework 7.0.9+）时删除本豁免复验。2026-12-24 风险接受。
  {
    id: 'GHSA-96vf-qc2m-7q49',
    packages: ['org.springframework:spring-beans'],
    expires: '2027-03-27'
  },
  { id: 'CVE-2026-59282', packages: ['org.springframework:spring-beans'], expires: '2027-03-27' },

  // GHSA-5jp2-w3vg-5w3x / CVE-2026-47863：Reactor Core Flux.bufferTimeout fair-backpressure 竞态致管道永久挂起。
  // 2026-12-24 CI OSV 新命中。
  // ① 不可利用依据：触发需业务代码使用 Flux.bufferTimeout 且开启 fairBackpressure；本项目 reactor-core 仅为
  //    传递字节码依赖（见上方 GHSA-53cv-4frm-9p27 豁免：无 spring-webflux/Jetty 适配器，HTTP 出站走
  //    RestClient 同步栈），无 Reactor 响应式业务代码路径，更无 bufferTimeout 调用面。
  // ② 是否临时：是（相对）。3.7 线 last_affected=3.7.19，修复在 3.8.7；当前 reactor 版本由 Boot 3.5 BOM
  //    管理，单独抬 3.8.x 跨 Boot 管理线有兼容风险，故先豁免，待 Boot 升级或 BOM 抬版时自然消除。
  // ③ 跟进：引入 WebFlux/Reactor 响应式代码（尤其 bufferTimeout）前必须先抬 reactor-core 到 3.8.7+ 并撤豁免；
  //    升 Boot 4.x 时删除本豁免复验。2026-12-24 风险接受。
  {
    id: 'GHSA-5jp2-w3vg-5w3x',
    packages: ['io.projectreactor:reactor-core'],
    expires: '2027-03-27'
  },
  { id: 'CVE-2026-47863', packages: ['io.projectreactor:reactor-core'], expires: '2027-03-27' },

  // GHSA-p9xf-3946-vr35 / CVE-2026-47857：Reactor Core Flux.windowTimeout fair-backpressure 索引回绕致流永久挂起。
  // 2026-12-24 CI OSV 新命中。
  // ① 不可利用依据：同上一条——触发需 Flux.windowTimeout + fairBackpressure 业务代码；本项目无 Reactor
  //    响应式业务代码路径（reactor-core 仅传递依赖，同步 RestClient 栈）。
  // ② 是否临时：是（相对）。3.7 线 last_affected=3.7.19，修复在 3.8.7；同上一条，待 Boot/BOM 抬版消除。
  // ③ 跟进：引入 windowTimeout 等 Reactor 操作符前先抬 reactor-core 到 3.8.7+ 并撤豁免；升 Boot 4.x 时
  //    删除本豁免复验。2026-12-24 风险接受。
  {
    id: 'GHSA-p9xf-3946-vr35',
    packages: ['io.projectreactor:reactor-core'],
    expires: '2027-03-27'
  },
  { id: 'CVE-2026-47857', packages: ['io.projectreactor:reactor-core'], expires: '2027-03-27' },

  // GHSA-7xcv-9qfj-9q57 / GHSA-ppj6-m59w-vr92：Kafka Broker 侧协议解析无界分配 OOM DoS
  // （kafka-clients 3.9.2）。2026-12-24 CI OSV 新命中。
  // ① 不可利用依据：触发面在 Broker 接受连接/解析请求路径；本项目只以客户端身份用
  //    spring-kafka 做生产/消费（KafkaEnableConfig 仅 @EnableKafka 监听容器，通知异步消费），
  //    不运行 Kafka Broker、不暴露 Broker 协议端口，kafka-clients 仅为客户端 jar。
  // ② 是否临时：是。修复仅在 4.2.2/4.3.2，3.9 线无修复版；kafka-clients 版本由 Boot 3.5 BOM
  //    管理，单独跨大版本抬 4.x 与 spring-kafka 兼容风险大于收益，待 Boot/BOM 抬版消除。
  // ③ 跟进：若自建/内嵌 Broker 或升 Boot 带 kafka-clients 4.2.2+，删除本豁免复验。
  //    2026-12-24 风险接受。
  {
    id: 'GHSA-7xcv-9qfj-9q57',
    packages: ['org.apache.kafka:kafka-clients'],
    expires: '2027-03-27'
  },
  {
    id: 'GHSA-ppj6-m59w-vr92',
    packages: ['org.apache.kafka:kafka-clients'],
    expires: '2027-03-27'
  },

  // GHSA-j78m-9g88-c867 / CVE-2026-142242：JJWT JWE 无界解压内存耗尽（jjwt-impl）。
  // 2026-12-24 CI OSV 新命中，无修复版（≤0.13.0 全受影响）。
  // ① 不可利用依据 + 缓解已落码：本项目 JWT 只用 HMAC 签名 JWS（JwtService signWith/parseSignedClaims），
  //    从不用 JWE/压缩；trade 与 jiangyi-gateway 均已升 jjwt 0.12.5→0.12.7 并在 parser 处
  //    zip().clear() 禁用解压（M-09：网关此前漏扫+漏升，现已纳入本扫描面），
  //    带 zip 头的 token 在解压前即被拒。
  // ② 是否临时：是。待 JJWT 发布修复版后升版并删除本豁免（zip().clear() 保留无害）。
  // ③ 跟进：引入 JWE/压缩 token 前必须先确认修复版已升；JJWT 出修复版时升版撤豁免复验。
  //    2026-12-24 风险接受（缓解已落码）。
  { id: 'GHSA-j78m-9g88-c867', packages: ['io.jsonwebtoken:jjwt-impl'], expires: '2027-03-27' },
  { id: 'CVE-2026-142242', packages: ['io.jsonwebtoken:jjwt-impl'], expires: '2027-03-27' },

  // GHSA-jr6h-r7vg-f9mc / CVE-2022-41404：ini4j BasicProfile.fetch() 解析恶意 INI 触发 DoS
  // （ini4j 0.5.4，last_affected=0.5.4，无修复版）。2026-12-27 CI OSV 新命中。
  // 依赖链：jiangyi-gateway ← com.aliyun:aliyun-java-sdk-core:4.5.17 ← org.ini4j:ini4j:0.5.4。
  // ① 不可利用依据（结构性）：
  //    · aliyun-java-sdk-core jar 内仅 ProfileCredentialsProvider 引用 ini4j（解包 grep 实证唯一命中），
  //      该 Provider 用于读取本机 ~/.aliyun/config 凭据文件（ini 格式），解析对象是本地可信文件；
  //    · 仓内全量 grep 无 ProfileCredentialsProvider / ini4j / BasicProfile 引用；OssStsService 只用
  //      DefaultProfile.getProfile(region, ak, sk) 显式传入 RAM 子账号密钥 + DefaultAcsClient，
  //      不经 ProfileCredentialsProvider 的 ini 读取路径；
  //    · 攻击面要求攻击者能控制传入 BasicProfile.fetch() 的 INI 内容，本服务无任何用户输入流入 ini4j。
  // ② 是否临时：是。ini4j 0.5.4 为最后一版（项目已停更，上游无修复版）；aliyun-java-sdk-core 4.5.17
  //    为当前使用的 v1 主线。可通过 maven exclusion 摘除，但 SDK 若在内部走 ProfileCredentialsProvider
  //    会 NoClassDefFoundError，故暂不摘除，待升级 SDK 或替换 STS 调用方式。
  // ③ 跟进：升级 aliyun-java-sdk-core 或改用无 ini4j 的 SDK v2/STS 实现后删除本豁免复验；若任何入口
  //    接入本地 ini 配置加载（ProfileCredentialsProvider），先复核再放行。2026-12-27 风险接受。
  {
    id: 'GHSA-jr6h-r7vg-f9mc',
    packages: ['org.ini4j:ini4j'],
    modules: ['jiangyi-gateway'],
    expires: '2027-03-27'
  },
  {
    id: 'CVE-2022-41404',
    packages: ['org.ini4j:ini4j'],
    modules: ['jiangyi-gateway'],
    expires: '2027-03-27'
  }
];

/** 豁免匹配：advisory ID + 包坐标（+可选模块来源）全对上才算豁免，余者 fail-closed。 */
function classifyWaiver(packageName, advisoryId, sources) {
  const candidates = WAIVERS.filter((w) => w.id === advisoryId);
  if (!candidates.length) return { waived: false };
  for (const w of candidates) {
    if (!w.packages.includes(packageName)) continue;
    if (w.modules) {
      const src = [...(sources || [])];
      // 来源未知（钉扎包/未跑 Maven）或任一来源超出限定模块 ⇒ 不豁免。
      if (!src.length || !src.every((m) => w.modules.includes(m))) continue;
    }
    return { waived: true, waiver: w };
  }
  const scope = candidates
    .map(
      (w) =>
        `packages=[${w.packages.join(', ')}]` +
        (w.modules ? ` modules=[${w.modules.join(', ')}]` : '')
    )
    .join('; ');
  const from = sources && sources.size ? ` from modules [${[...sources].join(', ')}]` : '';
  return {
    waived: false,
    mismatch:
      `advisory is waived only for ${scope}, not for package ${packageName}${from}` +
      ' — treating as unwaived (fail-closed)'
  };
}

/** 豁免清单结构与到期校验；返回错误数组（空 = 通过）。today 为 YYYY-MM-DD。 */
function validateWaivers(waivers, today) {
  const errors = [];
  if (!Array.isArray(waivers) || waivers.length < 20) {
    errors.push(
      `waiver list too small (${Array.isArray(waivers) ? waivers.length : 'not an array'}); ` +
        'refusing to run with a truncated waiver registry (minimum-count anchor)'
    );
    return errors;
  }
  const seen = new Set();
  for (const w of waivers) {
    const label = w && w.id ? w.id : '(missing id)';
    if (!w || typeof w.id !== 'string' || !w.id) errors.push(`waiver ${label}: missing id`);
    if (!w || !Array.isArray(w.packages) || !w.packages.length || w.packages.some((p) => !p)) {
      errors.push(
        `waiver ${label}: packages must be a non-empty list (global waivers are forbidden)`
      );
    }
    if (w && w.modules !== undefined && (!Array.isArray(w.modules) || !w.modules.length)) {
      errors.push(`waiver ${label}: modules, when present, must be a non-empty list`);
    }
    if (!w || !/^\d{4}-\d{2}-\d{2}$/.test(w.expires || '') || Number.isNaN(Date.parse(w.expires))) {
      errors.push(`waiver ${label}: expires must be a valid YYYY-MM-DD review date`);
    } else if (today > w.expires) {
      errors.push(
        `EXPIRED waiver ${label} for [${(w.packages || []).join(', ')}] expired ${w.expires} ` +
          `(today ${today}): re-review the risk acceptance, then either extend expires ` +
          'with the re-review conclusion in the comment or remove the waiver'
      );
    }
    const key = `${label}|${(w && w.packages ? w.packages : []).join(',')}`;
    if (seen.has(key)) errors.push(`duplicate waiver entry: ${key}`);
    seen.add(key);
  }
  return errors;
}

function runWaiverSelfTest() {
  let checks = 0;
  const ok = (cond, msg) => {
    checks++;
    if (!cond) throw new Error(`self-test failed: ${msg}`);
  };
  // 现行清单在整改日必须结构合法且未到期；到期日之后 validate 必须报 EXPIRED。
  ok(validateWaivers(WAIVERS, '2026-12-27').length === 0, 'current waivers valid on 2026-12-27');
  ok(
    validateWaivers(WAIVERS, '2027-03-28').every((e) => e.startsWith('EXPIRED waiver')),
    'all waivers report EXPIRED after 2027-03-27'
  );
  ok(
    validateWaivers([{ id: 'GHSA-x', packages: [], expires: '2027-03-27' }], '2026-12-27').length >
      0,
    'empty packages rejected (no global waiver)'
  );
  ok(
    validateWaivers(
      Array.from({ length: 20 }, (_, i) => ({
        id: `GHSA-t${i}`,
        packages: ['g:a'],
        expires: 'bad'
      })),
      '2026-12-27'
    ).length === 20,
    'malformed expires rejected'
  );
  // ini4j：仅 org.ini4j:ini4j 且仅来自 jiangyi-gateway 才豁免（GHSA 与 CVE 别名同口径）。
  for (const id of ['GHSA-jr6h-r7vg-f9mc', 'CVE-2022-41404']) {
    ok(
      classifyWaiver('org.ini4j:ini4j', id, new Set(['jiangyi-gateway'])).waived,
      `${id} waived in gateway`
    );
    ok(
      !classifyWaiver('org.ini4j:ini4j', id, new Set(['trade-service'])).waived,
      `${id} not waived in trade`
    );
    ok(
      !classifyWaiver('org.ini4j:ini4j', id, new Set(['jiangyi-gateway', 'trade-service'])).waived,
      `${id} not waived when also present outside gateway`
    );
    ok(
      !classifyWaiver('org.ini4j:ini4j', id, new Set()).waived,
      `${id} not waived with unknown source`
    );
    const other = classifyWaiver('com.example:other', id, new Set(['jiangyi-gateway']));
    ok(!other.waived && /waived only for/.test(other.mismatch), `${id} mismatch explains scope`);
  }
  // 包级收窄：同 advisory 命中别的坐标不豁免；双坐标豁免两个都认、第三个不认。
  ok(
    classifyWaiver(
      'org.springframework:spring-webmvc',
      'GHSA-pc63-qcmh-9cmg',
      new Set(['trade-service'])
    ).waived,
    'pc63 waived for spring-webmvc'
  );
  ok(
    !classifyWaiver(
      'org.springframework:spring-web',
      'GHSA-pc63-qcmh-9cmg',
      new Set(['trade-service'])
    ).waived,
    'pc63 not waived for spring-web'
  );
  for (const p of [
    'org.springframework.boot:spring-boot-autoconfigure',
    'org.springframework.boot:spring-boot-actuator-autoconfigure'
  ]) {
    ok(
      classifyWaiver(p, 'GHSA-qrf8-rpgm-gx6r', new Set(['device-service'])).waived,
      `qrf8 waived for ${p}`
    );
  }
  ok(
    !classifyWaiver(
      'org.springframework.boot:spring-boot',
      'GHSA-qrf8-rpgm-gx6r',
      new Set(['trade-service'])
    ).waived,
    'qrf8 not waived for spring-boot'
  );
  const unknown = classifyWaiver(
    'org.ini4j:ini4j',
    'GHSA-0000-0000-0000',
    new Set(['jiangyi-gateway'])
  );
  ok(!unknown.waived && !unknown.mismatch, 'unknown advisory simply unwaived');
  console.log(`[audit-backend-deps] waiver self-test OK (${checks} checks)`);
}

if (process.argv.includes('--self-test')) {
  try {
    runWaiverSelfTest();
  } catch (err) {
    console.error(`[audit-backend-deps] ${err instanceof Error ? err.message : err}`);
    process.exit(1);
  }
  process.exit(0);
}

// 扫描前先验豁免清单：结构坏/已到期直接红，不等 Maven+OSV 跑完才发现。
{
  const today = new Date().toISOString().slice(0, 10);
  const errors = validateWaivers(WAIVERS, today);
  if (errors.length) {
    console.error('[audit-backend-deps] waiver registry invalid/expired (fail-closed):');
    for (const e of errors) console.error(`  - ${e}`);
    process.exit(1);
  }
  for (const w of WAIVERS) {
    const days = Math.round((Date.parse(w.expires) - Date.parse(today)) / 86_400_000);
    if (days <= 14) {
      console.warn(
        `[audit-backend-deps] waiver ${w.id} expires in ${days} day(s) (${w.expires}); schedule re-review`
      );
    }
  }
}

function readProp(pomText, name) {
  const m = pomText.match(new RegExp(`<${name}>([^<]+)</${name}>`));
  return m ? m[1].trim() : null;
}

async function sleep(ms) {
  await new Promise((resolve) => setTimeout(resolve, ms));
}

/** 用 node:https 避免 undici 默认 10s connectTimeout 误杀慢网/代理环境 */
function httpsPostJson(url, bodyObj, timeoutMs = 120_000) {
  const body = JSON.stringify(bodyObj);
  return new Promise((resolve, reject) => {
    const req = https.request(
      url,
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Content-Length': Buffer.byteLength(body)
        },
        timeout: timeoutMs
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          if ((res.statusCode || 0) >= 400) {
            reject(new Error(`OSV HTTP ${res.statusCode}: ${text.slice(0, 200)}`));
            return;
          }
          try {
            resolve(JSON.parse(text));
          } catch (err) {
            reject(err);
          }
        });
      }
    );
    req.on('timeout', () => req.destroy(new Error(`OSV request timeout after ${timeoutMs}ms`)));
    req.on('error', reject);
    req.write(body);
    req.end();
  });
}

async function osvBatchFetch(queries) {
  const chunkSize = 80;
  const results = [];
  const maxAttempts = 3;
  for (let i = 0; i < queries.length; i += chunkSize) {
    const chunk = queries.slice(i, i + chunkSize);
    let lastErr;
    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        const data = await httpsPostJson('https://api.osv.dev/v1/querybatch', { queries: chunk });
        results.push(...(data.results || []));
        lastErr = undefined;
        break;
      } catch (err) {
        lastErr = err;
        if (attempt < maxAttempts) {
          const waitMs = attempt * 2000;
          console.warn(
            `  OSV chunk ${i / chunkSize + 1} attempt ${attempt} failed, retry in ${waitMs}ms:`,
            err instanceof Error ? err.message : err
          );
          await sleep(waitMs);
        }
      }
    }
    if (lastErr) throw lastErr;
  }
  return { results };
}

function parseDepList(text) {
  const out = new Map();
  const re = /([a-zA-Z0-9_.-]+):([a-zA-Z0-9_.-]+):jar:([0-9][a-zA-Z0-9._+-]*):(compile|runtime)/g;
  let m;
  while ((m = re.exec(text))) {
    const name = `${m[1]}:${m[2]}`;
    // skip local modules
    if (m[1] === 'com.aicabinet') continue;
    out.set(name, m[3]);
  }
  return out;
}

function runMvnDepList() {
  mkdirSync(join(root, 'target'), { recursive: true });
  // 相对路径 outputFile：每个模块写到自己的 target/，避免单文件被后执行模块覆盖
  // M-09：jiangyi-gateway 是独立部署的设备面网关（自带 JJWT/aliyun SDK 等依赖），
  // 此前不在扫描面内 ⇒ 其依赖漏洞全盲（JJWT 停在 0.12.5 即由此漏掉）。
  const moduleLists = [
    {
      module: 'trade-service',
      file: join(root, 'services', 'trade-service', 'target', 'dep-list-runtime.txt')
    },
    {
      module: 'device-service',
      file: join(root, 'services', 'device-service', 'target', 'dep-list-runtime.txt')
    },
    {
      module: 'jiangyi-gateway',
      file: join(root, 'services', 'jiangyi-gateway', 'target', 'dep-list-runtime.txt')
    }
  ];
  for (const { file } of moduleLists) {
    if (existsSync(file)) writeFileSync(file, '', 'utf8');
  }
  const isWin = process.platform === 'win32';
  const r = spawnSync(
    isWin ? 'mvn.cmd' : 'mvn',
    [
      '-ntp',
      '-pl',
      ':trade-service,:device-service,:jiangyi-gateway',
      '-am',
      'package',
      'dependency:list',
      '-DskipTests',
      '-Dskip.admin.build=true',
      '-DincludeScope=runtime',
      '-DoutputFile=target/dep-list-runtime.txt'
    ],
    { cwd: root, encoding: 'utf8', shell: isWin }
  );
  if (r.status !== 0) {
    console.error(r.stderr?.slice(-1200) || r.stdout?.slice(-1200));
    throw new Error(
      'mvn package dependency:list failed for :trade-service,:device-service,:jiangyi-gateway'
    );
  }
  // 保留「包来自哪个服务模块」的来源信息：豁免可按模块收窄（如 ini4j 仅
  // jiangyi-gateway 经 aliyun SDK 引入），合并成一坨文本就丢了这层链信息。
  // 注意 dependency:list 是扁平清单、无传递链路径，故只能做到模块级、做不到全链。
  const perModule = [];
  for (const { module, file } of moduleLists) {
    if (!existsSync(file) || !readFileSync(file, 'utf8').trim()) {
      throw new Error(`missing dependency list output: ${file}`);
    }
    perModule.push({ module, text: readFileSync(file, 'utf8') });
  }
  return perModule;
}

const pom = readFileSync(join(root, 'pom.xml'), 'utf8');
const pins = [
  ['org.springframework.boot:spring-boot', readProp(pom, 'spring-boot.version')],
  ['org.apache.tomcat.embed:tomcat-embed-core', readProp(pom, 'tomcat.version')],
  ['io.netty:netty-handler', readProp(pom, 'netty.version')],
  ['com.fasterxml.jackson.core:jackson-databind', readProp(pom, 'jackson-bom.version')],
  ['org.postgresql:postgresql', readProp(pom, 'postgresql.version')],
  ['io.minio:minio', readProp(pom, 'minio.version')],
  ['at.yawk.lz4:lz4-java', readProp(pom, 'lz4-java.version')]
];

console.log('=== Maven pins (from root pom) ===');
for (const [name, ver] of pins) console.log(`  ${name}:${ver}`);

const depMap = new Map(pins.filter(([, v]) => v));
// 包名 -> 出现该包的服务模块集合（钉扎包无模块来源，集合为空）。
const depSources = new Map();
if (FULL && process.env.SKIP_MVN !== '1') {
  console.log('\n=== Resolving runtime dependency tree (Maven) ===');
  const parsed = new Map();
  for (const { module, text } of runMvnDepList()) {
    for (const [name, ver] of parseDepList(text)) {
      parsed.set(name, ver);
      if (!depSources.has(name)) depSources.set(name, new Set());
      depSources.get(name).add(module);
    }
  }
  console.log(`  unique runtime jars: ${parsed.size}`);
  if (parsed.size < 50) {
    throw new Error(
      `dependency tree too small (${parsed.size}); refusing pin-only scan. Fix Maven reactor or set SKIP_MVN=1 intentionally.`
    );
  }
  for (const [k, v] of parsed) depMap.set(k, v);
  writeFileSync(
    join(root, 'target', 'dep-osv-input.txt'),
    [...depMap.entries()].map(([k, v]) => `${k}:${v}`).join('\n')
  );
}

const packages = [...depMap.entries()];
const queries = packages.map(([name, version]) => ({
  package: { ecosystem: 'Maven', name },
  version
}));

console.log(`\n=== OSV query (${packages.length} packages) ===`);
const data = await osvBatchFetch(queries);
let hit = 0;
const waived = [];
const findings = [];
for (let i = 0; i < packages.length; i++) {
  const vulns = data.results?.[i]?.vulns || [];
  if (!vulns.length) continue;
  const [name, ver] = packages[i];
  const unwaived = [];
  for (const v of vulns) {
    const r = classifyWaiver(name, v.id, depSources.get(name));
    if (r.waived) {
      waived.push({ name, ver, id: v.id });
    } else {
      unwaived.push(v);
      if (r.mismatch) console.log(`[OSV] ${name}@${ver} ${v.id}: ${r.mismatch}`);
    }
  }
  if (!unwaived.length) continue;
  hit += unwaived.length;
  const ids = unwaived.map((v) => v.id);
  findings.push({ name, ver, ids });
  console.log(`[OSV] ${name}@${ver}`);
  for (const id of ids) console.log(`  - ${id}`);
}
if (waived.length) {
  console.log(
    `[OSV] ${waived.length} finding(s) waived ` +
      '(risk-accepted, see WAIVERS in audit-backend-deps.mjs):'
  );
  for (const w of waived) console.log(`  ~ ${w.name}@${w.ver} ${w.id}`);
}
if (!hit) console.log('[OSV] no known vulns in scanned set');
else {
  writeFileSync(join(root, 'target', 'osv-findings.json'), JSON.stringify(findings, null, 2));
  console.log(`\nWrote target/osv-findings.json (${findings.length} packages)`);
}

console.log(
  '\n=== pip-audit 段随 vision-service 退役删除（它是栈内唯一带 requirements 的 Python 服务；sms-webhook-mock 是 stdlib 单文件，无依赖可扫） ==='
);

console.log('\nDone. Full NVD: set NVD_API_KEY then mvn -Powasp-depcheck -DskipTests verify');
process.exit(hit > 0 ? 1 : 0);
