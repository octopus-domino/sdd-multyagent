package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryPlanTest {
    private final ObjectMapper json=new ObjectMapper();
    private ObjectNode source(){
        var input=json.createObjectNode();
        var deps=input.putArray("acceptedDependencies");
        var plan=deps.addObject().put("stepId","test-plan").putArray("nodes");
        plan.addObject().put("kind","SCENARIO").put("id","SCN_SUM").put("statement","3").putArray("links").add("REQ_SUM");
        var code=deps.addObject().put("stepId","code");
        code.putObject("files").put("src/main/java/demo/App.java","package demo;\n@SpringBootApplication\nclass App {}");
        input.putObject("providedUnitTests").putArray("SumTest.java").add("SCN_SUM");
        return input;
    }
    @Test void routeKeepsOriginalAndPinsExpectedValues(){
        var input=source();
        var original=input.deepCopy();
        for(String stage:BpmnProductOperations.artifactTypes()){
            var route=DeliveryPlan.build(stage,input,"DELTA",2);
            assertFalse(route.lens().isBlank());
            assertEquals("UNIT",route.obligations().get("SCN_SUM"));
            assertEquals(2,route.practiceVersion());
            assertEquals(original,input);
        }
        var prior=DeliveryPlan.build("code",input,"GENERATE",2);
        ((ObjectNode)input.at("/acceptedDependencies/0/nodes/0")).put("statement","4");
        input.putObject("artifact").put("apiChange","MODIFIED");
        var current=DeliveryPlan.build("code",input,"GENERATE",2);
        assertEquals("HIGH",current.risk());
        assertNotEquals(prior.matrixSha256(),current.matrixSha256());
    }
    @Test void cannotDelegateIndependentChecks(){
        for(String id:List.of("SCN_WEB_A","SCN_E2E_A")){
            var input=source();
            input.withArray("/acceptedDependencies/0/nodes").addObject().put("kind","SCENARIO").put("id",id);
            input.withArray("/providedUnitTests/SumTest.java").add(id);
            assertEquals("INDEPENDENT",DeliveryPlan.build("automated-tests",input,"GENERATE",1,List.of(id)).obligations().get(id));
        }
    }
    @Test void validatedUnitOnlyRoundTripAndExactMethodProof()throws Exception{
        var deps=source().path("acceptedDependencies");
        var unit=(ObjectNode)json.readTree("""
            {"kind":"IMPLEMENTATION","file":"src/main/java/demo/Sum.java","facts":{
            "unitTest":"src/test/java/demo/SumTest.java","scenario":"SCN_SUM","method":"add","cases":[["SCN_SUM",[1,2],3]]}}
            """);
        UnitCases.expand(unit);
        ModelFacts.materialize(unit);
        var code=(ObjectNode)deps.get(1);
        code.putArray("nodes").add(unit);
        code.withObject("/files").put("src/main/java/demo/Sum.java","package demo;\nclass Sum {}");
        var units=DeveloperTests.collect(code,deps,false);
        var plan=TestCompiler.plan(deps,units);
        assertTrue(plan.complete());
        var result=plan.finish(json,units,deps,BpmnArtifactProtection.Locks.empty());
        assertEquals("UNIT_REUSE",result.receipt().get("mode"));
        var doc=json.readTree(result.content());
        var path="src/test/java/demo/SumTest.java";
        var files=Map.of(path,doc.path("files").path(path).asText());
        var key=Workflow.hash("demo.SumTest#SCN_SUM");
        assertTrue(TestEvidence.match(doc,files,Map.of(),List.of()).isEmpty());
        for(String status:List.of("PASS","FAIL","SKIP","UNKNOWN")){
            assertEquals(Map.of("SCN_SUM",status),TestEvidence.match(doc,files,Map.of(key,status),List.of()));
            assertTrue(TestEvidence.match(doc,Map.of(path,"changed"),Map.of(key,status),List.of()).isEmpty());
        }
        code.withObject("/files").put("src/main/resources/static/index.html","<form>");
        assertFalse(TestCompiler.plan(deps,units).complete());
    }
    @Test void malformedProofRejectedAndOldReceiptsUnchanged(){
        assertThrows(ApiError.class,()->TestEvidence.methods(json.createObjectNode().put("bad","PASS")));
        assertThrows(ApiError.class,()->TestEvidence.methods(json.createObjectNode().put("a".repeat(64),"yes")));
        var old=new BpmnSandboxExecutor.Evidence("a","b","c","d","e","f","PASS",Map.of());
        assertFalse(json.valueToTree(old).has("testMethods"));
    }
    @Test void commonActionPreservesBlockerAndOriginalIds(){
        var rows=List.of(new BpmnCollectiveReview.Issue("a","1","qa","developer","x","MINOR","obs","same"),
            new BpmnCollectiveReview.Issue("b","2","lead","developer","x","BLOCKER","obs","same"),
            new BpmnCollectiveReview.Issue("c","3","qa","developer","x","MINOR","obs","other"));
        assertEquals(List.of(new DeliveryPlan.Cause(List.of("a","b"),"BLOCKER")),DeliveryPlan.groups(rows));
    }
    @Test void explicitConstraintsAreScopedAndVersioned(){
        var a=new TeamPractice.Skill("a","developer","code","@require UNIT_TESTS",true);
        var b=new TeamPractice.Skill("b","developer","","@forbid UNIT_TESTS",true);
        var c=new TeamPractice.Skill("c","developer","developer-review","@forbid UNIT_TESTS",true);
        assertThrows(ApiError.class,()->DeliveryPlan.validate(new TeamPractice.Document("",Map.of(),Map.of(),List.of(),List.of(a,b))));
        DeliveryPlan.validate(new TeamPractice.Document("",Map.of(),Map.of(),List.of(),List.of(a,c)));
        assertThrows(ApiError.class,()->DeliveryPlan.preflight(List.of("@forbid HUMAN_APPROVAL")));
    }
}
