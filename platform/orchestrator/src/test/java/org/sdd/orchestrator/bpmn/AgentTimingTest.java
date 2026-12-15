package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentTimingTest {
    @Test void perStageAndAbsoluteTransportGuards(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var settings=Map.of("contextMode","COMPACT","idleSeconds","450","stageTimeouts",stage+"=300");
            assertEquals(settings,RunPassport.validate(settings));
            var timing=AgentTiming.read(settings,stage);
            assertEquals(300,timing.idle());
            assertEquals(350,timing.caller());
            var body=new ObjectMapper().createObjectNode();
            body.putArray("messages").addObject().put("role","system").put("content","SDD-MCP/1 ticket");
            timing.attach(body,"a".repeat(64));
            assertEquals(330,CodexTiming.gatewayTimeout(body,"a".repeat(64),140));
            assertThrows(ApiError.class,()->CodexTiming.gatewayTimeout(body,"b".repeat(64),140));
        }
        assertEquals(600,AgentTiming.read(Map.of(),"test-plan").hard());
        assertThrows(IllegalArgumentException.class,()->AgentTiming.read(Map.of("stageTimeouts","code=600,code=300"),"code"));
        assertThrows(IllegalArgumentException.class,()->AgentTiming.read(Map.of("stageTimeouts","code=901"),"code"));
    }
    @Test void timersAreScopedAndCleanedUp(){
        var key=new AgentTiming.Key("demo","team",UUID.randomUUID(),"t");
        var stop=AgentTiming.start(key,new CodexTiming(600,300));
        assertNull(AgentTiming.progress(new AgentTiming.Key("demo","other",key.run(),"t")));
        assertEquals(600,AgentTiming.progress(key).hard());
        stop.run();
        assertNull(AgentTiming.progress(key));
    }
}
