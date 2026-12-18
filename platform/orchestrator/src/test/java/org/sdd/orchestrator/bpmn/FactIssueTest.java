package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class FactIssueTest {
    private final ObjectMapper json=new ObjectMapper();
    private final StageResumeTest.Store store=new StageResumeTest.Store();
    private final String rev="codex-cli-0.170.0-pilot1",sha=Workflow.hash("pin");
    private DocumentAssembly.Result run(ObjectWorkspace.Send send){
        var body=json.createObjectNode().put("max_tokens",8192);
        var messages=body.putArray("messages");
        messages.addObject().put("role","system").put("content","root");
        messages.addObject().put("role","user").put("content","{\"objectTask\":{}}");
        return ObjectWorkspace.run(json,store,send,body,"stable","code",false,"agent.execute",
            new HashMap<>(Map.of("modelPin","launch")),json.createObjectNode(),new ObjectWorkspace.Pin(rev,sha,Map.of()),
            null,false,true,Set.of("SCN_ZERO"));
    }
    private String restore(String code){
        var w=new BpmnProcessRuntime.Work("task","a","agent.execute","AGENT","developer","UNKNOWN",
            Map.of(),Workflow.hash("input"),Map.of(),"worker",4,code);
        var policy=BpmnAgentRetry.Policy.read(Map.of());
        var view=BpmnAgentRetry.view(w,policy);
        assertTrue(view.canRestore());
        var restored=BpmnAgentRetry.restore(w,policy,"operator",4);
        String hint=BpmnAgentRetry.forStage(BpmnAgentRetry.correction(restored),"code",true,false);
        if(!code.equals("bpmn-assembly-object-facts"))assertTrue(hint.contains(view.formatHint()));
        return hint;
    }
    @Test void oldFailureStillGetsUnitGuidance(){
        String hint=restore("bpmn-assembly-object-facts");
        assertTrue(hint.contains("savedObjects")&&hint.contains("unitTest")&&hint.contains("scenario")&&hint.contains("source"));
    }
    @Test void resumeTwoPagesAndCorrectTestWithoutReplayingJava()throws Exception{
        int[] calls={0};
        var rejected=assertThrows(ModelResponseProcessor.Rejected.class,()->run((r,o,w)->new DocumentAssembly.Reply(switch(++calls[0]){
            case 1->"""
              {"meta":{"title":"Calc","summary":"Summary","apiChange":"NONE"},"nodes":[["+", "CODE_CALC","IMPLEMENTATION","Calc",[],{"unit":"Calc","responsibility":"calculate","check":"zero"}]],"done":false}
              """;
            case 2->"""
              {"files":{"src/main/java/Calc.java":"class Calc { public int zero(){return 0;} }"},"done":false}
              """;
            case 3->"""
              {"batches":[{"nodes":[["+", "TEST_CALC","IMPLEMENTATION","Zero",[],{"unitTest":"src/test/java/CalcTest.java","scenario":"SCN_ZERO","source":"class CalcTest { @Test void zero() {} }"},{"file":"src/main/java/Calc.java"}]]}],"done":true}
              """;
            default->fail();
        },rev,sha)));
        assertEquals(2,json.readTree(store.raw).path("filled").asInt());
        assertTrue(BpmnDispatchPolicy.correctable("agent.execute",rejected.error));
        String hint=restore(rejected.error.code());
        assertTrue(hint.contains("nodes[0]")&&hint.contains("MockMvc"),hint);
        var result=run((r,o,w)->{
            assertTrue(r.at("/messages/1/content").asText().contains("savedObjects"));
            return new DocumentAssembly.Reply("""
                {"nodes":[["+", "TEST_CALC","IMPLEMENTATION","Zero",[],{"file":"src/main/java/Calc.java","unitTest":"src/test/java/CalcTest.java","scenario":"SCN_ZERO","method":"zero","cases":[["SCN_ZERO",[],0]]}]],"done":true}
                """,rev,sha);
        });
        assertEquals(2,result.resumed());
        var doc=json.readTree(result.content());
        assertEquals(2,doc.path("nodes").size());
        assertTrue(doc.at("/nodes/1/statement").asText().startsWith("UNIT/1 "));
        assertEquals("class Calc { public int zero(){return 0;} }",doc.path("files").path("src/main/java/Calc.java").asText());
    }
    @Test void schemaErrorsExposeOnlyTrustedKeys(){
        for(var entry:ModelFacts.SCHEMA.properties()){
            ObjectNode f=json.createObjectNode();
            entry.getValue().fieldNames().forEachRemaining(k->f.put(k,"private-value"));
            String first=f.fieldNames().next();
            f.remove(first);
            var e=assertThrows(ApiError.class,()->ModelFacts.render(entry.getKey(),f));
            assertTrue(AssemblyFormat.hint(e.code()).contains("facts."+first));
            assertFalse(e.code().contains("private"));
        }
    }
    @Test void javaCompilerReportsLineWithoutSource(){
        var e=assertThrows(ApiError.class,()->JavaChecks.tests("class TTest {\n int privateValue = ; }","TTest",null));
        assertTrue(AssemblyFormat.hint(e.code()).contains("строка 2"));
        assertFalse(e.code().contains("privateValue"));
    }
    @Test void reversedColumnsAreTypedAndConflictsRemainErrors()throws Exception{
        var batch=(ObjectNode)json.readTree("""
            {"nodes":[["+", "CODE_CALC","IMPLEMENTATION","Calc",{"unit":"Calc","responsibility":"calculate","check":"zero"},["REQ_CALC"]]]}
            """);
        GraphExchange.expand(batch,false);
        assertEquals("REQ_CALC",batch.at("/nodes/0/links/0").asText());
        assertEquals("Calc",batch.at("/nodes/0/facts/unit").asText());
        var node=(ObjectNode)batch.at("/nodes/0");
        node.put("file","A.java");
        node.withObject("/facts").put("file","B.java");
        ModelFacts.normalizeNew(node);
        assertThrows(ApiError.class,()->ModelFacts.materialize(node));
    }
    @Test void casesMaySupplyMissingScenarioButNeverReplaceOne()throws Exception{
        var node=(ObjectNode)json.readTree("""
          {"kind":"IMPLEMENTATION","file":"src/main/java/Calc.java","facts":{"unitTest":"src/test/java/CalcTest.java","method":"zero","cases":[["SCN_ZERO",[],0]]}}
          """);
        var bad=node.deepCopy();
        bad.withObject("/facts").put("scenario","SCN_OTHER");
        assertThrows(ApiError.class,()->UnitCases.expand(bad));
        UnitCases.expand(node);
        assertEquals("SCN_ZERO",node.at("/facts/scenario").asText());
    }
}
