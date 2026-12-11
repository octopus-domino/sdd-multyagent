package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class BpmnAgentPatchTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final String base="""
        {"schemaVersion":"1.0","stepId":"requirements","title":"Calculator","summary":"Scope","apiChange":"NONE","nodes":[
        {"id":"REQ_SUM","kind":"REQUIREMENT","title":"Sum","statement":"Add numbers","links":[]},
        {"id":"AC_SUM","kind":"CRITERION","title":"Example","statement":"2+3=5","links":["REQ_SUM"]},
        {"id":"REQ_DIV","kind":"REQUIREMENT","title":"Divide","statement":"Divide numbers","links":[]},
        {"id":"AC_DIV","kind":"CRITERION","title":"Example","statement":"6/2=3","links":["REQ_DIV"]}],"files":{}}
        """.strip();
    private BpmnReviewFeedback.Scope scope(){
        var bound=BpmnReviewFeedback.bind(mapper,"{\"schemaVersion\":\"sdd-review-1\",\"remarks\":[{\"target\":\"REQ_SUM\",\"text\":\"Decimals too\"}]}",base,"architect","architect-reviewer");
        return BpmnReviewFeedback.read(mapper,bound,base);
    }
    private String patch(String nodes){
        return "{\"schemaVersion\":\"sdd-artifact-patch-1\",\"baseSha256\":\""+Workflow.hash(base)+"\",\"fields\":{},\"nodes\":"+nodes+",\"files\":{}}";
    }
    @Test void addressedChangePreservesOtherNodesAndIdentity()throws Exception{
        var original=mapper.readTree(base);
        var item=original.path("nodes").get(0).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)item).put("statement","Add integers and decimals");
        var result=BpmnAgentPatch.apply(mapper,base,patch("["+item+"]"),scope(),BpmnArtifactProtection.Locks.empty(),"requirements");
        var next=mapper.readTree(result.content());
        assertEquals(original.path("nodes").get(2),next.path("nodes").get(2));
        assertEquals(original.path("nodes").get(3),next.path("nodes").get(3));
        assertEquals(java.util.List.of("REQ_SUM"),result.changedTargets());
        assertEquals("architect",scope().role());
    }
    @Test void rejectsUnrelatedChangeAndWrongBase()throws Exception{
        var item=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(base).path("nodes").get(2).deepCopy();
        item.put("statement","Other");
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,base,patch("["+item+"]"),scope(),BpmnArtifactProtection.Locks.empty(),"requirements"));
        assertThrows(ApiError.class,()->BpmnReviewFeedback.read(mapper,BpmnReviewFeedback.bind(mapper,"{\"schemaVersion\":\"sdd-review-1\",\"remarks\":[{\"target\":\"REQ_SUM\",\"text\":\"Decimals\"}]}",base,"architect","architect-reviewer"),base+" "));
    }
    @Test void rejectsChangesToHumanProtectedNodes()throws Exception{
        var before=mapper.readTree(base);var after=mapper.readTree(base.replace("Add numbers","Human text"));
        var locks=BpmnArtifactProtection.edited(before,after,BpmnArtifactProtection.Locks.empty());
        var item=(com.fasterxml.jackson.databind.node.ObjectNode)before.path("nodes").get(0).deepCopy();item.put("statement","Model override");
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,base,patch("["+item+"]"),scope(),locks,"requirements"));
    }
}
