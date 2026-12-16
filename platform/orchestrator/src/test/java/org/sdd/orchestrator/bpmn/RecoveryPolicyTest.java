package org.sdd.orchestrator.bpmn;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Repair;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryPolicyTest {
    @Test void wrappedSizeRejectionIsNotADisconnection(){
        assertEquals("OUTPUT_SIZE",RecoveryPolicy.category("model-gateway-http-502-codex-adapter-http-502-codex-answer-too-long"));
        assertEquals("OUTPUT_SIZE",RecoveryPolicy.category("codex-answer-too-long"));
        assertEquals("CODEX_EVENT",RecoveryPolicy.category("model-gateway-http-502-codex-adapter-http-502-unexpected-codex-event"));
        assertEquals("REVIEW_RESPONSE",RecoveryPolicy.category("bpmn-collective-reply-checks"));
        assertEquals("REVIEW_RESPONSE",RecoveryPolicy.category("bpmn-collective-reply-checks-unknown"));
        assertEquals("TRANSPORT",RecoveryPolicy.category("model-gateway-http-502"));
    }
    @Test @SuppressWarnings("unchecked")
    void sandboxReadsBeforeReplayAndOnlyReplacesConfirmedErrors(){
        var mapper=new ObjectMapper();
        var client=org.mockito.Mockito.mock(org.sdd.common.LocalJsonClient.class);
        var settings=org.mockito.Mockito.mock(org.sdd.orchestrator.OrchestratorSettings.class);
        java.net.http.HttpResponse<com.fasterxml.jackson.databind.JsonNode> response=org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
        var sandbox=new BpmnSandboxExecutor(settings,client,mapper,"t".repeat(32),"sha256:"+"a".repeat(64));
        var run=UUID.randomUUID();
        var id=UUID.randomUUID();
        String hash="b".repeat(64);
        var request=mapper.createObjectNode().put("receiptId",id.toString()).put("runId",run.toString()).put("snapshotSha256",hash);
        var receipt=request.deepCopy().put("profile","maven-verify");
        org.mockito.Mockito.when(client.post(settings.toolEndpoint(),"/v1/tools/evidence",request,settings.toolEvidenceToken(),30)).thenReturn(response);
        org.mockito.Mockito.when(response.body()).thenReturn(receipt);
        receipt.put("status","RUNNING");
        assertThrows(org.sdd.common.ApiError.class,()->sandbox.next(id,id,run,hash));
        for(String status:List.of("PASS","FAIL")){
            receipt.put("status",status);
            assertEquals(id,sandbox.next(id,id,run,hash));
        }
        receipt.put("status","ERROR");
        var retry=sandbox.next(id,id,run,hash);
        assertNotEquals(id,retry);
        assertEquals(retry,sandbox.next(id,id,run,hash));
        receipt.put("runId",UUID.randomUUID().toString());
        assertThrows(org.sdd.common.ApiError.class,()->sandbox.next(id,id,run,hash));
    }

    @Test void allCapabilitiesHaveExactlyOnePolicyAndNoAgentCanUseAServiceReplay(){
        var keys=new HashSet<String>();
        for(var def:BpmnProductOperations.definitions()){
            assertTrue(keys.add(def.key()));
            var kind=def.kinds().iterator().next();
            var policy=RecoveryPolicy.of(def.key());
            assertEquals(kind==BpmnOperationContract.Kind.AGENT,policy==RecoveryPolicy.GENERATE);
            var work=new Work("t","a",def.key(),kind.name(),"worker","UNKNOWN",Map.of(),"hash",Map.of(),null,1,"bpmn-claim-expired");
            var actions=RecoveryPolicy.view(work,false,"").actions();
            if(policy==RecoveryPolicy.GENERATE){
                assertTrue(actions.isEmpty());
                assertEquals(List.of(Repair.RESTORE),RecoveryPolicy.view(work,true,"").actions());
            }else if(policy==RecoveryPolicy.HUMAN)assertTrue(actions.isEmpty());
            else assertFalse(actions.isEmpty(),def.key());
            assertEquals(policy==RecoveryPolicy.VALIDATE,actions.contains(Repair.VALIDATE));
            assertEquals(policy==RecoveryPolicy.TEST,actions.contains(Repair.TEST));
        }
        assertEquals(keys,RecoveryPolicy.policies.keySet());
    }
    @Test void liveExecutionsAreReadOnly(){
        for(String op:List.of("artifact.validate","sandbox.test")){
            var work=new Work("t","a",op,"SERVICE","worker","UNKNOWN",Map.of(),"hash",Map.of(),null,1,"bpmn-validation-running");
            assertEquals(List.of(Repair.READ),RecoveryPolicy.view(work,false,"").actions());
        }
    }
    @Test void onlyExplicitServiceBindingIsCanonicalized()throws Exception{
        var mapper=new ObjectMapper();
        var doc=mapper.createObjectNode().put("stepId","architecture-model").put("schemaVersion","1.0");
        doc.putArray("nodes").addObject().put("kind","ARCH_MODEL").put("id","MOD").put("file","architecture-model.json").put("statement","Обзор");
        var model=mapper.createObjectNode().put("schemaVersion","1.0");
        model.putArray("relationships");
        model.putArray("systems").addObject().put("id","SYS_A");
        var services=model.putArray("services");
        services.addObject().put("systemId","SYS_A");
        services.addObject().put("systemId","SYS_B");
        services.addObject().put("systemId","SYS_A").put("system","SYS_B");
        var files=doc.putObject("files").put("architecture-model.json",model.toString());
        var changed=new HashSet<String>();
        ArchitectureDescriptions.repair(mapper,doc,BpmnArtifactProtection.Locks.empty(),x->true,changed);
        var result=mapper.readTree(files.path("architecture-model.json").asText());
        assertEquals("SYS_A",result.at("/services/0/system").asText());
        assertFalse(result.at("/services/0").has("systemId"));
        assertEquals(services.get(1),result.at("/services/1"));
        assertEquals(services.get(2),result.at("/services/2"));
    }
}
