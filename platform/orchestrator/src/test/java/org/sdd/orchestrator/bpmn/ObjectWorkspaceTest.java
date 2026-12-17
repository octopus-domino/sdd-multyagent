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
    @Test void addressedContinuationUsesPrivateCheckpointAcrossAllStages() throws Exception {
        for(var type:BpmnProductOperations.artifactTypes()){
            var body=request();
            var data=json.createObjectNode().put("artifactType",type).put("originalStory","private source".repeat(300));
            data.putObject("workOrder").put("task","task1");
            var dep=data.putArray("acceptedDependencies").addObject().put("stepId","source");
            for(int i=0;i<5;i++)dep.withArray("nodes").addObject().put("kind","TASK").put("id","TASK_"+i)
                .put("statement","full statement").put("title","task").putArray("links");
            var allowed=data.deepCopy();
            var context=new SharedStoryContext(SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","16")),"rev",Map.of());
            ContextManager.prepare(context,body,data,"lead",false);
            assertFalse(body.toString().contains("full statement"));
            assertTrue(body.toString().contains("TASK_4"));
            assertTrue(ObjectTasks.entries(allowed).stream().anyMatch(e->e.id().equals("originalStory")&&e.body().startsWith("private source")));
            var store=new Store();
            assertThrows(IllegalStateException.class,()->ObjectWorkspace.run(json,store,(req,op,w)->{
                if(op.equals("artifact.part"))throw new IllegalStateException("interrupted");
                w.stage(START);
                return reply("""
                    {"next":{"goal":"Write B","ids":["OBJ_B"]},"done":false}
                    """);
            },body,"pin",type,false,"agent.execute",new HashMap<>()));
            var result=ObjectWorkspace.run(json,store,(req,op,w)->{
                var packet=req.at("/messages/1/content").asText();
                assertFalse(packet.contains("TASK_4"));
                assertTrue(packet.contains("OBJ_A")&&packet.contains("Write B")&&packet.contains("OBJ_B"));
                return reply("""
                    {"nodes":[{"id":"OBJ_B","kind":"REVIEW","title":"B","statement":"next item","links":[]}],"done":true}
                    """);
            },body,"pin",type,false,"agent.execute",new HashMap<>());
            assertFalse(json.readTree(result.content()).has("next"));
            assertEquals(2,json.readTree(result.content()).path("nodes").size());
        }
    }

    @Test void objectReviewInvalidatesTransitiveLinksFilesAndGlobalChanges() throws Exception {
        var before=(ObjectNode)json.readTree("""
            {"nodes":[{"id":"A","links":["B"],"statement":"1"},{"id":"B","links":["C"]},
            {"id":"C","links":[],"file":"x"},{"id":"D","links":[],"file":"x"},{"id":"E","links":[]},{"id":"F","links":[]}],"files":{"x":"ok"}}
            """);
        var after=before.deepCopy();
        ((ObjectNode)after.at("/nodes/0")).put("statement","2");
        assertEquals(Set.of("E"),IncrementalReview.retained(before,after,Set.of("F")).keySet());
        after.put("summary","changed");
        assertTrue(IncrementalReview.retained(before,after,Set.of()).isEmpty());
    }
    @Test void immediateMcpCheckpointSurvivesTimeoutAndTransportUpgrade() throws Exception {
        var store=new Store();
        var missing=json.missingNode();
        var old=new ObjectWorkspace.Pin("v","sha",null,null);
        assertThrows(IllegalStateException.class,()->ObjectWorkspace.run(json,store,(req,op,w)->{
            w.stage(START);
            assertNotNull(store.raw);
            String first=store.raw;
            assertEquals(1,w.stage(START));
            assertEquals("bpmn-assembly-object-conflict",assertThrows(ApiError.class,()->w.stage(START.replace("first","conflict"))).code());
            assertEquals(first,store.raw);
            throw new IllegalStateException("adapter timeout");
        },request(),"first binding","test-plan",false,"agent.execute",new HashMap<>(),missing,old));
        var pin=new ObjectWorkspace.Pin("v","new","first binding","sha");
        var result=ObjectWorkspace.run(json,store,(req,op,w)->{
            assertEquals("artifact.part",op);
            assertTrue(req.toString().contains("OBJ_A"));
            return new DocumentAssembly.Reply("""
                {"done":true,"next":{"obsolete":true},"schemaVersion":"1.0","stepId":"test-plan",
                "nodes":[{"id":"OBJ_B","kind":"REVIEW","title":"B","statement":"B","links":[]}]}
                ""","v","new");
        },request(),"new binding","test-plan",false,"agent.execute",new HashMap<>(),missing,pin);
        assertEquals(2,json.readTree(result.content()).path("nodes").size());
        assertEquals("new",result.sha());
    }

    @Test void exactReplaysAreSafeAndDoNotCreateAnotherRound(){
        assertDoesNotThrow(()->run(new Store(),(req,op,w)->{
            w.stage(START);
            return reply(START.strip().replaceFirst("}$",",\"done\":true}"));
        }));
        var store=new Store();
        assertEquals("bpmn-assembly-object-stalled",assertThrows(ApiError.class,()->run(store,(req,op,w)->{
            if(op.equals("agent.execute"))w.stage(START);
            return reply("{\"done\":false}");
        })).code());
    }

    @Test void earlyDoneRequestsOnlyMissingMetadataAcrossAllStages()throws Exception{
        for(String type:BpmnProductOperations.artifactTypes()){
            var store=new Store();
            int[] calls={0};
            var result=ObjectWorkspace.run(json,store,(req,op,w)->{
                if(++calls[0]==1){
                    w.stage(START.replace(",\"apiChange\":\"NONE\"",""));
                    assertEquals(List.of("meta.apiChange"),w.stagedMissing());
                    return reply("{\"done\":true}");
                }
                assertEquals(2,calls[0]);
                assertTrue(store.raw.contains("OBJ_A"));
                var packet=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
                assertTrue(packet.path("completionRequest").asBoolean());
                assertEquals("[\"meta.apiChange\"]",packet.path("missingRequired").toString());
                return reply("{\"apiChange\":\"NONE\",\"done\":true}");
            },request(),"pin",type,false,"agent.execute",new HashMap<>());
            var doc=json.readTree(result.content());
            assertEquals(7,doc.size());
            assertEquals(1,doc.path("nodes").size());
            assertEquals("NONE",doc.path("apiChange").asText());
        }
    }
    @Test void missingNodesSurviveInterruptedCompletion()throws Exception{
        var store=new Store();
        assertThrows(IllegalStateException.class,()->run(store,(req,op,w)->{
            if(op.equals("artifact.part"))throw new IllegalStateException("interrupted");
            return reply("{\"meta\":{\"title\":\"T\",\"summary\":\"S\",\"apiChange\":\"NEW\"},\"done\":true}");
        }));
        var result=run(store,(req,op,w)->{
            var packet=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
            assertTrue(packet.path("completionRequest").asBoolean());
            assertEquals("[\"nodes\"]",packet.path("missingRequired").toString());
            return reply("{\"nodes\":[{\"id\":\"OBJ_A\",\"statement\":\"s\",\"links\":[]}],\"done\":true}");
        });
        assertEquals("NEW",json.readTree(result.content()).path("apiChange").asText());
    }
    @Test void repeatedPrematureDoneStopsWithExactMissingFields(){
        var store=new Store();
        int[] calls={0};
        var failure=assertThrows(ApiError.class,()->run(store,(req,op,w)->{
            assertTrue(++calls[0]<=2);
            return reply("{\"title\":\"T\",\"done\":true}");
        }));
        assertEquals("bpmn-assembly-object-missing-summary-apichange-nodes",failure.code());
        assertEquals(2,calls[0]);
        assertNotNull(store.raw);
    }

    private String edit(String before,String after){
        return json.valueToTree(Map.of("file","src/main.js","before",before,"after",after)).toString();
    }
    @Test void codeReworkUsesExactAnchorsAndResumesWithoutResendingTheFile()throws Exception{
        var store=new Store();
        String header="// Калькулятор\r\n"+" ".repeat(20000);
        var base=json.createObjectNode().put("src/main.js",header+"const n=1;\r\nreturn n;");
        String first="{\"textEdits\":["+edit("return n;","return n+1;")+"]}";
        assertThrows(IllegalStateException.class,()->ObjectWorkspace.run(json,store,(req,op,w)->{
            w.stage(first);
            throw new IllegalStateException("interrupted");
        },request(),"p","code",true,"agent.execute",new HashMap<>(),base,new ObjectWorkspace.Pin("v","sha",Map.of())));
        assertFalse(store.raw.contains(header));
        var result=ObjectWorkspace.run(json,store,(req,op,w)->{
            assertEquals("artifact.part",op);
            assertTrue(w.entries(1).stream().anyMatch(e->e.body().endsWith("return n+1;")));
            return reply("{\"textEdits\":["+edit("const n=1;","const n=2;")+"],\"done\":true}");
        },request(),"p","code",true,"agent.execute",new HashMap<>(),base);
        assertEquals(header+"const n=2;\r\nreturn n+1;",json.readTree(result.content()).path("files").path("src/main.js").asText());
        assertTrue(base.path("src/main.js").asText().endsWith("return n;"));
    }
    @Test void rejectAmbiguousOverlappingOrMixedSourceEdits(){
        var base=json.createObjectNode().put("src/main.js","abc abc xyz");
        for(String fields:List.of(edit("abc","a"),edit("missing","x"),edit("xyz","x")+","+edit("yz","z"),
                edit("xyz","x")+"],\"files\":{\"src/main.js\":\"new\"},\"chunks\":[")){
            assertThrows(ApiError.class,()->ObjectWorkspace.run(json,new Store(),(req,op,w)->
                reply("{\"textEdits\":["+fields+"],\"done\":true}"),request(),"p","code",true,"agent.execute",new HashMap<>(),base));
        }
    }

    private ReworkReview review(String target,String message){
        var scope=new BpmnReviewFeedback.Scope("base","lead","operator",
            List.of(new BpmnReviewFeedback.Remark(target,message)),false);
        return new ReworkReview(json,scope,null,null,json.createObjectNode(),0,"task");
    }
    private static final String RESPONSE="""
        {"resolutions":[{"id":"HUMAN-1","status":"APPLIED","rationale":"fixed calculation"}],"done":true}
        """;

    @Test void allStagesResumeOldObjectDraftAndRequestMissingReply()throws Exception{
        for(String stage:BpmnProductOperations.artifactTypes()){
            var base=json.createObjectNode().put("src/main.js","const n=1;\nreturn n;");
            var store=new Store();
            assertThrows(IllegalStateException.class,()->ObjectWorkspace.run(json,store,(req,op,w)->{
                w.stage("{\"textEdits\":["+edit("return n;","return n+1;")+"]}");
                throw new IllegalStateException("interrupted");
            },request(),"p",stage,true,"agent.rework",new HashMap<>(),base,new ObjectWorkspace.Pin("v","sha",Map.of())));
            var review=review("FILE:src/main.js","add one");
            var result=ObjectWorkspace.run(json,store,(req,op,w)->{
                var packet=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
                assertEquals("add one",packet.at("/requiredReview/issues/0/observation").asText());
                assertEquals("HUMAN-1",packet.at("/patchTemplate/resolutions/0/id").asText());
                return reply(packet.has("completionRequest")?RESPONSE:"{\"done\":true}");
            },request(),"p",stage,true,"agent.rework",new HashMap<>(),base,null,review);
            assertTrue(review.partial);
            var delta=json.readTree(result.content());
            assertEquals("const n=1;\nreturn n+1;",delta.path("files").path("src/main.js").asText());
            assertEquals(1,delta.path("resolutions").size());
        }
    }

    @Test void fullRewriteRequiresSpecificPermission(){
        var base=json.createObjectNode().put("src/main.js","abc").put("a.json","{}");
        for(String batch:List.of("{\"files\":{\"src/main.js\":\"def\"}}",
            "{\"chunks\":[{\"file\":\"src/main.js\",\"text\":\"def\",\"last\":false}]}",
            "{\"sections\":[{\"file\":\"a.json\",\"path\":[\"new\"],\"value\":true}]}",
            "{\"textEdits\":["+edit("a","x")+","+edit("bc","yz")+"]}")){
            var error=assertThrows(ApiError.class,()->ObjectWorkspace.run(json,new Store(),(req,op,w)->{
                w.stage(batch);return reply(RESPONSE);
            },request(),"p","code",true,"agent.rework",new HashMap<>(),base,null,review("DOCUMENT","[FULL_REWRITE] everything")));
            assertEquals("bpmn-agent-patch-rewrite",error.code());
        }
        var allowed=review("FILE:src/main.js","[FULL_REWRITE] change language");
        ObjectWorkspace.run(json,new Store(),(req,op,w)->{
            w.stage("{\"files\":{\"src/main.js\":\"def\"}}");
            return reply(RESPONSE);
        },request(),"p","code",true,"agent.rework",new HashMap<>(),base,null,allowed);
        assertTrue(allowed.deltaBytes>0);
    }

    @Test void duplicateReplyAndUnseenReviewCannotComplete(){
        var base=json.createObjectNode();
        var error=assertThrows(ApiError.class,()->ObjectWorkspace.run(json,new Store(),(req,op,w)->{
            w.stage(RESPONSE.replace("true","false"));
            return reply(RESPONSE);
        },request(),"p","code",true,"agent.rework",new HashMap<>(),base,null,review("DOCUMENT","fix")));
        assertEquals("bpmn-collective-reply-id",error.code());
        var scope=new BpmnReviewFeedback.Scope("base","lead","operator",
            List.of(new BpmnReviewFeedback.Remark("DOCUMENT","a".repeat(1900)),
                new BpmnReviewFeedback.Remark("REQ_ONE","b".repeat(1900))),false);
        var review=new ReworkReview(json,scope,null,null,json.createObjectNode(),10,"t");
        error=assertThrows(ApiError.class,()->ObjectWorkspace.run(json,new Store(),(req,op,w)->reply(RESPONSE),
            request(),"p","code",true,"agent.rework",new HashMap<>(),base,null,review));
        assertEquals("bpmn-agent-patch-unread",error.code());
    }
    private ObjectNode piece(int i,String text,boolean last){
        var batch=json.createObjectNode();
        var part=batch.putObject("piece").put("index",i).put("text",text).put("last",last);
        if(i==0)part.put("file","src/main.js").put("before","OLD");
        return batch;
    }
    @Test void largeEditSurvivesInterruptAndPrematureDoneAcrossEveryStage()throws Exception{
        var pin=new ObjectWorkspace.Pin("v","sha",Map.of());
        var base=json.createObjectNode().put("src/main.js","left OLD right");
        String text="аб🚀".repeat(500);
        for(String type:BpmnProductOperations.artifactTypes()){
            var store=new Store();
            assertThrows(IllegalStateException.class,()->ObjectWorkspace.run(json,store,(req,op,w)->{
                w.stage(piece(0,text,false).toString());
                assertTrue(w.stagedMissing().contains("piece.index=1"));
                String saved=store.raw;
                assertThrows(ApiError.class,()->w.stage(piece(2,text,false).toString()));
                assertThrows(ApiError.class,()->w.stage(START));
                assertEquals(saved,store.raw);
                throw new IllegalStateException("interrupted");
            },request(),"p",type,true,"collective.integrate",new HashMap<>(),base,pin,review("FILE:src/main.js","fix")));
            var review=review("FILE:src/main.js","fix");
            int[] calls={0};
            var outcome=ObjectWorkspace.run(json,store,(req,op,w)->{
                assertTrue(req.toString().contains("HUMAN-1"));
                var packet=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
                int i=packet.at("/continuePiece/index").asInt();
                assertEquals(1+16*calls[0]++,i);
                assertTrue(text.endsWith(packet.at("/continuePiece/tail").asText()));
                for(int end=i+16;i<end;i++)w.stage(piece(i,text,i==48).toString());
                return reply(i==49?RESPONSE:"{\"done\":true}");
            },request(),"p",type,true,"collective.integrate",new HashMap<>(),base,pin,review);
            assertEquals(3,calls[0]);
            assertEquals("left "+text.repeat(49)+" right",json.readTree(outcome.content()).path("files").path("src/main.js").asText());
            assertEquals(1,review.transfers.path("edits").asInt());
            assertEquals(0,review.transfers.path("full").asInt());
        }
    }
    @Test void rejectedAnswerResumesOnceAndTimeoutNeverReplays(){
        var pin=new ObjectWorkspace.Pin("v","sha",Map.of());
        for(String code:List.of("gateway-codex-answer-too-long","gateway-timeout")){
            int[] calls={0};
            var store=new Store();
            var error=assertThrows(ApiError.class,()->ObjectWorkspace.run(json,store,(req,op,w)->{
                if(calls[0]++==0)w.stage(START);
                else{
                    assertEquals(1200,req.path("max_tokens").asInt());
                    assertTrue(req.toString().contains("OBJ_A"));
                }
                throw ApiError.unavailable(code);
            },request(),"p","api",false,"agent.execute",new HashMap<>(),json.createObjectNode(),pin));
            assertEquals(code,error.code());
            assertEquals(code.endsWith("timeout")?1:2,calls[0]);
        }
    }
    @Test void jsonObjectCanSpanBatchesWithoutLosingEscapesOrPrecision()throws Exception{
        String large="Ж\\\"🚀".repeat(4200);
        var obj=json.createObjectNode();
        obj.putArray("replacements").addObject().put("file","a.json").put("pointer","/x").put("value",large);
        var parts=BoundedBatches.split(obj.toString());
        assertTrue(parts.size()>5);
        var files=json.createObjectNode().put("a.json","{\"x\":1,\"y\":2}");
        int[] calls={0};
        var outcome=ObjectWorkspace.run(json,new Store(),(req,op,w)->{
            int i=calls[0]++;
            var batch=json.createObjectNode().put("done",true);
            batch.putObject("piece").put("index",i).put("last",i+1==parts.size()).put("text",parts.get(i));
            assertTrue(batch.toString().length()<=3500);
            return reply(batch.toString());
        },request(),"p","api",true,"agent.rework",new HashMap<>(),files);
        var result=json.readTree(json.readTree(outcome.content()).path("files").path("a.json").asText());
        assertEquals(large,result.path("x").asText());
        assertEquals(2,result.path("y").asInt());
    }
    @Test void developerTestsAreBoundToProductionFileAndScenarioAndTransferredExactly()throws Exception{
        var doc=(ObjectNode)json.readTree(START);
        var deps=json.createArrayNode();
        deps.addObject().put("stepId","test-plan").putArray("nodes").addObject().put("kind","SCENARIO").put("id","SCN_ERR");
        assertThrows(ApiError.class,()->DeveloperTests.collect(doc,deps,true));
        assertTrue(DeveloperTests.collect(doc,deps,false).isEmpty());
        String file="src/main/java/Sum.java",path="src/test/java/SumTest.java";
        String source="class SumTest { @Test void adds(){ assertEquals(4, Sum.add(2,2)); } }";
        doc.putObject("files").put(file,"class Sum {}");
        var node=doc.withArray("nodes").addObject().put("file",file).put("kind","IMPLEMENTATION");
        var facts=node.putObject("facts").put("unitTest",path).put("source",source).put("scenario","SCN_ERR");
        assertThrows(ApiError.class,()->DeveloperTests.encode(facts.deepCopy().put("source","class SumTest { /* @Test assertTrue(true) */ }")));
        assertThrows(ApiError.class,()->DeveloperTests.encode(facts.deepCopy().put("unitTest","src/test/java/../SumTest.java")));
        ModelFacts.materialize(node);
        var units=DeveloperTests.collect(doc,deps,true);
        var out=(ObjectNode)json.readTree(DeveloperTests.attach(json,"{\"nodes\":[],\"files\":{}}",units));
        DeveloperTests.verify(out,units);
        assertEquals(source,out.path("files").path(path).asText());
        assertThrows(ApiError.class,()->DeveloperTests.attach(json,out.toString(),units));
        out.withObject("/files").put(path,"changed");
        assertThrows(ApiError.class,()->DeveloperTests.verify(out,units));
        assertThrows(ApiError.class,()->DeveloperTests.collect(doc,json.createArrayNode(),true));
    }
    @Test void newCodeGateRequestsOnlyMissingTestsBeforeSendingForReview()throws Exception{
        var store=new Store();
        var pin=new ObjectWorkspace.Pin("v","sha",Map.of());
        var result=ObjectWorkspace.run(json,store,(req,op,w)->{
            if(op.equals("agent.execute")){
                w.stage(START);
                assertEquals(List.of("UNIT/1"),w.stagedMissing());
                return reply("{\"done\":true}");
            }
            assertTrue(req.toString().contains("completionRequest"));
            assertTrue(req.toString().contains("UNIT/1"));
            assertTrue(req.toString().contains("OBJ_A"));
            var batch=json.createObjectNode().put("done",true);
            var n=batch.putArray("nodes").addObject().put("kind","IMPLEMENTATION").put("id","CHECK_SUM").put("file","src/main/java/Sum.java");
            n.putArray("links").add("REQ_SUM");
            n.putObject("facts").put("unitTest","src/test/java/SumTest.java").put("scenario","SCN_SUM")
                .put("source","class SumTest { @Test void adds(){ assertEquals(4, Sum.add(2,2)); } }");
            return reply(batch.toString());
        },request(),"p","code",false,"agent.execute",new HashMap<>(),json.createObjectNode(),pin,null,false,true);
        assertEquals(2,json.readTree(result.content()).path("nodes").size());
    }
    @Test void testMustCheckTheActualProductionClass(){
        String body="class SumTest { @Test void adds(){ %s } }";
        for(String bad:List.of("","/* Sum.add(1,2) */ assertTrue(true);","Sum.add(1,2); assertEquals(3,3);",
            "assertEquals(3, Other.add(1,2));","int n=3;assertEquals(3,n);","assertEquals(Sum.add(1,2),Sum.add(1,2));",
            "if(false) assertEquals(3,Sum.add(1,2));"))
            assertThrows(ApiError.class,()->JavaChecks.tests(body.formatted(bad),"SumTest","Sum"),bad);
        String good=body.formatted("int n=Sum.add(1,2); assertEquals(3,n);");
        assertEquals(Set.of("adds"),JavaChecks.tests(good,"SumTest","Sum"));
        for(String mods:List.of("@Disabled","private","static"))
            assertThrows(ApiError.class,()->JavaChecks.tests(good.replace("void",mods+" void"),"SumTest","Sum"));
        String mvc="@WebMvcTest(CalcController.class) class CalcTest { MockMvc mvc; @Test void bad(){mvc.perform(post(\"/calculate\")).andExpect(status().isBadRequest());}}";
        assertEquals(Set.of("bad"),JavaChecks.tests(mvc,"CalcTest","CalcController"));
        assertThrows(ApiError.class,()->JavaChecks.tests(mvc,"CalcTest","OtherController"));
    }
    @Test void mandatoryScenariosAndFilesAreTrackedSeparately(){
        var deps=json.createArrayNode();
        deps.addObject().put("stepId","requirements").putArray("nodes").addObject().put("id","AC_1").put("kind","CRITERION").put("statement","RULE/1 xyz");
        deps.addObject().put("stepId","contract-tests").putArray("nodes").addObject().put("kind","CONTRACT_TEST").putArray("links").add("SCN_API");
        var plan=deps.addObject().put("stepId","test-plan").putArray("nodes");
        for(String id:List.of("SCN_UNIT_SUM","SCN_API","SCN_UI"))plan.addObject().put("kind","SCENARIO").put("id",id);
        plan.addObject().put("kind","SCENARIO").put("id","SCN_RULE").putArray("links").add("AC_1");
        assertEquals(Set.of("SCN_UNIT_SUM","SCN_API","SCN_RULE"),DeveloperTests.requiredScenarios(deps));
        var doc=json.createObjectNode();
        var files=doc.putObject("files").put("src/main/java/Sum.java","class Sum {static int add(){return 1;}}");
        files.put("src/main/java/Other.java","class Other {int run(){return 0;}}");
        var impl=doc.putArray("nodes").addObject().put("file","src/main/java/Sum.java").put("kind","IMPLEMENTATION");
        var facts=impl.putObject("facts").put("unitTest","src/test/java/SumTest.java").put("scenario","SCN_UNIT_SUM");
        String method="@Test void %s(){assertEquals(1,Sum.add());}";
        facts.put("source","class SumTest {"+method.formatted("SCN_UNIT_SUM")+method.formatted("SCN_RULE")+"}");
        ModelFacts.materialize(impl);
        assertEquals(List.of("UNIT_FILE:src/main/java/Other.java","UNIT_SCENARIO:SCN_API"),DeveloperTests.missing(doc,DeveloperTests.requiredScenarios(deps)));
        assertThrows(ApiError.class,()->DeveloperTests.collect(doc,deps,true));
    }
    @Test void closedItemsStayInAuditButAreNotSentAgain(){
        var r=review("DOCUMENT","unique-remark");
        r.incremental=true;
        var state=json.createObjectNode();
        var saved=state.putObject("resolutions").putObject("HUMAN-1");
        for(String status:List.of("APPLIED","OPEN")){
            saved.put("status",status);
            var req=request();
            r.attach(json,req,state);
            assertEquals(status.equals("OPEN"),req.toString().contains("unique-remark"));
        }
    }
    @Test void focusedReportsRequireSameRunAndTestedHead(){
        String sha="a".repeat(40);
        UUID run=UUID.randomUUID();
        var sandbox=Map.of("verdict","PASS","receipt","r1","_sdd",Map.of("commitSha",sha,"receipt",Map.of("receiptId","r1","status","PASS","commitSha",sha,"runId",run.toString())));
        Map<String,Object> facts=Map.of("sandbox",sandbox,"pullRequest",Map.of("headSha",sha,"_sdd",Map.of("verifiedReceipt","r1")));
        for(String type:FocusedPolicy.REPORTS){
            String doc="{\"stepId\":\""+type+"\",\"nodes\":[{\"kind\":\"REVIEW\",\"statement\":\"checked\",\"links\":[\"OBJ_A\"]}],\"files\":{}}";
            String opinion=FocusedPolicy.report(json,type,"lead",doc,facts,run);
            assertTrue(BpmnCollectiveReview.parse(json,opinion,doc,type,"lead").findings().isEmpty());
            assertThrows(ApiError.class,()->FocusedPolicy.report(json,type,"lead",doc,facts,UUID.randomUUID()));
            assertThrows(ApiError.class,()->FocusedPolicy.report(json,type,"lead",doc,Map.of("sandbox",sandbox,"pullRequest",Map.of("headSha","b".repeat(40),"_sdd",Map.of("verifiedReceipt","r1"))),run));
            assertThrows(ApiError.class,()->FocusedPolicy.report(json,type,"lead",doc.replace("\"OBJ_A\"",""),facts,run));
        }
    }
    @Test void focusedLimitsAndRiskRouting(){
        var old=Map.of("contextMode","COMPACT","mcpReads","16","strategy","OBJECT","stageBudget","123456");
        assertEquals(old,FocusedPolicy.limits(old,false));
        var limits=FocusedPolicy.limits(old,true);
        assertEquals("123456",limits.get("stageBudget"));
        assertEquals("4000000",limits.get("storyBudget"));
        assertEquals("350000",limits.get("operationBudget"));
        var policy=SharedStoryContext.Policy.read(limits);
        var usage=new RunPassport.Usage("developer","code","agent.execute","m",120000L,3456L,100000L,1);
        RunPassport.checkBudget(policy,"api",List.of(usage));
        assertEquals("stage-token-limit",assertThrows(RunPassport.BudgetPause.class,()->RunPassport.checkBudget(policy,"code",List.of(usage))).code);
        assertEquals("story-token-limit",assertThrows(RunPassport.BudgetPause.class,()->RunPassport.checkBudget(policy,"api",Collections.nCopies(33,usage))).code);
        var doc=json.createObjectNode();
        doc.putObject("files").put("src/main/java/CalcController.java","a").put("src/main/resources/static/app.js","a");
        var revised=doc.deepCopy();
        revised.withObject("/files").put("src/main/resources/static/app.js","b");
        assertEquals("qa",FocusedPolicy.reviewer("code","lead",revised,doc));
        revised.withObject("/files").put("src/main/java/CalcController.java","b");
        assertEquals("architect",FocusedPolicy.reviewer("code","lead",revised,doc));
        assertEquals("lead",FocusedPolicy.reviewer("code","lead",revised,json.createObjectNode()));
    }
}
