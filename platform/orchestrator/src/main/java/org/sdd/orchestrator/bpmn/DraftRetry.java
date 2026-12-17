package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.function.Function;
import org.sdd.common.ApiError;

/** One claim only. The persisted draft remains private and bound to the same signed input. */
final class DraftRetry {
    static final String GUIDE="""

        Повтор. В requiredReview все замечания. Ответь на каждый ID из patchTemplate.resolutions.
        Сохранённые ответы и правки сохранятся автоматически. Исправляй только ошибочные записи.
        Для замены передай новую правку к исходной редакции один раз с тем же ID, JSON Pointer или уникальным before.
        При необходимости уточни сохранённый ответ по его ID. Для каждого retryRejected верни исправленный узел. При доступе к MCP старая правка в draft по ID REJECTED:<ID>.
        Если сам ID ошибочен, отзови только отклонённую правку через omitRejected:["старый ID"] и передай нужную с верным ID.
        """;
    private final Function<JsonNode,Set<String>> checkNode;
    private final JsonNode base;
    private final BpmnArtifactProtection.Locks locks;
    private JsonNode original;

    DraftRetry(JsonNode base,BpmnReviewFeedback.Scope scope,BpmnArtifactProtection.Locks locks,String type){
        this.locks=locks;
        this.base=base;
        checkNode=BpmnAgentPatch.checker(base,scope,locks,type);
    }

    void inspect(ObjectNode state,ReworkReview review){
        // Called only after binding, draft digest, model and migration checks. No change to signed inputs.
        var supported=new HashSet<String>();
        if(state.get("nodes") instanceof ObjectNode nodes){
            for(var id:nodes.properties().stream().map(Map.Entry::getKey).toList()){
                var node=nodes.get(id);
                if(!id.equals(node.path("id").asText()))throw ApiError.invalid("bpmn-assembly-active");
                try{supported.addAll(checkNode.apply(node));}
                catch(ApiError bad){
                    if(!bad.code().startsWith("bpmn-agent-patch-")&&!bad.code().equals("bpmn-agent-protected-human-content"))throw bad;
                    state.withObject("/retryRejected").putObject(id).put("reason",bad.code()).set("edit",nodes.remove(id));
                    if(state.get("graphOps") instanceof ObjectNode ops)ops.remove(id);
                }
            }
        }
        // A syntactically valid APPLIED may have been saved before the matching change.
        // Reopen it if no saved operation can support the target. Final proof still runs on the whole patch.
        for(String group:List.of("files","replacements","textEdits"))
            state.path(group).fieldNames().forEachRemaining(path->supported.add("FILE:"+path));
        for(var node:base.path("nodes"))
            if(node.hasNonNull("file")&&supported.contains("FILE:"+node.path("file").asText()))
                supported.add(node.path("id").asText());
        if(!supported.isEmpty()||!state.path("meta").isEmpty())supported.add("DOCUMENT");
        boolean reopen=!state.path("retryRejected").isEmpty();
        if(state.get("resolutions") instanceof ObjectNode answers){
            for(var issue:review.issues){
                if(!"APPLIED".equals(answers.path(issue.id()).path("status").asText()))continue;
                if(supported.contains(issue.target())&&!state.path("retryRejected").has(issue.target()))continue;
                state.withObject("/retryReplies").set(issue.id(),answers.remove(issue.id()));
                reopen=true;
            }
        }
        if(reopen)state.remove(List.of("completionPending","next"));
        if(original==null)original=state.deepCopy();
    }

    void audit(ObjectNode summary,ObjectNode state){
        var stats=summary.putObject("retry");
        int retained=0,replaced=0,omitted=0,pending=0;
        if(original!=null){
            for(var item:original.path("nodes").properties()){
                if(item.getValue().equals(state.path("nodes").path(item.getKey())))retained++;
                else replaced++;
            }
            for(var item:original.path("retryRejected").properties()){
                String id=item.getKey();
                if(state.path("nodes").has(id))replaced++;
                else if(state.path("retryRejected").has(id))pending++;
                else omitted++;
            }
        }
        stats.put("retained",retained).put("replaced",replaced).put("omitted",omitted).put("pending",pending);
    }

    void describe(ObjectNode data,ObjectNode state){
        if(!state.path("retryRejected").isEmpty()){
            var rejected=data.putObject("retryRejected");
            state.path("retryRejected").fields().forEachRemaining(e->rejected.set(e.getKey(),e.getValue().get("reason")));
        }
        if(!state.path("resolutions").isEmpty()){
            var saved=data.putObject("savedDecisions");
            state.path("resolutions").fields().forEachRemaining(e->saved.set(e.getKey(),e.getValue().get("status")));
        }
    }

    void validate(ObjectNode state,String id,JsonNode node){
        checkNode.apply(node);
        if(state.get("retryRejected") instanceof ObjectNode bad)bad.remove(id);
    }

    void omit(ObjectNode state,ObjectNode batch){
        var ids=batch.remove("omitRejected");
        if(ids==null)return;
        if(!ids.isArray()||ids.isEmpty()||!(state.get("retryRejected") instanceof ObjectNode bad))
            throw ApiError.invalid("bpmn-agent-patch-recovery");
        for(var id:ids){
            if(!id.isTextual()||!bad.has(id.asText()))throw ApiError.invalid("bpmn-agent-patch-recovery");
            state.withObject("/omittedEdits").set(id.asText(),bad.remove(id.asText()));
        }
    }

    // Only the value inherited from the earlier claim can be superseded. No last-writer-wins
    // within this claim, including across staged batches, split responses and gateway retries.
    boolean replaceable(JsonNode current,String key,String group,String owner){
        if(original==null||!current.has(key))return false;
        if(Set.of("files","replacements","textEdits").contains(group)&&locks.fields().containsKey("files"))return false;
        if(group.equals("meta")&&locks.fields().containsKey(key))return false;
        if(group.equals("nodes")&&locks.nodes().containsKey(key))return false;
        var prior=original.path(group);
        if(owner!=null)prior=prior.path(owner);
        return current.get(key).equals(prior.get(key));
    }
}
