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
        for(var kind:ProductModel.KINDS)assertTrue(ModelProgram.executable(kind)||ModelFacts.SCHEMA.has(kind));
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
        var graph=new ProductGraph();
        graph.artifact("run","requirements",doc,"rev",json.createObjectNode());
        var frame=new ProductGraphStore.Frame("head",2,List.of(),graph.nodes.values(),Map.of(),List.of(),UUID.randomUUID());
        var node=graph.nodes.values().stream().filter(n->n.id().equals("CRT_1")).findFirst().orElseThrow();
        var result=ModelProgram.run(frame,"head",node.key(),json.createArrayNode().add("yes"),"java");
        assertEquals("E01",result.output());
        assertTrue(rows.stream().anyMatch(e->e.id().equals("rule:CRT_1")));
    }
}
