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
    }
}
