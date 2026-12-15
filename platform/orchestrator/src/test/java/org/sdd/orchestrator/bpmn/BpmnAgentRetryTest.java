package org.sdd.orchestrator.bpmn;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class BpmnAgentRetryTest {
    private Work work(String kind,String operation,int attempts,Map<String,Object> result){
        return new Work("task","activity",operation,kind,"worker","UNKNOWN",Map.of(),"a".repeat(64),result,null,attempts,"runtime-rejected");
    }
    @Test void onlyBoundedInferenceCanBeRetried(){
        assertTrue(BpmnAgentRetry.allowed(work("AGENT","agent.execute",1,Map.of())));
        assertTrue(BpmnAgentRetry.allowed(work("AGENT","agent.rework",2,Map.of())));
        assertFalse(BpmnAgentRetry.allowed(work("AGENT","agent.execute",3,Map.of())));
        assertFalse(BpmnAgentRetry.allowed(work("SERVICE","kaneo.task.create",1,Map.of())));
        assertFalse(BpmnAgentRetry.allowed(work("SERVICE","git.commit",1,Map.of())));
    }
    @Test void oversizedInitialGenerationGetsBoundedAdviceWithoutOperatorText(){
        String code="gateway-codex-adapter-http-502-codex-answer-too-long";
        var first=new Work("task","activity","agent.execute","AGENT","worker","UNKNOWN",Map.of(),"a".repeat(64),Map.of(),null,1,code);
        assertEquals("RESPONSE_REJECTED",BpmnAgentRetry.view(first,BpmnAgentRetry.Policy.read(Map.of())).status());
        var audit=BpmnAgentRetry.record(first,"operator","manual reason");
        String hint=BpmnAgentRetry.correction(audit);
        assertTrue(hint.contains("11000"));
        assertFalse(hint.contains("manual reason"));
        var second=new Work("task","activity","agent.execute","AGENT","worker","UNKNOWN",Map.of(),"a".repeat(64),audit,null,2,code);
        assertTrue(BpmnAgentRetry.correction(BpmnAgentRetry.record(second,"operator","checked")).contains("9000"));
        assertTrue(BpmnAgentRetry.correction(Map.of()).isEmpty());
        assertFalse(BpmnAgentOutputBudget.oversized("codex-timeout"));
        assertFalse(BpmnAgentOutputBudget.instruction("implementation-plan").contains("14 TASK"));
        assertFalse(BpmnAgentOutputBudget.instruction("code").contains("14 TASK"));
    }
    @Test void auditPreservedOnCompletion(){
        var first=BpmnAgentRetry.record(work("AGENT","agent.execute",1,Map.of()),"operator","Previous request ended");
        var second=BpmnAgentRetry.record(work("AGENT","agent.execute",2,first),"operator","Checked again");
        var result=BpmnAgentRetry.preserve(second,Map.of("artifactType","requirements"));
        assertEquals("requirements",result.get("artifactType"));
        assertEquals(2,((java.util.List<?>)result.get("agentRetryHistory")).size());
    }

    @Test void ownerRecoveryIsExplicitBoundedAndPreservesThreeAttempts(){
        var policy=BpmnAgentRetry.Policy.read(Map.of());
        for(String code:java.util.List.of("bpmn-assembly-placeholder","model-gateway-http-502-codex-adapter-http-502-codex-answer-too-long","codex-timeout","bpmn-claim-expired","bpmn-agent-protected-human-content")){
            var work=new Work("t","a","agent.execute","AGENT","worker","UNKNOWN",Map.of(),"a".repeat(64),
                Map.of("_sdd",Map.of("agentRetryHistory",java.util.List.of(Map.of("previousAttempt",1,"failureCode","codex-answer-too-long"),Map.of("previousAttempt",2,"failureCode","bpmn-assembly-invalid")))),null,3,code);
            var view=BpmnAgentRetry.view(work,policy);
            boolean outage=code.equals("codex-timeout")||code.equals("bpmn-claim-expired");
            assertEquals(outage,view.canRetry());
            if(outage){
                assertEquals(4,view.maxAttempts());
                var resumed=BpmnAgentRetry.record(work,"operator","Подтверждена остановка адаптера",policy);
                assertFalse(BpmnAgentRetry.allowed(work("AGENT","agent.execute",4,resumed),policy));
            }
            if(!"bpmn-assembly-placeholder".equals(code)&&!code.endsWith("codex-answer-too-long")){
                assertFalse(view.canRebuild());
                assertThrows(org.sdd.common.ApiError.class,()->BpmnAgentRetry.rebuild(work,policy,"operator"));
                continue;
            }
            assertTrue(view.canRebuild());
            var next=BpmnAgentRetry.rebuild(work,policy,"operator");
            assertTrue(BpmnAgentRetry.splitRetry(next));
            assertTrue(BpmnAgentRetry.correction(next).isEmpty());
            assertEquals(3,((java.util.List<?>)BpmnAgentRetry.preserve(next,Map.of()).get("agentRetryHistory")).size());
            for(int i=4;i<=6;i++){
                var current=new Work("t","a","agent.execute","AGENT","worker","UNKNOWN",Map.of(),work.inputSha256(),next,null,i,code);
                assertFalse(BpmnAgentRetry.canRebuild(current,policy));
                assertEquals(i<6,BpmnAgentRetry.view(current,policy).canRetry());
                if(i<6)next=BpmnAgentRetry.record(current,"operator","manual",policy);
            }
        }
        assertFalse(BpmnAgentRetry.canRebuild(work("AGENT","agent.execute",3,Map.of()),policy));
    }

    @org.junit.jupiter.api.Test void isolateTargetsOnlyAfterMismatchedKeys(){
        var keys=Map.<String,Object>of("_sdd",Map.of("agentRetryHistory",java.util.List.of(Map.of("failureCode","bpmn-assembly-part-keys"))));
        assertTrue(BpmnAgentRetry.singleTargetRetry(keys));
        assertFalse(BpmnAgentRetry.singleTargetRetry(Map.of()));
    }
}
