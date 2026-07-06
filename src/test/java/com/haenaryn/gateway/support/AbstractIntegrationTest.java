package com.haenaryn.gateway.support;

import com.redis.testcontainers.RedisContainer;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 통합 테스트 공용 베이스 클래스. PostgreSQL + Redis를 Testcontainers로 띄운다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
public abstract class AbstractIntegrationTest {

    protected static final PostgreSQLContainer<?> POSTGRES;
    protected static final RedisContainer REDIS;

    static {
        POSTGRES = new PostgreSQLContainer<>(DockerImageName.parse("postgres:16"))
                .withDatabaseName("gateway")
                .withUsername("gateway")
                .withPassword("gateway");
        POSTGRES.start();

        REDIS = new RedisContainer(RedisContainer.DEFAULT_IMAGE_NAME.withTag("7"));
        REDIS.start();
    }

    @Autowired
    protected TestRestTemplate restTemplate;

    @DynamicPropertySource
    static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);

        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));

        // OTLP 수신 서버 미연결 시 WARN 로그 방지
        registry.add("management.otlp.metrics.export.enabled", () -> "false");

        // 테스트용 Hikari 풀 크기 제한 (독립 컨텍스트 다수 시 커넥션 고갈 방지)
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "3");
    }
}
