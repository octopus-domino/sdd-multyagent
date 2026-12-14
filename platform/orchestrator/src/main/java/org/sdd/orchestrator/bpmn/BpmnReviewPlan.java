package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.springframework.http.HttpStatus;

/** An explicit BPMN approval-plan capability. Reuse is proven against exact scoped material and dependency revisions. */
public final class BpmnReviewPlan {
    private static final Set<String> ROLES=Set.of("analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security","product");
    private static final Set<String> KINDS=Set.of("REQUIREMENT","CRITERION","ADR","INTERFACE","SCENARIO","CONTRACT_TEST","TASK",
        "IMPLEMENTATION","AUTOTEST","REVIEW","DEPLOYMENT","RUNBOOK","ARCH_MODEL");
    private static final Set<String> PRODUCERS=Set.of("agent.execute","agent.rework","agent.integrate","collective.integrate","human.produce","human.rework","human.review");
    private final ObjectMapper mapper;
    private final BpmnProductEvidence evidence;
    public BpmnReviewPlan(ObjectMapper mapper,BpmnProductEvidence evidence){this.mapper=mapper;this.evidence=evidence;}

    public record RoleState(String role,String scope,String state,String sourceTaskId,String actor,
                            List<String> retainedParts,List<String> pendingParts){}
    public record Plan(String nextRole,String initiator,List<RoleState> roles){}
    private static ApiError invalid(){return new ApiError(HttpStatus.CONFLICT,"bpmn-approval-plan-invalid");}
    public static boolean validScope(String scope){
        if("ALL".equals(scope))return true;
        if(scope==null||!scope.startsWith("KINDS:"))return false;
        String[] parts=scope.substring(6).split(",",-1);
        Set<String> kinds=new HashSet<>(Arrays.asList(parts));
        return kinds.size()==parts.length&&KINDS.containsAll(kinds);
    }
    public static Map<String,String> scopes(String raw,String type){
        if(raw==null||raw.isBlank()||raw.length()>300)throw invalid();
        Map<String,String> result=new LinkedHashMap<>();
        for(String row:raw.split(";",-1)){
            String[] entry=row.split("=",-1);
            if(entry.length!=2||!ROLES.contains(entry[0])||!validScope(entry[1])||
                result.putIfAbsent(entry[0],entry[1])!=null)throw invalid();
        }
        if(!result.keySet().containsAll(BpmnProductEvidence.requiredRoles(type)))throw invalid();
        return Collections.unmodifiableMap(result);
    }
    private JsonNode canonical(JsonNode n){
        if(n.isObject()){
            var out=mapper.createObjectNode();Set<String> fields=new TreeSet<>();
            n.fieldNames().forEachRemaining(fields::add);for(String field:fields)out.set(field,canonical(n.get(field)));
            return out;
        }
        if(n.isArray()){var out=mapper.createArrayNode();n.forEach(v->out.add(canonical(v)));return out;}
        return n;
    }
    private String hash(JsonNode value){return Workflow.hash(canonical(value).toString());}
    /** Scope is part of the authored BPMN, not a choice the reviewer or model may narrow at submission. */
    public Map<String,String> parts(String material,String scope){
        if(!validScope(scope))throw invalid();
        JsonNode doc=BpmnReviewFeedback.parse(mapper,material);
        if(!"1.0".equals(doc.path("schemaVersion").asText())||!doc.path("nodes").isArray()||!doc.path("files").isObject())throw invalid();
        Map<String,JsonNode> nodes=new LinkedHashMap<>();
        for(JsonNode node:doc.path("nodes")){
            String id=node.path("id").asText();
            if(!id.matches("[A-Z][A-Z0-9_]{2,63}")||!KINDS.contains(node.path("kind").asText())||
                !node.path("links").isArray()||nodes.putIfAbsent(id,node)!=null)throw invalid();
        }
        Set<String> selected=new LinkedHashSet<>();
        if("ALL".equals(scope))selected.addAll(nodes.keySet());
        else{
            Set<String> kinds=Set.of(scope.substring(6).split(","));
            nodes.forEach((id,node)->{if(kinds.contains(node.path("kind").asText()))selected.add(id);});
            if(selected.isEmpty())throw invalid(); // A configured scope must actually cover something.
            // A scoped object is not unchanged if a local object it references was changed.
            ArrayDeque<String> queue=new ArrayDeque<>(selected);
            while(!queue.isEmpty()){
                for(JsonNode link:nodes.get(queue.removeFirst()).path("links")){
                    String id=link.asText();if(nodes.containsKey(id)&&selected.add(id))queue.addLast(id);
                }
            }
        }
        Map<String,String> result=new TreeMap<>();
        // Document metadata and files are deliberately global: no implicit classification as harmless.
        doc.fields().forEachRemaining(e->{if(!Set.of("nodes","files").contains(e.getKey()))result.put("DOCUMENT:"+e.getKey(),hash(e.getValue()));});
        doc.path("files").fields().forEachRemaining(e->result.put("FILE:"+e.getKey(),hash(e.getValue())));
        for(String id:selected)result.put(id,hash(nodes.get(id)));
        return Collections.unmodifiableMap(result);
    }
    public Map<String,Object> decisionMeta(List<Work> history,String type,String material,String scope){
        var deps=evidence.dependencies(history,type);
        return Map.of("approvalScope",scope,"approvalParts",parts(material,scope),
            "approvalDependencyHashes",evidence.hashes(deps),"approvalDependencyRevisions",evidence.revisions(deps));
    }
    private static boolean done(Work w){return "COMPLETE".equals(w.state());}
    private static String value(Map<String,Object> row,String key){Object x=row.get(key);return x instanceof String s?s:"";}
    private static boolean decision(Work w){return done(w)&&Set.of("human.review","human.decide").contains(w.operation());}
    private boolean checkedDecision(List<Work> history,int index,String type,String material){
        Work row=history.get(index);
        try{
            if("human.decide".equals(row.operation())){
                evidence.validation(history.subList(0,index),type,material);return true;
            }
            // An owner's review/edit is an explicit approval intent; it only counts AFTER a PASS
            // on the exact revision produced by that review, before any subsequent producer.
            for(int j=index+1;j<history.size();j++){
                Work next=history.get(j);
                if(!done(next)||!type.equals(evidence.type(next)))continue;
                if(PRODUCERS.contains(next.operation()))break;
                if("artifact.validate".equals(next.operation())&&"PASS".equals(value(next.result(),"verdict"))
                    &&material.equals(value(next.inputs(),"artifact"))){
                    evidence.validation(history.subList(0,j+1),type,material);return true;
                }
            }
        }catch(ApiError invalid){return false;}
        return false;
    }
    /** A reviewer explicitly approved their proposed new bytes. The engine's REWORK output only routes
     * those bytes through the deterministic apply and independent validation. No approval on failed/unapplied edits. */
    private String checkedHumanAmendment(List<Work> history,int index,String type,String scope){
        Work source=history.get(index);var meta=evidence.meta(source);
        if(!"human.decide".equals(source.operation())||!"HUMAN".equals(source.kind())||
            !"REWORK".equals(value(source.result(),"decision"))||!meta.path("humanEditApprovalIntent").asBoolean(false)||
            source.actor()==null||!source.actor().equals(source.assignee()))return "";
        BpmnHumanEdit.Proposal proposal;
        try{proposal=mapper.treeToValue(meta.path("humanEditProposal"),BpmnHumanEdit.Proposal.class);}
        catch(Exception rejected){return "";}
        if(proposal==null||!source.actor().equals(proposal.actor())||!meta.path("role").asText().equals(proposal.role())||
            !Workflow.hash(value(source.inputs(),"artifact")).equals(proposal.baseSha256())||
            !Workflow.hash(proposal.artifact()).equals(proposal.artifactSha256())||
            !type.equals(evidence.artifactType(proposal.artifact()))||
            !BpmnHumanEdit.reference(mapper,proposal).equals(value(source.result(),"feedback"))||
            !scope.equals(meta.path("humanEditApproval").path("approvalScope").asText()))return "";
        try{
            evidence.validation(history.subList(0,index),type,value(source.inputs(),"artifact"));
            Work applied=null;
            for(int j=index+1;j<history.size();j++){
                Work next=history.get(j);
                if(!done(next)||!type.equals(evidence.type(next)))continue;
                if(PRODUCERS.contains(next.operation())){
                    if(applied!=null)break;
                    var m=evidence.meta(next);
                    if(!"agent.rework".equals(next.operation())||!m.path("humanEditApplied").asBoolean(false)||
                        !"EXACT_HUMAN_EDIT_NO_MODEL".equals(m.path("executionMode").asText())||
                        !source.taskId().equals(m.path("humanEditSourceTaskId").asText())||
                        !source.actor().equals(m.path("humanEditAuthor").asText())||
                        !proposal.baseSha256().equals(m.path("humanEditBaseSha256").asText())||
                        !proposal.artifactSha256().equals(m.path("artifactSha256").asText())||
                        !proposal.artifact().equals(value(next.result(),"artifact"))||
                        !value(source.inputs(),"artifact").equals(value(next.inputs(),"previousRevision")))return "";
                    applied=next;
                }else if(applied!=null&&"artifact.validate".equals(next.operation())){
                    if(!"PASS".equals(value(next.result(),"verdict"))||!proposal.artifact().equals(value(next.inputs(),"artifact")))return "";
                    evidence.validation(history.subList(0,j+1),type,proposal.artifact());
                    var approval=meta.path("humanEditApproval");
                    var deps=evidence.dependencies(history.subList(0,j+1),type);
                    if(!mapper.valueToTree(evidence.hashes(deps)).equals(approval.path("approvalDependencyHashes"))||
                        !mapper.valueToTree(evidence.revisions(deps)).equals(approval.path("approvalDependencyRevisions"))||
                        !mapper.valueToTree(parts(proposal.artifact(),scope)).equals(approval.path("approvalParts")))return "";
                    return proposal.artifact();
                }
            }
        }catch(ApiError rejected){return "";}
        return "";
    }
    /** Journal names the exact legacy review, not a generic permission to reuse legacy decisions. */
    private boolean legacyAnalystDecision(List<Work> history,Work decision,int index,String material,String reviewId){
        Work review=history.get(evidence.currentIndex(history,"requirements",material));
        if(!reviewId.equals(review.taskId())||!"human.review".equals(review.operation())||!"HUMAN".equals(review.kind())||
            !"analyst".equals(evidence.meta(review).path("role").asText())||
            !"APPROVE".equals(value(review.result(),"decision"))||
            !material.equals(value(review.result(),"artifact"))||
            !Workflow.hash(material).equals(evidence.meta(review).path("artifactSha256").asText())||
            review.actor()==null||!review.actor().equals(review.assignee())||!review.actor().equals(decision.actor()))return false;
        int reviewIndex=history.indexOf(review);
        if("human.review".equals(decision.operation()))return reviewIndex==index;
        if(!"human.decide".equals(decision.operation())||index<=reviewIndex)return false;
        // An already completed formal approval must follow the exact review and its validation.
        try{
            Work validated=evidence.validation(history.subList(0,index),"requirements",material);
            return history.indexOf(validated)>reviewIndex;
        }catch(ApiError rejected){return false;}
    }
    public Plan plan(List<Work> history,String type,String material,Map<String,String> scopes){
        return plan(history,type,material,scopes,"");
    }
    /** The only legacy decision eligible is the exact reviewed/validated revision named in a migration journal.
     * It never carries to a new producer, even when the new producer returns byte-identical content. */
    public Plan plan(List<Work> history,String type,String material,Map<String,String> scopes,String legacyReviewTaskId){
        // No plan, even a carried-forward one, may replace validation of this exact current revision.
        evidence.validation(history,type,material);
        if(!scopes.keySet().containsAll(BpmnProductEvidence.requiredRoles(type)))throw invalid();
        var deps=evidence.dependencies(history,type);
        var hashes=mapper.valueToTree(evidence.hashes(deps));var revisions=mapper.valueToTree(evidence.revisions(deps));
        Map<String,Integer> latest=new HashMap<>();
        String initiator="";
        for(int i=0;i<history.size();i++){
            Work w=history.get(i);
            if(!decision(w)||!type.equals(evidence.type(w)))continue;
            String role=evidence.meta(w).path("role").asText();
            if(!scopes.containsKey(role))continue;
            latest.put(role,i);
            if("REWORK".equals(value(w.result(),"decision")))initiator=role;
        }
        List<RoleState> states=new ArrayList<>();Set<String> approvedActors=new HashSet<>();
        for(var entry:scopes.entrySet()){
            String role=entry.getKey(),scope=entry.getValue();
            Map<String,String> current=parts(material,scope);
            List<String> pending=new ArrayList<>(current.keySet()),retained=new ArrayList<>();
            String source="",actor="",state="REQUIRED";
            Integer index=latest.get(role);
            if(index!=null){
                Work w=history.get(index);var meta=evidence.meta(w);
                String previous="human.review".equals(w.operation())?value(w.result(),"artifact"):value(w.inputs(),"artifact");
                String amended=checkedHumanAmendment(history,index,type,scope);
                JsonNode approval=amended.isEmpty()?meta:meta.path("humanEditApproval");
                if(!amended.isEmpty())previous=amended;
                if((!amended.isEmpty()||"APPROVE".equals(value(w.result(),"decision"))&&!previous.isEmpty()&&
                    Workflow.hash(previous).equals(meta.path("artifactSha256").asText())&&checkedDecision(history,index,type,previous))&&
                    scope.equals(approval.path("approvalScope").asText())&&
                    hashes.equals(approval.path("approvalDependencyHashes"))&&revisions.equals(approval.path("approvalDependencyRevisions"))){
                    Map<String,String> prior=parts(previous,scope);
                    if(!mapper.valueToTree(prior).equals(approval.path("approvalParts"))||w.actor()==null||w.actor().isBlank())throw invalid();
                    source=w.taskId();actor=w.actor();
                    pending.clear();
                    for(var part:current.entrySet()){
                        if(part.getValue().equals(prior.get(part.getKey())))retained.add(part.getKey());
                        else pending.add(part.getKey());
                    }
                    for(String removed:prior.keySet())if(!current.containsKey(removed))pending.add(removed);
                    if(!pending.isEmpty()){
                        var impacted=EngineeringGraph.impacted(BpmnReviewFeedback.parse(mapper,material),current.keySet(),pending);
                        for(String key:current.keySet())if(impacted.contains(key)&&retained.remove(key))pending.add(key);
                    }
                    if(pending.isEmpty()){
                        if(!approvedActors.add(actor))throw invalid();
                        state=previous.equals(material)?"APPROVED":"CARRIED";
                    }else state="CHANGED";
                }else if(!legacyReviewTaskId.isBlank()&&
                    "requirements".equals(type)&&"analyst".equals(role)&&"ALL".equals(scope)&&
                    Set.of("human.review","human.decide").contains(w.operation())&&"HUMAN".equals(w.kind())&&
                    "APPROVE".equals(value(w.result(),"decision"))&&material.equals(previous)&&
                    meta.path("approvalScope").asText("").isBlank()&&Workflow.hash(material).equals(meta.path("artifactSha256").asText())&&
                    w.actor()!=null&&w.actor().equals(w.assignee())&&
                    history.get(evidence.currentIndex(history,type,material)).taskId().equals(legacyReviewTaskId)&&
                    legacyAnalystDecision(history,w,index,material,legacyReviewTaskId)&&
                    checkedDecision(history,index,type,material)){
                    if(!approvedActors.add(w.actor()))throw invalid();
                    source=w.taskId();actor=w.actor();retained.addAll(current.keySet());pending.clear();state="APPROVED";
                }
            }
            states.add(new RoleState(role,scope,state,source,actor,List.copyOf(retained),List.copyOf(pending)));
        }
        // The last return initiator gets the corrected document first, if that role still has a decision to make.
        String next="COMPLETE";
        for(RoleState state:states)if(state.role().equals(initiator)&&!Set.of("APPROVED","CARRIED").contains(state.state())){
            next=initiator.toUpperCase(Locale.ROOT);break;
        }
        if("COMPLETE".equals(next))for(RoleState state:states)if(!Set.of("APPROVED","CARRIED").contains(state.state())){
            next=state.role().toUpperCase(Locale.ROOT);break;
        }
        if("COMPLETE".equals(next)&&BpmnCollectiveReview.pending(evidence,history,type,material)){
            RoleState first=states.getFirst();
            next=first.role().toUpperCase(Locale.ROOT);
            states.set(0,new RoleState(first.role(),first.scope(),"REQUIRED","","",List.of(),List.copyOf(parts(material,first.scope()).keySet())));
        }
        return new Plan(next,initiator,List.copyOf(states));
    }
}
