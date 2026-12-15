package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class ObjectWorkspaceTest {
    private final ObjectMapper json=new ObjectMapper();
    private static class Store implements DocumentAssembly.Store{
        String raw;
        public String load(){return raw;}
        public void save(String value){raw=value;}
    }
    private ObjectNode request(){
        var body=json.createObjectNode().put("max_tokens",8192);
        var rows=body.putArray("messages");
        rows.addObject().put("role","system").put("content","root");
        rows.addObject().put("role","user").put("content","{}");
        return body;
    }
    private DocumentAssembly.Reply reply(String content){return new DocumentAssembly.Reply(content,"v","sha");}
    private static final String START="""
        {"meta":{"title":"Title","summary":"Summary","apiChange":"NONE"},
        "nodes":[{"id":"OBJ_A","kind":"REVIEW","title":"Review","statement":"first","links":[]}]}
        """;
    private DocumentAssembly.Result run(Store store,ObjectWorkspace.Send send){
        return ObjectWorkspace.run(json,store,send,request(),"pin","api",false,"agent.execute",new HashMap<>());
    }
    @Test void allStagesRenderFromBatches()throws Exception{
        var stages=BpmnProductOperations.artifactTypes();
        assertEquals(16,stages.size());
        for(String stage:stages){
            var result=ObjectWorkspace.run(json,new Store(),(req,op,w)->{
                assertEquals(1,w.stage(START));
                return reply("{\"done\":true}");
            },request(),"pin",stage,false,"agent.execute",new HashMap<>());
            var doc=json.readTree(result.content());
            assertEquals(stage,doc.path("stepId").asText());
            assertEquals("first",doc.at("/nodes/0/statement").asText());
            assertEquals(7,doc.size());
        }
    }
    @Test void crashResumesOnlyMissingObjectsAndReassemblesJson()throws Exception{
        Store store=new Store();
        assertThrows(IllegalStateException.class,()->run(store,(req,op,w)->{
            if(op.equals("artifact.part"))throw new IllegalStateException("offline");
            w.stage(START);
            return reply("""
                {"sections":[{"file":"openapi.json","path":["components","schemas","Data"],"value":{"maximum":0.1234567890123456789}}],"done":false}
                """);
        }));
        String saved=store.raw;
        assertNotNull(saved);
        assertThrows(ApiError.class,()->ObjectWorkspace.run(json,store,(r,o,w)->fail(),request(),"other","api",false,"agent.execute",new HashMap<>()));
        assertEquals(saved,store.raw);
        var result=run(store,(req,op,w)->{
            assertEquals("artifact.part",op);
            assertTrue(req.toString().contains("OBJ_A"));assertFalse(req.toString().contains("first"));
            assertEquals(2,w.entries(1).size());
            return reply("""
                {"sections":[{"file":"openapi.json","path":["paths","/one","get"],"value":{"operationId":"one"}}],"done":true}
                """);
        });
        String file=json.readTree(result.content()).at("/files/openapi.json").asText();
        assertTrue(file.contains("0.1234567890123456789"));
        assertEquals("one",json.readTree(file).at("/paths/~1one/get/operationId").asText());
        assertEquals(1,result.resumed());
    }
    @Test void rejectsDuplicateKeysUnfinishedSourcesAndForeignFields(){
        for(String raw:List.of("""
            {"files":{"../foo":"bar"},"done":true}
            ""","""
            {"chunks":[{"file":"Main.java","text":"class A","last":false}],"done":true}
            ""","""
            {"fields":{"title":"forged"},"done":true}
            ""","""
            {"meta":{"title":"duplicate"},"done":true}
            ""","""
            {"sections":[{"file":"a.json","path":["a"],"value":1},{"file":"a.json","path":["a"],"value":2}],"done":true}
            """)){
            Store store=new Store();
            assertThrows(ApiError.class,()->run(store,(req,op,w)->{w.stage(START);return reply(raw);}));
            assertNull(store.raw);
        }
    }
    @Test void rendersPatchAndStreamsLongFile()throws Exception{
        var result=ObjectWorkspace.run(json,new Store(),(req,op,w)->reply(json.createObjectNode()
            .put("done",op.equals("artifact.part")).set("chunks",json.createArrayNode().add(json.createObjectNode()
                .put("file","Example.java").put("text","x".repeat(9000)).put("last",op.equals("artifact.part")))).toString()),
            request(),"pin","code",true,"agent.rework",new HashMap<>());
        var patch=json.readTree(result.content());
        assertEquals(18000,patch.at("/files/Example.java").asText().length());
        assertTrue(patch.path("fields").isObject());assertFalse(patch.has("stepId"));
    }
    @Test void requiresMcpAndProjectsLargeFilesWithoutChangingPinnedInput(){
        assertThrows(IllegalArgumentException.class,()->SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","OBJECT")));
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","8"));
        var data=json.createObjectNode();
        data.putArray("acceptedDependencies").addObject().put("stepId","api").putObject("files").put("openapi.json","X".repeat(25000));
        var original=data.deepCopy();
        var body=request();
        ContextManager.prepare(new SharedStoryContext(policy,"v",Map.of()),body,data,"developer",false);
        assertTrue(body.toString().contains("FILE:openapi.json"));
        assertFalse(body.toString().contains("X".repeat(1024)));
        assertEquals(25000,original.at("/acceptedDependencies/0/files/openapi.json").asText().length());
    }
    @Test void pointerPatchPreservesUntouchedBytesAndBounds()throws Exception{
        String raw="{ \"maximum\": 0.123456789012345678900, \"example\": 2 }";
        var result=ObjectWorkspace.run(json,new Store(),(req,op,w)->reply("""
            {"replacements":[{"file":"openapi.json","pointer":"/example","value":3}],"done":true}
            """),request(),"pin","api",true,"agent.rework",new HashMap<>(),json.createObjectNode().put("openapi.json",raw));
        assertEquals(raw.replace(": 2",": 3"),json.readTree(result.content()).at("/files/openapi.json").asText());
    }
}
