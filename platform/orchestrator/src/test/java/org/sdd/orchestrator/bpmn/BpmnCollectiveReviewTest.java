package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnCollectiveReviewTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
    private final String base="{\"schemaVersion\":\"1.0\",\"stepId\":\"requirements\",\"title\":\"Calculator\",\"summary\":\"Scope\",\"nodes\":[{\"id\":\"REQ_SUM\",\"kind\":\"REQUIREMENT\",\"title\":\"Sum\",\"statement\":\"Add numbers\",\"links\":[]},{\"id\":\"AC_SUM\",\"kind\":\"CRITERION\",\"title\":\"Example\",\"statement\":\"2+3=5\",\"links\":[\"REQ_SUM\"]}],\"files\":{},\"apiChange\":\"NONE\"}";
    private final BpmnCollectiveReview.Policy policy=BpmnCollectiveReview.policy("analyst;architect,qa;1");
    private Map<String,Object> meta(String material,String role){
        return new LinkedHashMap<>(Map.of("artifactType","requirements","artifactSha256",Workflow.hash(material),"role",role,"dependencies",Map.of()));
    }
    private Work row(String id,String op,Map<String,Object> input,Map<String,Object> output,Map<String,Object> metadata){
        return new Work(id,id,op,"AGENT",RuntimeAdmission.WORKER,"COMPLETE",input,"hash",
            BpmnProductRuntimeSupport.storedResult(output,metadata),RuntimeAdmission.WORKER);
    }
    private Work producer(String id,String op,String material,String before){
        Map<String,Object> m=meta(material,"analyst");m.put("collectivePolicy",policy.canonical());
        return row(id,op,Map.of("artifact",before),Map.of("artifact",material),m);
    }
    private Work validation(String id,String material){
        return row(id,"artifact.validate",Map.of("artifact",material),Map.of("verdict","PASS"),meta(material,""));
    }
    private Work review(String id,String producer,String role,String material,List<BpmnCollectiveReview.Finding> findings){
        String raw=mapper.valueToTree(new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,"requirements",Workflow.hash(material),role,"Conclusion",findings)).toString();
        Map<String,Object> m=meta(material,role);m.put("collectivePolicy",policy.canonical());m.put("producerTaskId",producer);
        m.put("dependencyHashes",Map.of());m.put("dependencyRevisions",Map.of());m.put("opinionSha256",Workflow.hash(raw));
        return row(id,"collective.review",Map.of("artifact",material),Map.of("opinion",raw),m);
    }
    @Test void policyIsRoleIndependentAndRejectsDuplicateOwnerOrExcessiveRounds(){
        assertEquals(List.of("architect","qa","analyst"),policy.discussionRoles());
        assertEquals("qa",BpmnCollectiveReview.policy("qa;analyst,developer,sdet;2").owner());
        assertThrows(ApiError.class,()->BpmnCollectiveReview.policy("qa;qa,developer;1"));
        assertThrows(ApiError.class,()->BpmnCollectiveReview.policy("qa;developer,developer;1"));
        assertThrows(ApiError.class,()->BpmnCollectiveReview.policy("qa;developer;3"));
    }
    @Test void exactProducerAndAllOrderedReviewersRequiredAndIntegrationBounded(){
        var h=new ArrayList<Work>();
        h.add(producer("draft","agent.execute",base,""));h.add(validation("valid",base));
        var finding=new BpmnCollectiveReview.Finding("REQ_SUM","MAJOR","Precision","Clarify");
        h.add(review("architect","draft","architect",base,List.of(finding)));
        assertThrows(ApiError.class,()->BpmnCollectiveReview.round(mapper,evidence,h,"requirements",base,policy));
        h.add(review("qa","draft","qa",base,List.of()));
        var round=BpmnCollectiveReview.round(mapper,evidence,h,"requirements",base,policy);
        assertTrue(round.canIntegrate());assertEquals("analyst",round.issues().getFirst().to());
        String updated=base.replace("Add numbers","Add decimals");
        h.add(producer("integrated","collective.integrate",updated,base));h.add(validation("valid2",updated));
        assertThrows(ApiError.class,()->BpmnCollectiveReview.round(mapper,evidence,h,"requirements",updated,policy));
        h.add(review("architect2","integrated","architect",updated,List.of(finding)));
        h.add(review("qa2","integrated","qa",updated,List.of()));
        round=BpmnCollectiveReview.round(mapper,evidence,h,"requirements",updated,policy);
        assertEquals(1,round.integrations());assertFalse(round.canIntegrate());
        assertEquals(1,round.issues().size()); // Still explicitly visible to a human.
    }
    @Test void ownerDispositionCannotClaimUnchangedItemWasFixedOrOmitAReply()throws Exception{
        var issue=new BpmnCollectiveReview.Issue("architect-1","work-a","architect","analyst","REQ_SUM","MAJOR","Precision","Clarify");
        var issues=List.of(issue);var scope=BpmnReviewFeedback.read(mapper,BpmnCollectiveReview.feedback(mapper,base,issues),base);
        var patch=mapper.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",Workflow.hash(base));
        patch.putObject("fields");patch.putArray("nodes");patch.putObject("files");patch.putArray("resolutions");
        assertThrows(ApiError.class,()->BpmnCollectiveReview.apply(mapper,base,patch.toString(),scope,BpmnArtifactProtection.Locks.empty(),"requirements",issues));
        patch.withArray("resolutions").addObject().put("id","architect-1").put("status","APPLIED").put("rationale","Done");
        assertThrows(ApiError.class,()->BpmnCollectiveReview.apply(mapper,base,patch.toString(),scope,BpmnArtifactProtection.Locks.empty(),"requirements",issues));
        var changed=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(base).path("nodes").get(0).deepCopy();changed.put("statement","Add decimals");
        patch.withArray("nodes").add(changed);
        var applied=BpmnCollectiveReview.apply(mapper,base,patch.toString(),scope,BpmnArtifactProtection.Locks.empty(),"requirements",issues);
        assertEquals(List.of("REQ_SUM"),applied.patch().changedTargets());assertEquals("APPLIED",applied.resolutions().getFirst().status());
        var locked=new BpmnArtifactProtection.Locks(Map.of(),Map.of("REQ_SUM",mapper.readTree(base).path("nodes").get(0)));
        assertThrows(ApiError.class,()->BpmnCollectiveReview.apply(mapper,base,patch.toString(),scope,locked,"requirements",issues));
    }
    @Test void fileAddressedReviewUsesSameProtocolForCodeAndTestPlan(){
        for(String type:List.of("code","test-plan","deployment","runbook")){
            String material=base.replace("\"requirements\"","\""+type+"\"").replace("\"files\":{}","\"files\":{\"src/Calc.java\":\"class Calc {}\"}");
            var raw=mapper.valueToTree(new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,Workflow.hash(material),"developer","Review",
                List.of(new BpmnCollectiveReview.Finding("FILE:src/Calc.java","MAJOR","File issue","Clarify")))).toString();
            assertEquals("FILE:src/Calc.java",BpmnCollectiveReview.parse(mapper,raw,material,type,"developer").findings().getFirst().target());
            assertThrows(ApiError.class,()->BpmnCollectiveReview.parse(mapper,raw,material+" ",type,"developer"));
        }
    }
    @Test void checkedPullBodyContainsOnlyAdmittedEvidence(){
        UUID run=UUID.randomUUID(),receipt=UUID.randomUUID();
        String body=BpmnGitHubExecutor.checkedBody(run,"task-1","a".repeat(40),"b".repeat(64),"c".repeat(64),receipt.toString());
        assertTrue(body.contains("Sandbox: PASS"));assertTrue(body.contains(receipt.toString()));assertTrue(body.contains("openspec/changes/"));
        assertThrows(ApiError.class,()->BpmnGitHubExecutor.checkedBody(run,"task-1","unknown","b".repeat(64),"c".repeat(64),receipt.toString()));
    }
    @Test void ownerGetsExactIdsAndSeparateResponsesEvenForSameTarget(){
        var issues=List.of(
            new BpmnCollectiveReview.Issue("architect-1","a","architect","analyst","REQ_SUM","QUESTION","A","B"),
            new BpmnCollectiveReview.Issue("qa-1","q","qa","analyst","REQ_SUM","MAJOR","C","D"));
        var scope=BpmnReviewFeedback.read(mapper,BpmnCollectiveReview.feedback(mapper,base,issues),base);
        var patch=mapper.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",Workflow.hash(base));
        patch.putObject("fields");patch.putArray("nodes");patch.putObject("files");
        BpmnCollectiveReview.resolutionTemplate(patch,issues);
        var rows=patch.withArray("resolutions");
        var first=(com.fasterxml.jackson.databind.node.ObjectNode)rows.get(0);
        var second=(com.fasterxml.jackson.databind.node.ObjectNode)rows.get(1);
        assertEquals("architect-1",first.path("id").asText());
        assertEquals("OPEN",first.path("status").asText());
        assertEquals("qa-1",second.path("id").asText());
        first.put("rationale","Need product decision");
        second.put("status","REJECTED").put("rationale","Already covered");
        java.util.function.Supplier<BpmnCollectiveReview.Integrated> submit=()->BpmnCollectiveReview.apply(mapper,base,
            patch.toString(),scope,BpmnArtifactProtection.Locks.empty(),"requirements",issues);
        assertEquals(2,submit.get().resolutions().size());
        first.put("status","APPLIED");
        assertEquals("bpmn-collective-reply-question",assertThrows(ApiError.class,submit::get).code());
        first.put("status","OPEN");
        second.put("rationale","x".repeat(241));
        assertEquals("bpmn-collective-reply-rationale",assertThrows(ApiError.class,submit::get).code());
        second.put("rationale","Already covered").put("id","architect-1");
        assertEquals("bpmn-collective-reply-id",assertThrows(ApiError.class,submit::get).code());
        rows.remove(1);
        var rejected=assertThrows(ApiError.class,submit::get);
        assertEquals("bpmn-collective-reply-count",rejected.code());
        assertTrue(BpmnDispatchPolicy.retry("collective.integrate",1,rejected));
        assertFalse(BpmnDispatchPolicy.retry("collective.integrate",2,rejected));
        assertFalse(BpmnDispatchPolicy.retry("kaneo.task.create",1,rejected));
    }
    @Test void onlyFreshModelErrorsAllowAnAutomaticRetry(){
        var error=assertThrows(ApiError.class,()->BpmnCollectiveReview.reviewReply(mapper,"{}",List.of(),base,"requirements","qa"));
        assertTrue(BpmnDispatchPolicy.retry("collective.review",1,error));
        var stored=assertThrows(ApiError.class,()->BpmnCollectiveReview.parse(mapper,"{}",base,"requirements","qa"));
        assertFalse(BpmnDispatchPolicy.retry("collective.review",1,stored));
        assertFalse(BpmnDispatchPolicy.retry("collective.integrate",1,ApiError.invalid("bpmn-collective-contract")));
        assertFalse(BpmnDispatchPolicy.retry("collective.review",1,ApiError.unavailable(error.code())));
    }
    @Test void manualThirdAttemptRetainsBothLegacyCorrections(){
        var prior=Map.<String,Object>of("_sdd",Map.of("agentRetryHistory",List.of(
            Map.of("failureCode","bpmn-agent-patch-invalid"),Map.of("failureCode","bpmn-collective-contract","reason","untrusted"))));
        String hint=BpmnAgentRetry.correction(prior);
        assertTrue(hint.contains("PATCH"));
        assertTrue(hint.contains("шаблоном"));
        assertFalse(hint.contains("untrusted"));
    }
    @Test void cleanOrDecisionOnlyRoundsDoNotScheduleAnotherModelCall(){
        for(var findings:List.of(List.<BpmnCollectiveReview.Finding>of(),
                List.of(new BpmnCollectiveReview.Finding("DOCUMENT","QUESTION","Scope","Decide")))){
            var h=List.of(producer("draft","agent.execute",base,""),validation("valid",base),
                review("ar","draft","architect",base,findings),review("qa","draft","qa",base,List.of()));
            var round=BpmnCollectiveReview.round(mapper,evidence,h,"requirements",base,policy);
            assertFalse(round.canIntegrate());
            assertEquals(findings.size(),BpmnCollectiveReview.decisions(mapper,evidence,h,round).size());
        }
    }
    @Test void minorEditsAreBoundedButHighRiskFollowsPublishedLimit(){
        var two=BpmnCollectiveReview.policy("analyst;architect,qa;2");
        var minor=new BpmnCollectiveReview.Issue("a","t","qa","analyst","REQ_SUM","MINOR","Units","Clarify");
        var blocker=new BpmnCollectiveReview.Issue("b","t","qa","analyst","REQ_SUM","BLOCKER","Invalid","Fix");
        assertEquals(1,BpmnCollectiveReview.depth("requirements",two,List.of(minor)));
        assertEquals(2,BpmnCollectiveReview.depth("requirements",two,List.of(minor,blocker)));
        assertEquals(2,BpmnCollectiveReview.depth("api",two,List.of(minor)));
        assertEquals(1,BpmnCollectiveReview.depth("code",policy,List.of(blocker)));
    }
    @Test void lengthRepairNeverTruncatesMeaningOrLockedContent(){
        var doc=mapper.createObjectNode();
        var node=doc.putArray("nodes").addObject().put("id","REQ_SUM").put("statement"," ".repeat(1500)+"Sum");
        ModelResponseProcessor.repairLength(doc,new BpmnArtifactProtection.Locks(Map.of(),Map.of("REQ_SUM",node.deepCopy())));
        assertEquals(1503,node.get("statement").asText().length());
        ModelResponseProcessor.repairLength(doc,BpmnArtifactProtection.Locks.empty());
        assertEquals("Sum",node.get("statement").asText());
        node.put("statement","S".repeat(1501));
        ModelResponseProcessor.repairLength(doc,BpmnArtifactProtection.Locks.empty());
        assertEquals(1501,node.get("statement").asText().length());
    }
    @Test void webBuildRequiresBothSuiteAndEntryAlongsideJava(){
        String root=BpmnGitHubExecutor.WEB_ROOT;
        for(var path:List.of(root+"index.html",root+"js/app.js",root+"main.css",BpmnGitHubExecutor.UI_TEST))
            assertTrue(BpmnGitHubExecutor.sourcePath(path));
        for(var path:List.of(root+"../code.js",root+".env",root+"a.sh","src/test/browser/run.js","src/main/java/ui.html"))
            assertFalse(BpmnGitHubExecutor.sourcePath(path));
        var files=new HashMap<>(Map.of("src/main/java/A.java","a","src/test/java/T.java","t"));
        BpmnGitHubExecutor.validateBuild(files);
        files.put(root+"index.html","a");
        assertThrows(ApiError.class,()->BpmnGitHubExecutor.validateBuild(files));
        files.put(BpmnGitHubExecutor.UI_TEST,"test");
        BpmnGitHubExecutor.validateBuild(files);
        files.remove(root+"index.html");
        assertThrows(ApiError.class,()->BpmnGitHubExecutor.validateBuild(files));
    }

    @Test void signedAnswerBoundsReviewButDoesNotResolveOrOverrideCommittedTransitions(){
        String feedback=HumanDecisionLedger.HEADER+"DOCUMENT [qa-1] — Keep UI.";
        var answer=new Work("answer","review","human.review","HUMAN","lead","COMPLETE",Map.of("artifact",base),"input",
            BpmnProductRuntimeSupport.storedResult(Map.of("decision","REWORK","feedback",feedback,"artifact",base),meta(base,"lead")),"lead");
        var rework=row("revision","agent.rework",Map.of("previousRevision",base,"feedback",feedback),Map.of("artifact",base),meta(base,"analyst"));
        var h=new ArrayList<>(List.of(answer,rework,validation("valid",base),
            review("ar","revision","architect",base,List.of(new BpmnCollectiveReview.Finding("DOCUMENT","BLOCKER","UI","Clarify"))),
            review("qa","revision","qa",base,List.of())));
        var result=BpmnCollectiveReview.round(mapper,evidence,h,"requirements",base,policy);
        assertTrue(result.decisionReturn());
        assertFalse(result.canIntegrate());
        assertEquals(1,BpmnCollectiveReview.decisions(mapper,evidence,h,result).size());
        var m=meta(base,"analyst");
        m.put("adaptiveDepth",1);m.put("collectivePolicy",policy.canonical());
        m.put("producerTaskId","revision");m.put("reviewTaskIds",List.of("ar","qa"));
        h.add(row("plan","collective.plan",Map.of("artifact",base),Map.of("reviewAction","INTEGRATE"),m));
        assertTrue(BpmnCollectiveReview.round(mapper,evidence,h,"requirements",base,policy).canIntegrate());
        h.removeLast();h.removeFirst();
        assertTrue(BpmnCollectiveReview.round(mapper,evidence,h,"requirements",base,policy).canIntegrate());
    }
}
