package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Index only the inputs already authorized for this invocation. Never include transport or credentials. */
final class ObjectTasks {
    private ObjectTasks(){}
    private static final List<String> FIELDS=List.of("originalStory","sharedStory","workOrder","executionEvidence",
        "protectedHumanContent","conversation","reviewRemarks","patchTemplate","writableTargets","repairTargets","definitions",
        "project","skillIds","teamPractice","projectCheck","retainedObjects");
    static List<ObjectLedger.Entry> entries(JsonNode source){
        var rows=new ArrayList<ObjectLedger.Entry>();
        for(String key:FIELDS)if(source.has(key)){
            var field=source.get(key);
            String text=field.isTextual()?field.asText():field.toString();
            rows.add(new ObjectLedger.Entry("assignment",1,key,"INPUT",text,Workflow.hash(text),List.of()));
        }
        return rows;
    }
    static void prepare(ObjectNode data,String role,boolean review){
        var task=data.putObject("objectTask").put("role",role).put("stage",data.path("artifactType").asText())
            .put("goal",data.has("question")?"Ответить на вопрос":review?"Проверить изменения и их связи":
                data.has("previousArtifact")?"Исправить замечания в разрешённых целях":"Создать объекты этапа по заданию")
            .put("lookup","Группируй нужные ID одного этапа в read_object(stage=этап,ids=[...]) до 8 за раз. Для полей задания stage=assignment. Не перечитывай уже полученное. Для поиска find_objects.");
        task.put("constraint","Используй только закреплённые версии. Сохрани решения людей. До правки прочитай ограничения и замечания через assignment.");
        var fields=task.putArray("inputs");
        for(String key:FIELDS)if(data.has(key)){
            fields.add(key);
            if(Set.of("workOrder","originalStory","conversation","executionEvidence").contains(key)&&data.get(key).toString().length()>2200)
                data.put(key,"INDEX_ONLY: assignment/"+key);
        }
        var ids=task.putArray("ids");
        if(data.has("writableTargets")){
            task.put("targets","writableTargets");
            var targets=new HashSet<String>();
            data.path("writableTargets").forEach(n->{targets.add(n.asText());ids.add(n.asText());});
            if(!targets.isEmpty()&&!data.path("wholeDocument").asBoolean()&&data.at("/previousArtifact/nodes").isArray()){
                for(var node:data.at("/previousArtifact/nodes"))if(node instanceof ObjectNode item&&!targets.contains(item.path("id").asText())){
                    item.remove("statement");
                    item.put("projection","INDEX_ONLY");
                }
            }
        }
        for(var n:data.at("/artifact/nodes"))
            if(!data.path("retainedObjects").has(n.path("id").asText())&&ids.size()<32)ids.add(n.path("id").asText());
        for(var dep:data.path("acceptedDependencies"))if(dep instanceof ObjectNode doc){
            var refs=doc.putArray("objectIds");
            for(var node:doc.path("nodes"))refs.add(node.path("id").asText());
            doc.path("files").fieldNames().forEachRemaining(f->refs.add("FILE:"+f));
            if(doc.path("nodes").isArray())doc.withArray("nodes").removeIf(n->Set.of("TASK","TEST","TEST_CASE","SCENARIO","CONTRACT_TEST","IMPLEMENTATION","AUTOTEST","REVIEW","DEPLOYMENT","RUNBOOK","ARCH_MODEL","INTERFACE","COMPONENT").contains(n.path("kind").asText()));
            doc.remove("files");
            doc.put("projection","INDEX_ONLY");
            if(ids.size()<32)for(var ref:refs){
                if(ids.size()>=32)break;
                ids.add(doc.path("stepId").asText()+"/"+ref.asText());
            }
        }
        int i=0;
        for(var item:data.path("knowledgeCandidates")){
            if(item instanceof ObjectNode k){
                k.retain("documentId","revision","title");
                k.put("mcpId","KNOWLEDGE:"+i).put("projection","INDEX_ONLY");
            }
            i++;
        }
        if(ids.isEmpty())ids.add("assignment/originalStory");
        if(data.has("retainedObjects")){
            task.put("goal","Проверить оставшиеся объекты и влияние изменений. Сохранённые заключения действуют в пределах прежних связей.");
            var kept=data.path("retainedObjects");
            kept.fieldNames().forEachRemaining(data.putArray("retainedObjects")::add);
            data.withObject("/artifact").withArray("nodes").removeIf(n->kept.has(n.path("id").asText()));
        }
    }
}
