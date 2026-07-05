package com.haenaryn.gateway.auth;

import com.haenaryn.gateway.domain.route.AuthPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;
import java.util.Map;

import static com.haenaryn.gateway.support.ServerRequestTestSupport.of;
import static com.haenaryn.gateway.support.ServerRequestTestSupport.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthFilterTest {

    private ApiKeyAuthProvider apiKeyAuthProvider;
    private JwtAuthProvider jwtAuthProvider;
    private AuthFilter authFilter;

    @BeforeEach
    void setUp() {
        apiKeyAuthProvider = mock(ApiKeyAuthProvider.class);
        jwtAuthProvider = mock(JwtAuthProvider.class);
        authFilter = new AuthFilter(apiKeyAuthProvider, jwtAuthProvider);
    }

    @SuppressWarnings("unchecked")
    private HandlerFunction<ServerResponse> okHandler() throws Exception {
        HandlerFunction<ServerResponse> next = mock(HandlerFunction.class);
        when(next.handle(any())).thenReturn(ServerResponse.ok().build());
        return next;
    }

    @Test
    @DisplayName("PUBLIC 정책은 어떤 Provider도 거치지 않고 통과한다")
    void publicPolicySkipsAuthentication() throws Exception {
        ServerRequest req = of(request("GET", "/api/public"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = authFilter.forPolicy(AuthPolicy.PUBLIC).filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
        verifyNoInteractions(apiKeyAuthProvider);
        verifyNoInteractions(jwtAuthProvider);
    }

    @Test
    @DisplayName("API_KEY 정책은 ApiKeyAuthProvider에 위임하고, 성공 시 결과 속성을 요청에 주입한다")
    void apiKeyPolicyDelegatesAndInjectsAttributesOnSuccess() throws Exception {
        when(apiKeyAuthProvider.authenticate(any()))
                .thenReturn(AuthResult.success(Map.of("apiKeyId", 1L, "apiKeyPrefix", "gw_sk_te")));
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = authFilter.forPolicy(AuthPolicy.API_KEY).filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
        assertThat(req.attributes().get("apiKeyId")).isEqualTo(1L);
        assertThat(req.attributes().get("apiKeyPrefix")).isEqualTo("gw_sk_te");
        verifyNoInteractions(jwtAuthProvider);
    }

    @Test
    @DisplayName("API_KEY 정책에서 ApiKeyAuthProvider가 실패하면 해당 오류 상태를 반환하고 다운스트림으로 전달하지 않는다")
    void apiKeyPolicyReturnsErrorStatusOnFailure() throws Exception {
        when(apiKeyAuthProvider.authenticate(any()))
                .thenReturn(AuthResult.failure(HttpStatus.UNAUTHORIZED));
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = authFilter.forPolicy(AuthPolicy.API_KEY).filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
        verify(next, never()).handle(any());
    }

    @Test
    @DisplayName("JWT 정책은 JwtAuthProvider에 위임하고, 성공 시 결과 속성을 요청에 주입한다")
    void jwtPolicyDelegatesAndInjectsAttributesOnSuccess() throws Exception {
        when(jwtAuthProvider.authenticate(any()))
                .thenReturn(AuthResult.success(Map.of("jwtSub", "user-1", "jwtRole", "USER")));
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = authFilter.forPolicy(AuthPolicy.JWT).filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(200);
        assertThat(req.attributes().get("jwtSub")).isEqualTo("user-1");
        assertThat(req.attributes().get("jwtRole")).isEqualTo("USER");
        verifyNoInteractions(apiKeyAuthProvider);
    }

    @Test
    @DisplayName("JWT 정책에서 JwtAuthProvider가 실패하면 해당 오류 상태를 반환하고 다운스트림으로 전달하지 않는다")
    void jwtPolicyReturnsErrorStatusOnFailure() throws Exception {
        when(jwtAuthProvider.authenticate(any()))
                .thenReturn(AuthResult.failure(HttpStatus.UNAUTHORIZED));
        ServerRequest req = of(request("GET", "/api/orders"));
        HandlerFunction<ServerResponse> next = okHandler();

        ServerResponse response = authFilter.forPolicy(AuthPolicy.JWT).filter(req, next);

        assertThat(response.statusCode().value()).isEqualTo(401);
        verify(next, never()).handle(any());
    }

    @Test
    @DisplayName("/fallback, /actuator, /error 경로는 정책과 무관하게 인증 없이 통과한다")
    void skipsInfraPathsRegardlessOfPolicy() throws Exception {
        for (String path : List.of("/fallback", "/actuator/health", "/error")) {
            for (AuthPolicy policy : AuthPolicy.values()) {
                ServerRequest req = of(request("GET", path));
                HandlerFunction<ServerResponse> next = okHandler();

                ServerResponse response = authFilter.forPolicy(policy).filter(req, next);

                assertThat(response.statusCode().value()).isEqualTo(200);
            }
        }
        verifyNoInteractions(apiKeyAuthProvider);
        verifyNoInteractions(jwtAuthProvider);
    }
}
