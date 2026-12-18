package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import static org.junit.jupiter.api.Assertions.*;

class RouteRehearsalTest {
    @Test void generatedPackageReachesAutotestsWithoutExternalEffects() throws Exception {
        var catalog=new TemplateCatalog(new ObjectMapper());
        var group=catalog.packageFor(BmadPackage.ROOT);
        var raw=new LinkedHashMap<String,String>();
        for(var item:group)raw.put(item.id(),catalog.xml(item.id()));
        var xml=BmadPackage.generate(raw);
        var sources=group.stream().map(t->new BpmnPackageCompiler.Source(UUID.randomUUID(),t.id(),t.revision(),
            Workflow.hash(xml.get(t.id())),xml.get(t.id()))).toList();
        var expanded=new BpmnPackageCompiler().expand(sources.getFirst(),sources);
        var humans=new HashMap<String,String>();
        for(String role:List.of("analyst","architect","product","lead","developer","peer","qa","sdet","devops","operations","security"))
            humans.put(role,role+"-reviewer");
        var process=new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(expanded.xml(),"Rehearse",humans);
        var source=new RouteRehearsal.Source(process.xml(),process.nodes(),List.of());
        var trace=RouteRehearsal.run(source,"budget","automated-tests",1);
        assertEquals("BUDGET",trace.status());
        assertEquals(Workflow.hash(process.xml()),trace.sha256());
        assertEquals("automated-tests",process.nodes().get(trace.tasks().getLast()).settings().get("artifactType"));
        assertEquals(0,trace.replayed());
        assertEquals(Set.of("kaneo.story.read","knowledge.pin"),Set.of(
            process.nodes().get(trace.tasks().get(0)).operationKey(),process.nodes().get(trace.tasks().get(1)).operationKey()));
        var inputs=trace.tasks().subList(0,2);
        // Replay both completion orders against the actual deployed engine, with one live sibling.
        for(int i=0;i<2;i++){
            var done=process.nodes().get(inputs.get(i));
            var waiting=process.nodes().get(inputs.get(1-i));
            var history=List.of(new BpmnProcessRuntime.Work("one",done.activityId(),done.operationKey(),"SERVICE","worker",
                    "COMPLETE",Map.of(),"hash",Map.of(),"worker"),
                new BpmnProcessRuntime.Work("two",waiting.activityId(),waiting.operationKey(),"SERVICE","worker",
                    "PENDING",Map.of(),"hash",Map.of(),null));
            var remaining=RouteRehearsal.run(new RouteRehearsal.Source(process.xml(),process.nodes(),history),"budget","requirements",1);
            assertEquals("BUDGET",remaining.status());
            assertEquals(1,remaining.replayed());
            assertEquals(waiting.activityId(),remaining.tasks().getFirst());
            assertFalse(remaining.tasks().contains(done.activityId()));
        }
    }
}
