package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpResponse;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ValidationRecoveryTest {
    private final ObjectMapper json=new ObjectMapper();
    private final UUID run=UUID.randomUUID(),id=UUID.randomUUID();
    private final String policy="a".repeat(64),raw="{\"stepId\":\"requirements\",\"nodes\":[],\"files\":{}}";
    private final LocalJsonClient client=mock(LocalJsonClient.class);
    private final Map<String,ObjectNode> receipts=new HashMap<>();
    private final List<String> submissions=new ArrayList<>();
    private final List<Work> history=new ArrayList<>();
    private BpmnProductService.Context context(){
        var node=new BpmnOperationContract.Node("validate",BpmnOperationContract.Kind.SERVICE,"","artifact.validate",1,
            Map.of(),Map.of(),"",Map.of("artifactType","requirements"),"EXISTING");
        return new BpmnProductService.Context(run,id,"team","story","actor",node,Map.of("artifact",raw),history);
    }
    @SuppressWarnings("unchecked")
    private BpmnProductService gateway()throws Exception{
        history.add(new Work("source","source","agent.execute","AGENT","analyst","COMPLETE",Map.of(),"hash",
            Map.of("artifact",raw,"_sdd",Map.of("artifactType","requirements")),"actor"));
        var staged=new HashMap<String,byte[]>();
        when(client.post(anyString(),anyString(),any(),anyString(),anyInt())).thenAnswer(call->{
            JsonNode req=call.getArgument(2);
            String path=call.getArgument(1);
            if("/v1/tools/stage-validation".equals(path)){
                String digest=req.required("sha256").asText();
                if(req.hasNonNull("data")){
                    byte[] data=Base64.getDecoder().decode(req.required("data").asText());
                    assertEquals(digest,Workflow.hash(new String(data,java.nio.charset.StandardCharsets.UTF_8)));
                    staged.put(digest,data);
                }
                HttpResponse<JsonNode> response=mock(HttpResponse.class);
                when(response.body()).thenReturn(json.createObjectNode().put("sha256",digest).put("present",staged.containsKey(digest)));
                return response;
            }
            if("/v1/tools/validate".equals(path)){
                assertFalse(req.has("files"));
                var index=json.readTree(staged.get(req.at("/manifest/0").asText()));
                String key=req.path("requestId").asText();
                submissions.add(key);
                var receipt=json.createObjectNode().put("receiptId",key).put("runId",run.toString()).put("profile","artifact-verify")
                    .put("snapshotSha256",req.path("snapshotSha256").asText()).put("inputSha256",policy).put("status","PASS");
                var checks=receipt.putObject("result").put("exitCode",0).put("status","PASS").put("inputSha256",policy)
                    .putObject("validationReport").put("policySha256",policy).put("status","PASS")
                    .put("bundleSha256",index.at("/bundle.json/0").asText()).putArray("checks");
                for(String rule:List.of("TRC-GRAPH","TRC-SPHINX"))checks.addObject().put("ruleId",rule).put("status","PASS");
                receipts.put(key,receipt);
                throw ApiError.unavailable("tool-timeout");
            }
            assertEquals("/v1/tools/evidence",path,"No model or other external call");
            var row=receipts.get(req.path("receiptId").asText());
            if(row==null)throw ApiError.unavailable("tool-http-404");
            HttpResponse<JsonNode> response=mock(HttpResponse.class);
            when(response.body()).thenReturn(row);
            return response;
        });
        return new ProjectRegistryTest().product(policy,null,null,client);
    }
    @Test void missingReusesKeyLostResponseRecoveredRunningFencedAndCompletedGetsNewKey()throws Exception{
        var service=gateway();
        var result=service.revalidate(context());
        assertEquals("PASS",result.outputs().get("verdict"));
        assertEquals(List.of(id.toString()),submissions);
        var row=receipts.get(id.toString()).put("status","RUNNING");
        assertEquals("bpmn-validation-running",assertThrows(ApiError.class,()->service.revalidate(context())).code());
        assertEquals(1,submissions.size());
        row.put("status","PASS");
        assertEquals("PASS",service.revalidate(context()).outputs().get("verdict"));
        assertEquals(2,submissions.size());
        assertNotEquals(submissions.get(0),submissions.get(1));
    }
    @Test void receiptCannotBeReplayedForAnotherBundleOrPolicy()throws Exception{
        var service=gateway();
        var result=service.revalidate(context());
        history.add(new Work("v","v","artifact.validate","SERVICE","worker","COMPLETE",Map.of("artifact",raw),"hash",
            BpmnProductRuntimeSupport.storedResult(result.outputs(),result.evidence()),"actor"));
        var deps=Map.of("requirements",new BpmnProductEvidence.Accepted("requirements",raw,Workflow.hash(raw),Map.of(),"source",Map.of()));
        assertEquals(id.toString(),VerifiedDependencies.read(json,run,policy,"implementation-plan",deps,history).receipts().get("requirements"));
        assertThrows(ApiError.class,()->VerifiedDependencies.read(json,run,"b".repeat(64),"implementation-plan",deps,history));
        ((ObjectNode)receipts.get(id.toString()).at("/result/validationReport")).put("bundleSha256",policy);
        assertEquals("bpmn-receipt-invalid",assertThrows(ApiError.class,()->service.reconcile(context())).code());
        assertEquals(1,submissions.size());
    }
    @Test void projectionKeepsLinksAndSpecializedInputs()throws Exception{
        var doc=json.createObjectNode().put("stepId","architecture-model");
        doc.putArray("nodes").addObject().put("id","MODEL_A").put("statement","x".repeat(1400)).putArray("links").add("REQ_A");
        doc.putObject("files").put("architecture-model.json","model").put("other","x".repeat(12000));
        var view=json.readTree(VerifiedDependencies.project(json,doc.toString(),"api"));
        assertEquals("model",view.at("/files/architecture-model.json").asText());
        assertEquals(doc.at("/nodes/0/links"),view.at("/nodes/0/links"));
        assertEquals(Workflow.hash(doc.toString()),view.path("summary").asText());
        assertTrue(view.toString().length()<500);
    }
}
