package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.sdd.orchestrator.bpmn.InferenceRecoveryTest.*;

@EnabledIfEnvironmentVariable(named="SDD_BPMN_TEST_JDBC",matches="jdbc:postgresql:.*")
class ReviewRecoveryPostgresTest {
    @Test void recoverExactlyOneReviewAfterUpgrade()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var db=new JdbcTemplate(ds);
        var json=new ObjectMapper();
        var drafts=new ProcessDraftStore(db,tx,new TemplateCatalog(json));
        var actor=new Access.Identity("operator","demo",Set.of("read","process:edit"));
        String team=UUID.randomUUID().toString();
        var template=new TransactionTemplate(tx);
        var store=new RunStore(db,json,template);
        var transitions=mock(RunTransitions.class);
        var factory=mock(RunExecutionFactory.class);
        var product=mock(BpmnProductService.class);
        when(product.automaticDispatch()).thenReturn(true);
        when(transitions.productProfile(any(),any(),any())).thenReturn(true);
        var dispatcher=new RunDispatch(store,transitions,factory,product,null,db,json);
        template.executeWithoutResult(status->{
            status.setRollbackOnly();
            var root=drafts.clonePackage(actor,team,UUID.randomUUID(),"SDD_Pilot_Decisions_Overview",5);
            UUID pub=UUID.randomUUID(),id=UUID.randomUUID();
            var node=new BpmnOperationContract.Node("a",BpmnOperationContract.Kind.AGENT,"developer","collective.review",1,Map.of(),Map.of());
            db.update("""
                INSERT INTO orchestration.bpmn_publication(scope,team_id,id,draft_id,draft_version,source_sha256,definition_id,compiled_sha256,contract,profile,author)
                VALUES ('demo',?,?,?,0,?,'def','hash',CAST(? AS jsonb),'test','operator')
                """,team,pub,root.id(),root.sha256(),store.encode(Map.of("a",node)));
            db.update("""
                INSERT INTO orchestration.bpmn_instance(scope,team_id,id,publication_id,engine_id,story_id,creator,state)
                VALUES ('demo',?,?,?,?,'CALC7','operator','ACTIVE')
                """,team,id,pub,id.toString());
            db.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,result_data,attempt_count,failure_code)
                VALUES ('demo',?,?,'review','a','collective.review','AGENT','worker','UNKNOWN','{"revision":2}',?,CAST(? AS jsonb),4,?)
                """,team,id,HASH,store.encode(history()),CHECK);
            db.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,result_data,completion_no)
                VALUES ('demo',?,?,'prior','prior','kaneo.task.create','SERVICE','worker','COMPLETE','{}','prior','{"id":"held"}',1)
                """,team,id);
            var prior=store.work("demo",team,id,"prior");
            var old=store.work("demo",team,id,"review");
            doThrow(ApiError.unavailable("integration-adapter-login")).doNothing().when(factory).preflight(actor,team,id);
            assertThrows(ApiError.class,()->dispatcher.retryAgent(actor,team,id,"review",HASH,"",true));
            assertEquals(old,store.work("demo",team,id,"review"));
            dispatcher.retryAgent(actor,team,id,"review",HASH,"",true);
            var after=store.work("demo",team,id,"review");
            assertEquals("PENDING",after.state());
            assertEquals(4,after.attempts());
            assertEquals(old.inputs(),after.inputs());
            assertEquals(old.inputSha256(),after.inputSha256());
            assertEquals(prior,store.work("demo",team,id,"prior"));
            assertEquals(1,dispatcher.attempts(actor,team,id,"review",0).size());
            assertThrows(ApiError.class,()->dispatcher.retryAgent(actor,team,id,"review",HASH,"",true));
            verify(factory,times(2)).preflight(actor,team,id);
            verifyNoMoreInteractions(factory);
        });
    }
}
