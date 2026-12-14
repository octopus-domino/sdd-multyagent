package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** Explicit lead disposition of a downstream task question. Content always comes from stored evidence. */
final class StageHandoff {
    private StageHandoff(){}
    static final String PREFIX="Передать при согласовании плана в задачу ";
    static final String PLAN="implementation-plan";
    static ApiError invalid(){return ApiError.invalid("bpmn-handoff-invalid");}

    static Map<String,String> resolve(ObjectMapper mapper,Work plan,String material,String feedback){
        var m=mapper.valueToTree(plan.result().get("_sdd"));
        if(!"COMPLETE".equals(plan.state())||!"collective.plan".equals(plan.operation())||!"HUMAN".equals(plan.result().get("reviewAction"))
            ||!material.equals(plan.inputs().get("artifact"))||!PLAN.equals(m.path("artifactType").asText())
            ||!m.path("decisions").isArray()||m.path("decisions").size()!=1)throw invalid();
        var issue=m.path("decisions").get(0);
        String target=issue.path("target").asText();
        if(!feedback.equals(PREFIX+target+" · "+plan.taskId())||target.equals("DOCUMENT")||target.isBlank()
            ||issue.path("recommendation").asText().isBlank()||issue.path("observation").asText().isBlank())throw invalid();
        var doc=BpmnReviewFeedback.parse(mapper,material);
        if(!PLAN.equals(doc.path("stepId").asText()))throw invalid();
        JsonNode task=null;
        for(var node:doc.path("nodes"))if(target.equals(node.path("id").asText())){
            if(task!=null)throw invalid();
            task=node;
        }
        if(task==null||!"TASK".equals(task.path("kind").asText())||!"test-plan".equals(task.path("artifactType").asText())
            ||!"qa".equals(task.path("role").asText())||!"qa".equals(issue.path("from").asText()))throw invalid();
        return Map.of("severity",issue.path("severity").asText(),"stage","test-plan","task",target,"role","qa","planTaskId",plan.taskId(),
            "question",issue.path("observation").asText(),"instruction",issue.path("recommendation").asText(),
            "sourceTaskId",issue.path("sourceTaskId").asText(),"issueId",issue.path("id").asText(),"planSha256",Workflow.hash(material));
    }
    /** Remove only the precise finding explicitly assigned to QA on this unchanged revision.
     * Other findings, new model outputs and stronger severities still require a human decision. */
    static boolean covered(BpmnProductEvidence evidence,BpmnCollectiveReview.Round round,BpmnCollectiveReview.Issue issue){
        var producer=round.producer();
        if(!"human.review".equals(producer.operation())||!"APPROVE".equals(producer.result().get("decision"))
            ||!"qa".equals(issue.from())||!PLAN.equals(evidence.type(producer))||!"lead".equals(evidence.meta(producer).path("role").asText())
            ||producer.actor()==null||!producer.actor().equals(producer.assignee())||
            !(producer.inputs().get("artifact") instanceof String material)||!material.equals(producer.result().get("artifact")))return false;
        var h=evidence.meta(producer).path("stageHandoff");
        return h.isObject()&&Workflow.hash(material).equals(h.path("planSha256").asText())&&
            issue.target().equals(h.path("task").asText())&&issue.id().equals(h.path("issueId").asText())&&
            issue.severity().equals(h.path("severity").asText())&&issue.observation().equals(h.path("question").asText())&&
            issue.recommendation().equals(h.path("instruction").asText())&&
            round.reviews().stream().anyMatch(r->r.taskId().equals(issue.sourceTaskId())&&
                h.path("sourceTaskId").asText().equals(evidence.meta(r).path("reusedOpinionTaskId").asText("-")));
    }
    static JsonNode accepted(BpmnProductEvidence evidence,List<Work> history){
        var accepted=evidence.dependencies(history,"test-plan").get(PLAN);
        if(accepted==null)return null;
        for(var w:history)if(w.taskId().equals(accepted.sourceTaskId())&&"human.review".equals(w.operation())&&
            "COMPLETE".equals(w.state())&&"APPROVE".equals(w.result().get("decision"))&&w.actor()!=null&&w.actor().equals(w.assignee())){
            var handoff=evidence.meta(w).path("stageHandoff");
            if(handoff.isObject()&&"lead".equals(evidence.meta(w).path("role").asText())&&accepted.sha256().equals(handoff.path("planSha256").asText()))return handoff;
        }
        return null;
    }
}
