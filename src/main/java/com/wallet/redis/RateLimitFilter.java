package com.wallet.redis;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;

/**
 * Fixed-window rate limiter in Redis (INCR + EXPIRE), shared across all app
 * instances — an in-memory limiter would multiply the limit by instance count.
 *
 * Fixed window is simple and O(1); the known burst-at-boundary weakness and
 * the sliding-window/token-bucket alternatives are covered in the guide.
 * Fails OPEN on Redis outage: availability over strictness for this concern.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {

    private final StringRedisTemplate redis;

    @Value("${app.rate-limit.requests-per-minute}")
    private int defaultLimit;

    @Value("${app.rate-limit.auth-requests-per-minute}")
    private int authLimit;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith("/api/")) {           // skip actuator/swagger
            chain.doFilter(request, response);
            return;
        }

        boolean isAuth = path.startsWith("/api/v1/auth/");
        int limit = isAuth ? authLimit : defaultLimit;
        // Auth endpoints are keyed by IP (no identity yet); the rest by client IP too —
        // swap to userId post-auth if you need per-user quotas.
        String key = "rate:%s:%s:%d".formatted(isAuth ? "auth" : "api",
                clientIp(request), Instant.now().getEpochSecond() / 60);

        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1) {
                redis.expire(key, Duration.ofMinutes(1));
            }
            if (count != null && count > limit) {
                response.setStatus(429);
                response.setContentType("application/json");
                response.getWriter().write(
                        "{\"success\":false,\"error\":{\"code\":\"GEN_003\",\"message\":\"Rate limit exceeded\"}}");
                return;
            }
        } catch (Exception e) {
            log.warn("Rate limiter unavailable, failing open: {}", e.getMessage());
        }
        chain.doFilter(request, response);
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        return forwarded != null ? forwarded.split(",")[0].trim() : request.getRemoteAddr();
    }
}
