package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/** Capability signatures only. No process order, decisions or implicit routing. */
public final class BpmnProductOperations {
    private BpmnProductOperations(){}
    private static Set<String> ports(String csv){return csv.isBlank()?Set.of():Set.of(csv.split(","));}
    private static Definition op(String key,Kind kind,String in,String out){
        if(RecoveryPolicy.of(key)==null)throw new IllegalStateException("Missing recovery policy: "+key);
        return new Definition(key,1,Set.of(kind),ports(in),ports(out));}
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
            op("agent.review",Kind.AGENT,"artifact","opinion"),
            op("agent.integrate",Kind.AGENT,"artifact","artifact,outcome"),
            op("review.plan",Kind.SERVICE,"artifact","reviewAction"),
            op("collective.review",Kind.AGENT,"artifact","opinion"),
            op("collective.plan",Kind.SERVICE,"artifact","reviewAction"),
            op("stage.register",Kind.SERVICE,"artifact","route"),
            op("stage.receive",Kind.SERVICE,"task","count"),
            op("collective.integrate",Kind.AGENT,"artifact","artifact,outcome"),
            op("human.produce",Kind.HUMAN,"task,context,inputs","artifact,outcome"),
            op("human.rework",Kind.HUMAN,"task,previousRevision,feedback,context","artifact,outcome"),
            op("human.review",Kind.HUMAN,"artifact","artifact,decision,feedback"),
            op("human.decide",Kind.HUMAN,"artifact","decision,feedback"),
            op("human.work",Kind.HUMAN,"task,inputs","artifact"),
            op("artifact.validate",Kind.SERVICE,"artifact","receipt,verdict"),
            op("approval.plan",Kind.SERVICE,"artifact","nextRole"),
            op("artifact.accept",Kind.SERVICE,"artifact","artifactRevision"),
            op("product.ready",Kind.SERVICE,"","package,verdict"),
            op("kaneo.task.completePr",Kind.SERVICE,"taskId,prRef,headSha","taskRevision,resultRef"),
            op("git.checkout",Kind.SERVICE,"task,baseSha","repoRef,branch,headSha"),
            op("git.commit",Kind.SERVICE,"changes,tests,branch,baseSha","headSha"),
            op("git.pr.upsert",Kind.SERVICE,"taskId,branch,headSha","prRef,headSha"),
            op("git.pr.await",Kind.SERVICE,"prRef,headSha","decision,feedback"),
            op("sandbox.test",Kind.SERVICE,"artifact","receipt,verdict"));
    }
    private static final Set<String> ARTIFACT_TYPES=Set.of("requirements","architecture","architecture-model","api","test-plan","contract-tests",
        "implementation-plan","code","automated-tests","quality-review","developer-review","architecture-review","pr-review","deployment","runbook","release-review");
    public static boolean artifactType(String value){return ARTIFACT_TYPES.contains(value);}
    public static Set<String> artifactTypes(){return ARTIFACT_TYPES;}
    public static void validateSettings(Node node){
        Set<String> allowed=switch(node.operationKey()){
            case "knowledge.pin" -> SharedStoryContext.Policy.KEYS;
            case "agent.execute","agent.review"->Set.of("artifactType","profile","maxOutputTokens");
            case "agent.rework","agent.integrate"->Set.of("artifactType","profile","maxOutputTokens","maxAttempts","autoCorrections","retryTokens");
            case "review.plan"->Set.of("artifactType");
            case "collective.review","collective.integrate"->Set.of("artifactType","collectivePolicy","maxOutputTokens","maxAttempts","autoCorrections","retryTokens");
            case "stage.receive"->Set.of("artifactType");
            case "stage.register"->Set.of("artifactType","collectivePolicy","destinations");
            case "collective.plan"->Set.of("artifactType","collectivePolicy");
            case "human.review","human.decide"->Set.of("artifactType","profile","approvalScope","collectivePolicy","externalApproval");
            case "approval.plan"->Set.of("artifactType","roleScopes","teamReview","collectivePolicy");
            case "artifact.accept"->Set.of("artifactType","profile","collectivePolicy");
            case "human.produce","human.rework","artifact.validate","kaneo.task.publish"->Set.of("artifactType","profile");
            case "kaneo.task.create"->Set.of("title","artifactType","role");
            case "kaneo.task.pick"->Set.of("artifactType");
            case "sandbox.test"->Set.of("profile","commitFirst");
            case "git.pr.upsert"->Set.of("checkedCommit");
            default->Set.of();
        };
        if(node.settings().containsKey("bmadMethod")){
            if(!"agent.execute".equals(node.operationKey())||
                !BmadPackage.allowed(node.settings().getOrDefault("artifactType",""),node.role(),node.settings().get("bmadMethod")))
                throw new IllegalArgumentException("Invalid BMAD method binding");
            allowed=new java.util.HashSet<>(allowed);
            allowed.add("bmadMethod");
        }
        if(node.settings().containsKey("developerTests")){
            if(!"REQUIRED".equals(node.settings().get("developerTests"))||
                !Set.of("code","automated-tests").contains(node.settings().getOrDefault("artifactType",""))||
                !Set.of("agent.execute","agent.rework","collective.integrate","artifact.validate").contains(node.operationKey()))
                throw new IllegalArgumentException("developerTests setting");
            allowed=new java.util.HashSet<>(allowed);
            allowed.add("developerTests");
        }
        if ("knowledge.pin".equals(node.operationKey())) SharedStoryContext.Policy.read(node.settings());
        if(allowed.contains("maxAttempts"))BpmnAgentRetry.Policy.read(node.settings());
        if(!allowed.containsAll(node.settings().keySet()))throw new IllegalArgumentException("operation settings not admitted");
        if(Set.of("agent.review","agent.integrate","review.plan").contains(node.operationKey())&&
            (!"requirements".equals(node.settings().get("artifactType"))||
             "agent.review".equals(node.operationKey())&&!BpmnPeerReview.ROLES.contains(node.role())||
             "agent.integrate".equals(node.operationKey())&&!"analyst".equals(node.role())))
            throw new IllegalArgumentException("team review operation not admitted");
        if(node.settings().containsKey("teamReview")&&
            (!"requirements".equals(node.settings().get("artifactType"))||!"REQUIRED".equals(node.settings().get("teamReview"))))
            throw new IllegalArgumentException("team review setting");
        for(String flag:List.of("commitFirst","checkedCommit","externalApproval"))if(node.settings().containsKey(flag)&&!"REQUIRED".equals(node.settings().get(flag)))throw new IllegalArgumentException("PR evidence flag");
        String collective=BpmnCollectiveReview.policyOf(node);
        if("stage.register".equals(node.operationKey())||BpmnCollectiveReview.OPERATIONS.contains(node.operationKey())||!collective.isBlank()){
            var policy=BpmnCollectiveReview.policy(collective);
            if(!artifactType(node.settings().get("artifactType"))||node.settings().containsKey("teamReview")||
                "collective.review".equals(node.operationKey())&&!policy.reviewers().contains(node.role())||
                "collective.integrate".equals(node.operationKey())&&!policy.owner().equals(node.role()))
                throw new IllegalArgumentException("collective role/policy");
        }
        if(node.settings().containsKey("destinations")){
            String setting=node.settings().get("destinations");
            if(!"NONE".equals(setting))for(String id:Set.of(setting.split(",",-1)))
                if(!artifactType(id)||id.equals(node.settings().get("artifactType")))throw new IllegalArgumentException("Invalid destination");
        }
        String scope=node.settings().get("approvalScope");
        if(scope!=null&&!scope.isBlank()&&!BpmnReviewPlan.validScope(scope))throw new IllegalArgumentException("invalid approval scope");
        if("approval.plan".equals(node.operationKey()))BpmnReviewPlan.scopes(node.settings().get("roleScopes"),node.settings().get("artifactType"));
        String budget=node.settings().get("maxOutputTokens");
        if(budget!=null&&!budget.isBlank()&&(!budget.matches("[0-9]{3,4}")||Integer.parseInt(budget)<256||Integer.parseInt(budget)>8192))
            throw new IllegalArgumentException("invalid agent token budget");
        if(Set.of("stage.receive","agent.execute","agent.rework","human.produce","human.rework","human.review","human.decide","artifact.validate","artifact.accept","kaneo.task.publish","kaneo.task.create","kaneo.task.pick").contains(node.operationKey())
            &&!artifactType(node.settings().getOrDefault("artifactType","")))throw new IllegalArgumentException("artifact type required");
        if("kaneo.task.create".equals(node.operationKey())&&!Set.of("analyst","lead","architect","developer","qa","sdet","devops","operations","peer","security").contains(node.settings().getOrDefault("role","")))throw new IllegalArgumentException("task role required");
        if(node.instruction().length()>3000||!Set.of("EXISTING","CREATE_CHILD","NONE_TECHNICAL").contains(node.taskBinding()))
            throw new IllegalArgumentException("work instruction/binding");
        if(node.kind()!=Kind.SERVICE&&"NONE_TECHNICAL".equals(node.taskBinding()))throw new IllegalArgumentException("role task binding required");
    }
}
