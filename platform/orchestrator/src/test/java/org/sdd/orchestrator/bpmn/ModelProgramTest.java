package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class ModelProgramTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void evaluateOnlyApprovedFreshPinnedObjects()throws Exception{
        var g=new ProductGraph();
        var patch=json.createObjectNode().put("ref","model");
        patch.putArray("paths");
        var node=patch.putArray("notes").addObject().put("id","X").put("title","Cycle").put("share",true)
            .put("kind","MACHINE").put("body",ProductModelTest.MACHINE);
        node.putArray("links");
        ProductModel.validate(g,patch);
        var frame=new ProductGraphStore.Frame("head",1,List.of(),g.nodes.values(),g.stale,List.of(),UUID.randomUUID());
        var input=json.createArrayNode().add("a").add("go");
        for(String lang:List.of("java","javascript")){
            var r=ModelProgram.run(frame,"head","note:X",input,lang);
            assertEquals("b",r.output());
            assertEquals(2,r.files().size());
            r.files().forEach((name,body)->assertEquals(Workflow.hash(body),r.hashes().get(name)));
            assertEquals(r,ModelProgram.run(frame,"head","note:X",input,lang));
        }
        assertThrows(ApiError.class,()->ModelProgram.run(frame,"old","note:X",input,"java"));
        assertThrows(ApiError.class,()->ModelProgram.run(frame,"head","note:X",input,"other"));
        var source=json.createObjectNode().put("originalStory","note:X");
        var pinned=ProductGraphStore.shared(g);
        var generated=ModelContext.generated(pinned,source,"code");
        assertEquals(4,generated.size());
        for(var e:generated){
            String name=e.id().substring(5);
            String lang=name.endsWith(".java")?"java":"javascript";
            var result=ModelProgram.run(frame,"head","note:X",input,lang);
            assertEquals(result.files().get(name),e.body());
            assertEquals(result.hashes().get(name),e.sha());
        }
        assertTrue(ModelContext.generated(pinned,source,"requirements").isEmpty());
        g.stale.put("note:X",Set.of("git"));
        assertTrue(ModelContext.generated(ProductGraphStore.shared(g),source,"code").isEmpty());
        assertThrows(ApiError.class,()->ModelProgram.run(frame,"head","note:X",input,"java"));
    }
    @Test void avoidSendingFullCardsTwice(){
        var data=json.createObjectNode();
        data.putObject("artifact").putArray("nodes").addObject().putArray("links").add("X");
        var card=data.putArray("acceptedDependencies").addObject().put("stepId","api")
            .putArray("cards").addObject().put("id","X").put("projection","FULL");
        var rows=List.of(new ObjectLedger.Entry("api",1,"X","API","text","sha",List.of()));
        var wire=json.createObjectNode();
        var messages=wire.putArray("messages");
        messages.addObject();messages.addObject().put("content",data.toString());
        AdaptiveContext.prefetch(rows,wire,data,new HashMap<>(),16000);
        assertFalse(data.has("prefetchedObjects"));
        card.put("projection","BRIEF");
        AdaptiveContext.prefetch(rows,wire,data,new HashMap<>(),16000);
        assertEquals("text",data.at("/prefetchedObjects/0/body").asText());
    }
    @Test void examplesAreAnIndependentOracle(){
        var table=ModelProgram.compile("TABLE",ProductModelTest.TABLE);
        assertEquals("E01",table.apply(List.of("yes")));
        assertThrows(ApiError.class,()->table.apply(List.of("bad")));
        assertThrows(ApiError.class,()->ModelProgram.compile("TABLE",ProductModelTest.TABLE.replaceFirst("E01","wrong")));
    }
}
