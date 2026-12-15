package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** A TASK is a piece of work. Its artifact type is the gate that accepts the work, never its identity. */
final class PlanTasks {
    private PlanTasks(){}
    record Item(String id,String title,String statement,String role,String type){}
    static String owner(String type){
        var skill=PracticeCatalog.SKILLS.get(type);
        if(skill==null||!BpmnProductOperations.artifactType(type)||Set.of("implementation-plan","requirements").contains(type))
            throw ApiError.invalid("bpmn-decomposition-task-type");
        return skill.role();
    }
    static List<Item> read(JsonNode plan){
        var nodes=plan.path("nodes");
        if(!"implementation-plan".equals(plan.path("stepId").asText())||!nodes.isArray()||nodes.isEmpty()||nodes.size()>BpmnProductRuntimeSupport.MAX_NODES)
            throw ApiError.invalid("bpmn-decomposition-invalid");
        var items=new ArrayList<Item>();
        var ids=new HashSet<String>();
        for(var node:nodes){
            String id=Input.text(node,"id",64);
            if(!"TASK".equals(node.path("kind").asText())||!id.matches("[A-Z][A-Z0-9_]{2,63}")||!ids.add(id))
                throw ApiError.invalid("bpmn-decomposition-task-id");
            String type=Input.text(node,"artifactType",64),role=Input.text(node,"role",32);
            if(!owner(type).equals(role))throw ApiError.invalid("bpmn-decomposition-task-role");
            items.add(new Item(id,Input.text(node,"title",200),Input.text(node,"statement",BpmnProductRuntimeSupport.ARTIFACT_LIMIT),role,type));
        }
        return List.copyOf(items);
    }
    static UUID operation(UUID batch,String key){
        return UUID.nameUUIDFromBytes((batch+"|"+key).getBytes(StandardCharsets.UTF_8));
    }

    /** The BPMN port is a scalar. For zero or several cards issue a run-scoped internal handle.
     * It must never be passed to a Kaneo endpoint or used as a PR's Kaneo reference. */
    record Stage(String type,String role,String handle,List<String> cards){
        String prReference(String story){return cards.size()==1?cards.getFirst():story;}
        UUID effect(UUID operation,String card){return cards.size()==1?operation:PlanTasks.operation(operation,card);}
        String revision(UUID operation,List<String> revisions){
            if(cards.size()!=revisions.size())throw ApiError.invalid("bpmn-decomposition-revisions");
            if(cards.size()==1)return revisions.getFirst();
            return Workflow.hash(operation+"|"+handle+"|"+String.join("|",revisions));
        }
    }

    /** The input must be the exact sealed output of createMany. Accept old type-keyed receipts unchanged. */
    static Stage select(UUID run,String type,JsonNode refs){
        String role=owner(type);
        if(!refs.isObject()||refs.isEmpty()||refs.size()>BpmnProductRuntimeSupport.MAX_NODES)throw ApiError.invalid("bpmn-decomposition-invalid");
        var cards=new TreeMap<String,String>();
        var ids=new HashSet<String>();
        var rows=refs.fields();
        while(rows.hasNext()){
            var pair=rows.next();var ref=pair.getValue();
            String id=Input.id(ref,"id"),stage=Input.text(ref,"artifactType",64);
            if(!ids.add(id)||!(pair.getKey().equals(stage)||pair.getKey().matches("[A-Z][A-Z0-9_]{2,63}")))
                throw ApiError.invalid("bpmn-decomposition-task-id");
            if(!type.equals(stage))continue;
            if(!role.equals(Input.text(ref,"role",32)))throw ApiError.invalid("bpmn-decomposition-task-role");
            cards.put(pair.getKey(),id);
        }
        String handle=cards.size()==1?cards.firstEntry().getValue():"stage-"+operation(run,type+"|"+cards);
        return new Stage(type,role,handle,List.copyOf(cards.values()));
    }
}
