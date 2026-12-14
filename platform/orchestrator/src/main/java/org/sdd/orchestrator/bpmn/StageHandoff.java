package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnRuntimeRoute.*;

/** Route only recorded findings, with explicit disposition by the current document owner. */
final class StageHandoff {
    private StageHandoff(){}
    static final String PREFIX="SDD-HANDOFF-1 ";
    static ApiError invalid(){return ApiError.invalid("bpmn-handoff-invalid");}
    record Ref(String sourceTaskId,String issueId){}

    /** Reachability starts at acceptance. A retry edge must not reopen an earlier stage. */
    static Map<String,Map<String,String>> targets(List<Step> steps,List<Edge> edges,List<Work> history){
        Map<String,List<String>> graph=new HashMap<>();
        for(var e:edges)graph.computeIfAbsent(e.from(),k->new ArrayList<>()).add(e.to());
        Set<String> started=new HashSet<>();
        history.forEach(w->started.add(w.activityId()));
        var producers=steps.stream().filter(s->"agent.execute".equals(s.operation())&&
            !s.role().isBlank()&&BpmnProductOperations.artifactType(s.artifactType())).toList();
        var busy=new HashSet<String>();
        for(var s:steps)if(started.contains(s.id())&&Set.of("agent.execute","stage.receive").contains(s.operation()))busy.add(s.artifactType());
        Map<String,Map<String,String>> result=new LinkedHashMap<>();
        for(var source:steps){
            if(!"artifact.accept".equals(source.operation())||!BpmnProductOperations.artifactType(source.artifactType()))continue;
            var queue=new ArrayDeque<String>();queue.add(source.id());
            var reachable=new HashSet<String>();
            while(!queue.isEmpty()){
                var id=queue.removeFirst();
                if(reachable.add(id))queue.addAll(graph.getOrDefault(id,List.of()));
            }
            var excluded=new HashSet<>(BpmnArtifactPolicy.current().dependencies(source.artifactType()));
            excluded.add(source.artifactType());excluded.addAll(busy);
            Map<String,String> roles=new LinkedHashMap<>();
            for(var p:producers)if(reachable.contains(p.id())&&!excluded.contains(p.artifactType())){
                if(roles.putIfAbsent(p.artifactType(),p.role())!=null)excluded.add(p.artifactType());
            }
            roles.keySet().removeAll(excluded);
            result.put(source.artifactType(),Collections.unmodifiableMap(roles));
        }
        return Collections.unmodifiableMap(result);
    }

    static List<Map<String,String>> resolve(ObjectMapper mapper,Work plan,String material,String feedback,
                                             Map<String,String> destinations,String actor){
        var m=mapper.valueToTree(plan.result().get("_sdd"));
        if(!"COMPLETE".equals(plan.state())||!"collective.plan".equals(plan.operation())||!"HUMAN".equals(plan.result().get("reviewAction"))
            ||!material.equals(plan.inputs().get("artifact"))||!feedback.startsWith(PREFIX)||!m.path("decisions").isArray()||
            !m.path("issues").isArray())throw invalid();
        var request=BpmnReviewFeedback.parse(mapper,feedback.substring(PREFIX.length()));
        var routes=request.path("routes");
        if(request.size()!=2||!plan.taskId().equals(request.path("plan").asText())||!routes.isArray()||routes.isEmpty())throw invalid();
        var source=m.path("artifactType").asText();
        if(!source.equals(BpmnReviewFeedback.parse(mapper,material).path("stepId").asText()))throw invalid();
        var known=new HashMap<Ref,JsonNode>();
        var required=new HashSet<Ref>();
        for(String key:List.of("issues","decisions"))for(var issue:m.path(key)){
            var id=new Ref(issue.path("sourceTaskId").asText(),issue.path("id").asText());
            if(id.sourceTaskId().isBlank()||id.issueId().isBlank())throw invalid();
            known.put(id,issue);
            if("decisions".equals(key))required.add(id);
        }
        var result=new ArrayList<Map<String,String>>();
        for(var route:routes){
            String stage=route.path("stage").asText();
            var id=new Ref(route.path("sourceTaskId").asText(),route.path("issueId").asText());
            var issue=known.remove(id);
            boolean closed=stage.isEmpty()&&route.path("reason").isTextual()&&!route.path("reason").asText().isBlank()&&route.path("reason").asText().length()<=1000;
            if(!route.path("stage").isTextual()||route.size()!=(closed?4:3)||issue==null||source.equals(stage)||(!closed&&!destinations.containsKey(stage))||
                issue.path("recommendation").asText().isBlank()||issue.path("observation").asText().isBlank())throw invalid();
            required.remove(id);
            var entry=new TreeMap<String,String>();
            entry.put("sourceStage",source);entry.put("stage",stage);entry.put("role",destinations.getOrDefault(stage,""));
            if(closed)entry.put("reason",route.path("reason").asText().strip());
            entry.put("from",issue.path("from").asText());entry.put("actor",actor);entry.put("planTaskId",plan.taskId());
            entry.put("task",issue.path("target").asText());entry.put("severity",issue.path("severity").asText());
            entry.put("question",issue.path("observation").asText());entry.put("instruction",issue.path("recommendation").asText());
            entry.put("sourceTaskId",id.sourceTaskId());entry.put("issueId",id.issueId());entry.put("planSha256",Workflow.hash(material));
            result.add(entry);
        }
        if(!required.isEmpty())throw invalid();
        return List.copyOf(result);
    }

    // Read existing single-item receipts as well as new batches. No rewrite of process history.
    static List<JsonNode> entries(JsonNode meta){
        var result=new ArrayList<JsonNode>();
        if(meta.path("stageHandoffs").isArray())meta.path("stageHandoffs").forEach(result::add);
        else if(meta.path("stageHandoff").isObject())result.add(meta.path("stageHandoff"));
        return result;
    }
    static boolean approved(Work w){
        return "human.review".equals(w.operation())&&"HUMAN".equals(w.kind())&&"COMPLETE".equals(w.state())&&
            "APPROVE".equals(w.result().get("decision"))&&w.actor()!=null&&w.actor().equals(w.assignee())&&
            w.inputs().get("artifact") instanceof String material&&material.equals(w.result().get("artifact"));
    }
    static boolean covered(BpmnProductEvidence evidence,BpmnCollectiveReview.Round round,BpmnCollectiveReview.Issue issue){
        var producer=round.producer();
        if(!approved(producer))return false;
        String hash=Workflow.hash((String)producer.inputs().get("artifact"));
        return entries(evidence.meta(producer)).stream().anyMatch(h->hash.equals(h.path("planSha256").asText())&&
            issue.target().equals(h.path("task").asText())&&issue.id().equals(h.path("issueId").asText())&&
            issue.severity().equals(h.path("severity").asText())&&issue.observation().equals(h.path("question").asText())&&
            issue.recommendation().equals(h.path("instruction").asText())&&
            round.reviews().stream().anyMatch(r->r.taskId().equals(issue.sourceTaskId())&&
                h.path("sourceTaskId").asText().equals(evidence.meta(r).path("reusedOpinionTaskId").asText("-"))));
    }
    static List<JsonNode> accepted(BpmnProductEvidence evidence,List<Work> history,String destination){
        var result=new ArrayList<JsonNode>();
        Map<String,BpmnProductEvidence.Accepted> accepted=null;
        for(var w:history)if(approved(w)){
            var meta=evidence.meta(w);
            for(var h:entries(meta)){
                if(!destination.equals(h.path("stage").asText()))continue;
                if(accepted==null)accepted=evidence.accepted(history);
                String source=evidence.type(w);
                var pin=accepted.get(source);
                if(pin==null||!w.taskId().equals(pin.sourceTaskId())||!pin.sha256().equals(h.path("planSha256").asText()))continue;
                evidence.requireAccepted(history,source,pin.content());
                result.add(h);
            }
        }
        return List.copyOf(result);
    }
}
