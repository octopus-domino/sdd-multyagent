package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Private, repeatable import. No writes until binding, hashes, model pin and imported content have been checked. */
final class DraftMigration {
    private DraftMigration(){}
    private static void require(boolean valid){
        if(!valid)throw ApiError.invalid("bpmn-assembly-active");
    }

    static ObjectNode parts(ObjectMapper mapper,JsonNode cache,ObjectNode draft){
        require(draft.path("nodes").isArray()&&draft.path("files").isObject());
        var state=mapper.createObjectNode();
        state.put("importedFrom","parts-1");
        if(draft.has("fields"))state.set("meta",draft.get("fields"));
        for(String group:List.of("nodes","resolutions")){
            require(!draft.has(group)||draft.path(group).isArray());
            for(var row:draft.path(group)){
                String id=row.path("id").asText("");
                require(!id.isBlank()&&!state.path(group).has(id)&&!state.path("nodeTasks").has(id));
                if(group.equals("nodes")&&row.path("statement").has("$part"))
                    state.withObject("/nodeTasks").set(id,row);
                else state.withObject("/"+group).set(id,row);
            }
        }
        draft.path("files").fields().forEachRemaining(e->{
            String path=ObjectWorkspace.file(e.getKey());
            if(e.getValue().has("$part"))state.withObject("/fileTasks").set(path,e.getValue().get("$part"));
            else{
                require(e.getValue().isTextual());
                state.withObject("/files").set(path,e.getValue());
            }
        });
        if(cache.has("partial")){
            String raw=cache.path("partial").asText();
            require(Workflow.hash(raw).equals(cache.path("partialHash").asText()));
            var partial=BpmnReviewFeedback.parse(mapper,raw);
            String key=partial.path("key").asText();
            require(key.startsWith("FILE:")&&state.path("fileTasks").has(key.substring(5))
                &&partial.path("text").isTextual()&&partial.path("page").asInt()>0);
            String name=key.substring(5);
            // A JSON prefix may end in the middle of a literal. It is never a complete JSON document.
            state.withObject(name.endsWith(".json")?"/fragments":"/open").set(name,partial.get("text"));
        }
        return state;
    }

    static void normalize(ObjectMapper mapper,ObjectNode state,JsonNode base,ReworkReview review){
        for(String key:List.of("files","open")){
            if(!(state.get(key) instanceof ObjectNode files))continue;
            for(String path:files.properties().stream().map(Map.Entry::getKey).toList()){
                if(!base.has(path)||review.rewrites.contains(path))continue;
                ObjectWorkspace.file(path);
                require(base.path(path).isTextual()&&!state.path("textEdits").has(path)
                    &&!state.path("replacements").has(path)&&!state.path("fragments").has(path));
                var value=files.remove(path);
                String source=base.path(path).asText();
                if(key.equals("files")&&value.isTextual()){
                    if(source.equals(value.asText()))continue;
                    if(path.endsWith(".json")?convertJson(mapper,state,path,source,value.asText())
                        :convert(state,path,source,value.asText()))continue;
                }
                // sections have no final marker. Never infer deletion of omitted keys or the end of a prefix.
                state.withObject("/fragments").set(path,value);
            }
        }
        if(state.has("fragments")||state.has("converted")||state.has("importedFrom")){
            if(!state.has("importedFrom")){
                state.put("importedFrom",ObjectWorkspace.VERSION);
                state.remove(List.of("next","completionPending"));
            }
            state.put("partialDelta",true);
        }
        // Old writers could checkpoint unfinished response templates. Keep them out of the accepted set.
        if(state.get("resolutions") instanceof ObjectNode replies){
            for(var id:replies.properties().stream().map(Map.Entry::getKey).toList()){
                try{review.validate(replies.get(id));}
                catch(ApiError incomplete){
                    state.withObject("/priorReplies").set(id,replies.remove(id));
                    if(!state.has("importedFrom"))state.put("importedFrom",ObjectWorkspace.VERSION);
                }
            }
        }
        Input.rejectKeyMaterial(state.toString());
    }

    // A completed parts-1 JSON value can be projected only if no root member disappears or appears.
    private static boolean convertJson(ObjectMapper mapper,ObjectNode state,String path,String old,String next){
        try{
            var precise=mapper.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            var before=BpmnReviewFeedback.parse(precise,old);
            var after=BpmnReviewFeedback.parse(precise,next);
            if(before.size()!=after.size())return false;
            var changes=new LinkedHashMap<String,JsonNode>();
            for(var field:((ObjectNode)after).properties()){
                String key=field.getKey();
                if(!before.has(key))return false;
                String pointer="/"+key.replace("~","~0").replace("/","~1");
                if(pointer.length()>512)return false;
                if(!before.get(key).equals(field.getValue()))changes.put(pointer,field.getValue());
            }
            if(changes.isEmpty())return true;
            String rendered=TechnicalRepair.splice(mapper,old,changes,mapper.createObjectNode());
            if(!after.equals(BpmnReviewFeedback.parse(precise,rendered)))return false;
            state.withObject("/replacements").set(path,mapper.valueToTree(changes));
            state.withObject("/converted").put(path,Workflow.hash(rendered));
            return true;
        }catch(ApiError malformed){return false;}
    }

    // Server-only offsets refer to the exact hashed source. Never accept offsets from the model.
    private static boolean convert(ObjectNode state,String path,String old,String next){
        int left=0,right=0,limit=Math.min(old.length(),next.length());
        while(left<limit&&old.charAt(left)==next.charAt(left))left++;
        if(left>0&&Character.isHighSurrogate(old.charAt(left-1)))left--;
        while(right<limit-left&&old.charAt(old.length()-1-right)==next.charAt(next.length()-1-right))right++;
        if(right>0&&Character.isLowSurrogate(old.charAt(old.length()-right)))right--;
        if(left+right==0||next.isBlank())return false;
        var edits=state.withObject("/textEdits").putObject(path);
        edits.putObject(Integer.toString(left)).put("file",path).put("before",old.substring(left,old.length()-right))
            .put("after",next.substring(left,next.length()-right));
        state.withObject("/converted").put(path,Workflow.hash(next));
        return true;
    }

    static List<String> missing(ObjectNode state){
        var result=new LinkedHashSet<String>();
        state.path("nodeTasks").fieldNames().forEachRemaining(id->{
            if(!state.path("nodes").has(id))result.add(id);
        });
        for(String group:List.of("fragments","fileTasks"))state.path(group).fieldNames().forEachRemaining(path->{
            if(!state.path("files").has(path)&&!state.path("textEdits").has(path)
                &&!state.path("replacements").has(path)&&!state.path("kept").has(path))result.add("FILE:"+path);
        });
        return List.copyOf(result);
    }

    static void keep(ObjectNode state,JsonNode base,JsonNode rows){
        if(!rows.isArray())throw ApiError.invalid("bpmn-agent-patch-recovery");
        for(var row:rows){
            String path=row.path("file").asText(""),reason=row.path("reason").asText("").strip();
            if(row.size()!=2||!base.has(path)||!row.path("reason").isTextual()||reason.isBlank()||reason.length()>240
                ||!missing(state).contains("FILE:"+path))throw ApiError.invalid("bpmn-agent-patch-recovery");
            state.withObject("/kept").put(path,reason);
        }
    }

    static void describe(ObjectNode data,ObjectNode state,boolean mcp){
        if(!state.has("importedFrom"))return;
        var recovery=data.putObject("recoveredDraft");
        for(String field:List.of("nodeTasks","fileTasks","converted","kept","priorReplies"))if(state.has(field))recovery.set(field,state.get(field));
        var fragments=recovery.putObject("fragments");
        state.path("fragments").fields().forEachRemaining(e->{
            if(!mcp)fragments.set(e.getKey(),e.getValue());
            else fragments.put(e.getKey(),"draft/FRAGMENT:"+e.getKey());
        });
        var pending=recovery.putArray("pending");
        missing(state).forEach(pending::add);
    }

    static final String RULES="""

        recoveredDraft содержит данные старой попытки. converted уже применены сервером, не повторяй их.
        priorReplies — незавершённые ответы, перепроверь их по текущим ID. Выполни pending. nodeTasks — заготовки узлов, замени $part готовым текстом и передай узел с тем же id.
        fileTasks — задания на файлы. fragments — незавершённые материалы, в MCP читай read_object(stage=draft,id=FRAGMENT:путь).
        Не продолжай полную перезапись существующего файла. Возьми полезные правки из фрагмента, сохрани остальное исходное содержимое.
        Для существующего файла передай textEdits или replacements относительно исходной редакции.
        Для JSON допускается {"file":"a.json","pointer":"/x","fromDraft":true} в replacements, если значение готово в старом разделе.
        Если правка файла из pending не нужна, объясни в keepOriginal:[{"file":"путь","reason":"причина"}].
        Для нового файла заверши сборку. Не используй keepOriginal для новых файлов.
        """;
}
