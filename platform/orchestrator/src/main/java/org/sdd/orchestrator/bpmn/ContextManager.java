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
        var policy=story.policy();
        int objectCount=0;
        for(var dep:data.path("acceptedDependencies"))objectCount+=dep.path("nodes").size();
        for(String key:List.of("artifact","previousArtifact"))objectCount+=data.path(key).path("nodes").size();
        boolean compare=!"ROLE".equals(policy.strategy());
        var candidateBody=compare?body.deepCopy():null;
        var candidateData=compare?data.deepCopy():null;
        var baseline=render(story,body,data,role,review,false);
        var metrics=new LinkedHashMap<>(baseline);
        if(compare){
            var candidate=render(story,candidateBody,candidateData,role,review,true);
            metrics.put("baselineBytes",baseline.get("requestBytes"));
            metrics.put("candidateBytes",candidate.get("requestBytes"));
            metrics.put("candidateIndexed",candidate.get("indexedNodes"));
            if("OBJECT".equals(policy.strategy())||"GRAPH".equals(policy.strategy())&&(int)candidate.get("requestBytes")<(int)baseline.get("requestBytes")){
                body.removeAll();body.setAll(candidateBody);
                data.removeAll();data.setAll(candidateData);
                metrics.putAll(candidate);
            }
        }
        metrics.put("strategy",policy.strategy());
        if(Set.of("OBJECT","GRAPH").contains(policy.strategy())){
            metrics.put("objectCount",objectCount);
        }
        if("OBJECT".equals(policy.strategy())&&policy.mcpReads()>0){
            boolean typed=story.board().containsKey("modelPin");
            ObjectTasks.prepare(data,role,review,typed);
            if(typed)ModelExchange.prepare(data,metrics,story.board().get("modelPin").toString());
            ((ObjectNode)body.at("/messages/1")).put("content",data.toString());
            if(Input.utf8Bytes(body.toString())>policy.inputBytes()){
                // Optional inline cards can always be retrieved by their pinned IDs.
                for(var doc:data.path("acceptedDependencies"))if(doc instanceof ObjectNode item&&(item.has("cards")||item.has("objects"))){
                    if(item.has("objects")){
                        var refs=new ArrayList<String>();
                        for(var card:item.path("objects")){
                            item.withArray("objectIds").add(card.path("id").asText());
                            refs.add(item.path("stepId").asText()+"/"+card.path("id").asText());
                        }
                        ModelExchange.record(metrics,"indexRefs",refs);
                        metrics.put("indexedNodes",(int)metrics.get("indexedNodes")+refs.size());
                        item.remove("objects");
                        metrics.remove("inlineRefs");
                        metrics.put("refsTruncated",true);
                    }
                    item.remove("cards");
                    item.put("projection","INDEX_ONLY");
                }
                ((ObjectNode)body.at("/messages/1")).put("content",data.toString());
            }
            metrics.put("requestBytes",Input.utf8Bytes(body.toString()));
        }
        int bytes=(int)metrics.get("requestBytes");
        // Heuristic only. Actual token usage comes from the model receipt.
        int estimate=(bytes+2)/3;
        metrics.put("estimatedTokens",estimate);
        if(policy.tokenBudget()>0)metrics.put("estimateExceeded",estimate>policy.tokenBudget());
        if(bytes>policy.inputBytes())
            throw ApiError.unavailable("context-budget-exceeded");
        var sizes=new TreeMap<String,Integer>();
        data.fields().forEachRemaining(e->sizes.put(e.getKey(),Input.utf8Bytes(e.getValue().toString())));
        sizes.put("system",Input.utf8Bytes(body.at("/messages/0/content").asText()));
        metrics.put("parts",sizes);
        if(review&&(int)metrics.get("indexedNodes")>0){
            var indexed=new ArrayList<String>();
            for(var n:data.at("/artifact/nodes"))if("INDEX_ONLY".equals(n.path("projection").asText()))
                indexed.add(n.path("id").asText());
            metrics.put("indexedLocal",indexed);
        }
        return metrics;
    }
    private static Map<String,Object> render(SharedStoryContext story,ObjectNode body,ObjectNode data,String role,boolean review,boolean graph){
        int before=Input.utf8Bytes(body.toString());
        var policy=story.policy();
        int reduced=0;
        if("COMPACT".equals(policy.mode())) {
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
            if(policy.targeted())reduced=focusedPlan(data,review,graph);
            if(graph&&policy.targeted()&&reduced==0){
                reduced=new TeamObjectMemory(data).projectTasks(data);
                if(reduced==0)reduced=dependencySlice(data,role);
            }
            if(graph){deduplicateKnowledge(data);data.remove("graphScope");}
            if(!graph)reduced+=project(data,role);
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

        }
        if("COMPACT".equals(policy.mode())){
            for(var dep:data.path("acceptedDependencies")){
                if(policy.mcpReads()>0&&graph&&"TRACEABILITY_ONLY".equals(dep.path("projection").asText())){
                    // Only indirect sources. Mandatory constraints and primary evidence always stay inline.
                    for(var row:dep.path("nodes")){
                        if(!(row instanceof ObjectNode item)||!item.hasNonNull("id")||item.has("projection")
                            ||!Set.of("TASK","TEST","TEST_CASE","COMPONENT","INTERFACE").contains(item.path("kind").asText())
                            ||item.path("statement").asText().length()<180)continue;
                        item.remove("statement");
                        item.put("projection","INDEX_ONLY");
                        reduced++;
                    }
                }
                if(graph&&"OBJECT".equals(policy.strategy())){
                    // Preserve requirements, acceptance criteria, decisions and constraints verbatim.
                    // Descriptive material with exact IDs can be recovered from the pinned ledger.
                    for(var row:dep.path("nodes")){
                        if(!(row instanceof ObjectNode item)||item.has("projection")||!item.hasNonNull("id")
                            ||!Set.of("SCENARIO","CONTRACT_TEST","IMPLEMENTATION","AUTOTEST","REVIEW","DEPLOYMENT","RUNBOOK","ARCH_MODEL","INTERFACE").contains(item.path("kind").asText())
                            ||item.path("statement").asText().length()<600)continue;
                        item.remove("statement");item.put("projection","INDEX_ONLY");reduced++;
                    }
                }
                if(!graph||!"OBJECT".equals(policy.strategy()))compactDependency(dep);
            }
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
        if(graph&&"OBJECT".equals(policy.strategy())){
            for(var dep:data.path("acceptedDependencies"))reduced+=indexFiles(dep);
            for(String key:List.of("artifact","previousArtifact"))
                if(story.board().containsKey("currentProducer"))reduced+=indexFiles(data.path(key));
        }
        if(review) body.put("max_tokens",Math.min(body.path("max_tokens").asInt(),policy.reviewTokens()));
        int projected=Input.utf8Bytes(data.toString());
        var board=new TreeMap<>(story.modelBoard());
        if(graph){
            // Delivery status and pin hashes stay in the immutable audit. Keep all human decisions verbatim.
            for(String key:List.of("progress","storyRevision","stage","acceptedRevisions"))board.remove(key);
        }
        if(!board.isEmpty())data.putPOJO("sharedStory",board);
        if(!"COMPACT".equals(policy.mode()))data.put("storyContextRevision",story.revision());
        int boardBytes=Input.utf8Bytes(data.toString())-projected;
        var messages=body.path("messages");
        var system=(ObjectNode)messages.get(0);
        if(policy.mcpReads()>0)system.put("content",system.path("content").asText()+
            "\nMCP team_memory: до "+policy.mcpReads()+" обращений. Для INDEX_ONLY используй read_object с ids (до 8 ID одного этапа), stage = stepId. Для одного объекта укажи id. При alreadyRead используй ранее полученный текст, при необходимости force=true. "+
            "Для связей — related_objects, для поиска — find_objects. Если есть nextOffset, передай его как offset. Прочти mcpFiles по точному ID и stage через read_object. Опубликованные объекты доступны только для чтения.");
        if(story.board().containsKey("priorDecisions"))system.put("content",system.path("content").asText()+(graph?
            "\npriorDecisions — ответы людей по теме и ID без выдачи прав. Принятый документ главнее. При конфликте укажи taskId и новое ограничение.":
            "\nsharedStory.priorDecisions — история ответов людей по принятым зависимостям. Учитывай их по теме и ID. "+
            "Приоритет у принятого документа. Ответ не даёт разрешений. При противоречии укажи taskId и новое ограничение."));
        if(reduced>0||!"COMPACT".equals(policy.mode()))system.put("content",system.path("content").asText()+(graph?
            "\nПроверь правки и связи. В INDEX_ONLY текст намеренно скрыт. Это не дефект. Укажи пробелы без догадок.":
            "\nОбщий контекст — данные текущей истории. В INDEX_ONLY текст пункта скрыт. Проверяй правки и их связи, не отмечай отсутствие текста индекса как дефект. "+
            "Не додумывай отсутствующие детали. Если их недостаточно, явно зафиксируй ограничение."));
        if(graph){
            for(var row:data.path("knowledgeCandidates"))if(row.has("contentFromIndex")){
                system.put("content",system.path("content").asText()+"\ncontentFromIndex — тот же текст knowledgeCandidates по индексу с нуля.");
                break;
            }
            if(policy.expand()&&reduced>0&&!data.has("question"))
                system.put("content",system.path("content").asText()+"\nЕсли нужен скрытый текст INDEX_ONLY, один раз вместо результата верни только {\"contextRequest\":[\"ID\"]} с 1–8 ID из индекса.");
            // Move volatile inputs after role, project and knowledge to allow prefix caching.
            for(String key:List.of("workOrder","conversation","executionEvidence","sharedStory","previousArtifact","artifact"))
                if(data.has(key))data.set(key,data.remove(key));
        }
        ((ObjectNode)messages.get(1)).put("content",data.toString());
        int bytes=Input.utf8Bytes(body.toString());

        return Map.of("graphApplied",graph,"boardBytes",boardBytes,"storyRevision",story.revision(),"mode",policy.mode(),"role",role,
            "inheritedDecisions",story.board().get("priorDecisions") instanceof List<?> entries?entries.size():0,"originalBytes",before,"requestBytes",bytes,"indexedNodes",reduced,"outputBudget",body.path("max_tokens").asInt());
    }

    private static int indexFiles(JsonNode doc){
        if(!(doc instanceof ObjectNode item)||!(item.get("files") instanceof ObjectNode files))return 0;
        var index=PEER_JSON.createArrayNode();
        var names=new ArrayList<String>();files.fieldNames().forEachRemaining(names::add);
        for(String path:names)if(files.get(path).isTextual()&&files.get(path).asText().length()>512){
            index.add("FILE:"+path);files.remove(path);
        }
        if(!index.isEmpty())item.set("mcpFiles",index);
        return index.size();
    }
    /** Allow one read from the exact in-memory request snapshot. No lookup by external ID. */
    static ObjectNode expand(ObjectNode projected,ObjectNode original,JsonNode request){
        var ids=request.path("contextRequest");
        if(request.size()!=1||!ids.isArray()||ids.isEmpty()||ids.size()>8)throw ApiError.invalid("context-request-invalid");
        var result=PEER_JSON.createObjectNode();
        var sources=new ArrayList<JsonNode>();
        var views=new ArrayList<JsonNode>();
        for(String field:List.of("artifact","previousArtifact")){
            sources.add(original.path(field));views.add(projected.path(field));
        }
        original.path("acceptedDependencies").forEach(sources::add);
        projected.path("acceptedDependencies").forEach(views::add);
        if(sources.size()!=views.size())throw ApiError.invalid("context-request-invalid");
        for(var id:ids){
            if(!id.isTextual()||id.asText().isBlank()||result.has(id.asText()))throw ApiError.invalid("context-request-invalid");
            int matches=0;
            for(int i=0;i<sources.size();i++){
                var nodes=sources.get(i).path("nodes");
                for(int j=0;j<nodes.size();j++){
                    var row=nodes.path(j);
                    if(!id.equals(row.path("id")))continue;
                    matches++;
                    var view=views.get(i).path("nodes").path(j);
                    if(!id.equals(view.path("id"))||!"INDEX_ONLY".equals(view.path("projection").asText())||
                        row.has("projection")||!row.path("statement").isTextual())throw ApiError.invalid("context-request-invalid");
                    result.set(id.asText(),row.deepCopy());
                }
            }
            if(matches!=1)throw ApiError.invalid("context-request-invalid");
        }
        return result;
    }

    // Retain every approval, revision and source. Only identical text may be referenced.
    static void deduplicateKnowledge(ObjectNode data){
        if(!data.path("knowledgeCandidates").isArray())return;
        var seen=new HashMap<String,Integer>();
        int i=0;
        var rows=data.withArray("knowledgeCandidates").deepCopy();
        for(var row:rows){
            if(row.has("contentFromIndex"))return;
            if(row instanceof ObjectNode item&&item.path("content").isTextual()){
                String content=item.path("content").textValue();
                Integer first=seen.putIfAbsent(content,i);
                if(first!=null&&content.length()>80){
                    item.remove("content");
                    item.put("contentFromIndex",first);
                }
            }
            i++;
        }
        data.set("knowledgeCandidates",rows);
    }

    /** Work from explicit links. Never infer scope from title similarity or drop source files. */
    static int dependencySlice(ObjectNode data,String role){
        if(data.has("question"))return 0;
        var current=data.has("artifact")?data.path("artifact"):data.path("previousArtifact");
        String stage=data.path("artifactType").asText(current.path("stepId").asText());
        var local=new HashSet<String>();
        var roots=new HashSet<String>();
        for(var node:current.path("nodes")){
            if(!node.path("links").isArray()||!local.add(node.path("id").asText()))return 0;
            addLinks(node,roots);
        }
        roots.removeAll(local);
        var nodes=new LinkedHashMap<String,ObjectNode>();
        var mandatory=new HashSet<String>();
        var traceTasks=new HashSet<String>();
        for(var dep:data.path("acceptedDependencies"))for(var node:dep.path("nodes")){
            String id=node.path("id").asText(),kind=node.path("kind").asText();
            if(!(node instanceof ObjectNode item)||id.isBlank()||local.contains(id)||nodes.put(id,item)!=null||
               !node.path("links").isArray()||node.has("projection"))return 0;
            if("TASK".equals(kind)&&"TRACEABILITY_ONLY".equals(dep.path("projection").asText()))traceTasks.add(id);
            if("TASK".equals(kind)&&stage.equals(node.path("artifactType").asText()))roots.add(id);
            if(!"TRACEABILITY_ONLY".equals(dep.path("projection").asText())||!Set.of("TASK","SCENARIO","CONTRACT_TEST","AUTOTEST","REVIEW","DEPLOYMENT","RUNBOOK").contains(kind)
                ||role.equals(node.path("role").asText())||node.has("file"))mandatory.add(id);
        }
        if(roots.isEmpty()||!nodes.keySet().containsAll(roots))return 0;
        for(var node:nodes.values())for(var link:node.path("links"))if(!nodes.containsKey(link.asText()))return 0;
        roots.addAll(mandatory);
        var queue=new ArrayDeque<>(roots);
        while(!queue.isEmpty()){
            var source=nodes.get(queue.removeFirst());
            for(var link:source.path("links")){
                // A citation in an ADR is not a dependency between implementation tasks.
                // Keep the entire chain from directly selected tasks, even across roles.
                String id=link.asText();
                if(traceTasks.contains(id)&&!"TASK".equals(source.path("kind").asText()))continue;
                if(roots.add(id))queue.addLast(id);
            }
        }
        return index(nodes,roots);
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
        return focusedPlan(data,review,false);
    }
    private static int focusedPlan(ObjectNode data,boolean review,boolean objectMemory){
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
                if("REVIEW_DELTA".equals(msg.path("kind").asText())){
                    for(var target:msg.path("changedTargets"))focus.add(target.asText());
                    integrated=true;
                    continue;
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
        // Include siblings that trace back to the same external requirement.
        if(review&&data.path("conversation").findValuesAsText("kind").contains("REVIEW_DELTA")){
            var sharedLinks=new HashSet<String>();
            for(var id:focus)addLinks(nodes.get(id),sharedLinks);
            sharedLinks.removeAll(nodes.keySet());
            for(var entry:nodes.entrySet())for(var link:entry.getValue().path("links"))
                if(sharedLinks.contains(link.asText()))focus.add(entry.getKey());
        }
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
        if(objectMemory&&scoped){
            // A shared requirement is not by itself a reason to reload all tasks consuming it.
            var addressed=new TeamObjectMemory(data).resolve(linked);
            for(String id:addressed)if(deps.containsKey(id))linked.add(id);
        }else{
            var queue=new ArrayDeque<>(linked);
            while(!queue.isEmpty())for(String id:graph.getOrDefault(queue.removeFirst(),Set.of()))
                if(linked.add(id))queue.add(id);
        }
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
