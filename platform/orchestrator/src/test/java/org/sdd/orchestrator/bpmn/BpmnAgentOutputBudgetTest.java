package org.sdd.orchestrator.bpmn;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BpmnAgentOutputBudgetTest {
    @Test void requirementsBudgetPreservesContractAndHumanEdits(){
        var s=BpmnAgentOutputBudget.instruction("requirements");
        assertTrue(s.contains("16000"));
        assertFalse(s.contains("6000–10000"));
        assertTrue(s.contains("защищённых"));
        assertTrue(s.contains("REQUIREMENT"));
        assertTrue(s.contains("CRITERION"));
    }
    @Test void codeDoesNotGetRequirementsOnlyInstructions(){
        var s=BpmnAgentOutputBudget.instruction("code");
        assertTrue(s.contains("Не обрезай JSON, исходники"));
        assertFalse(s.contains("files={}"));
    }

    @Test void substanceGuidesEveryStageWithoutLengthTargets(){
        assertTrue(BpmnAgentOutputBudget.WRITING.contains("наблюдаемое поведение"));
        assertTrue(BpmnAgentOutputBudget.WRITING.contains("исключения"));
        for(String type:BpmnProductOperations.artifactTypes()){
            var hint=BpmnAgentOutputBudget.substance(type);
            assertNotEquals(BpmnAgentOutputBudget.substance("unknown"),hint,type);
            assertTrue(hint.contains("Полнота важнее краткости"));
            assertFalse(hint.contains("1500"));
            assertTrue(hint.contains("сохрани его"));
            assertFalse((hint+BpmnAgentOutputBudget.instruction(type)).contains("12000"));
        }
        assertFalse(BpmnAgentPatch.instruction().contains("цель до"));
        assertFalse(BpmnCollectiveReview.integrationInstruction().contains("цель <="));
    }
}
