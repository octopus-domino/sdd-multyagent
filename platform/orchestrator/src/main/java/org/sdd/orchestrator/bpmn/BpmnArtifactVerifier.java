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
        return verify(operationId,runId,snapshot,storyId,service,type,dependencies,candidate,readOnly,EffectJournal.NONE);
    }
    private static String fault(ApiError e){
        return e.code().matches("(tool|runtime)-[a-z0-9-]{1,60}")?e.code():"transport";
    }
    JsonNode lookup(UUID id,UUID run,String snapshot,EffectJournal log){
        var query=mapper.createObjectNode().put("receiptId",id.toString()).put("runId",run.toString()).put("snapshotSha256",snapshot);
        for(int i=0;i<3;i++){
            JsonNode row;
            try{row=client.post(settings.toolEndpoint(),"/v1/tools/evidence",query,settings.toolEvidenceToken(),30).body();}
            catch(ApiError e){
                String code=fault(e);
                log.append(id,"READ_FAILED",code);
                if("tool-http-404".equals(code))throw ApiError.unavailable("bpmn-validation-missing");
                if(i==2||code.matches("tool-http-4[0-9][0-9]")||Thread.currentThread().isInterrupted())
                    throw ApiError.unavailable("bpmn-validation-read-"+code);
                continue;
            }
            if(!id.toString().equals(row.path("receiptId").asText())||!run.toString().equals(row.path("runId").asText())
                ||!snapshot.equals(row.path("snapshotSha256").asText())||!"artifact-verify".equals(row.path("profile").asText()))
                throw ApiError.unavailable("bpmn-receipt-invalid");
            String status=row.path("status").asText();
            if("RUNNING".equals(status))throw ApiError.unavailable("bpmn-validation-running");
            if(!Set.of("PASS","FAIL","ERROR").contains(status))throw ApiError.unavailable("bpmn-receipt-invalid");
            log.append(id,"READ",status);
            return row;
        }
        throw ApiError.unavailable("bpmn-validation-read-transport");
    }

    Evidence verify(UUID operationId,UUID runId,String snapshot,String storyId,String service,String type,List<String> dependencies,String candidate,boolean readOnly,EffectJournal log){
        return verify(operationId,runId,snapshot,storyId,service,type,dependencies,candidate,readOnly,log,null);
    }
    Evidence verify(UUID operationId,UUID runId,String snapshot,String storyId,String service,String type,List<String> dependencies,String candidate,boolean readOnly,EffectJournal log,String resource){
        if(!snapshot.matches("[a-f0-9]{64}")||!BpmnProductOperations.artifactType(type))throw ApiError.invalid("bpmn-artifact-contract");
        try{
            ObjectNode bundle=mapper.createObjectNode().put("schemaVersion","3.0").put("storyId",storyId).put("service",service).put("expectedStep",type).put("architectureReviewRequired",true);
            var items=bundle.putArray("artifacts");
            Set<String> types=new HashSet<>();
            for(String raw:dependencies){var item=parse(raw);String step=item.path("stepId").asText("");if(type.equals(step)||!types.add(step))throw ApiError.invalid("bpmn-dependency-conflict");items.add(item);}
            var artifact=parse(candidate);if(!type.equals(artifact.path("stepId").asText()))throw ApiError.invalid("bpmn-artifact-type");
            items.add(artifact);
            String raw=mapper.writeValueAsString(bundle),bundleHash=Workflow.hash(raw);

            ObjectNode request=mapper.createObjectNode().put("requestId",operationId.toString()).put("runId",runId.toString()).put("snapshotSha256",snapshot).put("profile","artifact-verify");
            request.putObject("files").put("bundle.json",raw);
            if(!readOnly&&resource!=null)new SnapshotTransfer(client,settings.toolEndpoint(),settings.artifactValidateToken(),resource).stage(request);
            JsonNode response=null;
            String submitFailure="";
            if(!readOnly){
                log.append(operationId,"SUBMIT",bundleHash);
                try{response=client.post(settings.toolEndpoint(),"/v1/tools/validate",request,settings.artifactValidateToken(),235).body();}
                catch(ApiError e){
                    submitFailure=fault(e);
                    log.append(operationId,"SUBMIT_FAILED",submitFailure);
                    if(Thread.currentThread().isInterrupted())throw e;
                }
            }
            JsonNode evidence;
            try{evidence=lookup(operationId,runId,snapshot,log);}
            catch(ApiError err){
                if("bpmn-validation-missing".equals(err.code())&&!submitFailure.isEmpty())
                    throw ApiError.unavailable("bpmn-validation-submit-"+submitFailure);
                throw err;
            }
            if(response!=null&&!"RUNNING".equals(response.path("status").asText())&&!response.equals(evidence))throw ApiError.unavailable("bpmn-receipt-readback");
            JsonNode result=evidence.path("result"),report=result.path("validationReport");
            String status=evidence.path("status").asText();
            if("ERROR".equals(status)&&!report.isObject())throw ApiError.unavailable("bpmn-validation-executor-error");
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
            log.append(operationId,"VERIFIED",status);
            return new Evidence(operationId.toString(),runId.toString(),snapshot,Workflow.hash(candidate),bundleHash,settings.validationPolicySha256(),status,List.copyOf(checks));
        }catch(java.io.IOException invalid){throw ApiError.invalid("bpmn-artifact-json");}
    }
}
