package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.ArtifactValidation;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.Workflow;

/** Actual artifact-verify and independent evidence readback, not a model's claimed verdict. */
public final class BpmnArtifactVerifier {
    public record Evidence(String receiptId,String runId,String snapshotSha256,String artifactSha256,String bundleSha256,
                           String policySha256,String status,List<Workflow.ValidationCheck> checks){}
    private final OrchestratorSettings settings;private final LocalJsonClient client;private final ObjectMapper mapper;
    public BpmnArtifactVerifier(OrchestratorSettings settings,LocalJsonClient client,ObjectMapper mapper){this.settings=settings;this.client=client;this.mapper=mapper;}
    private JsonNode parse(String raw)throws java.io.IOException{
        try(var p=mapper.getFactory().createParser(raw)){p.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            JsonNode node=mapper.readTree(p);if(node==null||!node.isObject()||p.nextToken()!=null)throw new java.io.IOException();return node;}
    }
    public Evidence verify(UUID operationId,UUID runId,String snapshot,String storyId,String service,String type,List<String> dependencies,String candidate){
        return verify(operationId,runId,snapshot,storyId,service,type,dependencies,candidate,false);
    }
    public Evidence reconcile(UUID operationId,UUID runId,String snapshot,String storyId,String service,String type,List<String> dependencies,String candidate){
        return verify(operationId,runId,snapshot,storyId,service,type,dependencies,candidate,true);
    }
    private Evidence verify(UUID operationId,UUID runId,String snapshot,String storyId,String service,String type,List<String> dependencies,String candidate,boolean readOnly){
        if(!snapshot.matches("[a-f0-9]{64}")||!BpmnProductOperations.artifactType(type))throw ApiError.invalid("bpmn-artifact-contract");
        try{
            ObjectNode bundle=mapper.createObjectNode().put("schemaVersion","3.0").put("storyId",storyId).put("service",service).put("expectedStep",type).put("architectureReviewRequired",true);
            var items=bundle.putArray("artifacts");
            Set<String> types=new HashSet<>();
            for(String raw:dependencies){var item=parse(raw);String step=item.path("stepId").asText("");if(type.equals(step)||!types.add(step))throw ApiError.invalid("bpmn-dependency-conflict");items.add(item);}
            var artifact=parse(candidate);if(!type.equals(artifact.path("stepId").asText()))throw ApiError.invalid("bpmn-artifact-type");
            items.add(artifact);
            String raw=mapper.writeValueAsString(bundle),bundleHash=Workflow.hash(raw);
            if(Input.utf8Bytes(raw)>160000)throw ApiError.invalid("bpmn-artifact-size");
            ObjectNode request=mapper.createObjectNode().put("requestId",operationId.toString()).put("runId",runId.toString()).put("snapshotSha256",snapshot).put("profile","artifact-verify");
            request.putObject("files").put("bundle.json",raw);
            if(Input.utf8Bytes(request.toString())>Input.MAX_BYTES)throw ApiError.invalid("bpmn-artifact-size");
            JsonNode response=readOnly?null:client.post(settings.toolEndpoint(),"/v1/tools/validate",request,settings.artifactValidateToken(),235).body();
            var evidence=client.post(settings.toolEndpoint(),"/v1/tools/evidence",mapper.createObjectNode().put("receiptId",operationId.toString()).put("runId",runId.toString()).put("snapshotSha256",snapshot),settings.toolEvidenceToken(),30).body();
            if(!readOnly&&!response.equals(evidence))throw ApiError.unavailable("bpmn-receipt-readback");
            JsonNode result=evidence.path("result"),report=result.path("validationReport");
            String status=evidence.path("status").asText();
            if(!operationId.toString().equals(evidence.path("receiptId").asText())||!runId.toString().equals(evidence.path("runId").asText())
                ||!snapshot.equals(evidence.path("snapshotSha256").asText())||!"artifact-verify".equals(evidence.path("profile").asText())
                ||!Set.of("PASS","FAIL","ERROR").contains(status)||!status.equals(result.path("status").asText())||!status.equals(report.path("status").asText())
                ||!bundleHash.equals(report.path("bundleSha256").asText())||!settings.validationPolicySha256().equals(report.path("policySha256").asText())
                ||!evidence.path("inputSha256").asText().matches("[a-f0-9]{64}")||!evidence.path("inputSha256").asText().equals(result.path("inputSha256").asText())
                ||!result.path("exitCode").isIntegralNumber()||result.path("exitCode").intValue()!=("PASS".equals(status)?0:"FAIL".equals(status)?1:2)
                ||!report.path("checks").isArray()||report.path("checks").isEmpty()||report.path("checks").size()>80)
                throw ApiError.unavailable("bpmn-receipt-invalid");
            List<Workflow.ValidationCheck> checks=new ArrayList<>();
            for(var item:report.path("checks"))checks.add(new Workflow.ValidationCheck(item.path("ruleId").asText(),item.path("validator").asText(),item.path("status").asText(),item.path("location").asText(),item.path("message").asText()));
            if("PASS".equals(status)&&(checks.stream().anyMatch(x->Set.of("FAIL","ERROR","NOT_RUN").contains(x.status()))||!ArtifactValidation.requiredChecks(type,checks)))
                throw ApiError.unavailable("bpmn-receipt-incomplete");
            return new Evidence(operationId.toString(),runId.toString(),snapshot,Workflow.hash(candidate),bundleHash,settings.validationPolicySha256(),status,List.copyOf(checks));
        }catch(java.io.IOException invalid){throw ApiError.invalid("bpmn-artifact-json");}
    }
}
