package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Apply an ID-addressed patch to an exact previous artifact, never overwrite unrelated material. */
public final class BpmnAgentPatch {
    public static final String VERSION="sdd-artifact-patch-1";
    private BpmnAgentPatch(){}
    public record Applied(String content,List<String> changedTargets,String patchSha256){}
    private static ApiError invalid(){return ApiError.invalid("bpmn-agent-patch-source");}
    private static ApiError reject(String reason){return ApiError.invalid("bpmn-agent-patch-"+reason);}
    static final Map<String,String> CORRECTIONS=Map.ofEntries(
        Map.entry("recovery","Заверши recoveredDraft.pending. Для существующих файлов передай правки или причину в keepOriginal."),
        Map.entry("unread","Прочитай все offsets объекта assignment/requiredReview до записи и завершения."),
        Map.entry("rewrite","Для существующего файла обязательны textEdits по фрагментам или replacements по JSON Pointer. Полная замена требует разрешения человека на конкретный файл."),
        Map.entry("invalid","Проверь формат PATCH, полные объекты и допустимые цели."),
        Map.entry("json","Верни один корректный JSON-объект без Markdown, дублирующихся ключей и пояснений."),
        Map.entry("format","Скопируй patchTemplate. Не добавляй других полей кроме resolutions в коллективном синтезе."),
        Map.entry("hash","Не передавай baseSha256. Редакцию привяжет сервер."),
        Map.entry("field","Оставь fields пустым, если нет замечания DOCUMENT. Не переноси туда узлы."),
        Map.entry("node","Сверь ID с исходной редакцией. Одна правка на ID. Не копируй пункт целиком для изменения текста. Используй set или ~ по текущему формату. В G/1 меняй только существующие поля facts. Для правки только файла оставь nodes пустым."),
        Map.entry("node-exists","CREATE использует занятый ID. Для изменения существующего пункта используй его ID и set."),
        Map.entry("node-missing","Для обновления указан ID, которого нет в исходной редакции. Сверь ID с previousArtifact.nodes. Для нового пункта используй CREATE."),
        Map.entry("node-relation","Неверная операция со связью. Проверь LINK или UNLINK и ID цели, отличной от исходного пункта."),
        Map.entry("node-link-state","Связь уже добавлена или уже отсутствует. Сверь links исходной редакции и передай только изменения."),
        Map.entry("node-set","Для изменения пункта нужны ID и непустой объект set. Не смешивай set с полями полного пункта."),
        Map.entry("node-delta","Сверь исходную редакцию и retryBase при наличии. Не меняй file или links как facts. В add включай только новые связи, в drop только существующие. Не повторяй ID и не передавай пустую правку."),
        Map.entry("node-facts","Поля facts не соответствуют типу пункта. Проверь имена, значения и длину по схеме этого типа."),
        Map.entry("node-value","В set указано недопустимое поле или значение. Проверь непустой текст и заголовок до 200 символов."),
        Map.entry("node-duplicate","Один ID указан в нескольких правках. Объедини изменения пункта в одну операцию."),
        Map.entry("node-shape","В полном пункте отсутствуют обязательные поля или неверен их тип. Для существующего пункта передай только изменения через set."),
        Map.entry("node-empty","Нельзя удалить все пункты документа."),
        Map.entry("node-dangling","Осталась ссылка на удаляемый пункт. Сохрани пункт или исправь разрешённые связи."),
        Map.entry("kind","Сохрани исходный kind для каждого изменяемого id."),
        Map.entry("partial","Скопируй изменяемый пункт целиком из previousArtifact.nodes со всеми его свойствами."),
        Map.entry("scope","Меняй только разрешённые пункты. Новый пункт должен ссылаться на разрешённый через links."),
        Map.entry("file","Проверь относительный путь и непустое содержимое после применения изменений."),
        Map.entry("capacity","Проверь вместимость редактора и дубли объектов."),
        Map.entry("no-change","Внеси обоснованную правку в пределах замечаний вместо пустого PATCH.")
    );
    static String correction(String code){
        if("bpmn-agent-assembled-artifact-limit".equals(code))
            return "После применения PATCH документ слишком велик. Убери повторы в изменяемых пунктах, не копируй обсуждение. Сохрани ID, связи, условия и ограничения.";
        String prefix="bpmn-agent-patch-";
        return code!=null&&code.startsWith(prefix)?CORRECTIONS.getOrDefault(code.substring(prefix.length()),""):"";
    }
    static JsonNode parseAnswer(ObjectMapper mapper,String raw){
        try{return BpmnReviewFeedback.parse(mapper,raw);}
        catch(ApiError malformed){throw reject("json");}
    }
    static Set<String> writable(JsonNode base,BpmnReviewFeedback.Scope scope,String type){
        var allowed=new TreeSet<>(scope.targets());
        if("requirements".equals(type)){
            for(var e:nodes(base).entrySet())if("CRITERION".equals(e.getValue().path("kind").asText())){
                for(JsonNode link:e.getValue().path("links"))if(allowed.contains(link.asText()))allowed.add(e.getKey());
            }
        }
        return allowed;
    }
    private static Map<String,JsonNode> nodes(JsonNode doc){
        Map<String,JsonNode> result=new LinkedHashMap<>();
        if(!doc.path("nodes").isArray()||doc.path("nodes").size()>BpmnProductRuntimeSupport.MAX_NODES)throw invalid();
        for(JsonNode node:doc.path("nodes")){
            String id=node.path("id").asText();
            if(!node.isObject()||!id.matches("[A-Z][A-Z0-9_]{2,63}")||result.putIfAbsent(id,node)!=null)throw invalid();
        }
        return result;
    }
    public static String instruction(){return instruction(false);}
    static String instruction(boolean objects){
        return """
            ВАЖНО: это доработка существующей редакции. Последняя инструкция определяет транспортный формат ответа вместо полного JSON из паспорта.
            Верни один JSON по образцу patchTemplate. Передай все три поля fields, nodes и files. Оставь пустыми только разделы без изменений. Версию и хеш добавляет сервер.
            Одна операция на ID. Сверяй ID с исходной редакцией. Для правок только файлов оставь nodes пустым.
            При wholeDocument=false оставь fields пустым. writableTargets перечисляет цели до применения protectedHumanContent.
            fields: только изменённые title/summary/apiChange, если разрешено областью замечаний.
            nodes: для изменения текста существующего пункта передай {"id":"ID","set":{"statement":"новый текст"}}.
            В set допустимы только изменённые statement и title (в MODEL/1 вместо statement обязателен facts). Новый пункт требует id, kind, title, links, statement (в MODEL/1 facts) и поля своего типа. В G/1 используй строки + и ~ по схеме G/1.
            %s Сохрани корректность ссылок.
            Для адресного замечания изменяй только указанные пункты, связанные с ними критерии приёмки/ссылки, либо указанные файлы.
            Не затрагивай пункты, защищённые человеком. Для DOCUMENT исправляй только необходимое по замечаниям.
            Исходная User Story и принятые зависимости обязательны. Все неуказанные поля, узлы и файлы сервер сохранит автоматически.
            Не повторяй неизменённое содержимое. Не выдавай полную редакцию; не обрезай JSON. Лимит одного ответа — 16000 символов. %s
            """.formatted(objects?"Не удаляй файлы. Для существующих файлов используй textEdits или replacements.":"files: только изменённые или новые файлы, каждый целиком, не удаляй файлы.",
                objects?"Новые длинные текстовые файлы передавай по частям через chunks.":"Большие значения передавай через $part.");
    }
    public static Applied apply(ObjectMapper mapper,String previous,String patch,BpmnReviewFeedback.Scope scope,
                                BpmnArtifactProtection.Locks locks,String type){
        if(patch.length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT||!Workflow.hash(previous).equals(scope.baseSha256()))throw invalid();
        var base=BpmnReviewFeedback.parse(mapper,previous);
        var delta=parseAnswer(mapper,patch);
        if(!"1.0".equals(base.path("schemaVersion").asText())||!type.equals(base.path("stepId").asText())||
            !base.path("files").isObject())throw invalid();
        if(delta.size()!=5||!VERSION.equals(delta.path("schemaVersion").asText())||
            !delta.path("fields").isObject()||!delta.path("nodes").isArray()||!delta.path("files").isObject())throw reject("format");
        if(!scope.baseSha256().equals(delta.path("baseSha256").asText()))throw reject("hash");
        var next=(ObjectNode)base.deepCopy();
        ModelResponseProcessor.repairLength(delta,locks);
        var oldNodes=nodes(base);var nextNodes=nodes(next);
        var allowed=writable(base,scope,type);
        Set<String> changed=new TreeSet<>();
        var fields=delta.path("fields").fields();
        while(fields.hasNext()){
            var field=fields.next();String key=field.getKey();JsonNode val=field.getValue();
            if(!Set.of("title","summary","apiChange").contains(key)||!val.isTextual()||
                (!scope.whole()&&!val.equals(base.path(key))))throw reject("field");
            if(!val.equals(base.path(key))){next.set(key,val.deepCopy());changed.add("DOCUMENT:"+key);}
        }
        var seen=applyNodes(delta.path("nodes"),oldNodes,nextNodes,allowed,scope,locks,changed);
        if(nextNodes.isEmpty()&&!oldNodes.isEmpty())throw reject("node-empty");
        for(var remaining:nextNodes.values())for(var link:remaining.path("links"))
            if(oldNodes.containsKey(link.asText())&&!nextNodes.containsKey(link.asText()))throw reject("node-dangling");
        if(nextNodes.size()>BpmnProductRuntimeSupport.MAX_NODES)throw reject("capacity");
        var array=next.putArray("nodes");nextNodes.values().forEach(array::add);
        var nextFiles=(ObjectNode)next.path("files");
        var files=delta.path("files").fields();
        while(files.hasNext()){
            var file=files.next();String path=file.getKey();JsonNode val=file.getValue();
            if(!path.matches("[A-Za-z0-9][A-Za-z0-9_.-]*(/[A-Za-z0-9][A-Za-z0-9_.-]*)*")||path.length()>160||
                Arrays.asList(path.split("/")).contains("..")||!val.isTextual()||val.asText().isBlank()||val.asText().length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)throw reject("file");
            if(val.equals(base.path("files").path(path)))continue;
            boolean fileAllowed=scope.whole()||allowed.contains("FILE:"+path);
            if(!fileAllowed)for(var e:oldNodes.entrySet())if(allowed.contains(e.getKey())&&path.equals(e.getValue().path("file").asText()))fileAllowed=true;
            if(!fileAllowed)throw reject("scope");
            nextFiles.set(path,val.deepCopy());changed.add("FILE:"+path);
        }
        if(nextFiles.size()>BpmnProductRuntimeSupport.MAX_FILES)throw reject("capacity");
        ModelResponseProcessor.bindModelFile(next,locks,id->scope.whole()||allowed.contains(id)||seen.contains(id)&&changed.contains(id),changed);
        if(changed.contains("FILE:architecture-model.json"))
            ArchitectureDescriptions.repair(mapper,next,locks,id->scope.whole()||allowed.contains(id)||changed.contains(id),changed);
        try{BpmnArtifactProtection.verify(next,locks);}
        catch(IllegalArgumentException ex){throw ApiError.invalid("bpmn-agent-protected-human-content");}
        String content=next.toString();
        Input.rejectKeyMaterial(content);
        // Kaneo transport splits the complete accepted document into verified parts.
        if(content.length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)
            throw ApiError.invalid("bpmn-agent-assembled-artifact-limit");
        if(changed.isEmpty()&&!"team-review".equals(scope.actor()))throw ApiError.invalid("bpmn-agent-patch-no-change");
        return new Applied(changed.isEmpty()?previous:content,List.copyOf(changed),Workflow.hash(patch));
    }

    // Compare against the signed base only. Validate every requested relation before
    // filtering echoes so an add/drop conflict cannot disappear during normalization.
    private static ObjectNode effectiveDelta(ObjectNode original,ObjectNode set,boolean replaced){
        var clean=set.deepCopy();
        if(clean.has("statement")||clean.has("facts"))throw reject("node-delta");
        if(clean.get("delta") instanceof ObjectNode edits){
            var before=ModelFacts.parse(original.path("kind").asText(),original.path("statement").asText());
            if(before!=null){
                var keys=edits.fieldNames();
                while(keys.hasNext()){
                    String key=keys.next();
                    if(edits.get(key).isTextual()&&edits.get(key).equals(before.get(key))&&!key.equals("source"))keys.remove();
                }
            }
            if(edits.isEmpty())clean.remove("delta");
        }
        var present=new HashSet<String>();
        original.path("links").forEach(ref->present.add(ref.asText()));
        var seen=new HashSet<String>();
        for(String op:List.of("add","drop"))if(set.has(op)){
            if(!set.path(op).isArray()||!original.path("links").isArray())throw reject("node-delta");
            var effective=clean.putArray(op);
            for(var ref:set.path(op)){
                if(!ref.isTextual()||!ref.asText().matches("[A-Z][A-Z0-9_]{2,63}")||
                   ref.equals(original.get("id"))||!seen.add(ref.asText()))throw reject("node-delta");
                if(present.contains(ref.asText())==op.equals("drop"))effective.add(ref);
            }
            if(effective.isEmpty())clean.remove(op);
        }
        if(!replaced&&(clean.isEmpty()||clean.size()==1&&original.path("title").equals(clean.get("title"))))throw reject("node-delta");
        return clean;
    }

    // A strict subset of the original scalar facts can be applied as a delta.
    // Source code, rule tables, unknown keys and mixed representations keep their original validation path.
    private static ObjectNode normalizeSet(ObjectNode original,ObjectNode set){
        if(set.has("statement")||set.has("facts")&&set.has("delta"))return set;
        String column=set.has("facts")?"facts":"delta";
        if(!(set.get(column) instanceof ObjectNode values)||values.isEmpty())return set;
        String kind=original.path("kind").asText();
        // Old clients may echo metadata next to the edited values. Strip only
        // byte-equivalent echoes. A differing file or link set is never inferred.
        var fields=values.deepCopy();
        for(String key:List.of("id","kind","file","links","title"))
            if(fields.has(key)&&fields.get(key).equals(original.get(key)))fields.remove(key);
        if(fields.isEmpty())return set;
        values=fields;
        var prior=ModelFacts.parse(kind,original.path("statement").asText());
        if(prior==null){
            // A legacy statement has no typed base for a partial merge. Accept only a
            // complete, schema-checked scalar replacement and preserve all metadata.
            var schema=ModelFacts.SCHEMA.path(ModelFacts.type(kind));
            var replacement=ModelFacts.canonicalKeys(kind,values);
            if(!schema.isObject()||replacement.size()!=schema.size()||replacement.properties().stream()
                .anyMatch(e->!schema.has(e.getKey())||!e.getValue().isTextual()))return set;
            String source=original.path("statement").asText();
            if(source.startsWith("RULE/1")||source.startsWith(DeveloperTests.PREFIX))return set;
            var normalized=set.deepCopy();
            normalized.remove(column);
            normalized.set("facts",replacement);
            return normalized;
        }
        if(prior.has("spec")||prior.has("source"))return set;
        var canonical=ModelFacts.canonicalKeys(kind,values);
        if(canonical.properties().stream().anyMatch(e->!prior.has(e.getKey())||!e.getValue().isTextual()))return set;
        var normalized=set.deepCopy();
        normalized.remove(column);
        boolean partial=canonical.size()<prior.size()||set.has("add")||set.has("drop");
        normalized.set(partial?"delta":column,canonical);
        return normalized;
    }

    // Both checkpoint inspection and the final transaction use exactly the same node rules.
    private static Set<String> applyNodes(Iterable<JsonNode> operations,Map<String,JsonNode> oldNodes,
            Map<String,JsonNode> nextNodes,Set<String> allowed,BpmnReviewFeedback.Scope scope,
            BpmnArtifactProtection.Locks locks,Set<String> changed){
        Set<String> seen=new HashSet<>();
        for(JsonNode node:operations){
            String id=node.path("id").asText();
            if(node instanceof ObjectNode item&&Set.of("CREATE","UPDATE").contains(item.path("op").asText())){
                boolean create="CREATE".equals(item.path("op").asText());
                if(create==oldNodes.containsKey(id))throw reject(create?"node-exists":"node-missing");
                item.remove("op");
            }
            if(node.has("op")){
                if(!id.matches("[A-Z][A-Z0-9_]{2,63}")||!(oldNodes.get(id) instanceof ObjectNode original)||
                    !scope.whole()&&!allowed.contains(id))throw reject("scope");
                String op=node.path("op").asText();
                if(op.equals("DELETE")){
                    // A directed human whole-document rework only. Never delete on team initiative.
                    if(!scope.whole()||!scope.targets().contains(id)||scope.legacy()||"team-review".equals(scope.actor())||node.size()!=2||
                        !seen.add(id)||locks.nodes().containsKey(id))throw reject("scope");
                    nextNodes.remove(id);changed.add(id);continue;
                }
                String target=node.path("target").asText();
                if(node.size()!=3||!target.matches("[A-Z][A-Z0-9_]{2,63}")||id.equals(target)||
                    !Set.of("LINK","UNLINK").contains(op)||!original.path("links").isArray())throw reject("node-relation");
                var updated=original.deepCopy();
                var links=updated.withArray("links");
                int count=links.size();links.removeIf(v->target.equals(v.asText()));
                boolean removed=count!=links.size();
                if(removed!=op.equals("UNLINK"))throw reject("node-link-state");
                if(!removed)links.add(target);
                node=updated;
            }
            if(node.has("set")){
                var fieldsToSet=node.path("set");
                if(node.size()!=2||!fieldsToSet.isObject()||fieldsToSet.isEmpty()||
                    !oldNodes.containsKey(id))throw reject(oldNodes.containsKey(id)?"node-set":"node-missing");
                var original=(ObjectNode)oldNodes.get(id);
                var updated=original.deepCopy();
                fieldsToSet=normalizeSet(original,(ObjectNode)fieldsToSet);
                if(fieldsToSet.has("delta")||fieldsToSet.has("add")||fieldsToSet.has("drop")){
                    try{
                        var relationEdit=((ObjectNode)fieldsToSet).deepCopy();
                        boolean replaced=false;
                        if(relationEdit.has("facts")&&!relationEdit.has("delta")&&!relationEdit.has("statement")){
                            // Full facts are validated below. Validate links independently.
                            relationEdit.remove("facts");
                            var rendered=ModelFacts.render(original.path("kind").asText(),fieldsToSet.get("facts"));
                            replaced=!rendered.equals(original.path("statement").asText());
                        }
                        var clean=effectiveDelta(original,relationEdit,replaced);
                        GraphExchange.merge(original,updated,clean);
                    }catch(ApiError malformed){throw reject("node-delta");}
                }
                var entries=fieldsToSet.fields();
                while(entries.hasNext()){
                    var entry=entries.next();
                    String key=entry.getKey(),text=entry.getValue().asText("");
                    if(Set.of("delta","add","drop").contains(key))continue;
                    if(key.equals("facts")){
                        if(fieldsToSet.has("statement"))throw reject("field");
                        var typed=original.deepCopy();typed.remove("statement");typed.set("facts",entry.getValue());
                        try{ModelFacts.materialize(typed);}catch(ApiError malformed){throw reject("node-facts");}
                        updated.set("statement",typed.get("statement"));continue;
                    }
                    if(!Set.of("statement","title").contains(key)||!entry.getValue().isTextual()||text.isBlank()||
                        text.codePointCount(0,text.length())>("title".equals(key)?200:BpmnProductRuntimeSupport.ARTIFACT_LIMIT))throw reject("node-value");
                    updated.put(key,text);
                }
                node=updated;
            }
            if(!node.isObject()||!id.matches("[A-Z][A-Z0-9_]{2,63}"))throw reject("node");
            if(!seen.add(id))throw reject("node-duplicate");
            if(!node.path("kind").isTextual()||!node.path("title").isTextual()||
                !node.path("statement").isTextual()||!node.path("links").isArray())throw reject("node-shape");
            JsonNode old=oldNodes.get(id);
            if(old!=null){
                if(!old.path("kind").equals(node.path("kind")))throw reject("kind");
                if(old.equals(node))continue;
                if(!scope.whole()&&!allowed.contains(id))throw reject("scope");
                // Do not permit a partial replacement to drop an existing property.
                var keys=old.fieldNames();while(keys.hasNext())if(!node.has(keys.next()))throw reject("partial");
            }else if(!scope.whole()){
                boolean linked=false;
                for(JsonNode link:node.path("links"))if(allowed.contains(link.asText()))linked=true;
                if(!linked)throw reject("scope");
            }
            nextNodes.put(id,node.deepCopy());changed.add(id);
        }
        return seen;
    }

    static java.util.function.Function<JsonNode,Set<String>> checker(JsonNode base,BpmnReviewFeedback.Scope scope,
            BpmnArtifactProtection.Locks locks,String type){
        return checker(base,scope,locks,type,null);
    }
    static java.util.function.Function<JsonNode,Set<String>> checker(JsonNode base,BpmnReviewFeedback.Scope scope,
            BpmnArtifactProtection.Locks locks,String type,DraftIntegrity integrity){
        var original=nodes(base);
        var allowed=writable(base,scope,type);
        return node->{
            var output=new HashMap<String,JsonNode>();
            var changed=new HashSet<String>();
            applyNodes(List.of(node.deepCopy()),original,output,allowed,scope,locks,changed);
            for(String id:changed)if(locks.nodes().containsKey(id)&&!locks.nodes().get(id).equals(output.get(id)))
                throw ApiError.invalid("bpmn-agent-protected-human-content");
            if(integrity!=null)for(String id:changed)if(output.get(id)!=null)integrity.validate(output.get(id));
            if(changed.isEmpty())return Set.of();
            for(var updated:output.values())for(var link:updated.path("links"))changed.add(link.asText());
            return changed;
        };
    }
}
