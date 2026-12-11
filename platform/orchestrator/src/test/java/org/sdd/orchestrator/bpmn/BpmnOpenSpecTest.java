package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProductEvidence.Accepted;
import static org.junit.jupiter.api.Assertions.*;

class BpmnOpenSpecTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final BpmnOpenSpec exporter=new BpmnOpenSpec(mapper);
    private String document(String type)throws Exception{
        var doc=mapper.createObjectNode().put("schemaVersion","1.0").put("stepId",type).put("title","Калькулятор").put("summary","Проверяемая область").put("apiChange","NONE");
        doc.putObject("files");var nodes=doc.putArray("nodes");
        if("requirements".equals(type)){
            nodes.addObject().put("id","REQ_SUM").put("kind","REQUIREMENT").put("title","Сложение").put("statement","Сложить числа").putArray("links");
            nodes.addObject().put("id","AC_SUM").put("kind","CRITERION").put("title","Пример").put("statement","2 + 3 = 5").putArray("links").add("REQ_SUM");
        }else if("implementation-plan".equals(type)){
            for(String t:List.of("architecture","architecture-model","api","test-plan","contract-tests","code","automated-tests","quality-review","developer-review","architecture-review","pr-review","deployment","runbook","release-review"))
                nodes.addObject().put("id","TASK_"+t.toUpperCase(Locale.ROOT).replace('-','_')).put("kind","TASK").put("title",t).put("statement","Выполнить "+t).put("artifactType",t).putArray("links").add("REQ_SUM");
        }else nodes.addObject().put("id","NODE_"+type.toUpperCase(Locale.ROOT).replace('-','_')).put("kind","ADR").put("title",type).put("statement","Решение").putArray("links").add("REQ_SUM");
        return mapper.writeValueAsString(doc);
    }
    @Test void exactAcceptedSnapshotProducesDeterministicOpenSpec()throws Exception{
        Map<String,Accepted> accepted=new HashMap<>();
        for(String type:BpmnOpenSpec.DESIGN){
            String raw=document(type);accepted.put(type,new Accepted(type,raw,Workflow.hash(raw),Map.of(),"task-"+type,Map.of()));
        }
        UUID run=UUID.randomUUID();String root=BpmnOpenSpec.root(run);
        var files=exporter.render(run,"story-1",accepted);
        assertEquals(files,exporter.render(run,"story-1",accepted));
        assertEquals(accepted.get("requirements").content(),files.get(root+"evidence/requirements.json"));
        String spec=files.get(root+"specs/calculator/spec.md");
        assertTrue(spec.contains("## ADDED Requirements"));assertTrue(spec.contains("### Requirement: REQ_SUM"));assertTrue(spec.contains("#### Scenario: AC_SUM"));
        assertTrue(spec.contains("**WHEN**"));assertTrue(spec.contains("**THEN** 2 + 3 = 5"));
        assertTrue(files.get(root+"tasks.md").contains("[ ] 1.6 TASK_CODE"));
        var other=new BpmnOpenSpec(mapper,"orders").render(run,"story-2",accepted);
        assertTrue(other.containsKey(root+"specs/orders/spec.md"));
        assertFalse(other.get(root+"proposal.md").contains("calculator"));
        assertThrows(RuntimeException.class,()->new BpmnOpenSpec(mapper,"../orders"));
        accepted.remove("api");assertThrows(RuntimeException.class,()->exporter.render(run,"story-1",accepted));
    }
    @Test void unlinkedCriterionCannotBecomeSpecification()throws Exception{
        String raw=document("requirements").replace("REQ_SUM\"]","REQ_BAD\"]");
        assertThrows(RuntimeException.class,()->exporter.specification(raw));
    }
}
