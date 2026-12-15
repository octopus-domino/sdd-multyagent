package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import org.springframework.http.HttpStatus;

/** Checks operation inputs and constructs the immutable product result. */
final class ProductData {
    private ProductData() {}
    static String value(Map<String,Object> input,String key){
        Object v=input.get(key);if(!(v instanceof String s)||s.isBlank()||s.length()>(Set.of("artifact","previousRevision","decomposition","inputs","revision","changes","tests","taskIds").contains(key)?BpmnProductRuntimeSupport.ARTIFACT_LIMIT:24000))throw ApiError.invalid("bpmn-work-input");return s;
    }
    static Result result(Map<String,Object> output,Map<String,Object> evidence){return new Result(output,evidence,false);}
    static Result result(Map<String,Object> output){return result(output,Map.of());}
    static Map<String,Object> artifactMeta(String type,String content,String role){return Map.of("artifactType",type,"artifactSha256",Workflow.hash(content),"role",role);}
    static ApiError blocked(){return new ApiError(HttpStatus.CONFLICT,"bpmn-evidence-required");}
}
