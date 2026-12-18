package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DispatchReserveTest {
    RunPassport.Usage call(String task,String stage,Long input){
        return new RunPassport.Usage("qa",stage,"artifact.part","local",input,100L,0L,1,
            "1","OBJECT",0,0,0,0,"",null,task);
    }
    @Test void reserveUsesMeasuredCallsAcrossAttempts(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var rows=List.of(call("a",stage,900L),call("a",stage,1900L),call("b",stage,9000L));
            TokenLedger.admit(Map.of("operationBudget","3001"),"a",stage,rows);
            TokenLedger.admit(Map.of("dispatchReserve","500","operationBudget","5000"),"a",stage,rows);
            for(String scope:List.of("operation","stage","story")){
                var policy=Map.of("dispatchReserve","500",scope+"Budget",scope.equals("operation")?"4999":"14099");
                assertEquals(scope+"-token-limit",assertThrows(RunPassport.BudgetPause.class,
                    ()->TokenLedger.admit(policy,"a",stage,rows)).code);
            }
        }
    }
    @Test void unknownCostsAreScoped(){
        var rows=List.of(call("b","api",null));
        TokenLedger.admit(Map.of("dispatchReserve","500","stageBudget","500"),"a","code",rows);
        assertEquals("missing-token-usage",assertThrows(RunPassport.BudgetPause.class,()->
            TokenLedger.admit(Map.of("dispatchReserve","500","storyBudget","500"),"a","code",rows)).code);
    }
}
