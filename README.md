# API Gateway

Spring Cloud Gateway 기반으로 만든 개인 토이 프로젝트입니다. 인증/인가, Rate
Limiting, 동적 라우팅, 서킷브레이커/재시도, CORS, 로깅, 관측성(Observability)을
게이트웨이 레벨에서 통합 처리해 다운스트림 서비스가 이런 공통 관심사를 중복
구현하지 않도록 하는 것이 목표입니다.

기능을 갖추는 것보다 **동시성 상황에서 정합성을 지키면서 성능을 낼 수 있는가**,
**일부 컴포넌트가 장애가 나도 전체 서비스가 죽지 않는가**에 가장 많은 시간을
썼습니다. 운영 환경은 GCP + Valkey(Redis 호환) Cluster를 가정하며, 로컬
`docker-compose` 환경도 Redis Cluster 모드와 CROSSSLOT 제약까지 동일하게
재현해 "로컬은 되는데 운영은 안 되는" 괴리를 없앴습니다.

> 상세한 내부 동작(필터 체인 순서, 캐시 갱신 메커니즘 등)은 [ARCHITECTURE.md](./ARCHITECTURE.md)에 정리되어 있습니다.

## 성능 · 안정성 설계 하이라이트

**Rate Limiting — 동시성 하에서의 정확성**
여러 인스턴스가 동시에 같은 키에 요청해도 토큰버킷 수치가 꼬이지 않도록,
리필/소비 로직 전체를 Redis Lua 스크립트로 원자 처리했습니다(IP/sec → API
Key/sec → API Key/day 3단계). 단일 Redis가 아닌 **Cluster 모드**를 전제로,
여러 키에 걸친 연산이 CROSSSLOT 오류 없이 동작하도록 키 설계 단계부터
고려했습니다.

**무중단 라우팅 갱신 — 부분 반영 차단**
라우팅 설정 변경을 재배포 없이 반영하되, `AtomicReference` 기반 원자적
스왑으로 요청이 항상 완전한 이전/이후 버전의 라우터만 보도록 설계했습니다.
갱신 도중 일부만 반영된 라우터를 보는 race condition을 원천 차단합니다.

**서킷브레이커 + 재시도 충돌 — 근본 원인 제거**
두 기능을 동시에 적용하면 재시도가 서킷브레이커의 실패율 카운트를 왜곡시켜
정상 상태에서도 회로가 열리는 문제를 발견했습니다. 필터 실행 순서 교정만으로는
재발을 막을 수 없어, DB 스키마 레벨(CHECK 제약)에서 두 설정의 동시 지정 자체를
차단해 잘못된 라우팅 설정이 애초에 들어올 수 없도록 했습니다.

**장애 허용 — 명시적 트레이드오프**
Redis 장애 시에는 엄격한 제한보다 가용성을 우선해 요청을 통과시키는
fail-open 정책을 명시적으로 선택했습니다. 리버스 프록시 재시도 시 요청
Body를 다시 읽을 수 없는 문제도 재현·수정했습니다.

**처리량 — Virtual Thread**
I/O 바운드가 대부분인 게이트웨이 워크로드 특성에 맞춰 Virtual Thread를
활성화해 스레드 풀 고갈 없이 높은 동시 요청을 처리하도록 구성했습니다.

## 주요 기능

- **동적 라우팅**: DB(PostgreSQL)를 단일 진실 소스로 두고, 부팅 시 1회 + 30초
  주기 + Redis Pub/Sub 이벤트 수신 시 즉시 라우터를 재구성
- **Rate Limiting**: Redis Lua 스크립트 기반 원자적 토큰버킷 3단계
- **서킷브레이커 / 재시도**: Resilience4j 기반, 라우팅 설정으로 상호 배타 적용.
  GET + 5xx 응답에 한해 재시도
- **다중 인증 정책**: 라우팅별로 `PUBLIC` / `API_KEY` / `JWT` 정책을 선택 적용
  - API Key: SHA-256 해시 대조, IP 화이트리스트, 만료/폐기 체크, path+method
    스코프 검증
  - JWT: JWKS 기반 ES256 서명 검증, `kid` 로테이션 무중단 대응, JTI 블랙리스트
- **보안**: 내부 전용 헤더(`X-User-*`, `X-Internal-Token`) 위조 시도 탐지·차단,
  CORS 패턴 매칭
- **관측성**: Actuator + Micrometer/Prometheus 메트릭, OpenTelemetry → Jaeger
  분산 트레이싱, 요청 단위 구조화 로깅(민감정보 마스킹)
- **테스트**: Testcontainers(PostgreSQL/Redis) + WireMock으로 실제에 가까운
  통합 테스트, JaCoCo 라인 커버리지 80% 미달 시 빌드 실패

## 기술 스택

| 영역 | 사용 기술 |
|---|---|
| 런타임 | Java 25, Spring Boot 4.0.7, Spring Cloud 2025.1.2 |
| 게이트웨이 | Spring Cloud Gateway (Servlet 기반 WebMVC) + Virtual Thread |
| DB / 마이그레이션 | PostgreSQL 16, Spring JDBC, Flyway |
| 캐시 | Caffeine(로컬), Redis Cluster(분산 — Rate Limit/JWT 블랙리스트/캐시 무효화 Pub-Sub) |
| 장애 대응 | Resilience4j (CircuitBreaker) |
| 인증 | Nimbus JOSE + JWT (RFC 7517/7519, JWKS, ES256) |
| 관측성 | Actuator, Micrometer-Prometheus, OpenTelemetry, Jaeger |
| 테스트 | JUnit5, Testcontainers, WireMock, Awaitility, JaCoCo |

## 아키텍처

```
Client
  │
  ▼
[LoggingFilter]        요청/응답 전체 로깅 (MDC, duration)
[SecurityHeaderFilter]  내부 헤더 위조 탐지
[MetricsFilter]         라우팅별 처리시간 측정
[AuthFilter]            PUBLIC / API_KEY / JWT 분기 인증
[ApiKeyScopeFilter]     (API_KEY 정책) path+method 화이트리스트
[RateLimitFilter]       토큰버킷 3단계 (IP → APIKey/sec → APIKey/day)
[CircuitBreaker | Retry]  라우팅 설정에 따라 배타적으로 적용
  │
  ▼
Downstream Service
```

라우팅/APIKey 설정 변경은 `DB 조회 → Caffeine 캐시 갱신 → RouterFunction 재조립
→ AtomicReference 원자적 스왑` 순서로 무중단 반영됩니다.

자세한 설계 배경과 트레이드오프는 [ARCHITECTURE.md](./ARCHITECTURE.md) 참고.

## 로컬 실행

```bash
# 1. 인프라 기동 (PostgreSQL, Redis Cluster, MockServer, Prometheus, Grafana, Jaeger)
docker compose up -d

# 2. 애플리케이션 실행
./gradlew bootRun
```

기동 후 확인할 수 있는 엔드포인트:

| 서비스 | URL |
|---|---|
| API Gateway | http://localhost:8080 |
| Actuator Health | http://localhost:8080/actuator/health |
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (admin / admin) |
| Jaeger UI | http://localhost:16686 |

Redis Cluster 페일오버(마스터 장애 시 레플리카 승격 등)를 직접 검증하고 싶다면
별도의 마스터3+레플리카3 구성을 사용합니다.

```bash
docker compose -f docker-compose.redis-cluster-ha.yml up -d
```

## 주요 설정 (환경변수)

| 변수 | 기본값 | 설명 |
|---|---|---|
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | localhost:5432/gateway | PostgreSQL 접속 정보 |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | localhost:6379 | Redis Cluster 노드 정보 |
| `RATE_LIMIT_IP_SEC` | 5 | IP당 초당 요청 제한 |
| `RATE_LIMIT_APIKEY_SEC` / `RATE_LIMIT_APIKEY_DAY` | 100 / 10000 | API Key당 초당/일당 요청 제한 |
| `JWT_JWKS_URI` | localhost:9000/.well-known/jwks.json | 인증 서버 JWKS 엔드포인트 |
| `JWT_JWKS_REFRESH_SEC` | 3600 | JWKS 공개키 갱신 주기(초) |
| `CORS_ALLOWED_ORIGINS` | localhost:3000 | 허용 오리진(패턴 매칭) |

전체 설정은 `src/main/resources/application.yml` 참고.

## 데이터 모델

Flyway 마이그레이션(V1~V6)으로 관리되며, PostgreSQL이 라우팅/API Key 설정의
단일 진실 소스(SoT)입니다.

- **routes**: 다운스트림 URI, 우선순위, 인증 정책(`PUBLIC`/`API_KEY`/`JWT`),
  재시도/서킷브레이커 설정(JSONB, **동시 설정 불가**를 DB 제약으로 강제)
- **api_keys**: 키 해시(SHA-256, 평문 미저장), 키 타입(`EXTERNAL`/`INTERNAL`),
  IP 화이트리스트, 요율 한도, 만료/폐기 정보
- **api_key_scopes**: API Key별 허용 path 패턴 + 허용 메서드

## 테스트

```bash
./gradlew test              # 단위 + 통합 테스트
./gradlew jacocoTestReport  # 커버리지 리포트 생성 (build/reports/jacoco)
```

Testcontainers로 실제 PostgreSQL/Redis를, WireMock으로 다운스트림 서비스를
띄워 통합 테스트를 수행합니다. 라인 커버리지 80% 미만이면 `./gradlew check`가
실패하도록 게이트를 걸어뒀습니다.

## 프로젝트 구조

```
src/main/java/com/haenaryn/gateway
├── auth        # 인증 정책 / Provider (API Key, JWT)
├── cache       # Caffeine 기반 라우트/키/스코프 캐시
├── config      # Gateway, Redis, JWT, Resilience4j, Metrics, CORS 설정
├── controller  # 서킷브레이커 Fallback
├── domain      # 라우팅 / API Key 도메인 모델
├── filter      # 요청 처리 필터 체인
├── pubsub      # Redis Pub/Sub 기반 캐시 무효화
└── service     # 라우터 재구성, 비즈니스 로직
```

## 향후 계획

- 라우팅/API Key를 관리하는 Admin API (현재는 DB 직접 조작)
- CI/CD 파이프라인 및 컨테이너 배포 자동화
