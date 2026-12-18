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
        for(String r:List.of("analyst","architect","product","lead","developer","peer","qa","sdet","devops","operations","security"))humans.put(r,r+"-reviewer");
        var check=BpmnProductRuntimeSupport.check(expanded.xml(),humans);
        assertTrue(check.ready(),()->check.issues().toString());
        var process=new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(expanded.xml(),"BmadPilot",humans);
        assertEquals(16,process.nodes().values().stream().filter(n->n.operationKey().equals("artifact.validate")).count());
        var admitted=new TreeSet<String>();
        for(var n:process.nodes().values())if(n.settings().containsKey("bmadMethod")){
            String method=n.settings().get("bmadMethod");
            var facts=new EngineeringDecisions.Facts(n.settings().get("artifactType"),"STANDARD","DOCUMENT","CREATE");
            var choice=EngineeringDecisions.decide(0,List.of(),facts,method);
            assertFalse(choice.instruction().isBlank());
            assertTrue(choice.steps().contains("BMAD_"+method));
            admitted.add(method);
        }
        assertEquals(Set.of("SLICE","BUILD","CONTEXT","TRIAGE"),admitted);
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
}
