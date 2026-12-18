package org.sdd.orchestrator.bpmn;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MethodExecutionTest {
    @Test void allRecipesRunWithoutApprovingIncompleteMaterial(){
        var mapper=new ObjectMapper();
        assertEquals(16,MethodLibrary.recipes.size());
        for(var entry:MethodLibrary.recipes.entrySet()){
            var stage=entry.getValue().stage();
            var facts=new EngineeringDecisions.Facts(stage,"STANDARD","DOCUMENT","CREATE");
            var choice=EngineeringDecisions.decide(1,List.of(),facts,entry.getKey());
            var data=mapper.createObjectNode();
            data.putArray("acceptedDependencies");
            var doc=mapper.createObjectNode().put("stepId",stage);
            doc.putArray("nodes");
            var first=choice.attach(Map.of(),mapper,doc.toString(),data);
            var proof=(MethodExecution.Result)first.get("methodResult");
            assertEquals(4,proof.steps().size());
            assertNotEquals("REVIEW",proof.next());
            assertEquals(first,choice.attach(Map.of(),mapper,doc.toString(),data));
            data.putObject("executionEvidence").put("version",2);
            assertNotEquals(first,choice.attach(Map.of(),mapper,doc.toString(),data));
        }
    }
}
