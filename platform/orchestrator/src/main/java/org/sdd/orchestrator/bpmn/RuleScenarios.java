package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Compile approved independent examples, never infer an oracle from production code. */
final class RuleScenarios {
    private RuleScenarios(){}
    static List<ObjectNode> build(ObjectMapper json,JsonNode deps){
        return build(json,deps,false);
    }
    static List<ObjectNode> exhaustive(ObjectMapper json,JsonNode deps){
        var rows=build(json,deps,true);
        return rows.isEmpty()?build(json,deps):rows;
    }
    private static List<ObjectNode> build(ObjectMapper json,JsonNode deps,boolean exhaustive){
        var rows=new TreeMap<String,ObjectNode>();
        var ids=new HashSet<String>();
        int size=0;
        for(var doc:deps)for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            if(!ids.add(id)||!id.matches("[A-Z][A-Z0-9_]{2,63}"))return List.of();
            if(!"requirements".equals(doc.path("stepId").asText())||!"CRITERION".equals(n.path("kind").asText()))continue;
            var facts=ModelFacts.parse("CRITERION",n.path("statement").asText());
            if(facts==null||!facts.has("rule"))continue;
            try{
                var program=ModelProgram.compile(facts.path("rule").asText(),TeamObjectMemory.canonical(facts.path("spec")));
                for(var example:exhaustive?program.rows():program.examples()){
                    String input=json.valueToTree(example.input()).toString();
                    String key="SCN_UNIT_"+Workflow.hash(id+"|"+input).substring(0,20).toUpperCase(Locale.ROOT);
                    var node=json.createObjectNode().put("id",key).put("kind","SCENARIO")
                        .put("title","Пример "+id+" · "+key.substring(9,17));
                    var test=json.createObjectNode().put("given","JUnit 5 · "+json.valueToTree(program.fields())+" = "+input)
                        .put("when","Применить правило "+id).put("then","Ожидается "+json.valueToTree(example.output()));
                    node.put("statement",ModelFacts.render("SCENARIO",test)).putArray("links").add(id);
                    size+=node.toString().length();
                    if(rows.putIfAbsent(key,node)!=null||rows.size()>BpmnProductRuntimeSupport.MAX_NODES/2||
                       size>BpmnProductRuntimeSupport.ARTIFACT_LIMIT/2)return List.of();
                }
            }catch(ApiError unsupported){return List.of();}
        }
        if(!Collections.disjoint(ids,rows.keySet()))return List.of();
        return List.copyOf(rows.values());
    }
}
