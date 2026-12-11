package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/** Capability signatures only. No process order, decisions or implicit routing. */
public final class BpmnProductOperations {
    private BpmnProductOperations(){}
    private static Set<String> ports(String csv){return csv.isBlank()?Set.of():Set.of(csv.split(","));}
    private static Definition op(String key,Kind kind,String in,String out){return new Definition(key,1,Set.of(kind),ports(in),ports(out));}
    public static List<Definition> definitions(){
        return List.of(
            op("kaneo.story.read",Kind.SERVICE,"storyId","story,revision"),
            op("knowledge.pin",Kind.SERVICE,"query,team","contextPackage"),
            op("kaneo.task.create",Kind.SERVICE,"story,title","taskId"),
            op("kaneo.task.createMany",Kind.SERVICE,"story,decomposition","taskIds"),
            op("kaneo.task.pick",Kind.SERVICE,"taskIds","taskId"),
            op("kaneo.task.assign",Kind.SERVICE,"taskId,assignment","taskRevision"),
            op("kaneo.task.publish",Kind.SERVICE,"taskId,artifact","taskRevision,resultRef"),
            op("kaneo.task.rework",Kind.SERVICE,"taskId,feedback,revision","taskRevision"),
            op("agent.execute",Kind.AGENT,"task,context,inputs","artifact,outcome"),
            op("agent.rework",Kind.AGENT,"task,previousRevision,feedback,context","artifact,outcome"),
            op("human.produce",Kind.HUMAN,"task,context,inputs","artifact,outcome"),
            op("human.rework",Kind.HUMAN,"task,previousRevision,feedback,context","artifact,outcome"),
            op("human.review",Kind.HUMAN,"artifact","artifact,decision,feedback"),
            op("human.decide",Kind.HUMAN,"artifact","decision,feedback"),
            op("human.work",Kind.HUMAN,"task,inputs","artifact"),
            op("artifact.validate",Kind.SERVICE,"artifact","receipt,verdict"),
            op("git.checkout",Kind.SERVICE,"task,baseSha","repoRef,branch,headSha"),
            op("git.commit",Kind.SERVICE,"changes,tests,branch,baseSha","headSha"),
            op("git.pr.upsert",Kind.SERVICE,"taskId,branch,headSha","prRef,headSha"),
            op("git.pr.await",Kind.SERVICE,"prRef,headSha","decision,feedback"),
            op("sandbox.test",Kind.SERVICE,"artifact","receipt,verdict"));
    }
    private static final Set<String> ARTIFACT_TYPES=Set.of("requirements","architecture","architecture-model","api","test-plan","contract-tests",
        "implementation-plan","code","automated-tests","quality-review","developer-review","architecture-review","pr-review","deployment","runbook","release-review");
    public static boolean artifactType(String value){return ARTIFACT_TYPES.contains(value);}
    public static void validateSettings(Node node){
        Set<String> allowed=switch(node.operationKey()){
            case "agent.execute","agent.rework","human.produce","human.rework","human.review","human.decide","artifact.validate"->Set.of("artifactType","profile");
            case "kaneo.task.create"->Set.of("title");
            case "kaneo.task.pick"->Set.of("artifactType");
            case "sandbox.test"->Set.of("profile");
            default->Set.of();
        };
        if(!allowed.containsAll(node.settings().keySet()))throw new IllegalArgumentException("operation settings not admitted");
        if(Set.of("agent.execute","agent.rework","human.produce","human.rework","human.review","human.decide","artifact.validate","kaneo.task.pick").contains(node.operationKey())
            &&!artifactType(node.settings().getOrDefault("artifactType","")))throw new IllegalArgumentException("artifact type required");
        if(node.instruction().length()>3000||!Set.of("EXISTING","CREATE_CHILD","NONE_TECHNICAL").contains(node.taskBinding()))
            throw new IllegalArgumentException("work instruction/binding");
        if(node.kind()!=Kind.SERVICE&&"NONE_TECHNICAL".equals(node.taskBinding()))throw new IllegalArgumentException("role task binding required");
    }
}
