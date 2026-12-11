package org.sdd.orchestrator;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.BpmnCutoverGuard;
import static org.junit.jupiter.api.Assertions.*;
class BpmnCutoverGuardTest {
 @Test void newAndResumedLegacyRoutingCannotBeUsed(){
  assertTrue(BpmnCutoverGuard.blocked("POST","/v1/runs"));
  assertTrue(BpmnCutoverGuard.blocked("POST","/v1/runs/id/retry"));
  assertTrue(BpmnCutoverGuard.blocked("POST","/v1/approvals/policies"));
  assertTrue(BpmnCutoverGuard.blocked("POST","/v1/approvals/runs/id/sync"));
  assertTrue(BpmnCutoverGuard.blocked("POST","/v1/workspace/runs/id/requirements/edit"));
  assertFalse(BpmnCutoverGuard.blocked("GET","/v1/runs/id"));
  assertFalse(BpmnCutoverGuard.blocked("POST","/v1/bpmn/teams/t/runtime/instances"));
 }
}
