package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;
import static org.junit.jupiter.api.Assertions.*;

class BoundedExecutionTest {
    private final ObjectMapper json=new ObjectMapper();
    private ObjectNode base(){
        var doc=json.createObjectNode().put("schemaVersion","1.0").put("stepId","requirements")
            .put("title","Проверка требований").put("summary","Сценарии расчёта").put("apiChange","NONE");
        doc.putObject("files");
        doc.putArray("nodes").addObject().put("id","REQ_SUM").put("kind","REQUIREMENT")
            .put("title","Сумма  чисел").put("statement","Сложить числа").putArray("links");
        return doc;
    }
    private Issue issue(String topic,String expected){
        return new Issue("qa-1","t","qa","analyst","REQ_SUM","MINOR","Проверить",expected,topic);
    }
    @Test void verifiedCannotOverrideAbsentStructuralPostcondition(){
        var doc=base();
        var i=issue("REQUIRE_LINK","OTHER");
        var reply=new CollaborationEngine.Review("opinion",List.of(Map.of("id","qa-1","status","VERIFIED")));
        assertEquals("OPEN",ReviewScope.enforce(json,doc.toString(),List.of(i),reply).checks().getFirst().get("status"));
        ((ObjectNode)doc.at("/nodes/0")).withArray("links").add("OTHER");
        assertTrue(ReviewScope.holds(doc,i));
        assertFalse(ReviewScope.holds(doc,issue("REQUIRE_FILE","api.json")));
        doc.withObject("/files").put("api.json","{}");
        assertTrue(ReviewScope.holds(doc,issue("REQUIRE_FILE","api.json")));
    }
    @Test void exactPatchCannotTouchProtectedOrSemanticContent(){
        var doc=base();
        var i=issue("SET_TITLE","Сумма чисел");
        var scope=new BpmnReviewFeedback.Scope(Workflow.hash(doc.toString()),"qa","team-review",
            List.of(new BpmnReviewFeedback.Remark("REQ_SUM","Пробелы")),false);
        var compiled=DerivedArtifacts.normalize(json,doc.toString(),"requirements",List.of(i),scope,BpmnArtifactProtection.Locks.empty());
        assertNotNull(compiled);
        assertTrue(CheckedRevision.matches(doc.toString(),compiled.content(),List.of(i)));
        assertNull(DerivedArtifacts.normalize(json,doc.toString(),"requirements",List.of(i),scope,
            new BpmnArtifactProtection.Locks(Map.of(),Map.of("REQ_SUM",doc.at("/nodes/0")))));
        assertNull(DerivedArtifacts.normalize(json,doc.toString(),"requirements",List.of(issue("SET_TITLE","Деление")),scope,BpmnArtifactProtection.Locks.empty()));
    }
    @Test void compileOnlyCompleteUnambiguousContractMatrix()throws Exception{
        var deps=json.createArrayNode();
        var api=deps.addObject().put("stepId","api").putObject("files");
        String spec="""
            {"paths":{"/sum":{"post":{"operationId":"sum","responses":{"200":{"description":"ok"}}}}}}
            """;
        api.put("openapi.json",spec);
        var scenario=deps.addObject().put("stepId","test-plan").putArray("nodes").addObject().put("id","SCN_SUM")
            .put("title","POST /sum").put("kind","SCENARIO");
        scenario.put("statement",ModelFacts.render("SCENARIO",json.createObjectNode().put("given","2 и 3").put("when","POST /sum").put("then","HTTP 200, сумма 5")));
        var out=DerivedArtifacts.contracts(json,deps,ContractMatrix.build(json,deps),BpmnArtifactProtection.Locks.empty());
        assertNotNull(out);
        assertEquals(2,json.readTree(out.content()).path("nodes").size());
        api.put("openapi.json",spec.replace("\"200\":","\"400\":{},\"200\":"));
        assertNull(DerivedArtifacts.contracts(json,deps,ContractMatrix.build(json,deps),BpmnArtifactProtection.Locks.empty()));
    }
    @Test void everyStageGetsFileImpactWithoutCopyingSource(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var old=base().put("stepId",stage);
            old.withObject("/files").put("path","header\noriginal\nfooter");
            var next=old.deepCopy();
            next.withObject("/files").put("path","header\nsecret body\nmore\nfooter");
            var impact=ReviewScope.changes(json,old,next,Set.of());
            assertEquals(2,impact.at("/changes/0/line").asInt());
            assertEquals(2,impact.at("/changes/0/added").asInt());
            assertFalse(impact.toString().contains("secret body"));
        }
    }
    @Test void dispatchesOnlyBindToRecordedDecisionsBetweenAttempts(){
        UUID run=UUID.randomUUID();
        var work=new Work("t","a","agent.execute","AGENT","worker","COMPLETE",Map.of(),"h",
            Map.of("_sdd",Map.of("agentRetryHistory",List.of(Map.of("actor",RuntimeAdmission.WORKER,"time","2026-01-01T10:01:00Z",
            "failureCode","response-shape","reason","private")))),null,2,null);
        var usage=new ArrayList<RunPassport.Usage>();
        for(int i=0;i<4;i++)usage.add(new RunPassport.Usage("qa","api",i==3?"artifact.part":"agent.execute","m",1L,1L,0L,1,"e","OBJECT",
            5,0,0,0,"2026-01-01T10:0"+(2*i)+":00Z",null,Workflow.hash(run+"|t")));
        var result=DispatchReasons.annotate(run,List.of(work),usage);
        assertEquals(List.of("INITIAL","AUTO_RETRY","UNATTRIBUTED","PART"),result.stream().map(RunPassport.Usage::dispatchReason).toList());
        assertEquals("response-shape",result.get(1).previousFailure());
        assertFalse(result.toString().contains("private"));
    }

    @Test void windowsMixedLineEndingsKeepBothCalc8Profiles()throws Exception{
        try(var stream=getClass().getResourceAsStream("/practice/snapshot-transport.json")){
            var pins=json.readTree(stream);
            String current=pins.at("/adapter/1").asText()+"|"+pins.at("/gateway/1").asText()
                +"|"+pins.at("/protocol/0").asText()+"|codex-cli-0.170.0-pilot1|";
            var previous=ProductAdmission.snapshotPredecessors(Workflow.hash(current),"");
            assertTrue(previous.contains("2c12bb4effd2c1b035e4b45e3e71a32bbf0e6f55f1152ea134845b3d055d9de7"));
            assertTrue(previous.contains("7c519c5661bb502e9490a61e2c4fc4af336db5260ffc9c7cd0e9353dc12d5190"));
            assertTrue(ProductAdmission.snapshotPredecessors(Workflow.hash(current),"other").isEmpty());
        }
    }
    @Test void boundSessionDoesNotResendInlineTextOrAllowOffsetBypass()throws Exception{
        var row=new ObjectLedger.Entry("assignment",1,"originalStory","INPUT","inline",Workflow.hash("inline"),List.of());
        try(var session=new MemoryMcp(json,List.of(row),2)){
            session.bound();
            var wire=json.createObjectNode();
            var messages=wire.putArray("messages");
            messages.addObject().put("content","prompt");
            messages.addObject().put("content","{\"originalStory\":\"inline\"}");
            session.attach(wire);
            var file=java.nio.file.Path.of(System.getProperty("user.home"),".sdd-memory-"+wire.at("/messages/0/content").asText().split("[ \n]")[1]);
            String[] parts=java.nio.file.Files.readString(file).split(" ");
            var client=java.net.http.HttpClient.newHttpClient();
            int n=0;
            for(int offset:List.of(0,1,0)){
                var body=json.writeValueAsString(Map.of("jsonrpc","2.0","method","tools/call","id",1,"params",
                    Map.of("name","read_object","arguments",Map.of("id","originalStory","offset",offset,"force",true))));
                var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+parts[0]+"/mcp"))
                    .header("Authorization","Bearer "+parts[1]).POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build();
                var result=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString()).body();
                assertFalse(result.contains("inline"));
                assertTrue(result.contains(List.of("alreadyRead","nextOffset","exhausted").get(n++)),result);
            }
        }
    }

    @Test void traceIsScopedStableAndRejectsAmbiguousIds()throws Exception{
        var a=new ObjectLedger.Entry("model",1,"requirements/R","REQUIREMENT","hidden",Workflow.hash("hidden"),List.of());
        var b=new ObjectLedger.Entry("model",2,"test-plan/T","SCENARIO","test",Workflow.hash("test"),List.of("R","elsewhere"));
        for(String stage:BpmnProductOperations.artifactTypes()){
            var trace=DerivedArtifacts.trace(json,List.of(a,b),stage);
            assertEquals(trace,DerivedArtifacts.trace(json,List.of(b,a),stage));
            String body=trace.getFirst().body();
            assertEquals("test-plan/T",json.readTree(body).at("/objects/0/usedBy/0").asText());
            assertFalse(body.contains("hidden")||body.contains("elsewhere"));
            assertTrue(DerivedArtifacts.trace(json,List.of(a,b,a),stage).isEmpty());
        }
    }
}
