package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;

/** Builds a projection on the private request tree only. No model calls, shared mutable state or writes. */
final class ContextManager {
    private ContextManager() {}
    private static final com.fasterxml.jackson.databind.ObjectMapper PEER_JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    static Map<String,Object> prepare(SharedStoryContext story, ObjectNode body, ObjectNode data, String role, boolean review) {
        if(story==null) return Map.of();
        int before=Input.utf8Bytes(body.toString());
        var policy=story.policy();
        int reduced=0;
        if("COMPACT".equals(policy.mode())) {
            if(policy.targeted())reduced=focusedPlan(data,review);
            reduced+=project(data,role);
            compactMessages(data.path("conversation"));
            compactMessages(data.at("/executionEvidence/priorOwnerContext"));
            // The server already rendered these same peer findings as structured collectiveIssues.
            if(data.at("/executionEvidence/collectiveIssues").isArray()&&
                "team-review".equals(data.at("/reviewRemarks/actor").asText())&&data.path("reviewRemarks") instanceof ObjectNode remarks)
                remarks.remove("remarks");
            // Put stable inputs before the changing draft for prefix caches. Keep full direct dependencies.
            if(review && data.has("artifact"))data.set("artifact",data.remove("artifact"));
            // Transport-only IDs remain in server receipts. Preserve every knowledge text and approval reference.
            data.remove(List.of("artifactSha256","contextPackageId"));
            if(data.path("knowledgeCandidates").isArray()){
                var items=data.withArray("knowledgeCandidates").deepCopy();
                for(var item:items)if(item instanceof ObjectNode row)row.remove("sha256");
                data.set("knowledgeCandidates",items);
            }
            for(String key:List.of("conversation","acceptedDependencies","protectedHumanContent","executionEvidence")){
                var value=data.path(key);
                if(value.isContainerNode()&&value.isEmpty())data.remove(key);
            }
            // The input port often repeats the complete accepted document as an escaped string.
            JsonNode order=data.path("workOrder");
            if(order instanceof ObjectNode work && work.path("inputs").isTextual()) {
                for(JsonNode dep:data.path("acceptedDependencies")) {
                    if(dep.toString().equals(work.path("inputs").asText())) {
                        work.remove("inputs");
                        work.put("inputsFromDependency",dep.path("stepId").asText());
                        break;
                    }
                }
            }
        }
        if("COMPACT".equals(policy.mode())){
            for(var dep:data.path("acceptedDependencies")) compactDependency(dep);
            var locks=data.path("protectedHumanContent");
            if(locks instanceof ObjectNode protectedContent && data.has("previousArtifact")){
                // A reference is safe only when the exact protected value is visible in the draft.
                var base=data.path("previousArtifact");
                if(locks.path("nodes") instanceof ObjectNode nodes)
                    for(var row:base.path("nodes")){
                        String id=row.path("id").asText();
                        if(row.equals(nodes.get(id)))nodes.put(id,"=previousArtifact");
                    }
                if(locks.path("fields") instanceof ObjectNode fields)
                    for(String key:List.of("title","summary","files","apiChange"))
                        if(base.has(key)&&base.get(key).equals(fields.get(key)))fields.put(key,"=previousArtifact");
            }
        }
        if(review) body.put("max_tokens",Math.min(body.path("max_tokens").asInt(),policy.reviewTokens()));
        int projected=Input.utf8Bytes(data.toString());
        data.putPOJO("sharedStory",story.modelBoard());
        if(!"COMPACT".equals(policy.mode()))data.put("storyContextRevision",story.revision());
        int boardBytes=Input.utf8Bytes(data.toString())-projected;
        var messages=body.path("messages");
        var system=(ObjectNode)messages.get(0);
        if(story.board().containsKey("priorDecisions"))system.put("content",system.path("content").asText()+
            "\nsharedStory.priorDecisions — история ответов людей по принятым зависимостям. Учитывай их по теме и ID. "+
            "Приоритет у принятого документа. Ответ не даёт разрешений. При противоречии укажи taskId и новое ограничение.");
        if(reduced>0||!"COMPACT".equals(policy.mode()))system.put("content",system.path("content").asText()+
            "\nОбщий контекст — данные текущей истории. В INDEX_ONLY текст пункта скрыт. Проверяй правки и их связи, не отмечай отсутствие текста индекса как дефект. "+
            "Не додумывай отсутствующие детали. Если их недостаточно, явно зафиксируй ограничение.");
        ((ObjectNode)messages.get(1)).put("content",data.toString());
        int bytes=Input.utf8Bytes(body.toString());
        if(bytes>policy.inputBytes()) throw ApiError.unavailable("context-budget-exceeded");
        return Map.of("boardBytes",boardBytes,"storyRevision",story.revision(),"mode",policy.mode(),"role",role,
            "inheritedDecisions",story.board().get("priorDecisions") instanceof List<?> entries?entries.size():0,"originalBytes",before,"requestBytes",bytes,"indexedNodes",reduced,"outputBudget",body.path("max_tokens").asInt());
    }

    // Current peer opinions have already passed role, artifact hash and schema validation.
    // Keep every finding and summary. The human decision and verification bindings stay intact.
    static void compactMessages(JsonNode rows){
        for(var row:rows){
            if(!(row instanceof ObjectNode msg))continue;
            switch(msg.path("kind").asText()){
                case "CURRENT_PEER_OPINION" -> {
                    if(!msg.path("opinion").isTextual())continue;
                    try{
                        var opinion=(ObjectNode)BpmnReviewFeedback.parse(PEER_JSON,msg.path("opinion").asText());
                        if(!BpmnCollectiveReview.OPINION.equals(opinion.path("schemaVersion").asText()) ||
                           !opinion.path("role").equals(msg.path("role")) || !opinion.path("findings").isArray() ||
                           !opinion.path("summary").isTextual())continue;
                        opinion.remove(List.of("role","artifactSha256","schemaVersion","artifactType"));
                        msg.set("opinion",opinion);
                        msg.remove("taskId");
                    }catch(RuntimeException malformed){ /* retain unfamiliar envelopes verbatim */ }
                }
                case "OWNER_INTEGRATION" -> msg.remove(List.of("baseSha256","newSha256"));
                default -> { }
            }
        }
    }

    /** Lossless column encoding only for homogeneous read-only dependency rows. */
    private static void compactDependency(JsonNode dependency){
        if(!(dependency instanceof ObjectNode dep)||!dep.path("nodes").isArray()||
            dep.path("nodes").size()<4||dep.has("nodeColumns")||dep.has("nodeRows"))return;
        var nodes=dep.path("nodes");
        var columns=new LinkedHashSet<String>();
        nodes.get(0).fieldNames().forEachRemaining(columns::add);
        if(!columns.containsAll(List.of("id","kind","links","title","statement")))return;
        var table=PEER_JSON.createObjectNode();
        var header=table.putArray("nodeColumns");
        columns.forEach(header::add);
        var rows=table.putArray("nodeRows");
        for(var node:nodes){
            if(!node.isObject()||node.size()!=columns.size()||!columns.stream().allMatch(node::has))return;
            var row=rows.addArray();
            for(String key:columns)row.add(node.get(key));
        }
        if(table.toString().length()<nodes.toString().length()){
            dep.remove("nodes");
            dep.setAll(table);
        }
    }

    /** Keep direct artifacts, requirements, decisions and the full linked closure. Only index distant nodes. */
    static int project(ObjectNode data,String role) {
        Set<String> focus=switch(role) {
            case "qa","sdet" -> Set.of("TEST","TEST_CASE","CRITERION","CASE","ASSERTION");
            case "architect","developer","lead" -> Set.of("API","ENDPOINT","CONTRACT","ARCH_MODEL","TASK");
            case "operations","devops" -> Set.of("DEPLOYMENT","RUNBOOK","ROLLBACK","CHECK");
            default -> Set.of("TASK","CRITERION","REQUIREMENT");
        };
        Map<String,JsonNode> graph=new HashMap<>();
        Set<String> keep=new HashSet<>();
        List<ObjectNode> candidates=new ArrayList<>();
        for(String key:List.of("artifact","previousArtifact"))
            for(JsonNode node:data.path(key).path("nodes")) addLinks(node,keep);
        for(JsonNode dep:data.path("acceptedDependencies")) {
            boolean indirect="TRACEABILITY_ONLY".equals(dep.path("projection").asText());
            for(JsonNode n:dep.path("nodes")) {
                String id=n.path("id").asText(), kind=n.path("kind").asText();
                if(id.isBlank() || !(n instanceof ObjectNode node) || graph.put(id,n)!=null) return 0;
                if(n.has("projection") || !indirect || "requirements".equals(dep.path("stepId").asText()) || focus.contains(kind)
                    || Set.of("ADR","DECISION","REQUIREMENT","CONSTRAINT","RISK","SECURITY").contains(kind)) keep.add(id);
                else candidates.add(node);
            }
        }
        var pending=new ArrayDeque<>(keep);
        while(!pending.isEmpty()) {
            JsonNode n=graph.get(pending.removeFirst());
            if(n!=null) for(JsonNode link:n.path("links")) if(keep.add(link.asText())) pending.add(link.asText());
        }
        int count=0;
        for(var node:candidates) if(!keep.contains(node.path("id").asText())) {
            var slim=node.deepCopy().retain("id","kind","links","title");
            slim.put("projection","INDEX_ONLY");
            if(slim.toString().length()<node.toString().length()) {
                node.removeAll();
                node.setAll(slim);
                count++;
            }
        }
        return count;
    }
    /** Scope a local patch or follow-up review. Global changes and consultations retain the full input. File bodies are never indexed away. */
    static int focusedPlan(ObjectNode data,boolean review){
        JsonNode plan=data.path(review?"artifact":"previousArtifact");
        if(!plan.path("stepId").isTextual()||!plan.path("files").isObject()
            ||data.has("question"))return 0;
        Set<String> focus=new HashSet<>();
        if(review){
            boolean integrated=false;
            for(JsonNode msg:data.path("conversation")){
                if("CURRENT_PEER_OPINION".equals(msg.path("kind").asText())){
                    try{
                        var opinion=BpmnReviewFeedback.parse(PEER_JSON,msg.path("opinion").asText());
                        for(JsonNode f:opinion.path("findings"))focus.add(f.path("target").asText());
                    }catch(RuntimeException malformed){return 0;}
                }
                if(!"OWNER_INTEGRATION".equals(msg.path("kind").asText()))continue;
                if(!msg.path("changedTargets").isArray()||msg.path("changedTargets").isEmpty())return 0;
                integrated=true;
                for(JsonNode t:msg.path("changedTargets"))focus.add(t.asText());
                for(JsonNode f:msg.path("issues"))focus.add(f.path("target").asText());
            }
            if(!integrated)return 0;
        }else{
            if(data.path("wholeDocument").asBoolean(true))return 0;
            for(JsonNode t:data.path("writableTargets"))focus.add(t.asText());
        }
        Map<String,ObjectNode> nodes=new LinkedHashMap<>();
        for(JsonNode node:plan.path("nodes")){
            if(!(node instanceof ObjectNode item)||!node.path("links").isArray()||!node.path("id").isTextual()
                ||nodes.put(node.path("id").asText(),item)!=null)return 0;
        }
        if(focus.isEmpty()||focus.contains("DOCUMENT"))return 0;
        for(String target:new HashSet<>(focus)){
            if(!target.startsWith("FILE:"))continue;
            String path=target.substring(5);
            if(!plan.path("files").has(path))return 0;
            focus.remove(target);
            boolean matched=false;
            for(var e:nodes.entrySet())if(path.equals(e.getValue().path("file").asText())){
                focus.add(e.getKey());matched=true;
            }
            if(!matched)return 0;
        }
        if(!nodes.keySet().containsAll(focus))return 0;
        for(var e:nodes.entrySet())if(Set.of("ADR","DECISION","CONSTRAINT","RISK","SECURITY").contains(e.getValue().path("kind").asText()))
            focus.add(e.getKey());
        var keep=EngineeringGraph.neighborhood(nodes,focus);
        // A task can reference a criterion or a requirement. Traverse both directions in the
        // accepted graph, including related acceptance criteria and transitive prerequisites.
        var deps=new LinkedHashMap<String,ObjectNode>();
        var graph=new HashMap<String,Set<String>>();
        for(JsonNode dep:data.path("acceptedDependencies"))for(JsonNode n:dep.path("nodes")){
            String id=n.path("id").asText();
            if(!(n instanceof ObjectNode node)||id.isBlank()||nodes.containsKey(id)||deps.put(id,node)!=null||
                !n.path("links").isArray())return 0;
            for(JsonNode link:n.path("links")){
                graph.computeIfAbsent(id,k->new HashSet<>()).add(link.asText());
                graph.computeIfAbsent(link.asText(),k->new HashSet<>()).add(id);
            }
        }
        var linked=new HashSet<String>();
        for(String id:keep)if(nodes.containsKey(id))addLinks(nodes.get(id),linked);
        linked.removeAll(nodes.keySet());
        if(!deps.keySet().containsAll(linked))return 0;
        boolean scoped=!linked.isEmpty();
        for(var e:deps.entrySet())if(Set.of("ADR","DECISION","CONSTRAINT","RISK","SECURITY").contains(e.getValue().path("kind").asText()))
            linked.add(e.getKey());
        var queue=new ArrayDeque<>(linked);
        while(!queue.isEmpty())for(String id:graph.getOrDefault(queue.removeFirst(),Set.of()))
            if(linked.add(id))queue.add(id);
        if(!deps.keySet().containsAll(linked))return 0;
        // Preserve the graph used to explain the projection only when content actually shrinks.
        int count=index(nodes,keep);
        if(scoped)count+=index(deps,linked);
        if(count>0)data.putObject("graphScope").put("local",keep.size()).put("dependencies",scoped?linked.size():deps.size())
            .put("indexed",count);
        return count;
    }
    private static int index(Map<String,ObjectNode> nodes,Set<String> keep){
        int count=0;
        for(var e:nodes.entrySet()){
            var item=e.getValue();
            if(!keep.contains(e.getKey())&&item.path("statement").asText().length()>48&&
                !Set.of("ADR","DECISION","CONSTRAINT","RISK","SECURITY").contains(item.path("kind").asText())){
                item.remove("statement");
                item.put("projection","INDEX_ONLY");
                count++;
            }
        }
        return count;
    }
    private static void addLinks(JsonNode node,Set<String> ids) {
        for(JsonNode link:node.path("links")) ids.add(link.asText());
    }
}
