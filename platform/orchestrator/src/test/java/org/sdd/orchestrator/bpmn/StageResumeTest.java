package org.sdd.orchestrator.bpmn;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** Transport-level regression. The synthetic payload is opaque to the checkpoint store.
 * Stage-specific document validators run separately after assembly. */
class StageResumeTest {
    static class Store implements DocumentAssembly.Store{
        String raw;
        public String load(){return raw;}
        public void save(String s){raw=s;}
    }
    final ObjectMapper json=new ObjectMapper();
    final String rev="codex-cli-0.170.0-pilot1";
    private String stage;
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
    @Test void resumesEveryStageAcrossApprovedAdapters()throws Exception{
        assertTrue(BpmnProductOperations.artifactTypes().size()>=16);
        for(String type:new TreeSet<>(BpmnProductOperations.artifactTypes())){
            stage=type;
            try{ resume(); } catch(AssertionError|Exception e){throw new AssertionError(type,e);}
        }
    }
    private void resume()throws Exception{
        JsonNode pins=json.readTree(getClass().getResourceAsStream("/practice/snapshot-transport.json"));
        for(var adapter:pins.required("adapter"))
            for(var gateway:pins.required("gateway"))
                for(var protocol:pins.required("protocol"))
                    resume(Workflow.hash(adapter.asText()+"|"+gateway.asText()+"|"+protocol.asText()+"|"+rev+"|"));
    }
    private void resume(String current)throws Exception{
        var prior=new HashMap<String,String>();
        for(var sha:ProductAdmission.snapshotPredecessors(current,""))prior.put(sha,binding(sha));
        assertFalse(prior.isEmpty());
        var versions=new TreeSet<>(prior.keySet());
        versions.add(current);
        for(var start:versions){
            var store=new Store();int[] calls={0};
            assertThrows(RunPassport.BudgetPause.class,()->run(store,new ObjectWorkspace.Pin(rev,start,Map.of()),(r,op,w)->{
                String response=switch(++calls[0]){
                    case 1->"{\"meta\":{\"title\":\"Autotests\",\"summary\":\"Test suite\",\"apiChange\":\"NONE\"},\"nodes\":[{\"id\":\"TEST_A\",\"kind\":\"TEST\",\"title\":\"A\",\"statement\":\"first\",\"links\":[]}],\"done\":false}";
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
                var packet=BpmnReviewFeedback.parse(json,r.at("/messages/1/content").asText());
                assertEquals(4,packet.path("batch").asInt());
                assertTrue(packet.has("savedObjects"));
                assertTrue(packet.toString().contains("TEST_A"));
                assertTrue(packet.toString().contains("BTest.java"));
                return new DocumentAssembly.Reply("{\"chunks\":[{\"file\":\"src/test/java/BTest.java\",\"text\":\"}\",\"last\":true}],\"done\":true}",rev,current);
            });
            assertEquals(1,count[0]);assertEquals(3,result.resumed());
            var doc=json.readTree(result.content());
            assertEquals("first",doc.at("/nodes/0/statement").asText());
            assertEquals("class ATest {}",doc.path("files").path("src/test/java/ATest.java").asText());
            assertEquals("class BTest {}",doc.path("files").path("src/test/java/BTest.java").asText());
            assertEquals(4,result.parts());
            assertEquals(stage,doc.path("stepId").asText());
        }
    }

    @Test void mixedAnswerKeepsOnlyIndependentGroupsAndRequiresMissingFile()throws Exception{
        for(var type:BpmnProductOperations.artifactTypes()){
            stage=type;
            var store=new Store();
            var pin=new ObjectWorkspace.Pin(rev,"sha",Map.of());
            int[] calls={0};
            var failure=assertThrows(ApiError.class,()->run(store,pin,(r,o,w)->new DocumentAssembly.Reply(++calls[0]==1?"""
                {"meta":{"title":"Task","summary":"Summary","apiChange":"NONE"},"nodes":[{"id":"TEST_A","kind":"TEST","title":"A","statement":"first","links":[]}],"done":false}
                """:"""
                {"batches":[{"files":{"A.java":"class A {}"}},{"chunks":[{"file":"B.java","text":"class B {","last":false},{"file":"B.java","text":"}","last":4}]},{"files":{"C.java":"class C {}"}}],"done":true}
                """,rev,"sha")));
            assertEquals("bpmn-assembly-object-format-last-at-2-chunks-1",failure.code());
            assertTrue(AssemblyFormat.hint(failure.code()).contains("chunks[1]"));
            var cache=json.readTree(store.raw);
            var draft=json.readTree(cache.get("draft").asText());
            assertEquals("class A {}",draft.at("/files/A.java").asText());
            assertEquals("class C {}",draft.at("/files/C.java").asText());
            assertFalse(draft.path("open").has("B.java"));
            assertTrue(draft.path("pendingRepair").has("FILE:B.java"));
            var result=run(store,pin,(r,o,w)->{
                assertTrue(r.at("/messages/1/content").asText().contains("REPAIR:FILE:B.java"));
                return new DocumentAssembly.Reply("""
                    {"chunks":{"file":"B.java","text":"class B {}","last":"true"},"done":"true"}
                    """,rev,"sha");
            });
            assertEquals(2,result.resumed());
            assertEquals(3,json.readTree(result.content()).path("files").size());
            assertFalse(result.content().contains("pendingRepair"));
        }
    }
    @Test void fileListConversionDoesNotCollapseConflictingEntries()throws Exception{
        var item=json.createObjectNode().put("file","a.js").put("text","x");
        var frame=json.createObjectNode();
        frame.putArray("files").add(item);
        AssemblyFormat.normalize(frame);
        assertEquals("x",frame.at("/files/a.js").asText());
        frame.putArray("files").add(item).add(item.deepCopy().put("text","y"));
        AssemblyFormat.normalize(frame);
        assertTrue(frame.get("files").isArray());
    }
}
