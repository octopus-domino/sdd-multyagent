package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;

/** Codex runs without write approval. Only the server may apply a pinned final response. */
final class ReplyDelivery {
    private ReplyDelivery(){}
    static String clean(String prompt){
        var result=new StringJoiner("\n");
        for(String line:prompt.split("\\n",-1)){
            if(line.startsWith("После stage_objects проверь")||line.startsWith("Для длинного результата сохраняй готовые группы")||
               line.startsWith("Проверенные порции сохраняются в частном черновике.")||
               line.startsWith("Лимит порции 3500 символов JSON с экранированием. Сохраняй несколько порций через stage_objects"))continue;
            result.add(line.replace("Сохраняй несколько порций через stage_objects в этой сессии, пока хватает бюджета. ","")
                .replace("сначала сохрани одну правку через stage_objects. Не дублируй её в ответе.","верни одну правку в ответе."));
        }
        return result.toString();
    }
    static void configure(ObjectNode wire){
        var system=(ObjectNode)wire.at("/messages/0");
        String lines=clean(system.path("content").asText());
        system.put("content",lines+"""
            Запись через ответ. MCP только для чтения. Не описывай инструменты, разрешения и сбои в документе.
            Верни одну порцию с done либо {"batches":[{...},{...}],"done":false,"next":{"goal":"...","ids":["..."]}}.
            До 4 порций по 3500 символов, без done и next внутри, весь ответ до 12000 символов.
            Элементы batches — объекты, без кавычек и обёрток. Большой файл передавай через chunks. Собери несколько порций сразу, если они готовы. Одно поле или файл не повторяй. Продолжи открытый фрагмент первым.
            """);
    }
    // Keep valid siblings available to the independent-group validator on a malformed envelope.
    static boolean unpack(ObjectNode response,int size,java.util.function.Function<String,ObjectNode> parse,List<ObjectNode> frames){
        var list=response.remove("batches");
        if(list==null)return false;
        boolean retired=false;
        if(!list.isArray()||list.isEmpty()||list.size()>4||size>12000||
           response.size()!=(response.has("next")?2:1)||!response.path("done").isBoolean())throw AssemblyFormat.error("batch");
        ApiError rejected=null;
        for(int i=0;i<list.size();i++){
            var item=list.get(i);
            try{
                if(item.isTextual()){
                    try{item=parse.apply(item.textValue());}
                    catch(ApiError malformed){throw AssemblyFormat.error("frame");}
                }
                if(!(item instanceof ObjectNode part)||part.isEmpty())throw AssemblyFormat.error("frame");
                boolean hadPlan=AssemblyFormat.normalize(part);
                retired|=hadPlan;
                if(part.has("batches"))throw AssemblyFormat.error("nested");
                var end=part.remove("done");
                if(end!=null&&(!end.isBoolean()||end.asBoolean()&&(i+1!=list.size()||!response.path("done").asBoolean())))
                    throw AssemblyFormat.error("control");
                // Routing hints are optional. Only the terminal hint may be promoted.
                var next=part.remove("next");
                if(next!=null&&i+1==list.size()&&!response.has("next"))response.set("next",next);
                if(part.isEmpty()&&!hadPlan)throw AssemblyFormat.error("frame");
                // Normal payloads go through BoundedBatches.receive, including large file values.
                frames.add(part);
            }catch(ApiError e){
                if(rejected==null)rejected=AssemblyFormat.located(e,i+1,"batches",i);
            }
        }
        if(rejected!=null)throw rejected;
        return retired;
    }
    // Separate operational diagnostics from product text. Never cut out an arbitrary middle clause.
    static void checkHeader(JsonNode header){
        for(String key:List.of("title","summary")){
            String value=header.path(key).asText().toLowerCase(Locale.ROOT);
            if(value.contains("stage_objects")||value.contains("approval_policy=")||value.contains("sdd_memory_session")
               ||value.contains("memory-mcp-not-connected"))throw FactIssue.error("header");
        }
    }
}
