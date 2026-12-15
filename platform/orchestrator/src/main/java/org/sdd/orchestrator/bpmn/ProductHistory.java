package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Reconstructs dependencies, protected edits and prior review evidence without network access. */
record ProductHistory(ObjectMapper mapper, BpmnProductEvidence evidence, Map<String,ModelPin> modelPins) {
    JsonNode json(String text){try{return mapper.readTree(text);}catch(Exception invalid){throw ApiError.invalid("bpmn-work-json");}}
    String encode(Object value){try{return mapper.writeValueAsString(value);}catch(Exception invalid){throw ApiError.invalid("bpmn-work-json");}}
    List<String> dependencyContent(List<Work> history,String type){
        Set<String> direct=Set.copyOf(BpmnArtifactPolicy.current().rule(type).dependsOn());
        List<String> result=new ArrayList<>();
        for(var dependency:evidence.dependencies(history,type).values()){
            if(direct.contains(dependency.type()))result.add(dependency.content());
            else{
                // Transitive context retains the traceability nodes, but not unrelated source files.
                var original=json(dependency.content());
                var summary=mapper.createObjectNode().put("stepId",dependency.type()).put("sha256",dependency.sha256())
                    .put("title",original.path("title").asText()).put("summary",original.path("summary").asText()).put("projection","TRACEABILITY_ONLY");
                summary.set("nodes",original.path("nodes"));
                result.add(encode(summary));
            }
        }
        return List.copyOf(result);
    }
    Map<String,Object> factualEvidence(List<Work> history,String type){
        Map<String,Object> result=new LinkedHashMap<>();
        for(Work w:history)if("COMPLETE".equals(w.state())){
            switch(w.operation()){
                case "git.commit"->{result.remove("sandbox");result.remove("prDecision");result.remove("pullRequest");}
                case "git.pr.upsert"->{
                    result.put("pullRequest",w.result());
                    var tested=mapper.valueToTree(result.get("sandbox")).path("_sdd").path("commitSha");
                    if(!tested.isTextual()||!tested.asText().equals(w.result().get("headSha")))result.remove("sandbox");
                    result.remove("prDecision");
                }
                case "sandbox.test"->result.put("sandbox",w.result());
                case "git.pr.await"->result.put("prDecision",w.result());
                default->{}
            }
        }
        var handoffs=StageHandoff.accepted(evidence,history,type);
        // v4 and stages already in progress at migration have no receive receipt.
        var received=history.stream().filter(w->"COMPLETE".equals(w.state())&&"stage.receive".equals(w.operation())&&
            type.equals(evidence.type(w))).reduce((a,b)->b);
        if(received.isPresent()&&!mapper.valueToTree(handoffs).equals(evidence.meta(received.get()).path("incoming")))throw blocked();
        if(!handoffs.isEmpty())result.put("stageHandoffs",handoffs);
        return result;
    }
    BpmnArtifactProtection.Locks locks(List<Work> history,String type){
        BpmnArtifactProtection.Locks result=BpmnArtifactProtection.Locks.empty();
        for(Work w:history)if("COMPLETE".equals(w.state())&&type.equals(evidence.type(w))){
            if("human.review".equals(w.operation())){
                String before=value(w.inputs(),"artifact"),after=value(w.result(),"artifact");
                result=BpmnArtifactProtection.edited(json(before),json(after),result);
            }else if("agent.rework".equals(w.operation())&&evidence.meta(w).path("humanEditApplied").asBoolean(false)){
                String before=value(w.inputs(),"previousRevision"),after=value(w.result(),"artifact");
                // Metadata is emitted only by the verified human edit provider branch.
                result=BpmnArtifactProtection.edited(json(before),json(after),result);
            }
        }
        return result;
    }
    ReviewContext collectiveContext(List<Work> history,String type,String material){
        String original=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.story.read".equals(w.operation()))
            .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        String context=history.stream().filter(w->"COMPLETE".equals(w.state())&&"knowledge.pin".equals(w.operation()))
            .map(w->w.result().get("contextPackage")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        int current=evidence.currentIndex(history,type,material);
        String task="";
        for(int i=current;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!type.equals(evidence.type(w)))continue;
            if(Set.of("agent.execute","agent.rework").contains(w.operation())){
                task=value(w.inputs(),"task");break;
            }
        }
        if(task.isBlank())throw blocked();
        return new ReviewContext(UUID.fromString(context),original,task);
    }
    Map<String,Object> collectiveMeta(String type,String material,String role,BpmnCollectiveReview.Policy policy,List<Work> history){
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,material,role));
        meta.put("collectivePolicy",policy.canonical());
        meta.put("producerTaskId",history.get(evidence.currentIndex(history,type,material)).taskId());
        var deps=evidence.dependencies(history,type);
        meta.put("dependencyHashes",evidence.hashes(deps));meta.put("dependencyRevisions",evidence.revisions(deps));
        return meta;
    }
    List<Map<String,Object>> collectiveMessages(List<Work> history,String type,String material,List<Work> reviews){
        List<Map<String,Object>> messages=new ArrayList<>();
        for(Work w:reviews)messages.add(Map.of("kind","CURRENT_PEER_OPINION","taskId",w.taskId(),
            "role",evidence.meta(w).path("role").asText(),"opinion",w.result().get("opinion")));
        var decisions=HumanDecisionLedger.messages(history,type,null);
        messages.addAll(decisions);
        Work producer=history.get(evidence.currentIndex(history,type,material));
        for(int i=history.indexOf(producer);i>=0;i--){
            Work source=history.get(i);
            if(!"COMPLETE".equals(source.state())||!type.equals(evidence.type(source)))continue;
            if("agent.execute".equals(source.operation()))break;
            if("agent.rework".equals(source.operation())){
                if(!evidence.meta(source).path("humanEditApplied").asBoolean()&&
                    (decisions.isEmpty()||!(HumanDecisionLedger.HEADER+decisions.getLast().get("answer")).equals(source.inputs().get("feedback"))))
                    messages.add(Map.of("kind","HUMAN_FEEDBACK","taskId",source.taskId(),"feedback",value(source.inputs(),"feedback")));
                break;
            }
        }
        if("collective.integrate".equals(producer.operation())){
            var m=evidence.meta(producer);
            messages.add(Map.of("kind","OWNER_INTEGRATION","taskId",producer.taskId(),"role",m.path("role").asText(),
                "baseSha256",m.path("collectiveBaseSha256").asText(),"newSha256",Workflow.hash(material),
                "issues",m.path("issues"),"resolutions",m.path("inference").path("resolutions"),"changedTargets",m.path("inference").path("changedTargets")));
        }
        return List.copyOf(messages);
    }
    Work verifiedCommit(List<Work> history,String sha){
        Work commit=history.stream().filter(w->"COMPLETE".equals(w.state())&&"git.commit".equals(w.operation())).reduce((a,b)->b).orElseThrow(ProductData::blocked);
        if(!sha.equals(commit.result().get("headSha")))throw blocked();
        var accepted=evidence.accepted(history);
        for(String type:List.of("code","automated-tests")){
            var a=accepted.get(type);if(a==null)throw blocked();
            evidence.requireAccepted(history,type,a.content());
            if(!a.sha256().equals(evidence.meta(commit).path("code".equals(type)?"codeSha256":"testsSha256").asText()))throw blocked();
            if(!a.equals(evidence.accepted(history.subList(0,history.indexOf(commit))).get(type)))throw blocked();
        }
        return commit;
    }
    record ReviewContext(UUID contextId,String story,String taskId){}
    ReviewContext reviewContext(List<Work> history){
        String original=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.story.read".equals(w.operation()))
            .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        String context=history.stream().filter(w->"COMPLETE".equals(w.state())&&"knowledge.pin".equals(w.operation()))
            .map(w->w.result().get("contextPackage")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        String task=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.task.create".equals(w.operation())&&"requirements".equals(evidence.type(w)))
            .map(w->w.result().get("taskId")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        return new ReviewContext(UUID.fromString(context),original,task);
    }
    Map<String,Object> decodeOpinionMeta(Work prior){
        Object raw=prior.result().get("_sdd");
        if(!(raw instanceof Map<?,?>))throw blocked();
        return mapper.convertValue(raw,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
    }
    Map<String,Object> inferenceMeta(BpmnAgentExecutor.Candidate candidate,String role){
        return Map.of("modelProfile",modelPins.get(role).profile(),"modelRevision",candidate.modelRevision(),"modelSha256",candidate.modelSha256(),
            "roleSha256",candidate.roleSha256(),"contextId",candidate.contextId().toString(),"inference",candidate.inference());
    }

    @Override public String toString(){return "ProductHistory";}
}
