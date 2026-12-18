package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class DraftIntegrityTest {
    private final ObjectMapper json=new ObjectMapper();
    private final String rev="codex-cli-test",sha=Workflow.hash("pin");
    private final StageResumeTest.Store store=new StageResumeTest.Store();
    private final String source="class CalcTest { @Test void zero(){assertEquals(0,new Calc().zero());} }";
    private ObjectNode node(String stage,String id){
        String kind=ModelFacts.kinds(stage).split(" ")[0];
        var n=json.createObjectNode().put("id",id).put("kind",kind).put("title","Title");
        n.putArray("links");
        if(Set.of("AUTOTEST","CONTRACT_TEST").contains(kind))n.withArray("links").add("SCN_ZERO");
        if(kind.equals("INTERFACE"))n.put("operationId","example");
        if(kind.equals("TASK"))n.put("artifactType","code").put("role","developer");
        var facts=n.putObject("facts");
        ModelFacts.SCHEMA.path(ModelFacts.type(kind)).fieldNames().forEachRemaining(k->facts.put(k,"example"));
        return n;
    }
    private ObjectNode state(String stage){
        var s=json.createObjectNode();
        s.putObject("meta").put("title","Example").put("summary","Summary").put("apiChange","NONE");
        s.putObject("files").put("src/main/java/Calc.java","class Calc { public int zero(){return 0;} }");
        var good=node(stage,"OBJ_GOOD");
        ModelFacts.materialize(good);
        s.putObject("nodes").set("OBJ_GOOD",good);
        return s;
    }
    private ObjectNode unit(String scenario){
        var n=node("code","TEST_CALC").put("file","src/main/java/Calc.java");
        n.putObject("facts").put("unitTest","src/test/java/CalcTest.java").put("scenario",scenario).put("source",source);
        return n;
    }
    private void save(ObjectNode s,int pages){
        store.raw=json.createObjectNode().put("protocol",ObjectWorkspace.VERSION).put("binding",Workflow.hash(ObjectWorkspace.VERSION+"|stable"))
            .put("hash",Workflow.hash(s.toString())).put("draft",s.toString()).put("revision",rev).put("sha",sha)
            .put("filled",pages).put("total",pages+1).put("pages",1).put("requestHash",Workflow.hash("original")).toString();
    }
    private DocumentAssembly.Result run(String stage,ObjectWorkspace.Send send){
        var deps=json.createArrayNode();
        deps.addObject().put("stepId","test-plan").putArray("nodes").addObject().put("kind","SCENARIO").put("id","SCN_ZERO");
        return ObjectWorkspace.run(json,store,send,new StageResumeTest().body(),"stable",stage,false,"agent.execute",
            new HashMap<>(Map.of("modelPin","launch")),json.createObjectNode(),new ObjectWorkspace.Pin(rev,sha,Map.of()),null,false,
            false,Set.of(),TestCompiler.EMPTY,List.of(),Engineering.Seed.EMPTY,new DraftIntegrity(stage,deps,BpmnArtifactProtection.Locks.empty(),true));
    }
    private JsonNode packet(ObjectNode r){return BpmnReviewFeedback.parse(json,r.at("/messages/1/content").asText());}
    private DocumentAssembly.Reply reply(String text){return new DocumentAssembly.Reply(text,rev,sha);}
    @Test void isolateAndRepairAcrossEveryStage()throws Exception{
        for(String stage:BpmnProductOperations.artifactTypes()){
            var s=state(stage);
            s.withObject("/nodes").set("OBJ_BAD",node(stage,"OBJ_BAD").put("statement","untyped"));
            save(s,2);
            var prior=store.raw;
            var result=run(stage,(r,o,w)->{
                assertEquals(prior,store.raw);
                assertEquals(3,packet(r).path("batch").asInt());
                assertEquals("OBJ_BAD",packet(r).at("/draftRepair/issues/0/id").asText());
                assertEquals("OBJ_GOOD",packet(r).at("/savedObjects/nodes/0").asText());
                assertTrue(w.entries(3).stream().anyMatch(e->e.id().equals("REJECTED:OBJ_BAD")));
                var answer=json.createObjectNode().put("done",true);
                answer.putArray("nodes").add(node(stage,"OBJ_BAD"));
                return reply(answer.toString());
            });
            assertEquals(2,result.resumed());
            var doc=json.readTree(result.content());
            assertEquals(s.at("/nodes/OBJ_GOOD"),doc.at("/nodes/0"));
            assertEquals("OBJ_BAD",doc.at("/nodes/1/id").asText());
            assertFalse(doc.has("invalidNodes"));
        }
    }
    @Test void scenarioRepairRetainsSourceAndSurvivesInterruptions()throws Exception{
        for(int pages:List.of(2,3)){
            var s=state("code");
            var bad=unit("SCN_OLD");ModelFacts.materialize(bad);
            s.withObject("/nodes").set("TEST_CALC",bad);
            save(s,pages);
            String before=store.raw;
            assertThrows(ModelResponseProcessor.Rejected.class,()->run("code",(r,o,w)->reply("""
                {"repairScenarios":{"TEST_CALC":"SCN_UNKNOWN"},"done":true}
                """)));
            assertEquals(before,store.raw);
            var result=run("code",(r,o,w)->{
                assertEquals(pages+1,packet(r).path("batch").asInt());
                assertEquals("SCN_ZERO",packet(r).at("/draftRepair/allowed/SCENARIO/ids/0").asText());
                assertFalse(r.toString().contains(source));
                return reply("""
                    {"repairScenarios":{"TEST_CALC":"SCN_ZERO"},"done":true}
                    """);
            });
            assertEquals(pages,result.resumed());
            var doc=json.readTree(result.content());
            assertEquals(s.get("files"),doc.get("files"));
            var fixed=ModelFacts.parse("IMPLEMENTATION",doc.at("/nodes/1/statement").asText());
            assertEquals("SCN_ZERO",fixed.path("scenario").asText());
            assertEquals(source,fixed.path("source").asText());
        }
    }
    @Test void cannotOverwriteGoodNodesOrCheckpointInvalidScenario(){
        var s=state("code");save(s,3);
        String before=store.raw;
        var batch=json.createObjectNode();
        batch.putArray("nodes").add(unit("SCN_UNKNOWN"));
        var result=run("code",(r,o,w)->{
            assertTrue(assertThrows(ApiError.class,()->w.stage(batch.toString())).code().contains("scenario"));
            assertEquals(before,store.raw);
            batch.putArray("nodes").add(node("code","OBJ_GOOD").put("title","Replacement"));
            assertEquals("bpmn-assembly-object-conflict",assertThrows(ApiError.class,()->w.stage(batch.toString())).code());
            assertEquals(before,store.raw);
            batch.putArray("nodes").add(unit("SCN_ZERO"));
            w.stage(batch.toString());
            return reply("{\"done\":true}");
        });
        assertEquals(3,result.resumed());
        assertFalse(store.raw.contains("SCN_UNKNOWN"));
    }
    @Test void protectedNodesAndUntrustedIdsCannotBeRepaired(){
        var s=state("code");
        var locked=s.at("/nodes/OBJ_GOOD");
        var guard=new DraftIntegrity("code",json.createArrayNode(),new BpmnArtifactProtection.Locks(Map.of(),Map.of("OBJ_GOOD",locked)),true);
        assertThrows(ApiError.class,()->guard.validate(node("code","OBJ_GOOD")));
        var batch=json.createObjectNode();batch.putObject("repairScenarios").put("OBJ_GOOD","SCN_ZERO");
        assertThrows(ApiError.class,()->guard.expand(s,batch));
    }
    @Test void validateRealAssertionsAndMvcReceivers(){
        String body="class CalcTest { Calc calc=new Calc(); @Test void zero(){ %s } }";
        for(String check:List.of("assertAll(()->assertEquals(0,this.calc.zero()),()->assertTrue(calc.zero()==0));",
                "assertThrows(IllegalArgumentException.class,calc::fail);"))
            assertEquals(Set.of("zero"),JavaChecks.tests(body.formatted(check),"CalcTest","Calc"));
        for(String bad:List.of("assertAll(()->assertEquals(0,0));","assertThrows(Exception.class,Other::fail);",
                "Runnable ignored=()->assertTrue(calc.zero()==0);","calc.zero();assertEquals(0,0);"))
            assertThrows(ApiError.class,()->JavaChecks.tests(body.formatted(bad),"CalcTest","Calc"));
        String mvc="class CalcTest { @Test void web(){var mvc=MockMvcBuilders.standaloneSetup(new Controller()).build(); var result=mvc.perform(post(\"/\"));result.andExpect(status().isOk());} }";
        assertEquals(Set.of("web"),JavaChecks.tests(mvc,"CalcTest","Controller"));
        assertThrows(ApiError.class,()->JavaChecks.tests(mvc,"CalcTest","Other"));
    }
    @Test void previousCalc8AssertionGetsSpecificGuidance(){
        var code="bpmn-assembly-object-format-fact-assert-at-2-nodes-0";
        String retry=BpmnAgentRetry.forStage(BpmnAgentRetry.FACT_HINT+" "+AssemblyFormat.hint(code),"code",true,false);
        assertTrue(retry.contains("nodes[0]")&&retry.contains("assertEquals(expected")&&retry.contains("@WebMvcTest"));
    }
    @Test void reworkChecksResultAgainstBoundPlanAndReopensOnlyAffectedDecision(){
        var base=json.createObjectNode();
        var original=unit("SCN_ZERO");
        ModelFacts.materialize(original);
        base.putArray("nodes").add(original);
        base.putObject("files").put("src/main/java/Calc.java","class Calc { int zero(){return 0;} }");
        var scope=new BpmnReviewFeedback.Scope(Workflow.hash(base.toString()),"qa","human",
            List.of(new BpmnReviewFeedback.Remark("TEST_CALC","Исправь сценарий")),false);
        var deps=json.createArrayNode();
        var plan=deps.addObject().put("stepId","test-plan").putArray("nodes");
        for(String id:List.of("SCN_ZERO","SCN_NEW"))plan.addObject().put("kind","SCENARIO").put("id",id);
        var locks=BpmnArtifactProtection.Locks.empty();
        var guard=new DraftIntegrity("code",deps,locks,true);
        var retry=new DraftRetry(base,scope,locks,"code",guard);
        var review=new ReworkReview(json,scope,null,null,json.createObjectNode(),8,"task");
        var s=json.createObjectNode();
        var edit=s.putObject("nodes").putObject("TEST_CALC").put("id","TEST_CALC");
        edit.putObject("set").putObject("delta").put("scenario","SCN_BAD");
        s.putObject("resolutions").putObject("HUMAN-1").put("status","APPLIED");
        retry.inspect(s,review);
        assertTrue(s.at("/retryRejected/TEST_CALC/reason").asText().endsWith("fact-scenario"));
        assertTrue(s.at("/retryReplies/HUMAN-1").isObject());
        assertTrue(s.path("nodes").isEmpty());
        assertThrows(ApiError.class,()->retry.validate(s,"TEST_CALC",edit));
        edit.withObject("/set/delta").put("scenario","SCN_NEW");
        retry.validate(s,"TEST_CALC",edit);
        assertTrue(s.path("retryRejected").isEmpty());
    }
    @Test void partialReplyAtAttemptFiveRetainsThirdPageAndTargetsOnlyTheRejectedTest()throws Exception{
        save(state("code"),2);
        var answer=json.createObjectNode().put("done",true);
        var frames=answer.putArray("batches");
        frames.addObject().putObject("files").put("src/main/resources/static/index.html","OK");
        var bad=unit("SCN_ZERO");
        bad.withObject("/facts").put("source","class CalcTest { @Test void zero(){ assertEquals(2,2); } }");
        frames.addObject().putArray("nodes").add(bad);
        var rejection=assertThrows(ModelResponseProcessor.Rejected.class,()->run("code",(r,o,w)->reply(answer.toString())));
        assertEquals("bpmn-assembly-object-format-fact-assert-at-2-nodes-0",rejection.error.code());
        assertEquals(3,json.readTree(store.raw).path("filled").asInt());
        var result=run("code",(r,o,w)->{
            assertEquals(4,packet(r).path("batch").asInt());
            assertEquals("TEST_CALC",packet(r).at("/draftRepair/issues/0/id").asText());
            assertTrue(packet(r).at("/draftRepair/issues/0/reason").asText().contains("MockMvc"));
            var fixed=json.createObjectNode().put("done",true);
            fixed.putArray("nodes").add(unit("SCN_ZERO"));
            return reply(fixed.toString());
        });
        assertEquals(3,result.resumed());
        assertEquals("OK",json.readTree(result.content()).path("files").path("src/main/resources/static/index.html").asText());
    }
}
