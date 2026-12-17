package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class DraftMigrationTest {
    private final ObjectMapper json=new ObjectMapper();
    private final ObjectNode base=json.createObjectNode().put("a.js","// 🚀\r\nconst n=1;\r\nreturn n;")
        .put("a.json","{\"x\":1,\"unchanged\":2.1234567890123456789}");
    private static final String REPLY="""
        {"resolutions":[{"id":"HUMAN-1","status":"APPLIED","rationale":"fixed"},
                        {"id":"qa-1","status":"OPEN","rationale":"confirm"}],"done":true}
        """;
    private static final class Store implements DocumentAssembly.Store{
        String raw;
        public String load(){return raw;}
        public void save(String value){raw=Objects.requireNonNull(value);}
    }
    private final Store store=new Store();
    private ObjectNode cache(ObjectNode state,boolean parts){
        String draft=state.toString();
        var c=json.createObjectNode().put("draft",draft).put("hash",Workflow.hash(draft))
            .put("binding",parts?"pin":Workflow.hash("objects-1|pin")).put("filled",1)
            .put("revision","v").put("sha","sha").put("requestHash","request");
        if(!parts)c.put("protocol","objects-1");
        return c;
    }
    private DocumentAssembly.Reply answer(String text){return new DocumentAssembly.Reply(text,"v","sha");}
    private JsonNode run(String type,ObjectWorkspace.Send send){
        var body=json.createObjectNode();
        var messages=body.putArray("messages");
        messages.addObject().put("content","root");
        messages.addObject().put("content","{}");
        var scope=new BpmnReviewFeedback.Scope("base","lead","op",List.of(new BpmnReviewFeedback.Remark("DOCUMENT","human fix")),false);
        var issue=new BpmnCollectiveReview.Issue("qa-1","task","qa","owner","DOCUMENT","MAJOR","team fix","check it");
        var review=new ReworkReview(json,scope,null,List.of(issue),json.createObjectNode(),8,"key");
        var result=ObjectWorkspace.run(json,store,(req,op,w)->{
            var input=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
            assertEquals("human fix",input.at("/requiredReview/issues/0/observation").asText());
            assertEquals("team fix",input.at("/requiredReview/issues/1/observation").asText());
            return send.send(req,op,w);
        },body,"pin",type,true,"collective.integrate",new HashMap<>(),base,new ObjectWorkspace.Pin("v","sha",Map.of()),review);
        return BpmnReviewFeedback.parse(json,result.content());
    }
    @Test void resumesAcrossEveryStageAndSecondCrashWithoutResendingSource(){
        for(String type:BpmnProductOperations.artifactTypes()){
            var old=json.createObjectNode();
            String changed=base.path("a.js").asText().replace("🚀","🚁");
            old.putObject("files").put("a.js",changed).put("new.js","export {}");
            store.raw=cache(old,false).toString();
            assertThrows(IllegalStateException.class,()->run(type,(req,op,w)->{
                assertEquals("artifact.part",op);
                assertTrue(w.entries(1).stream().anyMatch(e->e.id().equals("FILE:a.js")&&changed.equals(e.body())));
                w.stage("{\"resolutions\":[{\"id\":\"qa-1\",\"status\":\"OPEN\",\"rationale\":\"confirm\"}]}");
                throw new IllegalStateException("gateway stopped");
            }));
            var state=BpmnReviewFeedback.parse(json,BpmnReviewFeedback.parse(json,store.raw).get("draft").asText());
            assertFalse(state.path("files").has("a.js"));
            assertEquals(1,state.at("/textEdits/a.js").size());
            var patch=run(type,(req,op,w)->{
                var task=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
                assertEquals(1,task.at("/patchTemplate/resolutions").size());
                assertEquals("HUMAN-1",task.at("/patchTemplate/resolutions/0/id").asText());
                return answer("{\"resolutions\":[{\"id\":\"HUMAN-1\",\"status\":\"APPLIED\",\"rationale\":\"fixed\"}],\"done\":true}");
            });
            assertEquals(changed,patch.at("/files/a.js").asText());
            assertEquals("export {}",patch.at("/files/new.js").asText());
            assertEquals(2,patch.path("resolutions").size());
        }
    }
    @Test void oldPrefixCannotBeCompletedAsWholeFile(){
        var old=json.createObjectNode();
        old.putObject("open").put("a.js","const n=2;");
        old.putObject("next").put("goal","continue obsolete full file");
        String initial=store.raw=cache(old,false).toString();
        for(String invalid:List.of("{\"chunks\":[{\"file\":\"a.js\",\"text\":\"rest\",\"last\":true}]}",
            "{\"files\":{\"a.js\":\"replacement\"}}")){
            var error=assertThrows(ApiError.class,()->run("code",(req,op,w)->{
                assertFalse(req.toString().contains("obsolete"));
                w.stage(invalid);return answer(REPLY);
            }));
            assertEquals("bpmn-agent-patch-rewrite",error.code());
            assertEquals(initial,store.raw);
        }
        var patch=run("code",(req,op,w)->{
            assertTrue(w.entries(1).stream().anyMatch(e->e.id().equals("FRAGMENT:a.js")&&e.body().equals("const n=2;")));
            w.stage("{\"textEdits\":[{\"file\":\"a.js\",\"before\":\"n=1\",\"after\":\"n=2\"}]}");
            return answer(REPLY);
        });
        assertEquals(base.path("a.js").asText().replace("n=1","n=2"),patch.at("/files/a.js").asText());
    }
    @Test void sectionsAreOnlyProposalsAndDoNotDeleteMissingKeys(){
        var old=json.createObjectNode();
        old.putObject("files").putObject("a.json").put("x",3);
        store.raw=cache(old,false).toString();
        assertEquals("bpmn-agent-patch-rewrite",assertThrows(ApiError.class,()->run("api",(req,op,w)->{
            w.stage("{\"sections\":[{\"file\":\"a.json\",\"path\":[\"other\"],\"value\":4}]}");return answer(REPLY);
        })).code());
        var patch=run("api",(req,op,w)->{
            w.stage("{\"replacements\":[{\"file\":\"a.json\",\"pointer\":\"/x\",\"fromDraft\":true}]}");
            return answer(REPLY);
        });
        assertEquals(base.path("a.json").asText().replace(":1",":3"),patch.at("/files/a.json").asText());
    }
    @Test void partsCheckpointRetainsTasksPartialBytesAndFinishedObjects(){
        var old=json.createObjectNode();
        old.putArray("nodes").addObject().put("id","REQ_FIX").putObject("statement").put("$part","finish statement");
        var files=old.putObject("files");
        files.putObject("a.js").put("$part",true);
        files.put("new.js","new code");
        var partial=json.createObjectNode().put("key","FILE:a.js").put("page",1).put("text","return n+1").toString();
        store.raw=cache(old,true).put("partial",partial).put("partialHash",Workflow.hash(partial)).toString();
        var result=run("code",(req,op,w)->{
            assertTrue(req.toString().contains("finish statement"));
            assertTrue(w.entries(1).stream().anyMatch(e->e.body().equals("return n+1")));
            w.stage("""
                {"textEdits":[{"file":"a.js","before":"return n;","after":"return n+1;"}],
                 "nodes":[{"id":"REQ_FIX","set":{"statement":"finished"}}]}
                """);
            return answer(REPLY);
        });
        assertEquals("new code",result.at("/files/new.js").asText());
        assertTrue(result.at("/files/a.js").asText().endsWith("return n+1;"));
        assertEquals("finished",result.at("/nodes/0/set/statement").asText());
    }
    @Test void unknownOrCorruptCheckpointsAreNeverReplaced(){
        var old=json.createObjectNode();old.putObject("files");old.putArray("nodes");
        for(var c:List.of(cache(old,false).put("protocol","future"),cache(old,false).put("binding","other"),
            cache(old,false).put("hash","wrong"),cache(old,false).put("sha","wrong"),
            cache(old,true).put("nodes",1).put("partial","{}").put("partialHash","wrong"))){
            var original=store.raw=c.toString();
            assertThrows(ApiError.class,()->run("code",(req,op,w)->fail("no inference")));
            assertEquals(original,store.raw);
        }
    }
    @Test void cannotFinishWithoutAccountingForRecoveredFile(){
        var old=json.createObjectNode();
        old.putObject("open").put("a.js","// 🚀");
        old.putObject("files").put("new.js","export {}");
        store.raw=cache(old,false).toString();
        int[] calls={0};
        var patch=run("code",(req,op,w)->{
            if(calls[0]++==0)return answer(REPLY);
            var input=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
            assertEquals("FILE:a.js",input.at("/missingRequired/0").asText());
            assertEquals(0,input.at("/patchTemplate/resolutions").size());
            return answer("""
                {"keepOriginal":[{"file":"a.js","reason":"unchanged prefix"}],"done":true}
                """);
        });
        assertEquals(2,calls[0]);
        assertFalse(patch.path("files").has("a.js"));
        assertTrue(patch.path("files").has("new.js"));
    }
    @Test void completeLegacyJsonConvertsWithoutLosingPrecision(){
        var old=json.createObjectNode();
        old.putArray("nodes");
        String next=base.path("a.json").asText().replace(":1",":3");
        old.putObject("files").put("a.json",next);
        store.raw=cache(old,true).toString();
        var patch=run("api",(req,op,w)->{
            assertTrue(req.toString().contains("replacements"));
            return answer(REPLY);
        });
        assertEquals(next,patch.at("/files/a.json").asText());
    }
    @Test void preserveIncompleteRepliesForCorrection(){
        var old=json.createObjectNode();
        old.putObject("resolutions").putObject("qa-1").put("id","qa-1").put("rationale","incomplete");
        store.raw=cache(old,false).toString();
        run("code",(req,op,w)->{
            var input=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
            assertEquals("incomplete",input.at("/recoveredDraft/priorReplies/qa-1/rationale").asText());
            assertEquals(2,input.at("/patchTemplate/resolutions").size());
            return answer(REPLY);
        });
    }
    @Test void realPartsCheckpointIsPromotedBeforeAnyFurtherModelCall(){
        var skeleton=json.createObjectNode();
        skeleton.putArray("nodes");
        skeleton.putObject("fields");
        skeleton.putObject("files").putObject("a.js").put("$part",true);
        var body=json.createObjectNode();
        var rows=body.putArray("messages");
        rows.addObject().put("content","root");
        rows.addObject().put("content","{}");
        int[] calls={0};
        var engine=new DocumentAssembly(json,store,(req,op)->switch(calls[0]++){
            case 0->answer(skeleton.toString());
            case 1->answer(json.createObjectNode().put("$chunk","const n=4;").put("page",1).put("last",false).toString());
            default->throw new IllegalStateException("interrupted");
        },1,true);
        assertThrows(IllegalStateException.class,()->engine.run(body,json.createObjectNode(),"pin","code",true,
            BpmnArtifactProtection.Locks.empty(),"developer","agent.rework",new HashMap<>()));
        assertTrue(BpmnReviewFeedback.parse(json,store.raw).has("partial"));
        assertThrows(IllegalStateException.class,()->run("code",(req,op,w)->{
            assertEquals("objects-1",BpmnReviewFeedback.parse(json,store.raw).path("protocol").asText());
            throw new IllegalStateException("retry interrupted");
        }));
        var result=run("code",(req,op,w)->{
            assertTrue(w.entries(1).stream().anyMatch(e->e.id().equals("FRAGMENT:a.js")&&e.body().equals("const n=4;")));
            w.stage("{\"textEdits\":[{\"file\":\"a.js\",\"before\":\"n=1\",\"after\":\"n=4\"}]}");
            return answer(REPLY);
        });
        assertTrue(result.at("/files/a.js").asText().endsWith("const n=4;\r\nreturn n;"));
    }
    @Test void collectiveRetryCannotWriteUntilEveryReviewPageWasDelivered(){
        var old=json.createObjectNode();
        old.putObject("open").put("a.js","// 🚀");
        old.putObject("resolutions").putObject("qa-1").put("id","qa-1").put("status","OPEN").put("rationale","confirm");
        store.raw=cache(old,false).toString();
        var body=json.createObjectNode();
        var messages=body.putArray("messages");
        messages.addObject().put("content","root");
        messages.addObject().put("content","{}");
        var scope=new BpmnReviewFeedback.Scope("base","team-review","team-review",List.of(),false);
        var issues=new ArrayList<BpmnCollectiveReview.Issue>();
        var out=json.createObjectNode().put("done",true);
        var answers=out.putArray("resolutions");
        for(int i=1;i<=8;i++){
            issues.add(new BpmnCollectiveReview.Issue("qa-"+i,"task","qa","owner","FILE:a.js","MAJOR",
                "problem "+i+"x".repeat(300),"fix "+"y".repeat(200)));
            if(i!=1)answers.addObject().put("id","qa-"+i).put("status","APPLIED").put("rationale","fixed");
        }
        var review=new ReworkReview(json,scope,issues,null,json.createObjectNode(),8,"key");
        var result=ObjectWorkspace.run(json,store,(req,op,w)->{
            assertNotNull(w.delivery);
            var delivery=w.delivery;
            var input=BpmnReviewFeedback.parse(json,req.at("/messages/1/content").asText());
            assertEquals(7,input.at("/patchTemplate/resolutions").size());
            assertEquals(8,BpmnReviewFeedback.parse(json,delivery.entry.body()).path("issues").size());
            assertTrue(delivery.pending.size()>1);
            String edit="""
                {"textEdits":[{"file":"a.js","before":"n=1","after":"n=2"}]}
                """;
            for(int offset:List.copyOf(delivery.pending)){
                assertEquals("bpmn-agent-patch-unread",assertThrows(ApiError.class,()->w.stage(edit)).code());
                delivery.accept("assignment","requiredReview",delivery.entry.sha(),offset);
            }
            w.stage(edit);
            return answer(out.toString());
        },body,"pin","code",true,"collective.integrate",new HashMap<>(),base,null,review);
        assertEquals(8,BpmnReviewFeedback.parse(json,result.content()).path("resolutions").size());
    }
}
