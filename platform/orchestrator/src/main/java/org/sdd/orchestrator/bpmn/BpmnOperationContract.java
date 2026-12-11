package org.sdd.orchestrator.bpmn;

import java.util.Map;
import java.util.Set;

/** Versioned capabilities, not a workflow graph. Providers do not choose the next activity. */
public final class BpmnOperationContract {
    private BpmnOperationContract() {}
    public enum Kind { HUMAN, AGENT, SERVICE }
    public record Definition(String key,int revision,Set<Kind> kinds,Set<String> inputs,Set<String> outputs) {
        public Definition {
            kinds=Set.copyOf(kinds);inputs=Set.copyOf(inputs);outputs=Set.copyOf(outputs);
            if(!key.matches("[a-z][a-zA-Z0-9.]{1,79}")||revision<1||kinds.isEmpty())
                throw new IllegalArgumentException("operation definition");
        }
    }
    public record Node(String activityId,Kind kind,String role,String operationKey,int operationRevision,
                       Map<String,String> inputs,Map<String,String> outputs,String instruction,Map<String,String> settings,String taskBinding) {
        public Node {inputs=Map.copyOf(inputs);outputs=Map.copyOf(outputs);instruction=instruction==null?"":instruction;
            settings=settings==null?Map.of():Map.copyOf(settings);taskBinding=taskBinding==null?"EXISTING":taskBinding;}
        public Node(String activityId,Kind kind,String role,String operationKey,int operationRevision,Map<String,String> inputs,Map<String,String> outputs){
            this(activityId,kind,role,operationKey,operationRevision,inputs,outputs,"",Map.of(),"EXISTING");
        }
    }
    public record Request(String processInstanceId,String executionId,Node node,Map<String,Object> inputs) {
        public Request {inputs=Map.copyOf(inputs);}
    }
    public record Result(Map<String,Object> outputs) {
        public Result {outputs=Map.copyOf(outputs);}
    }
    @FunctionalInterface public interface Provider {Result execute(Request request);}
}
