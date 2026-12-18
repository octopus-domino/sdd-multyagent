package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class DraftRetryTest {
    private final ObjectMapper json=new ObjectMapper();
    private final BpmnArtifactProtection.Locks locks=BpmnArtifactProtection.Locks.empty();
    private final List<BpmnCollectiveReview.Issue> issues=List.of(
        new BpmnCollectiveReview.Issue("qa-1","t","qa","sdet","TEST_SUM","MAJOR","Correct result","add"),
        new BpmnCollectiveReview.Issue("qa-2","t","qa","sdet","TEST_DIV","MAJOR","Check division","divide"));
    private static final String FIX="""
        {"nodes":[{"id":"TEST_SUM","set":{"delta":{"then":"5"}}}],
         "resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"corrected"}],"done":true}
        """;
    private static final class Store implements DocumentAssembly.Store{
        String raw;
        public String load(){return raw;}
        public void save(String s){raw=s;}
    }
    private final Store store=new Store();
    private final ObjectNode base=json.createObjectNode().put("schemaVersion","1.0");
    private final ObjectNode wire=json.createObjectNode();
    private BpmnReviewFeedback.Scope scope;
    private String hint;
    DraftRetryTest()throws Exception{
        var nodes=base.putArray("nodes");
        for(String id:List.of("TEST_SUM","TEST_DIV")){
            var n=nodes.addObject().put("id",id).put("title",id).put("kind","AUTOTEST");
            n.putArray("links").add("SCN_ONE");
            n.put("statement",ModelFacts.render("AUTOTEST",json.createObjectNode().put("given","2 and 3").put("when","add").put("then","6")));
        }
        base.putObject("files").put("src/test.java","head wrong keep tail").put("spec.json","{\"a\":0,\"b\":1}");
        var hash=Workflow.hash("demo");
        var code="bpmn-agent-patch-node";
        var first=BpmnAgentRetry.automatic(1,code,hash);
        var work=new BpmnProcessRuntime.Work("task","a","collective.integrate","AGENT","sdet","UNKNOWN",Map.of(),hash,first,"worker",2,code);
        var audit=BpmnAgentRetry.record(work,"operator","retry");
        var claimed=new BpmnProcessRuntime.Work("task","a","collective.integrate","AGENT","sdet","CLAIMED",Map.of(),hash,audit,"worker",3,null);
        var run=UUID.randomUUID();
        var operation=BpmnProductRuntimeSupport.operationId(run,"task");
        var node=new BpmnOperationContract.Node("a",BpmnOperationContract.Kind.AGENT,"sdet","collective.integrate",1,Map.of(),Map.of());
        var context=new BpmnProductService.Context(run,operation,"team","story","creator",node,Map.of(),List.of(claimed));
        var facts=BpmnProductService.withCorrection(context,Map.of());
        assertTrue(facts.containsKey("retryOutputTokens"));
        hint=(String)facts.get("patchCorrection");
        assertTrue(hint.contains("set"));
        var messages=wire.putArray("messages");
        messages.addObject().put("role","system").put("content",hint+ObjectWorkspace.RULES);
        messages.addObject().put("role","user").put("content","{\"objectTask\":{}}");
        String draft=json.readTree("""
            {"nodes":{"TEST_SUM":{"id":"TEST_SUM","set":{"delta":{"unknown":"wrong"}}},
                      "TEST_DIV":{"id":"TEST_DIV","set":{"title":"division"}}},
             "resolutions":{"qa-1":{"id":"qa-1","status":"APPLIED","rationale":"bad"},
                            "qa-2":{"id":"qa-2","status":"APPLIED","rationale":"keep"}},
             "textEdits":{"src/test.java":{"5":{"file":"src/test.java","before":"wrong","after":"prior"},
                                        "11":{"file":"src/test.java","before":"keep","after":"retained"}}},
             "replacements":{"spec.json":{"/a":2,"/b":3}}}
            """).toString();
        store.raw=json.createObjectNode().put("protocol",ObjectWorkspace.VERSION)
            .put("binding",Workflow.hash(ObjectWorkspace.VERSION+"|bind")).put("draft",draft)
            .put("hash",Workflow.hash(draft)).put("filled",3).put("total",4)
            .put("revision","r").put("sha","s").toString();
    }
    private DocumentAssembly.Reply answer(String s){return new DocumentAssembly.Reply(s,"r","s");}
    private DocumentAssembly.Result run(String type,boolean focused,ObjectWorkspace.Send send){
        return run(type,focused,true,send);
    }
    private DocumentAssembly.Result run(String type,boolean focused,boolean mcp,ObjectWorkspace.Send send){
        base.put("stepId",type);
        scope=new BpmnReviewFeedback.Scope(Workflow.hash(base.toString()),"sdet","team-review",
            List.of(new BpmnReviewFeedback.Remark("DOCUMENT","fix")),false);
        var review=new ReworkReview(json,scope,issues,null,json.createObjectNode(),mcp?8:0,"task");
        review.incremental=focused;
        review.retry=new DraftRetry(base,scope,locks,type);
        return ObjectWorkspace.run(json,store,(request,op,w)->{
            if(mcp){
                w.plan(request,json.createObjectNode(),"task",new ArrayList<>(),65536);
                ReplyDelivery.configure(request);
            }
            var before=request.deepCopy();
            var delivery=w.directRequest(request,65536);
            assertEquals(before,request);
            if(mcp)assertSame(request,delivery);
            else{
                assertNotSame(request,delivery);
                assertEquals(before,w.directRequest(request,1024));
            }
            request=delivery;
            assertTrue(request.at("/messages/0/content").asText().contains(hint));
            var user=BpmnReviewFeedback.parse(json,request.at("/messages/1/content").asText());
            assertEquals(2,user.at("/requiredReview/issues").size());
            assertEquals("qa-1",user.at("/requiredReview/issues/0/id").asText());
            assertEquals("qa-2",user.at("/requiredReview/issues/1/id").asText());
            return send.send(request,op,w);
        },wire,"bind",type,true,"collective.integrate",new HashMap<>(Map.of("modelPin","pin")),
           base.path("files"),new ObjectWorkspace.Pin("r","s",Map.of()),review);
    }
    @Test void repairInvalidSavedDeltaAndKeepEveryOtherChangeAcrossStages()throws Exception{
        String saved=store.raw;
        for(String stage:BpmnProductOperations.artifactTypes())for(boolean focused:List.of(true,false))for(boolean mcp:List.of(true,false)){
            var out=run(stage,focused,mcp,(request,op,w)->{
                var user=BpmnReviewFeedback.parse(json,request.at("/messages/1/content").asText());
                assertEquals(4,user.path("batch").asInt());
                assertEquals("bpmn-agent-patch-node-delta",user.at("/retryRejected/TEST_SUM").asText());
                assertEquals("6",user.at("/retryBase/TEST_SUM/facts/then").asText());
                assertEquals("SCN_ONE",user.at("/retryBase/TEST_SUM/links/0").asText());
                assertEquals("unknown",user.at("/retryBase/TEST_SUM/invalidKeys/0").asText());
                assertEquals(1,user.at("/patchTemplate/resolutions").size());
                assertEquals("qa-1",user.at("/patchTemplate/resolutions/0/id").asText());
                return answer(FIX);
            });
            assertEquals(3,out.resumed());
            var integrated=ModelResponseProcessor.patch(json,out.content(),base.toString(),scope,locks,stage,issues);
            var result=json.readTree(integrated.patch().content());
            assertEquals("5",ModelFacts.parse("AUTOTEST",result.at("/nodes/0/statement").asText()).path("then").asText());
            assertEquals("division",result.at("/nodes/1/title").asText());
            assertEquals("head prior retained tail",result.path("files").path("src/test.java").asText());
            assertTrue(integrated.resolutions().stream().anyMatch(r->r.id().equals("qa-2")&&r.rationale().equals("keep")));
            assertEquals(saved,store.raw);
        }
    }
    @Test void failedCorrectionDoesNotWritePrefixOrReplaceGoodWork(){
        String old=store.raw;
        var rejected=assertThrows(ModelResponseProcessor.Rejected.class,()->run("automated-tests",true,(r,o,w)->answer(FIX.replace("then","bogus"))));
        assertEquals("bpmn-agent-patch-node-delta",rejected.error.code());
        assertEquals("TEST_SUM",rejected.diagnostic.get("repairTarget"));
        assertFalse(rejected.diagnostic.toString().contains("bogus"));
        assertEquals(old,store.raw);
        for(String invalid:List.of("""
            {"omitRejected":["TEST_DIV"],"done":true}
            ""","""
            {"batches":[{"nodes":[{"id":"TEST_DIV","set":{"title":"first"}}]},
                        {"nodes":[{"id":"TEST_DIV","set":{"title":"second"}}]}],"done":true}
            """)){
            assertThrows(ApiError.class,()->run("automated-tests",true,(r,o,w)->answer(invalid)));
            assertEquals(old,store.raw);
        }
    }
    @Test void stagedCorrectionSurvivesInterruptAndCanResumeWithOtherFileOperations()throws Exception{
        assertThrows(IllegalStateException.class,()->run("automated-tests",true,(r,o,w)->{
            w.stage(FIX.replace("\"done\":true","\"done\":false"));
            throw new IllegalStateException("gateway stopped");
        }));
        var result=run("automated-tests",true,(r,o,w)->answer("""
            {"textEdits":[{"file":"src/test.java","before":"wrong","after":"correct"}],
             "replacements":[{"file":"spec.json","pointer":"/a","value":4}],
             "resolutions":[{"id":"qa-2","status":"APPLIED","rationale":"updated"}],"done":true}
            """));
        assertEquals(4,result.resumed());
        var patch=json.readTree(result.content());
        assertEquals(2,patch.path("resolutions").size());
        assertEquals("head correct retained tail",patch.path("files").path("src/test.java").asText());
        assertEquals(json.readTree("{\"a\":4,\"b\":3}"),json.readTree(patch.path("files").path("spec.json").asText()));
    }
    @Test void retryRequiresAllPagesIncludingPreviouslyAnsweredIssues()throws Exception{
        var all=new ArrayList<>(issues);
        for(int i=3;i<13;i++)all.add(new BpmnCollectiveReview.Issue("qa-"+i,"t","qa","sdet",
            "TEST_DIV","MAJOR","observation "+i+"x".repeat(300),"suggestion "+i+"y".repeat(100)));
        var s=new BpmnReviewFeedback.Scope("base","team-review","team-review",List.of(),false);
        var review=new ReworkReview(json,s,all,null,json.createObjectNode(),8,"task");
        review.incremental=true;
        review.retry=new DraftRetry(base,s,locks,"automated-tests");
        var state=json.createObjectNode();
        state.putObject("resolutions").putObject("qa-1").put("id","qa-1").put("status","APPLIED").put("rationale","ok");
        review.retry.inspect(state,review);
        var delivery=review.attach(json,wire,state);
        assertNotNull(delivery);
        assertEquals(all.size(),json.readTree(delivery.entry.body()).path("issues").size());
        var pages=List.copyOf(delivery.pending);
        assertTrue(pages.size()>1);
        for(var offset:pages){
            delivery.accept("assignment","requiredReview","wrong",offset);
            assertEquals("bpmn-agent-patch-unread",assertThrows(ApiError.class,delivery::requireComplete).code());
            delivery.accept("assignment","requiredReview",delivery.entry.sha(),offset);
        }
        delivery.requireComplete();
    }
    @Test void retryCannotOverrideApprovalOrWriteOutsideReviewScope()throws Exception{
        var s=new BpmnReviewFeedback.Scope("base","qa","human",
            List.of(new BpmnReviewFeedback.Remark("TEST_SUM","result")),false);
        var protectedNodes=new BpmnArtifactProtection.Locks(Map.of(),Map.of("TEST_SUM",base.at("/nodes/0")));
        var retry=new DraftRetry(base,s,protectedNodes,"automated-tests");
        for(var id:List.of("TEST_SUM","TEST_DIV")){
            var edit=json.createObjectNode().put("id",id);
            edit.putObject("set").put("title","replaced");
            assertEquals(id.equals("TEST_SUM")?"bpmn-agent-protected-human-content":"bpmn-agent-patch-scope",
                assertThrows(ApiError.class,()->retry.validate(json.createObjectNode(),id,edit)).code());
        }
    }
    @Test void invalidSavedOperationCannotBeSilentlyLostAtDone()throws Exception{
        var error=assertThrows(ApiError.class,()->run("automated-tests",true,(r,o,w)->answer("{\"done\":true}")));
        assertEquals("bpmn-agent-patch-recovery",error.code());
        var checkpoint=json.readTree(json.readTree(store.raw).path("draft").asText());
        assertTrue(checkpoint.at("/retryRejected/TEST_SUM/edit/set/delta").has("unknown"));
        assertEquals("division",checkpoint.at("/nodes/TEST_DIV/set/title").asText());
        var result=run("automated-tests",true,(r,o,w)->answer(FIX));
        assertEquals(2,json.readTree(result.content()).path("resolutions").size());
    }
    @Test void completionReportsOnlyRecheckedChangesAndKeepsTemplateAnswers()throws Exception{
        run("automated-tests",true,(r,o,w)->{
            assertTrue(w.entries(1).stream().anyMatch(e->e.id().equals("REJECTED:TEST_SUM")));
            assertEquals(1,w.progress().at("/retry/pending").asInt());
            assertEquals(1,w.progress().at("/retry/retained").asInt());
            w.stage(FIX.replace("\"done\":true","\"done\":false"));
            assertEquals(1,w.progress().at("/retry/replaced").asInt());
            assertEquals(0,w.progress().at("/retry/pending").asInt());
            return answer("{\"done\":true}");
        });
    }
    @Test void orphanAppliedIsReopenedButValidAndOpenDecisionsSurvive()throws Exception{
        var s=new BpmnReviewFeedback.Scope("base","team-review","team-review",
            List.of(new BpmnReviewFeedback.Remark("DOCUMENT","fix")),false);
        var review=new ReworkReview(json,s,issues,null,json.createObjectNode(),0,"task");
        review.retry=new DraftRetry(base,s,locks,"automated-tests");
        var state=json.createObjectNode();
        var answers=state.putObject("resolutions");
        answers.putObject("qa-1").put("id","qa-1").put("status","APPLIED").put("rationale","before write");
        answers.putObject("qa-2").put("id","qa-2").put("status","OPEN").put("rationale","decision");
        review.retry.inspect(state,review);
        assertFalse(answers.has("qa-1"));
        assertTrue(state.at("/retryReplies/qa-1").isObject());
        assertTrue(answers.has("qa-2"));
    }
    @Test void fourthAttemptUsesGraphGuidanceAndRechecksTheSavedPatch()throws Exception{
        var policy=BpmnAgentRetry.Policy.read(Map.of());
        var hash=Workflow.hash("demo");
        var old="bpmn-agent-patch-node";
        var first=BpmnAgentRetry.automatic(1,old,hash);
        var second=new BpmnProcessRuntime.Work("task","a","collective.integrate","AGENT","sdet","UNKNOWN",Map.of(),hash,first,"worker",2,old);
        var log=BpmnAgentRetry.record(second,"operator","retry");
        var third=new BpmnProcessRuntime.Work("task","a","collective.integrate","AGENT","sdet","UNKNOWN",Map.of(),hash,log,"worker",3,"bpmn-assembly-object-facts");
        assertTrue(BpmnAgentRetry.canRebuild(third,policy));
        var audit=BpmnAgentRetry.rebuild(third,policy,"operator");
        var fourth=new BpmnProcessRuntime.Work("task","a","collective.integrate","AGENT","sdet","CLAIMED",Map.of(),hash,audit,"worker",4,null);
        var runId=UUID.randomUUID();
        var node=new BpmnOperationContract.Node("a",BpmnOperationContract.Kind.AGENT,"sdet","collective.integrate",1,Map.of(),Map.of());
        var ctx=new BpmnProductService.Context(runId,BpmnProductRuntimeSupport.operationId(runId,"task"),"team","story","creator",node,Map.of(),List.of(fourth));
        var raw=(String)BpmnProductService.withCorrection(ctx,Map.of()).get("patchCorrection");
        hint=BpmnAgentRetry.forStage(raw,"automated-tests",true,true);
        assertTrue(hint.contains("given, when, then")&&hint.contains("G/1"));
        assertFalse(hint.contains("комбинаций"));
        assertTrue(BpmnAgentRetry.forStage(raw,"automated-tests",false,true).contains("set.facts"));
        ((ObjectNode)wire.at("/messages/0")).put("content",hint+ObjectWorkspace.RULES);
        var result=run("automated-tests",true,(r,o,w)->answer("""
            {"nodes":["~","TEST_SUM",{"facts":{"then":"5"}}],
             "resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"corrected"}],"done":true}
            """));
        assertEquals(3,result.resumed());
        var applied=ModelResponseProcessor.patch(json,result.content(),base.toString(),scope,locks,"automated-tests",issues);
        assertEquals(2,applied.resolutions().size());
        var output=json.readTree(applied.patch().content());
        assertEquals("5",ModelFacts.parse("AUTOTEST",output.at("/nodes/0/statement").asText()).path("then").asText());
        assertEquals("division",output.at("/nodes/1/title").asText());
    }
    @Test void fifthAttemptKeepsThreePartsAndAppliesOnlyRealChanges()throws Exception{
        var result=run("automated-tests",true,(r,o,w)->answer("""
            {"nodes":[["~","TEST_SUM",{"given":"2 and 3","then":"5"},{"add":["SCN_ONE","SCN_NEW"],"drop":["SCN_ABSENT"]}]],
             "resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"corrected"}],"done":true}
            """));
        assertEquals(3,result.resumed());
        var applied=ModelResponseProcessor.patch(json,result.content(),base.toString(),scope,locks,"automated-tests",issues);
        var doc=json.readTree(applied.patch().content());
        assertEquals(json.readTree("[\"SCN_ONE\",\"SCN_NEW\"]"),doc.at("/nodes/0/links"));
        assertEquals("division",doc.at("/nodes/1/title").asText());
        assertEquals(2,applied.resolutions().size());
    }

    @Test void wrappersDoNotBypassFieldValidation(){
        var saved=store.raw;
        for(var bad:List.of("unknown","file")){
            String response="{\"nodes\":[[\"~\",\"TEST_SUM\",{\"facts\":{\""+bad+"\":\"x\"}}]],\"done\":true}";
            var refusal=assertThrows(ModelResponseProcessor.Rejected.class,()->run("automated-tests",true,(r,o,w)->answer(response)));
            assertEquals("bpmn-agent-patch-node-delta",refusal.error.code());
            assertEquals(saved,store.raw);
        }
    }

    @Test void boundedHintsPreferAllTargetsToVerboseValues()throws Exception{
        var state=json.createObjectNode();
        var bad=state.putObject("retryRejected");
        var nodes=base.withArray("nodes");
        for(int i=0;i<8;i++){
            var n=nodes.get(0).deepCopy();
            String id="TEST_X"+i;
            ((ObjectNode)n).put("id",id).put("statement",ModelFacts.render("AUTOTEST",
                json.createObjectNode().put("given","я".repeat(215)).put("when","add").put("then","6")));
            nodes.add(n);
            bad.putObject(id).put("reason","bpmn-agent-patch-node-delta");
        }
        var sc=new BpmnReviewFeedback.Scope(Workflow.hash(base.toString()),"sdet","team-review",
            List.of(new BpmnReviewFeedback.Remark("DOCUMENT","fix")),false);
        var review=new ReworkReview(json,sc,issues,null,json.createObjectNode(),8,"task");
        var request=json.createObjectNode();
        var messages=request.putArray("messages");
        messages.addObject();
        var user=messages.addObject().put("content","{}");
        var retry=new DraftRetry(base,sc,locks,"automated-tests");
        retry.reference(json,request,state,review,3600);
        var refs=json.readTree(user.path("content").asText()).path("retryBase");
        for(int i=0;i<8;i++)assertEquals(3,refs.path("TEST_X"+i).path("keys").size());
        assertTrue(org.sdd.common.Input.utf8Bytes(request.toString())<=3600-2048);
        user.put("content","{}");
        retry.reference(json,request,state,review,2100);
        assertEquals("{}",user.path("content").asText());
    }

    @Test void localizedScalarSubsetRetainsUnchangedFieldsAndThreePages()throws Exception{
        var result=run("automated-tests",true,(r,o,w)->answer("""
            {"nodes":[{"id":"TEST_SUM","set":{"facts":{"Тогда":"5"}}}],
             "resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"corrected"}],"done":true}
            """));
        assertEquals(3,result.resumed());
        var applied=ModelResponseProcessor.patch(json,result.content(),base.toString(),scope,locks,"automated-tests",issues);
        var facts=ModelFacts.project(json.readTree(applied.patch().content()).at("/nodes/0")).path("facts");
        assertEquals("2 and 3",facts.path("given").asText());
        assertEquals("5",facts.path("then").asText());
        assertEquals(2,applied.resolutions().size());
    }

    @Test void ambiguityCannotSilentlyOverwriteAValue()throws Exception{
        var conflict=json.createObjectNode().put("then","5").put("Тогда","6");
        assertSame(conflict,ModelFacts.canonicalKeys("AUTOTEST",conflict));
        var schema=ModelFacts.canonicalKeys("DATA",json.createObjectNode().put("Ключ",false));
        assertEquals("false",schema.path("key").textValue());
        for(var entry:ModelFacts.SCHEMA.properties()){
            var given=json.createObjectNode();
            entry.getValue().properties().forEach(e->given.put(e.getValue().asText(),e.getKey()));
            var normalized=ModelFacts.canonicalKeys(entry.getKey(),given);
            entry.getValue().fieldNames().forEachRemaining(k->assertEquals(k,normalized.path(k).textValue()));
        }
    }

    private BpmnProcessRuntime.Work stopped(int attempt,String code,Map<String,Object> history){
        return new BpmnProcessRuntime.Work("task","a","collective.integrate","AGENT","sdet","UNKNOWN",Map.of(),
            Workflow.hash("demo"),history,"worker",attempt,code);
    }
    @Test void operatorRestoresBeyondBothWindowsWithoutStartingAnAutomaticSeries(){
        var policy=BpmnAgentRetry.Policy.read(Map.of());
        var code="bpmn-agent-patch-node-delta";
        var history=BpmnAgentRetry.rebuild(stopped(3,code,Map.of()),policy,"operator");
        for(int i=6;i<=20;i++){
            var w=stopped(i,code,history);
            var view=BpmnAgentRetry.view(w,policy);
            assertFalse(view.canRetry());
            assertFalse(view.canRebuild());
            assertTrue(view.canRestore());
            assertEquals(i,view.maxAttempts());
            assertThrows(ApiError.class,()->BpmnAgentRetry.restore(w,policy,"operator",w.attempts()-1));
            history=BpmnAgentRetry.restore(w,policy,"operator",i);
            assertEquals(i+1,BpmnAgentRetry.view(stopped(i,code,history),policy).maxAttempts());
            assertTrue(BpmnAgentRetry.forStage(BpmnAgentRetry.correction(history),"contract-tests",true,true).contains("CONTRACT_TEST"));
        }
        for(String error:List.of("bpmn-agent-protected-human-content","bpmn-agent-patch-source","bpmn-claim-expired","codex-timeout","bpmn-assembly-active"))
            assertFalse(BpmnAgentRetry.canRestore(stopped(21,error,history)));
    }

    @Test void contractChecksResumeWithLegacyTextAndRejectLossyPartialEdits()throws Exception{
        var original=(ObjectNode)base.at("/nodes/0");
        original.put("kind","CONTRACT_TEST").put("statement","2 and 3, add, expect 6");
        String before=store.raw;
        var bad=assertThrows(ModelResponseProcessor.Rejected.class,()->run("contract-tests",true,(r,o,w)->answer(FIX)));
        assertEquals("TEST_SUM",bad.diagnostic.get("repairTarget"));
        assertEquals(before,store.raw);
        var packet=json.createObjectNode();
        packet.putObject("objectTask");
        packet.set("previousResponseShape",json.valueToTree(bad.diagnostic));
        ((ObjectNode)wire.at("/messages/1")).put("content",packet.toString());
        var result=run("contract-tests",true,(r,o,w)->{
            var input=BpmnReviewFeedback.parse(json,r.at("/messages/1/content").asText());
            assertEquals("TEST_SUM",input.at("/previousResponseShape/repairTarget").asText());
            assertFalse(input.at("/retryBase/TEST_SUM/typed").asBoolean(true));
            assertEquals(3,input.at("/retryBase/TEST_SUM/requiredKeys").size());
            assertEquals(original.path("statement"),input.at("/retryBase/TEST_SUM/originalStatement"));
            return answer("""
              {"nodes":[["~","TEST_SUM",{"given":"2 and 3","when":"add","then":"5"},{"add":["SCN_NEW"]}]],
               "resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"corrected"}],"done":true}
              """);
        });
        assertEquals(3,result.resumed());
        var applied=ModelResponseProcessor.patch(json,result.content(),base.toString(),scope,locks,"contract-tests",issues);
        var doc=json.readTree(applied.patch().content());
        assertEquals("5",ModelFacts.parse("CONTRACT_TEST",doc.at("/nodes/0/statement").asText()).path("then").asText());
        assertEquals(json.valueToTree(List.of("SCN_ONE","SCN_NEW")),doc.at("/nodes/0/links"));
        assertEquals("division",doc.at("/nodes/1/title").asText());
        assertEquals(2,applied.resolutions().size());
    }

    @Test void onlyExactMetadataEchoesAreSafe()throws Exception{
        String raw=FIX.replace("\"then\"","\"links\":[\"SCN_ONE\"],\"then\"");
        var result=run("contract-tests",true,(r,o,w)->answer(raw));
        var applied=ModelResponseProcessor.patch(json,result.content(),base.toString(),scope,locks,"contract-tests",issues);
        assertEquals(base.at("/nodes/0/links"),json.readTree(applied.patch().content()).at("/nodes/0/links"));
        assertThrows(ModelResponseProcessor.Rejected.class,()->run("contract-tests",true,(r,o,w)->answer(raw.replace("SCN_ONE","SCN_NEW"))));
    }

    @Test void retryOverflowNeedsEveryPageOrStopsBeforeDispatch()throws Exception{
        var sc=new BpmnReviewFeedback.Scope("base","sdet","team-review",List.of(),false);
        var state=json.createObjectNode();
        var body=wire.deepCopy();
        var review=new ReworkReview(json,sc,issues,null,json.createObjectNode(),8,"task");
        review.retry=new DraftRetry(base,sc,locks,"contract-tests");
        for(var n:base.path("nodes"))((ObjectNode)n).put("statement",ModelFacts.render("CONTRACT_TEST",
            json.createObjectNode().put("given","я".repeat(420)).put("when","x".repeat(320)).put("then","y".repeat(300))));
        var current=review.attach(json,body,state);
        review.inputLimit=org.sdd.common.Input.utf8Bytes(body.toString())+1800;
        var direct=body.deepCopy();
        var pages=review.ensureContext(json,body,state,current);
        assertNotNull(pages);
        var packet=json.readTree(pages.entry.body());
        assertEquals(2,packet.path("issues").size());
        assertEquals("SCN_ONE",packet.at("/retryBase/TEST_SUM/links/0").asText());
        assertEquals(420,packet.at("/retryBase/TEST_SUM/facts/given").asText().length());
        for(int offset:List.copyOf(pages.pending)){
            assertThrows(ApiError.class,pages::requireComplete);
            pages.accept("assignment","requiredReview",pages.entry.sha(),offset);
        }
        pages.requireComplete();
        review.availableReads=0;
        assertEquals("bpmn-retry-context-capacity",assertThrows(ApiError.class,
            ()->review.ensureContext(json,direct,state,current)).code());
    }
    @Test void automaticNetworkRecoveryIsBoundedAndNeverReplaysUnknownOutcomes(){
        String code="model-gateway-http-502-codex-adapter-http-502-codex-exit-network-1";
        Map<String,Object> history=Map.of();
        for(int i=1;i<=3;i++){
            var w=new BpmnProcessRuntime.Work("task","a","agent.execute","AGENT","developer","CLAIMED",Map.of(),
                Workflow.hash("demo"),history,"worker",i,null);
            assertEquals(i<=2,BpmnAgentRetry.retryNetwork(w,code));
            for(String other:List.of("codex-timeout",code.replace("network","quota"),"bpmn-claim-expired","codex-result-unconfirmed"))
                assertFalse(BpmnAgentRetry.retryNetwork(w,other));
            assertFalse(BpmnAgentRetry.retryNetwork(stopped(i,code,history),code));
            if(i<3)history=BpmnAgentRetry.rejection(history,i,code,w.inputSha256(),Map.of(),true);
        }
        var counts=BpmnAgentRetry.view(stopped(3,code,history),BpmnAgentRetry.Policy.read(Map.of())).counts();
        assertEquals(3,counts.technical());
        assertEquals(0,counts.content());
    }

    @Test void noDispatchAndNoCheckpointChangeIfMandatoryContextCannotFit(){
        var original=store.raw;
        var sc=new BpmnReviewFeedback.Scope(Workflow.hash(base.toString()),"sdet","team-review",
            List.of(new BpmnReviewFeedback.Remark("DOCUMENT","fix")),false);
        var review=new ReworkReview(json,sc,issues,null,json.createObjectNode(),0,"task");
        review.inputLimit=1024;
        review.retry=new DraftRetry(base,sc,locks,"contract-tests");
        var failure=assertThrows(ApiError.class,()->ObjectWorkspace.run(json,store,(r,o,w)->fail("unexpected gateway call"),
            wire,"bind","contract-tests",true,"collective.integrate",new HashMap<>(Map.of("modelPin","pin")),
            base.path("files"),new ObjectWorkspace.Pin("r","s",Map.of()),review));
        assertEquals("bpmn-retry-context-capacity",failure.code());
        assertEquals(original,store.raw);
    }
    @Test void operatorReceivesSameSafeFieldHintAsAgent(){
        var policy=BpmnAgentRetry.Policy.read(Map.of());
        var work=new BpmnProcessRuntime.Work("task","a","agent.execute","AGENT","developer","UNKNOWN",
            Map.of(),Workflow.hash("demo"),Map.of(),"worker",2,"bpmn-assembly-object-format-last-at-2-chunks-1");
        var hint=BpmnAgentRetry.view(work,policy).formatHint();
        assertTrue(hint.contains("chunks[1]")&&hint.contains("last"));
        assertTrue(BpmnAgentRetry.correction(BpmnAgentRetry.restore(work,policy,"operator",2)).contains(hint));
    }
    @Test void resumeOneBatchAndCompileDesiredLinksWithoutLosingDecisions()throws Exception{
        var cache=(ObjectNode)json.readTree(store.raw);
        cache.put("filled",1).put("total",2);
        store.raw=cache.toString();
        var result=run("automated-tests",true,(r,o,w)->answer("""
            {"nodes":[["~","TEST_SUM",{"given":"2 and 3","when":"add","then":"5"},{"links":["SCN_NEW"]}]],
             "resolutions":[{"id":"qa-1","status":"APPLIED","rationale":"corrected"}],"done":true}
            """));
        assertEquals(1,result.resumed());
        var applied=ModelResponseProcessor.patch(json,result.content(),base.toString(),scope,locks,"automated-tests",issues);
        var doc=json.readTree(applied.patch().content());
        assertEquals(json.readTree("[\"SCN_NEW\"]"),doc.at("/nodes/0/links"));
        assertEquals("5",ModelFacts.project(doc.at("/nodes/0")).at("/facts/then").asText());
        assertEquals("division",doc.at("/nodes/1/title").asText());
        assertTrue(doc.path("files").path("src/test.java").asText().contains("retained"));
        assertEquals(2,applied.resolutions().size());
    }

    @Test void desiredFieldsAndLinksAreIndependentAndFailClosed()throws Exception{
        var prior=(ObjectNode)base.at("/nodes/0");
        var set=json.createObjectNode();
        set.putObject("facts").put("then","5").put("when","add");
        assertEquals(json.readTree("{\"delta\":{\"then\":\"5\"}}"),NodeIntent.compile(prior,set));
        set.putArray("links");
        assertEquals("SCN_ONE",NodeIntent.compile(prior,set).at("/drop/0").asText());
        set.withArray("links").add("SCN_ONE");
        assertFalse(NodeIntent.compile(prior,set).has("drop"));
        set.putArray("drop");
        assertEquals("bpmn-assembly-object-format-fact-mixedlinks",assertThrows(ApiError.class,()->NodeIntent.compile(prior,set)).code());
        set.remove("drop");
        for(String bad:List.of("SCN_ONE","TEST_SUM","bad")){
            set.putArray("links").add("SCN_ONE").add(bad);
            assertThrows(ApiError.class,()->NodeIntent.compile(prior,set));
        }
        assertEquals("SCN_ONE",prior.at("/links/0").asText());
    }

    @Test void desiredDeveloperTestBecomesOnlyAnAnchoredChange(){
        var original=json.createObjectNode().put("kind","IMPLEMENTATION");
        String source="class SumTest { @Test void sum(){assertEquals(3,Sum.add(2,2));} }";
        original.putObject("facts").put("unitTest","src/test/java/SumTest.java").put("scenario","SCN_SUM").put("source",source);
        ModelFacts.materialize(original);
        var set=json.createObjectNode();
        var next=source.replace("Equals(3","Equals(4");
        set.putObject("facts").put("scenario","SCN_SUM").put("source",next);
        var delta=NodeIntent.compile(original,set);
        assertEquals("3",delta.at("/delta/source/0/0").asText());
        var changed=original.deepCopy();
        GraphExchange.merge(original,changed,delta);
        assertEquals(next,ModelFacts.project(changed).at("/facts/source").asText());
        assertEquals(source,ModelFacts.project(original).at("/facts/source").asText());
    }

    @Test void desiredRuleMatchesInputsAndRejectsDomainChanges()throws Exception{
        var original=json.createObjectNode().put("kind","CRITERION");
        original.putObject("facts").put("rule","TABLE").set("spec",json.readTree(ProductModelTest.TABLE));
        ModelFacts.materialize(original);
        var set=json.createObjectNode();
        set.putObject("facts").set("spec",json.readTree(ProductModelTest.TABLE.replace("E01","E02")));
        var changed=original.deepCopy();
        GraphExchange.merge(original,changed,NodeIntent.compile(original,set));
        assertEquals("E02",ModelFacts.project(changed).at("/facts/spec/rows/0/1").asText());
        ((ObjectNode)set.at("/facts/spec")).remove("domains");
        assertThrows(ApiError.class,()->NodeIntent.compile(original,set));
    }
}
