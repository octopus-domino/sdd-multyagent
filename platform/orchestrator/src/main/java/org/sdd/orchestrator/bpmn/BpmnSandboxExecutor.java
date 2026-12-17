package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.Workflow;

/** Execute the exact read-back commit files through the existing rootless sandbox. */
public final class BpmnSandboxExecutor {
    public record Evidence(String receiptId,String runId,String commitSha,String snapshotSha256,String inputSha256,String imageId,String status,Map<String,String> files,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) Map<String,String> testMethods,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) Map<String,Integer> coverage){
        public Evidence(String receiptId,String runId,String commitSha,String snapshotSha256,String inputSha256,String imageId,String status,Map<String,String> files){
            this(receiptId,runId,commitSha,snapshotSha256,inputSha256,imageId,status,files,Map.of(),Map.of());
        }
        Evidence summary(){return new Evidence(receiptId,runId,commitSha,snapshotSha256,inputSha256,imageId,status,files,Map.of(),coverage);}
    }
    static Map<String,Integer> coverage(JsonNode node,String status){
        if(node.isMissingNode())return Map.of();
        if(!"PASS".equals(status)||!node.isObject()||node.size()!=8)throw ApiError.unavailable("bpmn-sandbox-evidence");
        var counts=new TreeMap<String,Integer>();
        for(String kind:List.of("LINE","BRANCH","METHOD","INSTRUCTION"))for(String suffix:List.of("_MISSED","_COVERED")){
            String key=kind+suffix;
            var n=node.path(key);
            if(!n.isIntegralNumber()||!n.canConvertToInt()||n.intValue()<0||n.intValue()>=1000000000)
                throw ApiError.unavailable("bpmn-sandbox-evidence");
            counts.put(key,n.intValue());
        }
        return Map.copyOf(counts);
    }
    private final OrchestratorSettings settings;private final LocalJsonClient client;private final ObjectMapper mapper;private final String token;private final String image;
    public BpmnSandboxExecutor(OrchestratorSettings settings,LocalJsonClient client,ObjectMapper mapper,String token,String image){
        this.settings=settings;this.client=client;this.mapper=mapper;this.token=token;this.image=image;
        if(token==null||token.length()<32||image==null||!image.matches("sha256:[a-f0-9]{64}"))throw new IllegalArgumentException("Sandbox admission");
    }
    public Evidence execute(UUID operation,UUID run,String snapshot,String sha,Map<String,String> files){
        return execute(operation,run,snapshot,sha,files,false,null);
    }
    public Evidence reconcile(UUID operation,UUID run,String snapshot,String sha,Map<String,String> files){
        return execute(operation,run,snapshot,sha,files,true,null);
    }
    private JsonNode lookup(UUID operation,UUID run,String snapshot){
        JsonNode row=client.post(settings.toolEndpoint(),"/v1/tools/evidence",
            mapper.createObjectNode().put("receiptId",operation.toString()).put("runId",run.toString()).put("snapshotSha256",snapshot),
            settings.toolEvidenceToken(),30).body();
        if(!operation.toString().equals(row.path("receiptId").asText())||!run.toString().equals(row.path("runId").asText())
            ||!snapshot.equals(row.path("snapshotSha256").asText())||!"maven-verify".equals(row.path("profile").asText()))
            throw ApiError.unavailable("bpmn-sandbox-receipt");
        if("RUNNING".equals(row.path("status").asText()))throw ApiError.unavailable("bpmn-validation-running");
        return row;
    }
    UUID next(UUID root,UUID last,UUID run,String snapshot){
        try{
            var row=lookup(last,run,snapshot);
            if("ERROR".equals(row.path("status").asText()))
                return BpmnProductRuntimeSupport.operationId(root,"sandbox-again|"+last);
            if(!Set.of("PASS","FAIL").contains(row.path("status").asText()))throw ApiError.unavailable("bpmn-sandbox-receipt");
            return last;
        }catch(ApiError e){if("tool-http-404".equals(e.code()))return last;throw e;}
    }
    Evidence execute(UUID operation,UUID run,String snapshot,String sha,Map<String,String> files,boolean readOnly,String resource){
        if(!BpmnGitHubExecutor.sha(sha)||!snapshot.matches("[a-f0-9]{64}")||files.isEmpty())throw ApiError.invalid("bpmn-sandbox-input");
        var request=mapper.createObjectNode().put("requestId",operation.toString()).put("runId",run.toString())
            .put("snapshotSha256",snapshot).put("profile","maven-verify");
        request.set("files",mapper.valueToTree(new TreeMap<>(files)));
        if(!readOnly&&resource!=null)new SnapshotTransfer(client,settings.toolEndpoint(),token,resource).stage(request);
        JsonNode actual=null;
        if(!readOnly){
            try{actual=client.executeSandbox(settings.toolEndpoint(),request,token,125).body();}
            catch(ApiError lost){if(Thread.currentThread().isInterrupted())throw lost;}
        }
        JsonNode confirmed=lookup(operation,run,snapshot);
        if(actual!=null&&!actual.equals(confirmed))throw ApiError.unavailable("bpmn-sandbox-readback");
        JsonNode result=confirmed.path("result");String status=confirmed.path("status").asText("");
        if("ERROR".equals(status))throw ApiError.unavailable("bpmn-sandbox-executor-error");
        if(!operation.toString().equals(confirmed.path("receiptId").asText())||!run.toString().equals(confirmed.path("runId").asText())
            ||!snapshot.equals(confirmed.path("snapshotSha256").asText())||!"maven-verify".equals(confirmed.path("profile").asText())
            ||!Set.of("PASS","FAIL","ERROR").contains(status)||!status.equals(result.path("status").asText())
            ||!confirmed.path("inputSha256").asText("").matches("[a-f0-9]{64}")||!confirmed.path("inputSha256").asText().equals(result.path("inputSha256").asText()))
            throw ApiError.unavailable("bpmn-sandbox-receipt");
        Map<String,String> expected=new TreeMap<>();files.forEach((path,value)->expected.put(path,Workflow.hash(value)));
        if(!mapper.valueToTree(expected).equals(result.path("fileSha256"))||!image.equals(result.path("imageId").asText()))
            throw ApiError.unavailable("bpmn-sandbox-evidence");
        if("FAIL".equals(status)&&(!result.path("exitCode").isIntegralNumber()||result.path("exitCode").intValue()==0))
            throw ApiError.unavailable("bpmn-sandbox-receipt");
        if("PASS".equals(status)){
            if(!image.equals(result.path("imageId").asText())||!result.path("exitCode").isIntegralNumber()||result.path("exitCode").intValue()!=0
                ||!mapper.valueToTree(expected).equals(result.path("fileSha256")))throw ApiError.unavailable("bpmn-sandbox-evidence");
        }
        return new Evidence(operation.toString(),run.toString(),sha,snapshot,confirmed.path("inputSha256").asText(),result.path("imageId").asText(),status,Map.copyOf(expected),TestEvidence.methods(result.path("testMethods")),coverage(result.path("coverage"),status));
    }
}
