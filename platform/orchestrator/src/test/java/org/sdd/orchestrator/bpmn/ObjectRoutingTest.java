package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class ObjectRoutingTest {
    private final ObjectMapper json=new ObjectMapper();
    private ObjectNode stage(String stage)throws Exception{
        return ((ObjectNode)json.readTree("""
            {"files":{},"nodes":[
            {"id":"AAA","kind":"TASK","links":["EXT"],"statement":"first"},
            {"id":"BBB","kind":"TASK","links":["EXT"],"statement":"second"},
            {"id":"CCC","kind":"SCENARIO","links":["AAA"],"statement":"third"}]}
            """)).put("stepId",stage);
    }
    @Test void roleReceiptsAndDirectionalImpactAcrossAllStages()throws Exception{
        assertEquals(16,BpmnProductOperations.artifactTypes().size());
        for(String type:BpmnProductOperations.artifactTypes()){
            var base=stage(type);
            var next=json.readTree(base.toString().replace("first","changed"));
            assertEquals(Set.of("BBB"),IncrementalReview.retained(base,next,Set.of()).keySet(),type);
            var leaf=json.readTree(base.toString().replace("third","changed"));
            assertEquals(Set.of("AAA","BBB"),IncrementalReview.retained(base,leaf,Set.of()).keySet());
            var raw=json.writeValueAsString(new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,
                Workflow.hash(base.toString()),"qa","Без замечаний",List.of()));
            var meta=new HashMap<String,Object>();
            meta.put("inference",Map.of("checks",List.of(Map.of("status","OPEN","target","BBB"))));
            ObjectReviewLedger.attach(json,meta,raw,base.toString(),type,"qa");
            var required=new HashSet<String>();
            ObjectNode saved=json.valueToTree(meta);
            assertTrue(ObjectReviewLedger.compatible(saved,base,required));
            assertEquals(Set.of("BBB"),required);
            assertTrue(IncrementalReview.retained(base,next,required).isEmpty());
            assertFalse(ObjectReviewLedger.compatible(saved,next,required));
            assertTrue(ObjectReviewLedger.compatible(json.createObjectNode(),base,required));
            assertTrue(IncrementalReview.retained(base,next,Set.of("DOCUMENT")).isEmpty());
        }
    }
    @Test void independentAuthorCheckNeverExcludesRequiredRolesOrConsumers()throws Exception{
        var base=stage("test-plan");
        var next=json.readTree(base.toString().replace("third","changed"));
        assertEquals(Set.of("CCC"),IncrementalReview.independentMinor(base,next,"developer"));
        for(String role:List.of("qa","analyst","security","product"))
            assertTrue(IncrementalReview.independentMinor(base,next,role).isEmpty());
        assertTrue(IncrementalReview.independentMinor(base,json.readTree(base.toString().replace("first","changed")),"developer").isEmpty());
    }
    @Test void reviewPreservesFinalDecisionAndProjectsReferencedCards()throws Exception{
        var data=json.createObjectNode().put("artifactType","test-plan");
        data.set("artifact",stage("test-plan"));
        data.putArray("verifyIds").add("qa-1");
        data.putArray("conversation").addObject().put("kind","HUMAN_DECISION").put("answer","x".repeat(2400));
        data.withArray("conversation").addObject().put("kind","OWNER_INTEGRATION").putArray("issues")
            .addObject().put("id","qa-1").put("target","CCC");
        var api=data.putArray("acceptedDependencies").addObject().put("stepId","api");
        var nodes=api.putArray("nodes");
        nodes.addObject().put("id","EXT").put("kind","INTERFACE").put("statement","POST /calculate");
        nodes.addObject().put("id","AAA").put("kind","INTERFACE").put("statement","x".repeat(8000));
        nodes.addObject().put("id","ZZZ").put("kind","INTERFACE").put("statement","unrelated");
        ObjectTasks.prepare(data,"qa",true);
        assertEquals("FULL",api.at("/cards/0/projection").asText());
        assertEquals("BRIEF",api.at("/cards/1/projection").asText());
        assertEquals(3,api.path("objectIds").size());
        assertFalse(data.toString().contains("unrelated"));
        assertEquals("CCC",data.at("/objectTask/authorChecks/0/target").asText());
        assertEquals("CCC",data.at("/objectTask/ids/0").asText());
        assertEquals(2400,data.at("/objectTask/decisions/0/answer").asText().length());
    }
    @Test void generateOnlyLinkedContractAssertionsAndKeepExistingWork()throws Exception{
        var deps=json.createArrayNode();
        var api=deps.addObject().put("stepId","api");
        api.putObject("files").put("openapi.json","""
          {"paths":{"/calc":{"post":{"operationId":"calculate","responses":{"200":{"content":{"application/json":{"schema":{"$ref":"#/components/schemas/Result"}}}},"400":{"description":"error"}}}}},
          "components":{"schemas":{"Result":{"required":["value"],"additionalProperties":false}}}}
          """);
        var plan=deps.addObject().put("stepId","test-plan");
        plan.putArray("nodes").addObject().put("id","SC_ONE").put("kind","SCENARIO").put("statement","POST /calc HTTP 200");
        plan.withArray("nodes").addObject().put("id","SC_TWO").put("kind","SCENARIO").put("statement","POST /calc 400 + 200");
        plan.withArray("nodes").addObject().put("id","SC_OTHER").put("kind","SCENARIO").put("statement","POST /other HTTP 400");
        var rows=ContractMatrix.build(json,deps);
        assertEquals(1,rows.size());
        assertTrue(rows.getFirst().path("statement").asText().contains("value"));
        assertEquals("SC_ONE",rows.getFirst().at("/links/0").asText());
        var metrics=new HashMap<String,Object>();
        String merged=ContractMatrix.merge(json,stage("contract-tests").toString(),rows,metrics);
        assertEquals(4,json.readTree(merged).path("nodes").size());
        assertEquals(merged,ContractMatrix.merge(json,merged,rows,metrics));
        assertEquals(rows,ContractMatrix.build(json,deps));
    }
    @Test void profileFallbackDoesNotInventAnActualModel(){
        var body=json.createObjectNode().put("id",UUID.randomUUID().toString());
        var meter=RunPassport.Meter.read(body,"qa","api","review");
        assertNull(meter.model());
        assertTrue(meter.pinned("v","a".repeat(64)).model().startsWith("profile-"));
        assertNotEquals(meter.pinned("v","a".repeat(64)).model(),meter.pinned("v","b".repeat(64)).model());
        assertEquals("real",RunPassport.Meter.read(body.put("configuredModel","real"),"qa","api","review").pinned("v","a".repeat(64)).model());
    }
}
