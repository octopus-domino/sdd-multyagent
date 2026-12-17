package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class WorkSessionTest {
    private final ObjectMapper json=new ObjectMapper();
    private ObjectNode input(){
        var original=json.createObjectNode();
        var deps=original.putArray("acceptedDependencies");
        var plan=deps.addObject().put("stepId","test-plan").putArray("nodes");
        for(String id:List.of("SCN_UNIT_SUM","SCN_HTTP","SCN_OTHER")){
            var n=plan.addObject().put("kind","SCENARIO").put("id",id).put("title","Test "+id);
            n.putArray("links").add("REQ_SUM");
            n.put("statement",ModelFacts.render("SCENARIO",json.createObjectNode()
                .put("given","{\"a\":1}").put("when","POST /sum").put("then","HTTP 200 {\"value\":1}")));
        }
        var code=deps.addObject().put("stepId","code");
        code.putObject("files").put("src/main/java/example/App.java","package example;\n@SpringBootApplication\nclass App {}");
        code.putArray("nodes").addObject().put("id","IMPL_SUM").put("kind","IMPLEMENTATION")
            .put("file","src/main/java/example/App.java").putArray("links").add("REQ_SUM");
        deps.addObject().put("stepId","contract-tests").putArray("nodes").addObject().put("kind","CONTRACT_TEST")
            .put("id","CT_HTTP").putArray("links").add("SCN_HTTP");
        original.putObject("providedUnitTests").putArray("DeveloperTest.java").add("SCN_UNIT_SUM");
        return original;
    }
    private ObjectNode wire(){
        var w=json.createObjectNode();
        var m=w.putArray("messages");
        m.addObject().put("content","critical"+ObjectWorkspace.RULES+"role");
        m.addObject().put("content","{\"batch\":4,\"objectTask\":{},\"savedObjects\":{\"nodes\":[\"T\"]}}");
        BoundedBatches.configure(json,w,json.createObjectNode(),false);
        return w;
    }
    @Test void continuationPreservesCoverageAndHidesBodies(){
        var source=input();
        var state=json.createObjectNode();
        state.putObject("nodes").putObject("T").put("kind","AUTOTEST").put("file","T.java").putArray("links").add("SCN_OTHER");
        state.putObject("files").put("T.java","sensitive-test-source");
        var w=wire();
        var rows=new ArrayList<>(ObjectTasks.entries(source));
        var session=new WorkSession(json,"automated-tests",source,"task",false,null);
        int before=w.at("/messages/0/content").asText().length();
        session.prepare(w,state,rows,64000);
        var packet=BpmnReviewFeedback.parse(json,w.at("/messages/1/content").asText());
        assertEquals(4,packet.path("batch").asInt());
        assertEquals(source.get("providedUnitTests"),packet.get("providedUnitTests"));
        assertEquals(1,packet.at("/workSession/unlinked").asInt());
        assertEquals("SCN_HTTP",packet.at("/workSession/focus/0/id").asText());
        assertEquals("code/FILE:src/main/java/example/App.java",packet.at("/workSession/relatedFiles/0").asText());
        assertFalse(w.toString().contains("sensitive-test-source"));
        assertTrue(w.at("/messages/0/content").asText().length()<before);
        assertTrue(w.toString().contains("critical"));
        assertTrue(rows.stream().anyMatch(e->e.id().equals("batchRules")));
        state.withObject("/open").put("T.java","unfinished");
        assertTrue(session.progress(state).contains("SCN_OTHER"));
    }
    @Test void allStagesGetStableIsolatedSessions(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var ids=new ArrayList<String>();
            for(String key:List.of("a","a","b")){
                var w=wire();
                new WorkSession(json,stage,input(),key,false,null).prepare(w,json.createObjectNode(),new ArrayList<>(),64000);
                ids.add(BpmnReviewFeedback.parse(json,w.at("/messages/1/content").asText()).at("/workSession/session").asText());
            }
            assertEquals(ids.get(0),ids.get(1));
            assertNotEquals(ids.get(0),ids.get(2));
        }
    }
    @Test void exactExamplesCompileAndUnspecifiedCasesStayWithAgent(){
        var deps=input().path("acceptedDependencies");
        var plan=TestCompiler.plan(deps,Map.of());
        assertEquals(List.of("SCN_HTTP"),plan.ids());
        assertFalse(plan.complete());
        assertTrue(plan.checks().getFirst().source().contains("mvc.perform(post(\"/sum\")"));
        var links=(com.fasterxml.jackson.databind.node.ArrayNode)deps.at("/2/nodes/0/links");
        links.add("SCN_OTHER").add("SCN_UNIT_SUM");
        var full=TestCompiler.plan(deps,Map.of());
        assertTrue(full.complete());
        var result=full.finish(json,Map.of(),deps,BpmnArtifactProtection.Locks.empty());
        assertEquals(3,BpmnReviewFeedback.parse(json,result.content()).path("files").size());
        ((ObjectNode)deps.at("/1/files")).put("src/main/resources/static/index.html","<form>");
        assertFalse(TestCompiler.plan(deps,Map.of()).complete());
        ((ObjectNode)deps.at("/0/nodes/1")).put("statement","don't guess");
        assertFalse(TestCompiler.plan(deps,Map.of()).ids().contains("SCN_HTTP"));
    }
    @Test void receiptsNeverIncludeContentAndBudgetsAreIndependent(){
        var w=wire();
        String route=TokenLedger.encode("MCP",w,Map.of("toolLimit",8));
        assertFalse(route.contains("critical"));
        var row=new RunPassport.Usage("qa","code","artifact.part","model",10000L,100L,9800L,1,"e",route,500,0,0,0,null,null,"task");
        assertEquals("MCP",row.strategy());
        assertEquals(4,row.packet().batch());
        var usage=DispatchReasons.annotate(UUID.randomUUID(),List.of(),List.of(row));
        assertEquals(row.packet(),usage.getFirst().packet());
        for(var e:Map.of("cacheBudget",9800,"freshBudget",200,"outputBudget",100).entrySet()){
            var limits=Map.of(e.getKey(),e.getValue().toString());
            assertThrows(RunPassport.BudgetPause.class,()->TokenLedger.check(limits,"task",usage));
            TokenLedger.check(limits,"other",usage);
            TokenLedger.check(Map.of(e.getKey(),String.valueOf(e.getValue()+1)),"task",usage);
        }
        assertThrows(IllegalArgumentException.class,()->SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","freshBudget","-1")));
    }
 static class Store implements DocumentAssembly.Store{
  String raw;
  public String load(){return raw;}
  public void save(String s){raw=s;}
 }

 final String rev="codex-cli-0.170.0-pilot1",stage="automated-tests";
 ObjectNode body(){
  var wire=json.createObjectNode().put("max_tokens",8192);
  var m=wire.putArray("messages");
  m.addObject().put("role","system").put("content","root");
  m.addObject().put("role","user").put("content","{\"objectTask\":{\"goal\":\"tests\"}}");
  return wire;
 }
 String binding(String sha){return Workflow.hash("parts-1|"+DocumentAssembly.CHECKPOINT_PROTOCOL+"|"+stage+"|sdet|context|role|"+rev+"|"+sha+"|instruction|MODEL/1|launch|{}");}
 DocumentAssembly.Result run(Store s,ObjectWorkspace.Pin pin,ObjectWorkspace.Send send){
  return ObjectWorkspace.run(json,s,send,body(),binding(pin.sha()),stage,false,"agent.execute",new HashMap<>(),json.createObjectNode(),pin);
 }
 @Test void resumedFourthRequestSurvivesTransportAndBudgetChange()throws Exception{
  JsonNode pins=json.readTree(getClass().getResourceAsStream("/practice/snapshot-transport.json"));
  String current=Workflow.hash(pins.at("/adapter/1").asText()+"|"+pins.at("/gateway/1").asText()+"|"+pins.at("/protocol/0").asText()+"|"+rev+"|");
  var prior=new HashMap<String,String>();
  for(var sha:ProductAdmission.snapshotPredecessors(current,""))prior.put(sha,binding(sha));
  for(var start:List.of(current,"2c12bb4effd2c1b035e4b45e3e71a32bbf0e6f55f1152ea134845b3d055d9de7","7c519c5661bb502e9490a61e2c4fc4af336db5260ffc9c7cd0e9353dc12d5190")){
   var store=new Store();int[] calls={0};
   assertThrows(RunPassport.BudgetPause.class,()->run(store,new ObjectWorkspace.Pin(rev,start,Map.of()),(r,op,w)->{
    String response=switch(++calls[0]){
     case 1->"{\"meta\":{\"title\":\"Autotests\",\"summary\":\"Test suite\",\"apiChange\":\"NONE\"},\"nodes\":[{\"id\":\"TEST_A\",\"kind\":\"AUTOTEST\",\"title\":\"A\",\"file\":\"src/test/java/ATest.java\",\"statement\":\"first\",\"links\":[\"SCN_HTTP\"]}],\"done\":false}";
     case 2->"{\"files\":{\"src/test/java/ATest.java\":\"class ATest {}\"},\"done\":false}";
     case 3->"{\"chunks\":[{\"file\":\"src/test/java/BTest.java\",\"text\":\"class BTest {\",\"last\":false}],\"done\":false}";
     default->throw new RunPassport.BudgetPause("operation-token-limit");
    };
    return new DocumentAssembly.Reply(response,rev,start);
   }));
   String before=store.raw;
   assertEquals(3,json.readTree(before).path("filled").asInt());
   var pin=new ObjectWorkspace.Pin(rev,current,prior);
   assertEquals("bpmn-assembly-active",assertThrows(ApiError.class,()->ObjectWorkspace.run(json,store,(r,o,w)->fail(),body(),"changed",stage,false,"agent.execute",new HashMap<>(),json.createObjectNode(),new ObjectWorkspace.Pin(rev,current,Map.of()))).code());
   assertEquals(before,store.raw);
   int[] count={0};
   var result=run(store,pin,(r,op,w)->{
    assertEquals("artifact.part",op);count[0]++;
    var source=input();
    w.plan(r,source,"task",new ArrayList<>(),64000);
    var packet=BpmnReviewFeedback.parse(json,r.at("/messages/1/content").asText());
    assertEquals(4,packet.path("batch").asInt());
    assertEquals(source.path("providedUnitTests"),packet.get("providedUnitTests"));
    assertEquals("SCN_OTHER",packet.at("/workSession/focus/0/id").asText());
    assertTrue(packet.has("savedObjects"));
    assertTrue(packet.toString().contains("TEST_A"));
    assertTrue(packet.toString().contains("BTest.java"));
    return new DocumentAssembly.Reply("{\"chunks\":[{\"file\":\"src/test/java/BTest.java\",\"text\":\"}\",\"last\":true}],\"nodes\":[{\"id\":\"TEST_B\",\"kind\":\"AUTOTEST\",\"title\":\"B\",\"file\":\"src/test/java/BTest.java\",\"statement\":\"second\",\"links\":[\"SCN_OTHER\"]}],\"done\":true}",rev,current);
   });
   assertEquals(1,count[0]);assertEquals(3,result.resumed());
   var doc=json.readTree(result.content());
   assertEquals("first",doc.at("/nodes/0/statement").asText());
   assertEquals("class ATest {}",doc.path("files").path("src/test/java/ATest.java").asText());
   assertEquals("class BTest {}",doc.path("files").path("src/test/java/BTest.java").asText());

  }
 }
 @Test void mixedDraftOnlyDelegatesRemainingScenarios()throws Exception{
    var source=input();
    var compiled=TestCompiler.plan(source.path("acceptedDependencies"),Map.of());
    var store=new Store();
    var result=ObjectWorkspace.run(json,store,(r,op,w)->{
        w.plan(r,source,"task",new ArrayList<>(),64000);
        var packet=BpmnReviewFeedback.parse(json,r.at("/messages/1/content").asText());
        assertEquals("SCN_HTTP",packet.at("/compiledTests/0").asText());
        assertEquals(1,packet.at("/workSession/unlinked").asInt());
        assertEquals("SCN_OTHER",packet.at("/workSession/focus/0/id").asText());
        assertFalse(packet.toString().contains("import org.junit"));
        return new DocumentAssembly.Reply("""
            {"meta":{"title":"Autotests","summary":"Test suite","apiChange":"NONE"},
             "nodes":[{"id":"TEST_B","kind":"AUTOTEST","title":"B","file":"src/test/java/BTest.java","statement":"other","links":["SCN_OTHER"]}],
             "files":{"src/test/java/BTest.java":"class BTest {}"},"done":true}
            """,rev,"hash");
    },body(),"binding",stage,false,"agent.execute",new HashMap<>(),json.createObjectNode(),null,null,false,false,Set.of(),compiled);
    var doc=json.readTree(result.content());
    assertEquals(2,doc.path("files").size());
    var generated=compiled.checks().getFirst();
    assertEquals(generated.source(),doc.path("files").path(generated.path()).asText());
 }
}
