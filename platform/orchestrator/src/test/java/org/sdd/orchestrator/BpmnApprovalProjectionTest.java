package org.sdd.orchestrator;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.BpmnApprovalProjection;
import static org.junit.jupiter.api.Assertions.*;

class BpmnApprovalProjectionTest {
 @Test void rolesAreReadFromTheSameAuthoringXml()throws Exception{
    try(var stream=getClass().getResourceAsStream("/bpmn-library/SDD_Requirements.bpmn")){
        assertNotNull(stream);
        String xml=new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        var original=BpmnApprovalProjection.extract(xml);
        var arch=original.stream().filter(s->s.activityId().endsWith("_arch")).findFirst().orElseThrow();
        assertEquals("architect",arch.role());
        assertEquals("human.decide",arch.operation());
        var changed=BpmnApprovalProjection.extract(xml.replace("sdd:roleKey=\"architect\"","sdd:roleKey=\"lead\""));
        assertEquals("lead",changed.stream().filter(s->s.activityId().equals(arch.activityId())).findFirst().orElseThrow().role());
        assertTrue(original.stream().anyMatch(s->s.operation().equals("human.review")));
        assertTrue(original.stream().anyMatch(s->s.activityId().endsWith("_owner")&&s.role().equals("analyst")));
    }
 }
}
