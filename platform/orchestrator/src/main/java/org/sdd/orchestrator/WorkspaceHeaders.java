package org.sdd.orchestrator;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Ограничивает браузерный контур; содержимое документов не исполняется как HTML. */
@Component
public final class WorkspaceHeaders extends OncePerRequestFilter {
    @org.springframework.beans.factory.annotation.Value("${SDD_KEYCLOAK_LOCAL:false}")
    private boolean localKeycloak;

    /** Не кеширует API, запрещает сторонние ресурсы, фреймы и передачу referrer. */
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,
                                               FilterChain chain) throws ServletException,IOException {
        response.setHeader("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; connect-src 'self'" + (localKeycloak ? " http://127.0.0.1:5190" : "") + "; img-src 'self' data:; font-src 'self'; object-src 'none'; frame-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("Referrer-Policy","no-referrer");
        response.setHeader("X-Frame-Options","DENY");
        if(request.getRequestURI().startsWith("/v1/")) response.setHeader("Cache-Control","no-store");
        chain.doFilter(request,response);
    }
}
