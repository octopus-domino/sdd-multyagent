package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class CostControlsTest {
    final ObjectMapper json=new ObjectMapper();
    static final class Draft implements DocumentAssembly.Store{
        String raw;
        public String load(){return raw;}
        public void save(String s){raw=s;}
    }
    ObjectNode wire(){
        var x=json.createObjectNode().put("max_tokens",4096);
        var m=x.putArray("messages");
        m.addObject().put("role","system").put("content","Keep this"+ObjectWorkspace.RULES);
        m.addObject().put("role","user").put("content","{\"objectTask\":{}}");
        return x;
    }
    DocumentAssembly.Result run(Draft store,ObjectWorkspace.Send send){
        return ObjectWorkspace.run(json,store,send,wire(),"bound","test-plan",false,"agent.execute",
            new HashMap<>(Map.of("modelPin","launch")),json.createObjectNode(),new ObjectWorkspace.Pin("rev","sha",Map.of()));
    }
    static final String FIRST="""
        {"batches":[{"meta":{"title":"Examples","summary":"Suite","apiChange":"NONE"},
          "planRows":[["SCN_ONE","AC_SUM","unit","positive"],["SCN_TWO","AC_SUM","unit","zero"]]},
          {"caseGroups":[["AC_SUM","JUnit",[["SCN_ONE","One","add 1","1"]]]]}],"done":false}
        """;
    @Test void severalRowsResumeWithoutChangingThePublishedSchema()throws Exception{
        var store=new Draft();
        var input=json.createObjectNode();
        input.putArray("acceptedDependencies").addObject().put("stepId","requirements").putArray("nodes")
            .addObject().put("id","AC_SUM").put("kind","CRITERION");
        int[] calls={0};
        assertThrows(RunPassport.BudgetPause.class,()->run(store,(r,o,w)->{
            w.plan(r,input,"task",new ArrayList<>(),64000);
            ReplyDelivery.configure(r);
            assertFalse(r.toString().contains("stage_objects"));
            assertTrue(r.toString().contains("Keep this"));
            if(calls[0]++==0)return new DocumentAssembly.Reply(FIRST,"rev","sha");
            throw new RunPassport.BudgetPause("operation-token-limit");
        }));
        String before=store.raw;
        assertNotNull(before);
        assertThrows(ApiError.class,()->run(store,(r,o,w)->new DocumentAssembly.Reply("""
            {"batches":[{"caseGroups":[["AC_SUM","JUnit",[["SCN_TWO","Two","add 0","0"]]]]},
             {"meta":{"title":"Changed title"}}],"done":true}
            ""","rev","sha")));
        assertEquals(before,store.raw);
        var result=run(store,(r,o,w)->{
            w.plan(r,input,"task",new ArrayList<>(),64000);
            var plan=BpmnReviewFeedback.parse(json,r.at("/messages/1/content").asText()).path("workSession");
            assertEquals(0,plan.path("unlinked").asInt());
            assertEquals(1,plan.path("outstanding").asInt());
            assertEquals("SCN_TWO",plan.at("/nextRows/0/0").asText());
            return new DocumentAssembly.Reply("""
                {"caseGroups":[["AC_SUM","JUnit",[["SCN_TWO","Two","add 0","0"]]]],"done":true}
                ""","rev","sha");
        });
        var doc=json.readTree(result.content());
        assertEquals(2,doc.path("nodes").size());assertFalse(doc.has("coveragePlan"));
        assertTrue(doc.at("/nodes/1/statement").asText().contains("add 0"));
    }
    @Test void enforceLimitsAndRejectNestedFrames()throws Exception{
        for(String invalid:List.of("{\"batches\":[],\"done\":true}",FIRST.replace("planRows","done"),
            FIRST.replace("Examples","x".repeat(12001)),FIRST.replace("meta","batches"))){
            var obj=(ObjectNode)json.readTree(invalid);
            assertThrows(ApiError.class,()->ReplyDelivery.unpack(obj,invalid.length(),v->fail(),new ArrayList<>()));
        }
        assertThrows(ApiError.class,()->ReplyDelivery.checkHeader(json.createObjectNode().put("summary","Ошибка stage_objects")));
    }
    @Test void compactTestsUseActualCallsAndStableScenarioIds()throws Exception{
        var node=(ObjectNode)json.readTree("""
            {"kind":"IMPLEMENTATION","file":"src/main/java/demo/Sum.java","facts":{
            "unitTest":"src/test/java/demo/SumTest.java","scenario":"SCN_SUM","method":"add",
            "cases":[["SCN_SUM",[1,2],3],["SCN_NEG",[-1,1],0]]}}
            """);
        var bad=node.deepCopy();
        bad.withObject("/facts").put("method","injected()");
        assertThrows(ApiError.class,()->UnitCases.expand(bad));
        UnitCases.expand(node);
        assertTrue(node.at("/facts/source").asText().contains("assertEquals(3, new Sum().add(1, 2))"));
        assertEquals(Set.of("SCN_SUM","SCN_NEG"),DeveloperTests.checkedMethods(node.path("facts"),node.path("file").asText()));
        ModelFacts.materialize(node);assertTrue(node.path("statement").asText().startsWith("UNIT/1 "));
    }
    @Test void unitClaimsCannotConsumeEndToEndOrBrowserObligations(){
        var input=json.createObjectNode();var deps=input.putArray("acceptedDependencies");
        var plan=deps.addObject().put("stepId","test-plan").putArray("nodes");
        var covered=input.putObject("providedUnitTests").putArray("T.java");
        var ids=deps.addObject().put("stepId","contract-tests").putArray("nodes").addObject().put("kind","CONTRACT_TEST").putArray("links");
        for(String id:List.of("SCN_UNIT_SUM","SCN_WEB_SUM","SCN_E2E_SUM")){
            plan.addObject().put("kind","SCENARIO").put("id",id);ids.add(id);covered.add(id);
        }
        assertEquals(Set.of("SCN_UNIT_SUM"),DeveloperTests.requiredScenarios(deps));
        assertEquals(List.of("SCENARIO:SCN_E2E_SUM","SCENARIO:SCN_WEB_SUM"),
            new WorkSession(json,"automated-tests",input,"task",false,null).missingTests(json.createObjectNode()));
    }
    @Test void fieldRepairCannotChangeTargetStatusOrNumericAnchors()throws Exception{
        var root=json.createObjectNode().put("summary","Без ошибок 422 "+"текст ".repeat(100));
        root.putArray("findings").addObject().put("target","ABC").put("severity","MAJOR").put("observation","Missing").put("recommendation","Fix");
        String input=root.toString();
        assertEquals(input,ReviewFields.shorten(json,input,f->"{\"f0\":\"Без ошибок 400\"}"));
        String fixed=ReviewFields.shorten(json,input,f->{
            assertFalse(f.toString().contains("ABC"));return "{\"f0\":\"Без ошибок 422\"}";
        });
        assertEquals("Без ошибок 422",json.readTree(fixed).path("summary").asText());
        assertEquals(root.path("findings"),json.readTree(fixed).path("findings"));
    }
    @Test void repeatedPageTelemetryUnderstandsPreviousVersions(){
        var seen=new HashSet<String>();
        var base=new RunPassport.Trace(2,120,0,2,0,0,0,0);
        PageHistory.decode(seen,"a,b",base);
        var result=PageHistory.decode(seen,"a:95:FILE,b,c:25:OBJECT",base);
        assertEquals(2,result.earlierPages());assertEquals(95,result.earlierBytes());
        assertEquals(1,result.unknownPageSizes());assertEquals(Map.of("FILE",1),result.pageKinds());
    }
    @Test void dependencySelectionRequiresVerifiedIsolation()throws Exception{
        var packet=(ObjectNode)json.readTree("""
            {"artifact":{"nodes":[{"id":"A","links":["AA"]},{"id":"B","links":["BB"]}]},
             "retainedObjects":{"B":true},"executionEvidence":{"impact":{"changes":[{"id":"A"}],"review":1,"retained":1,"reason":"OBJECT_DELTA"}},
             "acceptedDependencies":[{"nodes":[{"kind":"CRITERION","id":"AA","links":["REQ"]},
             {"kind":"CRITERION","id":"BB","links":["REQ"]},{"id":"REQ","kind":"REQUIREMENT","links":[]}]}]}
            """);
        var invalid=packet.deepCopy();invalid.withObject("/executionEvidence/impact").put("useFullIndex",true);
        assertEquals(0,ReviewInputs.slice(invalid));
        var both=packet.deepCopy();both.withArray("/artifact/nodes/0/links").add("BB");
        assertEquals(0,ReviewInputs.slice(both));
        assertEquals(1,ReviewInputs.slice(packet));
        assertEquals(2,packet.at("/acceptedDependencies/0/nodes").size());
        assertEquals("BB",packet.at("/inputsOfRetainedOnly/0").asText());
    }
    @Test void reportShowsMismatchedCommitsAndMissingDependencies(){
        var e=json.createObjectNode();
        String sha="a".repeat(40);
        var meta=e.putObject("sandbox").put("receipt","ticket").put("verdict","PASS").putObject("_sdd").put("commitSha",sha);
        meta.putObject("receipt").put("commitSha",sha).put("runId","run").put("snapshotSha256",Workflow.hash("run|"+sha))
            .put("status","PASS").put("receiptId","ticket");
        var pr=e.putObject("pullRequest").put("headSha",sha);
        pr.putObject("_sdd").put("verifiedReceipt","ticket");
        for(String stage:FocusedPolicy.REPORTS){
            var report=EvidenceReport.build(json,stage,json.createArrayNode(),e);
            assertTrue(report.path("sameSnapshot").asBoolean());
            assertFalse(report.path("missingStages").isEmpty());
        }
        pr.put("headSha","b".repeat(40));
        assertFalse(EvidenceReport.build(json,"quality-review",json.createArrayNode(),e).path("sameSnapshot").asBoolean());
    }
    @Test void compileOnlyApprovedRuleExamples()throws Exception{
        var deps=json.createArrayNode();
        var n=deps.addObject().put("stepId","requirements").putArray("nodes").addObject().put("id","AC_SUM").put("kind","CRITERION");
        var f=json.createObjectNode().put("rule","TABLE");
        f.set("spec",json.readTree("""
            {"fields":["zero"],"domains":[["yes","no"]],"rows":[["yes","E01"],["no","OK"]],"examples":[["yes","E01"]]}
            """));
        n.put("statement",ModelFacts.render("CRITERION",f));
        var out=RuleScenarios.build(json,deps);
        assertEquals(1,out.size());
        assertEquals("AC_SUM",out.getFirst().at("/links/0").asText());
        assertTrue(out.getFirst().path("statement").asText().contains("E01"));
        assertEquals(out,RuleScenarios.build(json,deps));
    }
    @Test void retainAllStatusesAndKeepNonHttpChecksSeparate(){
        var deps=json.createArrayNode();
        var nodes=deps.addObject().put("stepId","test-plan").putArray("nodes");
        for(String id:List.of("SCN_E2E_SUM","SCN_UNIT_SUM","SCN_WEB_SUM")){
            var f=json.createObjectNode().put("given",id.contains("UNIT")?"JUnit":id.contains("WEB")?"Chromium":"REST")
                .put("when",id.contains("E2E")?"POST /sum":"sum")
                .put("then",id.contains("E2E")?"HTTP 200 and HTTP 422":"value");
            nodes.addObject().put("kind","SCENARIO").put("id",id).put("statement",ModelFacts.render("SCENARIO",f));
        }
        var api=json.createObjectNode();
        var responses=api.putObject("paths").putObject("/sum").putObject("post").put("operationId","sum").putObject("responses");
        for(String status:List.of("200","422"))responses.putObject(status).put("description","case");
        deps.addObject().put("stepId","api").putObject("files").put("openapi.json",api.toString());
        var matrix=ContractMatrix.build(json,deps);
        assertEquals(2,matrix.size());
        assertNotNull(DerivedArtifacts.contracts(json,deps,matrix,BpmnArtifactProtection.Locks.empty()));
    }
    @Test void chooseTransportOnlyOnComparableSamples(){
        var history=new ArrayList<RunPassport.Usage>();
        for(String route:List.of("DIRECT","MCP","DIRECT","MCP")){
            assertFalse(ReviewInputs.preferTools(history,"api","qa",1000,false));
            history.add(new RunPassport.Usage("qa","api","collective.review","model",route.equals("DIRECT")?100L:20L,10L,0L,
                1L,"epoch",route,1000,0,0,0,null,null,null));
        }
        assertTrue(ReviewInputs.preferTools(history,"api","qa",1000,false));
        assertFalse(ReviewInputs.preferTools(history,"api","qa",1000,true));
        assertFalse(ReviewInputs.preferTools(history,"code","qa",1000,false));
    }
    @Test void automatedTestsUseAcceptedScenariosUntilTheLinkedFileIsClosed()throws Exception{
        var input=json.createObjectNode();
        input.putArray("acceptedDependencies").addObject().put("stepId","test-plan").putArray("nodes")
            .addObject().put("kind","SCENARIO").put("id","SCN_E2E_SUM");
        var session=new WorkSession(json,"automated-tests",input,"task",false,null);
        var state=json.createObjectNode();
        var request=wire();
        session.prepare(request,state,new ArrayList<>(),64000);
        assertTrue(request.at("/messages/0/content").asText().contains("Не передавай planRows"));
        assertTrue(request.at("/messages/1/content").asText().contains("SCENARIO:SCN_E2E_SUM"));
        state.putObject("nodes").putObject("TEST_SUM").put("kind","AUTOTEST").put("file","SumTest.java")
            .putArray("links").add("SCN_E2E_SUM");
        assertFalse(session.missingTests(state).isEmpty());
        state.putObject("files").put("SumTest.java","partial");
        state.putObject("open").put("SumTest.java",true);
        assertFalse(session.missingTests(state).isEmpty());
        state.remove("open");
        assertTrue(session.missingTests(state).isEmpty());
        assertTrue(AssemblyFormat.hint("bpmn-assembly-object-format-plan-at-1-batch-0").contains("пропусти planRows"));
    }

    @Test void oldPlansNormalizeWithoutLosingOrOverwritingRows()throws Exception{
        var state=json.createObjectNode();
        var tuple=json.readTree("[\"TEST_ONE\",\"SCN_ONE\",\"api\",\"error\"]");
        for(var rows:List.of(tuple,json.createArrayNode().add(tuple),
            json.createObjectNode().put("id","TEST_ONE").put("ref","SCN_ONE").put("level","api").put("variant","error"))){
            CoverageBoard.accept(state,json.createObjectNode().set("planRows",rows),false,"automated-tests",i->{});
            assertEquals(List.of(tuple),CoverageBoard.pending(state));
        }
        var batch=json.createObjectNode();
        batch.putArray("planRows").addArray().add("TEST_TWO").add("SCN_TWO").add("api").add("ok");
        batch.withArray("planRows").addArray().add("TEST_ONE").add("SCN_OTHER").add("api").add("error");
        var failure=assertThrows(ApiError.class,()->CoverageBoard.accept(state,batch,false,"automated-tests",i->{}));
        assertTrue(failure.code().endsWith("plan-conflict"));
        assertEquals(List.of(tuple),CoverageBoard.pending(state));
        assertThrows(ApiError.class,()->CoverageBoard.accept(state,batch,true,"automated-tests",i->{}));
    }

    @Test void firstBatchLocatesInvalidPlanCellWithoutEchoingTheResponse(){
        var store=new Draft();
        var error=assertThrows(ApiError.class,()->run(store,(r,o,w)->new DocumentAssembly.Reply(
            FIRST.replace("zero","secret".repeat(18)),"rev","sha")));
        String hint=AssemblyFormat.hint(error.code());
        assertTrue(hint.contains("planRows[1]")&&hint.contains("Четвёртое поле"),hint);
        assertFalse(hint.contains("secret"));
    }
}
