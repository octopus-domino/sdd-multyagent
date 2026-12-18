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
class PublishedProcessPostgresTest {
    @Test void objectMemoryBackfillsOnlyTheSelectedRunAndHonorsPins()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var db=new JdbcTemplate(ds);
        var store=new ProcessDraftStore(db,tx,new TemplateCatalog(new ObjectMapper()));
        var actor=new Access.Identity("operator","demo",Set.of("read","process:edit"));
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
            db.update("""
                INSERT INTO orchestration.bpmn_artifact_revision(scope,team_id,instance_id,id,artifact_type,revision_no,source_task_id,content,sha256,author,metadata)
                VALUES ('demo',?,?,?,'requirements',1,'t',?,?,'analyst','{}')
                """,team,id,UUID.randomUUID(),doc,org.sdd.orchestrator.Workflow.hash(doc));
            var ledger=new ObjectLedger(db,json,"demo",team,id);
            var context=new SharedStoryContext(SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","mcpReads","8")),
                "rev",Map.of("stage","implementation-plan","acceptedRevisions",Map.of("requirements","t")));
            var source=json.createObjectNode();
            source.putArray("acceptedDependencies").add(BpmnReviewFeedback.parse(json,doc));
            ledger.backfill();ledger.backfill();
            var policies=new RunMemoryStore(db,json);
            UUID pin=UUID.randomUUID();
            var view=new RunPassport.View("commit",Map.of(),pin,Map.of("contextMode","LEGACY"),null,
                "a".repeat(64),"READY",true,List.of(),List.of());
            var target=RunPassport.validate(Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","16"));
            policies.enable("demo",team,id,pub,"operator",view,target);
            var active=policies.read("demo",team,id);
            assertEquals(target,active.policy());
            assertEquals(pin,active.contextId());
            var dispatch=UUID.randomUUID();
            policies.dispatch("demo",team,id,"t",dispatch,"analyst","requirements","agent.execute","v1","OBJECT",350);
            assertEquals(1,policies.usage("demo",team,id).getFirst().unconfirmed());
            assertEquals("missing-token-usage",assertThrows(RunPassport.BudgetPause.class,()->policies.checkOperation("demo",team,id,"t",100)).code);
            var usage=new RunPassport.Meter(UUID.randomUUID(),"analyst","requirements","agent.execute","reasoning",10L,20L,4L).linked(dispatch,2,63);
            policies.record("demo",team,id,usage);
            policies.record("demo",team,id,usage);
            policies.checkOperation("demo",team,id,"other",1);
            policies.checkOperation("demo",team,id,"t",31);
            assertEquals("operation-token-limit",assertThrows(RunPassport.BudgetPause.class,()->policies.checkOperation("demo",team,id,"t",30)).code);
            var secondDispatch=UUID.randomUUID();
            policies.dispatch("demo",team,id,"t",secondDispatch,"analyst","requirements","agent.execute","v2","OBJECT",320);
            policies.record("demo",team,id,new RunPassport.Meter(UUID.randomUUID(),"analyst","requirements","agent.execute","reasoning",3L,5L,0L));
            var trace=new RunPassport.Trace(2,63,1,3,1,20,0,0);
            policies.trace("demo",team,id,dispatch,trace,"a".repeat(64));
            policies.trace("demo",team,id,dispatch,trace,"a".repeat(64));
            policies.trace("demo",team,id,secondDispatch,trace,"a".repeat(64));
            var grouped=policies.usage("demo",team,id);
            assertEquals(3,grouped.size());
            assertEquals(1,grouped.stream().map(RunPassport.Usage::taskKey).filter(Objects::nonNull).distinct().count());
            var first=grouped.stream().filter(r->"v1".equals(r.epoch())).findFirst().orElseThrow();
            assertEquals(1,grouped.stream().filter(r->"v2".equals(r.epoch())).findFirst().orElseThrow().trace().earlierPages());
            assertEquals(trace,first.trace());
            assertNotNull(first.startedAt());
            assertEquals(1,first.calls());
            assertEquals(350,first.requestBytes());
            assertEquals(63,first.mcpBytes());
            assertEquals(0,first.unconfirmed());
            assertEquals(10L,first.input());
            assertTrue(grouped.stream().anyMatch(r->r.epoch()==null));
            assertTrue(policies.usage("demo",team,UUID.randomUUID()).isEmpty());
            assertNull(policies.read("demo",team,UUID.randomUUID()));
            assertEquals(doc,db.queryForObject("SELECT content FROM orchestration.bpmn_artifact_revision WHERE instance_id=?",String.class,id));
            var objects=ledger.snapshot(context,source);
            assertEquals(2,objects.size());
            var claim=ledger.new Claim();
            var projected=BpmnReviewFeedback.parse(json,doc);
            var firstProjection=claim.read("requirements","t",projected);
            assertEquals(objects,firstProjection);
            assertSame(firstProjection,claim.read("requirements","t",projected.deepCopy()));
            assertThrows(IllegalStateException.class,()->claim.read("requirements","different",projected));
            assertThrows(IllegalStateException.class,()->claim.read("requirements","t",json.readTree(doc.replace("version one","other"))));
            assertNotSame(firstProjection,ledger.new Claim().read("requirements","t",projected));
            assertEquals("version one",objects.getFirst().body());
            assertThrows(IllegalStateException.class,()->new ObjectLedger(db,json,"demo",team,UUID.randomUUID()).snapshot(context,source));
            assertEquals("CLAIMED",db.queryForObject("SELECT state FROM orchestration.bpmn_work_order WHERE instance_id=?",String.class,id));
            assertEquals(2,db.queryForObject("SELECT count(*) FROM orchestration.bpmn_memory_object WHERE instance_id=?",Integer.class,id));
            var large=json.createObjectNode().put("stepId","requirements");
            var nodes=large.putArray("nodes");
            for(int i=0;i<1000;i++)nodes.addObject().put("kind","REQUIREMENT").put("id","REQ_"+i).put("statement","я".repeat(200));
            var files=large.putObject("files");
            for(int i=0;i<500;i++)files.put("test"+i+".txt","данные".repeat(80));
            var raw=large.toString();
            UUID rev=UUID.randomUUID();
            String sha=org.sdd.orchestrator.Workflow.hash(raw);
            String template=RevisionObjects.manifest(json,raw);
            assertFalse(template.contains("данные"));
            db.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256)
                VALUES ('demo',?,?,'t2','a','agent.execute','AGENT','worker','COMPLETE','{}','hash')
                """,team,id);
            db.update("""
                INSERT INTO orchestration.bpmn_artifact_revision(scope,team_id,instance_id,id,artifact_type,revision_no,source_task_id,content,sha256,author,metadata)
                VALUES ('demo',?,?,?,'requirements',2,'t2',?,?,'analyst','{}')
                """,team,id,rev,template,sha);
            ledger.append(rev,raw);
            db.update("UPDATE orchestration.bpmn_work_order SET assembly=jsonb_build_object('protocol','objects-1','filled',5,'total',6,'draft',?::text) WHERE instance_id=? AND task_id='t'",raw,id);
            assertEquals(5,db.queryForObject("SELECT (assembly->>'filled')::int FROM orchestration.bpmn_work_order WHERE instance_id=? AND task_id='t'",Integer.class,id));
            assertEquals(raw,db.queryForObject("SELECT assembly_body::jsonb->>'draft' FROM orchestration.bpmn_work_order WHERE instance_id=? AND task_id='t'",String.class,id));
            db.update("UPDATE orchestration.bpmn_work_order SET assembly=NULL WHERE instance_id=? AND task_id='t'",id);
            assertNull(db.queryForObject("SELECT assembly_body FROM orchestration.bpmn_work_order WHERE instance_id=? AND task_id='t'",String.class,id));
            var refs=new RevisionObjects(db,json,"demo",team,id);
            var ref=RevisionObjects.pin(rev,sha);
            assertEquals(raw,refs.resolve(ref,new java.util.HashMap<>()));
            assertEquals(doc,refs.resolve(doc,new java.util.HashMap<>()));
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->new RevisionObjects(db,json,"demo",team,UUID.randomUUID()).resolve(ref,new java.util.HashMap<>()));
            db.execute("SET LOCAL sdd.team = 'unrelated'");
            assertEquals(0,db.queryForObject("SELECT count(*) FROM orchestration.bpmn_memory_object WHERE instance_id=?",Integer.class,id));
        });
    }
    @Test void switchingFormatKeepsPrivateDraftAndAttemptsUntilCompletion()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var db=new JdbcTemplate(ds);
        var store=new ProcessDraftStore(db,tx,new TemplateCatalog(new ObjectMapper()));
        var actor=new Access.Identity("operator","demo",Set.of("read","process:edit"));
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
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,attempt_count,failure_code)
                VALUES ('demo',?,?,'t','a','agent.execute','AGENT','worker','UNKNOWN','{}','hash',2,'bpmn-assembly-invalid')
                """,team,id);
            String large="т".repeat(300000);
            db.update("UPDATE orchestration.bpmn_work_order SET assembly=jsonb_build_object('total',2,'filled',1,'draft',?::text) WHERE instance_id=?",large,id);
            String active="SELECT coalesce(assembly_body::jsonb,assembly)->>'draft' FROM orchestration.bpmn_work_order WHERE instance_id=?";
            String parked="SELECT parked_assembly::jsonb->>'draft' FROM orchestration.bpmn_work_order WHERE instance_id=?";
            assertThrows(ApiError.class,()->BpmnProcessRuntime.switchDraft(db,"demo",team,id,"wrong",true));
            BpmnProcessRuntime.switchDraft(db,"demo",team,id,"t",true);
            assertNull(db.queryForObject(active,String.class,id));
            assertEquals(large,db.queryForObject(parked,String.class,id));
            assertThrows(ApiError.class,()->BpmnProcessRuntime.switchDraft(db,"demo",team,id,"t",true));
            db.update("UPDATE orchestration.bpmn_work_order SET assembly=jsonb_build_object('protocol','objects-1','total',3,'filled',2,'draft','new') WHERE instance_id=?",id);
            BpmnProcessRuntime.switchDraft(db,"demo",team,id,"t",false);
            assertEquals(large,db.queryForObject(active,String.class,id));
            assertEquals("new",db.queryForObject(parked,String.class,id));
            BpmnProcessRuntime.switchDraft(db,"demo",team,id,"t",true);
            assertEquals("new",db.queryForObject(active,String.class,id));
            assertTrue(db.queryForObject("SELECT state='UNKNOWN' AND attempt_count=2 AND failure_code='bpmn-assembly-invalid' FROM orchestration.bpmn_work_order WHERE instance_id=?",Boolean.class,id));
            db.update("UPDATE orchestration.bpmn_work_order SET state='CLAIMED',claim_token=?,lease_until=now()+interval '1 minute' WHERE instance_id=?",token,id);
            assertThrows(ApiError.class,()->BpmnProcessRuntime.switchDraft(db,"demo",team,id,"t",false));
            db.update("UPDATE orchestration.bpmn_work_order SET state='COMPLETE',claim_token=NULL,lease_until=NULL WHERE instance_id=?",id);
            assertNull(db.queryForObject(parked,String.class,id));
            assertNull(db.queryForObject(active,String.class,id));
        });
    }
    @Test void onlyCurrentClaimCanAppendExternalEvidence()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var db=new JdbcTemplate(ds);
        var store=new ProcessDraftStore(db,tx,new TemplateCatalog(new ObjectMapper()));
        var actor=new Access.Identity("operator","demo",Set.of("read","process:edit"));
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
            String event="[{\"phase\":\"READ\"}]";
            BpmnProcessRuntime.appendEffects(db,actor,team,id,"t",token,event);
            assertThrows(ApiError.class,()->BpmnProcessRuntime.appendEffects(db,actor,team,id,"t",UUID.randomUUID(),event));
            BpmnProcessRuntime.appendEffects(db,actor,team,id,"t",token,event);
            db.update("UPDATE orchestration.bpmn_work_order SET state='UNKNOWN',failure_code='model-gateway-timeout',claim_token=NULL,lease_until=NULL WHERE instance_id=?",id);
            db.update("UPDATE orchestration.bpmn_work_order SET state='CLAIMED',actor='operator',claim_token=?,lease_until=now()+interval '1 minute',attempt_count=2,failure_code=NULL WHERE instance_id=?",token,id);
            db.update("UPDATE orchestration.bpmn_work_order SET recovery_checkpoint='{}' WHERE instance_id=?",id);
            db.update("UPDATE orchestration.bpmn_work_order SET state='COMPLETE',claim_token=NULL,lease_until=NULL WHERE instance_id=?",id);
            assertEquals("model-gateway-timeout",db.queryForObject("SELECT attempt_log#>>'{0,code}' FROM orchestration.bpmn_work_order WHERE instance_id=?",String.class,id));
            assertTrue(db.queryForObject("SELECT jsonb_array_length(attempt_log)=3 AND recovery_checkpoint IS NULL AND NOT has_column_privilege(current_user,'orchestration.bpmn_work_order','attempt_log','UPDATE') FROM orchestration.bpmn_work_order WHERE instance_id=?",Boolean.class,id));
            assertEquals(2,db.queryForObject("SELECT jsonb_array_length(result_data#>'{_sdd,effects}') FROM orchestration.bpmn_work_order WHERE instance_id=?",Integer.class,id));
            String cards="x".repeat(30000);
            db.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,result_data,actor,completion_no)
                VALUES ('demo',?,?,'cards','cards1','kaneo.task.createMany','SERVICE','worker','COMPLETE','{}','hash',jsonb_build_object('taskIds',CAST(? AS text)),'worker',1)
                """,team,id,cards);
            var refs=new RevisionObjects(db,new ObjectMapper(),"demo",team,id);
            assertEquals(cards,refs.expand(Map.of("taskIds",RevisionObjects.cards("cards",cards)),new HashMap<>()).get("taskIds"));
            assertThrows(IllegalStateException.class,()->refs.expand(Map.of("taskIds",RevisionObjects.cards("cards","changed")),new HashMap<>()));
        });
    }
    @Test void archivedPublicationRemainsReadableAndOnlyAnEditorCanForkItsExactPackage()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var store=new ProcessDraftStore(new JdbcTemplate(ds),tx,new TemplateCatalog(new ObjectMapper()));
        var reader=new Access.Identity("lead-reviewer","demo",Set.of("read","approve:lead"));
        var editor=new Access.Identity("operator","demo",Set.of("read","process:edit"));
        String team=UUID.randomUUID().toString();
        new TransactionTemplate(tx).executeWithoutResult(status->{
            status.setRollbackOnly();
            var root=store.clonePackage(editor,team,UUID.randomUUID(),"SDD_Pilot_Decisions_Overview",5);
            var drafts=store.packageSnapshot(editor,team,root.id());
            var members=drafts.stream().map(d->new BpmnProcessRuntime.SourceMember(d.id(),d.version(),d.sha256(),d.templateId())).toList();
            var pub=new BpmnProcessRuntime.Publication(UUID.randomUUID(),root.id(),0,root.sha256(),"test","hash","test","operator","now",members);
            var changed=store.save(editor,team,root.id(),0,"Changed",root.xml().replace("SDLC v5","New draft"));
            assertNotEquals(root.sha256(),changed.sha256());
            var versions=store.packageSnapshot(editor,team,root.id()).stream().collect(Collectors.toMap(ProcessDraftStore.Draft::id,ProcessDraftStore.Draft::version));
            store.archive(editor,team,root.id(),versions);
            var rows=store.published(reader,team,pub);
            assertEquals(18,rows.size());
            assertEquals(root.xml(),rows.stream().filter(d->d.id().equals(root.id())).findFirst().orElseThrow().xml());
            UUID request=UUID.randomUUID();
            assertThrows(ApiError.class,()->store.fork(reader,team,pub,request));
            var copy=store.fork(editor,team,pub,request);
            assertNotEquals(root.id(),copy.id());
            assertEquals(copy.id(),store.fork(editor,team,pub,request).id());
            var fork=store.packageSnapshot(editor,team,copy.id());
            assertEquals(18,store.list(reader,team).size());
            assertEquals(drafts.stream().collect(Collectors.toMap(ProcessDraftStore.Draft::templateId,ProcessDraftStore.Draft::sha256)),
                fork.stream().collect(Collectors.toMap(ProcessDraftStore.Draft::templateId,ProcessDraftStore.Draft::sha256)));
            assertThrows(ApiError.class,()->store.published(reader,"other-team",pub));
        });
    }
}
