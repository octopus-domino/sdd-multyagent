package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** An authenticated reviewer may propose exact text; the existing rework route applies it without inference.
 * The BPMN feedback variable carries only a small revision-bound reference, never a client-supplied authority. */
public final class BpmnHumanEdit {
    public static final String VERSION="sdd-human-edit-1";
    private BpmnHumanEdit(){}
    public record Proposal(String baseSha256,String artifactSha256,String role,String actor,String artifact,List<String> changedTargets,String note){}
    public record Applied(Proposal proposal,String sourceTaskId){}
    private static ApiError invalid(){return ApiError.invalid("bpmn-human-edit-invalid");}
    private static Map<String,JsonNode> nodes(JsonNode doc){
        Map<String,JsonNode> rows=new LinkedHashMap<>();
        if(!doc.path("nodes").isArray()||doc.path("nodes").isEmpty()||doc.path("nodes").size()>BpmnProductRuntimeSupport.MAX_NODES)throw invalid();
        for(JsonNode node:doc.path("nodes")){
            String id=node.path("id").asText();
            if(!node.isObject()||!id.matches("[A-Z][A-Z0-9_]{2,63}")||rows.putIfAbsent(id,node)!=null||
                !node.path("kind").isTextual()||!node.path("title").isTextual()||node.path("title").asText().isBlank()||
                node.path("title").asText().length()>200||!node.path("statement").isTextual()||node.path("statement").asText().isBlank()||
                node.path("statement").asText().length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT||!node.path("links").isArray())throw invalid();
            Set<String> links=new HashSet<>();
            for(JsonNode link:node.path("links"))if(!link.isTextual()||!link.asText().matches("[A-Z][A-Z0-9_]{2,63}")||!links.add(link.asText()))throw invalid();
            if(links.size()>20)throw invalid();
        }
        return rows;
    }
    private static Set<String> keys(JsonNode node){
        Set<String> result=new TreeSet<>();node.fieldNames().forEachRemaining(result::add);return result;
    }
    /** Existing publications must expose the exact rework/validate/plan material ports.
     * No invisible activity movement and no mutation of the published definition. */
    public static boolean supported(BpmnOperationContract.Node decision,Collection<BpmnOperationContract.Node> nodes){
        String type=decision.settings().get("artifactType"),material=decision.inputs().get("artifact"),
            feedback=decision.outputs().get("feedback");
        if(!"human.decide".equals(decision.operationKey())||decision.settings().getOrDefault("approvalScope","").isBlank()||
            type==null||material==null||feedback==null)return false;
        return nodes.stream().anyMatch(n->"agent.rework".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))&&
                material.equals(n.inputs().get("previousRevision"))&&material.equals(n.outputs().get("artifact"))&&feedback.equals(n.inputs().get("feedback")))&&
            nodes.stream().anyMatch(n->"artifact.validate".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))&&material.equals(n.inputs().get("artifact")))&&
            nodes.stream().anyMatch(n->"approval.plan".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))&&material.equals(n.inputs().get("artifact")));
    }
    public static boolean reference(ObjectMapper mapper,String raw){
        if(raw==null||!raw.stripLeading().startsWith("{"))return false;
        try{return VERSION.equals(mapper.readTree(raw).path("schemaVersion").asText());}
        catch(Exception invalid){return false;}
    }
    public static Proposal prepare(ObjectMapper mapper,String before,String after,String role,String actor,String note,
                                   BpmnArtifactProtection.Locks prior){
        if(before==null||after==null||role==null||role.isBlank()||actor==null||actor.isBlank()||note==null||note.length()>1000)
            throw invalid();
        Input.rejectKeyMaterial(after);Input.rejectKeyMaterial(note);
        var base=BpmnReviewFeedback.parse(mapper,before);var next=BpmnReviewFeedback.parse(mapper,after);
        if(!keys(base).equals(keys(next))||!keys(next).equals(Set.of("schemaVersion","stepId","title","summary","nodes","files","apiChange"))||
            !"1.0".equals(next.path("schemaVersion").asText())||!BpmnProductOperations.artifactType(next.path("stepId").asText())||
            !base.path("stepId").equals(next.path("stepId"))||!base.path("schemaVersion").equals(next.path("schemaVersion"))||
            !next.path("title").isTextual()||next.path("title").asText().isBlank()||next.path("title").asText().length()>200||
            !next.path("summary").isTextual()||next.path("summary").asText().isBlank()||next.path("summary").asText().length()>3000||
            !next.path("apiChange").isTextual()||!Set.of("NONE","NEW","MODIFIED").contains(next.path("apiChange").asText())||
            !base.path("files").isObject()||!next.path("files").isObject()||next.path("files").size()>BpmnProductRuntimeSupport.MAX_FILES||
            !keys(next.path("files")).containsAll(keys(base.path("files"))))throw invalid();
        var oldNodes=nodes(base);var newNodes=nodes(next);
        if(!newNodes.keySet().containsAll(oldNodes.keySet()))throw invalid();
        List<String> retainedOrder=newNodes.keySet().stream().filter(oldNodes::containsKey).toList();
        if(!retainedOrder.equals(List.copyOf(oldNodes.keySet())))throw invalid();
        Set<String> changed=new TreeSet<>();
        for(String field:List.of("title","summary","apiChange"))if(!base.path(field).equals(next.path(field)))changed.add("DOCUMENT:"+field);
        for(var item:newNodes.entrySet()){
            JsonNode old=oldNodes.get(item.getKey()),value=item.getValue();
            if(!Set.of("id","kind","title","statement","links","operationId","file","role","artifactType").containsAll(keys(value)))throw invalid();
            if(old!=null&&(!old.path("kind").equals(value.path("kind"))||!keys(value).containsAll(keys(old))))throw invalid();
            if(!value.equals(old))changed.add(item.getKey());
        }
        var entries=next.path("files").fields();
        while(entries.hasNext()){
            var file=entries.next();String name=file.getKey();JsonNode value=file.getValue();
            if(name.length()>160||!name.matches("[A-Za-z0-9][A-Za-z0-9_.-]*(/[A-Za-z0-9][A-Za-z0-9_.-]*)*")||
                Arrays.asList(name.split("/")).contains("..")||!value.isTextual()||value.asText().isBlank()||value.asText().length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)throw invalid();
            if(!value.equals(base.path("files").path(name)))changed.add("FILE:"+name);
        }
        if(changed.isEmpty())throw ApiError.invalid("bpmn-human-edit-no-change");
        // A human may explicitly amend another human's protected wording. The old base must still
        // satisfy existing locks; new locks are derived from the exact authored delta.
        try{
            BpmnArtifactProtection.verify(base,prior);
            BpmnArtifactProtection.verify(next,BpmnArtifactProtection.edited(base,next,prior));
        }catch(IllegalArgumentException ex){throw invalid();}
        // Current product publication transport is deliberately bounded. Never truncate the draft.
        if(after.length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)
            throw ApiError.invalid("bpmn-human-edit-artifact-limit");
        return new Proposal(Workflow.hash(before),Workflow.hash(after),role,actor,after,List.copyOf(changed),note);
    }
    public static String reference(ObjectMapper mapper,Proposal p){
        // No proposed file or document content is copied to the Kaneo comment or BPMN feedback port.
        return mapper.createObjectNode().put("schemaVersion",VERSION).put("baseSha256",p.baseSha256())
            .put("artifactSha256",p.artifactSha256()).put("role",p.role()).put("actor",p.actor()).put("note",p.note()).toString();
    }
    public static Applied resolve(ObjectMapper mapper,BpmnProductEvidence evidence,List<Work> history,String type,
                                  String previous,String reference,Map<String,String> humans,BpmnArtifactProtection.Locks prior){
        if(!reference(mapper,reference))throw invalid();
        // Only the most recent decision for this artifact can authorize the deterministic rework.
        // Do not search back to an older matching edit after a newer decision.
        Work source=null;
        for(int i=history.size()-1;i>=0;i--){
            Work w=history.get(i);
            if("COMPLETE".equals(w.state())&&type.equals(evidence.type(w))&&Set.of("human.decide","human.review").contains(w.operation())){
                source=w;break;
            }
        }
        if(source==null||!"human.decide".equals(source.operation())||!"HUMAN".equals(source.kind())||
            !"REWORK".equals(source.result().get("decision"))||!reference.equals(source.result().get("feedback"))||
            !previous.equals(source.inputs().get("artifact")))throw invalid();
        JsonNode meta=evidence.meta(source);String role=meta.path("role").asText();
        if(source.actor()==null||!source.actor().equals(source.assignee())||!source.actor().equals(humans.get(role))||
            !Workflow.hash(previous).equals(meta.path("artifactSha256").asText())||meta.path("approvalScope").asText().isBlank())throw invalid();
        int at=history.indexOf(source);
        // No newer producer, even one returning identical bytes, may be overwritten by this proposal.
        if(evidence.currentIndex(history,type,previous)>=at||
            evidence.currentIndex(history.subList(0,at),type,previous)!=evidence.currentIndex(history,type,previous))throw invalid();
        evidence.validation(history.subList(0,at),type,previous);
        Proposal proposal;
        try{proposal=mapper.treeToValue(meta.path("humanEditProposal"),Proposal.class);}
        catch(Exception invalid){throw invalid();}
        if(proposal==null)throw invalid();
        var verified=prepare(mapper,previous,proposal.artifact(),role,source.actor(),proposal.note(),prior);
        if(!verified.equals(proposal)||!reference(mapper,verified).equals(reference))throw invalid();
        return new Applied(verified,source.taskId());
    }
}
