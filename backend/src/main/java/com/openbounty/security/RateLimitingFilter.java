package com.openbounty.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openbounty.config.RateLimitProperties;
import com.openbounty.dto.response.ErrorResponse;
import com.openbounty.security.RateLimitingService.RateLimitTier;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Servlet filter enforcing token-bucket rate limiting on authentication, proposal submission,
 * and general API routes, returning RFC 7807 429 Too Many Requests responses on depletion.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitingFilter extends OncePerRequestFilter {

    public static final String RATE_LIMIT_REMAINING_HEADER = "X-RateLimit-Remaining";
    public static final String RETRY_AFTER_HEADER = "Retry-After";
    private static final Pattern PROPOSAL_SUBMIT_PATTERN = Pattern.compile("^/api/bounties/[^/]+/proposals/?$");

    private final RateLimitProperties properties;
    private final RateLimitingService rateLimitingService;
    private final ObjectMapper objectMapper;

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        if (!properties.isEnabled()) {
            return true;
        }
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        RateLimitTier tier = resolveTier(request.getMethod(), uri);
        String clientIp = extractClientIp(request);

        ConsumptionProbe probe = rateLimitingService.tryConsume(clientIp, tier);
        response.setHeader(RATE_LIMIT_REMAINING_HEADER, String.valueOf(probe.getRemainingTokens()));

        if (probe.isConsumed()) {
            filterChain.doFilter(request, response);
            return;
        }

        long retryAfterSeconds = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1L);
        response.setHeader(RETRY_AFTER_HEADER, String.valueOf(retryAfterSeconds));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        log.warn("Rate limit exceeded for IP '{}' on {} {} (tier: {}, retryAfter: {}s)",
                clientIp, request.getMethod(), uri, tier, retryAfterSeconds);

        ErrorResponse errorResponse = ErrorResponse.builder()
                .type("https://api.openbounty.dev/errors/rate-limit-exceeded")
                .title("Too Many Requests")
                .status(HttpStatus.TOO_MANY_REQUESTS.value())
                .detail("Rate limit exceeded for this endpoint. Please retry after " + retryAfterSeconds + " seconds.")
                .instance(uri)
                .timestamp(LocalDateTime.now())
                .build();

        objectMapper.writeValue(response.getOutputStream(), errorResponse);
        response.getOutputStream().flush();
    }

    private RateLimitTier resolveTier(String method, String uri) {
        if (uri.startsWith("/api/auth/")) {
            return RateLimitTier.AUTH;
        }
        if (HttpMethod.POST.matches(method) && PROPOSAL_SUBMIT_PATTERN.matcher(uri).matches()) {
            return RateLimitTier.PROPOSAL;
        }
        return RateLimitTier.GENERAL;
    }

    private String extractClientIp(HttpServletRequest request) {
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !remoteAddr.isBlank()) ? remoteAddr : "unknown";
    }
}
