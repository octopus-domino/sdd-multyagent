package org.sdd.orchestrator;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApprovedInputsTest {
    @Test void workerCannotClaimWithoutCurrentApprovalState() {
        var runtime=mock(AgentRuntime.class);
        var store=mock(ApprovalStore.class);
        var runs=mock(RunStore.class);
        var artifacts=mock(ApprovalArtifacts.class);
        var settings=mock(OrchestratorSettings.class);
        when(settings.scope()).thenReturn("demo");
        when(settings.workerEnabled()).thenReturn(true);
        when(runtime.workflowDigest()).thenReturn("digest");
        var engine=new ApprovalEngine(store,runs,runtime,artifacts,
            new Access.Settings(List.of()),null,null,null,null,null,null);
        var ready=Workflow.afterArtifactApproval(Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"submitter","digest"));
        when(runs.next("demo","digest")).thenReturn(ready);
        assertThrows(ApiError.class,()->engine.requireInputs("demo",ready));
        new WorkflowWorker(settings,runs,runtime,engine).poll();
        verify(runs,never()).replace(anyString(),any(),any());
        verify(runtime,never()).execute(any());
    }

    @Test void firstKnowledgePackageDoesNotInvalidateStoryButEditedRequirementInvalidatesDependents() {
        var story=new ApprovalGraph.Unit("story","STORY","story",0,"a".repeat(64),"b".repeat(64),List.of());
        var req=new ApprovalGraph.Unit("requirements","REQUIREMENTS","requirements",1,"c".repeat(64),"b".repeat(64),List.of("story"));
        var adr=new ApprovalGraph.Unit("architecture","ARCHITECTURE","architecture",2,"d".repeat(64),"b".repeat(64),List.of("requirements"));
        var before=ApprovalGraph.revisions(List.of(story),"policy+workflow",Map.of());
        var after=ApprovalGraph.revisions(List.of(story,req,adr),"policy+workflow",Map.of("requirements","package","architecture","package"));
        assertEquals(before.getFirst().revisionSha256(),after.getFirst().revisionSha256());
        var edited=ApprovalGraph.revisions(List.of(story,req,adr),"policy+workflow",Map.of("requirements","package|human:analyst:3","architecture","package"));
        assertEquals(Set.of("requirements","architecture"),Set.copyOf(ApprovalGraph.affected(after,edited)));
    }
}
