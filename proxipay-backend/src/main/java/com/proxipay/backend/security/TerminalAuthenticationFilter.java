package com.proxipay.backend.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proxipay.backend.dto.TerminalPaymentResponse;
import com.proxipay.backend.entity.Terminal;
import com.proxipay.backend.service.TerminalService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Authenticates ESP32 requests using X-Terminal-Id and X-Terminal-Key.
 * Only /api/terminal/** is handled; management APIs under /api/terminals/**
 * continue to use the user's JWT.
 */
@Component
public class TerminalAuthenticationFilter extends OncePerRequestFilter {

    public static final String TERMINAL_ID_HEADER = "X-Terminal-Id";
    public static final String TERMINAL_KEY_HEADER = "X-Terminal-Key";

    private final TerminalService terminalService;
    private final ObjectMapper objectMapper;

    public TerminalAuthenticationFilter(TerminalService terminalService, ObjectMapper objectMapper) {
        this.terminalService = terminalService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/api/terminal/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String terminalId = request.getHeader(TERMINAL_ID_HEADER);
        String apiKey = request.getHeader(TERMINAL_KEY_HEADER);

        try {
            Terminal terminal = terminalService.authenticate(terminalId, apiKey);
            TerminalPrincipal principal = new TerminalPrincipal(
                    terminal.getId(),
                    terminal.getTerminalId(),
                    terminal.getName()
            );
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            principal,
                            null,
                            List.of(new SimpleGrantedAuthority("ROLE_TERMINAL"))
                    );
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            filterChain.doFilter(request, response);
        } catch (TerminalAuthenticationException ex) {
            SecurityContextHolder.clearContext();
            writeUnauthorized(response, safeTerminalId(terminalId), ex.getReason(), ex.getMessage());
        }
    }

    private void writeUnauthorized(
            HttpServletResponse response,
            String terminalId,
            String reason,
            String message
    ) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(
                response.getWriter(),
                TerminalPaymentResponse.unauthorized(terminalId, reason, message)
        );
    }

    private String safeTerminalId(String terminalId) {
        if (!StringUtils.hasText(terminalId)) {
            return null;
        }
        return terminalId.length() <= 40 ? terminalId : terminalId.substring(0, 40);
    }
}
