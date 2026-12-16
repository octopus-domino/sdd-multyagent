package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.sdd.common.LocalJsonClient;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.RoleRegistry;
import org.sdd.orchestrator.Workflow;

class SharedStoryContextTest {
    @Test void accountingChangesAloneNeverInvalidateAnEquivalentReview(){
        var graph=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","GRAPH"));
        var budget=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","GRAPH","storyBudget","250000"));
        var expanded=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","GRAPH","expand","true"));
        var base=new SharedStoryContext(graph,"a",Map.of()).opinionKey(mapper);
        assertEquals(base,new SharedStoryContext(budget,"b",Map.of()).opinionKey(mapper));
        assertNotEquals(base,new SharedStoryContext(expanded,"c",Map.of()).opinionKey(mapper));
    }
    @Test void allStagesProjectOnlyUnrelatedTextAndKeepFilesAndDecisions(){
        long baseline=0,sent=0;
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","GRAPH"));
        for(String stage:BpmnProductOperations.artifactTypes()){
            var ctx=new SharedStoryContext(policy,"v1",Map.of("stage",stage,"priorDecisions",List.of("keep decision")));
            var data=mapper.createObjectNode().put("artifactType",stage);
            data.putArray("conversation").addObject().put("kind","REVIEW_DELTA").putArray("changedTargets").add("TARGET");
            var artifact=data.putObject("artifact").put("stepId",stage);
            artifact.putObject("files").put("source.json","original file");
            var nodes=artifact.putArray("nodes");
            for(var id:List.of("TARGET","LINK","OTHER")){
                var row=nodes.addObject().put("id",id).put("kind","SCENARIO").put("statement",id.repeat(170));
                var links=row.putArray("links");
                if(id.equals("LINK"))links.add("TARGET");
            }
            var body=mapper.createObjectNode().put("max_tokens",2048);
            var messages=body.putArray("messages");
            messages.addObject().put("content","check");
            messages.addObject().put("content",data.toString());
            var stats=ContextManager.prepare(ctx,body,data,"qa",true);
            baseline+=(int)stats.get("originalBytes");
            sent+=(int)stats.get("requestBytes");
            assertEquals(1,stats.get("indexedNodes"),stage);
            assertEquals("INDEX_ONLY",data.at("/artifact/nodes/2/projection").asText());
            assertEquals("LINK".repeat(170),data.at("/artifact/nodes/1/statement").asText());
            assertEquals("TARGET".repeat(170),data.at("/artifact/nodes/0/statement").asText());
            var wire=body.at("/messages/1/content").asText();
            assertTrue(wire.contains("original file")&&wire.contains("keep decision"));
        }
        assertTrue(sent<baseline);
        System.out.println("16-stage synthetic delta packets, bytes before and after projection "+baseline+" -> "+sent);
    }
    @Test void actualBudgetsCountCachedInputOnceAndBlockUnknownUsage(){
        var api=new RunPassport.Usage("qa","api","review","model",700L,300L,500L,1);
        var unknown=new RunPassport.Usage("lead","code","review","model",null,null,null,1);
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","stageBudget","1000","storyBudget","2000"));
        RunPassport.checkBudget(policy,"code",List.of(api));
        assertEquals("stage-token-limit",assertThrows(RunPassport.BudgetPause.class,()->RunPassport.checkBudget(policy,"api",List.of(api))).code);
        assertEquals("story-token-limit",assertThrows(RunPassport.BudgetPause.class,()->RunPassport.checkBudget(policy,"code",List.of(api,api))).code);
        assertEquals("missing-token-usage",assertThrows(RunPassport.BudgetPause.class,()->RunPassport.checkBudget(policy,"api",List.of(unknown))).code);
        assertThrows(IllegalArgumentException.class,()->SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","storyBudget","-1")));
    }
    @Test void identicalKnowledgeTextHasOneCopyAndBothApprovals(){
        var data=mapper.createObjectNode();
        var rows=data.putArray("knowledgeCandidates");
        for(String ref:List.of("a","b"))rows.addObject().put("approvalRef",ref).put("content","X".repeat(150));
        ContextManager.deduplicateKnowledge(data);
        assertEquals(0,data.at("/knowledgeCandidates/1/contentFromIndex").asInt(-1));
        assertEquals("b",data.at("/knowledgeCandidates/1/approvalRef").asText());
        assertTrue(data.at("/knowledgeCandidates/1/content").isMissingNode());
        assertTrue(rows.get(1).has("content"));
    }
    @Test void graphKeepsDirectAndRoleDependenciesAndFallsBackForMissingLinks() {
        var mapper=new ObjectMapper();
        var data=mapper.createObjectNode().put("artifactType","api");
        data.putObject("artifact").putArray("nodes").addObject().put("id","IF").putArray("links").add("ADR");
        var nodes=data.putArray("acceptedDependencies").addObject().put("projection","TRACEABILITY_ONLY").putArray("nodes");
        for(String id:List.of("ADR","API","DEP","QA","OTHER")){
            var n=nodes.addObject().put("id",id).put("kind",id.equals("ADR")?"ADR":"TASK")
                .put("statement",id.repeat(120)).put("artifactType",id.toLowerCase(Locale.ROOT)).put("role",id.equals("QA")?"qa":"dev");
            var links=n.putArray("links");
            if(id.equals("ADR"))links.add("OTHER");
            if(id.equals("API"))links.add("DEP");
        }
        var copy=data.deepCopy();
        copy.withObject("/artifact/nodes/0").withArray("links").add("MISSING");
        assertEquals(0,ContextManager.dependencySlice(copy,"qa"));
        var original=data.deepCopy();
        assertEquals(1,ContextManager.dependencySlice(data,"qa"));
        var request=mapper.valueToTree(Map.of("contextRequest",List.of("OTHER")));
        assertEquals(original.at("/acceptedDependencies/0/nodes/4"),ContextManager.expand(data,original,request).get("OTHER"));
        for(var bad:List.of(List.of("OTHER","OTHER"),List.of("ADR"),List.of("foreign")))
            assertThrows(ApiError.class,()->ContextManager.expand(data,original,mapper.valueToTree(Map.of("contextRequest",bad))));
        for(int i=0;i<4;i++)assertTrue(nodes.get(i).has("statement"));
        assertEquals("INDEX_ONLY",nodes.get(4).path("projection").asText());
    }
    @Test void shadowDoesNotModifyWireRequestAndLayoutDoesNotChangeStringValues(){
        var m=new ObjectMapper();
        var raw=m.createObjectNode().put("max_tokens",2048);
        var messages=raw.putArray("messages");
        messages.addObject().put("content","prompt");
        messages.addObject().put("content","{}");
        var role=raw.deepCopy();
        for(String strategy:List.of("ROLE","SHADOW","GRAPH")){
            var ctx=new SharedStoryContext(SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy",strategy)),
                "v1",Map.of("progress","x".repeat(500),"priorDecisions","обязательное решение"));
            var body=strategy.equals("ROLE")?role:raw.deepCopy();
            var receipt=ContextManager.prepare(ctx,body,m.createObjectNode(),"architect",true);
            if(strategy.equals("SHADOW"))assertEquals(role,body);
            if(strategy.equals("GRAPH")){
                assertEquals(true,receipt.get("graphApplied"));
                assertTrue(body.at("/messages/1/content").asText().contains("обязательное решение"));
            }
        }
        assertEquals(IncrementalReview.layoutKey("[ 1 ]"),IncrementalReview.layoutKey("[1]"));
        assertNotEquals(IncrementalReview.layoutKey("[\"a b\"]"),IncrementalReview.layoutKey("[\"ab\"]"));
        assertThrows(IllegalArgumentException.class,()->SharedStoryContext.Policy.read(Map.of("contextMode","FULL","strategy","GRAPH")));
    }
    @Test void newProducerAloneDoesNotInvalidateCompactOpinionButDecisionsDo(){
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT"));
        var first=new SharedStoryContext(policy,"a",Map.of("stage","requirements","currentProducer","1"));
        var next=new SharedStoryContext(policy,"b",Map.of("stage","requirements","currentProducer","2"));
        var changed=new SharedStoryContext(policy,"c",Map.of("stage","requirements","currentProducer","2","humanDecisions",Map.of("qa","REWORK")));
        assertNotEquals(first.revision(),next.revision());
        assertEquals(first.opinionKey(mapper),next.opinionKey(mapper));
        assertNotEquals(next.opinionKey(mapper),changed.opinionKey(mapper));
    }
    @Test void firstStageCompactRetainsContentWithoutTransportHashes() throws Exception {
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT"));
        var story=new SharedStoryContext(policy,"a".repeat(64),Map.of("stage","requirements","progress",Map.of("requirements","DRAFT")));
        var data=mapper.createObjectNode().put("artifactSha256","a".repeat(64)).put("contextPackageId",context.toString());
        var pin=data.putArray("knowledgeCandidates").addObject().put("content","Регламент").put("sha256","b".repeat(64));
        data.putObject("artifact").put("summary","Смысл ТЗ");
        data.putArray("acceptedDependencies");
        var body=mapper.createObjectNode().put("max_tokens",4096);
        var messages=body.putArray("messages");
        messages.addObject().put("content","role");
        messages.addObject().put("content",data.toString());
        var metrics=ContextManager.prepare(story,body,data,"qa",true);
        assertTrue((int)metrics.get("requestBytes")<(int)metrics.get("originalBytes"));
        assertTrue(pin.has("sha256"));
        assertEquals("Регламент",data.at("/knowledgeCandidates/0/content").asText());
        assertEquals("Смысл ТЗ",data.at("/artifact/summary").asText());
        assertFalse(data.has("artifactSha256"));
    }
    private final ObjectMapper mapper=new ObjectMapper();
    private final BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
    private final UUID context=UUID.randomUUID();
    private final SharedStoryContext.Policy compact=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","inputBytes","16000"));
    private final SharedStoryContext story=new SharedStoryContext(compact,"snapshot",Map.of("stage","requirements"));
    private Work row(String id,String op,Map<String,Object> result,Map<String,Object> meta) {
        return new Work(id,id,op,"SERVICE","","COMPLETE",Map.of(),"hash",BpmnProductRuntimeSupport.storedResult(result,meta),"");
    }
    @Test void changingLivePolicyReplacesFullStageExceptionsOnlyForBoundPin(){
        var pin=row("pin","knowledge.pin",Map.of("contextPackage",context.toString()),Map.of("storySettings",Map.of("contextMode","COMPACT","fullStages","requirements")));
        var settings=Map.of("contextMode","COMPACT","strategy","GRAPH","reuse","false");
        var active=new RunPassport.Activation(context,settings,"operator","now","key");
        var next=SharedStoryContext.snapshot(mapper,evidence,List.of(pin),context,"requirements",active);
        assertEquals("GRAPH",next.policy().strategy());
        assertFalse(next.policy().reuse());
        var foreign=new RunPassport.Activation(UUID.randomUUID(),settings,"operator","now","key");
        assertEquals("FULL",SharedStoryContext.snapshot(mapper,evidence,List.of(pin),context,"requirements",foreign).policy().mode());
    }
    @Test void onlyExactPinAndCurrentProducerDecisionsEnterBoard() {
        var pin=row("pin","knowledge.pin",Map.of("contextPackage",context.toString()),Map.of("storySettings",Map.of("contextMode","COMPACT","fullStages","requirements")));
        var history=new ArrayList<>(List.of(pin));
        var meta=Map.<String,Object>of("artifactType","requirements","role","qa");
        history.add(row("draft","agent.execute",Map.of(),meta));
        history.add(row("qa","human.decide",Map.of("decision","REWORK"),meta));
        var before=SharedStoryContext.snapshot(mapper,evidence,history,context,"requirements");
        assertEquals("FULL",before.policy().mode());
        assertEquals(Map.of("qa","REWORK"),before.board().get("humanDecisions"));
        history.add(row("new","agent.rework",Map.of(),meta));
        var after=SharedStoryContext.snapshot(mapper,evidence,history,context,"requirements");
        assertEquals(Map.of("requirements","RETURNED"),before.board().get("progress"));
        assertEquals(Map.of("requirements","DRAFT"),after.board().get("progress"));
        assertNotEquals(before.revision(),after.revision());
        assertFalse(after.board().containsKey("humanDecisions"));
        assertEquals(after,SharedStoryContext.snapshot(mapper,evidence,history,context,"requirements"));
        assertThrows(ApiError.class,()->SharedStoryContext.snapshot(mapper,evidence,history,UUID.randomUUID(),"requirements"));
        assertNull(SharedStoryContext.snapshot(mapper,evidence,List.of(row("pin","knowledge.pin",Map.of("contextPackage",context.toString()),Map.of())),context,"requirements"));
    }
    @Test void invalidConfigurationIsRejectedBeforeDispatch() {
        for(var bad:List.of(Map.of("reviewTokens","2048"),Map.of("contextMode","FULL","reviewTokens","8200"),
            Map.of("contextMode","FULL","inputBytes","0"),Map.of("contextMode","COMPACT","verifyChanges","no"),
            Map.of("contextMode","UNKNOWN"))) assertThrows(IllegalArgumentException.class,()->SharedStoryContext.Policy.read(bad));
    }
    @Test void compactPreservesLinkedClosureAndRoleFocusAndHardLimit() throws Exception {
        ObjectNode data=(ObjectNode)mapper.readTree("""
            {"acceptedDependencies":[{"stepId":"api","nodes":[{"id":"D","links":["T"]}]},
             {"stepId":"architecture","projection":"TRACEABILITY_ONLY","nodes":[
              {"id":"T","links":["X"],"statement":"first"},
              {"id":"X","links":["T"],"statement":"recursive"},
              {"id":"A","kind":"ADR","statement":"decision"},
              {"id":"Q","kind":"TEST","statement":"QA owns the test focus and needs the full statement."},
              {"id":"Z","kind":"TASK","statement":"This otherwise irrelevant and unlinked description is long enough to index."}]}]}
            """);
        var other=data.deepCopy();
        var body=mapper.createObjectNode().put("max_tokens",8192);
        var messages=body.putArray("messages");
        messages.addObject().put("content","role");
        messages.addObject().put("content",data.toString());
        var metrics=ContextManager.prepare(story,body,data,"qa",true);
        assertEquals(1,metrics.get("indexedNodes"));
        var actual=mapper.readTree(messages.get(1).path("content").asText());
        assertEquals("requirements",actual.at("/sharedStory/stage").asText());
        assertEquals(2048,body.path("max_tokens").asInt());
        for(int i=0;i<4;i++)assertEquals(other.at("/acceptedDependencies/1/nodes/"+i),actual.at("/acceptedDependencies/1/nodes/"+i));
        assertEquals("INDEX_ONLY",actual.at("/acceptedDependencies/1/nodes/4/projection").asText());
        ContextManager.project(other,"developer");
        assertTrue(other.at("/acceptedDependencies/1/nodes/4/statement").isTextual());
        assertTrue(other.at("/acceptedDependencies/1/nodes/3/statement").isMissingNode());
        data.put("originalStory","Я".repeat(9000));
        assertThrows(ApiError.class,()->ContextManager.prepare(story,body,data,"qa",false));
    }
    @Test void onlyAuthorCanConfirmAndMissingCheckBecomesBlocker() {
        var mine=new Issue("qa-1","review1","qa","analyst","A","MAJOR","Missing","Fix");
        var other=new Issue("architect-1","review2","architect","analyst","B","MINOR","Missing","Fix");
        var owner=Map.<String,Object>of("kind","OWNER_INTEGRATION","issues",List.of(mine,other),"resolutions",
            List.of(Map.of("id","qa-1","status","APPLIED"),Map.of("id","architect-1","status","APPLIED")));
        var a=CollaborationEngine.assign(mapper,story,"qa",List.of(owner));
        assertEquals(List.of(mine),a.checks());
        assertEquals(List.of(mine),a.messages().getFirst().get("issues"));
        var missing=CollaborationEngine.verify(mapper,"{}",a.checks());
        var issues=new ArrayList<Issue>();
        CollaborationEngine.appendOpen(issues,mapper.valueToTree(missing),"qa","analyst","review3",mapper.createObjectNode());
        assertEquals("BLOCKER",issues.getFirst().severity());
        assertEquals("DOCUMENT",issues.getFirst().target());
        String raw="""
            {"checks":[{"id":"qa-1","status":"VERIFIED","reason":"Explicit example in A"}]}
            """;
        var confirmed=CollaborationEngine.verify(mapper,raw,a.checks());
        assertEquals("{}",confirmed.opinion());
        assertEquals("VERIFIED",confirmed.checks().getFirst().get("status"));
        assertThrows(ApiError.class,()->CollaborationEngine.verify(mapper,raw.replace("qa-1","architect-1"),a.checks()));
    }
    @Test @SuppressWarnings("unchecked")
    void onDemandReadsOnlyFromSnapshotAndUsesExactlyOneAdditionalCall() throws Exception {
        var settings=mock(OrchestratorSettings.class);
        when(settings.maxOutputTokens()).thenReturn(8192);
        var roles=mock(RoleRegistry.class);
        var current=RoleRegistry.passports().get("qa");
        when(roles.role("qa")).thenReturn(new RoleRegistry.Role("qa",current.contract(),current.sha256(),"qa-model"));
        when(roles.teamContract()).thenReturn("Team");
        var client=mock(LocalJsonClient.class);
        HttpResponse<JsonNode> knowledge=mock(HttpResponse.class), response=mock(HttpResponse.class);
        String hash="a".repeat(64);
        when(knowledge.body()).thenReturn(mapper.valueToTree(Map.of("id",context.toString(),"storyId","CALC",
            "items",List.of(Map.of("content","standard","documentId","guide","revision","1","approvalRef","ref","sha256",hash)))));
        when(client.getContextPackage(null,context,null,0)).thenReturn(knowledge);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("X-Model-Revision",List.of("rev"),"X-Model-Sha256",List.of(hash)),(k,v)->true));
        var executor=new BpmnAgentExecutor(settings,roles,client,mapper);
        var calls=new ArrayList<JsonNode>();
        var draft=mapper.createObjectNode().put("stepId","api");
        draft.putObject("files");
        draft.putArray("nodes").addObject().put("id","IF_A").putArray("links").add("T");
        var dep=mapper.createObjectNode().put("stepId","implementation-plan").put("projection","TRACEABILITY_ONLY");
        var rows=dep.putArray("nodes");
        for(String id:List.of("T","OTHER")){
            rows.addObject().put("kind","TASK").put("id",id).put("role","developer")
                .put("artifactType",id.equals("T")?"api":"code").put("statement",id.repeat(200)).putArray("links");
        }
        // Keep the baseline large enough to exercise graph projection for QA.
        var adr=rows.addObject().put("kind","ADR").put("id","ADR").put("statement","important");
        adr.putArray("links").add("OTHER");
        when(client.post(isNull(),eq("/v1/chat/completions"),any(),isNull(),eq(0))).thenAnswer(call->{
            JsonNode request=call.getArgument(2);
            calls.add(mapper.readTree(request.at("/messages/1/content").asText()));
            return response;
        });
        String first="{\"contextRequest\":[\"OTHER\"]}";
        String last="{\"summary\":\"Checked\",\"findings\":[]}";
        JsonNode request=mapper.valueToTree(Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",first)))));
        JsonNode answer=mapper.valueToTree(Map.of("choices",List.of(Map.of("finish_reason","stop","message",Map.of("content",last)))));
        when(response.body()).thenReturn(request,answer);
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","GRAPH","expand","true"));
        var result=executor.collectiveOpinion("qa","api","CALC","calculator",context,draft.toString(),"original","rev",hash,
            List.of(dep.toString()),Map.of(),List.of(),"",new SharedStoryContext(policy,"snapshot",Map.of("stage","api")),List.of());
        assertEquals(2,calls.size());
        assertTrue(calls.getFirst().at("/acceptedDependencies/0/nodes/1/statement").isMissingNode());
        assertEquals("OTHER".repeat(200),calls.getLast().at("/requestedObjects/OTHER/statement").asText());
        assertTrue(mapper.valueToTree(result.inference()).at("/context/expansionBytes").asInt()>0);
    }

    @Test @SuppressWarnings("unchecked")
    void everyArtifactPassesThroughTheBoundedGatewayAndReturnsAuthorEvidence() throws Exception {
        var settings=mock(OrchestratorSettings.class);
        when(settings.maxOutputTokens()).thenReturn(8192);
        var roles=mock(RoleRegistry.class);
        var current=RoleRegistry.passports().get("qa");
        when(roles.role("qa")).thenReturn(new RoleRegistry.Role("qa",current.contract(),current.sha256(),"qa-model"));
        when(roles.teamContract()).thenReturn("Team");
        var client=mock(LocalJsonClient.class);
        HttpResponse<JsonNode> knowledge=mock(HttpResponse.class), response=mock(HttpResponse.class);
        String hash="a".repeat(64);
        when(knowledge.body()).thenReturn(mapper.valueToTree(Map.of("id",context.toString(),"storyId","CALC",
            "items",List.of(Map.of("content","standard","documentId","guide","revision","1","approvalRef","ref","sha256",hash)))));
        when(client.getContextPackage(null,context,null,0)).thenReturn(knowledge);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("X-Model-Revision",List.of("rev"),"X-Model-Sha256",List.of(hash)),(k,v)->true));
        when(client.post(isNull(),eq("/v1/chat/completions"),any(),isNull(),eq(0))).thenAnswer(call->{
            JsonNode request=call.getArgument(2);
            assertEquals(2048,request.path("max_tokens").asInt());
            var system=request.at("/messages/0/content").asText();
            assertTrue(system.contains(current.contract()));
            assertFalse(system.contains("CANDIDATE CALC"));
            assertFalse(system.contains("Project quality rule"));
            assertFalse(system.contains(RoleRegistry.passports().get("analyst").contract()));
            var data=mapper.readTree(request.at("/messages/1/content").asText());
            assertEquals("Project quality rule",data.at("/project/focus").asText());
            assertEquals(data.path("artifactType"),data.at("/sharedStory/stage"));
            assertEquals("qa-1",data.at("/verifyIds/0").asText());
            assertEquals(data.at("/verifyIds/0"),data.at("/opinionTemplate/checks/0/id"));
            assertEquals("",data.at("/opinionTemplate/checks/0/status").textValue());
            assertEquals("",data.at("/opinionTemplate/checks/0/reason").textValue());
            assertFalse(data.path("opinionTemplate").has("artifactSha256"));
            return response;
        });
        var project=new ProjectRegistry.Settings("Orders","orders","order",UUID.randomUUID(),null,null,Map.of(),Map.of("qa","Project quality rule"));
        var executor=new BpmnAgentExecutor(settings,roles,client,mapper,null,project);
        var check=new Issue("qa-1","first","qa","analyst","DOCUMENT","MAJOR","Missing","Fix");
        for(String type:BpmnProductOperations.artifactTypes()){
            String material=mapper.valueToTree(Map.of("stepId",type,"nodes",List.of(),"files",Map.of())).toString();
            var opinion=mapper.valueToTree(Map.of("summary","Checked","findings",List.of(),
                "checks",List.of(Map.of("id","qa-1","status","VERIFIED","reason","Checked the boundary case"))));
            when(response.body()).thenReturn(mapper.valueToTree(Map.of("choices",List.of(Map.of("finish_reason","stop",
                "message",Map.of("content",opinion.toString()))))));
            var candidate=executor.collectiveOpinion("qa",type,"CALC","calculator",context,material,"original","rev",hash,
                List.of(),Map.of(),List.of(),"",new SharedStoryContext(compact,"snapshot",Map.of("stage",type)),List.of(check));
            var proof=mapper.valueToTree(candidate.inference());
            assertEquals("VERIFIED",proof.at("/checks/0/status").asText());
            assertEquals("snapshot",proof.at("/context/storyRevision").asText());
            assertEquals("Checked",BpmnCollectiveReview.parse(mapper,candidate.content(),material,type,"qa").summary());
        }
        verify(client,times(16)).post(isNull(),any(),any(),isNull(),eq(0));
    }

    @Test void scopedPlanReviewKeepsChangesAndBothDirectionsOfLinks(){
        var data=mapper.createObjectNode();
        var plan=data.putObject("artifact").put("stepId","implementation-plan");
        plan.putObject("files");
        var nodes=plan.putArray("nodes");
        for(String id:List.of("TASK_A","TASK_B","TASK_C","TASK_D")){
            var links=nodes.addObject().put("id",id).put("statement","text".repeat(100)).put("role","developer").putArray("links");
            if(id.equals("TASK_A"))links.add("TASK_B");
            if(id.equals("TASK_C"))links.add("TASK_A");
        }
        assertEquals(0,ContextManager.focusedPlan(data,true));
        var owner=data.putArray("conversation").addObject().put("kind","OWNER_INTEGRATION");
        owner.putArray("changedTargets").add("TASK_A");
        owner.putArray("issues").addObject().put("target","DOCUMENT");
        assertEquals(0,ContextManager.focusedPlan(data,true));
        owner.putArray("issues");
        assertEquals(1,ContextManager.focusedPlan(data,true));
        for(int i=0;i<3;i++)assertTrue(nodes.get(i).has("statement"));
        assertFalse(nodes.get(3).has("statement"));
        assertEquals("developer",nodes.get(3).path("role").asText());
    }

    @Test void compactWireKeepsHumanDecisionsAndAllDependencyValues() throws Exception {
        var data=mapper.createObjectNode();
        var rows=data.putArray("conversation");
        var peer=rows.addObject().put("kind","CURRENT_PEER_OPINION").put("taskId","old").put("role","qa");
        var opinion=mapper.createObjectNode().put("schemaVersion",BpmnCollectiveReview.OPINION).put("role","qa")
            .put("artifactSha256","a".repeat(64)).put("artifactType","architecture").put("summary","Подтвердить");
        opinion.putArray("findings").addObject().put("target","REQ_1").put("recommendation","Правка");
        peer.put("opinion",opinion.toString());
        var decision=rows.addObject().put("kind","HUMAN_DECISION").put("taskId","human").put("answer","Сохранить");
        var original=decision.deepCopy();
        var dep=data.putArray("acceptedDependencies").addObject().put("stepId","requirements");
        var items=dep.putArray("nodes");
        for(int i=0;i<15;i++)items.addObject().put("id","REQ_"+i).put("kind","REQUIREMENT")
            .put("title","Пункт "+i).put("statement","Обязательное условие "+i).putArray("links").add("REF");
        var body=mapper.createObjectNode().put("max_tokens",2048);
        var messages=body.putArray("messages");
        messages.addObject().put("content","role");
        messages.addObject().put("content",data.toString());
        var metrics=ContextManager.prepare(story,body,data,"architect",true);
        assertTrue((int)metrics.get("boardBytes")>0);
        assertTrue((int)metrics.get("requestBytes")<(int)metrics.get("originalBytes"));
        assertEquals(original,rows.get(1));
        assertEquals(opinion.get("findings"),peer.at("/opinion/findings"));
        assertEquals(items.size(),dep.path("nodeRows").size());
        for(int i=0;i<items.size();i++){
            var restored=mapper.createObjectNode();
            int j=0;
            for(var key:dep.path("nodeColumns"))restored.set(key.asText(),dep.path("nodeRows").get(i).get(j++));
            assertEquals(items.get(i),restored);
        }
        System.out.println("Compact fixture: "+metrics.get("originalBytes")+" -> "+metrics.get("requestBytes"));
    }

    @Test void fileFeedbackKeepsTheWholeChainAndBothFilesButIndexesUnlinkedNodes(){
        var data=mapper.createObjectNode().put("wholeDocument",false);
        data.putArray("writableTargets").add("FILE:one.java");
        var doc=data.putObject("previousArtifact").put("stepId","code");
        var files=doc.putObject("files").put("one.java","first").put("two.java","second");
        var nodes=doc.putArray("nodes");
        for(String id:List.of("AAA","BBB","CCC","DDD")){
            var row=nodes.addObject().put("id",id).put("statement","x".repeat(150));
            if(id.equals("AAA"))row.put("file","one.java");
            if(id.equals("DDD"))row.put("file","two.java");
            var links=row.putArray("links");
            if(!id.equals("DDD"))links.add(id.equals("AAA")?"BBB":id.equals("BBB")?"CCC":"AAA");
        }
        assertEquals(1,ContextManager.focusedPlan(data,false));
        assertEquals(2,files.size());
        assertTrue(nodes.get(2).has("statement"));
        assertFalse(nodes.get(3).has("statement"));
    }
}
