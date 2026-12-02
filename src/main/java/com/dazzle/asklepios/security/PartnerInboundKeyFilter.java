package com.dazzle.asklepios.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/**
 * Authorizes the partner hospital system's messages to Ask with {@code PARTNER_INBOUND_API_KEY}, sent in the
 * X-Api-Key header. This route is not checked against a bearer token. With no key configured every request is
 * rejected, so the endpoint is closed until a key is set.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PartnerInboundKeyFilter extends OncePerRequestFilter {

    public static final String KEY_HEADER = "X-Api-Key";
    /** Visits the partner sends to Ask. */
    public static final String VISITS_PATH = "/api/patient/integration/partner/visits";
    /** Every POST route this key protects. */
    public static final Set<String> PATHS = Set.of(VISITS_PATH);

    private static final Logger LOG = LoggerFactory.getLogger(PartnerInboundKeyFilter.class);

    private final String key;

    public PartnerInboundKeyFilter(@Value("${application.integration.partner.inbound-api-key:}") String key) {
        this.key = key == null ? "" : key;
        if (this.key.isBlank()) {
            LOG.info("PARTNER_INBOUND_API_KEY is not set; {} reject every request", PATHS);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return !PATHS.contains(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {
        if (!keyMatches(request.getHeader(KEY_HEADER))) {
            LOG.warn("[PARTNER-IN] rejected a message from {}: missing or wrong {}", request.getRemoteAddr(), KEY_HEADER);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"success\":false,\"resultCode\":401,\"message\":\"Missing or wrong X-Api-Key.\"}");
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** Compares hashes so the time taken does not depend on how much of the key is right. */
    private boolean keyMatches(String provided) {
        if (key.isBlank() || provided == null || provided.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(sha256(provided), sha256(key));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
