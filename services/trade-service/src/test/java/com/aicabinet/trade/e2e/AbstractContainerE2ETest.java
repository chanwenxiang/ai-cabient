package com.aicabinet.trade.e2e;

import com.aicabinet.trade.client.DeviceServiceClient;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * E2E 测试公共基类：<b>单例容器（Singleton Container）</b>。
 *
 * <p>🔴 背景（2026-12-03 本机复现 CI 卡死的真因）：原先每个 E2E 类各自声明一套
 * {@code @Container static} postgres/redis，注解又完全相同（裸 {@code @SpringBootTest} +
 * {@code @ActiveProfiles("test")}），Spring Test 的 ApplicationContext 缓存会把后跑的类判成
 * 「上下文相同」而<b>复用前一个类的旧上下文</b>——旧上下文里的 datasource 指向前一个类已被
 * Testcontainers Ryuk 回收的容器端口，于是 HikariCP 对已死端口每 30 秒超时重试，后台定时任务
 * （{@code DeviceTempPlanService} / {@code CompensationTaskScheduler}）不断触发，表现为
 * {@code mvn verify} 无限卡死（日志反复 {@code Connection to localhost:13914 refused}）。
 *
 * <p>修法：容器改为基类 {@code static final} 字段 + {@code static {}} 块启动（Testcontainers 官方
 * 「Singleton Container」模式，见 testcontainers.org/test_framework_integration/manual_lifecycle_control/），
 * 整个 JVM 只起一次，由 Ryuk 在 JVM 退出时统一回收。所有子类共享同一套活的容器，datasource 永远
 * 指向活端口，即使上下文缓存复用也不会再连到死端口。
 *
 * <p>容器生命周期：不再用 {@code @Container} 注解（那会让 Testcontainers JUnit 扩展为每个测试类
 * 各起一套并在 afterAll 回收），改用手动 {@code start()}。数据库名/账号沿用历史
 * {@code aicabinet_test}/{@code test}/{@code test}。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractContainerE2ETest {

    @SuppressWarnings("resource") // 单例：JVM 生命周期内共享，由 Ryuk 在退出时回收
    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("aicabinet_test")
                    .withUsername("test")
                    .withPassword("test");

    @SuppressWarnings("resource") // 单例：同上
    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void containerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(REDIS.getMappedPort(6379)));
        // 🔴 共享容器 ⇒ 共享 postgres/redis ⇒ 限流/风控计数跨测试类累积（2026-12-03 CI 实证）：
        //   mock 微信登录 code2Session 恒返回 mock_openid_10001 ⇒ 所有 E2E 类共用 userId=10001。
        //   a) RiskControlService 开门风控：sessionRepository.countRealOpensByUserIdAndCreatedAtAfter 查库，
        //      maxOpensPerHour 默认 5 —— MemberOrderChain/SettlementComboMatrix 先跑给 10001 建满
        //      1h 窗口 session，ConsumerE2ETest 再开门 ⇒ 「开门过于频繁」429（本次 CI 真实失败点）。
        //   b) ApiRateLimitService：Redis 计数（session_create/coupon_claim/order_pay/open_door…），
        //      各默认 20/20/30/30，跨类累积同样会误拦。
        // E2E 本就要反复建会话/开门/用券/支付验证业务链路，生产阈值在测试环境必然误拦，故全部放宽
        // 到远大于全套件用量的值。此前仅 SettlementComboMatrixE2ETest 单类放宽，共享容器后不够。
        registry.add("aicabinet.rate-limit.max-session-creates-per-hour", () -> "1000");
        registry.add("aicabinet.rate-limit.max-coupon-claims-per-hour", () -> "1000");
        registry.add("aicabinet.rate-limit.max-order-pays-per-hour", () -> "1000");
        registry.add("aicabinet.rate-limit.max-open-doors-per-hour", () -> "1000");
        registry.add("aicabinet.rate-limit.max-open-doors-per-device-per-hour", () -> "1000");
        registry.add("aicabinet.rate-limit.max-fault-reports-per-hour", () -> "1000");
        registry.add("aicabinet.risk.max-opens-per-hour", () -> "1000");
    }

    /**
     * 设备服务未运行：开门指令统一 mock 成功，避免会话创建时远程调用失败回滚。
     *
     * <p>统一放在基类：让 5 个 E2E 子类的 Spring 上下文 key 完全一致（同样的 {@code @MockBean}
     * 集合），从而真正复用同一个 ApplicationContext。对不触发开门链的 {@code AdminE2ETest} /
     * {@code MerchantE2ETest} 而言这是无害的空 mock。
     */
    @MockBean
    protected DeviceServiceClient deviceServiceClient;
}
