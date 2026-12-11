package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnProductEvidenceTest {
    private final BpmnProductEvidence evidence=new BpmnProductEvidence(new ObjectMapper());
    private static Work work(String operation,String type,String artifact,String role,Map<String,Object> inputs,Map<String,Object> output,Map<String,String> dependencies){
        var meta=Map.<String,Object>of("artifactType",type,"artifactSha256",Workflow.hash(artifact),"role",role,"dependencies",dependencies);
        return new Work(UUID.randomUUID().toString(),"step",operation,"SERVICE",role,"COMPLETE",inputs,"hash",
            BpmnProductRuntimeSupport.storedResult(output,meta),role+"-reviewer");
    }
    private static void produce(List<Work> history,String type,String content,Map<String,String> deps){
        history.add(work("agent.execute",type,content,"analyst",Map.of(),Map.of("artifact",content),deps));
        history.add(work("artifact.validate",type,content,"",Map.of("artifact",content),Map.of("verdict","PASS"),deps));
        for(String role:BpmnProductEvidence.requiredRoles(type))history.add(work("human.decide",type,content,role,Map.of("artifact",content),Map.of("decision","APPROVE"),deps));
        history.add(work("artifact.accept",type,content,"",Map.of("artifact",content),Map.of("artifactRevision",content),deps));
    }
    @Test void changedRequirementsInvalidateAcceptedPlan(){
        List<Work> history=new ArrayList<>();
        produce(history,"requirements","requirements-v1",Map.of());
        produce(history,"implementation-plan","plan-v1",Map.of("requirements",Workflow.hash("requirements-v1")));
        assertDoesNotThrow(()->evidence.requireAccepted(history,"implementation-plan","plan-v1"));
        history.add(work("agent.rework","requirements","requirements-v2","analyst",Map.of(),Map.of("artifact","requirements-v2"),Map.of()));
        assertThrows(ApiError.class,()->evidence.requireAccepted(history,"implementation-plan","plan-v1"));
    }
    @Test void identicalContentInNewRevisionDoesNotReuseApprovalsOrDependencyPins(){
        List<Work> history=new ArrayList<>();
        produce(history,"requirements","requirements-v1",Map.of());
        produce(history,"implementation-plan","plan-v1",Map.of("requirements",Workflow.hash("requirements-v1")));
        assertDoesNotThrow(()->evidence.requireAccepted(history,"implementation-plan","plan-v1"));
        history.add(work("agent.rework","requirements","requirements-v1","analyst",Map.of(),Map.of("artifact","requirements-v1"),Map.of()));
        assertThrows(ApiError.class,()->evidence.requireAccepted(history,"requirements","requirements-v1"));
        produce(history,"requirements","requirements-v1",Map.of());
        assertDoesNotThrow(()->evidence.requireAccepted(history,"requirements","requirements-v1"));
        assertThrows(ApiError.class,()->evidence.requireAccepted(history,"implementation-plan","plan-v1"));
        produce(history,"implementation-plan","plan-v1",Map.of("requirements",Workflow.hash("requirements-v1")));
        assertDoesNotThrow(()->evidence.requireAccepted(history,"implementation-plan","plan-v1"));
    }
    @Test void newerFailedReceiptAndMissingProductOwnerCannotBeBypassed(){
        List<Work> history=new ArrayList<>();
        produce(history,"requirements","requirements-v1",Map.of());
        assertDoesNotThrow(()->evidence.requireAccepted(history,"requirements","requirements-v1"));
        history.removeIf(w->w.operation().equals("human.decide")&&w.actor().equals("product-reviewer"));
        assertThrows(ApiError.class,()->evidence.requireAccepted(history,"requirements","requirements-v1"));
        history.add(work("artifact.validate","requirements","requirements-v1","",Map.of("artifact","requirements-v1"),Map.of("verdict","FAIL"),Map.of()));
        assertThrows(ApiError.class,()->evidence.approved(history,"requirements","requirements-v1"));
    }
}
