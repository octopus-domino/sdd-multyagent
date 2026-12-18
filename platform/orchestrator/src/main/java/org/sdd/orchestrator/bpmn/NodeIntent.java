package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Compile desired fields against the signed node. No lookup in the mutable draft. */
final class NodeIntent {
    private NodeIntent(){}
    static final String GUIDE="""
        Сервер вычисляет разницу с исходным узлом. Укажи только нужные итоговые поля.
        MODEL/1: {"id":"ID","set":{"facts":{"поле":"значение"},"links":["ID_1","ID_2"]}}.
        G/1: ["~","ID",{"поле":"значение"},{"links":["ID_1","ID_2"]}].
        links вне facts — полный итоговый список, [] снимает все связи. Пропусти links, чтобы сохранить связи.
        Не совмещай links с add/drop. При изменении только файла оставь nodes пустым.
        """;
    static ObjectNode compile(ObjectNode base,ObjectNode input){
        var set=input.deepCopy();
        FactIssue.require(!set.has("statement")||(!set.has("facts")&&!set.has("delta")),"mixedfacts");
        if(set.has("links")){
            FactIssue.require(!set.has("add")&&!set.has("drop"),"mixedlinks");
            var before=links(base,base.get("links"));
            var after=links(base,set.remove("links"));
            for(String id:after)if(!before.contains(id))set.withArray("add").add(id);
            for(String id:before)if(!after.contains(id))set.withArray("drop").add(id);
        }
        if(set.has("title")&&set.get("title").equals(base.get("title")))set.remove("title");
        FactIssue.require(!set.has("facts")||!set.has("delta"),"mixedfacts");
        String column=set.has("facts")?"facts":"delta";
        if(!(set.get(column) instanceof ObjectNode proposed))return set;
        if(proposed.size()==1&&proposed.get("facts") instanceof ObjectNode wrapped)proposed=wrapped;
        String kind=base.path("kind").asText();
        var original=ModelFacts.parse(kind,base.path("statement").asText());

        for(String key:List.of("id","kind","file","links","title"))
            if(proposed.has(key)&&proposed.get(key).equals(base.get(key)))proposed.remove(key);
        if(original==null){
            // A legacy statement has no typed base for a partial merge. Accept only a
            // complete, schema-checked scalar replacement and preserve all metadata.
            var schema=ModelFacts.SCHEMA.path(ModelFacts.type(kind));
            var replacement=ModelFacts.canonicalKeys(kind,proposed);
            if(!schema.isObject()||replacement.size()!=schema.size()||replacement.properties().stream()
                .anyMatch(e->!schema.has(e.getKey())||!e.getValue().isTextual()))return set;
            String source=base.path("statement").asText();
            if(source.startsWith("RULE/1")||source.startsWith(DeveloperTests.PREFIX))return set;
            var normalized=set.deepCopy();
            normalized.remove(column);
            normalized.set("facts",replacement);
            return normalized;
        }
        // A complete replacement may change representation (e.g. scalar to RULE/1).
        // Keep full materialization and its distinct schema checks in that case.
        if(column.equals("facts")&&(proposed.has("rule")&&!original.has("rule")||
            proposed.has("unitTest")&&!original.has("unitTest")||
            (original.has("spec")||original.has("source"))&&proposed.size()>0&&
            proposed.properties().stream().noneMatch(e->original.has(e.getKey()))))return set;
        proposed=ModelFacts.canonicalKeys(kind,proposed);
        var edits=set.objectNode();
        for(var entry:proposed.properties()){
            String key=entry.getKey();
            var value=entry.getValue();
            if(value.equals(original.get(key)))continue;
            if(key.equals("source")&&original.has(key)){
                if(value.isTextual())value=source(original.path(key).asText(),value.asText());
                else if(value.isObject()&&value.size()==2&&value.has("before")&&value.has("after")){
                    var pairs=JsonNodeFactory.instance.arrayNode();
                    pairs.addArray().add(value.get("before")).add(value.get("after"));
                    value=pairs;
                }
            }
            if(key.equals("spec")&&original.has(key)&&value.isObject()&&
                (value.has("fields")||value.has("states"))){
                value=rule(original.path(key),value);
                if(value.isEmpty())continue;
            }
            edits.set(key,value);
        }
        set.remove(column);
        if(!edits.isEmpty())set.set("delta",edits);
        return set;
    }
    private static Set<String> links(JsonNode base,JsonNode list){
        FactIssue.require(list!=null&&list.isArray()&&list.size()<=20,"refs");
        var ids=new LinkedHashSet<String>();
        for(var ref:list)FactIssue.require(ref.isTextual()&&ref.asText().matches("[A-Z][A-Z0-9_]{2,63}")
            &&!ref.equals(base.get("id"))&&ids.add(ref.asText()),"refs");
        return ids;
    }
    // A single replacement with a unique, nonempty anchor. Preserve Unicode boundaries.
    private static ArrayNode source(String old,String next){
        int left=0,right=0,n=Math.min(old.length(),next.length());
        while(left<n&&old.charAt(left)==next.charAt(left))left++;
        while(right<n-left&&old.charAt(old.length()-1-right)==next.charAt(next.length()-1-right))right++;
        for(int margin=1;;margin=Math.min(old.length(),margin*2)){
            if(left>0&&left<old.length()&&Character.isLowSurrogate(old.charAt(left)))left--;
            if(right>0&&Character.isLowSurrogate(old.charAt(old.length()-right)))right--;
            FactIssue.require(left>0||right>0,"sourceedit");
            String anchor=old.substring(left,old.length()-right);
            if(!anchor.isBlank()&&old.indexOf(anchor)==old.lastIndexOf(anchor)){
                var result=JsonNodeFactory.instance.arrayNode();
                result.addArray().add(anchor).add(next.substring(left,next.length()-right));
                return result;
            }
            left=Math.max(0,left-margin);right=Math.max(0,right-margin);
        }
    }
    // Match rule rows on inputs, never position. Changes to domains are not result edits.
    private static ObjectNode rule(JsonNode base,JsonNode desired){
        var shape=((ObjectNode)base).deepCopy();
        var other=((ObjectNode)desired).deepCopy();
        var keys=List.of("rows","examples");
        shape.remove(keys);other.remove(keys);
        FactIssue.require(shape.equals(other),"ruleedit");
        var edits=shape.objectNode();
        for(String key:keys){
            var rows=desired.path(key);
            FactIssue.require(rows.isArray()&&rows.size()==base.path(key).size(),"ruleedit");
            var targets=new HashMap<ArrayNode,JsonNode>();
            for(var row:rows){
                FactIssue.require(row.isArray()&&row.size()>=2,"ruleedit");
                var inputs=((ArrayNode)row).deepCopy();
                var result=inputs.remove(inputs.size()-1);
                FactIssue.require(result.isTextual()&&targets.putIfAbsent(inputs,result)==null,"ruleedit");
            }
            for(var row:base.path(key)){
                var inputs=((ArrayNode)row).deepCopy();
                var previous=inputs.remove(inputs.size()-1);
                var result=targets.remove(inputs);
                FactIssue.require(result!=null,"ruleedit");
                if(!previous.equals(result))edits.withArray(key).add(((ArrayNode)row).deepCopy().add(result));
            }
        }
        return edits;
    }
}
