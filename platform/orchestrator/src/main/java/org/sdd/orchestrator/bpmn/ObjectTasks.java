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
        "project","skillIds","providedUnitTests","compiledTests","teamPractice","projectCheck","retainedObjects");
    static List<ObjectLedger.Entry> entries(JsonNode source){
        var rows=new ArrayList<ObjectLedger.Entry>();
        for(String key:FIELDS)if(source.has(key)){
            var field=source.get(key);
            String text=field.isTextual()?field.asText():field.toString();
            rows.add(new ObjectLedger.Entry("assignment",1,key,"INPUT",text,Workflow.hash(text),List.of()));
        }
        return rows;
    }
    private static final Set<String> DELIVERY=Set.of("TASK","TEST","TEST_CASE","SCENARIO","CONTRACT_TEST","IMPLEMENTATION","AUTOTEST","REVIEW","DEPLOYMENT","RUNBOOK","ARCH_MODEL","INTERFACE","COMPONENT");
    static void prepare(ObjectNode data,String role,boolean review){prepare(data,role,review,false);}
    static void prepare(ObjectNode data,String role,boolean review,boolean typed){
        var task=data.putObject("objectTask").put("role",role).put("stage",data.path("artifactType").asText())
            .put("goal",data.has("question")?"Ответить на вопрос":review?"Проверить изменения и их связи":
                data.has("previousArtifact")?"Исправить замечания в разрешённых целях":"Создать объекты этапа по заданию")
            .put("lookup","Группируй нужные ID одного этапа в read_object(stage=этап,ids=[...]) до 8 за раз. Для полей задания stage=assignment. Не перечитывай уже полученное. Для поиска find_objects.");
        task.put("constraint","Используй только закреплённые версии. Сохрани решения людей. До правки прочитай ограничения и замечания через assignment.");
        task.put("view",review?"REVIEW":data.has("repairTargets")?"REPAIR":data.has("previousArtifact")?"PATCH":"CREATE");
        task.put("views","FULL — текст дан, BRIEF — карточка со связями, INDEX_ONLY — только адрес. Запроси недостающие данные по stage и ID.");
        var focus=new LinkedHashSet<String>();
        var verify=new HashSet<String>();
        for(var id:data.path("verifyIds"))verify.add(id.asText());
        for(var item:data.path("conversation")){
            if("OWNER_INTEGRATION".equals(item.path("kind").asText()))
                for(var issue:item.path("issues"))if(verify.contains(issue.path("id").asText())){
                    focus.add(issue.path("target").asText());
                    task.withArray("authorChecks").add(issue);
                }
            if("HUMAN_DECISION".equals(item.path("kind").asText()))task.withArray("decisions").add(item);
            for(var id:item.path("changedTargets"))focus.add(id.asText());
        }
        for(var item:data.path("writableTargets"))focus.add(item.asText());
        for(var item:data.path("repairTargets"))if(item.has("target"))focus.add(item.path("target").asText());
        for(var n:data.at("/artifact/nodes"))if(!data.path("retainedObjects").has(n.path("id").asText()))focus.add(n.path("id").asText());
        var linked=new LinkedHashSet<String>();
        for(String key:List.of("artifact","previousArtifact"))
            for(var n:data.path(key).path("nodes"))if(focus.contains(n.path("id").asText()))
                for(var l:n.path("links"))linked.add(l.asText());
        var fields=task.putArray("inputs");
        for(String key:FIELDS)if(data.has(key)){
            fields.add(key);
            if(key.equals("conversation")&&data.get(key).toString().length()<=2200)task.remove(List.of("decisions","authorChecks"));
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
        if(ids.isEmpty())focus.stream().limit(32).forEach(ids::add);
        if(focus.size()>32)task.put("more","Остальные цели перечислены в документе и writableTargets.");
        int room=6000;
        for(var dep:data.path("acceptedDependencies"))if(dep instanceof ObjectNode doc){
            var refs=doc.putArray("objectIds");
            var cards=doc.putArray("cards");
            for(var node:doc.path("nodes")){
                String id=node.path("id").asText();
                refs.add(id);
                if(!linked.contains(id))continue;
                if(ids.size()<32)ids.add(doc.path("stepId").asText()+"/"+id);
                if(!DELIVERY.contains(node.path("kind").asText()))continue;
                var card=((ObjectNode)node).deepCopy();
                if(!card.has("statement")||org.sdd.common.Input.utf8Bytes(card.toString())>room){
                    card.retain("id","kind","title","links","file","role");
                    card.put("projection","BRIEF");
                }else card.put("projection","FULL");
                int cost=org.sdd.common.Input.utf8Bytes(card.toString());
                if(cost<=room){cards.add(card);room-=cost;}
            }
            doc.path("files").fieldNames().forEachRemaining(f->refs.add("FILE:"+f));
            if(!typed&&doc.path("nodes").isArray())doc.withArray("nodes").removeIf(n->DELIVERY.contains(n.path("kind").asText()));
            doc.remove("files");
            if(cards.isEmpty())doc.remove("cards");
            doc.put("projection",cards.isEmpty()?"INDEX_ONLY":"BRIEF");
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
            var hidden=new HashSet<String>();
            var nodes=data.withObject("/artifact").withArray("nodes");
            for(var node:nodes)if(kept.has(node.path("id").asText())&&node.has("file"))hidden.add(node.path("file").asText());
            nodes.removeIf(n->kept.has(n.path("id").asText()));
            for(var node:nodes)hidden.remove(node.path("file").asText());
            if(data.at("/artifact/files") instanceof ObjectNode files)files.remove(hidden);
            if(data.at("/artifact/mcpFiles") instanceof com.fasterxml.jackson.databind.node.ArrayNode files)
                files.removeIf(f->f.asText().startsWith("FILE:")&&hidden.contains(f.asText().substring(5)));
        }
    }
}
