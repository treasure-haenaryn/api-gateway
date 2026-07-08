package com.haenaryn.gateway.filter;

import com.haenaryn.gateway.config.RateLimitConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.time.Instant;
import java.util.List;

@Slf4j
@Component
@Order(4)
@RequiredArgsConstructor
public class RateLimitFilter implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    private final StringRedisTemplate redisTemplate;
    private final RateLimitConfig rateLimitConfig;

    // 토큰 버킷 원자적 리필+소비. 반환값: 소비 후 남은 토큰 수(정수), 거부 시 -1
    private static final String TOKEN_BUCKET_SCRIPT = """
            local capacity = tonumber(ARGV[1])
            local refill_rate = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])

            local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'timestamp')
            local tokens = tonumber(bucket[1])
            local last_time = tonumber(bucket[2])

            if tokens == nil then
                tokens = capacity
                last_time = now
            end

            local delta = now - last_time
            if delta < 0 then delta = 0 end
            tokens = math.min(capacity, tokens + delta * refill_rate)

            local remaining = -1
            if tokens >= 1 then
                tokens = tokens - 1
                remaining = math.floor(tokens)
            end

            redis.call('HSET', KEYS[1], 'tokens', tokens, 'timestamp', now)
            local ttl = math.ceil(capacity / refill_rate) + 10
            redis.call('EXPIRE', KEYS[1], ttl)

            return remaining
            """;

    private static final DefaultRedisScript<Long> SCRIPT =
            new DefaultRedisScript<>(TOKEN_BUCKET_SCRIPT, Long.class);

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next)
            throws Exception {

        if (request.path().startsWith("/fallback") || request.path().startsWith("/actuator") || request.path().startsWith("/error")) {
            return next.handle(request);
        }

        String clientIp = getClientIp(request);
        String apiKeyPrefix = (String) request.attributes().get("apiKeyPrefix");
        log.debug("[RateLimitFilter] 요청 수신 — ip: {}, apiKeyPrefix: {}, ipLimit: {}",
                clientIp, apiKeyPrefix, rateLimitConfig.getIpPerSec());

        // 1. IP별 초당 제한 확인
        long ipRemaining = consumeToken(
                "gateway:ratelimit:bucket:ip:" + clientIp,
                rateLimitConfig.getIpPerSec(),
                rateLimitConfig.getIpPerSec());
        if (ipRemaining < 0) {
            log.warn("[RateLimitFilter] IP 초당 제한 초과 — ip: {}", clientIp);
            return buildRateLimitResponse(rateLimitConfig.getIpPerSec(), 0, 1);
        }

        // 2. API Key별 초당 제한 확인
        if (apiKeyPrefix != null) {
            Long apiKeyId = (Long) request.attributes().get("apiKeyId");
            String apiKeyIdStr = apiKeyId != null ? String.valueOf(apiKeyId) : apiKeyPrefix;

            long apiKeySecRemaining = consumeToken(
                    "gateway:ratelimit:bucket:apikey:sec:" + apiKeyIdStr,
                    rateLimitConfig.getApikeyPerSec(),
                    rateLimitConfig.getApikeyPerSec());
            if (apiKeySecRemaining < 0) {
                log.warn("[RateLimitFilter] API Key 초당 제한 초과 — prefix: {}", apiKeyPrefix);
                return buildRateLimitResponse(rateLimitConfig.getApikeyPerSec(), 0, 1);
            }

            // 3. API Key별 일별 제한 확인 (24시간에 걸쳐 연속 리필 — 자정 리셋 아님)
            double dailyRefillPerSec = rateLimitConfig.getApikeyPerDay() / 86400.0;
            long apiKeyDayRemaining = consumeToken(
                    "gateway:ratelimit:bucket:apikey:day:" + apiKeyIdStr,
                    rateLimitConfig.getApikeyPerDay(),
                    dailyRefillPerSec);
            if (apiKeyDayRemaining < 0) {
                log.warn("[RateLimitFilter] API Key 일별 제한 초과 — prefix: {}", apiKeyPrefix);
                return buildRateLimitResponse(rateLimitConfig.getApikeyPerDay(), 0, 86400);
            }
        }

        return next.handle(request);
    }

    // 토큰 버킷 소비 — 반환값: 성공 시 남은 토큰 수(0 이상), 거부 시 -1
    private long consumeToken(String key, double capacity, double refillPerSec) {
        try {
            double now = Instant.now().toEpochMilli() / 1000.0;
            Long remaining = redisTemplate.execute(
                    SCRIPT,
                    List.of(key),
                    String.valueOf(capacity),
                    String.valueOf(refillPerSec),
                    String.valueOf(now)
            );
            return remaining == null ? -1 : remaining;
        } catch (Exception e) {
            // Redis 장애 시 관용적 정책 → 통과 (서비스 중단 방지)
            log.error("[RateLimitFilter] Redis 오류 — Rate Limit 스킵", e);
            return Long.MAX_VALUE;
        }
    }

    private ServerResponse buildRateLimitResponse(double limit, int remaining, int resetSeconds) {
        long resetTime = Instant.now().getEpochSecond() + resetSeconds;
        return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("X-RateLimit-Limit", String.valueOf((long) limit))
                .header("X-RateLimit-Remaining", String.valueOf(remaining))
                .header("X-RateLimit-Reset", String.valueOf(resetTime))
                .header("Retry-After", String.valueOf(resetSeconds))
                .build();
    }

    private String getClientIp(ServerRequest request) {
        // X-Forwarded-For 헤더 우선 (로드밸런서 뒤에 있을 경우)
        String forwarded = request.headers().firstHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim().replace(":", "_");
        }
        String ip = request.remoteAddress()
                .map(addr -> addr.getAddress().getHostAddress())
                .orElse("unknown");
        // IPv6 콜론을 언더스코어로 변환 (Redis 키에 콜론 포함 시 파싱 오류)
        return ip.replace(":", "_");
    }
}
