package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Require collective evidence and role approvals before accepting an artifact. */
record ProductApprovals(ObjectMapper mapper, BpmnProductEvidence evidence) {
    Result runApprovalPlan(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");
        var scopes=BpmnReviewPlan.scopes(n.settings().get("roleScopes"),type);
        boolean teamReview="REQUIRED".equals(n.settings().get("teamReview"));
        if(teamReview)BpmnPeerReview.requireBoth(mapper,evidence,history,material);
        String collective=BpmnCollectiveReview.policyOf(n);
        if(!collective.isBlank())evidence.requireCollectiveFinal(history,type,material,collective);
        var plan=new BpmnReviewPlan(mapper,evidence).plan(history,type,material,scopes,x.legacyReviewTaskId());
        var current=history.get(evidence.currentIndex(history,type,material));
        if(StageHandoff.approved(current)&&plan.nextRole().equalsIgnoreCase(evidence.meta(current).path("role").asText())&&
            history.subList(history.indexOf(current)+1,history.size()).stream().anyMatch(w->"COMPLETE".equals(w.state())&&
                "stage.register".equals(w.operation())&&"FINAL".equals(w.result().get("route"))&&type.equals(evidence.type(w))))
            throw ApiError.invalid("bpmn-approved-review-mismatch");
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,material,""));
        m.put("roleScopes",n.settings().get("roleScopes"));m.put("approvalPlan",plan);
        if(teamReview)m.put("teamReview","REQUIRED");
        if(!collective.isBlank())m.put("collectivePolicy",collective);
        if(!x.legacyReviewTaskId().isBlank())m.put("legacyReviewTaskId",x.legacyReviewTaskId());
        m.put("dependencies",evidence.hashes(evidence.dependencies(history,type)));
        m.put("validationTaskId",evidence.validation(history,type,material).taskId());
        return result(Map.of("nextRole",plan.nextRole()),m);
    }

    Result runArtifactAccept(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");
        if(!BpmnCollectiveReview.policyOf(n).isBlank())evidence.requireCollectiveFinal(history,type,material,BpmnCollectiveReview.policyOf(n));
        evidence.approved(history,type,material);
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,material,""));m.put("dependencies",evidence.hashes(evidence.dependencies(history,type)));
        return result(Map.of("artifactRevision",material),m);
    }
}
