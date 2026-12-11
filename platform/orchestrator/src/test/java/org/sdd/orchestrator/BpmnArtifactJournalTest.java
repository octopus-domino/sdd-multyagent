package org.sdd.orchestrator;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.BpmnArtifactJournal;
import org.sdd.orchestrator.bpmn.BpmnArtifactJournal.*;
import static org.junit.jupiter.api.Assertions.*;

class BpmnArtifactJournalTest {
    private Revision revision(String type,int version){return new Revision(UUID.randomUUID(),type,version,"hash-"+version,"actor","task","time");}
    private Control accepted(Revision r,long sequence,Map<String,Pin> deps){return new Control(r.id(),sequence,"artifact.accept","actor",Map.of(),deps);}
    @Test void changedRevisionInvalidatesTransitiveDependents(){
        var req=revision("requirements",1);var plan=revision("implementation-plan",1);var adr=revision("architecture",1);
        var controls=List.of(accepted(req,1,Map.of()),accepted(plan,2,Map.of("requirements",new Pin(req.id(),req.sha256()))),
            accepted(adr,3,Map.of("implementation-plan",new Pin(plan.id(),plan.sha256()))));
        var before=BpmnArtifactJournal.project(List.of(req,plan,adr),controls);
        assertTrue(before.stream().allMatch(v->"ACCEPTED".equals(v.status())));
        var next=revision("requirements",2);
        var after=BpmnArtifactJournal.project(List.of(req,next,plan,adr),controls);
        assertEquals(List.of("SUPERSEDED","DRAFT","STALE","STALE"),after.stream().map(View::status).toList());
    }
}
