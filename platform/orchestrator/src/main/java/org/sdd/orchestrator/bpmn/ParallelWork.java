package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.w3c.dom.Element;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Kind;
import org.sdd.orchestrator.bpmn.BpmnDataflowAdmission.Problem;

/** A single-entry/single-exit AND region. No hidden effects, conditional arrivals or multi-token loops. */
final class ParallelWork {
    static final int WIDTH=4;
    private static final Set<String> SERVICES=Set.of("kaneo.story.read","knowledge.pin",
        "kaneo.task.pick","stage.receive","artifact.validate");
    private ParallelWork(){}

    static boolean independent(List<Node> nodes){
        if(nodes.size()<2||nodes.size()>WIDTH)return false;
        var writes=new HashSet<String>();
        var owners=new HashSet<String>();
        var ids=new HashSet<String>();
        for(var n:nodes){
            if(n==null||n.kind()!=Kind.SERVICE||!SERVICES.contains(n.operationKey())||
                !ids.add(n.activityId())||n.outputs().isEmpty())return false;
            String group=switch(n.operationKey()){
                case "kaneo.story.read","knowledge.pin"->n.operationKey();
                default->n.settings().getOrDefault("artifactType","");
            };
            if(group.isBlank()||!owners.add(group))return false;
            for(var key:n.outputs().values())if(!writes.add(key))return false;
        }
        return nodes.stream().noneMatch(n->n.inputs().values().stream().anyMatch(writes::contains));
    }

    static List<Problem> check(Map<String,Element> activities,Map<String,List<String>> incoming,
                               List<Element> flows,Map<String,Node> nodes,Set<String> joins){
        var gateways=new TreeSet<String>();
        activities.forEach((id,e)->{if("parallelGateway".equals(e.getLocalName()))gateways.add(id);});
        if(gateways.isEmpty())return List.of();
        var out=new HashMap<String,List<String>>();
        for(var edge:flows)out.computeIfAbsent(edge.getAttribute("sourceRef"),k->new ArrayList<>()).add(edge.getAttribute("targetRef"));
        for(String split:gateways){
            var branches=out.getOrDefault(split,List.of());
            if(branches.size()==1)continue;
            var problem=List.of(new Problem(split,"Для параллельного блока нужны 2–4 независимые сервисные задачи с общим AND-объединением и разными выходами"));
            if(incoming.getOrDefault(split,List.of()).size()!=1||!independent(branches.stream().map(nodes::get).toList()))return problem;
            String join=null;
            for(String id:branches){
                var after=out.getOrDefault(id,List.of());
                if(!List.of(split).equals(incoming.get(id))||after.size()!=1)return problem;
                if(join==null)join=after.getFirst();
                if(!join.equals(after.getFirst()))return problem;
            }
            if(!gateways.contains(join)||!joins.add(join)||out.getOrDefault(join,List.of()).size()!=1||
                incoming.get(join).size()!=branches.size()||!incoming.get(join).containsAll(branches))return problem;
        }
        for(String id:gateways)if(!joins.contains(id)&&out.getOrDefault(id,List.of()).size()<2)
            return List.of(new Problem(id,"Нет парного параллельного разветвления"));
        return List.of();
    }
}
