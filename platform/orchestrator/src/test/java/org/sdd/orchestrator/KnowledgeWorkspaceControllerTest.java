package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.LocalJsonClient;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeWorkspaceControllerTest {
    @Test void readerCannotReadDraftOrWriteOrActivate() {
        Access access=mock(Access.class);
        LocalJsonClient client=mock(LocalJsonClient.class);
        OrchestratorSettings settings=mock(OrchestratorSettings.class);
        when(settings.scope()).thenReturn("demo");
        when(access.authenticate(any(HttpServletRequest.class))).thenReturn(new Access.Identity("reader","demo",Set.of("read")));
        var controller=new KnowledgeWorkspaceController(access,settings,client,new ObjectMapper(),"editor-token","approver-token");
        var request=new MockHttpServletRequest();
        assertThrows(ApiError.class,()->controller.history("CALC-SCOPE",0,request));
        assertThrows(ApiError.class,()->controller.revision("CALC-SCOPE","r-1",request));
        assertThrows(ApiError.class,()->controller.create("CALC-SCOPE",request));
        assertThrows(ApiError.class,()->controller.activate("CALC-SCOPE",request));
        assertThrows(ApiError.class,()->controller.revoke("CALC-SCOPE",request));
        verifyNoInteractions(client);
    }

    @Test void editorUsesOnlyEditorCredentialAndCannotActivate() {
        Access access=mock(Access.class);
        LocalJsonClient client=mock(LocalJsonClient.class);
        OrchestratorSettings settings=mock(OrchestratorSettings.class);
        ObjectMapper mapper=new ObjectMapper();
        String editor="e".repeat(64), approver="a".repeat(64);
        when(settings.scope()).thenReturn("demo");when(settings.knowledgeEndpoint()).thenReturn("http://127.0.0.1:8087");
        when(access.authenticate(any(HttpServletRequest.class))).thenReturn(new Access.Identity("operator","demo",Set.of("read","knowledge:write")));
        var controller=new KnowledgeWorkspaceController(access,settings,client,mapper,editor,approver);
        var request=new MockHttpServletRequest();
        controller.history("CALC-SCOPE",0,request);
        verify(client).knowledge("http://127.0.0.1:8087","/v1/documents/CALC-SCOPE/history?offset=0",null,editor);
        assertThrows(ApiError.class,()->controller.activate("CALC-SCOPE",request));
        verifyNoMoreInteractions(client);
    }
}
