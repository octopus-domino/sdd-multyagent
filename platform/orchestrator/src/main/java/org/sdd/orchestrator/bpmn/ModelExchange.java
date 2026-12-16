package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Compute only from the authorized dependency closure. Keep raw source available by its original address. */
final class ModelExchange {
    private ModelExchange(){}
    static void record(Map<String,Object> metrics,String key,Collection<String> items){
        if(items.isEmpty())return;
        var seen=new LinkedHashSet<String>();
        if(metrics.get(key) instanceof List<?> prior)prior.forEach(v->seen.add(v.toString()));
        for(String id:items)if(id.length()<=200&&seen.size()<96)seen.add(id);
        if(!seen.isEmpty())metrics.put(key,List.copyOf(seen));
        if(!seen.containsAll(items))metrics.put("refsTruncated",true);
    }
    static void prepare(ObjectNode data,Map<String,Object> metrics,String pin){
        metrics.put("modelPin",pin);
        var focus=new LinkedHashSet<String>();
        for(String field:List.of("artifact","previousArtifact")){
            var array=data.at("/"+field+"/nodes");
            for(var n:array){
                n.path("links").forEach(l->focus.add(l.asText()));
                if(n instanceof ObjectNode item&&item.has("statement")){
                    var projected=ModelFacts.project(n);
                    if(projected.has("facts")){item.remove("statement");item.setAll(projected);}
                }
            }
        }
        var visible=new ArrayList<String>();
        var indexed=new ArrayList<String>();
        int room=6000;
        for(var doc:data.path("acceptedDependencies"))if(doc instanceof ObjectNode dep){
            String stage=dep.path("stepId").asText();
            var objects=new LinkedHashMap<String,JsonNode>();
            for(String group:List.of("cards","nodes"))for(var n:dep.path(group))
                if(n.isObject())objects.put(n.path("id").asText(),n);
            var ids=new LinkedHashSet<String>();
            dep.path("objectIds").forEach(n->ids.add(n.asText()));
            ids.addAll(objects.keySet());
            dep.remove(List.of("nodes","cards","objectIds"));
            var index=dep.putArray("objectIds");
            var facts=dep.putArray("objects");
            for(String id:ids){
                var node=objects.get(id);
                String address=stage+"/"+id;
                if(node!=null&&node.has("statement")&&(focus.isEmpty()||focus.contains(id)||
                        Set.of("REQUIREMENT","ADR","CONSTRAINT","CRITERION","DECISION","SECURITY").contains(node.path("kind").asText()))){
                    var card=ModelFacts.project(node);
                    card.remove("projection");
                    int size=Input.utf8Bytes(card.toString());
                    boolean mandatory=Set.of("CRITERION","REQUIREMENT","CONSTRAINT","ADR","DECISION","SECURITY").contains(card.path("kind").asText());
                    if(!card.has("facts")&&mandatory)card.put("legacy",true);
                    if((card.has("facts")||mandatory)&&size<=room){
                        facts.add(card);room-=size;visible.add(address);continue;
                    }
                }
                index.add(id);indexed.add(address);
            }
            if(facts.isEmpty())dep.remove("objects");
            dep.put("projection",facts.isEmpty()?"INDEX_ONLY":"MODEL/1");
        }
        data.withObject("/objectTask").put("model","MODEL/1 · objects и facts — данные модели. objectIds — адреса, подробности и исходные ограничения через read_object по stepId и id, формальные объекты через read_object(stage=model,id=этап/ID). Не считай индекс полным текстом.");
        record(metrics,"inlineRefs",visible);record(metrics,"indexRefs",indexed);
        metrics.put("indexedNodes",indexed.size()+data.path("retainedObjects").size());
    }
    static List<ObjectLedger.Entry> canonical(List<ObjectLedger.Entry> source,JsonNode input){
        var rows=new ArrayList<ObjectLedger.Entry>();
        for(var e:source){
            if(!BpmnProductOperations.artifactType(e.stage())||e.id().startsWith("FILE:")||!e.body().startsWith("{"))continue;
            var n=BpmnReviewFeedback.parse(JSON,e.body());
            if(!n.has("kind")||!n.has("statement"))continue;
            var obj=ModelFacts.project(n);
            if(!obj.has("facts"))obj.put("legacy",true);
            // Only accepted requirement dependencies can supply executable rules.
            if(e.stage().equals("requirements")&&obj.at("/facts/rule").isTextual()){
                for(var doc:input.path("acceptedDependencies"))if("requirements".equals(doc.path("stepId").asText()))
                    for(var item:doc.path("nodes"))if(n.equals(item)){
                        String spec=TeamObjectMemory.canonical(obj.at("/facts/spec"));
                        String rule=n.path("title").asText().replace('\n',' ').replace('\r',' ')+"\n"+spec;
                        rows.add(new ObjectLedger.Entry("product",e.version(),"rule:"+e.id(),obj.at("/facts/rule").asText(),rule,Workflow.hash(rule),e.links()));
                    }
            }
            String body=TeamObjectMemory.canonical(obj);
            rows.add(new ObjectLedger.Entry("model",e.version(),e.stage()+"/"+e.id(),e.kind(),body,Workflow.hash(body),e.links()));
        }
        return rows;
    }
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();
}
