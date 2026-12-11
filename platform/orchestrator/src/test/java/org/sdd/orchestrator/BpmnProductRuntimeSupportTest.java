package org.sdd.orchestrator;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import static org.junit.jupiter.api.Assertions.*;

class BpmnProductRuntimeSupportTest {
    @Test void stableOperationIdentityAndReservedEvidence(){
        UUID run=UUID.randomUUID();
        assertEquals(BpmnProductRuntimeSupport.operationId(run,"task-1"),BpmnProductRuntimeSupport.operationId(run,"task-1"));
        assertNotEquals(BpmnProductRuntimeSupport.operationId(run,"task-1"),BpmnProductRuntimeSupport.operationId(run,"task-2"));
        assertNotEquals(BpmnProductRuntimeSupport.operationId(run,"task-1"),BpmnProductRuntimeSupport.operationId(UUID.randomUUID(),"task-1"));
        var result=BpmnProductRuntimeSupport.storedResult(Map.of("verdict","PASS"),Map.of("receipt","actual"));
        assertEquals("PASS",result.get("verdict"));assertEquals(Map.of("receipt","actual"),result.get("_sdd"));
        assertThrows(IllegalArgumentException.class,()->BpmnProductRuntimeSupport.storedResult(Map.of("_sdd","spoof"),Map.of()));
    }
    @Test void noProductAdmissionWithoutGate(){
        assertFalse(BpmnProductRuntimeSupport.check("<invalid/>",Map.of()).ready());
    }
}
