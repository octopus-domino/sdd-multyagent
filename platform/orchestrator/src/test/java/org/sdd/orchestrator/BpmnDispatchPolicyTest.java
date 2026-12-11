package org.sdd.orchestrator;

import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnDispatchPolicy;
import static org.junit.jupiter.api.Assertions.*;

class BpmnDispatchPolicyTest {
    @Test void onlyReadOnlyTransientFailuresCanBeRetried(){
        var transientFailure=ApiError.unavailable("runtime-timeout");
        assertTrue(BpmnDispatchPolicy.retry("kaneo.story.read",1,transientFailure));
        assertTrue(BpmnDispatchPolicy.retry("git.pr.await",2,transientFailure));
        for(String write:new String[]{"kaneo.task.create","kaneo.task.createMany","kaneo.task.publish","git.commit","agent.execute","sandbox.test"})
            assertFalse(BpmnDispatchPolicy.retry(write,1,transientFailure));
        assertFalse(BpmnDispatchPolicy.retry("kaneo.story.read",3,transientFailure));
        assertFalse(BpmnDispatchPolicy.retry("kaneo.story.read",1,ApiError.invalid("wrong-team")));
        assertFalse(BpmnDispatchPolicy.retry("kaneo.story.read",1,new IllegalStateException("unknown")));
    }
    @Test void backoffAndDiagnosticsAreBounded(){
        assertEquals(5,BpmnDispatchPolicy.delaySeconds(1));
        assertTrue(BpmnDispatchPolicy.delaySeconds(100)<=60);
        assertEquals("runtime-timeout",BpmnDispatchPolicy.failureCode(ApiError.unavailable("runtime-timeout")));
        assertEquals("bpmn-internal-failure",BpmnDispatchPolicy.failureCode(new RuntimeException("secret")));
    }
}
