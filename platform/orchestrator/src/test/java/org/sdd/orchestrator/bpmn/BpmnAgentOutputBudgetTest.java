package org.sdd.orchestrator.bpmn;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BpmnAgentOutputBudgetTest {
    @Test void requirementsBudgetPreservesContractAndHumanEdits(){
        var s=BpmnAgentOutputBudget.instruction("requirements");
        assertTrue(s.contains("16000"));
        assertTrue(s.contains("6000–10000"));
        assertTrue(s.contains("защищённых"));
        assertTrue(s.contains("REQUIREMENT"));
        assertTrue(s.contains("CRITERION"));
    }
    @Test void codeDoesNotGetRequirementsOnlyInstructions(){
        var s=BpmnAgentOutputBudget.instruction("code");
        assertTrue(s.contains("Не обрезай JSON, исходники"));
        assertFalse(s.contains("files={}"));
    }
}
