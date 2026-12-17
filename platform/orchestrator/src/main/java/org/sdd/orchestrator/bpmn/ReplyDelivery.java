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
            Собери несколько порций сразу, если они готовы. Одно поле или файл не повторяй. Продолжи открытый фрагмент первым.
            """);
    }
    static List<ObjectNode> unpack(ObjectNode response,int size){
        var list=response.remove("batches");
        if(list==null)return List.of();
        if(!list.isArray()||list.isEmpty()||list.size()>4||size>12000||
           response.size()!=(response.has("next")?2:1)||!response.path("done").isBoolean())throw invalid();
        List<ObjectNode> batches=new ArrayList<>();
        for(var item:list){
            if(!(item instanceof ObjectNode part)||part.isEmpty()||part.toString().length()>BoundedBatches.LIMIT||
                part.has("done")||part.has("next")||part.has("batches"))throw invalid();
            batches.add(part);
        }
        return batches;
    }
    private static ApiError invalid(){return ApiError.invalid("bpmn-assembly-object-format");}
    // Separate operational diagnostics from product text. Never cut out an arbitrary middle clause.
    static void checkHeader(JsonNode header){
        for(String key:List.of("title","summary")){
            String value=header.path(key).asText().toLowerCase(Locale.ROOT);
            if(value.contains("stage_objects")||value.contains("approval_policy=")||value.contains("sdd_memory_session")
               ||value.contains("memory-mcp-not-connected"))throw ApiError.invalid("bpmn-assembly-object-facts");
        }
    }
}
