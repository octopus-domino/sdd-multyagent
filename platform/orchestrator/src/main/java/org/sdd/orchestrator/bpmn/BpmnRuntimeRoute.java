package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.UserTask;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;

/** Presentation only: read the deployed definition and its pinned task contracts, never a hard-coded route. */
public final class BpmnRuntimeRoute {
    private BpmnRuntimeRoute(){}
    public record Step(String id,String name,String kind,String role,String operation,String artifactType,String assignee){}
    public record Edge(String from,String to,String condition){}
    public record View(List<Step> steps,List<Edge> edges){}
    public static View read(BpmnModel model,Map<String,Node> contracts){
        if(model==null||model.getMainProcess()==null)return new View(List.of(),List.of());
        List<Step> steps=new ArrayList<>();List<Edge> edges=new ArrayList<>();
        for(var element:model.getMainProcess().getFlowElements()){
            if(element instanceof SequenceFlow flow){
                String condition=Objects.toString(flow.getName(),"");
                if(condition.isBlank()&&flow.getConditionExpression()!=null&&!flow.getConditionExpression().isBlank())condition="Условный переход";
                var source=model.getMainProcess().getFlowElement(flow.getSourceRef());
                if(source instanceof ExclusiveGateway gateway&&flow.getId().equals(gateway.getDefaultFlow()))condition=condition.isBlank()?"Иначе":condition;
                edges.add(new Edge(flow.getSourceRef(),flow.getTargetRef(),condition));continue;
            }
            if(!(element instanceof FlowNode node))continue;
            Node contract=contracts.get(node.getId());
            String kind=contract==null?(node instanceof EndEvent?"END":"TRANSIT"):contract.kind().name();
            String operation=contract==null?"":contract.operationKey();
            String name=Objects.toString(node.getName(),"");if(name.isBlank())name=operation.isBlank()?node.getId():operation;
            steps.add(new Step(node.getId(),name,kind,contract==null?"":Objects.toString(contract.role(),""),
                operation,contract==null?"":contract.settings().getOrDefault("artifactType",""),
                node instanceof UserTask user?Objects.toString(user.getAssignee(),""):""));
        }
        return new View(List.copyOf(steps),List.copyOf(edges));
    }
}
