package org.sdd.orchestrator;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import static org.junit.jupiter.api.Assertions.*;

class BpmnDataflowAdmissionTest {
    private static DraftProcessCompiler.Compiled graph(boolean bypass){
        String prefix="<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'><process id='p'>";
        String body="<startEvent id='start'/><exclusiveGateway id='split'/><userTask id='produce'/><exclusiveGateway id='join'/><userTask id='consume'/><endEvent id='end'/>"+
            "<sequenceFlow id='f1' sourceRef='start' targetRef='split'/><sequenceFlow id='f2' sourceRef='split' targetRef='produce'/>"+
            "<sequenceFlow id='f3' sourceRef='produce' targetRef='join'/><sequenceFlow id='f4' sourceRef='join' targetRef='consume'/>"+
            "<sequenceFlow id='f5' sourceRef='consume' targetRef='end'/>";
        if(bypass)body+="<sequenceFlow id='bypass' sourceRef='split' targetRef='join'/>";
        String v=DraftProcessCompiler.variable("artifact");
        return new DraftProcessCompiler.Compiled(prefix+body+"</process></definitions>",Map.of(
            "produce",new Node("produce",Kind.AGENT,"analyst","agent.execute",1,Map.of(),Map.of("artifact",v)),
            "consume",new Node("consume",Kind.HUMAN,"analyst","human.decide",1,Map.of("artifact",v),Map.of())));
    }
    @Test void valueMustBeProducedOnEveryBranch(){
        assertTrue(BpmnDataflowAdmission.check(graph(false),Set.of()).isEmpty());
        var problems=BpmnDataflowAdmission.check(graph(true),Set.of());
        assertEquals(1,problems.size());assertEquals("consume",problems.getFirst().activity());
    }
    @Test void productParallelGateIsExplicitlyNotAdmitted(){
        var graph=graph(false);
        var parallel=new DraftProcessCompiler.Compiled(graph.xml().replace("exclusiveGateway","parallelGateway"),graph.nodes());
        assertFalse(BpmnDataflowAdmission.check(parallel,Set.of()).isEmpty());
    }
}
