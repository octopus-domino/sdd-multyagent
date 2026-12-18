package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class BrowserSuiteTest {
    final ObjectMapper json=new ObjectMapper();
    final BpmnArtifactProtection.Locks locks=BpmnArtifactProtection.Locks.empty();
    final String good="""
        {"id":"SCN_ADD","steps":[["fill","#a","2"],["value","#a","2"]]}""";
    String source(String cases){
        var doc=json.createObjectNode().put("schemaVersion","1.0").put("stepId","automated-tests")
            .put("title","Tests").put("summary","Suite").put("apiChange","NONE");
        doc.putArray("nodes").addObject().put("id","TEST_BROWSER").put("kind","AUTOTEST")
            .put("title","Browser").put("statement","Test").put("file",BrowserSuite.FILE).putArray("links").add("SCN_ADD");
        doc.putObject("files").put(BrowserSuite.FILE,"{\"cases\":["+cases+"]}").put("src/test/java/UnitTest.java","unchanged");
        return doc.toString();
    }
    ObjectNode fail(String raw){
        var receipt=json.createObjectNode().put("status","FAIL").put("artifactSha256",Workflow.hash(raw));
        receipt.putArray("checks").addObject().put("status","FAIL").put("ruleId","UI-SUITE").put("location","automated-tests");
        return receipt;
    }
    String apply(String raw,TechnicalRepair.Plan plan,String replacements){
        var scope=BpmnReviewFeedback.read(json,plan.feedback(json,raw,"sdet"),raw);
        assertEquals(Set.of(BrowserSuite.TARGET),scope.targets());
        return plan.apply(json,raw,"{\"fixes\":["+replacements+"]}",scope,locks,"automated-tests");
    }
    @Test void existingFailedRevisionFlattensWithoutModelOrSiblingChanges()throws Exception{
        var raw=source(good+",[["+good.replace("ADD","SUB")+"]],["+good.replace("ADD","DIV")+"]");
        var plan=TechnicalRepair.plan(json,raw,fail(raw),8,locks);
        assertNotNull(plan);assertTrue(plan.local());
        var next=apply(raw,plan,"null");
        assertEquals(BrowserSuite.prepare(json,raw,new HashMap<>()),next);
        assertEquals(next,BrowserSuite.prepare(json,next,new HashMap<>()));
        assertEquals(json.readTree(source(good+","+good.replace("ADD","SUB")+","+good.replace("ADD","DIV"))),json.readTree(next));
        assertNull(TechnicalRepair.plan(json,next,fail(raw),8,locks));
        assertNull(TechnicalRepair.plan(json,next,fail(next),8,locks));
        assertNull(TechnicalRepair.plan(json,raw,fail(raw),8,new BpmnArtifactProtection.Locks(Map.of("files",json.readTree(raw).path("files")),Map.of())));
        assertThrows(ApiError.class,()->apply(raw,plan,good));
    }
    @Test void onlyDefectiveScenarioCanBeReplaced()throws Exception{
        var fixed=good.replace("ADD","DIV");
        var raw=source(good+",["+fixed.replace("value","wait")+"]");
        var plan=TechnicalRepair.plan(json,raw,fail(raw),8,locks);
        assertNotNull(plan);assertFalse(plan.local());
        assertEquals(1,plan.edits().size());
        var edit=plan.edits().getFirst();
        assertEquals("/cases/1",edit.path());
        assertFalse(edit.input().toString().contains("SCN_ADD"));
        assertTrue(edit.input().toString().contains("steps[1]"));
        assertThrows(ApiError.class,()->apply(raw,plan,fixed.replace("DIV","NEW")));
        assertThrows(ApiError.class,()->apply(raw,plan,fixed+","+good));
        assertThrows(ApiError.class,()->apply(raw,plan,fixed.replace("value","fill")));
        assertEquals(json.readTree(source(good+","+fixed)),json.readTree(apply(raw,plan,fixed)));
    }
    @Test void rejectAmbiguityAndInvalidShape(){
        for(var bad:List.of("{}", "{\"cases\":[]}","{\"cases\":[],\"cases\":["+good+"]}",
            "{\"cases\":[[]]}","{\"cases\":["+good+"]} {}","{\"cases\":["+good+","+good+"]}",
            "{\"cases\":["+good.replace("#a"," ")+"]}","{\"cases\":["+good.replace("fill","text")+"]}",
            "{\"cases\":["+good.replace("fill","click")+"]}","{\"cases\":["+good.replace("#a","x".repeat(241))+"]}"))
            assertFalse(BrowserSuite.inspect(bad).valid(),bad);
    }
    @Test void appendOfArrayOnCasesPathPreservesEachObject()throws Exception{
        var body=json.createObjectNode().put("max_tokens",8192);
        var rows=body.putArray("messages");
        rows.addObject().put("role","system").put("content","root");
        rows.addObject().put("role","user").put("content","{}");
        var frame=(ObjectNode)json.readTree(source(good));
        frame.remove(List.of("schemaVersion","stepId","files"));
        frame.put("done",true);
        var part=frame.putArray("sections").addObject().put("file",BrowserSuite.FILE).put("append",true);
        part.putArray("path").add("cases");
        part.putArray("value").add(json.readTree(good)).add(json.readTree(good.replace("ADD","DIV")));
        var store=new DocumentAssembly.Store(){String raw;public String load(){return raw;}public void save(String s){raw=s;}};
        var result=ObjectWorkspace.run(json,store,(r,o,w)->new DocumentAssembly.Reply(frame.toString(),"v","sha"),
            body,"bind","automated-tests",false,"agent.execute",new HashMap<>(),json.createObjectNode());
        var file=json.readTree(result.content()).path("files").path(BrowserSuite.FILE).asText();
        assertEquals(2,json.readTree(file).path("cases").size());
        assertTrue(BrowserSuite.inspect(file).valid());
    }
}
