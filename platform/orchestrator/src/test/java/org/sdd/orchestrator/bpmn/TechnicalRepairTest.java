package org.sdd.orchestrator.bpmn;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class TechnicalRepairTest {
    final ObjectMapper mapper=new ObjectMapper();
    final BpmnArtifactProtection.Locks locks=BpmnArtifactProtection.Locks.empty();
    String doc(String type,String spec){
        var root=mapper.createObjectNode().put("schemaVersion","1.0").put("stepId",type).put("title","unchanged");
        root.putArray("nodes").addObject().put("id","OBJ_A").put("kind","INTERFACE").put("title","A").put("statement","old").putArray("links");
        if(spec!=null)root.putObject("files").put("openapi.json",spec);else root.putObject("files");
        return root.toString();
    }
    ObjectNode fail(String raw,String rule,String... locations){
        var receipt=mapper.createObjectNode().put("status","FAIL").put("artifactSha256",Workflow.hash(raw));
        var checks=receipt.putArray("checks");
        for(String loc:locations)checks.addObject().put("status","FAIL").put("ruleId",rule).put("location",loc);
        return receipt;
    }
    String apply(String raw,ObjectNode receipt,String fixes){
        var plan=TechnicalRepair.plan(mapper,raw,receipt,0,locks);assertNotNull(plan);
        var scope=BpmnReviewFeedback.read(mapper,plan.feedback(mapper,raw,"architect"),raw);
        return plan.apply(mapper,raw,"{\"fixes\":"+fixes+"}",scope,locks,BpmnReviewFeedback.parse(mapper,raw).path("stepId").asText());
    }
    @Test void exactFieldForEveryStageAndNeverADependency(){
        for(String type:BpmnProductOperations.artifactTypes()){
            String raw=doc(type,null);
            var report=fail(raw,"SCHEMA-maxLength","artifact-0#/nodes/0/statement");
            assertNull(TechnicalRepair.plan(mapper,raw,report,1,locks));
            assertNull(TechnicalRepair.plan(mapper,raw,report,0,new BpmnArtifactProtection.Locks(Map.of(),Map.of("OBJ_A",mapper.createObjectNode()))));
            assertEquals(raw.replace("old","new"),apply(raw,report,"[\"new\"]"));
            assertNull(TechnicalRepair.plan(mapper,raw+" ",report,0,locks));
            assertNull(TechnicalRepair.plan(mapper,raw,report.put("status","ERROR"),0,locks));
        }
    }
    @Test void schemaAdditionCannotReplaceOtherKeysOrDecimals(){
        String spec="{\"paths\":{\"x\":{\"$ref\":\"#/components/schemas/A\"}},\"components\":{\"schemas\":{\"B\":{\"minimum\":1.230000000000000000001}}}}";
        String raw=doc("api",spec);
        var report=fail(raw,"invalid-ref","openapi.json:1","openapi.json:4");
        String next=apply(raw,report,"[{\"type\":\"object\"}]");
        assertEquals(spec.replace("\"B\":","\"A\":{\"type\":\"object\"},\"B\":"),BpmnReviewFeedback.parse(mapper,next).at("/files/openapi.json").asText());
        assertThrows(ApiError.class,()->apply(raw,report,"[{},{}]"));
        assertThrows(ApiError.class,()->apply(raw,report,"[{\"type\":\"object\",\"items\":{\"$ref\":\"#/components/schemas/C\"}}]"));
    }
    @Test void namedAndInlineExamplesReplaceOnlyTheirValues(){
        String spec="""
            {
              "paths": {
                "/calculate": {
                  "post": {
                    "requestBody": {
                      "content": {
                        "application/json": {
                          "schema": {
                            "type": "string"
                          },
                          "examples": {
                            "sample": {
                              "summary": "case",
                              "value": 42
                            }
                          }
                        },
                        "application/xml": {
                          "schema": {
                            "type": "string"
                          },
                          "example": 43
                        }
                      }
                    }
                  }
                }
              }
            }
            """;
        String raw=doc("api",spec);
        var report=fail(raw,"oas3-valid-media-example","openapi.json:14","openapi.json:22");
        String next=apply(raw,report,"[\"42\",\"43\"]");
        assertEquals(spec.replace("42","\"42\"").replace("43","\"43\""),BpmnReviewFeedback.parse(mapper,next).at("/files/openapi.json").asText());
        assertNull(TechnicalRepair.plan(mapper,raw,fail(raw,"oas3-valid-media-example","openapi.json:9"),0,locks));
    }
}
