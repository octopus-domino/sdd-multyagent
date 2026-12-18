package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class EngineeringDecisionsTest {
    private final ObjectMapper json=new ObjectMapper();
    private EngineeringDecisions.Row row(String id,String risk){
        return new EngineeringDecisions.Row(id,"*",risk,"*","*","EXPERT","AUTO","FRESH","TRACE","NONE");
    }
    @Test void allStagesAndPhasesUseSameDecisionAsPreview(){
        var rules=List.of(row("sensitive","HIGH"),row("other","*"));
        var body=json.createObjectNode().put("version",7);
        body.set("decisions",json.valueToTree(rules));
        var cases=body.putArray("cases");
        for(String stage:BpmnProductOperations.artifactTypes())for(String phase:List.of("CREATE","REVIEW","REWORK"))
            for(String risk:List.of("HIGH","STANDARD"))cases.add(json.valueToTree(new EngineeringDecisions.Facts(stage,risk,"DOCUMENT",phase)));
        var preview=EngineeringDecisions.simulate(body);
        assertEquals(96,preview.size());
        for(var c:preview){
            assertEquals(EngineeringDecisions.decide(7,rules,c.facts()),c);
            assertEquals(c.facts().risk().equals("HIGH")?"sensitive":"other",c.rule().id());
            assertTrue(c.controls().containsAll(List.of("SCHEMA","GRAPH","TRACE")));
            assertTrue(c.fresh());assertTrue(c.expert());
        }
    }
    @Test void rejectShadowingUnknownOutputsAndUnsafeDelegation(){
        var table=json.valueToTree(List.of(row("all","*"),row("late","HIGH")));
        assertThrows(ApiError.class,()->EngineeringDecisions.parse(table));
        assertThrows(ApiError.class,()->EngineeringDecisions.parse(json.valueToTree(List.of(row("a","STANDARD"),row("b","HIGH"),row("c","MEDIUM"),row("d","*")))));
        for(String key:List.of("check","command","generation","stage","method","reuse")){
            var n=json.createArrayNode();
            var line=n.addObject();line.setAll((com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(row("rule","*")));line.put(key,"SKIP");
            assertThrows(ApiError.class,()->EngineeringDecisions.parse(n));
        }
        var delegate=new EngineeringDecisions.Row("test","code","HIGH","JAVA","REVIEW","AUTO","qa","SAFE","BASE","NONE");
        assertEquals(List.of(delegate),EngineeringDecisions.parse(json.valueToTree(List.of(delegate))));
        assertFalse(EngineeringDecisions.allowed("code","developer"));
        assertFalse(EngineeringDecisions.allowed("requirements","architect"));
    }
    @Test void legacyDocumentAndCheckpointFingerprintAreUnchanged()throws Exception{
        var raw=json.readTree("{\"roles\":{},\"rules\":\"\",\"disabled\":[],\"skills\":[],\"instructions\":{}}");
        var doc=TeamPractice.parse(raw);
        assertEquals(TeamPractice.BASE.document(),doc);
        assertEquals("sha",TeamPractice.BASE.fingerprint("sha"));
        assertEquals(Workflow.hash("sha|team-practice:2"),new TeamPractice.Revision(2,"","",doc).fingerprint("sha"));
        var c=EngineeringDecisions.decide(TeamPractice.BASE,new EngineeringDecisions.Facts("code","HIGH","JAVA","CREATE"));
        assertFalse(c.enabled());assertFalse(c.expert());assertFalse(c.fresh());assertTrue(c.instruction().isEmpty());
    }
    @Test void detectChangedAndRemovedFilesWithoutTrustingProse(){
        var a=json.createObjectNode().put("title","High risk Java");
        var b=a.deepCopy();
        a.putObject("files").put("src/test/java/T.java","v1").put("App.java","same");
        b.putObject("files").put("App.java","same");
        assertEquals("TEST",EngineeringDecisions.change(b,a));
        b.withObject("/files").put("index.html","new");
        assertEquals("MIXED",EngineeringDecisions.change(b,a));
        assertEquals("DOCUMENT",EngineeringDecisions.change(b,b));
    }
    @Test void generateAndAdmitWholeBmadProcess()throws Exception{
        var catalog=new TemplateCatalog(json);
        var members=catalog.packageFor(BmadPackage.ROOT);
        var raw=new LinkedHashMap<String,String>();
        for(var m:members)raw.put(m.id(),catalog.xml(m.id()));
        var generated=BmadPackage.generate(raw);
        assertEquals(generated,BmadPackage.generate(raw));
        var sources=members.stream().map(t->new BpmnPackageCompiler.Source(UUID.randomUUID(),t.id(),t.revision(),
            Workflow.hash(generated.get(t.id())),generated.get(t.id()))).toList();
        var expanded=new BpmnPackageCompiler().expand(sources.getFirst(),sources);
        var humans=new HashMap<String,String>();
        for(String r:List.of("analyst","architect","product","lead","developer","qa","sdet","devops","operations","security"))humans.put(r,r+"-reviewer");
        var check=BpmnProductRuntimeSupport.check(expanded.xml(),humans);
        assertTrue(check.ready(),()->check.issues().toString());
        var process=new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(expanded.xml(),"BmadPilot",humans);
        assertEquals(16,process.nodes().values().stream().filter(n->n.operationKey().equals("artifact.validate")).count());
        assertTrue(process.nodes().values().stream().noneMatch(n->"peer".equals(n.role())||n.settings().getOrDefault("roleScopes","").contains("peer=")));
        var admitted=new TreeSet<String>();
        for(var n:process.nodes().values())if(n.settings().containsKey("bmadMethod")){
            String method=n.settings().get("bmadMethod");
            var facts=new EngineeringDecisions.Facts(n.settings().get("artifactType"),"STANDARD","DOCUMENT","CREATE");
            var choice=EngineeringDecisions.decide(0,List.of(),facts,method);
            assertFalse(choice.instruction().isBlank());
            assertTrue(choice.steps().contains("BMAD_"+method));
            admitted.add(method);
        }
        assertEquals(16,admitted.size());
        assertEquals(MethodLibrary.recipes.keySet(),admitted);
        assertEquals(BpmnProductOperations.artifactTypes(),new HashSet<>(MethodLibrary.stages().values()));
        raw.remove("SDD_C7_Implementation");
        assertThrows(ApiError.class,()->BmadPackage.generate(raw));
    }
    @Test void traceTraversesDependenciesAndTerminatesOnOrphanCycles() throws Exception {
        var c=EngineeringDecisions.decide(1,List.of(row("trace","*")),new EngineeringDecisions.Facts("code","HIGH","JAVA","CREATE"));
        var doc=json.readTree("""
            {"nodes":[{"id":"ok","links":["mid"]},{"id":"orphan","links":["orphan"]}]}
            """);
        var deps=json.readTree("""
            [{"nodes":[{"id":"mid","links":["req"]},{"id":"req","kind":"REQUIREMENT"}]}]
            """);
        var result=DecisionChecks.run(c,doc,null,deps);
        assertEquals(List.of("orphan"),result.examples());
        assertEquals(Workflow.hash(doc.toString()),result.artifactSha256());
    }
    @Test void pinnedDraftSurvivesConsecutiveTeamRevisions(){
        var original=new TeamPractice.Binding(0,Map.of());
        var first=original.advance(3,List.of("partial","parked"));
        var next=first.advance(5,List.of("partial","parked","newDraft"));
        assertEquals(0,next.effective("partial"));
        assertEquals(0,next.effective("parked"));
        assertEquals(3,next.effective("newDraft"));
        assertEquals(5,next.effective("future"));
        assertEquals(5,next.effective(null));
        assertEquals(6,next.advance(6,List.of()).effective("partial"));
        assertThrows(ApiError.class,()->next.advance(4,List.of("partial")));
        assertThrows(ApiError.class,()->new TeamPractice.Binding(2,Map.of("partial",3)));
    }
    @Test void prioritiesCollectAndUniqueCheckTheWholeDomain(){
        var rules=List.of(new EngineeringDecisions.Row("broad","*","*","*","*","AUTO","AUTO","SAFE","BASE","NONE"),
            row("selected","MEDIUM,HIGH"));
        var input=json.valueToTree(rules);
        assertThrows(ApiError.class,()->EngineeringDecisions.parse(input,"UNIQUE"));
        var facts=new EngineeringDecisions.Facts("code","HIGH","JAVA","CREATE");
        var winner=EngineeringDecisions.decide(2,EngineeringDecisions.parse(input,"PRIORITY"),facts,"NONE","PRIORITY");
        assertEquals("selected",winner.rule().id());
        var union=EngineeringDecisions.decide(2,EngineeringDecisions.parse(input,"COLLECT"),facts,"NONE","COLLECT");
        assertEquals(List.of("broad","selected"),union.matches());
        assertTrue(union.expert());assertTrue(union.fresh());
        assertTrue(union.controls().contains("TRACE"));
        assertThrows(ApiError.class,()->EngineeringDecisions.parse(json.valueToTree(List.of(row("bad","HIGH,HIGH"))),"PRIORITY"));
        assertThrows(ApiError.class,()->EngineeringDecisions.parse(input,"SHELL"));
        var other=new EngineeringDecisions.Row("two","*","*","*","*","AUTO","AUTO","SAFE","FAILURE","NONE");
        assertThrows(ApiError.class,()->EngineeringDecisions.parse(json.valueToTree(List.of(other,row("b","HIGH"))),"COLLECT"));
    }
    @Test void matrixAppliesRiskFloorsAndModelSelection(){
        var input=json.createObjectNode();
        var before=input.putObject("before");
        var after=input.putObject("after");
        var rule=new EngineeringDecisions.Row("trace","code","STANDARD","JAVA","REVIEW","AUTO","AUTO","SAFE","TRACE_GATE","NONE");
        before.set("decisions",json.valueToTree(List.of(rule)));
        after.set("decisions",before.get("decisions"));
        after.putObject("riskFloors").put("code/JAVA","MEDIUM");
        after.putObject("riskModels").put("code/MEDIUM","qa");
        var comparison=EngineeringDecisions.compare(input);
        assertEquals(16*3*3*7,comparison.combinations());
        assertEquals(List.of("trace"),comparison.unreachable());
        assertEquals(1,comparison.changes().stream().filter(d->d.removed().contains("TRACE_GATE")).count());
        assertEquals(24,comparison.changes().size());
        assertTrue(comparison.changes().stream().allMatch(d->d.modelAfter().equals("qa")));
        after.put("hitPolicy","invalid");
        assertThrows(ApiError.class,()->EngineeringDecisions.compare(input));
    }
    @Test void fileImpactAndStructuralEvidence()throws Exception{
        var doc=json.readTree("""
            {"files":{"a.java":"new"},"nodes":[{"id":"a","file":"a.java"},{"id":"b","links":["a"]},{"id":"c","links":["x"]}]}
            """);
        var old=doc.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)old.path("files")).put("a.java","old");
        var deps=json.createArrayNode();
        assertEquals(Set.of("a","b"),DecisionChecks.impact(old,doc,deps));
        assertEquals(List.of("c"),DecisionChecks.observe("REFERENCES",doc,old,deps).examples());
        deps.addObject().putArray("nodes").addObject().put("id","x");
        assertEquals(0,DecisionChecks.observe("REFERENCES",doc,old,deps).count());
        ((com.fasterxml.jackson.databind.node.ObjectNode)doc.path("files")).put("pom.xml","changed");
        assertEquals(Set.of("a","b","c"),DecisionChecks.impact(old,doc,deps));
        assertEquals(List.of("pom.xml"),DecisionChecks.observe("FILE_BINDINGS",doc,old,deps).examples());
    }
    @Test void auditBoundToRunAndInputsWithTransitiveImpact()throws Exception{
        var doc=json.readTree("""
            {"stepId":"code","files":{},"nodes":[{"id":"a","links":[]},{"id":"b","links":["a"]},{"id":"c","links":["b"]}]}
            """);
        var old=doc.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)old.at("/nodes/0")).put("title","old");
        assertEquals(Set.of("a","b","c"),DecisionChecks.impact(old,doc,json.createArrayNode()));
        var facts=new EngineeringDecisions.Facts("code","HIGH","JAVA","REVIEW");
        var rule=new EngineeringDecisions.Row("audit","*","*","*","REVIEW","AUTO","AUTO","SAFE","AUDIT","NONE");
        var plan=EngineeringDecisions.decide(1,List.of(rule),facts);
        var run=UUID.randomUUID();var meta=new HashMap<String,Object>();
        var report=DecisionChecks.review(run,plan,doc,old,json.createArrayNode(),meta);
        assertEquals(List.of(),meta.get("cachedChecks"));
        assertEquals("STRUCTURAL_AUDIT",report.measure());
        DecisionChecks.review(run,plan,doc,doc,json.createArrayNode(),meta);
        assertEquals(List.of("TRACE","FAILURE","TYPED","REFERENCES","FILE_BINDINGS"),meta.get("cachedChecks"));
        DecisionChecks.review(UUID.randomUUID(),plan,doc,doc,json.createArrayNode(),meta);
        assertEquals(List.of(),meta.get("cachedChecks"));
        var gate=DecisionChecks.observe("TRACE",doc,old,json.createArrayNode());
        String raw=DecisionChecks.blocker(json,gate,doc.toString(),"code","qa");
        assertEquals("BLOCKER",BpmnCollectiveReview.parse(json,raw,doc.toString(),"code","qa").findings().getFirst().severity());
        assertThrows(ApiError.class,()->BpmnCollectiveReview.parse(json,raw,old.toString(),"code","qa"));
    }
    @Test void titleNormalizationIsLimitedToCosmeticContent(){
        assertEquals("A B é",CheckedRevision.cleanTitle(" A\u00a0  B\te\u0301 "));
        assertEquals("A + B",CheckedRevision.cleanTitle("A + B"));
    }
    @Test void linkedTablesNeverLowerRiskOrAcceptExternalModels()throws Exception{
        var raw=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("""
            {"roles":{},"rules":"","disabled":[],"instructions":{},"skills":[],"riskFloors":{"automated-tests/TEST":"MEDIUM"},
             "riskModels":{"automated-tests/MEDIUM":"lead"}}
            """);
        var doc=TeamPractice.parse(raw);
        var pin=new BpmnProductService.ModelPin("selected","rev","a".repeat(64));
        var input=new EngineeringDecisions.Facts("automated-tests","STANDARD","TEST","REVIEW");
        var result=EngineeringDecisions.decide(new TeamPractice.Revision(3,"","",doc),input);
        assertEquals("MEDIUM",result.facts().risk());
        assertEquals(pin,doc.model(result.facts(),Map.of("lead",pin)));
        assertNull(doc.model(result.facts(),Map.of()));
        var high=new EngineeringDecisions.Facts("automated-tests","HIGH","TEST","CREATE");
        assertEquals(high,EngineeringDecisions.classify(high,doc.riskFloors()));
        raw.withObject("/riskModels").put("automated-tests/HIGH","unknown-profile");
        assertThrows(ApiError.class,()->TeamPractice.parse(raw));
    }
    @Test void calc8DeltaRejectionIsIdleButAnAmbiguousCallIsNot(){
        for(String failure:List.of("bpmn-agent-patch-node-delta","bpmn-agent-patch-source","model-gateway-timeout")){
            var work=new BpmnProcessRuntime.Work("task","activity","collective.integrate","AGENT","worker","UNKNOWN",
                Map.of(),"a".repeat(64),Map.of(),null,4,failure);
            assertEquals(failure.endsWith("-delta"),RunPassport.configurable(work));
        }
    }
}
