package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import org.springframework.http.HttpStatus;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Validates role decisions and proposes human edits for a new validation cycle. */
record ProductHumanDecisions(Config config, ObjectMapper mapper, BpmnProductEvidence evidence, ProductHistory records) {
    Result human(Context x,Access.Identity actor,String artifact,String decision,String feedback,Map<String,String> targets){
        Node n=x.node();String type=n.settings().getOrDefault("artifactType","");
        if(n.kind()!=Kind.HUMAN||!actor.id().equals(config.humans().get(n.role())))throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        actor.require("approve:"+n.role());var in=x.input();var history=x.history();
        if("implementation-plan".equals(type)&&!artifact.isBlank()&&
            ("APPROVE".equals(decision)||"human.produce".equals(n.operationKey())||"human.rework".equals(n.operationKey())))
            PlanTasks.read(records.json(artifact));
        if("human.work".equals(n.operationKey()))throw ApiError.invalid("bpmn-untyped-human-work");
        if("human.produce".equals(n.operationKey())||"human.rework".equals(n.operationKey())){
            if(!type.equals(evidence.artifactType(artifact)))throw blocked();
            BpmnArtifactProtection.verify(records.json(artifact),records.locks(history,type));
            return result(Map.of("artifact",artifact,"outcome","COMPLETED"),artifactMeta(type,artifact,n.role()));
        }
        if(!Set.of("APPROVE","REWORK","REJECT").contains(decision)||BpmnHumanEdit.reference(mapper,feedback))
            throw ApiError.invalid("bpmn-human-decision");
        String before=value(in,"artifact");
        if(!type.equals(evidence.artifactType(before)))throw blocked();
        if("implementation-plan".equals(type)&&artifact.isBlank()&&"APPROVE".equals(decision))PlanTasks.read(records.json(before));
        List<Map<String,String>> handoffs=List.of();
        if("APPROVE".equals(decision)&&feedback.startsWith(StageHandoff.PREFIX)){
            String policy=BpmnCollectiveReview.policyOf(n);
            if(!"human.review".equals(n.operationKey())||!before.equals(artifact)||policy.isBlank()||
                !n.role().equals(BpmnCollectiveReview.policy(policy).owner()))throw StageHandoff.invalid();
            evidence.requireCollectiveFinal(history,type,before,policy);
            Work plan=history.stream().filter(w->"COMPLETE".equals(w.state())&&"collective.plan".equals(w.operation())&&
                type.equals(evidence.type(w))).reduce((a,b)->b).orElseThrow(StageHandoff::invalid);
            handoffs=StageHandoff.resolve(mapper,plan,before,feedback,targets,actor.id());
            feedback="Итоговые решения по замечаниям: "+handoffs.size();
        }else if("APPROVE".equals(decision)&&!BpmnCollectiveReview.policyOf(n).isBlank()&&
            BpmnCollectiveReview.pending(evidence,history,type,before))throw ApiError.invalid("bpmn-decision-required");
        boolean reviewerEdit="human.decide".equals(n.operationKey())&&!artifact.isBlank()&&!artifact.equals(before);
        if(reviewerEdit){
            // Only the v2 scoped artifact decision can submit an exact human-authored amendment.
            // It is a return for revalidation, not APPROVE on the old or the unvalidated new material.
            String scope=n.settings().getOrDefault("approvalScope","");
            if(!Set.of("APPROVE","REWORK").contains(decision)||scope.isBlank()||feedback.length()>1000||
                feedback.stripLeading().startsWith("{\"schemaVersion\":\"sdd-review-1\""))
                throw ApiError.invalid("bpmn-human-edit-requires-rework");
            evidence.validation(history,type,before);
            var proposal=BpmnHumanEdit.prepare(mapper,before,artifact,n.role(),actor.id(),feedback,records.locks(history,type));
            Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,before,n.role()));
            meta.putAll(new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,before,scope));
            meta.put("humanEditProposal",proposal);
            // The graph uses REWORK to apply and validate the material. This is NOT a second human decision:
            // an explicit APPROVE of the edited document becomes effective only after exact readback and PASS.
            if("APPROVE".equals(decision)){
                meta.put("humanEditApprovalIntent",true);
                meta.put("humanEditApproval",new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,proposal.artifact(),scope));
            }
            return result(Map.of("decision","REWORK","feedback",BpmnHumanEdit.reference(mapper,proposal)),meta);
        }
        if(!"APPROVE".equals(decision)&&feedback.isBlank())throw ApiError.invalid("bpmn-human-decision");
        if("human.review".equals(n.operationKey())){
            evidence.currentIndex(history,type,before);
            if(artifact.isBlank())artifact=before;
            if("APPROVE".equals(decision)&&before.equals(artifact)){
                for(int i=history.size()-1;i>=0;i--){
                    var check=history.get(i);
                    if("artifact.validate".equals(check.operation())&&"COMPLETE".equals(check.state())&&before.equals(check.inputs().get("artifact"))){
                        if("FAIL".equals(check.result().get("verdict")))throw ApiError.invalid("bpmn-validation-failed");
                        break;
                    }
                }
            }
            if(!type.equals(evidence.artifactType(artifact)))throw blocked();
            BpmnArtifactProtection.edited(records.json(before),records.json(artifact),records.locks(history,type));
            String boundFeedback=BpmnReviewFeedback.bind(mapper,feedback,artifact,n.role(),actor.id());
            Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,artifact,n.role()));
            if(!handoffs.isEmpty())meta.put("stageHandoffs",handoffs);
            String scope=n.settings().getOrDefault("approvalScope","");
            if(!scope.isBlank()){
                meta.putAll(new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,artifact,scope));
                meta.put("reviewIntent",decision);
            }
            return result(Map.of("artifact",artifact,"decision",decision,"feedback",boundFeedback),meta);
        }
        if(!"human.decide".equals(n.operationKey())||!artifact.isBlank()&&!artifact.equals(before))throw blocked();
        if("APPROVE".equals(decision))evidence.validation(history,type,before);
        String boundFeedback=BpmnReviewFeedback.bind(mapper,feedback,before,n.role(),actor.id());
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,before,n.role()));
        String scope=n.settings().getOrDefault("approvalScope","");
        if(!scope.isBlank())meta.putAll(new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,before,scope));
        return result(Map.of("decision",decision,"feedback",boundFeedback),meta);
    }

    @Override public String toString(){return "ProductHumanDecisions";}
}
