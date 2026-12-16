package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.orchestrator.OrchestratorSettings;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class ModelEndpointTest {
    @Test void evaluateTheRequestedTeamRunAndHistoricalVersion()throws Exception{
        var access=mock(Access.class);
        var settings=mock(OrchestratorSettings.class);
        var teams=mock(KaneoTeamDirectory.class);
        var runtime=mock(BpmnProcessRuntime.class);
        var actor=new Access.Identity("read-only","demo",Set.of("read"));
        var json=new ObjectMapper();
        var run=UUID.randomUUID();
        when(settings.scope()).thenReturn("demo");
        when(access.authenticate(any())).thenReturn(actor);
        var node=new ProductGraph.Node("note:X","X","Rule","TABLE","Model",ProductModelTest.TABLE,
            List.of(),"",false,"hash",3);
        var frame=new ProductGraphStore.Frame("head",3,List.of(),List.of(node),Map.of(),List.of(),UUID.randomUUID());
        when(runtime.graph(actor,"team",run,3,null)).thenReturn(frame);
        var mvc=MockMvcBuilders.standaloneSetup(new BpmnRuntimeController(access,settings,teams,runtime,json,null)).build();
        var response=mvc.perform(post("/v1/bpmn/teams/team/runtime/instances/"+run+"/product-graph/evaluate")
            .contentType("application/json").content("""
                {"version":3,"head":"head","key":"note:X","language":"java","input":["yes"]}
                """)).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var result=json.readTree(response.getContentAsByteArray());
        assertEquals("E01",result.path("output").asText());
        assertEquals(2,result.path("files").size());
        var generated=mvc.perform(post("/v1/bpmn/teams/team/runtime/instances/"+run+"/product-graph/generate")
            .contentType("application/json").content("{\"version\":3,\"head\":\"head\"}")).andReturn().getResponse();
        assertEquals(200,generated.getStatus());
        assertEquals("head",json.readTree(generated.getContentAsByteArray()).path("head").asText());
        verify(teams,times(2)).require(actor,"team",false);
        verify(runtime,times(2)).graph(actor,"team",run,3,null);
        verifyNoMoreInteractions(runtime);
    }
}
