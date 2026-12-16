package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

class ProductModelTest {
    private final ObjectMapper json=new ObjectMapper();
    static final String TABLE="""
        {"fields":["zero"],"domains":[["yes","no"]],"rows":[["yes","E01"],["no","OK"]],"examples":[["yes","E01"]]}
        """;
    static final String MACHINE="""
        {"initial":"a","states":["a","b"],"events":["go"],"rows":[["a","go","b"],["b","go","a"]],"examples":[["a","go","b"]]}
        """;
    @Test void completeFiniteSemantics(){
        assertDoesNotThrow(()->ProductModel.normalize("TABLE",TABLE));
        assertDoesNotThrow(()->ProductModel.normalize("MACHINE",MACHINE));
        for(String bad:List.of(TABLE.replace("no\",\"OK","yes\",\"OK"),TABLE.replace(",[\"no\",\"OK\"]",""),
                TABLE.replace("yes\",\"no","other\",\"no"),TABLE+"{}",TABLE.replace("{","{\"fields\":[],"),
                TABLE.replace("E01",""),TABLE.replace("examples","typo")))
            assertThrows(ApiError.class,()->ProductModel.normalize("TABLE",bad));
        assertThrows(ApiError.class,()->ProductModel.normalize("MACHINE",MACHINE.replace("go\",\"b","go\",\"a")));
        assertThrows(ApiError.class,()->ProductModel.normalize("MACHINE",MACHINE.replace("go\",\"b","go\",\"c")));
    }
    @Test void patchesAndBoundedAgentSelection()throws Exception{
        var g=new ProductGraph();
        var patch=json.createObjectNode().put("ref","model");
        patch.putArray("paths");
        var node=patch.putArray("notes").addObject().put("id","BR1").put("kind","TABLE").put("body",TABLE)
            .put("title","Zero").put("share",true);
        node.putArray("links");
        ProductModel.validate(g,patch);
        var rows=ProductGraphStore.shared(g);
        var input=json.createObjectNode().put("originalStory","note:BR1");
        for(String stage:BpmnProductOperations.artifactTypes()){
            assertEquals(rows,ModelContext.select(rows,input,stage));
            var wire=json.createObjectNode();
            var messages=wire.putArray("messages");
            messages.addObject();messages.addObject().put("content","{}");
            ModelContext.attach(wire,rows,input,stage,100,new HashMap<>());
            assertEquals("{}",wire.at("/messages/1/content").asText());
            ModelContext.attach(wire,rows,input,stage,8000,new HashMap<>());
            assertTrue(wire.toString().contains("note:BR1"));
            assertFalse(wire.toString().contains("E01"));
        }
        assertThrows(ApiError.class,()->ProductModel.validate(g,patch));
        node.put("expected",g.nodes.get("note:BR1").sha()).put("title","Changed");
        ProductModel.validate(g,patch);
        node.remove("kind");
        assertThrows(ApiError.class,()->ProductModel.validate(g,patch));
    }
}
