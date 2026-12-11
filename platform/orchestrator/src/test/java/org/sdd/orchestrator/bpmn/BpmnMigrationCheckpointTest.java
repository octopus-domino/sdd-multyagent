package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnMigrationCheckpointTest {
    private static final String MATERIAL="{\"schemaVersion\":\"1.0\",\"stepId\":\"requirements\",\"title\":\"Calculator\",\"summary\":\"Scope\",\"nodes\":[{\"id\":\"REQ_SUM\",\"kind\":\"REQUIREMENT\",\"title\":\"Sum\",\"statement\":\"Add numbers\",\"links\":[]}],\"files\":{},\"apiChange\":\"NONE\"}";
    private static final String ANALYST="analyst-reviewer";
    private final ObjectMapper mapper=new ObjectMapper();
    private final Map<String,Node> nodes=new LinkedHashMap<>();
    private final List<Work> history=new ArrayList<>();
    private final Map<String,Object> vars=new TreeMap<>();
    private final Map<String,Object> meta=Map.of("artifactType","requirements","artifactSha256",Workflow.hash(MATERIAL),"role","analyst","dependencies",Map.of());
    private Node node(String id,Kind kind,String role,String op,Map<String,String> inputs,Map<String,String> outputs,Map<String,String> settings){
        var n=new Node(id,kind,role,op,1,inputs,outputs,"",settings,kind==Kind.SERVICE?"NONE_TECHNICAL":"EXISTING");
        nodes.put(id,n);return n;
    }
    private void done(Node n,Map<String,Object> input,Map<String,Object> output,Map<String,Object> evidence){
        n.outputs().forEach((port,variable)->vars.put(variable,output.get(port)));
        String actor=n.kind()==Kind.HUMAN?ANALYST:RuntimeAdmission.WORKER;
        history.add(new Work(UUID.randomUUID().toString(),n.activityId(),n.operationKey(),n.kind().name(),actor,"COMPLETE",input,"hash",
            BpmnProductRuntimeSupport.storedResult(output,evidence),actor));
    }
    private void fixture(){
        for(String input:BpmnProductRuntimeSupport.START_INPUTS)vars.put(DraftProcessCompiler.variable(input),input);
        var req=Map.of("artifactType","requirements");
        done(node("read",Kind.SERVICE,"","kaneo.story.read",Map.of(),Map.of("story","story","revision","storyRev"),Map.of()),Map.of(),Map.of("story","test","revision","rev"),Map.of());
        done(node("pin",Kind.SERVICE,"","knowledge.pin",Map.of(),Map.of("contextPackage","ctx"),Map.of()),Map.of(),Map.of("contextPackage","context-1"),Map.of());
        done(node("p1_taskCreate",Kind.SERVICE,"","kaneo.task.create",Map.of(),Map.of("taskId","task"),Map.of("artifactType","requirements","role","analyst")),Map.of(),Map.of("taskId","task-1"),Map.of());
        done(node("p1_produce",Kind.AGENT,"analyst","agent.execute",Map.of(),Map.of("artifact","material","outcome","outcome"),req),Map.of("task","task-1"),Map.of("artifact",MATERIAL,"outcome","COMPLETED"),meta);
        done(node("p1_review",Kind.HUMAN,"analyst","human.review",Map.of("artifact","material"),Map.of("artifact","material","decision","decision","feedback","feedback"),req),
            Map.of("artifact",MATERIAL),Map.of("artifact",MATERIAL,"decision","APPROVE","feedback",""),meta);
        var receiptMeta=new HashMap<>(meta);
        receiptMeta.put("receipt",Map.of("receiptId","receipt-1","status","PASS","artifactSha256",Workflow.hash(MATERIAL)));
        done(node("p1_validate",Kind.SERVICE,"","artifact.validate",Map.of("artifact","material"),Map.of("receipt","receipt","verdict","verdict"),req),
            Map.of("artifact",MATERIAL),Map.of("receipt","receipt-1","verdict","PASS"),receiptMeta);
        var pending=node("p1_approve_analyst",Kind.HUMAN,"analyst","human.decide",Map.of("artifact","material"),Map.of("decision","decision","feedback","feedback"),req);
        history.add(new Work("pending",pending.activityId(),pending.operationKey(),pending.kind().name(),ANALYST,"PENDING",Map.of("artifact",MATERIAL),"hash",Map.of(),null));
    }
    @Test void exactPendingReviewAndValidationAreRequired(){
        fixture();
        var proof=BpmnMigrationCheckpoint.check(mapper,nodes,history,vars,ANALYST);
        assertEquals("task-1",proof.kaneoTaskId());assertEquals(Workflow.hash(MATERIAL),proof.artifactSha256());
        assertEquals(history.get(4).taskId(),proof.review().taskId());
        var target=new LinkedHashMap<>(nodes);target.remove("p1_approve_analyst");
        var plan=new Node("p1_approvalPlan",Kind.SERVICE,"","approval.plan",1,Map.of("artifact","material"),Map.of("nextRole","next"),"",
            Map.of("artifactType","requirements","roleScopes","analyst=ALL;architect=ALL;qa=ALL;product=ALL"),"NONE_TECHNICAL");
        target.put(plan.activityId(),plan);
        assertEquals(plan,BpmnMigrationCheckpoint.target(nodes,target,history,proof));
        target.remove("p1_pin"); // only the proven completed mapping is permitted
        target.remove("pin");
        assertThrows(ApiError.class,()->BpmnMigrationCheckpoint.target(nodes,target,history,proof));
        vars.put("material",MATERIAL+" ");
        assertThrows(ApiError.class,()->BpmnMigrationCheckpoint.check(mapper,nodes,history,vars,ANALYST));
    }
    @Test void architectCheckpointRequiresActualAnalystApproval(){
        fixture();var pending=history.removeLast();
        Node analyst=nodes.get(pending.activityId());
        done(analyst,Map.of("artifact",MATERIAL),Map.of("decision","APPROVE","feedback",""),meta);
        Node architect=node("p1_approve_architect",Kind.HUMAN,"architect","human.decide",Map.of("artifact","material"),Map.of("decision","decision","feedback","feedback"),Map.of("artifactType","requirements"));
        history.add(new Work("architect-pending",architect.activityId(),architect.operationKey(),"HUMAN","architect-reviewer","PENDING",Map.of("artifact",MATERIAL),"hash",Map.of(),null));
        var proof=BpmnMigrationCheckpoint.check(mapper,nodes,history,vars,ANALYST);
        assertEquals("architect-pending",proof.pending().taskId());
        var planner=new BpmnReviewPlan(mapper,new org.sdd.orchestrator.bpmn.BpmnProductEvidence(mapper));
        var plan=planner.plan(history,"requirements",MATERIAL,BpmnReviewPlan.scopes("analyst=ALL;architect=ALL;qa=ALL;product=ALL","requirements"),proof.review().taskId());
        assertEquals("ARCHITECT",plan.nextRole());
        assertEquals("APPROVED",plan.roles().getFirst().state());
        history.remove(history.size()-2);
        assertThrows(ApiError.class,()->BpmnMigrationCheckpoint.check(mapper,nodes,history,vars,ANALYST));
    }
    @Test void cannotMigrateClaimedWorkOrFailedValidation(){
        fixture();
        var pending=history.removeLast();
        history.add(new Work(pending.taskId(),pending.activityId(),pending.operation(),pending.kind(),pending.assignee(),"CLAIMED",pending.inputs(),pending.inputSha256(),Map.of(),null,1,null));
        assertThrows(ApiError.class,()->BpmnMigrationCheckpoint.check(mapper,nodes,history,vars,ANALYST));
        history.removeLast();history.add(pending);
        var validation=history.get(5);
        var failed=new LinkedHashMap<>(validation.result());failed.put("verdict","FAIL");
        history.set(5,new Work(validation.taskId(),validation.activityId(),validation.operation(),validation.kind(),validation.assignee(),validation.state(),validation.inputs(),validation.inputSha256(),failed,validation.actor()));
        assertThrows(ApiError.class,()->BpmnMigrationCheckpoint.check(mapper,nodes,history,vars,ANALYST));
    }
}
