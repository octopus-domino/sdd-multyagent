package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ArchitectureDiagnosticsTest {
    @Test void explainsExactFieldsWithoutChangingReceiptOrLeakingValues() throws Exception {
        ObjectMapper mapper=new ObjectMapper();
        ArtifactValidation validator=new ArtifactValidation(null,null,mapper);
        var candidate=mapper.createObjectNode().put("stepId","architecture");
        candidate.putObject("files").put("architecture-model.json",
            "{\"systems\":[{\"id\":\"bad-value\"}],\"services\":[{\"id\":\"CALC_API\",\"system\":\"bad-value\"}],\"interfaces\":[{\"id\":\"IF_CALC\",\"from\":\"bad-value\",\"to\":\"CALC_API\",\"operationId\":\"calculate\"}]}");
        var original=new Workflow.Validation("receipt","snapshot","policy","bundle","FAIL",List.of(
            new Workflow.ValidationCheck("SCHEMA-pattern","jsonschema","FAIL","architecture-model.json","pattern")));
        var result=validator.explainArchitecturePatterns(candidate,original);
        assertEquals(original.receiptId(),result.receiptId());
        assertEquals(original.bundleSha256(),result.bundleSha256());
        assertEquals("FAIL",result.status());
        assertEquals(4,result.checks().size());
        assertTrue(result.checks().stream().anyMatch(x->x.location().equals("architecture-model.json#/systems/0/id")));
        assertFalse(result.toString().contains("bad-value"));
        var pass=new Workflow.Validation("receipt","snapshot","policy","bundle","PASS",List.of());
        assertSame(pass,validator.explainArchitecturePatterns(candidate,pass));
    }
}
