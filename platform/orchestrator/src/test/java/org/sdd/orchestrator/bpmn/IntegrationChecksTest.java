package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntegrationChecksTest {
    private final ObjectMapper json=new ObjectMapper();
    private final LocalJsonClient client=mock(LocalJsonClient.class);
    private final String git="github_pat_"+"a".repeat(36),key="b".repeat(32);
    private final IntegrationChecks checks=new IntegrationChecks(null,client,json,git,key);
    private final ProjectRegistry.Settings target=new ProjectRegistry.Settings("Calculator","calculator","calc",null,
        new KaneoTaskExecutor.Config("team","project","todo","doing","done",Map.of()),
        new BpmnGitHubExecutor.Config("owner/repo",1,"main","a".repeat(40),Set.of("owner"),
            BpmnGitHubExecutor.Acceptance.REVIEW),Map.of(),Map.of());

    @Test void preflightRequiresMatchingPinsAndLiveCliWithoutGenerating()throws Exception{
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var reason=new java.util.concurrent.atomic.AtomicReference<>("login");
        String hash="a".repeat(64),revision="codex-cli-0.170.0-pilot1";
        server.createContext("/",exchange->{
            String path=exchange.getRequestURI().getPath();
            var response=json.createObjectNode();
            if(path.equals("/v1/models")&&exchange.getRequestMethod().equals("GET"))
                response.putArray("data").addObject().put("id","reasoning").put("revision",revision)
                    .put("sha256",hash).put("maxOutputTokens",8192).put("capability","CHAT");
            else if(path.equals("/v1/models/status")&&exchange.getRequestMethod().equals("POST")){
                calls.incrementAndGet();
                response.put("available",reason.get().equals("ready")).put("reason",reason.get());
            }else{exchange.sendResponseHeaders(404,-1);exchange.close();return;}
            var bytes=json.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try{
            var settings=mock(OrchestratorSettings.class);
            when(settings.gatewayEndpoint()).thenReturn("http://127.0.0.1:"+server.getAddress().getPort());
            when(settings.gatewayToken()).thenReturn(key);
            var integration=new IntegrationChecks(settings,client,json,git,key);
            var pin=new BpmnProductService.ModelPin("reasoning",revision,hash);
            var project=new ProjectRegistry.Settings("Calculator","calculator","calc",null,target.kaneo(),target.github(),
                Map.of("qa",pin,"developer",pin),Map.of());
            assertEquals("integration-adapter-login",assertThrows(ApiError.class,()->integration.preflight(project)).code());
            reason.set("ready");
            integration.preflight(project);
            assertEquals(2,calls.get());
            reason.set("arbitrary-provider-text");
            assertEquals("integration-adapter",assertThrows(ApiError.class,()->integration.preflight(project)).code());
            when(settings.maxOutputTokens()).thenReturn(9000);
            assertEquals("project-model-changed",assertThrows(ApiError.class,()->integration.preflight(project)).code());
            assertEquals(3,calls.get());
        }finally{server.stop(0);}
    }
    @Test void boardRotationIsVerifiedDestinationScopedAndEphemeral() throws Exception {
        String next="c".repeat(32);
        var project=json.readTree("{\"id\":\"project\",\"workspaceId\":\"team\",\"archivedAt\":null}");
        project.withArray("columns");
        var board=json.readTree("""
            {"data":{"id":"project","workspaceId":"team","columns":[
             {"slug":"todo","isFinal":false},{"slug":"doing","isFinal":false},{"slug":"done","isFinal":true}]}}
            """);
        when(client.kaneoRead("project","project",next)).thenReturn(project);
        when(client.kaneoBoard("project",1,next)).thenReturn(board);
        var actual=checks.check("kaneo",target,next,IntegrationChecks.fingerprint(key));
        assertEquals(true,actual.get("ok"));
        assertEquals(true,actual.get("temporary"));
        assertFalse(json.writeValueAsString(actual).contains(next));
        assertEquals(next,checks.kaneo("project"));
        assertEquals(key,checks.kaneo("other"));
        assertEquals(key,new IntegrationChecks(null,client,json,git,key).kaneo("project"));
        assertEquals("integration-stale",checks.check("kaneo",target,key,IntegrationChecks.fingerprint(key)).get("error"));
        assertEquals(next,checks.kaneo("project"));
        verify(client).kaneoRead("project","project",next);
        verify(client).kaneoBoard("project",1,next);
        verifyNoMoreInteractions(client);
    }
    @Test void invalidCredentialsCannotReplaceWorkingSecrets(){
        var result=checks.check("github",target,key,IntegrationChecks.fingerprint(git));
        assertEquals("integration-credential",result.get("error"));
        assertEquals("Fine-grained PAT",result.get("family"));
        assertEquals(git,checks.github("owner/repo"));
        assertFalse(result.toString().contains(git));
        assertFalse(result.toString().contains(key));
        assertEquals("BA7816BF8F01",IntegrationChecks.fingerprint("abc"));
    }
    @Test void adapterErrorsAndGithubBodiesAreNotReflected(){
        byte[] raw=("{\"message\":\"Resource not accessible by personal access token\",\"other\":\""+git+"\"}").getBytes(StandardCharsets.UTF_8);
        assertEquals("permission",BpmnGitHubExecutor.forbiddenReason(json,raw));
        assertEquals("403",BpmnGitHubExecutor.forbiddenReason(json,new byte[]{1,2,3}));
        when(client.kaneoRead("project","project",key)).thenThrow(new IllegalStateException(key));
        var result=checks.check("kaneo",target,null,null);
        assertFalse(result.toString().contains(key));
        assertEquals(false,result.get("ok"));
    }
    @Test void reviewerCannotRunIntegrationChecks(){
        var actor=new Access.Identity("analyst","demo",Set.of("read","approve:analyst"));
        var runtime=mock(BpmnProcessRuntime.class,CALLS_REAL_METHODS);
        var error=assertThrows(ApiError.class,()->runtime.integration(actor,"team","postgres",null,0,null,null,null));
        assertEquals(403,error.status().value());
    }
}
