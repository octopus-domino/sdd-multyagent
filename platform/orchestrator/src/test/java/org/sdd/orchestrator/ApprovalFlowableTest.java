package org.sdd.orchestrator;

import java.util.*;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.dmn.engine.DmnEngine;
import org.flowable.dmn.engine.impl.cfg.StandaloneDmnEngineConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Реальный движок на изолированной H2: не заменяет PostgreSQL/RLS/HTTP испытания. */
class ApprovalFlowableTest {
    @Test void deployExecuteAndVerifyBothModes() {
        UUID id=UUID.randomUUID();
        Map<String,String> assignments=new LinkedHashMap<>();
        for(String role:ApprovalPolicy.ROLES)assignments.put(role,role+"-human");
        var config=new ApprovalPolicy.Config(ApprovalPolicy.defaults(),assignments);
        // Each test owns unique in-memory H2 databases. Avoid Flowable drop scripts on close:
        // H2 2.3 rejects dropping FK-owned indexes before their constraints. No persistent data exists.
        var dmnConfig=new StandaloneDmnEngineConfiguration();
        dmnConfig.setJdbcDriver("org.h2.Driver");dmnConfig.setJdbcUrl("jdbc:h2:mem:dmn-"+id+";DB_CLOSE_DELAY=-1");
        dmnConfig.setJdbcUsername("sa");dmnConfig.setJdbcPassword("");dmnConfig.setDatabaseSchemaUpdate("true");
        DmnEngine dmn=dmnConfig.buildDmnEngine();
        var processConfig=new StandaloneInMemProcessEngineConfiguration();
        processConfig.setJdbcUrl("jdbc:h2:mem:bpmn-"+id+";DB_CLOSE_DELAY=-1");
        processConfig.setDatabaseSchemaUpdate("true");processConfig.setAsyncExecutorActivate(false);
        ProcessEngine engine=processConfig.buildProcessEngine();
        try {
            dmn.getDmnRepositoryService().createDeployment().addString("approval.dmn",ApprovalPolicy.dmn(id,config)).deploy();
            for(String type:config.rules().keySet())for(boolean arch:List.of(false,true))for(boolean external:List.of(false,true))for(boolean security:List.of(false,true)) {
                var expected=ApprovalPolicy.route(type,config.rules().get(type),arch,external,security);
                var actual=dmn.getDmnDecisionService().createExecuteDecisionBuilder().decisionKey(ApprovalPolicy.key(id))
                    .variables(Map.of("artifactType",type,"architectureImpact",Boolean.toString(arch),"externalApproval",Boolean.toString(external),"securityImpact",Boolean.toString(security)))
                    .executeDecisionWithSingleResult();
                assertEquals(ApprovalPolicy.routeKey(expected),actual.get("routeKey"));
                assertEquals(String.join(",",expected.reviewers()),actual.get("reviewerRoles"));
            }
            engine.getRepositoryService().createDeployment().addString("parallel.bpmn20.xml",ApprovalPolicy.bpmn(id,false))
                .addString("sequential.bpmn20.xml",ApprovalPolicy.bpmn(id,true)).deploy();
            var runtime=engine.getRuntimeService();var tasks=engine.getTaskService();
            for(boolean sequential:List.of(false,true)) {
                var pid=runtime.startProcessInstanceByKey(ApprovalPolicy.key(id)+(sequential?"_sequential":"_parallel"),
                    Map.of("reviewers",new ArrayList<>(List.of("reviewer1","reviewer2")),"owner","owner")).getId();
                var review=tasks.createTaskQuery().processInstanceId(pid).list();assertEquals(sequential?1:2,review.size());
                assertNull(tasks.createTaskQuery().processInstanceId(pid).taskAssignee("owner").singleResult());
                var first=review.getFirst();tasks.setDueDate(first.getId(),new Date());tasks.setAssignee(first.getId(),"delegate");
                assertEquals("delegate",tasks.createTaskQuery().taskId(first.getId()).singleResult().getAssignee());
                tasks.complete(first.getId());
                assertNull(tasks.createTaskQuery().processInstanceId(pid).taskAssignee("owner").singleResult());
                tasks.complete(tasks.createTaskQuery().processInstanceId(pid).singleResult().getId());
                var owner=tasks.createTaskQuery().processInstanceId(pid).taskAssignee("owner").singleResult();assertNotNull(owner);
                tasks.complete(owner.getId());
                assertNull(runtime.createProcessInstanceQuery().processInstanceId(pid).singleResult());
            }
            var rejected=runtime.startProcessInstanceByKey(ApprovalPolicy.key(id)+"_parallel",
                Map.of("reviewers",new ArrayList<>(List.of("reviewer1","reviewer2")),"owner","owner")).getId();
            runtime.deleteProcessInstance(rejected,"REJECT");
            assertEquals(0,tasks.createTaskQuery().processInstanceId(rejected).count());
            assertEquals("REJECT",engine.getHistoryService().createHistoricProcessInstanceQuery().processInstanceId(rejected).singleResult().getDeleteReason());
        } finally {
            try { engine.close(); } finally { dmn.close(); }
        }
    }
}
