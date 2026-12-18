package org.sdd.orchestrator.bpmn;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelExecutionTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void onlyAffectedConsumersRunAgainAcrossEveryStage(){
        for(var stage:BpmnProductOperations.artifactTypes()){
            var run=UUID.randomUUID();
            var deps=json.createArrayNode();
            var doc=json.createObjectNode().put("stepId",stage);
            var files=doc.putObject("files").put("src","a");
            var nodes=doc.putArray("nodes");
            nodes.addObject().put("id","a").put("file","src");
            nodes.addObject().put("id","b").putArray("links").add("a");
            nodes.addObject().put("id","c").putArray("links").add("b");
            var d=nodes.addObject().put("id","d").put("kind","AUTOTEST");
            d.put("statement",ModelFacts.render("AUTOTEST",json.createObjectNode().put("given","0").put("when","add").put("then","0")));
            var first=ModelExecution.run(run,doc,deps);
            assertEquals(1,first.typed());assertEquals(3,first.waves());assertEquals(2,first.width());
            assertEquals(4,ModelExecution.run(run,doc,deps).reused());
            files.put("src","b");
            var next=ModelExecution.run(run,doc,deps);
            assertEquals(List.of("a","b","c"),next.recomputed());
            assertNotEquals(first.digest(),next.digest());
            assertEquals(0,ModelExecution.run(UUID.randomUUID(),doc,deps).reused());
            files.put("global","changed");
            assertEquals(4,ModelExecution.run(run,doc,deps).executed());
        }
    }
    @Test void cyclesAmbiguityAndMissingInputsBlockTheirDependents(){
        var doc=json.createObjectNode();
        var nodes=doc.putArray("nodes");
        for(var edge:List.of("ab","ba","ca","dx","ey","fe"))
            nodes.addObject().put("id",edge.substring(0,1)).putArray("links").add(edge.substring(1));
        var deps=json.createArrayNode();
        for(int i=0;i<2;i++)deps.addObject().putArray("nodes").addObject().put("id","y");
        var plan=ModelExecution.run(UUID.randomUUID(),doc,deps);
        assertEquals(6,plan.blocked());assertEquals(0,plan.executed());
    }

    @Test void externalChangesFollowOnlyRealEdgesRegardlessOfDocumentOrder(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var run=UUID.randomUUID();
            var deps=json.createArrayNode();
            deps.addObject().putArray("nodes").addObject().put("id","middle").putArray("links").add("left");
            var root=deps.addObject();
            var files=root.putObject("files").put("a","original");
            var nodes=root.putArray("nodes");
            nodes.addObject().put("id","left").put("file","a");
            var other=nodes.addObject().put("id","right");
            var doc=json.createObjectNode().put("stepId",stage);
            var out=doc.putArray("nodes");
            out.addObject().put("id","first").putArray("links").add("middle");
            out.addObject().put("id","second").putArray("links").add("right");
            assertEquals(2,ModelExecution.run(run,doc,deps).executed());
            files.put("a","changed");
            assertEquals(List.of("first"),ModelExecution.run(run,doc,deps).recomputed());
            other.put("title","edited");
            assertEquals(List.of("second"),ModelExecution.run(run,doc,deps).recomputed());
            files.put("shared","all");
            assertEquals(2,ModelExecution.run(run,doc,deps).executed());
            other.putArray("links").add("missing");
            assertEquals(List.of("second"),ModelExecution.run(run,doc,deps).blockedIds());
        }
    }
}
