package org.sdd.orchestrator.bpmn;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;

/** Capability admission and immutable execution evidence for the opt-in synthetic product profile. */
public final class BpmnProductRuntimeSupport {
    private BpmnProductRuntimeSupport(){}
    public static final List<String> START_INPUTS=List.of("storyId","team","query","baseSha","reqTitle","planTitle");
    public static RuntimeAdmission.Check check(String xml,Map<String,String> assignments){
        try{
            var compiled=new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(xml,"ProductAdmission",assignments);
            Set<String> initial=new HashSet<>();START_INPUTS.forEach(x->initial.add(DraftProcessCompiler.variable(x)));
            Set<String> available=new HashSet<>(initial),required=new HashSet<>();
            Set<String> operations=new HashSet<>();
            for(Node node:compiled.nodes().values()){
                operations.add(node.operationKey());
                if("human.work".equals(node.operationKey())||node.outputs().values().stream().anyMatch(initial::contains))
                    throw new IllegalArgumentException("Unadmitted work or overwritten initial input");
                available.addAll(node.outputs().values());required.addAll(node.inputs().values());
            }
            if(!available.containsAll(required)||!operations.containsAll(Set.of("kaneo.story.read","product.ready")))
                throw new IllegalArgumentException("Missing input or product readiness gate");
            return new RuntimeAdmission.Check(true,List.of(),START_INPUTS);
        }catch(RuntimeException invalid){
            return new RuntimeAdmission.Check(false,List.of(new RuntimeAdmission.Issue("","Product package: invalid operation, assignment, mapping or missing readiness gate")),List.of());
        }
    }
    public static UUID operationId(UUID run,String taskId){
        return UUID.nameUUIDFromBytes((run+"|"+taskId).getBytes(StandardCharsets.UTF_8));
    }
    public static Map<String,Object> storedResult(Map<String,Object> outputs,Map<String,Object> evidence){
        if(outputs.containsKey("_sdd"))throw new IllegalArgumentException("Reserved evidence field");
        Map<String,Object> result=new LinkedHashMap<>(outputs);result.put("_sdd",Map.copyOf(evidence));return result;
    }
}
