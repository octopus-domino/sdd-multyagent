package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class ProductGraphTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void changePropagatesAcrossDocumentsWithoutJoiningSameNamesAcrossRuns()throws Exception{
        var g=new ProductGraph();
        var req=json.readTree("""
            {"nodes":[{"id":"R1","kind":"requirement","statement":"old"}]}
            """);
        var api=json.readTree("""
            {"nodes":[{"id":"OP","kind":"api","links":["R1"]}]}
            """);
        g.artifact("a","requirements",req,"r",json.createObjectNode());
        g.artifact("a","api",api,"api",json.readTree("{\"requirements\":{\"revisionId\":\"r\"}}"));
        g.artifact("b","requirements",req,"r2",json.createObjectNode());
        assertTrue(g.stale.isEmpty());
        var op=g.nodes.values().stream().filter(n->n.id().equals("OP")).findFirst().orElseThrow();
        assertEquals("a/requirements",g.nodes.get(op.links().getFirst().target()).source());
        g.artifact("a","requirements",json.readTree(req.toString().replace("old","new")),"r3",json.createObjectNode());
        assertEquals(Set.of(op.key()),g.stale.keySet());
    }
    @Test void finiteCyclesAndExplicitSharing()throws Exception{
        var g=new ProductGraph();
        var patch=json.readTree("""
          {"ref":"git","paths":[],"notes":[
            {"id":"A","title":"A","body":"a","share":true,"file":"src/A.java","links":[{"target":"note:B","type":"depends"}]},
            {"id":"B","title":"B","body":"b","share":true,"links":[{"target":"note:A","type":"verifies"}]},
            {"id":"C","title":"C","body":"private","share":false,"links":[]}]}
          """);
        g.external(patch);
        assertEquals(2,ProductGraphStore.shared(g).size());
        g.external(json.readTree("{\"ref\":\"git\",\"paths\":[\"src/A.java\"],\"notes\":[]}"));
        assertEquals(Set.of("note:A","note:B"),g.stale.keySet());
        assertTrue(ProductGraphStore.shared(g).isEmpty());
        assertThrows(ApiError.class,()->g.external(json.readTree(patch.toString().replace("note:B","note:D"))));
    }
}
