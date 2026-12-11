package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnPeerReviewTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
    private final String base="{\"schemaVersion\":\"1.0\",\"stepId\":\"requirements\",\"title\":\"Calculator\",\"summary\":\"Scope\",\"nodes\":[{\"id\":\"REQ_SUM\",\"kind\":\"REQUIREMENT\",\"title\":\"Sum\",\"statement\":\"Add numbers\",\"links\":[]},{\"id\":\"AC_SUM\",\"kind\":\"CRITERION\",\"title\":\"Example\",\"statement\":\"2+3=5\",\"links\":[\"REQ_SUM\"]}],\"files\":{},\"apiChange\":\"NONE\"}";
    private String opinion(String material,String role,List<BpmnPeerReview.Finding> findings){
        return mapper.valueToTree(new BpmnPeerReview.Opinion(BpmnPeerReview.VERSION,Workflow.hash(material),role,"Conclusion",findings)).toString();
    }
    private Work review(String role,String material,String raw){
        return new Work(role+"-task","review-"+role,"agent.review","AGENT",RuntimeAdmission.WORKER,"COMPLETE",
            Map.of("artifact",material),"hash",BpmnProductRuntimeSupport.storedResult(Map.of("opinion",raw),Map.of(
                "artifactType","requirements","artifactSha256",Workflow.hash(material),"role",role,"opinionSha256",Workflow.hash(raw))),RuntimeAdmission.WORKER);
    }
    @Test void exactRevisionAndIndependentRolesRequired(){
        String architect=opinion(base,"architect",List.of(new BpmnPeerReview.Finding("REQ_SUM","MAJOR","Precision ambiguous","Specify precision")));
        String qa=opinion(base,"qa",List.of(new BpmnPeerReview.Finding("AC_SUM","MAJOR","Only integers","Add decimal test")));
        assertEquals("architect",BpmnPeerReview.parse(mapper,architect,base,"architect").role());
        assertThrows(ApiError.class,()->BpmnPeerReview.parse(mapper,architect,base+" ","architect"));
        assertThrows(ApiError.class,()->BpmnPeerReview.parse(mapper,architect,base,"qa"));
        assertThrows(ApiError.class,()->BpmnPeerReview.parse(mapper,architect.replace("REQ_SUM","REQ_MISSING"),base,"architect"));
        var history=List.of(review("architect",base,architect),review("qa",base,qa));
        assertEquals(Set.of("architect","qa"),BpmnPeerReview.requireBoth(mapper,evidence,history,base).keySet());
        assertThrows(ApiError.class,()->BpmnPeerReview.requireBoth(mapper,evidence,history.subList(0,1),base));
        assertThrows(ApiError.class,()->BpmnPeerReview.requireBoth(mapper,evidence,history,base+" "));
    }
    @Test void protectHumanWordingAndEscalateQuestionsInsteadOfAutomaticEditing()throws Exception{
        String a=opinion(base,"architect",List.of(new BpmnPeerReview.Finding("REQ_SUM","MAJOR","Constraint","Clarify")));
        String q=opinion(base,"qa",List.of(new BpmnPeerReview.Finding("AC_SUM","QUESTION","Which scale?","Ask product")));
        var opinions=BpmnPeerReview.requireBoth(mapper,evidence,List.of(review("architect",base,a),review("qa",base,q)),base);
        assertEquals(1,BpmnPeerReview.actionable(mapper,evidence,opinions,base,BpmnArtifactProtection.Locks.empty()).size());
        var lock=new BpmnArtifactProtection.Locks(Map.of(),Map.of("REQ_SUM",mapper.readTree(base).path("nodes").get(0)));
        assertTrue(BpmnPeerReview.actionable(mapper,evidence,opinions,base,lock).isEmpty());
    }
    @Test void boundedIntegrationAndExactNoOp(){
        for(String operation:List.of("agent.execute","agent.rework","agent.integrate","human.review")){
            var work=new Work("x","x",operation,"AGENT",RuntimeAdmission.WORKER,"COMPLETE",Map.of(),"hash",Map.of(),RuntimeAdmission.WORKER);
            assertEquals(Set.of("agent.execute","agent.rework").contains(operation),BpmnPeerReview.mayIntegrate(work,evidence));
        }
        var humanEdit=new Work("x","x","agent.rework","AGENT",RuntimeAdmission.WORKER,"COMPLETE",Map.of(),"hash",
            Map.of("_sdd",Map.of("humanEditApplied",true)),RuntimeAdmission.WORKER);
        assertFalse(BpmnPeerReview.mayIntegrate(humanEdit,evidence));
        String raw=mapper.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",Workflow.hash(base+" "))
            .set("fields",mapper.createObjectNode()).toString();
        // An empty patch is admitted only by the internal team-review capability.
        var patch=mapper.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",Workflow.hash(base+" "));
        patch.putObject("fields");patch.putArray("nodes");patch.putObject("files");
        var remarks=List.of(new BpmnReviewFeedback.Remark("REQ_SUM","Consider clarification"));
        var scope=new BpmnReviewFeedback.Scope(Workflow.hash(base+" "),"team-review","team-review",remarks,false);
        assertEquals(base+" ",BpmnAgentPatch.apply(mapper,base+" ",patch.toString(),scope,BpmnArtifactProtection.Locks.empty(),"requirements").content());
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,base+" ",patch.toString(),
            new BpmnReviewFeedback.Scope(Workflow.hash(base+" "),"architect","architect-reviewer",remarks,false),BpmnArtifactProtection.Locks.empty(),"requirements"));
    }
}
