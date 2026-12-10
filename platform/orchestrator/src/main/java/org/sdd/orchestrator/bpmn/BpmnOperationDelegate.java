package org.sdd.orchestrator.bpmn;

import java.util.LinkedHashMap;
import java.util.Map;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/**
 * Synchronous isolated execution seam. No Spring bean or production endpoint yet.
 * Real network/LLM operations require durable async execution and reconciliation.
 */
public final class BpmnOperationDelegate implements JavaDelegate {
    private final Map<String,Node> nodes;
    private final Provider provider;
    public BpmnOperationDelegate(Map<String,Node> nodes,Provider provider) {
        this.nodes=Map.copyOf(nodes);this.provider=provider;
    }
    @Override public void execute(DelegateExecution execution) {
        Node node=nodes.get(execution.getCurrentActivityId());
        if(node==null||node.kind()==Kind.HUMAN)throw new IllegalStateException("unknown operation");
        Map<String,Object> inputs=new LinkedHashMap<>();
        node.inputs().forEach((port,variable)->{
            Object value=execution.getVariable(variable);
            if(value==null)throw new IllegalStateException("missing input: "+port);
            inputs.put(port,value);
        });
        Result result=provider.execute(new Request(execution.getProcessInstanceId(),execution.getId(),node,inputs));
        if(!result.outputs().keySet().equals(node.outputs().keySet()))
            throw new IllegalStateException("output contract");
        node.outputs().forEach((port,variable)->{
            Object value=result.outputs().get(port);
            if(!(value instanceof String||value instanceof Boolean||value instanceof Integer||value instanceof Long))
                throw new IllegalStateException("scalar reference required");
            execution.setVariable(variable,value);
        });
    }
}
