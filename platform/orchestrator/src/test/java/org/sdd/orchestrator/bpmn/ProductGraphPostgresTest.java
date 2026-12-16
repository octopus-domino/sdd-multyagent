package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Use an isolated authoring database with migration 005 and the restricted app role. */
@EnabledIfEnvironmentVariable(named="SDD_BPMN_TEST_JDBC",matches="jdbc:postgresql:.*")
class ProductGraphPostgresTest {
    @Test void reviewPinsAreImmutableAndTeamScoped()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var db=new JdbcTemplate(ds);
        var store=new ProcessDraftStore(db,tx,new TemplateCatalog(new ObjectMapper()));
        var actor=new Access.Identity("operator","demo",Set.of("read","process:edit","projects:manage","approve:architect"));
        String team=UUID.randomUUID().toString();
        new TransactionTemplate(tx).executeWithoutResult(status->{
            status.setRollbackOnly();
            var root=store.clonePackage(actor,team,UUID.randomUUID(),"SDD_Pilot_Decisions_Overview",5);
            UUID pub=UUID.randomUUID(),id=UUID.randomUUID(),token=UUID.randomUUID();
            db.update("""
                INSERT INTO orchestration.bpmn_publication(scope,team_id,id,draft_id,draft_version,source_sha256,definition_id,compiled_sha256,contract,profile,author)
                VALUES ('demo',?,?,?,0,?,'def','hash','{}','test','operator')
                """,team,pub,root.id(),root.sha256());
            db.update("""
                INSERT INTO orchestration.bpmn_instance(scope,team_id,id,publication_id,engine_id,story_id,creator,state)
                VALUES ('demo',?,?,?,?,'story','operator','ACTIVE')
                """,team,id,pub,id.toString());
            db.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,claim_token,lease_until)
                VALUES ('demo',?,?,'t','a','artifact.validate','SERVICE','worker','CLAIMED','{}','hash',?,now()+interval '1 minute')
                """,team,id,token);
            var json=new ObjectMapper();
            String doc="""
                {"stepId":"requirements","nodes":[{"id":"REQ_X","kind":"REQUIREMENT","statement":"test","links":[]}],"files":{"doc.txt":"version one"}}
                """;
            doc=BpmnReviewFeedback.parse(json,doc).toString();
            UUID rev=UUID.randomUUID();
            db.update("""
                INSERT INTO orchestration.bpmn_artifact_revision(scope,team_id,instance_id,id,artifact_type,revision_no,source_task_id,content,sha256,author,metadata)
                VALUES ('demo',?,?,?,'requirements',1,'t',?,?,'analyst','{}')
                """,team,id,rev,RevisionObjects.manifest(json,doc),org.sdd.orchestrator.Workflow.hash(doc));
            new ObjectLedger(db,json,"demo",team,id).append(rev,doc);
            UUID project=UUID.randomUUID();
            db.update("INSERT INTO orchestration.bpmn_project_revision(scope,team_id,id,version,publication_id,document,author) VALUES('demo',?,?,1,?,'{}','operator')",team,project,pub);
            db.update("INSERT INTO orchestration.bpmn_project_snapshot(scope,team_id,instance_id,project_id,version,document,sha256) VALUES('demo',?,?,?,1,'{}',?)",team,id,project,"a".repeat(64));
            var graph=new ProductGraphStore(db,json,"demo",team,project);
            assertTrue(graph.view(-1).nodes().isEmpty());
            db.update("""
                INSERT INTO orchestration.bpmn_artifact_event(scope,team_id,instance_id,task_id,revision_id,completion_no,kind,actor,evidence,dependency_pins)
                SELECT scope,team_id,instance_id,'t',id,1,'artifact.accept','operator','{}','{}'
                FROM orchestration.bpmn_artifact_revision WHERE instance_id=?
                """,id);
            var first=graph.view(-1);
            assertEquals(2,first.nodes().size());
            var patch=json.createObjectNode().put("action","PROPOSE");
            var data=patch.putObject("patch").put("base",first.head()).put("project",project.toString()).put("ref","markdown");
            data.putArray("paths");
            data.putArray("notes").addObject().put("id","test").put("title","review").put("body","memo").put("share",true).putArray("links");
            var architect=new Access.Identity("architect-reviewer","demo",Set.of("read","approve:architect"));
            assertThrows(ApiError.class,()->graph.submit(architect,1,patch));
            graph.submit(actor,1,patch);
            var pending=graph.view(-1);
            assertEquals(1,pending.pending().size());
            assertEquals(first.head(),pending.head());
            var approve=json.createObjectNode().put("action","APPROVE").put("id",pending.pending().getFirst().id().toString());
            assertThrows(ApiError.class,()->graph.submit(actor,1,approve));
            graph.submit(architect,1,approve);
            assertThrows(ApiError.class,()->graph.submit(actor,1,patch));
            assertEquals(first.head(),graph.view(1).head());
            assertEquals(3,graph.view(-1).nodes().size());
            assertTrue(ProductGraphStore.pinned(db,json,"demo",team,id).isEmpty());
            graph.capture(id);
            assertEquals("review\nmemo",ProductGraphStore.pinned(db,json,"demo",team,id).getFirst().body());
            var stable=graph.view(-1);
            data.put("base",stable.head());
            var item=data.putArray("notes").addObject().put("id","R").put("title","Rule").put("kind","TABLE")
                .put("baseVersion",stable.version()).put("body",ProductModelTest.TABLE).put("share",true);
            item.putArray("links");
            graph.submit(actor,1,patch);
            var firstProposal=graph.view(-1).pending().getFirst().id().toString();
            item.put("id","S");
            graph.submit(actor,1,patch);
            graph.submit(architect,1,approve.put("id",firstProposal));
            var changed=graph.view(-1);
            approve.put("id",changed.pending().getFirst().id().toString());
            assertThrows(ApiError.class,()->graph.submit(architect,1,approve));
            graph.submit(architect,1,approve.put("reviewedHead",changed.head()));
            assertEquals(5,graph.view(-1).nodes().size());
            var newHead=graph.view(-1);
            String newPin=newHead.version()+":"+newHead.head(),oldPin=stable.version()+":"+stable.head();
            assertEquals(3,graph.bind(newPin,true).size());
            assertEquals(1,graph.bind(oldPin,false).size());
            assertThrows(ApiError.class,()->graph.bind(oldPin,true));
            assertThrows(ApiError.class,()->graph.bind(stable.version()+":"+newHead.head(),false));
            assertEquals(3,graph.view(stable.version()).nodes().size());
            assertEquals(1,ProductGraphStore.pinned(db,json,"demo",team,id).size());
            String diagram="SDD-DIAGRAM/1 ER\nH4sIAAAAAAACA7PJrXAvSizI8M1PSc2xsynKzy/Rt7PRRxEFAPaiT7gkAAAA";
            data.put("base",newHead.head()).put("ref","diagram/ER");
            var drawing=data.putArray("notes").addObject().put("id","ER-sample").put("title","Schema")
                .put("body",diagram).put("share",true);
            drawing.putArray("links").addObject().put("type","documents").put("target","note:R");
            assertThrows(ApiError.class,()->graph.submit(actor,1,patch));
            drawing.put("share",false);
            graph.submit(actor,1,patch);
            var proposed=graph.view(-1).pending().getFirst();
            graph.submit(architect,1,approve.put("id",proposed.id().toString()).put("reviewedHead",newHead.head()));
            var withDrawing=graph.view(-1);
            assertTrue(withDrawing.nodes().stream().anyMatch(n->diagram.equals(n.body())&&!n.share()));
            assertEquals(3,graph.bind(withDrawing.version()+":"+withDrawing.head(),true).size());
            assertEquals(5,graph.view(newHead.version()).nodes().size());
            db.queryForObject("SELECT set_config('sdd.team','other',true)",String.class);
            assertTrue(ProductGraphStore.pinned(db,json,"demo",team,id).isEmpty());
            assertTrue(graph.view(-1).nodes().isEmpty());
        });
    }
}
