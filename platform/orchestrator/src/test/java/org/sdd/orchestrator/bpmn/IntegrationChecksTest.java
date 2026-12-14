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
