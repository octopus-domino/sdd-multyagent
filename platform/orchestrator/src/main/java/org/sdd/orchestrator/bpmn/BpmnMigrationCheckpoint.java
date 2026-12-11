package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Kind;
import org.springframework.http.HttpStatus;

/** First admitted transition: CALC v1, validated requirements, redundant owner approval -> v2 approval plan.
 * This is not a general-purpose change-state API. Completed work is never replayed. */
public final class BpmnMigrationCheckpoint {
    private static final Set<String> ALLOWED=Set.of("kaneo.story.read","knowledge.pin","kaneo.task.create","kaneo.task.rework",
        "agent.execute","agent.rework","human.review","human.decide","artifact.validate");
    private BpmnMigrationCheckpoint(){}
    public record Proof(Work pending,Work review,Work validation,String artifactSha256,String kaneoTaskId,Map<String,Object> variables){}
    public static ApiError blocked(String reason){return new ApiError(HttpStatus.CONFLICT,"bpmn-migration-"+reason);}
    private static String value(Map<String,Object> data,String key){Object x=data.get(key);return x instanceof String s?s:"";}
    public static Proof check(ObjectMapper mapper,Map<String,Node> source,List<Work> history,Map<String,Object> liveVariables,String analyst){
        var unresolved=history.stream().filter(w->Set.of("PENDING","CLAIMED","UNKNOWN").contains(w.state())).toList();
        if(unresolved.size()!=1)throw blocked("not-single-wait");
        Work pending=unresolved.getFirst();
        Node old=source.get(pending.activityId());
        if(!"PENDING".equals(pending.state())||pending.attempts()!=0||old==null||old.kind()!=Kind.HUMAN||
            !"HUMAN".equals(pending.kind())||!"human.decide".equals(pending.operation())||!"human.decide".equals(old.operationKey())||
            !Set.of("analyst","architect").contains(old.role())||!"requirements".equals(old.settings().get("artifactType"))||
            !old.settings().getOrDefault("approvalScope","").isBlank()||!pending.activityId().endsWith("_approve_"+old.role())||
            analyst==null||("analyst".equals(old.role())?!analyst.equals(pending.assignee()):pending.assignee().isBlank()||analyst.equals(pending.assignee()))||!pending.result().isEmpty()||!pending.inputs().keySet().equals(Set.of("artifact")))
            throw blocked("checkpoint-not-supported");
        String material=value(pending.inputs(),"artifact");
        if(material.isBlank()||!material.equals(liveVariables.get(old.inputs().get("artifact"))))throw blocked("input-mismatch");
        BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
        Work review=history.get(evidence.currentIndex(history,"requirements",material));
        Work validation=evidence.validation(history,"requirements",material);
        if(!"human.review".equals(review.operation())||!"HUMAN".equals(review.kind())||!analyst.equals(review.actor())||
            !analyst.equals(review.assignee())||!"analyst".equals(evidence.meta(review).path("role").asText())||
            !"APPROVE".equals(value(review.result(),"decision"))||!evidence.meta(review).path("approvalScope").asText("").isBlank()||
            !Workflow.hash(material).equals(evidence.meta(review).path("artifactSha256").asText()))
            throw blocked("review-not-proven");
        if(!"artifact.validate".equals(validation.operation())||!"PASS".equals(value(validation.result(),"verdict"))||
            !evidence.meta(validation).path("receipt").isObject()||
            !"PASS".equals(evidence.meta(validation).path("receipt").path("status").asText())||
            !Workflow.hash(material).equals(evidence.meta(validation).path("receipt").path("artifactSha256").asText())||
            !value(validation.result(),"receipt").equals(evidence.meta(validation).path("receipt").path("receiptId").asText())||
            value(validation.result(),"receipt").isBlank())
            throw blocked("validation-not-proven");
        var done=history.stream().filter(w->"COMPLETE".equals(w.state())).toList();
        int validationIndex=done.indexOf(validation);
        if(validationIndex<0||history.stream().anyMatch(w->!"PENDING".equals(w.state())&&!"COMPLETE".equals(w.state())))
            throw blocked("history-not-supported");
        if("analyst".equals(old.role())){
            if(validationIndex!=done.size()-1)throw blocked("history-not-supported");
        }else{
            // The architect checkpoint is eligible only after exactly one real analyst decision
            // on the validated material. No subsequent write or decision may be skipped.
            if(validationIndex!=done.size()-2)throw blocked("history-not-supported");
            Work approval=done.getLast();Node approvalNode=source.get(approval.activityId());
            if(approvalNode==null||!"human.decide".equals(approvalNode.operationKey())||
                !"analyst".equals(approvalNode.role())||!"requirements".equals(approvalNode.settings().get("artifactType"))||
                !"human.decide".equals(approval.operation())||!"HUMAN".equals(approval.kind())||
                !analyst.equals(approval.actor())||!analyst.equals(approval.assignee())||
                !"analyst".equals(evidence.meta(approval).path("role").asText())||
                !"APPROVE".equals(value(approval.result(),"decision"))||!material.equals(value(approval.inputs(),"artifact"))||
                !Workflow.hash(material).equals(evidence.meta(approval).path("artifactSha256").asText()))
                throw blocked("analyst-approval-not-proven");
        }
        Map<String,Object> expected=new TreeMap<>();
        String taskId="";int story=0,knowledge=0,creates=0;
        for(Work w:done){
            Node n=source.get(w.activityId());
            if(n==null||!n.operationKey().equals(w.operation())||!n.kind().name().equals(w.kind())||!ALLOWED.contains(w.operation()))
                throw blocked("history-not-supported");
            String type=n.settings().getOrDefault("artifactType","");
            if(!type.isBlank()&&!"requirements".equals(type))throw blocked("later-work-exists");
            if("kaneo.story.read".equals(w.operation()))story++;
            if("knowledge.pin".equals(w.operation()))knowledge++;
            if("kaneo.task.create".equals(w.operation())){
                if(!"requirements".equals(type)||!"analyst".equals(n.settings().get("role")))throw blocked("task-mismatch");
                creates++;taskId=value(w.result(),"taskId");
                if(taskId.isBlank())throw blocked("task-mismatch");
            }
            if(Set.of("agent.execute","agent.rework").contains(w.operation())&&!taskId.equals(value(w.inputs(),"task")))throw blocked("task-mismatch");
            if("kaneo.task.rework".equals(w.operation())&&!taskId.equals(value(w.inputs(),"taskId")))throw blocked("task-mismatch");
            for(var output:n.outputs().entrySet()){
                Object result=w.result().get(output.getKey());
                if(!(result instanceof String))throw blocked("history-output-missing");
                expected.put(output.getValue(),result);
            }
        }
        if(story!=1||knowledge!=1||creates!=1)throw blocked("intake-not-proven");
        for(String input:BpmnProductRuntimeSupport.START_INPUTS){
            String key=DraftProcessCompiler.variable(input);
            if(!(liveVariables.get(key) instanceof String))throw blocked("variable-missing");
            expected.put(key,liveVariables.get(key));
        }
        for(var entry:expected.entrySet())if(!Objects.equals(entry.getValue(),liveVariables.get(entry.getKey())))throw blocked("variable-mismatch");
        return new Proof(pending,review,validation,Workflow.hash(material),taskId,Collections.unmodifiableMap(expected));
    }
    public static Node target(Map<String,Node> source,Map<String,Node> destination,List<Work> history,Proof proof){
        var plans=destination.values().stream().filter(n->"approval.plan".equals(n.operationKey())&&"requirements".equals(n.settings().get("artifactType"))).toList();
        if(plans.size()!=1)throw blocked("target-not-v2");
        Node plan=plans.getFirst(),old=source.get(proof.pending().activityId());
        Node corresponding=destination.get(old.activityId());
        boolean compatibleWait="analyst".equals(old.role())?corresponding==null:
            corresponding!=null&&"human.decide".equals(corresponding.operationKey())&&corresponding.kind()==Kind.HUMAN&&
            old.role().equals(corresponding.role())&&old.inputs().equals(corresponding.inputs())&&old.outputs().equals(corresponding.outputs())&&
            "requirements".equals(corresponding.settings().get("artifactType"))&&"ALL".equals(corresponding.settings().get("approvalScope"));
        if(plan.kind()!=Kind.SERVICE||!compatibleWait||
            !plan.inputs().equals(old.inputs())||
            !BpmnReviewPlan.scopes(plan.settings().get("roleScopes"),"requirements").equals(Map.of("analyst","ALL","architect","ALL","qa","ALL","product","ALL")))
            throw blocked("target-contract");
        for(Work w:history)if("COMPLETE".equals(w.state())){
            Node from=source.get(w.activityId()),to=destination.get(w.activityId());
            if(to==null){
                // Removed, redundant owner confirmation from a previous cycle may remain in history.
                if(!"human.decide".equals(from.operationKey())||!"analyst".equals(from.role())||!from.activityId().endsWith("_approve_analyst"))
                    throw blocked("target-history-mapping");
            }else if(!from.inputs().equals(to.inputs())||!from.outputs().equals(to.outputs())||
                !from.operationKey().equals(to.operationKey())||from.operationRevision()!=to.operationRevision()||
                from.kind()!=to.kind()||!Objects.equals(from.role(),to.role())||!from.taskBinding().equals(to.taskBinding()))
                throw blocked("target-history-mapping");
        }
        return plan;
    }
}
