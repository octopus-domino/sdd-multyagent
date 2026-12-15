package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;
import static org.junit.jupiter.api.Assertions.*;

class IncrementalReviewTest{
    final ObjectMapper json=new ObjectMapper();
    final BpmnProductEvidence evidence=new BpmnProductEvidence(json);
    final String doc="""
        {"schemaVersion":"1.0","stepId":"implementation-plan","nodes":[{"id":"TASK_TEST","title":"Проверка","role":"qa","artifactType":"test-plan","kind":"TASK","links":[],"statement":"Manual check"},
        {"id":"TASK_DEV","title":"Реализация","role":"developer","artifactType":"code","kind":"TASK","links":[],"statement":"Build"}],"files":{}}
        """;
    final Issue item=new Issue("qa-1","review-qa","qa","lead","TASK_TEST","BLOCKER","No focus test","Verify keyboard","FOCUS");
    Work row(String id,String op,String input,Map<String,Object> output,Map<String,Object> extra){
        var m=new HashMap<String,Object>(extra);
        m.put("artifactType","implementation-plan");
        m.put("artifactSha256",Workflow.hash(input));
        m.put("role","lead");
        return new Work(id,id,op,op.startsWith("human.")?"HUMAN":"AGENT","actor","COMPLETE",Map.of("artifact",input),"sha",
            BpmnProductRuntimeSupport.storedResult(output,m),"actor");
    }
    @Test void detectsOscillationOnlyWithinAnUninterruptedAutomaticRound(){
        var other=doc.replace("Build","Changed");
        var first=row("first","collective.integrate",doc,Map.of("artifact",other),Map.of());
        var second=row("second","collective.integrate",other,Map.of("artifact",doc),Map.of());
        var human=row("human","human.review",other,Map.of(),Map.of());
        assertTrue(IncrementalReview.recurring(json,evidence,List.of(first,second),1,"implementation-plan",doc,List.of(item)));
        assertFalse(IncrementalReview.recurring(json,evidence,List.of(first,human,second),2,"implementation-plan",doc,List.of(item)));
    }
    Work plan(List<Issue> issues){
        return row("plan","collective.plan",doc,Map.of("reviewAction","HUMAN"),
            Map.of("decisions",issues,"issues",issues,"reviewTaskIds",List.of("review-a","review-qa")));
    }
    String request(List<?> routes){
        return StageHandoff.PREFIX+json.valueToTree(Map.of("plan","plan","routes",routes));
    }
    Map<String,String> route(Issue i,String stage){
        return Map.of("stage",stage,"sourceTaskId",i.sourceTaskId(),"issueId",i.id());
    }
    @Test void multipleDestinationsBoundToExactPlan(){
        var other=new Issue("qa-2","r","architect","lead","DOCUMENT","QUESTION","x","y");
        var plan=plan(List.of(item,other));
        var targets=Map.of("test-plan","qa","deployment","devops");
        var routes=List.of(route(item,"test-plan"),route(other,"deployment"));
        var result=StageHandoff.resolve(json,plan,doc,request(routes),targets,"actor");
        assertEquals("Verify keyboard",result.getFirst().get("instruction"));
        assertEquals("devops",result.getLast().get("role"));
        assertThrows(ApiError.class,()->StageHandoff.resolve(json,plan,doc+" ",request(routes),targets,"actor"));
        for(var bad:List.of(List.of(routes.getFirst()),List.of(routes.getFirst(),routes.getFirst()),List.of(routes.getFirst(),route(other,"requirements"))))
            assertThrows(ApiError.class,()->StageHandoff.resolve(json,plan,doc,request(bad),targets,"actor"));
        var close=new HashMap<>(route(other,""));close.put("reason","Already addressed");
        assertEquals("Already addressed",StageHandoff.resolve(json,plan,doc,request(List.of(routes.getFirst(),close)),targets,"actor").getLast().get("reason"));
    }
    @Test void everyArtifactCanReceiveFromReachablePredecessorsOnly(){
        var steps=new ArrayList<BpmnRuntimeRoute.Step>();
        var edges=new ArrayList<BpmnRuntimeRoute.Edge>();
        var ordered=new ArrayList<>(BpmnArtifactPolicy.current().dependencies("release-review"));ordered.add("release-review");
        assertEquals(BpmnProductOperations.artifactTypes(),Set.copyOf(ordered));
        String previous="";
        for(String type:ordered){
            steps.add(new BpmnRuntimeRoute.Step(type,type,"AGENT","role-"+type,"agent.execute",type,""));
            steps.add(new BpmnRuntimeRoute.Step("accept-"+type,type,"SERVICE","","artifact.accept",type,""));
            edges.add(new BpmnRuntimeRoute.Edge(type,"accept-"+type,""));
            if(!previous.isEmpty())edges.add(new BpmnRuntimeRoute.Edge(previous,type,""));
            previous="accept-"+type;
        }
        var targets=StageHandoff.targets(steps,edges,List.of());
        var graph=new BpmnRuntimeRoute.View(steps,edges);
        for(String list:List.of("NONE","test-plan,code")){
            var contract=new BpmnOperationContract.Node("reg",BpmnOperationContract.Kind.SERVICE,"","stage.register",1,Map.of(),Map.of(),"",
                Map.of("artifactType","requirements","destinations",list,"collectivePolicy","analyst;architect,qa;2"),"NONE_TECHNICAL");
            BpmnProductOperations.validateSettings(contract);
            var selected=graph.withTargets(List.of(),Map.of("reg",contract)).handoffTargets().get("requirements");
            assertEquals("NONE".equals(list)?Set.of():Set.of("test-plan","code"),selected.keySet());
        }
        for(int i=0;i<ordered.size();i++)assertEquals(ordered.subList(i+1,ordered.size()),List.copyOf(targets.get(ordered.get(i)).keySet()));
        assertFalse(StageHandoff.targets(steps,edges,List.of(row("code","agent.execute",doc,Map.of(),Map.of()))).get("requirements").containsKey("code"));
    }
    @Test void approvalReusesOnlyTheExactPrecedingReviewPrefix(){
        var approved=row("approved","human.review",doc,Map.of("artifact",doc,"decision","APPROVE"),Map.of());
        var changed=row("edit","human.review",doc,Map.of("artifact",doc+" ","decision","APPROVE"),Map.of());
        var peer=row("peer","collective.review",doc,Map.of(),Map.of("reusedOpinionTaskId","review-a"));
        var h=List.of(plan(List.of(item)),approved);
        assertEquals("review-a",IncrementalReview.approvedSource(evidence,h,approved,List.of(),doc));
        assertEquals("review-qa",IncrementalReview.approvedSource(evidence,h,approved,List.of(peer),doc));
        assertEquals("",IncrementalReview.approvedSource(evidence,h,approved,List.of(approved),doc));
        assertEquals("",IncrementalReview.approvedSource(evidence,List.of(h.getFirst(),changed),changed,List.of(),doc));
    }
    @Test void decisionsFollowOnlyAcceptedLineageAndExactTopic(){
        String text=HumanDecisionLedger.HEADER+"TASK_TEST [qa-1] — keyboard\nthen screen reader";
        var answer=row("h","human.review",doc,Map.of("decision","REWORK","feedback",text),Map.of());
        var history=List.of(plan(List.of(item)),answer,row("end","agent.rework",doc,Map.of(),Map.of()),
            plan(List.of(item)),row("later","human.review",doc,Map.of("decision","REWORK","feedback",text+" later"),Map.of()));
        var deps=Map.of("implementation-plan",new BpmnProductEvidence.Accepted("implementation-plan",doc,Workflow.hash(doc),Map.of(),"end",Map.of()));
        var entries=HumanDecisionLedger.inherited(history,deps);
        assertEquals(1,entries.size());
        assertEquals("FOCUS",entries.getFirst().get("topic"));
        assertEquals("keyboard\nthen screen reader",entries.getFirst().get("answer"));
        assertTrue(HumanDecisionLedger.inherited(history.subList(0,2),deps).isEmpty());
        assertTrue(HumanDecisionLedger.read(List.of(answer)).getFirst().decisions().isEmpty());
    }
    @Test void localizedChangeMustNotChangeLinksRolesOrTaskOwnership()throws Exception{
        var before=json.readTree(doc);
        var next=json.readTree(doc.replace("Manual check","Run manual check"));
        assertEquals(Set.of("TASK_TEST"),IncrementalReview.localChanges(before,next,"developer"));
        assertTrue(IncrementalReview.localChanges(before,next,"qa").isEmpty());
        assertTrue(IncrementalReview.localChanges(before,json.readTree(doc.replace("developer","qa")),"analyst").isEmpty());
        var linked=doc.replace("\"links\":[]", "\"links\":[\"TASK_DEV\"]");
        assertTrue(IncrementalReview.localChanges(json.readTree(linked),json.readTree(linked.replace("Manual check","New")),"developer").isEmpty());
    }
    @Test void changingReviewerCountAndWordingDoNotRestartTheSameCorrection(){
        String fix="Проверить серверный комплект до готовности браузера.";
        var a=new Issue("a","first","qa","lead","TASK_TEST","MAJOR","Первый риск",fix);
        var b=new Issue("b","next","architect","lead","TASK_TEST","MAJOR","Другие слова",fix+" ");
        var c=new Issue("c","next","qa","lead","TASK_TEST","MAJOR","Иное","Новая проверка");
        var packet=IncrementalReview.forAuthor(List.of(a,b));
        assertEquals(a,packet.get(0));
        assertEquals(b.observation(),packet.get(1).observation());
        assertEquals(b.id(),packet.get(1).id());
        assertTrue(packet.get(1).recommendation().length()<fix.length());
        assertTrue(IncrementalReview.stalled(json,json.valueToTree(List.of(a,c)),List.of(b)));
        assertFalse(IncrementalReview.stalled(json,json.valueToTree(List.of(a)),List.of(b,c)));
    }
    @Test void repeatedTopicsStopButNewRiskDoesNotDisappear(){
        var prior=json.valueToTree(List.of(item));
        var restated=new Issue("qa-2","next","qa","lead","TASK_TEST","BLOCKER","Changed wording","Do it","FOCUS");
        assertTrue(IncrementalReview.stalled(json,prior,List.of(restated)));
        assertFalse(IncrementalReview.stalled(json,prior,List.of(restated,item)));
        assertFalse(IncrementalReview.stalled(json,prior,List.of(new Issue("qa-2","next","qa","lead","TASK_TEST","MAJOR","Changed wording","Do it","FOCUS"))));
    }
    @Test void incrementalPlanRetainsConnectedRequirementsAndIndexesUnrelatedContent()throws Exception{
        var data=json.createObjectNode();
        data.set("previousArtifact",json.readTree(doc));
        data.put("wholeDocument",false);
        data.putArray("writableTargets").add("TASK_TEST");
        ((com.fasterxml.jackson.databind.node.ArrayNode)data.at("/previousArtifact/nodes/0/links")).add("REQ_UI");
        var nodes=data.putArray("acceptedDependencies").addObject().put("stepId","requirements").putArray("nodes");
        for(String id:List.of("REQ_UI","AC_UI","REQ_OTHER")){
            var links=nodes.addObject().put("id",id).put("statement","content".repeat(90)).putArray("links");
            if(id.equals("AC_UI"))links.add("REQ_UI");
        }
        assertEquals(1,ContextManager.focusedPlan(data,false));
        assertTrue(nodes.get(0).has("statement")&&nodes.get(1).has("statement"));
        assertEquals("INDEX_ONLY",nodes.get(2).path("projection").asText());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"COMPACT","FULL","LEGACY"})
    void leadDispositionRevalidatesAndReusesFourOpinionsWithoutGateway(String mode)throws Exception{
        disposition(mode,false);
        disposition(mode,true);
    }
    private void disposition(String mode,boolean direct)throws Exception{
        var service=new ProjectRegistryTest().product();
        var h=new ArrayList<Work>();
        String policy="lead;analyst,architect,developer,qa;2";
        String type="implementation-plan";
        var id=UUID.randomUUID();
        var actor=new org.sdd.common.Access.Identity("lead-reviewer","demo",Set.of("approve:lead"));
        var input=Map.<String,Object>of("artifact",doc);
        var settings=Map.of("artifactType",type,"collectivePolicy",policy);
        var human=new BpmnOperationContract.Node("review",BpmnOperationContract.Kind.HUMAN,"lead","human.review",1,Map.of(),Map.of(),"",
            Map.of("artifactType",type,"collectivePolicy",policy,"approvalScope","ALL"),"EXISTING");
        h.add(row("story","kaneo.story.read",doc,Map.of("story","Story"),Map.of()));
        h.add(row("pin","knowledge.pin",doc,Map.of("contextPackage",id.toString()),Map.of("storySettings",Map.of("contextMode",mode))));
        h.add(new Work("req","r","agent.execute","AGENT","a","COMPLETE",Map.of(),"sha",
            Map.of("artifact","req","_sdd",Map.of("artifactType","requirements")),"a"));
        h.add(new Work("ok","r","artifact.accept","SERVICE","a","COMPLETE",Map.of(),"sha",
            Map.of("artifactRevision","req","_sdd",Map.of("artifactType","requirements","artifactSha256",Workflow.hash("req"))),"a"));
        h.add(new Work("draft","d","agent.execute","AGENT","a","COMPLETE",Map.of("task","task"),"sha",
            Map.of("artifact",doc,"_sdd",Map.of("artifactType",type)),"a"));
        var deps=Map.of("requirements",Workflow.hash("req"));
        h.add(row("first","collective.integrate","first draft",Map.of("artifact","next"),Map.of("collectivePolicy",policy)));
        h.add(row("final","collective.integrate","next",Map.of("artifact",doc),Map.of("collectivePolicy",policy)));
        h.add(row("validation","artifact.validate",doc,Map.of("verdict","PASS","receipt","r"),Map.of("dependencies",deps,
            "receipt",Map.of("status","PASS","artifactSha256",Workflow.hash(doc),"receiptId","r"))));
        var shared=SharedStoryContext.snapshot(json,evidence,h,id,type);
        var reviewers=BpmnCollectiveReview.policy(policy).reviewers();
        for(String role:reviewers){
            var findings=role.equals("qa")?List.of(new BpmnCollectiveReview.Finding(item.target(),item.severity(),item.observation(),item.recommendation(),item.topic())):List.<BpmnCollectiveReview.Finding>of();
            String raw=json.writeValueAsString(new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,Workflow.hash(doc),role,"Reviewed",findings));
            var m=new HashMap<String,Object>();
            m.put("role",role);m.put("collectivePolicy",policy);m.put("artifactType",type);m.put("artifactSha256",Workflow.hash(doc));
            m.put("producerTaskId","final");m.put("opinionSha256",Workflow.hash(raw));m.put("dependencyHashes",deps);
            m.put("dependencyRevisions",Map.of("requirements","req"));m.put("contextId",id.toString());
            if(shared!=null)m.put("opinionContextKey",shared.opinionKey(json));m.put("collectiveFactsSha256",Workflow.hash("{}"));
            m.put("modelRevision","r1");m.put("modelSha256","a".repeat(64));
            m.put("roleSha256",org.sdd.orchestrator.RoleRegistry.passports().get(role).sha256());
            h.add(new Work("review-"+role,"r","collective.review","AGENT","a","COMPLETE",input,"sha",
                Map.of("opinion",raw,"_sdd",m),"a"));
        }
        h.add(row("plan","collective.plan",doc,Map.of("reviewAction","HUMAN"),Map.of("producerTaskId","final","decisions",List.of(item),"issues",List.of(item),
            "collectivePolicy",policy,"reviewTaskIds",reviewers.stream().map(r->"review-"+r).toList())));
        h.add(row("approval","approval.plan",doc,Map.of("nextRole","LEAD"),Map.of("validationTaskId","validation")));
        var wait=new Work("wait","review","human.review","HUMAN",actor.id(),"PENDING",input,"sha",Map.of(),null);
        var source=Map.of("review",new BpmnOperationContract.Node("review",human.kind(),human.role(),human.operationKey(),1,
            Map.of("artifact","material"),Map.of(),"",human.settings(),"EXISTING"));
        var before=new ArrayList<>(h);before.add(wait);
        var people=Map.of("lead",actor.id());
        assertEquals("task",BpmnTeamMigration.decisionWait(json,source,before,Map.of("material",doc),people).kaneoTaskId());
        assertThrows(ApiError.class,()->BpmnTeamMigration.decisionWait(json,source,before,Map.of("material",doc+" "),people));
        var ctx=new BpmnProductService.Context(id,id,"team","story","creator",human,input,h);
        assertThrows(ApiError.class,()->service.human(ctx,actor,doc,"APPROVE",""));
        var approval=service.human(ctx,actor,doc,"APPROVE",request(List.of(route(item,"test-plan"))),Map.of("test-plan","qa"));
        assertTrue(approval.evidence().containsKey("stageHandoffs"));
        h.add(new Work("accepted-review","r","human.review","HUMAN",actor.id(),"COMPLETE",input,"sha",
            BpmnProductRuntimeSupport.storedResult(approval.outputs(),approval.evidence()),actor.id()));
        h.add(row("validation-2","artifact.validate",doc,Map.of("verdict","PASS"),Map.of("dependencies",deps)));
        if(!direct)for(String role:reviewers){
            var node=new BpmnOperationContract.Node("r",BpmnOperationContract.Kind.AGENT,role,"collective.review",1,Map.of(),Map.of(),"",settings,"EXISTING");
            var result=service.dispatch(new BpmnProductService.Context(id,id,"team","story","creator",node,input,h));
            assertEquals("review-"+role,result.evidence().get("reusedOpinionTaskId"));
            h.add(new Work("new-"+role,"r","collective.review","AGENT","a","COMPLETE",input,"sha",
                BpmnProductRuntimeSupport.storedResult(result.outputs(),result.evidence()),"a"));
        }
        for(String op:List.of(direct?"stage.register":"collective.plan","approval.plan","artifact.accept")){
            var options=new HashMap<>(settings);
            if("approval.plan".equals(op))options.put("roleScopes","lead=ALL");
            var node=new BpmnOperationContract.Node("s",BpmnOperationContract.Kind.SERVICE,"",op,1,Map.of(),Map.of(),"",options,"EXISTING");
            var result=service.dispatch(new BpmnProductService.Context(id,id,"team","story","creator",node,input,h));
            if("stage.register".equals(op))assertEquals("FINAL",result.outputs().get("route"));
            if("approval.plan".equals(op))assertEquals("COMPLETE",result.outputs().get("nextRole"));
            if("artifact.accept".equals(op))assertEquals(doc,result.outputs().get("artifactRevision"));
            h.add(new Work(op,"s",op,"SERVICE","a","COMPLETE",input,"sha",
                BpmnProductRuntimeSupport.storedResult(result.outputs(),result.evidence()),"a"));
        }
        assertEquals("Verify keyboard",StageHandoff.accepted(evidence,h,"test-plan").getFirst().path("instruction").asText());
        assertTrue(StageHandoff.accepted(evidence,h,"code").isEmpty());
        if(direct){
            var receive=new BpmnOperationContract.Node("receive",BpmnOperationContract.Kind.SERVICE,"","stage.receive",1,
                Map.of(),Map.of(),"",Map.of("artifactType","test-plan"),"NONE_TECHNICAL");
            h.add(new Work("pick","pick","kaneo.task.pick","SERVICE","worker","COMPLETE",Map.of(),"sha",
                Map.of("taskId","qa-task","_sdd",Map.of("artifactType","test-plan")),"worker"));
            var received=service.dispatch(new BpmnProductService.Context(id,id,"team","story","creator",receive,Map.of("task","qa-task"),h));
            assertEquals("1",received.outputs().get("count"));
            assertThrows(ApiError.class,()->service.dispatch(new BpmnProductService.Context(id,id,"team","story","creator",receive,Map.of("task","wrong"),h)));
        }
    }

    @Test void independentObjectsRequireExplicitOwnershipAndIsolatedLinks()throws Exception{
        for(String type:BpmnProductOperations.artifactTypes()){
            String base=doc.replace("implementation-plan",type);
            var prior=json.readTree(base);
            var next=json.readTree(base.replace("Manual check","New check"));
            assertEquals(List.of("TASK_TEST"),IncrementalReview.delta(prior,next),type);
            var modified=next.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode)modified.path("files")).put("test.json","{}");
            assertEquals(List.of("DOCUMENT"),IncrementalReview.delta(prior,modified));
            assertEquals(Set.of("TASK_TEST"),IncrementalReview.localChanges(prior,next,"developer"),type);
            assertTrue(IncrementalReview.localChanges(prior,next,"qa").isEmpty());
            for(var tree:List.of(prior,next))for(var n:tree.path("nodes"))
                ((com.fasterxml.jackson.databind.node.ArrayNode)n.path("links")).add("SAME_REQUIREMENT");
            assertTrue(IncrementalReview.localChanges(prior,next,"developer").isEmpty());
        }
    }

    @Test void onlyCleanUnaffectedRolesCanCarryAfterAnAppliedMinorFinding()throws Exception{
        var raw=json.writeValueAsString(new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,"implementation-plan",
            Workflow.hash(doc),"developer","No problems",List.of()));
        var prior=row("prior","collective.review",doc,Map.of("opinion",raw),Map.of("producerTaskId","p","opinionSha256",Workflow.hash(raw),"inference",Map.of("checks",List.of())));
        var next=doc.replace("Manual check","Manual focus check");
        var meta=new HashMap<String,Object>();
        meta.put("producerTaskId","p");meta.put("collectiveBaseSha256",Workflow.hash(doc));meta.put("peerReviewTaskIds",List.of("prior","qa"));
        meta.put("issues",List.of(new Issue("qa-1","qa","qa","lead","TASK_TEST","MINOR","Clarify","Name the check")));
        meta.put("inference",Map.of("resolutions",List.of(Map.of("status","APPLIED","id","qa-1"))));
        Work owner=row("o","collective.integrate",doc,Map.of("artifact",next),meta);
        var kept=IncrementalReview.partial(json,evidence,List.of(prior,owner),owner,prior,next,"developer",List.of(item));
        assertEquals(Set.of("TASK_DEV"),kept.keySet());
        var data=json.createObjectNode().put("artifactType","implementation-plan");
        data.set("artifact",json.readTree(next));
        data.set("retainedObjects",json.valueToTree(kept));
        ObjectTasks.prepare(data,"developer",true);
        assertEquals(1,data.at("/artifact/nodes").size());
        assertEquals("TASK_TEST",data.at("/artifact/nodes/0/id").asText());
        assertEquals("TASK_DEV",data.at("/retainedObjects/0").asText());
        assertEquals(Set.of("TASK_TEST"),IncrementalReview.carry(json,evidence,owner,prior,List.of(),next,"developer"));
        meta.put("issues",List.of(item));
        assertTrue(IncrementalReview.carry(json,evidence,row("o","collective.integrate",doc,Map.of("artifact",next),meta),prior,List.of(),next,"developer").isEmpty());
    }
}
