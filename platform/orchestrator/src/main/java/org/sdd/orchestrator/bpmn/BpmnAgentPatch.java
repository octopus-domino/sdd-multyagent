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
    private static ApiError invalid(){return ApiError.invalid("bpmn-agent-patch-invalid");}
    private static Map<String,JsonNode> nodes(JsonNode doc){
        Map<String,JsonNode> result=new LinkedHashMap<>();
        if(!doc.path("nodes").isArray()||doc.path("nodes").size()>30)throw invalid();
        for(JsonNode node:doc.path("nodes")){
            String id=node.path("id").asText();
            if(!node.isObject()||!id.matches("[A-Z][A-Z0-9_]{2,63}")||result.putIfAbsent(id,node)!=null)throw invalid();
        }
        return result;
    }
    public static String instruction(){
        return """
            ВАЖНО: это доработка существующей редакции. Последняя инструкция определяет транспортный формат ответа вместо полного JSON из паспорта.
            Не возвращай весь документ. Верни один компактный JSON:
            {"schemaVersion":"sdd-artifact-patch-1","baseSha256":"<patchBaseSha256 из входных данных>","fields":{},"nodes":[],"files":{}}
            fields: только изменённые title/summary/apiChange, если разрешено областью замечаний.
            nodes: только полные объекты добавляемых или изменяемых пунктов с исходными ID и kind; сохраняй неизвестные для тебя поля существующего пункта.
            files: только изменённые или новые файлы, каждый целиком, не удаляй файлы. Сохрани корректность ссылок.
            Для адресного замечания изменяй только указанные пункты, связанные с ними критерии приёмки/ссылки, либо указанные файлы.
            Не затрагивай пункты, защищённые человеком. Для DOCUMENT исправляй только необходимое по замечаниям.
            Исходная User Story и принятые зависимости обязательны. Все неуказанные поля, узлы и файлы сервер сохранит автоматически.
            Не повторяй неизменённое содержимое. Не выдавай полную редакцию; не обрезай JSON. Максимум 6000 символов PATCH, цель до 4500.
            """;
    }
    public static Applied apply(ObjectMapper mapper,String previous,String patch,BpmnReviewFeedback.Scope scope,
                                BpmnArtifactProtection.Locks locks,String type){
        if(patch.length()>6000||!Workflow.hash(previous).equals(scope.baseSha256()))throw invalid();
        var base=BpmnReviewFeedback.parse(mapper,previous);
        var delta=BpmnReviewFeedback.parse(mapper,patch);
        if(!"1.0".equals(base.path("schemaVersion").asText())||!type.equals(base.path("stepId").asText())||
            delta.size()!=5||!VERSION.equals(delta.path("schemaVersion").asText())||
            !scope.baseSha256().equals(delta.path("baseSha256").asText())||
            !delta.path("fields").isObject()||!delta.path("nodes").isArray()||!delta.path("files").isObject()||
            !base.path("files").isObject())throw invalid();
        var next=(ObjectNode)base.deepCopy();
        var oldNodes=nodes(base);var nextNodes=nodes(next);
        var allowed=new HashSet<>(scope.targets());
        // A requirement and its acceptance criteria are treated as one traceable unit.
        // For all other object types the directly addressed nodes/files are the only writable targets.
        if("requirements".equals(type)){
            for(var e:oldNodes.entrySet())if("CRITERION".equals(e.getValue().path("kind").asText())){
                for(JsonNode link:e.getValue().path("links"))if(allowed.contains(link.asText()))allowed.add(e.getKey());
            }
        }
        Set<String> changed=new TreeSet<>();
        var fields=delta.path("fields").fields();
        while(fields.hasNext()){
            var field=fields.next();String key=field.getKey();JsonNode val=field.getValue();
            if(!Set.of("title","summary","apiChange").contains(key)||!val.isTextual()||
                (!scope.whole()&&!val.equals(base.path(key))))throw invalid();
            if(!val.equals(base.path(key))){next.set(key,val.deepCopy());changed.add("DOCUMENT:"+key);}
        }
        Set<String> seen=new HashSet<>();
        for(JsonNode node:delta.path("nodes")){
            String id=node.path("id").asText();
            if(!node.isObject()||!id.matches("[A-Z][A-Z0-9_]{2,63}")||!seen.add(id)||
                !node.path("kind").isTextual()||!node.path("title").isTextual()||
                !node.path("statement").isTextual()||!node.path("links").isArray())throw invalid();
            JsonNode old=oldNodes.get(id);
            if(old!=null){
                if(!old.path("kind").equals(node.path("kind")))throw invalid();
                if(old.equals(node))continue;
                if(!scope.whole()&&!allowed.contains(id))throw invalid();
                // Do not permit a partial replacement to drop an existing property.
                var keys=old.fieldNames();while(keys.hasNext())if(!node.has(keys.next()))throw invalid();
            }else if(!scope.whole()){
                boolean linked=false;
                for(JsonNode link:node.path("links"))if(allowed.contains(link.asText()))linked=true;
                if(!linked)throw invalid();
            }
            nextNodes.put(id,node.deepCopy());changed.add(id);
        }
        if(nextNodes.size()>30)throw invalid();
        var array=next.putArray("nodes");nextNodes.values().forEach(array::add);
        var nextFiles=(ObjectNode)next.path("files");
        var files=delta.path("files").fields();
        while(files.hasNext()){
            var file=files.next();String path=file.getKey();JsonNode val=file.getValue();
            if(!path.matches("[A-Za-z0-9][A-Za-z0-9_.-]*(/[A-Za-z0-9][A-Za-z0-9_.-]*)*")||path.length()>160||
                Arrays.asList(path.split("/")).contains("..")||!val.isTextual()||val.asText().isBlank()||val.asText().length()>12000)throw invalid();
            if(val.equals(base.path("files").path(path)))continue;
            boolean fileAllowed=scope.whole()||allowed.contains("FILE:"+path);
            if(!fileAllowed)for(var e:oldNodes.entrySet())if(allowed.contains(e.getKey())&&path.equals(e.getValue().path("file").asText()))fileAllowed=true;
            if(!fileAllowed)throw invalid();
            nextFiles.set(path,val.deepCopy());changed.add("FILE:"+path);
        }
        if(nextFiles.size()>12)throw invalid();
        try{BpmnArtifactProtection.verify(next,locks);}
        catch(IllegalArgumentException ex){throw ApiError.invalid("bpmn-agent-protected-human-content");}
        String content=next.toString();
        Input.rejectKeyMaterial(content);
        // Current product publication has a 10k escaped Kaneo comment limit. Fail before any write.
        if(content.length()>8000||content.replace("\\","\\\\").replace("@","\\u0040").length()>9200)
            throw ApiError.invalid("bpmn-agent-assembled-artifact-limit");
        if(changed.isEmpty()&&!"team-review".equals(scope.actor()))throw ApiError.invalid("bpmn-agent-patch-no-change");
        return new Applied(changed.isEmpty()?previous:content,List.copyOf(changed),Workflow.hash(patch));
    }
}
