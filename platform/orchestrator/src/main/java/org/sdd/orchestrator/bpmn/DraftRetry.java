package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.function.Function;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import com.fasterxml.jackson.databind.ObjectMapper;

/** One claim only. The persisted draft remains private and bound to the same signed input. */
final class DraftRetry {
    static final String GUIDE="""

        Повтор. В requiredReview все замечания. retryBase при наличии показывает исходные связи и допустимые ключи. invalidKeys запрещены. При typed=false прочитай исходный пункт и передай все requiredKeys полностью. Частичная замена невозможна. Ответь на каждый ID из patchTemplate.resolutions.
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
        this(base,scope,locks,type,null);
    }
    DraftRetry(JsonNode base,BpmnReviewFeedback.Scope scope,BpmnArtifactProtection.Locks locks,String type,DraftIntegrity integrity){
        this.locks=locks;
        this.base=base;
        checkNode=BpmnAgentPatch.checker(base,scope,locks,type,integrity);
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
                    if(!FactIssue.matches(bad.code())&&!bad.code().startsWith("bpmn-agent-patch-")&&!bad.code().equals("bpmn-agent-protected-human-content"))throw bad;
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

    // A bad new reply can fail validation before it reaches the checkpoint.
    // Include unresolved targets as well as quarantined operations, without changing the binding.
    void reference(ObjectMapper mapper,ObjectNode wire,ObjectNode state,ReworkReview review,int max){
        var user=(ObjectNode)wire.at("/messages/1");
        String raw=user.path("content").asText();
        if(!raw.startsWith("{")||Input.utf8Bytes(wire.toString())+2304>max)return;
        var packet=(ObjectNode)BpmnReviewFeedback.parse(mapper,raw);
        if(packet.has("retryBase")||packet.has("retryBaseDelivery"))return;
        populate(mapper,wire,state,review,max,user,raw,packet);
    }
    void checkSaved(JsonNode node){checkNode.apply(node);}
    JsonNode source(){return base;}
    ObjectNode complete(ObjectMapper mapper,ObjectNode packet,ObjectNode state,ReworkReview review){
        var refs=mapper.createObjectNode();
        var ids=targets(packet,state,review);
        for(var node:base.path("nodes")){
            String id=node.path("id").asText();
            if(!ids.contains(id)||locks.nodes().containsKey(id))continue;
            String kind=node.path("kind").asText();
            var row=refs.putObject(id).put("kind",kind);
            row.set("links",node.path("links"));
            if(node.has("file"))row.set("file",node.get("file"));
            var facts=ModelFacts.parse(kind,node.path("statement").asText());
            if(facts!=null){
                row.set("facts",facts);
                var keys=row.putArray("keys");facts.fieldNames().forEachRemaining(keys::add);
                state.path("retryRejected").path(id).at("/edit/set/delta").fieldNames().forEachRemaining(k->{
                    if(!facts.has(k)&&k.matches("[a-zA-Z_]{1,40}"))row.withArray("invalidKeys").add(k);
                });
            }else{
                row.put("typed",false).set("originalStatement",node.path("statement"));
                var keys=row.putArray("requiredKeys");
                ModelFacts.SCHEMA.path(ModelFacts.type(kind)).fieldNames().forEachRemaining(keys::add);
            }
        }
        return refs;
    }
    private Set<String> targets(ObjectNode packet,ObjectNode state,ReworkReview review){
        var ids=new LinkedHashSet<String>();
        var target=packet.at("/previousResponseShape/repairTarget");
        if(target.isTextual())ids.add(target.asText());
        state.path("retryRejected").fieldNames().forEachRemaining(ids::add);
        state.path("pendingRepair").fieldNames().forEachRemaining(k->{if(k.startsWith("NODE:"))ids.add(k.substring(5));});
        for(var issue:review.issues)if(!state.path("resolutions").has(issue.id())||
            "OPEN".equals(state.path("resolutions").path(issue.id()).path("status").asText()))ids.add(issue.target());
        return ids;
    }
    private void populate(ObjectMapper mapper,ObjectNode wire,ObjectNode state,ReworkReview review,int max,
                          ObjectNode user,String raw,ObjectNode packet){
        var ids=targets(packet,state,review);
        var originals=new HashMap<String,JsonNode>();
        for(var node:base.path("nodes"))if(ids.contains(node.path("id").asText()))originals.put(node.path("id").asText(),node);
        var refs=mapper.createObjectNode();
        // Preserve the topology and legal keys for as many targets as possible first.
        // Optional values may otherwise displace the next correction or the entire hint.
        var values=new LinkedHashMap<String,JsonNode>();
        packet.set("retryBase",refs);
        int limit=max-2048;
        for(String id:ids){
            var node=originals.get(id);
            if(node==null||locks.nodes().containsKey(id))continue;
            var row=refs.putObject(id).put("kind",node.path("kind").asText());
            row.set("links",node.path("links"));
            if(node.has("file"))row.set("file",node.get("file"));
            var facts=ModelFacts.parse(node.path("kind").asText(),node.path("statement").asText());
            if(facts==null){
                row.put("typed",false);
                if(node.path("statement").isTextual()&&Input.utf8Bytes(node.path("statement").asText())<=1400)
                    values.put(id,node.get("statement"));
                var keys=row.putArray("requiredKeys");
                ModelFacts.SCHEMA.path(ModelFacts.type(node.path("kind").asText())).fieldNames().forEachRemaining(keys::add);
            }
            else{
                var keys=row.putArray("keys");
                facts.fieldNames().forEachRemaining(keys::add);
                var edits=state.path("retryRejected").path(id).at("/edit/set/delta");
                edits.fieldNames().forEachRemaining(k->{
                    if(!facts.has(k)&&k.matches("[a-zA-Z_]{1,40}"))row.withArray("invalidKeys").add(k);
                });
                if(!facts.has("source")&&!facts.has("spec")&&Input.utf8Bytes(facts.toString())<=1400)
                    values.put(id,facts);
            }
            if(!fits(wire,user,packet,refs,limit)){
                refs.remove(id);
                values.remove(id);
            }
        }
        for(var entry:values.entrySet()){
            var row=(ObjectNode)refs.get(entry.getKey());
            String field=entry.getValue().isTextual()?"originalStatement":"facts";
            row.set(field,entry.getValue());
            if(!fits(wire,user,packet,refs,limit))row.remove(field);
        }
        user.put("content",refs.isEmpty()?raw:packet.toString());
    }

    private static boolean fits(ObjectNode wire,ObjectNode user,ObjectNode packet,ObjectNode refs,int limit){
        if(Input.utf8Bytes(refs.toString())>2800)return false;
        user.put("content",packet.toString());
        return Input.utf8Bytes(wire.toString())<=limit;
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

    // Normalize before checkpointing so the next call sees only effective changes.
    boolean prepare(ObjectNode node){
        if(!(node.get("set") instanceof ObjectNode fields)||fields.isEmpty()||
            node.size()!=(node.has("op")?3:2)||!"UPDATE".equals(node.path("op").asText("UPDATE")))return true;
        String id=node.path("id").asText();
        for(var prior:base.path("nodes")){
            if(!id.equals(prior.path("id").asText())||locks.nodes().containsKey(id))continue;
            failedTarget=null;
            try{
                var clean=NodeIntent.compile((ObjectNode)prior,fields);
                if(clean.isEmpty())return false;
                node.set("set",clean);
            }catch(ApiError bad){
                if(FactIssue.matches(bad.code()))failedTarget=id;
                throw bad;
            }
            break;
        }
        return true;
    }

    private String failedTarget;
    String failedTarget(){return failedTarget;}
    void validate(ObjectNode state,String id,JsonNode node){
        failedTarget=null;
        try{checkNode.apply(node);}
        catch(ApiError bad){
            // Reflect only a known ID from the signed base, never a model-supplied key or value.
            if((FactIssue.matches(bad.code())||"bpmn-agent-patch-node-delta".equals(bad.code()))&&!locks.nodes().containsKey(id))
                for(var prior:base.path("nodes"))if(id.equals(prior.path("id").asText())){failedTarget=id;break;}
            throw bad;
        }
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
