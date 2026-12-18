package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/** Compatibility only for the three standard focused routes published before retirement of peer.
 * Keep historical plans and decisions verbatim for evidence verification. */
final class ApprovalTransition {
    private ApprovalTransition(){}
    private static final Map<String,String> LEGACY=Map.of(
        "code","developer=ALL;lead=ALL;peer=ALL",
        "developer-review","developer=ALL;peer=ALL;lead=ALL",
        "pr-review","lead=ALL;peer=ALL;qa=ALL");
    static Node current(Node plan,Collection<Node> nodes){
        String type=plan.settings().getOrDefault("artifactType","");
        if(!"approval.plan".equals(plan.operationKey())||plan.kind()!=Kind.SERVICE||!LEGACY.containsKey(type)
            ||!LEGACY.get(type).equals(plan.settings().get("roleScopes")))return plan;
        String policy="pr-review".equals(type)?"lead;architect;1":"developer;lead;1";
        if(!policy.equals(plan.settings().get("collectivePolicy")))return plan;
        var peers=nodes.stream().filter(n->type.equals(n.settings().get("artifactType"))&&"peer".equals(n.role())).toList();
        if(peers.size()!=1)return plan;
        Node wait=peers.getFirst();
        if(wait.kind()!=Kind.HUMAN||!"human.decide".equals(wait.operationKey())||
           !"ALL".equals(wait.settings().get("approvalScope"))||!policy.equals(wait.settings().get("collectivePolicy"))||
           "REQUIRED".equals(wait.settings().get("externalApproval"))||
           !plan.inputs().containsKey("artifact")||!plan.inputs().equals(wait.inputs()))return plan;
        var settings=new HashMap<>(plan.settings());
        String scopes=LEGACY.get(type).replace(";peer=ALL","");
        BpmnReviewPlan.scopes(scopes,type);
        settings.put("roleScopes",scopes);
        return new Node(plan.activityId(),plan.kind(),plan.role(),plan.operationKey(),plan.operationRevision(),
            plan.inputs(),plan.outputs(),plan.instruction(),settings,plan.taskBinding());
    }

    static Optional<Node> target(Node wait,Collection<Node> nodes){
        if(wait==null||!"peer".equals(wait.role())||!"human.decide".equals(wait.operationKey()))return Optional.empty();
        var plans=nodes.stream().filter(n->"approval.plan".equals(n.operationKey())&&
            Objects.equals(wait.settings().get("artifactType"),n.settings().get("artifactType"))).toList();
        return plans.size()==1&&current(plans.getFirst(),nodes)!=plans.getFirst()?Optional.of(plans.getFirst()):Optional.empty();
    }
}
