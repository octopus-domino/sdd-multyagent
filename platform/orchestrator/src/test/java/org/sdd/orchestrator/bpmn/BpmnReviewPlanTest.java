package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnReviewPlanTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
    private final BpmnReviewPlan planner=new BpmnReviewPlan(mapper,evidence);
    private final String base="""
        {"schemaVersion":"1.0","stepId":"requirements","title":"Calculator","summary":"Scope","apiChange":"NONE","nodes":[
        {"id":"REQ_SUM","kind":"REQUIREMENT","title":"Sum","statement":"Add numbers","links":[]},
        {"id":"AC_SUM","kind":"CRITERION","title":"Example","statement":"2+3=5","links":["REQ_SUM"]}],"files":{}}
        """.strip();
    private final Map<String,String> scopes=BpmnReviewPlan.scopes("analyst=ALL;architect=ALL;qa=ALL;product=KINDS:REQUIREMENT","requirements");
    private Work row(String op,String material,String role,Map<String,Object> inputs,Map<String,Object> outputs,Map<String,Object> extra){
        Map<String,Object> m=new LinkedHashMap<>(Map.of("artifactType","requirements","artifactSha256",Workflow.hash(material),"role",role,"dependencies",Map.of()));
        m.putAll(extra);
        return new Work(UUID.randomUUID().toString(),"step",op,op.startsWith("human.")?"HUMAN":"SERVICE",role,"COMPLETE",inputs,"hash",
            BpmnProductRuntimeSupport.storedResult(outputs,m),role+"-reviewer");
    }
    private void produce(List<Work> h,String op,String material){
        h.add(row(op,material,"analyst",Map.of(),Map.of("artifact",material),Map.of()));
    }
    private void validate(List<Work> h,String material,String verdict){
        h.add(row("artifact.validate",material,"",Map.of("artifact",material),Map.of("verdict",verdict),Map.of()));
    }
    private void decide(List<Work> h,String op,String material,String role,String result){
        var extra=planner.decisionMeta(h,"requirements",material,scopes.get(role));
        Map<String,Object> out=new HashMap<>(Map.of("decision",result,"feedback",""));
        if("human.review".equals(op))out.put("artifact",material);
        h.add(row(op,material,role,Map.of("artifact",material),out,extra));
    }
    @Test void ownerReviewIsOneHumanDecisionOnlyAfterExactValidation(){
        List<Work> h=new ArrayList<>();produce(h,"agent.execute",base);validate(h,base,"PASS");
        assertEquals("ANALYST",planner.plan(h,"requirements",base,scopes).nextRole());
        decide(h,"human.review",base,"analyst","APPROVE");
        assertThrows(ApiError.class,()->planner.plan(h,"requirements",base,scopes));
        validate(h,base,"PASS");
        assertEquals("ARCHITECT",planner.plan(h,"requirements",base,scopes).nextRole());
    }
    @Test void returnInitiatorFirstAndOnlyIdenticalScopeCarried(){
        List<Work> h=new ArrayList<>();produce(h,"agent.execute",base);validate(h,base,"PASS");
        decide(h,"human.review",base,"analyst","APPROVE");validate(h,base,"PASS");
        decide(h,"human.decide",base,"architect","APPROVE");decide(h,"human.decide",base,"qa","APPROVE");
        decide(h,"human.decide",base,"product","APPROVE");
        assertEquals("COMPLETE",planner.plan(h,"requirements",base,scopes).nextRole());
        decide(h,"human.decide",base,"architect","REWORK");
        String changed=base.replace("2+3=5","1+4=5");
        produce(h,"agent.rework",changed);validate(h,changed,"PASS");
        var plan=planner.plan(h,"requirements",changed,scopes);
        assertEquals("ARCHITECT",plan.nextRole());
        assertEquals("CARRIED",plan.roles().stream().filter(r->r.role().equals("product")).findFirst().orElseThrow().state());
        var analyst=plan.roles().stream().filter(r->r.role().equals("analyst")).findFirst().orElseThrow();
        assertEquals("CHANGED",analyst.state());assertTrue(analyst.pendingParts().contains("AC_SUM"));assertTrue(analyst.retainedParts().contains("REQ_SUM"));
        decide(h,"human.decide",changed,"architect","APPROVE");
        assertEquals("ANALYST",planner.plan(h,"requirements",changed,scopes).nextRole());
    }
    @Test void acceptanceRequiresTheCompletePlanForExactCurrentRevision(){
        List<Work> h=new ArrayList<>();produce(h,"agent.execute",base);validate(h,base,"PASS");
        decide(h,"human.review",base,"analyst","APPROVE");validate(h,base,"PASS");
        decide(h,"human.decide",base,"architect","APPROVE");decide(h,"human.decide",base,"qa","APPROVE");
        decide(h,"human.decide",base,"product","APPROVE");
        assertThrows(ApiError.class,()->evidence.approved(h,"requirements",base));
        var plan=planner.plan(h,"requirements",base,scopes);
        String validation=evidence.validation(h,"requirements",base).taskId();
        h.add(row("approval.plan",base,"",Map.of("artifact",base),Map.of("nextRole","COMPLETE"),
            Map.of("roleScopes","analyst=ALL;architect=ALL;qa=ALL;product=KINDS:REQUIREMENT","approvalPlan",plan,"validationTaskId",validation)));
        assertDoesNotThrow(()->evidence.approved(h,"requirements",base));
        decide(h,"human.decide",base,"architect","REWORK");
        assertThrows(ApiError.class,()->evidence.approved(h,"requirements",base));
    }
    @Test void migrationReusesOnlyTheExactPreviouslyReviewedAndValidatedRevision(){
        List<Work> h=new ArrayList<>();produce(h,"agent.execute",base);
        Work legacy=row("human.review",base,"analyst",Map.of("artifact",base),Map.of("artifact",base,"decision","APPROVE","feedback",""),Map.of());
        // The helper uses HUMAN and records a real assignee separately in production.
        legacy=new Work(legacy.taskId(),legacy.activityId(),legacy.operation(),legacy.kind(),"analyst-reviewer",legacy.state(),
            legacy.inputs(),legacy.inputSha256(),legacy.result(),"analyst-reviewer");
        h.add(legacy);validate(h,base,"PASS");
        String proof=legacy.taskId();
        assertEquals("ANALYST",planner.plan(h,"requirements",base,scopes).nextRole());
        assertEquals("ARCHITECT",planner.plan(h,"requirements",base,scopes,proof).nextRole());
        decide(h,"human.decide",base,"architect","REWORK");
        produce(h,"agent.rework",base);validate(h,base,"PASS");
        assertEquals("ARCHITECT",planner.plan(h,"requirements",base,scopes,proof).nextRole());
        assertEquals("REQUIRED",planner.plan(h,"requirements",base,scopes,proof).roles().stream().filter(r->r.role().equals("analyst")).findFirst().orElseThrow().state());
    }
    @Test void rejectUnknownOrEmptyScopeAndMissingMandatoryRole(){
        assertFalse(BpmnReviewPlan.validScope("KINDS:UNKNOWN"));
        assertThrows(ApiError.class,()->planner.parts(base,"KINDS:ADR"));
        assertThrows(ApiError.class,()->BpmnReviewPlan.scopes("analyst=ALL;architect=ALL","requirements"));
    }

    @Test void changedRequirementReopensItsCriterionWithoutExpandingTheProductScope(){
        List<Work> h=new ArrayList<>();produce(h,"agent.execute",base);validate(h,base,"PASS");
        decide(h,"human.review",base,"analyst","APPROVE");validate(h,base,"PASS");
        decide(h,"human.decide",base,"product","APPROVE");
        String next=base.replace("Add numbers","Add decimal numbers");
        produce(h,"agent.rework",next);validate(h,next,"PASS");
        var plan=planner.plan(h,"requirements",next,scopes);
        var analyst=plan.roles().stream().filter(r->r.role().equals("analyst")).findFirst().orElseThrow();
        assertTrue(analyst.pendingParts().containsAll(List.of("REQ_SUM","AC_SUM")));
        assertFalse(analyst.retainedParts().contains("AC_SUM"));
        assertEquals(List.of("REQ_SUM"),plan.roles().stream().filter(r->r.role().equals("product")).findFirst().orElseThrow().pendingParts());
    }
    @Test void oldFocusedPlansKeepOnlyRealReviewersAndPreserveSignedHistory(){
        for(String type:List.of("code","developer-review","pr-review")){
            String roles=switch(type){
                case "code"->"developer=ALL;lead=ALL;peer=ALL";
                case "developer-review"->"developer=ALL;peer=ALL;lead=ALL";
                default->"lead=ALL;peer=ALL;qa=ALL";
            };
            String policy=type.equals("pr-review")?"lead;architect;1":"developer;lead;1";
            var input=Map.of("artifact","material");
            var plan=new BpmnOperationContract.Node("plan",BpmnOperationContract.Kind.SERVICE,"","approval.plan",1,
                input,Map.of("nextRole","next"),"",Map.of("artifactType",type,"collectivePolicy",policy,"roleScopes",roles),"NONE_TECHNICAL");
            var settings=new HashMap<>(Map.of("artifactType",type,"collectivePolicy",policy,"approvalScope","ALL"));
            var peer=new BpmnOperationContract.Node("old",BpmnOperationContract.Kind.HUMAN,"peer","human.decide",1,input,Map.of(),"",settings,"EXISTING");
            var nodes=List.of(plan,peer);
            assertEquals(plan,ApprovalTransition.target(peer,nodes).orElseThrow());
            var current=ApprovalTransition.current(plan,nodes);
            assertEquals(roles.replace(";peer=ALL",""),current.settings().get("roleScopes"));
            assertEquals(roles,plan.settings().get("roleScopes"));
            assertTrue(BpmnReviewPlan.scopes(roles,type).containsKey("peer"));
            assertEquals(type.equals("pr-review")?Set.of("lead","qa"):Set.of("developer","lead"),BpmnProductEvidence.requiredRoles(type));
            settings.put("externalApproval","REQUIRED");
            var external=new BpmnOperationContract.Node("protected",peer.kind(),"peer","human.decide",1,input,Map.of(),"",settings,"EXISTING");
            assertTrue(ApprovalTransition.target(external,List.of(plan,external)).isEmpty());
            assertSame(plan,ApprovalTransition.current(plan,List.of(plan,external)));
            assertTrue(ApprovalTransition.target(peer,List.of(plan,plan,peer)).isEmpty());
        }
    }
}
