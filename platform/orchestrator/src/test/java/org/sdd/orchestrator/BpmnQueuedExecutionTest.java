package org.sdd.orchestrator;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import static org.junit.jupiter.api.Assertions.*;

class BpmnQueuedExecutionTest {
    private static String template(String name)throws Exception{
        try(var in=BpmnQueuedExecutionTest.class.getResourceAsStream("/bpmn-library/"+name+".bpmn")){
            assertNotNull(in);return new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
    @Test void actualWaitStateDoesNotCallAnyExternalSystem()throws Exception{
        String source=template("SDD_KaneoIntakeCheck");
        assertTrue(RuntimeAdmission.check(source).ready(),()->RuntimeAdmission.check(source).issues().toString());
        var compiled=new DraftProcessCompiler(RuntimeAdmission.definitions()).compileQueued(source,"QueuedRead",Map.of("analyst","analyst-reviewer"));
        assertFalse(compiled.xml().contains("delegateExpression"));
        assertEquals(Kind.SERVICE,compiled.nodes().get("read_story").kind());
        var cfg=new StandaloneInMemProcessEngineConfiguration();
        cfg.setJdbcUrl("jdbc:h2:mem:q-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");cfg.setDatabaseSchemaUpdate("true");cfg.setAsyncExecutorActivate(false);
        var engine=cfg.buildProcessEngine();
        try{
            var deployment=engine.getRepositoryService().createDeployment().addString("queued.bpmn20.xml",compiled.xml()).deploy();
            var def=engine.getRepositoryService().createProcessDefinitionQuery().deploymentId(deployment.getId()).singleResult();
            var pi=engine.getRuntimeService().startProcessInstanceById(def.getId(),Map.of(DraftProcessCompiler.variable("storyId"),"synthetic-story"));
            var service=engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).singleResult();
            assertEquals(RuntimeAdmission.WORKER,service.getAssignee());
            assertEquals("read_story",service.getTaskDefinitionKey());
            engine.getTaskService().complete(service.getId(),Map.of(DraftProcessCompiler.variable("story"),"synthetic test text",
                DraftProcessCompiler.variable("storyRevision"),"a".repeat(64)));
            var human=engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).singleResult();
            assertEquals("analyst-reviewer",human.getAssignee());
            assertEquals("synthetic test text",engine.getTaskService().getVariable(human.getId(),DraftProcessCompiler.variable("story")));
            assertNull(engine.getTaskService().createTaskQuery().taskId(service.getId()).singleResult());
            engine.getTaskService().complete(human.getId(),Map.of(DraftProcessCompiler.variable("inspectionNote"),"checked text"));
            assertNull(engine.getRuntimeService().createProcessInstanceQuery().processInstanceId(pi.getId()).singleResult());
        }finally{engine.close();}
    }
    @Test void fullProductAndUnknownProviderAreNotAdmitted()throws Exception{
        assertFalse(RuntimeAdmission.check(template("SDD_Overview")).ready());
        assertFalse(RuntimeAdmission.check(template("SDD_Requirements")).ready());
        String xml=template("SDD_KaneoIntakeCheck");
        assertFalse(RuntimeAdmission.check(xml.replace("kaneo.story.read","git.pr.await")).ready());
        assertFalse(RuntimeAdmission.check(xml.replace("isExecutable=\"false\"","isExecutable=\"true\"")).ready());
    }
}
