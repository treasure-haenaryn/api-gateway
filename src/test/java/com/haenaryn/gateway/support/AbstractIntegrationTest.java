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

        // 로컬에 OTLP 수신 서버가 없으므로 컨텍스트 종료 시 연결 시도로 인한 WARN 로그를 막기 위해 비활성화
        registry.add("management.otlp.metrics.export.enabled", () -> "false");
    }
}
