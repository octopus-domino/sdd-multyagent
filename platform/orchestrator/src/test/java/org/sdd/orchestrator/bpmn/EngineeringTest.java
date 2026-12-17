package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class EngineeringTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void contractProducesCompilableSpringTypesOrNothing(@TempDir Path temp)throws Exception{
        var deps=json.createArrayNode();
        deps.addObject().put("stepId","requirements").putArray("nodes").addObject().put("id","REQ_SUM").put("kind","REQUIREMENT");
        var api=deps.addObject().put("stepId","api").put("apiChange","NEW");
        var links=api.putArray("nodes").addObject().put("id","API_SUM").put("kind","INTERFACE").put("operationId","sum").putArray("links").add("REQ_SUM");
        var contract="""
            {"openapi":"3.0.3","paths":{"/sum":{"post":{"operationId":"sum",
             "requestBody":{"content":{"application/json":{"schema":{"$ref":"#/components/schemas/Input"}}}},
             "responses":{"200":{"content":{"application/json":{"schema":{"type":"number"}}}}}}}},
             "components":{"schemas":{"Input":{"type":"object","properties":{"value":{"type":"integer"}}}}}}
            """;
        var files=api.putObject("files").put("openapi.json",contract);
        var seed=Engineering.seed(json,"code",deps);
        assertEquals("SPRING_API",seed.mode());
        var state=json.createObjectNode();
        seed.install(state);
        var source=temp.resolve("GeneratedApi.java");
        Files.writeString(source,state.path("files").path(OpenApiSources.PATH).asText());
        assertTrue(Files.readString(source).contains("record Input("));
        assertEquals(0,javax.tools.ToolProvider.getSystemJavaCompiler().run(null,null,null,
            "-proc:none","-d",temp.toString(),source.toString()));
        for(String bad:List.of(contract.replace("value","class"),contract.replace("#/","https://"),contract.replace("/sum","/sum*"))){
            files.put("openapi.json",bad);
            assertTrue(OpenApiSources.generate(json,deps).isEmpty());
        }
        files.put("openapi.json",contract);
        links.removeAll();
        assertTrue(OpenApiSources.generate(json,deps).isEmpty());
    }

    @Test void graphAndJavaDiagnostics(){
        var d=json.createObjectNode().put("stepId","code");
        var n=d.putArray("nodes");
        n.addObject().put("id","AAA").putArray("links").add("BBB").add("UNKNOWN");
        n.addObject().put("id","BBB").putArray("links").add("AAA");
        d.putObject("files").put("src/main/java/X.java","class X {void f(){try{f();}catch(Exception e){}}}  ");
        var a=Engineering.audit(d,json.createArrayNode());
        assertEquals(2,a.cycles());assertEquals(1,a.unresolved());assertEquals(1,a.unboundFiles());
        assertEquals(1,a.findings().get("TRAILING_SPACE"));assertEquals(1,a.findings().get("EMPTY_CATCH"));
    }

    @Test void approvedRowsIncludeUnillustratedBranches() throws Exception{
        var deps=json.createArrayNode();
        var n=deps.addObject().put("stepId","requirements").putArray("nodes").addObject().put("id","AC_SUM").put("kind","CRITERION");
        var f=json.createObjectNode().put("rule","TABLE");
        f.set("spec",json.readTree("""
            {"fields":["zero"],"domains":[["yes","no"]],"rows":[["yes","E01"],["no","OK"]],"examples":[["yes","E01"]]}
            """));
        n.put("statement",ModelFacts.render("CRITERION",f));
        assertEquals(2,RuleScenarios.exhaustive(json,deps).size());
    }

    @Test void qualityRequiresCurrentEvidence(){
        var deps=json.createArrayNode();
        var stages=new TreeSet<>(BpmnArtifactPolicy.current().rule("quality-review").dependsOn());
        stages.addAll(List.of("code","test-plan","automated-tests"));
        String sha="a".repeat(40);
        var evidence=json.createObjectNode();
        evidence.putObject("pullRequest").put("headSha",sha).putObject("_sdd").put("verifiedReceipt","ticket");
        var meta=evidence.putObject("sandbox").put("receipt","ticket").put("verdict","PASS").putObject("_sdd")
            .put("commitSha",sha).put("methodCount",1).put("nonPassingMethods",0);
        meta.putObject("caseExecution").put("SCN_ONE","PASS");
        var files=meta.putObject("receipt").put("runId","run").put("receiptId","ticket").put("commitSha",sha)
            .put("status","PASS").put("snapshotSha256",Workflow.hash("run|"+sha)).putObject("files");
        for(String stage:stages){
            var d=deps.addObject().put("stepId",stage);
            var n=d.putArray("nodes").addObject().put("id","ID_"+deps.size());
            switch(stage){
                case "code"->{n.put("kind","IMPLEMENTATION").put("file","App.java");d.putObject("files").put("App.java","app");files.put("App.java",Workflow.hash("app"));meta.put("codeSha256",Workflow.hash(d.toString()));}
                case "test-plan"->{n.put("kind","SCENARIO").put("id","SCN_ONE");meta.put("planSha256",Workflow.hash(d.toString()));}
                case "automated-tests"->{
                    n.put("kind","AUTOTEST").put("file","AppTest.java").putArray("links").add("SCN_ONE");
                    d.putObject("files").put("AppTest.java","test");files.put("AppTest.java",Workflow.hash("test"));
                    meta.put("testsSha256",Workflow.hash(d.toString()));
                }
            }
        }
        var locks=BpmnArtifactProtection.Locks.empty();
        assertNotNull(Engineering.quality(json,deps,evidence,locks));
        files.put("App.java",Workflow.hash("different"));
        assertNull(Engineering.quality(json,deps,evidence,locks));
    }
    @Test void newRunbookGetsRecoveryAndResumedRunbookKeepsItsOwnProgress()throws Exception{
        var deps=json.createArrayNode();
        var d=deps.addObject().put("stepId","deployment");
        d.putObject("files").put("deploy.sh","echo deploy");
        var f=json.createObjectNode().put("unit","API").put("environment","local").put("check","health").put("rollback","restore");
        d.putArray("nodes").addObject().put("id","DEP_API").put("file","deploy.sh").put("kind","DEPLOYMENT")
            .put("statement",ModelFacts.render("DEPLOYMENT",f));
        var seed=Engineering.seed(json,"runbook",deps);
        assertEquals("OPERATIONS",seed.mode());
        var store=new WorkSessionTest.Store();
        var fixture=new WorkSessionTest();
        var metrics=new HashMap<String,Object>();
        var attempts=new java.util.concurrent.atomic.AtomicInteger();
        ObjectWorkspace.Send send=(request,op,w)->{
            assertTrue(request.toString().contains("DEP_API")||request.toString().contains("OPS_"));
            if(attempts.incrementAndGet()==1)return new DocumentAssembly.Reply("""
                {"meta":{"title":"Operations","summary":"Recovery","apiChange":"NONE"},"done":false}
                """,fixture.rev,"hash");
            if(attempts.get()==2)throw new IllegalStateException("interrupt");
            return new DocumentAssembly.Reply("""
                {"nodes":[{"id":"OPS_EXTRA","kind":"RUNBOOK","title":"Additional","statement":"Check health","links":["DEP_API"]}],"done":true}
                """,fixture.rev,"hash");
        };
        assertThrows(IllegalStateException.class,()->ObjectWorkspace.run(json,store,send,fixture.body(),"binding","runbook",false,
            "agent.execute",metrics,json.createObjectNode(),null,null,false,false,Set.of(),TestCompiler.EMPTY,List.of(),seed));
        assertNotNull(store.raw);
        var result=ObjectWorkspace.run(json,store,send,fixture.body(),"binding","runbook",false,
            "agent.execute",metrics,json.createObjectNode(),null,null,false,false,Set.of(),TestCompiler.EMPTY,List.of(),Engineering.Seed.EMPTY);
        assertEquals(2,json.readTree(result.content()).path("nodes").size());
        assertTrue(result.content().contains("restore"));
        assertEquals("OPERATIONS",metrics.get("engineeringMode"));
    }

    @Test void explicitHttpExamplesRespectVerbAndBody(){
        var deps=json.createArrayNode();
        var n=deps.addObject().put("stepId","test-plan").putArray("nodes").addObject().put("kind","SCENARIO").put("id","SCN_HTTP");
        deps.addObject().put("stepId","code").putObject("files").put("src/main/java/example/App.java","package example;\n@SpringBootApplication\nclass App {}");
        deps.addObject().put("stepId","contract-tests").putArray("nodes").addObject().put("kind","CONTRACT_TEST").putArray("links").add("SCN_HTTP");
        for(String verb:List.of("GET","POST","PUT","PATCH","DELETE")){
            boolean body=!Set.of("GET","DELETE").contains(verb);
            var f=json.createObjectNode().put("given",body?"{}":"-").put("when",verb+" /sum").put("then","HTTP 200 {}");
            n.put("statement",ModelFacts.render("SCENARIO",f));
            var check=TestCompiler.plan(deps,Map.of()).checks().getFirst().source();
            assertTrue(check.contains("mvc.perform("+verb.toLowerCase(Locale.ROOT)+"("));
            assertEquals(body,check.contains(".content("));
            n.put("statement",ModelFacts.render("SCENARIO",f.put("given",body?"-":"{}")));
            assertTrue(TestCompiler.plan(deps,Map.of()).checks().isEmpty());
        }
    }

    @Test void allStagesGetDiagnosticsAndRulesDoNotInventLinks(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var d=json.createObjectNode().put("stepId",stage);
            d.putArray("nodes").addObject().put("kind","REQUIREMENT").put("id","REQ_X").putArray("links").add("MISSING");
            String original=d.toString();
            var audit=Engineering.audit(d,json.createArrayNode());
            assertEquals(1,audit.unresolved());
            if("requirements".equals(stage))assertEquals(1,audit.findings().get("UNCOVERED"));
            assertEquals(original,d.toString());
        }
    }
    @Test void codeCountsEmbeddedUnitTestsBeforeTheyBecomeFiles()throws Exception{
        var deps=json.createArrayNode();
        deps.addObject().put("stepId","test-plan").putArray("nodes").addObject().put("kind","SCENARIO").put("id","SCN_SUM");
        var unit=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("""
            {"id":"IMPL_SUM","kind":"IMPLEMENTATION","file":"src/main/java/demo/Sum.java","facts":{
            "unitTest":"src/test/java/demo/SumTest.java","scenario":"SCN_SUM","method":"add","cases":[["SCN_SUM",[1,2],3]]}}
            """);
        UnitCases.expand(unit);ModelFacts.materialize(unit);
        var code=json.createObjectNode().put("stepId","code");
        code.putObject("files").put("src/main/java/demo/Sum.java","package demo; class Sum {int add(int a,int b){return a+b;}}");
        assertEquals(1,Engineering.audit(code,deps).findings().get("UNIT_FILE"));
        code.putArray("nodes").add(unit);
        var audit=Engineering.audit(code,deps);
        assertEquals(1,audit.tests());
        assertFalse(audit.findings().containsKey("UNIT_FILE"));
    }

    @Test void localSeparatorsNeverChangeValues(){
        String raw="{\"value\" 15 \"list\":[true false]}";
        assertEquals("{\"value\":15,\"list\":[true,false]}",FormatRepair.normalize(raw,FormatRepair::separators));
        String duplicate="{\"x\":0 \"x\":1}";
        assertEquals(duplicate,FormatRepair.normalize(duplicate,FormatRepair::separators));
    }
}
