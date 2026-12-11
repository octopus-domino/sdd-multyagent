package org.sdd.orchestrator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.BpmnArtifactProtection;
import static org.junit.jupiter.api.Assertions.*;
class BpmnArtifactProtectionTest {
 @Test void previousHumanEditsSurviveLaterRevisions()throws Exception{
  var m=new ObjectMapper();
  var initial=m.readTree("{\"schemaVersion\":\"1.0\",\"stepId\":\"requirements\",\"nodes\":[{\"id\":\"REQ_1\",\"kind\":\"REQUIREMENT\",\"statement\":\"old\"}]}");
  var edited=m.readTree(initial.toString().replace("old","human rule"));
  var locks=BpmnArtifactProtection.edited(initial,edited,BpmnArtifactProtection.Locks.empty());
  assertDoesNotThrow(()->BpmnArtifactProtection.verify(edited,locks));
  assertThrows(IllegalArgumentException.class,()->BpmnArtifactProtection.verify(initial,locks));
 }
}
