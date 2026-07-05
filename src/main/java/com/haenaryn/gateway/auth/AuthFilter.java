package com.haenaryn.gateway.auth;

import com.haenaryn.gateway.domain.route.AuthPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * 인증 진입점. 라우팅의 {@link AuthPolicy}에 따라 실행할 {@link AuthProvider}를 결정한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthFilter {

    private static final String[] SKIP_PREFIXES = {"/fallback", "/actuator", "/error"};

    private final ApiKeyAuthProvider apiKeyAuthProvider;
    private final JwtAuthProvider jwtAuthProvider;

    public HandlerFilterFunction<ServerResponse, ServerResponse> forPolicy(AuthPolicy policy) {
        return (request, next) -> handle(policy, request, next);
    }

    private ServerResponse handle(AuthPolicy policy, ServerRequest request, HandlerFunction<ServerResponse> next)
            throws Exception {

        if (isSkipPath(request)) {
            return next.handle(request);
        }

        AuthProvider provider = switch (policy) {
            case PUBLIC -> null;
            case API_KEY -> apiKeyAuthProvider;
            case JWT -> jwtAuthProvider;
        };

        if (provider == null) {
            return next.handle(request);
        }

        AuthResult result = provider.authenticate(request);
        if (!result.isAuthenticated()) {
            return ServerResponse.status(result.getErrorStatus()).build();
        }

        if (result.getAttributes() != null) {
            result.getAttributes().forEach((key, value) -> request.attributes().put(key, value));
        }

        return next.handle(request);
    }

    private boolean isSkipPath(ServerRequest request) {
        String path = request.path();
        for (String prefix : SKIP_PREFIXES) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
