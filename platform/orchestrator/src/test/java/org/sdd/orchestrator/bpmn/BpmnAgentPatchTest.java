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
    @Test void rejectionReportsExactCauseAndRegeneratesOnce(){
        var locks=BpmnArtifactProtection.Locks.empty();
        var cases=java.util.Map.of("format","{}","json","{","hash",patch("[]").replace(Workflow.hash(base),"0".repeat(64)),
            "node",patch("[{}]"),"no-change",patch("[]"));
        cases.forEach((cause,raw)->{
            var failure=assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,base,raw,scope(),locks,"requirements"));
            assertEquals("bpmn-agent-patch-"+cause,failure.code());
            var audit=BpmnAgentRetry.automatic(1,failure.code(),Workflow.hash(base));
            assertFalse(BpmnAgentRetry.correction(audit).isBlank());
            for(String op:java.util.List.of("agent.rework","agent.integrate","collective.integrate")){
                assertTrue(BpmnDispatchPolicy.retry(op,1,failure));
                assertFalse(BpmnDispatchPolicy.retry(op,2,failure));
                assertFalse(BpmnDispatchPolicy.retry(op,1,ApiError.unavailable(failure.code())));
                assertFalse(BpmnDispatchPolicy.retry(op,1,ApiError.invalid("bpmn-agent-protected-human-content")));
                assertFalse(BpmnDispatchPolicy.retry(op,1,ApiError.invalid("bpmn-agent-patch-source")));
            }
            assertFalse(BpmnDispatchPolicy.retry("git.commit",1,failure));
        });
    }

    @Test void assembledDocumentCanExceedOneResponseButMustFitKaneo()throws Exception{
        for(int size:java.util.List.of(16001,24000,24001,48000,48001,96000,96001)){
            var doc=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(base);
            var nodes=doc.withArray("nodes");
            for(int i=0;i<20;i++){
                var node=nodes.addObject().put("id","REQ_FILL_"+i).put("kind","REQUIREMENT").put("title","Title").put("statement","");
                node.putArray("links");
            }
            int padding=size-doc.toString().length();
            for(int i=0;i<20;i++)((com.fasterxml.jackson.databind.node.ObjectNode)nodes.get(i+4)).put("statement","я".repeat(padding/20+(i<padding%20?1:0)));
            String previous=doc.toString();
            var scope=BpmnReviewFeedback.read(mapper,"Update",previous);
            String delta=patch("["+nodes.get(0)+"]").replace(Workflow.hash(base),Workflow.hash(previous)).replace("Add numbers","Sum numbers");
            {
                var result=BpmnAgentPatch.apply(mapper,previous,delta,scope,BpmnArtifactProtection.Locks.empty(),"requirements");
                assertEquals(previous.replace("Add numbers","Sum numbers"),result.content());
                assertTrue(KaneoTaskExecutor.comments(java.util.UUID.randomUUID(),java.util.UUID.randomUUID(),"Result",result.content()).size()>1);
            }
        }
    }

    @Test void humanAndTeamRepliesRequireProvenChanges()throws Exception{
        var team=new BpmnCollectiveReview.Issue("qa-1","t","qa","analyst","REQ_DIV","MAJOR","zero","handle zero");
        var review=new ReworkReview(mapper,scope(),null,java.util.List.of(team),mapper.createObjectNode(),0,"key");
        String raw="""
            {"fields":{},"nodes":[{"id":"REQ_SUM","set":{"statement":"Add decimals"}}],"files":{},
             "resolutions":[{"id":"HUMAN-1","status":"APPLIED","rationale":"decimals"},
                            {"id":"qa-1","status":"OPEN","rationale":"outside scope"}]}
            """;
        var integrated=ModelResponseProcessor.patch(mapper,raw,base,scope(),BpmnArtifactProtection.Locks.empty(),"requirements",review.issues);
        var report=review.report(mapper,base,integrated);
        assertEquals("REQ_SUM",report.at("/rows/0/changes/0").asText());
        assertEquals("OPEN",report.at("/rows/1/status").asText());
        assertThrows(ModelResponseProcessor.Rejected.class,()->ModelResponseProcessor.patch(mapper,raw.replace("OPEN","APPLIED"),
            base,scope(),BpmnArtifactProtection.Locks.empty(),"requirements",review.issues));
    }
    @Test void ownerCanChangeOnlyExpectedResultEvenWhenOtherFactsAreEchoed()throws Exception{
        var original=mapper.createObjectNode().put("schemaVersion","1.0").put("stepId","automated-tests");
        original.putObject("files").put("src/test/java/SumTest.java","unchanged");
        var node=original.putArray("nodes").addObject().put("id","TEST_SUM").put("kind","AUTOTEST")
            .put("file","src/test/java/SumTest.java").put("title","Sum");
        node.putArray("links").add("SCN_SUM");
        var facts=mapper.createObjectNode().put("given","2 and 3").put("when","add").put("then","6");
        node.put("statement",ModelFacts.render("AUTOTEST",facts));
        var previous=original.toString();
        var scope=new BpmnReviewFeedback.Scope(Workflow.hash(previous),"sdet","team-review",
            java.util.List.of(new BpmnReviewFeedback.Remark("TEST_SUM","Fix result")),false);
        var batch=mapper.createObjectNode();
        var row=batch.putArray("nodes").addArray().add("~").add("TEST_SUM");
        row.add(facts.put("then","5"));
        GraphExchange.expand(batch,true);
        var answer=patch(batch.get("nodes").toString()).replace(Workflow.hash(base),scope.baseSha256());
        var result=BpmnAgentPatch.apply(mapper,previous,answer,scope,BpmnArtifactProtection.Locks.empty(),"automated-tests");
        node.put("statement",ModelFacts.render("AUTOTEST",facts));
        assertEquals(original,mapper.readTree(result.content()));
        assertEquals(java.util.List.of("TEST_SUM"),result.changedTargets());
        for(var bad:java.util.List.of(answer.replace("given","unknown"),answer.replace("\"5\"","\"6\""))){
            var failure=assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,previous,bad,scope,BpmnArtifactProtection.Locks.empty(),"automated-tests"));
            assertEquals("bpmn-agent-patch-node-delta",failure.code());
        }
    }
    @Test void onlyRedundantRelationsCanBeRemovedFromAMixedEdit()throws Exception{
        String template="""
            [{"id":"AC_SUM","set":{"title":"Boundary","add":[],"drop":["REQ_DIV"]}}]
            """;
        var edited=BpmnAgentPatch.apply(mapper,base,patch(template),scope(),BpmnArtifactProtection.Locks.empty(),"requirements");
        assertEquals("Boundary",mapper.readTree(edited.content()).at("/nodes/1/title").asText());
        for(String bad:java.util.List.of("REQ_DIV","AC_SUM","invalid","REQ_SUM\",\"REQ_SUM")){
            var raw=template.replace("[]","[\""+bad+"\"]");
            assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,base,patch(raw),scope(),BpmnArtifactProtection.Locks.empty(),"requirements"));
        }
    }

    @Test void distinguishRejectedEditsAndPreserveOldRetryHints(){
        var inputs=java.util.Map.of(
            "exists","[{\"id\":\"REQ_SUM\",\"op\":\"CREATE\"}]",
            "missing","[{\"id\":\"REQ_NEW\",\"op\":\"UPDATE\"}]",
            "set","[{\"id\":\"REQ_SUM\",\"set\":{}}]",
            "shape","[{\"id\":\"REQ_SUM\"}]",
            "duplicate","[{\"id\":\"REQ_SUM\",\"set\":{\"title\":\"Title\"}},{\"id\":\"REQ_SUM\",\"set\":{\"title\":\"Other\"}}]");
        inputs.forEach((key,value)->{
            var failure=assertThrows(ApiError.class,()->BpmnAgentPatch.apply(mapper,base,patch(value),scope(),BpmnArtifactProtection.Locks.empty(),"requirements"));
            assertEquals("bpmn-agent-patch-node-"+key,failure.code());
            assertTrue(BpmnDispatchPolicy.correctable("collective.integrate",failure));
        });
        assertTrue(BpmnAgentPatch.correction("bpmn-agent-patch-node").contains("set"));
    }
}
