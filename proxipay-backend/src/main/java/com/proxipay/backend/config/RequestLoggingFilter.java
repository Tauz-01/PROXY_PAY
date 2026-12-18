package com.proxipay.backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Lightweight request log for local testing.
 *
 * Logs one line per API call with method, path, status, duration and the
 * presence of auth headers. Never logs bearer tokens, terminal keys, request
 * bodies or passwords.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        long startedAt = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - startedAt) / 1_000_000L;
            String query = request.getQueryString();
            String path = request.getRequestURI() + (query == null ? "" : "?" + query);
            String auth = request.getHeader("Authorization") != null ? "jwt" : "-";
            String terminalId = request.getHeader("X-Terminal-Id");
            if (terminalId == null) {
                terminalId = "-";
            }
            log.info("HTTP {} {} -> {} ({} ms) auth={} terminal={} ip={}",
                    request.getMethod(),
                    path,
                    response.getStatus(),
                    durationMs,
                    auth,
                    terminalId,
                    request.getRemoteAddr());
        }
    }
}
