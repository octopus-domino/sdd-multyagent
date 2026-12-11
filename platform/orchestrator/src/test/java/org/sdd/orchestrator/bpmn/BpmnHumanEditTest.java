package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnHumanEditTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
    private final String base="""
        {"schemaVersion":"1.0","stepId":"requirements","title":"Calculator","summary":"Scope","nodes":[
        {"id":"REQ_SUM","kind":"REQUIREMENT","title":"Sum","statement":"Add numbers","links":[]},
        {"id":"AC_SUM","kind":"CRITERION","title":"Example","statement":"2+3=5","links":["REQ_SUM"]}],"files":{},"apiChange":"NONE"}
        """.strip();
    private final String after=base.replace("Add numbers","Add decimals exactly as specified by the architect");
    private Map<String,Object> meta(String role,String content){
        return new LinkedHashMap<>(Map.of("artifactType","requirements","artifactSha256",Workflow.hash(content),"role",role,"dependencies",Map.of()));
    }
    private Work row(String id,String op,String role,Map<String,Object> in,Map<String,Object> out,Map<String,Object> meta){
        String actor=role+"-reviewer";
        return new Work(id,"activity",op,op.startsWith("human.")?"HUMAN":"SERVICE",actor,"COMPLETE",in,"hash",
            BpmnProductRuntimeSupport.storedResult(out,meta),actor);
    }
    private List<Work> history(BpmnHumanEdit.Proposal proposal){
        List<Work> history=new ArrayList<>();
        history.add(row("producer","agent.execute","analyst",Map.of(),Map.of("artifact",base),meta("analyst",base)));
        history.add(row("validation","artifact.validate","",Map.of("artifact",base),Map.of("verdict","PASS"),meta("",base)));
        Map<String,Object> metadata=meta("architect",base);metadata.put("approvalScope","ALL");metadata.put("humanEditProposal",proposal);
        history.add(row("reviewer-edit","human.decide","architect",Map.of("artifact",base),
            Map.of("decision","REWORK","feedback",BpmnHumanEdit.reference(mapper,proposal)),metadata));
        return history;
    }
    @Test void exactHumanWordingAppliedWithOriginalAuthorAndLocks()throws Exception{
        var locks=BpmnArtifactProtection.Locks.empty();
        var proposal=BpmnHumanEdit.prepare(mapper,base,after,"architect","architect-reviewer","Clarify",locks);
        var reference=BpmnHumanEdit.reference(mapper,proposal);
        assertFalse(reference.contains("Add decimals"));
        var result=BpmnHumanEdit.resolve(mapper,evidence,history(proposal),"requirements",base,reference,Map.of("architect","architect-reviewer"),locks);
        assertEquals(after,result.proposal().artifact());assertEquals("reviewer-edit",result.sourceTaskId());
        assertEquals(List.of("REQ_SUM"),result.proposal().changedTargets());
        var nextLocks=BpmnArtifactProtection.edited(mapper.readTree(base),mapper.readTree(after),locks);
        assertThrows(IllegalArgumentException.class,()->BpmnArtifactProtection.verify(mapper.readTree(base),nextLocks));
    }
    @Test void refusesUnprovenReferenceWrongActorOrNewerProducer(){
        var locks=BpmnArtifactProtection.Locks.empty();
        var proposal=BpmnHumanEdit.prepare(mapper,base,after,"architect","architect-reviewer","",locks);
        String ref=BpmnHumanEdit.reference(mapper,proposal);
        var h=history(proposal);
        assertThrows(ApiError.class,()->BpmnHumanEdit.resolve(mapper,evidence,h,"requirements",base,ref,Map.of("architect","different"),locks));
        assertThrows(ApiError.class,()->BpmnHumanEdit.resolve(mapper,evidence,h,"requirements",base,ref.replace("architect-reviewer","other"),Map.of("architect","architect-reviewer"),locks));
        h.add(row("new-producer","agent.rework","analyst",Map.of(),Map.of("artifact",base),meta("analyst",base)));
        assertThrows(ApiError.class,()->BpmnHumanEdit.resolve(mapper,evidence,h,"requirements",base,ref,Map.of("architect","architect-reviewer"),locks));
    }
    @Test void appliedEditMustBeValidatedBeforePlanAndGoesBackToReviewer(){
        var locks=BpmnArtifactProtection.Locks.empty();
        var proposal=BpmnHumanEdit.prepare(mapper,base,after,"architect","architect-reviewer","Clarify",locks);
        var h=history(proposal);
        var applied=BpmnHumanEdit.resolve(mapper,evidence,h,"requirements",base,BpmnHumanEdit.reference(mapper,proposal),Map.of("architect","architect-reviewer"),locks);
        var metadata=meta("architect",after);metadata.put("humanEditApplied",true);metadata.put("executionMode","EXACT_HUMAN_EDIT_NO_MODEL");
        metadata.put("humanEditSourceTaskId",applied.sourceTaskId());metadata.put("humanEditAuthor",applied.proposal().actor());
        h.add(row("applied","agent.rework","architect",Map.of("previousRevision",base),Map.of("artifact",applied.proposal().artifact()),metadata));
        var planner=new BpmnReviewPlan(mapper,evidence);
        var scopes=BpmnReviewPlan.scopes("analyst=ALL;architect=ALL;qa=ALL;product=ALL","requirements");
        assertThrows(ApiError.class,()->planner.plan(h,"requirements",after,scopes));
        h.add(row("new-validation","artifact.validate","",Map.of("artifact",after),Map.of("verdict","PASS"),meta("",after)));
        assertEquals("ARCHITECT",planner.plan(h,"requirements",after,scopes).nextRole());
    }
    @Test void explicitAmendmentApprovalIsEffectiveOnlyAfterExactAppliedRevisionAndPass(){
        var proposal=BpmnHumanEdit.prepare(mapper,base,after,"architect","architect-reviewer","Clarify",BpmnArtifactProtection.Locks.empty());
        var h=history(proposal);
        var planner=new BpmnReviewPlan(mapper,evidence);
        var scopes=BpmnReviewPlan.scopes("analyst=ALL;architect=ALL;qa=ALL;product=ALL","requirements");
        Work source=h.removeLast();
        var meta=new LinkedHashMap<String,Object>(meta("architect",base));
        meta.put("approvalScope","ALL");meta.put("humanEditProposal",proposal);
        meta.put("humanEditApprovalIntent",true);meta.put("humanEditApproval",planner.decisionMeta(h,"requirements",after,"ALL"));
        h.add(row(source.taskId(),"human.decide","architect",source.inputs(),Map.of("decision","REWORK","feedback",BpmnHumanEdit.reference(mapper,proposal)),meta));
        var m=meta("architect",after);m.put("humanEditApplied",true);m.put("executionMode","EXACT_HUMAN_EDIT_NO_MODEL");
        m.put("humanEditSourceTaskId",source.taskId());m.put("humanEditAuthor","architect-reviewer");m.put("humanEditBaseSha256",proposal.baseSha256());
        h.add(row("applied","agent.rework","architect",Map.of("previousRevision",base),Map.of("artifact",after),m));
        assertThrows(ApiError.class,()->planner.plan(h,"requirements",after,scopes));
        h.add(row("pass","artifact.validate","",Map.of("artifact",after),Map.of("verdict","PASS"),meta("",after)));
        var plan=planner.plan(h,"requirements",after,scopes);
        assertEquals("ANALYST",plan.nextRole());
        assertEquals("APPROVED",plan.roles().stream().filter(r->r.role().equals("architect")).findFirst().orElseThrow().state());
        var failed=new ArrayList<>(h);failed.removeLast();failed.add(row("fail","artifact.validate","",Map.of("artifact",after),Map.of("verdict","FAIL"),meta("",after)));
        assertThrows(ApiError.class,()->planner.plan(failed,"requirements",after,scopes));
        var analystMeta=meta("analyst",after);analystMeta.putAll(planner.decisionMeta(h,"requirements",after,"ALL"));
        h.add(row("analyst-delta","human.review","analyst",Map.of("artifact",after),Map.of("artifact",after,"decision","APPROVE","feedback",""),analystMeta));
        h.add(row("pass-after-analyst","artifact.validate","",Map.of("artifact",after),Map.of("verdict","PASS"),meta("",after)));
        assertEquals("QA",planner.plan(h,"requirements",after,scopes).nextRole());
        assertEquals("APPROVED",planner.plan(h,"requirements",after,scopes).roles().stream().filter(r->r.role().equals("architect")).findFirst().orElseThrow().state());
    }
    @Test void canAddNewRequirementAndCriterionWithoutChangingExistingIds()throws Exception{
        var doc=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(base);
        var nodes=(com.fasterxml.jackson.databind.node.ArrayNode)doc.path("nodes");
        nodes.addObject().put("id","REQ_MORE").put("kind","REQUIREMENT").put("title","More").put("statement","More requirements").putArray("links");
        nodes.addObject().put("id","AC_MORE").put("kind","CRITERION").put("title","More example").put("statement","Expected result").putArray("links").add("REQ_MORE");
        var proposal=BpmnHumanEdit.prepare(mapper,base,doc.toString(),"architect","architect-reviewer","",BpmnArtifactProtection.Locks.empty());
        assertEquals(List.of("AC_MORE","REQ_MORE"),proposal.changedTargets());
        nodes.remove(0);
        assertThrows(ApiError.class,()->BpmnHumanEdit.prepare(mapper,base,doc.toString(),"architect","architect-reviewer","",BpmnArtifactProtection.Locks.empty()));
    }
}
