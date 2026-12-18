package org.sdd.orchestrator.bpmn;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProductService.ModelPin;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkRoutingTest {
    @Test void qualityResourcesAndExactProjectPinsAreMandatory(){
        var mapper=new ObjectMapper();
        var input=mapper.createObjectNode();
        var pins=new HashMap<String,ModelPin>();
        for(var stage:BpmnProductOperations.artifactTypes()){
            var trial=input.putObject(stage+"/HIGH").put("suite","f".repeat(64)).put("cases",10)
                .put("minimumPassed",9).put("memoryMiB",8000).put("maxMillis",20000);
            var samples=trial.putArray("samples");
            for(String role:List.of("developer","qa","lead","architect")){
                String revision=role.equals("lead")?"offline":"codex-cli-1";
                pins.put(role,new ModelPin(role,revision,"a".repeat(64)));
                samples.addObject().put("source",role).put("profile",role).put("revision",revision).put("sha256","a".repeat(64))
                    .put("passed",role.equals("qa")?8:10).put("tokens",role.equals("developer")?900:10)
                    .put("millis",100).put("memoryMiB",role.equals("architect")?9000:2000);
            }
        }
        var doc=mapper.valueToTree(TeamPractice.BASE.document());
        ((com.fasterxml.jackson.databind.node.ObjectNode)doc).set("benchmarks",input);
        var config=TeamPractice.parse(doc);
        assertEquals(config,TeamPractice.parse(mapper.valueToTree(config)));
        for(var stage:BpmnProductOperations.artifactTypes()){
            var facts=new EngineeringDecisions.Facts(stage,"HIGH","JAVA","CREATE");
            assertEquals("lead",config.model(facts,pins,false).profile());
            assertEquals("developer",config.model(facts,pins,true).profile());
            var stale=new HashMap<>(pins);
            stale.put("developer",new ModelPin("developer","codex-cli-1","b".repeat(64)));
            assertThrows(ApiError.class,()->config.model(facts,stale,true));
        }
    }
}
