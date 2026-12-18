package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

class ProductContextTest {
    final ObjectMapper json=new ObjectMapper();
    final BpmnProductEvidence evidence=new BpmnProductEvidence(json);
    final List<Work> history=new ArrayList<>();
    final UUID knowledge=UUID.randomUUID();
    static final String POLICY="COMPACT";
    final String scope=Workflow.hash(UUID.randomUUID().toString());
    Work work(String op,Map<String,Object> result){
        var work=new Work(UUID.randomUUID().toString(),"step",op,"AGENT","role","COMPLETE",Map.of(),"",result,"worker");
        history.add(work);
        return work;
    }
    void pin(){
        work("knowledge.pin",Map.of("contextPackage",knowledge.toString(),"_sdd",Map.of("storySettings",
            Map.of("contextMode",POLICY,"strategy","OBJECT","mcpReads","8"))));
    }
    String produce(String stage,String value){
        var doc=json.createObjectNode().put("stepId",stage).put("title",stage).put("summary","summary");
        doc.putArray("nodes").addObject().put("kind","TASK").put("id","ID_"+stage).put("statement",value).putArray("links");
        doc.putObject("files").put("same.txt",value).put(value+".txt",value);
        work("agent.execute",Map.of("artifact",doc.toString(),"_sdd",Map.of("artifactType",stage,
            "inference",Map.of("sessionTicket","private-ticket","dialog","private-conversation"))));
        return doc.toString();
    }
    void accept(String stage,String value){
        var deps=evidence.hashes(evidence.dependencies(history,stage));
        var doc=produce(stage,value);
        work("artifact.accept",Map.of("artifactRevision",doc,"_sdd",Map.of("artifactType",stage,
            "artifactSha256",Workflow.hash(doc),"dependencies",deps)));
    }
    SharedStoryContext snapshot(String stage){
        return SharedStoryContext.snapshot(json,evidence,history,knowledge,stage);
    }
    @Test void allStagesAndOldDraftBindings(){
        pin();
        var stages=new ArrayList<>(BpmnArtifactPolicy.current().dependencies("release-review"));
        stages.add("release-review");
        assertEquals(BpmnProductOperations.artifactTypes(),new HashSet<>(stages));
        var accepted=new HashSet<String>();
        for(String stage:stages){
            var context=snapshot(stage);
            var prior=new SharedStoryContext(context.policy(),context.revision(),context.board());
            assertEquals(json.valueToTree(prior),json.valueToTree(context));
            assertEquals(prior.modelBoard(),context.modelBoard());
            assertEquals(accepted,context.product().stages());
            var rows=context.product().extend(json,scope,List.of(),new HashMap<>());
            for(String type:accepted)assertTrue(rows.stream().anyMatch(e->e.stage().equals(type)&&
                e.id().equals("FILE:same.txt")&&e.body().equals(type)));
            assertFalse(rows.toString().contains("private-"));
            assertFalse(rows.stream().anyMatch(e->e.stage().equals(stage)));
            accept(stage,stage);accepted.add(stage);
        }
    }
    @Test void deltaAndStaleDependencies(){
        pin();accept("requirements","one");accept("implementation-plan","old");
        var old=snapshot("architecture").product();
        accept("requirements","two");
        var next=snapshot("implementation-plan").product();
        assertNotEquals(old.digest(),next.digest());
        var available=ProductContext.select(json,evidence,history,"architecture");
        assertEquals(Set.of("requirements"),available.stages());
        var rows=next.extend(json,scope,List.of(),new HashMap<>());
        var delta=rows.stream().filter(e->e.id().equals("DELTA:requirements")).findFirst().orElseThrow().body();
        assertTrue(delta.contains("FILE:one.txt")&&delta.contains("FILE:two.txt")&&delta.contains("FILE:same.txt"));
        assertTrue(rows.stream().noneMatch(e->e.body().equals("one")));
        assertTrue(old.extend(json,scope,List.of(),new HashMap<>()).stream().anyMatch(e->e.body().equals("one")));
        produce("requirements","rejected");
        assertFalse(ProductContext.select(json,evidence,history,"architecture").available());
    }
    @Test void unscopedCallsKeepOnlyAlreadyGrantedObjects(){
        pin();accept("requirements","approved");
        var product=snapshot("implementation-plan").product();
        var granted=List.of(new ObjectLedger.Entry("assignment",1,"workOrder","INPUT","task","hash",List.of()));
        var metrics=new HashMap<String,Object>();
        for(String absent:Arrays.asList(null,"","  ")){
            assertSame(granted,product.extend(json,absent,granted,metrics));
            assertTrue(metrics.isEmpty());
        }
    }
    @Test void cacheIsScopedAndImmutable(){
        pin();accept("requirements","approved");
        var view=snapshot("implementation-plan").product();
        var metrics=new HashMap<String,Object>();
        var rows=view.extend(json,scope,List.of(),metrics);
        assertEquals(0,metrics.get("productCacheHits"));
        var file=rows.stream().filter(e->e.kind().equals("FILE")).findFirst().orElseThrow();
        assertThrows(UnsupportedOperationException.class,()->file.links().add("bad"));
        var second=view.extend(json,scope,List.of(file),metrics);
        assertEquals(1,metrics.get("productCacheHits"));
        assertEquals(rows.size(),second.size());
        view.extend(json,scope+"other",List.of(),metrics);
        assertEquals(0,metrics.get("productCacheHits"));
        assertThrows(IllegalStateException.class,()->view.extend(json,scope,List.of(new ObjectLedger.Entry(
            file.stage(),1,file.id(),file.kind(),"tampered","bad",List.of())),metrics));
    }
    private final HttpClient client=HttpClient.newHttpClient();
    HttpResponse<String> send(String[] auth,String secret,String tool,Map<String,?> args)throws Exception{
        var payload=json.writeValueAsString(Map.of("jsonrpc","2.0","id",1,"method","tools/call",
            "params",Map.of("name",tool,"arguments",args)));
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+auth[0]+"/mcp"))
            .header("Authorization","Bearer "+secret).POST(HttpRequest.BodyPublishers.ofString(payload)).build(),HttpResponse.BodyHandlers.ofString());
    }
    String[] attach(MemoryMcp channel)throws Exception{
        var wire=json.createObjectNode();
        wire.putArray("messages").addObject().put("content","prompt");
        channel.bound();channel.attach(wire);
        String name=wire.at("/messages/0/content").asText().split("[ \\n]")[1];
        return Files.readString(Path.of(System.getProperty("user.home"),".sdd-memory-"+name)).split(" ");
    }
    @Test void differentRolesShareDataButNotGrantsOrDeliveryHistory()throws Exception{
        pin();accept("requirements","approved");accept("implementation-plan","planned");
        var product=snapshot("architecture").product();
        var args=Map.of("stage","requirements","id","FILE:same.txt");
        try(var author=new MemoryMcp(json,product.extend(json,scope,List.of(),new HashMap<>()),8);
            var reviewer=new MemoryMcp(json,product.extend(json,scope,List.of(),new HashMap<>()),8)){
            var a=attach(author);var b=attach(reviewer);
            assertEquals(403,send(b,a[1],"read_object",args).statusCode());
            assertTrue(send(a,a[1],"read_object",Map.of("stage","catalog","id","INDEX")).body().contains("implementation-plan"));
            assertTrue(send(a,a[1],"read_object",args).body().contains("approved"));
            assertTrue(send(a,a[1],"read_object",args).body().contains("alreadyRead"));
            assertTrue(reviewer.deliveredStages().isEmpty());
            assertEquals(Set.of("requirements","catalog"),author.deliveredStages());
            assertTrue(send(b,b[1],"read_object",args).body().contains("approved"));
            assertEquals(Set.of("requirements"),reviewer.deliveredStages());
            assertTrue(send(b,b[1],"read_object",Map.of("id","FILE:same.txt")).body().contains("ambiguous"));
            assertTrue(send(b,b[1],"read_object",Map.of("stage","implementation-plan","id","FILE:same.txt")).body().contains("planned"));
            assertTrue(json.readTree(send(b,b[1],"stage_objects",args).body()).at("/result/isError").asBoolean());
        }
    }
    private JsonNode control(String[] auth,String method,String ticket,List<String> pages)throws Exception{
        var payload=json.writeValueAsString(Map.of("jsonrpc","2.0","id",1,"method","sdd/"+method,"params",
            Map.of("mode","resume","ticket",ticket,"pages",pages,"omitted",1500)));
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+auth[0]+"/mcp"))
            .header("Authorization","Bearer "+auth[1]).POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        return json.readTree(client.send(req,HttpResponse.BodyHandlers.ofString()).body()).path("result");
    }
    private ObjectLedger.Entry page(int revision,String text){
        return new ObjectLedger.Entry("code",revision,"FILE:A.java","FILE",text,Workflow.hash(text),List.of());
    }
    @Test void previousPageNeedsConfirmedTurnAndExactVersionAndStillAllowsReread()throws Exception{
        var source="x".repeat(3500)+"TAIL";
        var args=Map.of("stage","code","id","FILE:A.java");
        var required=new ObjectLedger.Entry("assignment",1,"requiredReview","INPUT","REMARK",Workflow.hash("REMARK"),List.of());
        var approved=Set.of("code");
        var ticket=Workflow.hash("first");
        List<String> pages;
        try(var channel=new MemoryMcp(json,List.of(page(1,source),required),6)){
            channel.authorizeHistory(ticket,approved);
            var auth=attach(channel);
            assertTrue(send(auth,auth[1],"read_object",args).body().contains("xxx"));
            assertTrue(send(auth,auth[1],"read_object",Map.of("id","requiredReview")).body().contains("REMARK"));
            var result=control(auth,"receipt",ticket,List.of());
            assertEquals(1,result.path("pages").size());
            pages=List.of(result.at("/pages/0").asText());
        }
        for(var entry:List.of(page(1,source),page(2,source),page(1,"NEW"))){
            try(var channel=new MemoryMcp(json,List.of(entry,required),6)){
                var next=Workflow.hash("second");
                channel.authorizeHistory(next,approved);
                var auth=attach(channel);
                assertFalse(control(auth,"recall",ticket,pages).path("ok").asBoolean());
                assertTrue(control(auth,"recall",next,pages).path("ok").asBoolean());
                assertFalse(control(auth,"recall",next,pages).path("ok").asBoolean());
                var text=send(auth,auth[1],"read_object",args).body();
                if(entry.version()==1&&source.equals(entry.body())){
                    assertTrue(text.contains("previousTurn")&&!text.contains("xxx"));
                    assertTrue(send(auth,auth[1],"read_object",Map.of("id","FILE:A.java","offset",3500)).body().contains("TAIL"));
                    assertTrue(send(auth,auth[1],"read_object",Map.of("id","FILE:A.java","force",true)).body().contains("xxx"));
                    var report=control(auth,"receipt",next,List.of());
                    assertEquals(1,report.path("hits").asInt());
                    assertEquals(3500,report.path("bytes").asInt());
                }else assertTrue(text.contains(entry.body().substring(0,3))&&!text.contains("previousTurn"));
                assertTrue(send(auth,auth[1],"read_object",Map.of("id","requiredReview")).body().contains("REMARK"));
            }
        }
    }
}
