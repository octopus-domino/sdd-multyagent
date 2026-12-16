package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.ModelResponseProcessor.Rejected;
import static org.junit.jupiter.api.Assertions.*;

class ModelResponseProcessorTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final String base="""
        {"schemaVersion":"1.0","stepId":"requirements","title":"Calculator","summary":"Scope",
         "nodes":[{"id":"REQ_SUM","kind":"REQUIREMENT","title":"Sum","statement":"Add numbers","links":[]}],"files":{}}
        """;
    private final List<BpmnCollectiveReview.Issue> issues=List.of(
        new BpmnCollectiveReview.Issue("qa-1","work-a","qa","analyst","REQ_SUM","MAJOR","Precision","Clarify"));
    private final String patch="""
        {"fields":{},"nodes":[{"id":"REQ_SUM","kind":"REQUIREMENT","title":"Sum","statement":"2+3=5","links":[]}],
         "files":{},"resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"Example added"}]}
        """;
    private BpmnCollectiveReview.Integrated integrate(String raw){
        var scope=BpmnReviewFeedback.read(mapper,BpmnCollectiveReview.feedback(mapper,base,issues),base);
        return ModelResponseProcessor.patch(mapper,raw,base,scope,BpmnArtifactProtection.Locks.empty(),"requirements",issues);
    }
    private Work work(int attempt,String code,Map<String,Object> result){
        return new Work("task","owner","collective.integrate","AGENT","worker","UNKNOWN",
            Map.of(),Workflow.hash(base),result,null,attempt,code);
    }
    @Test void ownerCanRecoverOnThirdAttemptAndReviewerVerifiesTheExactRevision(){
        var first=BpmnAgentRetry.record(work(1,"bpmn-agent-patch-invalid",Map.of()),"operator","checked");
        var second=work(2,"bpmn-collective-contract",first);
        var retry=BpmnAgentRetry.record(second,"operator","manual reason");
        assertTrue(BpmnAgentRetry.correction(retry).contains("PATCH"));
        assertFalse(BpmnAgentRetry.correction(retry).contains("manual reason"));
        var result=integrate(patch);
        assertEquals(List.of("REQ_SUM"),result.patch().changedTargets());
        var material=result.patch().content();
        var reply=ModelResponseProcessor.opinion(mapper,"""
            {"summary":"Confirmed","findings":[],"checks":[{"id":"qa-1","status":"VERIFIED","reason":"2+3=5"}]}
            """,issues,material,"requirements","qa");
        assertEquals("VERIFIED",reply.checks().getFirst().get("status"));
        assertEquals(Workflow.hash(material),BpmnCollectiveReview.parse(mapper,reply.opinion(),material,"requirements","qa").artifactSha256());
        assertThrows(ApiError.class,()->BpmnCollectiveReview.parse(mapper,reply.opinion(),base,"requirements","qa"));
        assertEquals(2,((List<?>)BpmnAgentRetry.preserve(retry,Map.of()).get("agentRetryHistory")).size());
    }
    @Test void noInventedContentOrSilentBindingOverride(){
        for(String invalid:List.of("{}","{","{\"summary\":\"ok\",\"findings\":[],\"role\":\"analyst\"}",
            "{\"summary\":\"ok\",\"findings\":[],\"unknown\":1}","{\"summary\":\"x\",\"summary\":\"y\",\"findings\":[]}"))
            assertThrows(Rejected.class,()->ModelResponseProcessor.opinion(mapper,invalid,List.of(),base,"requirements","qa"));
        var conflict=assertThrows(Rejected.class,()->integrate(patch.replace("\"fields\"","\"baseSha256\":\"wrong\",\"fields\"")));
        assertEquals("bpmn-agent-patch-hash",conflict.error.code());
        assertThrows(Rejected.class,()->integrate(patch.replace("2+3=5","Add numbers")));
    }
    @Test void structuralDiagnosticAndBoundedCorrections(){
        var rejected=assertThrows(Rejected.class,()->integrate(patch.replace("qa-1","untrusted")));
        assertEquals(List.of("qa-1"),rejected.diagnostic.get("missingIds"));
        assertFalse(rejected.diagnostic.toString().contains("untrusted"));
        assertFalse(rejected.diagnostic.toString().contains("Example added"));
        var policy=BpmnAgentRetry.Policy.read(Map.of("maxAttempts","4","autoCorrections","2"));
        assertTrue(BpmnAgentRetry.correct(work(1,null,Map.of()),policy,rejected));
        var first=BpmnAgentRetry.rejection(Map.of(),1,rejected.error.code(),Workflow.hash(base),rejected.diagnostic,true);
        assertFalse(BpmnAgentRetry.correct(work(2,null,first),policy,rejected));
        var next=assertThrows(Rejected.class,()->integrate("{}"));
        assertTrue(BpmnAgentRetry.correct(work(2,null,first),policy,next));
        var second=BpmnAgentRetry.rejection(first,2,next.error.code(),Workflow.hash(base),next.diagnostic,true);
        assertEquals(2,((List<?>)BpmnAgentRetry.preserve(second,Map.of()).get("agentRetryHistory")).size());
        assertFalse(BpmnAgentRetry.correct(work(3,null,second),policy,next));
        assertEquals("RETRY_EXHAUSTED",BpmnAgentRetry.view(work(4,next.error.code(),second),policy).status());
        assertEquals("UNKNOWN",BpmnAgentRetry.view(work(1,"bpmn-claim-expired",Map.of()),policy).status());
        assertEquals("RESPONSE_REJECTED",BpmnAgentRetry.view(work(1,next.error.code(),Map.of()),policy).status());
    }
    @Test void policyIsBoundedAndCannotRaiseTheModelLimit(){
        assertThrows(IllegalArgumentException.class,()->BpmnAgentRetry.Policy.read(Map.of("maxAttempts","6")));
        assertThrows(IllegalArgumentException.class,()->BpmnAgentRetry.Policy.read(Map.of("retryTokens","9000")));
        var facts=new HashMap<String,Object>();
        facts.put("retryOutputTokens",4096);
        assertEquals(2048,BpmnAgentRetry.budget(facts,2048));
        assertTrue(facts.isEmpty());
        assertEquals(0,BpmnAgentRetry.Policy.read(Map.of("maxAttempts","1")).automatic());
    }

    @Test void bindsOnlyUnambiguousWritableModelReferences() throws Exception {
        var model=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree("""
            {"stepId":"architecture-model","nodes":[{"id":"MOD","kind":"ARCH_MODEL"},
             {"id":"ALT","kind":"ARCH_MODEL","file":"different.json"},{"id":"ADR","kind":"ADR"}],
             "files":{"architecture-model.json":"{}"}}
            """);
        var empty=BpmnArtifactProtection.Locks.empty();
        var result=mapper.readTree(ModelResponseProcessor.artifact(mapper,model.toString(),"architecture-model",empty));
        assertEquals("architecture-model.json",result.at("/nodes/0/file").asText());
        assertEquals("different.json",result.at("/nodes/1/file").asText());
        assertTrue(result.at("/nodes/2/file").isMissingNode());
        assertEquals(model.path("files"),result.path("files"));
        var changed=new HashSet<String>();
        ModelResponseProcessor.bindModelFile(model,empty,id->false,changed);
        ModelResponseProcessor.bindModelFile(model,new BpmnArtifactProtection.Locks(Map.of(),Map.of("MOD",model.at("/nodes/0"))),id->true,changed);
        assertTrue(changed.isEmpty());
        ((com.fasterxml.jackson.databind.node.ObjectNode)model.get("files")).put("extra.json","{}");
        ModelResponseProcessor.bindModelFile(model,empty,id->true,changed);
        assertTrue(changed.isEmpty());
        assertTrue(model.at("/nodes/0/file").isMissingNode());
    }
    @Test void repairAllLongLinksBeforeReviewWithoutDroppingText() throws Exception {
        String file="architecture-model.json",type="architecture-model";
        var doc=mapper.createObjectNode().put("schemaVersion","1.0").put("stepId",type);
        var node=doc.putArray("nodes").addObject().put("id","MOD").put("kind","ARCH_MODEL").put("statement","Обзор");
        var model=mapper.createObjectNode().put("schemaVersion","1.0");
        var links=model.putArray("relationships");
        String prefix="😀".repeat(499)+".";
        for(int i=0;i<4;i++)links.addObject().put("from","APP").put("to","API").put("description",prefix+(i==3?"":" Ошибка "+i+"."));
        var files=doc.putObject("files").put(file,model.toString());
        var empty=BpmnArtifactProtection.Locks.empty();
        String result=ModelResponseProcessor.artifact(mapper,doc.toString(),type,empty);
        assertEquals(result,ModelResponseProcessor.artifact(mapper,result,type,empty));
        var after=mapper.readTree(result);
        assertEquals(file,after.at("/nodes/0/file").asText());
        var repaired=mapper.readTree(after.path("files").path(file).asText());
        for(var link:repaired.path("relationships"))assertEquals(prefix,link.path("description").textValue());
        assertEquals("Обзор\nСвязь 1 (APP → API): Ошибка 0.\nСвязь 2 (APP → API): Ошибка 1.\nСвязь 3 (APP → API): Ошибка 2.",after.at("/nodes/0/statement").asText());
        node.put("file",file);
        for(var lock:List.of(new BpmnArtifactProtection.Locks(Map.of("files",files),Map.of()),
                            new BpmnArtifactProtection.Locks(Map.of(),Map.of("MOD",node))))
            assertEquals(doc.toString(),ModelResponseProcessor.artifact(mapper,doc.toString(),type,lock));
        var delta=mapper.createObjectNode();
        delta.putObject("fields");delta.putArray("nodes");delta.set("files",files.deepCopy());
        files.put(file,"{}");
        String previous=doc.toString();
        for(String target:List.of("DOCUMENT","FILE:"+file)){
            var scope=new BpmnReviewFeedback.Scope(Workflow.hash(previous),"architect","reviewer",List.of(new BpmnReviewFeedback.Remark(target,"Исправить")),false);
            var patched=ModelResponseProcessor.patch(mapper,delta.toString(),previous,scope,empty,type,null);
            assertEquals(target.equals("DOCUMENT")?after.path("nodes"):doc.path("nodes"),mapper.readTree(patched.patch().content()).path("nodes"));
        }
        files.put(file,model.toString());
        node.put("statement","Я".repeat(1500));
        var expanded=mapper.readTree(ModelResponseProcessor.artifact(mapper,doc.toString(),type,empty));
        assertTrue(expanded.path("nodes").findValuesAsText("statement").stream()
            .anyMatch(text->text.startsWith("Я".repeat(1500))&&text.length()>1500));
        node.put("statement","Обзор");
        links.addObject().put("from","APP").put("to","API").put("description","Я".repeat(501));
        files.put(file,model.toString());
        assertEquals(doc.toString(),ModelResponseProcessor.artifact(mapper,doc.toString(),type,empty));
    }
    @Test void reviewerOwnsTheExactCheckAndNeverInheritsAnExample(){
        var requested=List.of(new BpmnCollectiveReview.Issue("developer-2","task","developer","lead","REQ_SUM","MAJOR","Precision","Clarify"));
        assertFalse(CollaborationEngine.instruction(requested).contains("qa-1"));
        var result=ModelResponseProcessor.opinion(mapper,"""
            {"summary":"Confirmed","findings":[],"checks":{"developer-2":{"status":"VERIFIED","reason":"2+3=5"}}}
            """,requested,base,"requirements","developer");
        assertEquals("developer-2",result.checks().getFirst().get("id"));
        assertEquals("task",result.checks().getFirst().get("sourceTaskId"));
        var missing=ModelResponseProcessor.opinion(mapper,"{\"summary\":\"Review\",\"findings\":[]}",requested,base,"requirements","developer");
        assertEquals("OPEN",missing.checks().getFirst().get("status"));
    }
    @Test void checkDiagnosticsPreserveRejectionAndNeverEchoModelText(){
        String row="{\"id\":\"qa-1\",\"status\":\"VERIFIED\",\"reason\":\"evidence\"}";
        Map.of("unknown","["+row.replace("qa-1","other")+"]","duplicate","["+row+","+row+"]",
            "status","["+row.replace("VERIFIED","APPLIED")+"]","length","["+row.replace("evidence","x".repeat(241))+"]",
            "reason","["+row.replace("evidence"," ")+"]","shape","null","id","[{}]",
            "fields","["+row.replace("evidence\"","evidence\",\"extra\":1")+"]").forEach((cause,checks)->{
            String raw="{\"summary\":\"Test\",\"findings\":[],\"checks\":"+checks+"}";
            var rejected=assertThrows(Rejected.class,()->ModelResponseProcessor.opinion(mapper,raw,issues,base,"requirements","qa"));
            assertEquals("bpmn-collective-reply-checks-"+cause,rejected.error.code());
            assertFalse(BpmnCollectiveReview.correction(rejected.error.code()).isBlank());
            assertFalse(rejected.diagnostic.toString().contains("evidence"));
        });
    }
}
