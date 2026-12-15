package org.sdd.orchestrator.bpmn;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.common.ApiError;

class CoreBoundariesTest {
    @Test void dispatchRejectsReadOnlyIdentityBeforeClaimOrExternalCall() {
        var store = mock(RunStore.class);
        var transitions = mock(RunTransitions.class);
        var executions = mock(RunExecutionFactory.class);
        var service = new RunDispatch(store, transitions, executions, null, null, null, new ObjectMapper());
        var reader = new Access.Identity("reader", "scope", Set.of("process:read"));
        assertThrows(ApiError.class, () -> service.dispatch(reader, "team", UUID.randomUUID(), "task", "hash"));
        verifyNoInteractions(store, transitions, executions);
    }

    @Test void repositoryIdentityMustMatchBeforeResolvingAnyBranch() {
        var config = new BpmnGitHubExecutor.Config("team/product", 1, "main", "a".repeat(40),
            Set.of("peer"), BpmnGitHubExecutor.Acceptance.REVIEW);
        var calls = new ArrayList<String>();
        GitHubRequests requests = (method, path, body, optional) -> {
            calls.add(method + path);
            return new ObjectMapper().createObjectNode().put("id", 2).put("full_name", "team/product")
                .put("private", true).put("archived", false);
        };
        assertThrows(ApiError.class, () -> new GitHubRepository(config, requests).verifyRepository());
        assertEquals(List.of("GET"), calls);
    }

    @Test void resultDoesNotRetainMutableHandlerState() {
        var output = new HashMap<String,Object>();
        output.put("verdict", "WAITING");
        var result = ProductData.result(output);
        output.put("verdict", "READY");
        assertEquals("WAITING", result.outputs().get("verdict"));
        assertThrows(UnsupportedOperationException.class, () -> result.outputs().clear());
    }

    @Test void contextPinRejectsAnotherStory() {
        var client = mock(org.sdd.common.LocalJsonClient.class);
        var settings = mock(org.sdd.orchestrator.OrchestratorSettings.class);
        var knowledge = new AgentKnowledge(settings, client, new ObjectMapper());
        var id = UUID.randomUUID();
        var row = new ObjectMapper().createObjectNode().put("id", id.toString()).put("storyId", "another");
        row.putArray("items").addObject().put("content", "standard").put("revision", "1")
            .put("documentId", "doc").put("approvalRef", "ref").put("sha256", "a".repeat(64));
        when(client.pinContext(any(), any(), any(), anyInt(), eq(id))).thenReturn(row);
        assertEquals(id, knowledge.pin("another", "service", "query", id).id());
        assertThrows(ApiError.class, () -> knowledge.pin("expected", "service", "query", id));
    }
}
