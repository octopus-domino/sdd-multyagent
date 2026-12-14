package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.springframework.http.HttpStatus;

/** Mandatory safety predicates, independent of the order or placement of BPMN steps. */
public final class BpmnProductEvidence {
    private final ObjectMapper mapper;
    public BpmnProductEvidence(ObjectMapper mapper){this.mapper=mapper;}
    public record Accepted(String type,String content,String sha256,Map<String,String> dependencies,String sourceTaskId,Map<String,String> dependencyRevisions){}
    private static ApiError blocked(){return new ApiError(HttpStatus.CONFLICT,"bpmn-evidence-required");}
    public JsonNode meta(Work w){return mapper.valueToTree(w.result().getOrDefault("_sdd",Map.of()));}
    public String type(Work w){return meta(w).path("artifactType").asText("");}
    private static boolean done(Work w){return "COMPLETE".equals(w.state());}
    private static String string(Map<String,Object> value,String key){Object x=value.get(key);return x instanceof String s?s:"";}
    public String artifactType(String content){
        try{JsonNode node=mapper.readTree(content);String type=node.path("stepId").asText("");if(!BpmnProductOperations.artifactType(type))throw blocked();return type;}
        catch(java.io.IOException e){throw blocked();}
    }
    /** Current material is the last actual producer/editor result for the named type. */
    public int currentIndex(List<Work> history,String type,String content){
        for(int i=history.size()-1;i>=0;i--){
            Work w=history.get(i);
            if(!done(w)||!type.equals(type(w))||!Set.of("agent.execute","agent.rework","agent.integrate","collective.integrate","human.produce","human.rework","human.review").contains(w.operation()))continue;
            if(!content.equals(string(w.result(),"artifact")))throw blocked();return i;
        }
        throw blocked();
    }
    public Map<String,Accepted> accepted(List<Work> history){
        Map<String,Accepted> map=new LinkedHashMap<>();
        Map<String,Work> producers=new HashMap<>();
        for(Work w:history)if(done(w)){
            if(Set.of("agent.execute","agent.rework","agent.integrate","collective.integrate","human.produce","human.rework","human.review").contains(w.operation()))producers.put(type(w),w);
            if(!"artifact.accept".equals(w.operation()))continue;
            JsonNode m=meta(w);String type=m.path("artifactType").asText(""),content=string(w.result(),"artifactRevision"),sha=m.path("artifactSha256").asText("");
            if(!BpmnProductOperations.artifactType(type)||!Workflow.hash(content).equals(sha))throw blocked();
            Map<String,String> deps=new LinkedHashMap<>();m.path("dependencies").fields().forEachRemaining(e->deps.put(e.getKey(),e.getValue().asText()));
            Work producer=producers.get(type);
            if(producer==null||!content.equals(string(producer.result(),"artifact")))throw blocked();
            Map<String,String> revisionPins=new TreeMap<>();
            for(var dep:deps.entrySet()){
                Accepted pinned=map.get(dep.getKey());
                Work current=producers.get(dep.getKey());
                if(pinned==null||current==null||!pinned.sha256().equals(dep.getValue())||!pinned.sourceTaskId().equals(current.taskId()))throw blocked();
                revisionPins.put(dep.getKey(),pinned.sourceTaskId());
            }
            map.remove(type);map.put(type,new Accepted(type,content,sha,Map.copyOf(deps),producer.taskId(),Map.copyOf(revisionPins)));
        }
        return map;
    }
    public Map<String,Accepted> dependencies(List<Work> history,String current){
        Map<String,Accepted> all=accepted(history);
        Map<String,Accepted> valid=new LinkedHashMap<>();
        var policy=BpmnArtifactPolicy.current();
        for(String type:policy.dependencies(current)){
            Accepted a=all.get(type);
            if(a==null)throw blocked();
            if(!a.sourceTaskId().equals(history.get(currentIndex(history,type,a.content())).taskId()))throw blocked();
            Map<String,String> expected=new TreeMap<>(),revisions=new TreeMap<>();
            for(String prerequisite:policy.dependencies(type)){
                Accepted pinned=valid.get(prerequisite);
                if(pinned==null)throw blocked();
                expected.put(prerequisite,pinned.sha256());revisions.put(prerequisite,pinned.sourceTaskId());
            }
            if(!expected.equals(a.dependencies())||!revisions.equals(a.dependencyRevisions()))throw blocked();
            valid.put(type,a);
        }
        return Collections.unmodifiableMap(valid);
    }
    public Map<String,String> hashes(Map<String,Accepted> dependencies){
        Map<String,String> result=new TreeMap<>();dependencies.forEach((key,value)->result.put(key,value.sha256()));
        return Collections.unmodifiableMap(result);
    }
    public Map<String,String> revisions(Map<String,Accepted> dependencies){
        Map<String,String> result=new TreeMap<>();dependencies.forEach((key,value)->result.put(key,value.sourceTaskId()));
        return Collections.unmodifiableMap(result);
    }
    public Work validation(List<Work> history,String type,String content){
        int current=currentIndex(history,type,content);var pinned=dependencies(history,type);Map<String,String> dependencies=hashes(pinned);
        for(int i=history.size()-1;i>current;i--){
            Work w=history.get(i);if(!done(w)||!"artifact.validate".equals(w.operation())||!type.equals(type(w)))continue;
            JsonNode m=meta(w);
            if(!"PASS".equals(string(w.result(),"verdict"))||!Workflow.hash(content).equals(m.path("artifactSha256").asText())
                ||!content.equals(string(w.inputs(),"artifact"))||!mapper.valueToTree(dependencies).equals(m.path("dependencies")))throw blocked();
            if(!revisions(pinned).equals(revisions(dependencies(history.subList(0,i),type))))throw blocked();
            return w;
        }
        throw blocked();
    }
    private Work originalPlan(List<Work> history,String type,String material,String raw){
        var round=BpmnCollectiveReview.round(mapper,this,history,type,material,BpmnCollectiveReview.policy(raw));
        if(round.canIntegrate())throw ApiError.invalid("bpmn-collective-integration-required");
        Work plan=history.stream().filter(w->done(w)&&"collective.plan".equals(w.operation())&&type.equals(type(w))&&
            material.equals(w.inputs().get("artifact"))&&round.producer().taskId().equals(meta(w).path("producerTaskId").asText()))
            .reduce((a,b)->b).orElseThrow(BpmnProductEvidence::blocked);
        if(!"HUMAN".equals(plan.result().get("reviewAction"))||!raw.equals(meta(plan).path("collectivePolicy").asText())||
            !mapper.valueToTree(round.reviews().stream().map(Work::taskId).toList()).equals(meta(plan).path("reviewTaskIds")))throw blocked();
        return plan;
    }
    /** Bind the decision to both PASS receipts, the previous review and the same dependency revisions. */
    Work signedPlan(List<Work> history,String type,String material,String raw){
        int index=currentIndex(history,type,material);
        Work owner=history.get(index);
        var prior=history.subList(0,index);
        var policy=BpmnCollectiveReview.policy(raw);
        if(!StageHandoff.approved(owner)||!policy.owner().equals(meta(owner).path("role").asText())||
            !Workflow.hash(material).equals(meta(owner).path("artifactSha256").asText())||
            !revisions(dependencies(prior,type)).equals(revisions(dependencies(history,type))))throw blocked();
        validation(prior,type,material);
        validation(history,type,material);
        Work plan=originalPlan(prior,type,material,raw);
        var entries=StageHandoff.entries(meta(owner));
        if(BpmnCollectiveReview.pending(this,prior,type,material)&&entries.isEmpty())throw blocked();
        for(JsonNode finding:meta(plan).path("decisions")){
            if(entries.stream().noneMatch(h->plan.taskId().equals(h.path("planTaskId").asText())&&
                finding.path("sourceTaskId").equals(h.path("sourceTaskId"))&&finding.path("id").equals(h.path("issueId"))))throw blocked();
        }
        return plan;
    }
    void requireCollectiveFinal(List<Work> history,String type,String material,String raw){
        int index=currentIndex(history,type,material);
        var register=history.subList(index+1,history.size()).stream().filter(w->done(w)&&"stage.register".equals(w.operation())&&
            type.equals(type(w))).reduce((a,b)->b);
        if(register.isEmpty()||!"FINAL".equals(register.get().result().get("route"))){
            originalPlan(history,type,material,raw);
            return;
        }
        Work receipt=register.get(),owner=history.get(index);
        JsonNode m=meta(receipt);
        if(!owner.taskId().equals(m.path("producerTaskId").asText())||!material.equals(receipt.inputs().get("artifact"))||
            !raw.equals(m.path("collectivePolicy").asText())||!validation(history,type,material).taskId().equals(m.path("validationTaskId").asText())||
            !signedPlan(history,type,material,raw).taskId().equals(m.path("planTaskId").asText())||
            !StageHandoff.entries(meta(owner)).equals(StageHandoff.entries(m)))throw blocked();
    }
    /** Minimum required roles are non-bypassable; their sequence, assignments and optional reviewers remain in BPMN. */
    public static Set<String> requiredRoles(String type){return BpmnArtifactPolicy.current().rule(type).requiredRoles();}
    public void approved(List<Work> history,String type,String content){
        Work validated=validation(history,type,content);int index=history.indexOf(validated);
        boolean scoped=history.stream().anyMatch(w->done(w)&&type.equals(type(w))&&
            ("approval.plan".equals(w.operation())||!meta(w).path("approvalScope").asText("").isBlank()));
        if(scoped){
            Work last=null;
            for(int i=index+1;i<history.size();i++){
                Work w=history.get(i);
                if(done(w)&&"approval.plan".equals(w.operation())&&type.equals(type(w)))last=w;
            }
            if(last==null||!"COMPLETE".equals(string(last.result(),"nextRole"))||
                !content.equals(string(last.inputs(),"artifact"))||
                !Workflow.hash(content).equals(meta(last).path("artifactSha256").asText())||
                !validated.taskId().equals(meta(last).path("validationTaskId").asText()))throw blocked();
            if("REQUIRED".equals(meta(last).path("teamReview").asText()))BpmnPeerReview.requireBoth(mapper,this,history,content);
            String collective=meta(last).path("collectivePolicy").asText("");
            if(!collective.isBlank())requireCollectiveFinal(history,type,content,collective);
            var scopes=BpmnReviewPlan.scopes(meta(last).path("roleScopes").asText(),type);
            var plan=new BpmnReviewPlan(mapper,this).plan(history,type,content,scopes,meta(last).path("legacyReviewTaskId").asText(""));
            if(!"COMPLETE".equals(plan.nextRole())||!mapper.valueToTree(plan).equals(meta(last).path("approvalPlan")))throw blocked();
            return;
        }
        Set<String> roles=new HashSet<>(),actors=new HashSet<>();
        for(int i=index+1;i<history.size();i++){
            Work w=history.get(i);
            if(!done(w)||!"human.decide".equals(w.operation())||!type.equals(type(w))||!content.equals(string(w.inputs(),"artifact")))continue;
            String role=meta(w).path("role").asText("");
            if(!"APPROVE".equals(string(w.result(),"decision"))){roles.remove(role);continue;}
            if(!actors.add(w.actor())&&!roles.contains(role))throw blocked();
            roles.add(role);
        }
        if(!roles.containsAll(requiredRoles(type)))throw blocked();
    }
    public Accepted requireAccepted(List<Work> history,String type,String content){
        Accepted a=accepted(history).get(type);
        if(a==null||!a.content().equals(content))throw blocked();
        if(!a.sourceTaskId().equals(history.get(currentIndex(history,type,content)).taskId()))throw blocked();
        var pinned=dependencies(history,type);
        if(!a.dependencies().equals(hashes(pinned))||!a.dependencyRevisions().equals(revisions(pinned)))throw blocked();
        approved(history,type,content);
        return a;
    }
    public void prAccepted(List<Work> history,String pr,String sha){
        boolean passed=false,approved=false;
        for(Work w:history)if(done(w)){
            if("sandbox.test".equals(w.operation())&&sha.equals(meta(w).path("commitSha").asText()) )passed="PASS".equals(string(w.result(),"verdict"));
            if("git.pr.await".equals(w.operation())&&pr.equals(string(w.inputs(),"prRef"))&&sha.equals(string(w.inputs(),"headSha")))
                approved="APPROVE".equals(string(w.result(),"decision"));
        }
        if(!passed||!approved)throw blocked();
        requireCurrentCommit(history,pr,sha);
    }
    private void requireCurrentCommit(List<Work> history,String pr,String sha){
        Work latest=history.stream().filter(w->done(w)&&"git.pr.upsert".equals(w.operation())).reduce((a,b)->b).orElseThrow(BpmnProductEvidence::blocked);
        if(!pr.equals(string(latest.result(),"prRef"))||!sha.equals(string(latest.result(),"headSha")))throw blocked();
        Work commit=history.stream().filter(w->done(w)&&"git.commit".equals(w.operation())).reduce((a,b)->b).orElseThrow(BpmnProductEvidence::blocked);
        if(!sha.equals(string(commit.result(),"headSha")))throw blocked();
        Map<String,Accepted> accepted=accepted(history);
        for(String type:List.of("code","automated-tests")){
            Accepted value=accepted.get(type);if(value==null)throw blocked();
            requireAccepted(history,type,value.content());
            String field="code".equals(type)?"codeSha256":"testsSha256";
            if(!value.sha256().equals(meta(commit).path(field).asText())||!sameAt(history,commit,value))throw blocked();
        }
    }
    private boolean sameAt(List<Work> history,Work operation,Accepted value){
        Accepted previous=accepted(history.subList(0,history.indexOf(operation))).get(value.type());
        return previous!=null&&value.sourceTaskId().equals(previous.sourceTaskId())&&value.dependencyRevisions().equals(previous.dependencyRevisions());
    }
    public boolean published(List<Work> history,Accepted value){
        return history.stream().anyMatch(w->done(w)&&"kaneo.task.publish".equals(w.operation())&&value.type().equals(type(w))
            &&value.sha256().equals(meta(w).path("artifactSha256").asText())&&sameAt(history,w,value));
    }
    public void completeProduct(List<Work> history){
        Map<String,Accepted> all=accepted(history);
        if(!all.keySet().containsAll(BpmnProductOperations.artifactTypes()))throw blocked();
        for(Accepted a:all.values())requireAccepted(history,a.type(),a.content());
        Work latest=history.stream().filter(w->done(w)&&"git.pr.upsert".equals(w.operation())).reduce((a,b)->b).orElseThrow(BpmnProductEvidence::blocked);
        String pr=string(latest.result(),"prRef"),sha=string(latest.result(),"headSha");
        prAccepted(history,pr,sha);
        Work commit=history.stream().filter(w->done(w)&&"git.commit".equals(w.operation())&&sha.equals(string(w.result(),"headSha"))).reduce((a,b)->b).orElseThrow(BpmnProductEvidence::blocked);
        if(!all.get("code").sha256().equals(meta(commit).path("codeSha256").asText())||!all.get("automated-tests").sha256().equals(meta(commit).path("testsSha256").asText()))throw blocked();
        if(history.stream().noneMatch(w->done(w)&&"kaneo.task.completePr".equals(w.operation())&&pr.equals(string(w.inputs(),"prRef"))&&sha.equals(string(w.inputs(),"headSha"))&&sameAt(history,w,all.get("code"))))throw blocked();
        Set<String> saved=new HashSet<>();
        for(Work w:history)if(done(w)&&"kaneo.task.publish".equals(w.operation())){
            String type=type(w);Accepted a=all.get(type);
            if(a!=null&&a.sha256().equals(meta(w).path("artifactSha256").asText())&&sameAt(history,w,a))saved.add(type);
        }
        Set<String> required=new HashSet<>(BpmnProductOperations.artifactTypes());required.remove("code");
        if(!saved.containsAll(required))throw blocked();
    }
}
