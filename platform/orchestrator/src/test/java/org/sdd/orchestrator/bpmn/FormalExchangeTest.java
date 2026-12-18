package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class FormalExchangeTest {
    private final ObjectMapper json=new ObjectMapper();
    private final String pin="3:"+"d".repeat(64);
    private final Map<String,String> config=Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","8","modelPin",pin);
    private ObjectNode requirement(){
        return json.createObjectNode().put("actor","Клиент").put("when","Введены два числа").put("action","Сложить").put("result","Сумма");
    }
    private ObjectNode base(){
        var doc=json.createObjectNode().put("stepId","requirements").put("schemaVersion","1.0");
        var nodes=doc.putArray("nodes");
        for(String id:List.of("REQ_ONE","REQ_TWO")){
            var n=nodes.addObject().put("id",id).put("kind","REQUIREMENT").put("title",id);
            n.putArray("links");n.set("facts",requirement());ModelFacts.materialize(n);
        }
        doc.putObject("files");return doc;
    }
    @Test void checkedActivationAndReversibleProjection(){
        assertEquals(config,RunPassport.validate(config));
        for(String key:List.of("modelPin","mcpReads","strategy")){
            var bad=new HashMap<>(config);bad.put(key,"none");
            assertThrows(ApiError.class,()->RunPassport.validate(bad));
        }
        assertEquals(requirement(),ModelFacts.parse("REQUIREMENT",ModelFacts.render("REQUIREMENT",requirement())));
        assertNull(ModelFacts.parse("REQUIREMENT","Сложение"));
        assertThrows(ApiError.class,()->ModelFacts.render("REQUIREMENT",requirement().put("result","x\ny")));
        assertThrows(ApiError.class,()->ModelFacts.render("REQUIREMENT",requirement().put("unexpected",1)));
        for(var kind:ProductModel.KINDS){
            if(kind.equals("PROCESS")){
                String process="{\"nodes\":[{\"id\":\"s\",\"type\":\"startEvent\",\"name\":\"Start\"}],\"flows\":[]}";
                assertEquals(process,ProductModel.normalize(kind,process));
                assertThrows(ApiError.class,()->ProductModel.normalize(kind,"{}"));
            }else assertTrue(ModelProgram.executable(kind)||ModelFacts.SCHEMA.has(kind));
        }
    }
    @Test void allStagesGetObjectsOrAddressesWithoutGuessing()throws Exception{
        for(var stage:BpmnProductOperations.artifactTypes()){
            assertTrue(ModelFacts.instruction(stage).contains("facts"));
            var data=json.createObjectNode().put("artifactType",stage);
            var dep=base();((ObjectNode)dep.at("/nodes/1")).put("statement","legacy");
            data.putArray("acceptedDependencies").add(dep);
            var original=data.deepCopy();
            var metrics=new HashMap<String,Object>();
            ObjectTasks.prepare(data,"developer",false,true);
            ModelExchange.prepare(data,metrics,pin);
            assertEquals(requirement(),data.at("/acceptedDependencies/0/objects/0/facts"));
            assertTrue(data.at("/acceptedDependencies/0/objects/1/legacy").asBoolean());
            assertEquals("legacy",data.at("/acceptedDependencies/0/objects/1/statement").asText());
            assertEquals("legacy",original.at("/acceptedDependencies/0/nodes/1/statement").asText());
        }
    }
    @Test void typedAdditionDoesNotInvalidateAnIndependentRequirement(){
        var doc=base();var next=doc.deepCopy();
        var n=next.withArray("nodes").addObject().put("id","CRT_ONE").put("kind","CRITERION");
        n.putArray("links").add("REQ_ONE");n.putObject("facts").put("given","1").put("when","+1").put("then","2");
        ModelFacts.materialize(n);
        assertEquals(Set.of("REQ_TWO"),IncrementalReview.retained(doc,next,Set.of()).keySet());
        assertTrue(IncrementalReview.retained(doc,next.put("summary","changed"),Set.of()).isEmpty());
    }
    @Test void operationsRespectScopeAndKeepEvidence(){
        String raw=base().toString(),hash=Workflow.hash(raw);
        var scope=new BpmnReviewFeedback.Scope(hash,"analyst","person",List.of(new BpmnReviewFeedback.Remark("REQ_ONE","fix")),false);
        var patch=json.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",hash);
        patch.putObject("files");patch.putObject("fields");
        var item=patch.putArray("nodes").addObject().put("id","REQ_ONE").put("op","LINK").put("target","REQ_TWO");
        var locks=BpmnArtifactProtection.Locks.empty();
        var applied=BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements");
        assertTrue(ModelFacts.changes(base(),BpmnReviewFeedback.parse(json,applied.content())).contains("LINK REQ_ONE → REQ_TWO"));
        item.remove("target");item.put("op","DELETE");
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements"));
        item.remove("op");item.putObject("set").set("facts",requirement().put("action","Вычесть"));
        assertTrue(BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements").content().contains("Вычесть"));
        item.put("id","REQ_TWO");
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements"));
    }
    @Test void formalWorkspaceRejectsProseAndRendersFacts()throws Exception{
        var store=new DocumentAssembly.Store(){public String load(){return null;}public void save(String s){}};
        var metrics=new HashMap<String,Object>();metrics.put("modelPin",pin);
        var response=json.createObjectNode().put("done",true);
        response.putObject("meta").put("title","Title").put("summary","Summary").put("apiChange","NONE");
        var n=response.putArray("nodes").addObject().put("kind","REQUIREMENT").put("id","REQ_A").put("title","Sum");
        n.putArray("links");n.set("facts",requirement());
        var result=ObjectWorkspace.run(json,store,(request,op,w)->{
            assertThrows(ApiError.class,()->w.stage(base().toString().replace(ModelFacts.render("REQUIREMENT",requirement()).split("\n")[0],"prose")));
            return new DocumentAssembly.Reply(response.toString(),"v","sha");
        },json.createObjectNode(),"pin","requirements",false,"agent.execute",metrics);
        assertEquals(requirement(),ModelFacts.project(json.readTree(result.content()).at("/nodes/0")).get("facts"));
    }

    @Test void onlyAcceptedCriteriaFeedRuleGenerators()throws Exception{
        var doc=base();
        var c=doc.withArray("nodes").addObject().put("id","CRT_1").put("kind","CRITERION").put("title","Rule");
        c.putArray("links").add("REQ_ONE");
        c.putObject("facts").put("rule","TABLE").set("spec",json.readTree(ProductModelTest.TABLE));
        ModelFacts.materialize(c);
        String body=TeamObjectMemory.canonical(c);
        var row=new ObjectLedger.Entry("requirements",2,"CRT_1","CRITERION",body,Workflow.hash(body),List.of("REQ_ONE"));
        var task=json.createObjectNode();
        task.set("artifact",doc);
        assertTrue(ModelContext.generated(ModelExchange.canonical(List.of(row),task),task,"code").isEmpty());
        task.putArray("acceptedDependencies").add(doc);
        var rows=ModelExchange.canonical(List.of(row),task);
        assertEquals(4,ModelContext.generated(rows,task,"code").size());
        var vectors=CheckedRevision.vectors(json,rows,task,"automated-tests");
        assertEquals(1,vectors.size());
        assertFalse(json.readTree(vectors.get(0).body()).path("cases").isEmpty());
        assertEquals(Workflow.hash(vectors.get(0).body()),vectors.get(0).sha());
        assertTrue(CheckedRevision.vectors(json,rows,task,"requirements").isEmpty());
        var graph=new ProductGraph();
        graph.artifact("run","requirements",doc,"rev",json.createObjectNode());
        var frame=new ProductGraphStore.Frame("head",2,List.of(),graph.nodes.values(),Map.of(),List.of(),UUID.randomUUID());
        var node=graph.nodes.values().stream().filter(n->n.id().equals("CRT_1")).findFirst().orElseThrow();
        var result=ModelProgram.run(frame,"head",node.key(),json.createArrayNode().add("yes"),"java");
        assertEquals("E01",result.output());
        assertTrue(rows.stream().anyMatch(e->e.id().equals("rule:CRT_1")));
    }
    @Test void graphFieldsAndEdgesAreAtomicAndScoped(){
        String raw=base().toString(),hash=Workflow.hash(raw);
        var scope=new BpmnReviewFeedback.Scope(hash,"analyst","person",List.of(new BpmnReviewFeedback.Remark("REQ_ONE","fix")),false);
        var patch=json.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",hash);
        patch.putObject("files");patch.putObject("fields");
        var row=patch.putArray("nodes").addArray().add("~").add("REQ_ONE");
        row.addObject().put("action","Вычесть");
        row.addObject().putArray("add").add("REQ_TWO");
        GraphExchange.expand(patch,true);
        var locks=BpmnArtifactProtection.Locks.empty();
        var result=BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements");
        var node=BpmnReviewFeedback.parse(json,result.content()).at("/nodes/0");
        assertEquals(requirement().put("action","Вычесть"),ModelFacts.project(node).path("facts"));
        assertEquals("REQ_TWO",node.at("/links/0").asText());
        var op=(ObjectNode)patch.at("/nodes/0");
        op.put("id","REQ_TWO");
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements"));
        op.put("id","REQ_ONE").withObject("/set/delta").put("other","bad");
        assertThrows(ApiError.class,()->BpmnAgentPatch.apply(json,raw,patch.toString(),scope,locks,"requirements"));
    }
    @Test void graphRowsAreLosslessAndNeverIncreaseRequestSize(){
        var data=json.createObjectNode();
        var doc=base();
        var nodes=doc.withArray("nodes");
        for(int i=0;i<32;i++)nodes.add(((ObjectNode)nodes.get(0)).deepCopy().put("id","REQ_"+i));
        data.set("artifact",doc);
        var wire=json.createObjectNode();
        var messages=wire.putArray("messages");messages.addObject();
        var user=messages.addObject().put("content",data.toString());
        int before=org.sdd.common.Input.utf8Bytes(wire.toString());
        var metrics=new HashMap<String,Object>();
        GraphExchange.pack(json,wire,metrics);
        assertEquals(34,metrics.get("graphRows"));
        assertEquals(before-org.sdd.common.Input.utf8Bytes(wire.toString()),metrics.get("graphSavedBytes"));
        assertTrue((int)metrics.get("graphSavedBytes")>0);
        var table=BpmnReviewFeedback.parse(json,user.path("content").asText()).at("/artifact/nodes");
        for(int i=0;i<nodes.size();i++){
            var decoded=json.createObjectNode();
            if(table.get("common") instanceof ObjectNode common)decoded.setAll(common);
            int j=0;
            for(var key:table.path("columns"))decoded.set(key.asText(),table.path("rows").get(i).get(j++));
            assertEquals(nodes.get(i),decoded);
        }
        var mixed=json.createArrayNode();
        for(int i=0;i<8;i++)mixed.addObject().put("id","REQ_"+i).set("facts",requirement().put("result","value"+i));
        var flat=GraphExchange.columns(mixed);
        assertEquals("Клиент",flat.at("/common/facts/actor").asText());
        assertEquals("facts.result",flat.at("/columns/1").asText());
        assertEquals("value7",flat.at("/rows/7/1").asText());
        var batch=json.createObjectNode();
        var row=batch.putArray("nodes").addArray().add("+").add("REQ_3").add("REQUIREMENT").add("Title");
        row.addArray();row.add(requirement());
        var bad=batch.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode)bad.at("/nodes/0")).addObject().put("op","DELETE");
        assertThrows(ApiError.class,()->GraphExchange.expand(bad,false));
        GraphExchange.expand(batch,false);
        assertEquals(requirement(),batch.at("/nodes/0/facts"));
    }
    @Test void impactIsTransitiveCycleSafeAndDoesNotGuessAmbiguousIds(){
        var rows=new ArrayList<ObjectLedger.Entry>();
        for(String[] pair:new String[][]{{"a/AAA","CCC"},{"b/BBB","AAA"},{"c/CCC","BBB"}})
            rows.add(new ObjectLedger.Entry("model",1,pair[0],"TASK","{}","hash",List.of(pair[1])));
        var a=GraphExchange.impact(json,rows).getFirst();
        assertEquals("a/AAA",a.id());
        assertEquals(List.of("b/BBB","c/CCC"),json.convertValue(BpmnReviewFeedback.parse(json,a.body()).get("affected"),List.class));
        rows.add(new ObjectLedger.Entry("model",1,"other/BBB","TASK","{}","hash",List.of()));
        var limited=BpmnReviewFeedback.parse(json,GraphExchange.impact(json,rows).getFirst().body());
        assertTrue(limited.path("affected").isEmpty());
        assertTrue(limited.path("ambiguous").asBoolean());
    }
    @Test void changeOneRuleWithoutResendingTheTable()throws Exception{
        var original=json.createObjectNode().put("kind","CRITERION");
        original.putObject("facts").put("rule","TABLE").set("spec",json.readTree(ProductModelTest.TABLE));
        ModelFacts.materialize(original);
        var set=json.createObjectNode();
        var spec=set.putObject("delta").putObject("spec");
        var row=spec.putArray("rows").addArray().add("yes").add("E01").add("E02");
        assertThrows(ApiError.class,()->GraphExchange.merge(original,original.deepCopy(),set));
        spec.putArray("examples").add(row);
        var changed=original.deepCopy();
        GraphExchange.merge(original,changed,set);
        assertEquals("E02",ModelFacts.project(changed).at("/facts/spec/rows/0/1").asText());
        assertEquals("OK",ModelFacts.project(changed).at("/facts/spec/rows/1/1").asText());
        assertThrows(ApiError.class,()->GraphExchange.merge(changed,changed.deepCopy(),set));
    }
    @Test void changeUnitSourceByUniqueAnchor(){
        var original=json.createObjectNode().put("kind","IMPLEMENTATION");
        original.putObject("facts").put("unitTest","src/test/java/SumTest.java").put("scenario","SCN_SUM")
            .put("source","class SumTest { @Test void sum(){assertEquals(3,Sum.add(2,2));} }");
        ModelFacts.materialize(original);
        var set=json.createObjectNode();
        var edits=set.putObject("delta").putArray("source");
        edits.addArray().add("Equals(3,").add("Equals(4,");
        var changed=original.deepCopy();
        GraphExchange.merge(original,changed,set);
        assertTrue(ModelFacts.project(changed).at("/facts/source").asText().contains("assertEquals(4,"));
        edits.addArray().add("2").add("0");
        assertThrows(ApiError.class,()->GraphExchange.merge(original,original.deepCopy(),set));
    }
    @Test void compactRowsReachSignedArtifactThroughWorkspace()throws Exception{
        var store=new DocumentAssembly.Store(){public String load(){return null;}public void save(String s){}};
        var metrics=new HashMap<String,Object>();metrics.put("modelPin",pin);
        var response=json.createObjectNode().put("done",true);
        response.putObject("meta").put("title","Title").put("summary","Summary").put("apiChange","NONE");
        var row=response.putArray("nodes").addArray().add("+").add("REQ_A").add("REQUIREMENT").add("Sum");
        row.addArray();row.add(requirement());
        var result=ObjectWorkspace.run(json,store,(request,op,w)->new DocumentAssembly.Reply(response.toString(),"v","sha"),
            json.createObjectNode(),"pin","requirements",false,"agent.execute",metrics);
        assertEquals(requirement(),ModelFacts.project(json.readTree(result.content()).at("/nodes/0")).get("facts"));
        assertEquals(1,metrics.get("graphOperations"));
        assertEquals(0L,metrics.get("graphUpdates"));
        for(String stage:BpmnProductOperations.artifactTypes()){
            assertTrue(ModelFacts.instruction(stage,true,false).contains("G/1"));
            assertTrue(ModelFacts.instruction(stage,true,true).contains("impact"));
        }
    }
    @Test void exactMeaningAndLocalRepairs(){
        assertTrue(CheckedRevision.equivalent("{\"a\":2,\"b\":1}","{\"b\":1,\"a\":2}"));
        assertFalse(CheckedRevision.equivalent("{\"a\":2,\"a\":1}","{\"a\":1}"));
        assertFalse(CheckedRevision.equivalent("{\"a\":[1,2]}","{\"a\":[2,1]}"));
        var doc=base();
        ((ObjectNode)doc.at("/nodes/0")).put("title","Мой  заголовок");
        var revised=doc.deepCopy();
        ((ObjectNode)revised.at("/nodes/0")).put("title","Мой заголовок");
        var issue=new BpmnCollectiveReview.Issue("qa-1","t","qa","analyst","REQ_ONE","MINOR","spaces","Мой заголовок","SET_TITLE");
        assertEquals(List.of("title"),CheckedRevision.fields(doc,revised,List.of(issue)).get("qa-1"));
        assertEquals(List.of("UNCHANGED"),CheckedRevision.fields(doc,doc,List.of(issue)).get("qa-1"));
        assertTrue(CheckedRevision.matches(doc.toString(),revised.toString(),List.of(issue)));
        assertFalse(CheckedRevision.matches(doc.toString(),revised.put("summary","other").toString(),List.of(issue)));
        String bad="{\"a\" [1 2] \"b\":{\"x\":true}}";
        assertEquals("{\"a\":[1,2],\"b\":{\"x\":true}}",FormatRepair.normalize(bad,FormatRepair::separators));
        String duplicate="{\"x\":1 \"x\":2}";
        assertEquals(duplicate,FormatRepair.normalize(duplicate,FormatRepair::separators));
    }
    @Test void localEdgeChangeIncludesBothEnds(){
        var old=base();
        old.withArray("nodes").addObject().put("id","OTHER").putArray("links");
        var next=old.deepCopy();
        ((ObjectNode)next.at("/nodes/0")).withArray("links").add("REQ_TWO");
        assertEquals(Set.of("OTHER"),IncrementalReview.retained(old,next,Set.of()).keySet());
        assertEquals(Set.of("OTHER"),IncrementalReview.retained(next,old,Set.of()).keySet());
        assertTrue(IncrementalReview.retained(next,old,Set.of("DOCUMENT")).isEmpty());
    }
    @Test void boundedReviewKeepsDecisionsAndChecks(){
        var story=new SharedStoryContext(SharedStoryContext.Policy.read(config),"v",Map.of("priorDecisions",List.of("human")));
        var data=json.createObjectNode();
        data.set("artifact",base());
        data.putObject("retainedObjects").put("REQ_TWO","sha");
        data.putArray("verifyIds").add("qa-1");
        var wire=json.createObjectNode();
        var msgs=wire.putArray("messages");
        msgs.addObject().put("content","system");
        msgs.addObject().put("content","body");
        var m=new HashMap<String,Object>();
        assertTrue(FocusedContext.direct(json,wire,data,story,List.of(),m));
        assertEquals("DELTA",m.get("route"));
        String text=wire.at("/messages/1/content").asText();
        assertTrue(text.contains("human")&&text.contains("qa-1"));
        assertEquals(1,BpmnReviewFeedback.parse(json,text).at("/artifact/nodes").size());
        assertEquals(2,data.at("/artifact/nodes").size());
        var snapshot=wire.deepCopy();
        assertFalse(FocusedContext.direct(json,wire,data.put("originalStory","a".repeat(100000)),story,List.of(),m));
        assertEquals(snapshot,wire);
    }
}
