package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.migration.ActivityMigrationMapping;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The same native user-task representation that the queued compiler uses for human and service steps. */
class BpmnNativeMigrationTest {
    private static String xml(String key,String task,String assignee,String next){
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="urn:sdd:migration-test">
              <process id="%s" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="a" sourceRef="start" targetRef="%s"/>
                <userTask id="%s" flowable:assignee="%s"/>
                <sequenceFlow id="b" sourceRef="%s" targetRef="%s"/>
                <userTask id="%s" flowable:assignee="architect-reviewer"/>
                <sequenceFlow id="c" sourceRef="%s" targetRef="end"/>
                <endEvent id="end"/>
              </process>
            </definitions>
            """.formatted(key,task,task,assignee,task,next,next,next);
    }
    @Test void migrateRemovedOwnerApprovalToNativeTechnicalWaitWithoutReplayingIntake(){
        var cfg=new StandaloneInMemProcessEngineConfiguration();
        cfg.setJdbcUrl("jdbc:h2:mem:migration-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        cfg.setDatabaseSchemaUpdate("true");cfg.setAsyncExecutorActivate(false);
        var engine=cfg.buildProcessEngine();
        try{
            var repo=engine.getRepositoryService();var runtime=engine.getRuntimeService();var tasks=engine.getTaskService();
            var old=repo.createDeployment().addString("old.bpmn20.xml",xml("Old","approve_analyst","analyst-reviewer","approve_architect")).deploy();
            var target=repo.createDeployment().addString("new.bpmn20.xml",xml("New","approvalPlan",RuntimeAdmission.WORKER,"approve_architect")).deploy();
            var a=repo.createProcessDefinitionQuery().deploymentId(old.getId()).singleResult();
            var b=repo.createProcessDefinitionQuery().deploymentId(target.getId()).singleResult();
            String business=UUID.randomUUID().toString();
            var run=runtime.startProcessInstanceById(a.getId(),business,Map.of("material","exact artifact","kaneo","same task"));
            var oldTask=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
            assertEquals("approve_analyst",oldTask.getTaskDefinitionKey());
            var builder=engine.getProcessMigrationService().createProcessInstanceMigrationBuilder().migrateToProcessDefinition(b.getId())
                .addActivityMigrationMapping(ActivityMigrationMapping.createMappingFor("approve_analyst","approvalPlan").withNewAssignee(RuntimeAdmission.WORKER));
            assertTrue(builder.validateMigration(run.getId()).isMigrationValid());
            builder.migrate(run.getId());
            var live=runtime.createProcessInstanceQuery().processInstanceId(run.getId()).singleResult();
            assertEquals(b.getId(),live.getProcessDefinitionId());assertEquals(business,live.getBusinessKey());
            var plan=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
            assertEquals("approvalPlan",plan.getTaskDefinitionKey());assertEquals(RuntimeAdmission.WORKER,plan.getAssignee());
            assertEquals("exact artifact",runtime.getVariable(run.getId(),"material"));assertEquals("same task",runtime.getVariable(run.getId(),"kaneo"));
            tasks.complete(plan.getId());
            assertEquals("approve_architect",tasks.createTaskQuery().processInstanceId(run.getId()).singleResult().getTaskDefinitionKey());
        }finally{engine.close();}
    }
}
