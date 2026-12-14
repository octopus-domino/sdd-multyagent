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
        assertTrue(BpmnAgentOutputBudget.instruction("implementation-plan").contains("14 TASK"));
        assertFalse(BpmnAgentOutputBudget.instruction("code").contains("14 TASK"));
    }
    @Test void auditPreservedOnCompletion(){
        var first=BpmnAgentRetry.record(work("AGENT","agent.execute",1,Map.of()),"operator","Previous request ended");
        var second=BpmnAgentRetry.record(work("AGENT","agent.execute",2,first),"operator","Checked again");
        var result=BpmnAgentRetry.preserve(second,Map.of("artifactType","requirements"));
        assertEquals("requirements",result.get("artifactType"));
        assertEquals(2,((java.util.List<?>)result.get("agentRetryHistory")).size());
    }
}
