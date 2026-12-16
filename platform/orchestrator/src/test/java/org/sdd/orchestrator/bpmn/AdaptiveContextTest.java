package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptiveContextTest {
    final ObjectMapper json=new ObjectMapper();
    final Map<String,String> config=Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","16","adaptive","true");
    final RunPassport.Account account=new RunPassport.Account(){
        public List<RunPassport.Usage> totals(){return List.of();}
        public void accept(RunPassport.Meter meter){}
        public Map<String,String> timingPolicy(){return config;}
        public List<ObjectLedger.Entry> objects(SharedStoryContext context,JsonNode source){return List.of();}
    };
    @Test void allStagesRetainOnlyUnchangedObjectsAndKeepWriteProtocol(){
        var gateway=new AgentInference(null,null,json,account,null);
        var context=new SharedStoryContext(SharedStoryContext.Policy.read(config),"revision",Map.of());
        for(var type:BpmnProductOperations.artifactTypes()){
            var body=json.createObjectNode().put("max_tokens",2048);
            var messages=body.putArray("messages");
            messages.addObject().put("content","system");
            messages.addObject().put("content","user");
            var input=json.createObjectNode().put("artifactType",type);
            input.putObject("retainedObjects").put("A","sha");
            var nodes=input.putObject("artifact").putArray("nodes");
            nodes.addObject().put("id","A");nodes.addObject().put("id","B");
            input.putArray("verifyIds").add("check");
            var m=AdaptiveContext.prepare(gateway,context,body,input,"developer",true);
            assertEquals("DELTA",m.get("route"));
            assertEquals("B",input.at("/artifact/nodes/0/id").asText());
            assertEquals("check",input.at("/verifyIds/0").asText());
            assertEquals(2,nodes.size());
            var producer=json.createObjectNode().put("artifactType",type);
            assertEquals("MCP",AdaptiveContext.prepare(gateway,context,body,producer,"developer",false).get("route"));
        }
    }
    @Test void maskedRepairCannotChangeMeaning(){
        String bad="{\"secret\":\"alpha\" \"checks\":[]}";
        assertEquals("{\"secret\":\"alpha\",\"checks\":[]}",FormatRepair.normalize(bad,m->{
            assertEquals("{S:SS:[]}",m);return "{S:S,S:[]}";
        }));
        assertEquals(bad,FormatRepair.normalize(bad,m->"{S:[]}"));
        assertEquals("{\"id\":\"a,}\"}",FormatRepair.normalize("{\"id\":\"a,}\",}",m->fail()));
        assertEquals("{\"id\":1}",FormatRepair.normalize("\u0060\u0060\u0060json\n{\"id\":1}\n\u0060\u0060\u0060",m->fail()));
        String dup="{\"id\":1,\"id\":2}";
        assertEquals(dup,FormatRepair.normalize(dup,m->fail()));
    }
    @Test void exactCheckAliasesOnly()throws Exception{
        var issue=new BpmnCollectiveReview.Issue("qa-1","first","qa","lead","A","MAJOR","Missing","Fix");
        String raw="{\"checks\":[{\"issueId\":\"qa-1\",\"status\":\"OPEN\",\"reason\":\"test\",\"target\":\"A\"}]}";
        var checks=List.of(issue);
        var fixed=FormatRepair.checks(raw,checks);
        assertEquals("OPEN",CollaborationEngine.verify(json,fixed,checks).checks().getFirst().get("status"));
        for(String invalid:List.of(raw.replace("qa-1","qa-2"),raw.replace("A","B")))
            assertEquals(invalid,FormatRepair.checks(invalid,checks));
    }
    @Test void activationRequiresConfirmedRejection(){
        var task=new BpmnProcessRuntime.Work("review","a","collective.review","AGENT","worker","UNKNOWN",
            Map.of(),"hash",Map.of(),"worker",2,"bpmn-collective-reply-checks");
        assertTrue(RunPassport.configurable(task));
        assertEquals(2,task.attempts());
        assertEquals(config,RunPassport.validate(config));
        assertThrows(IllegalArgumentException.class,()->SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","operationBudget","-1")));
    }
}
