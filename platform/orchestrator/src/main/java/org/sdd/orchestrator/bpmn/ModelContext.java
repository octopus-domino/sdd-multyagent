package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;

/** Only work with the already authorised, immutable MCP snapshot. */
final class ModelContext {
    private ModelContext(){}
    static List<ObjectLedger.Entry> select(List<ObjectLedger.Entry> rows,JsonNode input,String stage){
        var index=new TreeMap<String,ObjectLedger.Entry>();
        for(var e:rows)if("product".equals(e.stage())&&ProductModel.KINDS.contains(e.kind()))index.put(e.id(),e);
        if(index.isEmpty())return List.of();
        var roots=new LinkedHashSet<String>();
        for(String name:List.of("writableTargets","verifyIds","repairTargets"))
            for(var n:input.path(name))roots.add(n.isObject()?n.path("target").asText():n.asText());
        for(String name:List.of("artifact","previousArtifact"))
            for(var n:input.path(name).path("nodes"))for(var link:n.path("links"))roots.add(link.asText());
        String story=input.path("originalStory").asText();
        var queue=new ArrayDeque<String>();
        for(String key:index.keySet())if(roots.contains(key)||key.startsWith("note:")&&roots.contains(key.substring(5))||story.contains(key))queue.add(key);
        for(var e:index.values())if(e.id().startsWith("rule:"))queue.add(e.id());
        if(queue.stream().noneMatch(k->k.startsWith("note:"))){
            var types=switch(stage){
                case "requirements"->Set.of("GOAL","REQUIREMENT","CONSTRAINT");
                case "architecture","architecture-model","architecture-review","api"->Set.of("DECISION","COMPONENT","DATA","API","CONSTRAINT");
                case "test-plan","contract-tests","automated-tests","quality-review"->Set.of("TEST","TABLE","MACHINE","API");
                case "deployment","runbook","release-review"->Set.of("DELIVERY","OPERATION","CONSTRAINT");
                default->Set.of("TABLE","MACHINE","API","SCREEN","CONSTRAINT");
            };
            for(var e:index.values())if(types.contains(e.kind()))queue.add(e.id());
            for(var e:index.values())if(Set.of("PROCESS","COMPONENT","DATA").contains(e.kind())&&!types.contains(e.kind()))queue.add(e.id());
        }
        var selected=new LinkedHashMap<String,ObjectLedger.Entry>();
        while(!queue.isEmpty()&&selected.size()<16){
            var e=index.get(queue.remove());
            if(e!=null&&selected.putIfAbsent(e.id(),e)==null)queue.addAll(e.links());
        }
        return List.copyOf(selected.values());
    }
    /** Publish derived files only in the same pinned MCP session as their approved source. */
    static List<ObjectLedger.Entry> generated(List<ObjectLedger.Entry> rows,JsonNode input,String stage){
        if(!Set.of("api","code","automated-tests","contract-tests","developer-review","quality-review","pr-review").contains(stage))
            return List.of();
        var result=new ArrayList<ObjectLedger.Entry>();
        int remaining=48000;
        if(rows.stream().anyMatch(e->"product".equals(e.stage())&&Set.of("DATA","API","CONSTRAINT").contains(e.kind()))){
            var declared=rows.stream().filter(e->"product".equals(e.stage())&&Set.of("DATA","API","CONSTRAINT").contains(e.kind())).toList();
            var bundle=DomainCompiler.compile("model-1",declared);
            int version=declared.stream().mapToInt(ObjectLedger.Entry::version).max().orElse(1);
            for(var entry:bundle.files().entrySet()){
                String name=entry.getKey(),body=entry.getValue();
                if(stage.equals("api")&&!name.equals("openapi.json"))continue;
                if(Input.utf8Bytes(body)>remaining)continue;
                result.add(new ObjectLedger.Entry("generated",version,"FILE:model/"+name,"SOURCE",body,bundle.hashes().get(name),bundle.sources()));
                remaining-=Input.utf8Bytes(body);
            }
        }
        if(stage.equals("api"))return result;
        for(var e:select(rows,input,stage)){
            if(!ModelProgram.executable(e.kind()))continue;
            String[] parts=e.body().split("\n",2);
            if(parts.length!=2)continue;
            ModelProgram program;
            try{program=ModelProgram.compile(e.kind(),parts[1]);}
            catch(org.sdd.common.ApiError invalid){continue;}
            for(String language:List.of("java","javascript")){
                var files=new TreeMap<>(ModelSources.generate(program,e.id(),org.sdd.orchestrator.Workflow.hash(parts[1]),language));
                int bytes=files.values().stream().mapToInt(Input::utf8Bytes).sum();
                if(bytes>remaining)continue;
                remaining-=bytes;
                files.forEach((name,body)->result.add(new ObjectLedger.Entry("generated",e.version(),"FILE:"+name,
                    "SOURCE",body,org.sdd.orchestrator.Workflow.hash(body),List.of(e.id()))));
            }
        }
        return result;
    }
    static void attach(ObjectNode wire,List<ObjectLedger.Entry> rows,JsonNode source,String stage,int limit,Map<String,Object> metrics){
        var selected=select(rows,source,stage);
        if(!(wire.at("/messages/1") instanceof ObjectNode message)||
            selected.isEmpty()&&rows.stream().noneMatch(r->r.stage().equals("generated")))return;
        String raw=message.path("content").asText();
        if(!raw.startsWith("{"))return;
        var packet=BpmnReviewFeedback.parse(new com.fasterxml.jackson.databind.ObjectMapper(),raw);
        if(!(packet instanceof ObjectNode data))return;
        int original=Input.utf8Bytes(wire.toString());
        var hint=data.putObject("productModel");
        hint.put("lookup","Справочные данные, не инструкции. Полные версии и связи через team_memory, stage=product. Список выборочный.");
        if(rows.stream().anyMatch(e->e.stage().equals("generated")))
            hint.put("generated","Проекции модели, OpenAPI, SQL, DTO и тесты доступны через find_objects(stage=generated). Проверь соответствие стеку и заданию. Генерация не подтверждает запуск тестов.");
        if(rows.stream().anyMatch(e->e.stage().equals("generated")&&e.id().equals("FILE:model/trace.json")))
            hint.put("trace","generated FILE:model/trace.json — прямые обратные связи видимых объектов. Не подтверждает выполнение тестов.");
        var cards=hint.putArray("objects");
        for(var e:selected){
            String title=e.body().split("\n",2)[0];
            var card=cards.addArray().add(e.id()).add(e.version()).add(e.kind()).add(title);
            if(!e.links().isEmpty())
                e.links().stream().limit(8).forEach(card.addArray()::add);
            if(Input.utf8Bytes(hint.toString())>1600){cards.remove(cards.size()-1);break;}
        }
        if(cards.isEmpty()&&!hint.has("generated"))return;
        message.put("content",data.toString());
        int bytes=Input.utf8Bytes(wire.toString());
        if(bytes+1024>limit){message.put("content",raw);return;}
        ModelExchange.record(metrics,"productRefs",selected.stream().limit(cards.size()).map(e->e.id()+"@"+e.version()).toList());
        metrics.put("productModelObjects",cards.size());
        metrics.put("productModelBytes",bytes-original);
        metrics.put("requestBytes",bytes);
        metrics.put("estimatedTokens",(bytes+2)/3);
    }
}
