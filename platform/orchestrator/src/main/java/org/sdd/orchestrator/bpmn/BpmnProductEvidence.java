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
    public record Accepted(String type,String content,String sha256,Map<String,String> dependencies){}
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
            if(!done(w)||!type.equals(type(w))||!Set.of("agent.execute","agent.rework","human.produce","human.rework","human.review").contains(w.operation()))continue;
            if(!content.equals(string(w.result(),"artifact")))throw blocked();return i;
        }
        throw blocked();
    }
    public Map<String,Accepted> accepted(List<Work> history){
        Map<String,Accepted> map=new LinkedHashMap<>();
        for(Work w:history)if(done(w)&&"artifact.accept".equals(w.operation())){
            JsonNode m=meta(w);String type=m.path("artifactType").asText(""),content=string(w.result(),"artifactRevision"),sha=m.path("artifactSha256").asText("");
            if(!BpmnProductOperations.artifactType(type)||!Workflow.hash(content).equals(sha))throw blocked();
            Map<String,String> deps=new LinkedHashMap<>();m.path("dependencies").fields().forEachRemaining(e->deps.put(e.getKey(),e.getValue().asText()));
            map.remove(type);map.put(type,new Accepted(type,content,sha,Map.copyOf(deps)));
        }
        return map;
    }
    public Map<String,Accepted> dependencies(List<Work> history,String current){
        Map<String,Accepted> all=accepted(history);
        // Reworking one artifact invalidates every transitive dependent; never pass stale material to the model.
        Set<String> stale=new HashSet<>(Set.of(current));
        boolean changed;do{
            changed=false;for(var a:all.values())if(!stale.contains(a.type())&&a.dependencies().keySet().stream().anyMatch(stale::contains))changed|=stale.add(a.type());
        }while(changed);
        Map<String,Accepted> valid=new LinkedHashMap<>();
        for(var a:all.values())if(!stale.contains(a.type())){
            currentIndex(history,a.type(),a.content());
            for(var d:a.dependencies().entrySet())if(!all.containsKey(d.getKey())||!all.get(d.getKey()).sha256().equals(d.getValue()))throw blocked();
            valid.put(a.type(),a);
        }
        return valid;
    }
    public Map<String,String> hashes(Map<String,Accepted> dependencies){
        Map<String,String> result=new TreeMap<>();dependencies.forEach((key,value)->result.put(key,value.sha256()));return Map.copyOf(result);
    }
    public Work validation(List<Work> history,String type,String content){
        int current=currentIndex(history,type,content);Map<String,String> dependencies=hashes(dependencies(history,type));
        for(int i=history.size()-1;i>current;i--){
            Work w=history.get(i);if(!done(w)||!"artifact.validate".equals(w.operation())||!type.equals(type(w)))continue;
            JsonNode m=meta(w);
            if(!"PASS".equals(string(w.result(),"verdict"))||!Workflow.hash(content).equals(m.path("artifactSha256").asText())
                ||!content.equals(string(w.inputs(),"artifact"))||!mapper.valueToTree(dependencies).equals(m.path("dependencies")))throw blocked();
            return w;
        }
        throw blocked();
    }
    /** Minimum required roles are non-bypassable; their sequence, assignments and optional reviewers remain in BPMN. */
    public static Set<String> requiredRoles(String type){
        return switch(type){
            case "requirements"->Set.of("analyst","architect","qa");
            case "implementation-plan"->Set.of("lead");
            case "architecture","architecture-model"->Set.of("architect","lead");
            case "api"->Set.of("architect","analyst","developer","qa","sdet");
            case "test-plan"->Set.of("qa","analyst");
            case "contract-tests"->Set.of("sdet","qa");
            case "code"->Set.of("developer","lead","peer");
            case "automated-tests"->Set.of("sdet","qa","lead");
            case "quality-review"->Set.of("qa","lead");
            case "developer-review"->Set.of("peer","lead");
            case "architecture-review"->Set.of("architect","lead");
            case "pr-review"->Set.of("lead","peer","qa");
            case "deployment"->Set.of("devops","lead","operations");
            case "runbook"->Set.of("operations","devops");
            case "release-review"->Set.of("lead","qa","devops","operations");
            default->throw blocked();
        };
    }
    public void approved(List<Work> history,String type,String content){
        Work validated=validation(history,type,content);int index=history.indexOf(validated);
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
        currentIndex(history,type,content);
        Map<String,Accepted> all=accepted(history);
        for(var d:a.dependencies().entrySet()){
            Accepted dependency=all.get(d.getKey());
            if(dependency==null||!d.getValue().equals(dependency.sha256()))throw blocked();
            currentIndex(history,dependency.type(),dependency.content());
        }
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
        if(history.stream().noneMatch(w->done(w)&&"kaneo.task.completePr".equals(w.operation())&&pr.equals(string(w.inputs(),"prRef"))&&sha.equals(string(w.inputs(),"headSha"))))throw blocked();
        Set<String> saved=new HashSet<>();
        for(Work w:history)if(done(w)&&"kaneo.task.publish".equals(w.operation())){
            String type=type(w);Accepted a=all.get(type);
            if(a!=null&&a.sha256().equals(meta(w).path("artifactSha256").asText()))saved.add(type);
        }
        Set<String> required=new HashSet<>(BpmnProductOperations.artifactTypes());required.remove("code");
        if(!saved.containsAll(required))throw blocked();
    }
}
