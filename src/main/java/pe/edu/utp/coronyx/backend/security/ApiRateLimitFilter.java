package pe.edu.utp.coronyx.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Filtro ligero de Rate Limiting en memoria (ventana fija de 60s) para proteger:
 * - POST /api/v1/auth/login contra fuerza bruta y agotamiento de CPU por BCrypt(12).
 * - POST /api/v1/corovoz/live/** contra consumo abusivo de cuota Gemini / TTS.
 */
@Component
public class ApiRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiRateLimitFilter.class);
    private static final long WINDOW_MS = 60_000L;
    private static final int MAX_BUCKETS = 2_000;

    @Value("${coronyx.security.rate-limit.enabled:true}")
    private boolean enabled;

    @Value("${coronyx.security.rate-limit.login-per-minute:15}")
    private int loginLimitPerMinute;

    @Value("${coronyx.security.rate-limit.corovoz-per-minute:35}")
    private int corovozLimitPerMinute;

    private record WindowCounter(long windowStartMs, AtomicInteger count) {}

    private final Map<String, WindowCounter> buckets = new ConcurrentHashMap<>();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!enabled || !"POST".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }

        String uri = request.getRequestURI();
        int limit = 0;
        String scope = null;

        if ("/api/v1/auth/login".equals(uri) || "/auth/login".equals(uri)) {
            limit = loginLimitPerMinute;
            scope = "login";
        } else if (uri != null && uri.startsWith("/api/v1/corovoz/live/")) {
            limit = corovozLimitPerMinute;
            scope = "corovoz";
        }

        if (scope == null || limit <= 0) {
            chain.doFilter(request, response);
            return;
        }

        String clientKey = scope + ":" + resolveClientIp(request);
        long now = System.currentTimeMillis();

        if (buckets.size() > MAX_BUCKETS) {
            buckets.entrySet().removeIf(e -> now - e.getValue().windowStartMs() >= WINDOW_MS);
        }

        if ("login".equals(scope)) {
            // Para /auth/login bloqueamos por intentos FALLIDOS (evita falsos bloqueos en Wi-Fi compartido de clínica)
            WindowCounter existing = buckets.get(clientKey);
            if (existing != null && now - existing.windowStartMs() < WINDOW_MS && existing.count().get() >= limit) {
                writeTooManyRequests(response, clientKey, uri, limit, existing, now);
                return;
            }
            chain.doFilter(request, response);
            if (response.getStatus() == HttpStatus.UNAUTHORIZED.value() || response.getStatus() == HttpStatus.FORBIDDEN.value()) {
                buckets.compute(clientKey, (k, cur) -> {
                    if (cur == null || now - cur.windowStartMs() >= WINDOW_MS) {
                        return new WindowCounter(now, new AtomicInteger(1));
                    }
                    cur.count().incrementAndGet();
                    return cur;
                });
            }
            return;
        }

        WindowCounter counter = buckets.compute(clientKey, (k, existing) -> {
            if (existing == null || now - existing.windowStartMs() >= WINDOW_MS) {
                return new WindowCounter(now, new AtomicInteger(1));
            }
            existing.count().incrementAndGet();
            return existing;
        });

        if (counter.count().get() > limit) {
            writeTooManyRequests(response, clientKey, uri, limit, counter, now);
            return;
        }

        chain.doFilter(request, response);
    }

    private void writeTooManyRequests(HttpServletResponse response, String clientKey, String uri,
                                      int limit, WindowCounter counter, long now) throws IOException {
        long retrySeconds = Math.max(1L, (WINDOW_MS - (now - counter.windowStartMs())) / 1000L);
        log.warn("[RATE-LIMIT] 429 bloqueado para {} en {} ({}/{} req/min)", clientKey, uri, counter.count().get(), limit);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Retry-After", String.valueOf(retrySeconds));
        response.getWriter().write(
                "{\"timestamp\":\"" + Instant.now() + "\","
                        + "\"status\":429,"
                        + "\"error\":\"Too Many Requests\","
                        + "\"message\":\"Demasiadas solicitudes en poco tiempo. Espere " + retrySeconds + " segundos e intente nuevamente.\","
                        + "\"path\":\"" + uri.replace("\"", "") + "\"}"
        );
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
