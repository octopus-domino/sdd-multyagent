package org.sdd.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/** Журнал обращений: идентичность, шаблон операции, код HTTP, длительность.
 * Не записывает исходный URL, параметры, токены и содержимое документов. */
public final class RequestAudit extends OncePerRequestFilter {
    /** Журнал безопасных метаданных. */
    private static final Logger LOG = LoggerFactory.getLogger(RequestAudit.class);

    /** Записывает факт вызова API, включая отклонённые обращения. */
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                               FilterChain chain) throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        request.setAttribute("sdd.auditId", id);
        long started = System.nanoTime();
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            Object value = request.getAttribute("sdd.identity");
            String principal = value instanceof Access.Identity identity ? identity.id() : "unauthenticated";
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            // Шаблон маршрута определяется сервером; сырой URI не включается в журнал.
            String operation = pattern == null ? "unmatched" : pattern.toString();
            LOG.info("api id={} actor={} operation={} status={} completed={} durationMs={}",
                    id, principal, operation, response.getStatus(), completed,
                    (System.nanoTime() - started) / 1_000_000);
        }
    }
}
