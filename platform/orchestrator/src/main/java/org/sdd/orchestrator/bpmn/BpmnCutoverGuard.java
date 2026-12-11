package org.sdd.orchestrator.bpmn;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.sdd.orchestrator.OrchestratorSettings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Explicit cutover mode only: no new or resumed legacy business routing. Existing data remains readable. */
@Component
@ConditionalOnProperty(name="sdd.bpmn.cutover.enabled",havingValue="true")
public final class BpmnCutoverGuard extends OncePerRequestFilter {
 public BpmnCutoverGuard(OrchestratorSettings settings){
    if(settings.workerEnabled())throw new IllegalStateException("Legacy worker must be disabled in BPMN cutover mode");
 }
 public static boolean blocked(String method,String path){
    if("GET".equals(method)||"HEAD".equals(method)||"OPTIONS".equals(method))return false;
    return path.equals("/v1/runs")||path.startsWith("/v1/runs/")||
        path.equals("/v1/approvals")||path.startsWith("/v1/approvals/")||
        path.startsWith("/v1/workspace/runs/");
 }
 @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
    if(blocked(request.getMethod(),request.getRequestURI())){
        response.setStatus(409);response.setContentType("application/json");response.setHeader("Cache-Control","no-store");
        response.getWriter().write("{\"code\":\"legacy-route-disabled\"}");return;
    }
    chain.doFilter(request,response);
 }
}
