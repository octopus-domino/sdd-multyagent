package org.sdd.orchestrator.bpmn;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class DecisionSubmitTest {
    private Work task(String state) {
        return new Work("task","step","human.review","HUMAN","lead",state,Map.of(),"hash",Map.of(),null);
    }

    @Test void onlyPendingAssigneeCanSubmitTheSameRevision() {
        BpmnProcessRuntime.checkHumanWork(task("PENDING"),"lead","hash");
        assertEquals("bpmn-task-assignee",assertThrows(ApiError.class,()->
            BpmnProcessRuntime.checkHumanWork(task("PENDING"),"operator","hash")).code());
        assertEquals("bpmn-task-not-pending",assertThrows(ApiError.class,()->
            BpmnProcessRuntime.checkHumanWork(task("COMPLETE"),"lead","hash")).code());
        assertEquals("bpmn-task-input-changed",assertThrows(ApiError.class,()->
            BpmnProcessRuntime.checkHumanWork(task("PENDING"),"lead","other")).code());
    }
}
