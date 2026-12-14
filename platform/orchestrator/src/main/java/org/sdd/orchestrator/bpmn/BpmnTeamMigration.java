package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Kind;
import static org.sdd.orchestrator.bpmn.BpmnMigrationCheckpoint.blocked;

/** Only an unclaimed, validated requirements human wait in the exact v2 package may enter v3. */
public final class BpmnTeamMigration {
    private BpmnTeamMigration(){}
    /** v4 -> v5 keeps the same human wait. No model invocation, task replay or reassignment. */
    static BpmnMigrationCheckpoint.Proof decisionWait(ObjectMapper mapper,Map<String,Node> source,List<Work> history,
            Map<String,Object> live,Map<String,String> humans){
        var waits=history.stream().filter(w->Set.of("PENDING","CLAIMED","UNKNOWN").contains(w.state())).toList();
        if(waits.size()!=1)throw blocked("not-single-wait");
        Work pending=waits.getFirst();
        Node n=source.get(pending.activityId());
        if(n==null||n.kind()!=Kind.HUMAN||!"HUMAN".equals(pending.kind())||!"PENDING".equals(pending.state())||
            pending.attempts()!=0||!pending.result().isEmpty()||!n.operationKey().equals(pending.operation())||
            !Set.of("human.review","human.decide").contains(n.operationKey())||BpmnCollectiveReview.policyOf(n).isBlank()||
            n.settings().getOrDefault("approvalScope","").isBlank()||!pending.assignee().equals(humans.get(n.role())))
            throw blocked("checkpoint-not-supported");
        if(!pending.inputs().keySet().equals(Set.of("artifact"))||!(pending.inputs().get("artifact") instanceof String material)||
            !material.equals(live.get(n.inputs().get("artifact"))))throw blocked("input-mismatch");
        String type=n.settings().get("artifactType");
        var evidence=new BpmnProductEvidence(mapper);
        if(!type.equals(evidence.artifactType(material)))throw blocked("input-mismatch");
        var validation=evidence.validation(history,type,material);
        var receipt=evidence.meta(validation).path("receipt");
        if(!"PASS".equals(receipt.path("status").asText())||!Workflow.hash(material).equals(receipt.path("artifactSha256").asText())||
            !receipt.path("receiptId").asText().equals(validation.result().get("receipt")))throw blocked("validation-not-proven");
        evidence.requireCollectiveFinal(history,type,material,BpmnCollectiveReview.policyOf(n));
        Work plan=history.stream().filter(w->"COMPLETE".equals(w.state())&&"approval.plan".equals(w.operation())&&
            type.equals(evidence.type(w))).reduce((a,c)->c).orElseThrow(()->blocked("review-not-proven"));
        if(!material.equals(plan.inputs().get("artifact"))||!n.role().toUpperCase(Locale.ROOT).equals(plan.result().get("nextRole"))||
            !validation.taskId().equals(evidence.meta(plan).path("validationTaskId").asText()))throw blocked("review-not-proven");
        String task=history.stream().filter(w->"COMPLETE".equals(w.state())&&type.equals(evidence.type(w))&&
            "agent.execute".equals(w.operation())).map(w->(String)w.inputs().get("task")).filter(Objects::nonNull)
            .reduce((a,c)->c).orElseThrow(()->blocked("task-mismatch"));
        if(task.isBlank())throw blocked("task-mismatch");
        return new BpmnMigrationCheckpoint.Proof(pending,plan,validation,Workflow.hash(material),task,new TreeMap<>(live));
    }
    static Node decisionTarget(Map<String,Node> source,Map<String,Node> target,BpmnMigrationCheckpoint.Proof proof){
        if(!target.entrySet().containsAll(source.entrySet()))throw blocked("target-history-mapping");
        return target.get(proof.pending().activityId());
    }
    public static BpmnMigrationCheckpoint.Proof check(ObjectMapper mapper,Map<String,Node> source,List<Work> history,
            Map<String,Object> live,Map<String,String> humans,String legacyReview){
        var pendingRows=history.stream().filter(w->Set.of("PENDING","CLAIMED","UNKNOWN").contains(w.state())).toList();
        if(pendingRows.size()!=1)throw blocked("not-single-wait");
        Work pending=pendingRows.getFirst();Node n=source.get(pending.activityId());
        if(n==null||n.kind()!=Kind.HUMAN||!"PENDING".equals(pending.state())||pending.attempts()!=0||
            !Set.of("human.review","human.decide").contains(n.operationKey())||!n.operationKey().equals(pending.operation())||
            !"requirements".equals(n.settings().get("artifactType"))||!"ALL".equals(n.settings().get("approvalScope"))||
            !Objects.equals(humans.get(n.role()),pending.assignee())||!pending.result().isEmpty()||
            !pending.inputs().keySet().equals(Set.of("artifact")))throw blocked("checkpoint-not-supported");
        if(!(pending.inputs().get("artifact") instanceof String material)||!material.equals(live.get(n.inputs().get("artifact"))))
            throw blocked("input-mismatch");
        BpmnProductEvidence evidence=new BpmnProductEvidence(mapper);
        Work current=history.get(evidence.currentIndex(history,"requirements",material));
        Work validation=evidence.validation(history,"requirements",material);
        var receipt=evidence.meta(validation).path("receipt");
        if(!"PASS".equals(receipt.path("status").asText())||!Workflow.hash(material).equals(receipt.path("artifactSha256").asText())||
            !Objects.equals(validation.result().get("receipt"),receipt.path("receiptId").asText()))throw blocked("validation-not-proven");
        Work review=legacyReview.isBlank()?current:history.stream().filter(w->w.taskId().equals(legacyReview)&&"COMPLETE".equals(w.state())).findFirst().orElseThrow(()->blocked("review-not-proven"));
        String task="";
        for(Work w:history)if("COMPLETE".equals(w.state())){
            if(!Set.of("kaneo.story.read","knowledge.pin","kaneo.task.create","kaneo.task.rework","agent.execute","agent.rework","human.review","human.decide","artifact.validate","approval.plan","agent.review","agent.integrate","review.plan").contains(w.operation()))
                throw blocked("later-work-exists");
            Node contract=source.get(w.activityId());
            if(contract==null){
                // Historical v1 redundant analyst approval, preserved by the prior migration.
                if(legacyReview.isBlank()||!"human.decide".equals(w.operation())||!w.activityId().endsWith("_approve_analyst"))throw blocked("target-history-mapping");
            }else if(!contract.operationKey().equals(w.operation())||
                !Set.of("","requirements").contains(contract.settings().getOrDefault("artifactType","")))throw blocked("later-work-exists");
            if("kaneo.task.create".equals(w.operation())){
                if(!task.isEmpty()||!(w.result().get("taskId") instanceof String id)||id.isBlank())throw blocked("task-mismatch");
                task=id;
            }
        }
        if(task.isBlank())throw blocked("task-mismatch");
        Map<String,Object> variables=new TreeMap<>();
        live.forEach((key,value)->{
            if(value instanceof String||value instanceof Boolean||value instanceof Integer||value instanceof Long)variables.put(key,value);
            else throw blocked("variable-mismatch");
        });
        return new BpmnMigrationCheckpoint.Proof(pending,review,validation,Workflow.hash(material),task,Collections.unmodifiableMap(variables));
    }
    /** Upgrade from the exact v3 package at the still-unaccepted requirements wait.
     * Retire only the v3-specific advisory capabilities; every previously shared contract is preserved. */
    public static Node collectiveTarget(Map<String,Node> source,Map<String,Node> destination,BpmnMigrationCheckpoint.Proof proof){
        for(Node a:source.values()){
            String type=a.settings().getOrDefault("artifactType","");
            if(Set.of("agent.review","agent.integrate","review.plan").contains(a.operationKey())){
                if(!"requirements".equals(type)||destination.containsKey(a.activityId()))throw blocked("target-history-mapping");
                continue;
            }
            Node b=destination.get(a.activityId());
            if(b==null||a.kind()!=b.kind()||!a.role().equals(b.role())||!a.operationKey().equals(b.operationKey())||
                a.operationRevision()!=b.operationRevision()||!a.inputs().equals(b.inputs())||!a.outputs().equals(b.outputs())||
                !a.taskBinding().equals(b.taskBinding())||!a.instruction().equals(b.instruction()))throw blocked("target-history-mapping");
            Map<String,String> expected=new HashMap<>(a.settings());
            if("approval.plan".equals(a.operationKey())&&"requirements".equals(type))expected.remove("teamReview");
            if(Set.of("approval.plan","artifact.accept").contains(a.operationKey())||
                Set.of("human.review","human.decide").contains(a.operationKey())&&!expected.getOrDefault("approvalScope","").isBlank()){
                String policy=BpmnCollectiveReview.policyOf(b);BpmnCollectiveReview.policy(policy);expected.put("collectivePolicy",policy);
            }
            if("sandbox.test".equals(a.operationKey()))expected.put("commitFirst","REQUIRED");
            if("git.pr.upsert".equals(a.operationKey()))expected.put("checkedCommit","REQUIRED");
            if(!expected.equals(b.settings()))throw blocked("target-history-mapping");
        }
        var plans=destination.values().stream().filter(n->"approval.plan".equals(n.operationKey())&&"requirements".equals(n.settings().get("artifactType"))).toList();
        if(plans.size()!=1)throw blocked("target-contract");
        String role=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(plans.getFirst())).reviewers().getFirst();
        var reviews=destination.values().stream().filter(n->"collective.review".equals(n.operationKey())&&role.equals(n.role())&&"requirements".equals(n.settings().get("artifactType"))).toList();
        if(reviews.size()!=1||!reviews.getFirst().inputs().equals(source.get(proof.pending().activityId()).inputs()))throw blocked("target-contract");
        return reviews.getFirst();
    }
    public static Node target(Map<String,Node> source,Map<String,Node> destination,BpmnMigrationCheckpoint.Proof proof){
        // All old contracts must survive byte-for-byte, apart from the one explicitly extended approval-plan setting.
        for(Node a:source.values()){
            Node b=destination.get(a.activityId());
            if(b==null||a.kind()!=b.kind()||!a.role().equals(b.role())||!a.operationKey().equals(b.operationKey())||
                a.operationRevision()!=b.operationRevision()||!a.inputs().equals(b.inputs())||!a.outputs().equals(b.outputs())||
                !a.taskBinding().equals(b.taskBinding())||!a.instruction().equals(b.instruction()))throw blocked("target-history-mapping");
            Map<String,String> expected=new HashMap<>(a.settings());
            if("approval.plan".equals(a.operationKey())&&"requirements".equals(expected.get("artifactType")))expected.put("teamReview","REQUIRED");
            if(!expected.equals(b.settings()))throw blocked("target-history-mapping");
        }
        Node old=source.get(proof.pending().activityId());
        var reviews=destination.values().stream().filter(n->"agent.review".equals(n.operationKey())&&"architect".equals(n.role())&&"requirements".equals(n.settings().get("artifactType"))).toList();
        if(reviews.size()!=1||!reviews.getFirst().inputs().equals(old.inputs()))throw blocked("target-contract");
        return reviews.getFirst();
    }
}
