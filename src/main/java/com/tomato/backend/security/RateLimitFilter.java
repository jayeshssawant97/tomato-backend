package com.tomato.backend.security;

import com.tomato.backend.exception.ErrorResponse;
import com.tomato.backend.security.RateLimiter.Limit;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

// Runs after JwtAuthFilter, so it knows who is calling. Not a @Component, for the same reason.
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter limiter;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimiter limiter, ObjectMapper objectMapper) {
        this.limiter = limiter;
        this.objectMapper = objectMapper;
    }

    // Payment events prove themselves with a signature, and losing one would cost money
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        return !path.startsWith("/api/") || path.equals("/api/payments/webhook");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getServletPath();
        Limit limit = path.equals("/api/auth/login") || path.equals("/api/auth/register") ? Limit.AUTH
                : path.startsWith("/api/support/") ? Limit.SUPPORT : Limit.API;

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        String who = limit != Limit.AUTH && authentication != null
                && authentication.getPrincipal() instanceof AuthUser user
                ? user.id().toString() : request.getRemoteAddr();

        if (limiter.allow(limit, who)) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(429);
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(60 - System.currentTimeMillis() / 1000 % 60));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(
                ErrorResponse.of("RATE_LIMITED", "Too many requests. Please wait a moment.")));
    }
}
