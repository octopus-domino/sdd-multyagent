package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.UserTask;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;

/** Read the deployed definition and its pinned task contracts, never a hard-coded route. */
public final class BpmnRuntimeRoute {
    private BpmnRuntimeRoute(){}
    public record Step(String id,String name,String kind,String role,String operation,String artifactType,String assignee,String collectivePolicy,boolean externalApproval){
        public Step(String id,String name,String kind,String role,String operation,String artifactType,String assignee,String collectivePolicy){
            this(id,name,kind,role,operation,artifactType,assignee,collectivePolicy,false);
        }
        public Step(String id,String name,String kind,String role,String operation,String artifactType,String assignee){this(id,name,kind,role,operation,artifactType,assignee,"");}
    }
    public record Edge(String from,String to,String condition){}
    public record View(List<Step> steps,List<Edge> edges,Map<String,Map<String,String>> handoffTargets){
        public View(List<Step> steps,List<Edge> edges){this(steps,edges,Map.of());}
        View withTargets(List<BpmnProcessRuntime.Work> history,Map<String,Node> contracts){
            var targets=new LinkedHashMap<>(StageHandoff.targets(steps,edges,history));
            for(Node node:contracts.values()){
                if(!"stage.register".equals(node.operationKey())||!node.settings().containsKey("destinations"))continue;
                String source=node.settings().get("artifactType");
                var filtered=new LinkedHashMap<>(targets.getOrDefault(source,Map.of()));
                filtered.keySet().retainAll(Set.of(node.settings().get("destinations").split(",",-1)));
                targets.put(source,Collections.unmodifiableMap(filtered));
            }
            return new View(steps,edges,Collections.unmodifiableMap(targets));
        }
    }
    public static View read(BpmnModel model,Map<String,Node> contracts){
        if(model==null||model.getMainProcess()==null)return new View(List.of(),List.of());
        List<Step> steps=new ArrayList<>();List<Edge> edges=new ArrayList<>();
        for(var element:model.getMainProcess().getFlowElements()){
            if(element instanceof SequenceFlow flow){
                String condition=Objects.toString(flow.getName(),"");
                if(condition.isBlank()&&flow.getConditionExpression()!=null&&!flow.getConditionExpression().isBlank())condition=conditionLabel(flow.getConditionExpression());
                var source=model.getMainProcess().getFlowElement(flow.getSourceRef());
                if(source instanceof ExclusiveGateway gateway&&flow.getId().equals(gateway.getDefaultFlow()))condition=condition.isBlank()?"Иначе":condition;
                edges.add(new Edge(flow.getSourceRef(),flow.getTargetRef(),condition));continue;
            }
            if(!(element instanceof FlowNode node))continue;
            Node contract=contracts.get(node.getId());
            String kind=contract==null?(node instanceof EndEvent?"END":node instanceof StartEvent?"START":"TRANSIT"):contract.kind().name();
            String operation=contract==null?"":contract.operationKey();
            String name=Objects.toString(node.getName(),"");if(name.isBlank())name=operation.isBlank()?node.getId():operation;
            steps.add(new Step(node.getId(),name,kind,contract==null?"":Objects.toString(contract.role(),""),
                operation,contract==null?"":contract.settings().getOrDefault("artifactType",""),
                node instanceof UserTask user?Objects.toString(user.getAssignee(),""):"",contract==null?"":BpmnCollectiveReview.policyOf(contract),RunHumanActions.external(contract)));
        }
        // Breadth-first order from the deployed start; all branches remain visible.
        Map<String,Step> byId=new LinkedHashMap<>();steps.forEach(s->byId.put(s.id(),s));
        ArrayDeque<String> queue=new ArrayDeque<>();steps.stream().filter(s->"START".equals(s.kind())).forEach(s->queue.add(s.id()));
        Set<String> visited=new HashSet<>();List<Step> ordered=new ArrayList<>();
        while(!queue.isEmpty()){
            String id=queue.removeFirst();if(!visited.add(id)||!byId.containsKey(id))continue;
            ordered.add(byId.get(id));for(Edge edge:edges)if(id.equals(edge.from()))queue.addLast(edge.to());
        }
        for(Step step:steps)if(!visited.contains(step.id()))ordered.add(step);
        return new View(List.copyOf(ordered),List.copyOf(edges));
    }
    static String conditionLabel(String expression){
        var match=java.util.regex.Pattern.compile("(==|!=)\\s*'([A-Z][A-Z0-9_]{0,39})'").matcher(expression);
        if(!match.find())return "Условный переход";
        String value=switch(match.group(2)){
            case "APPROVE"->"Согласовано";
            case "REWORK"->"На доработку";
            case "REJECT"->"Отклонено";
            case "PASS"->"Проверка успешна";
            case "FAIL"->"Проверка не пройдена";
            case "READY"->"Готовность подтверждена";
            default->match.group(2);
        };
        return "!=".equals(match.group(1))?"Не: "+value:value;
    }
}
