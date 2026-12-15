package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Supplier;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessMigrationService;
import org.flowable.engine.migration.ActivityMigrationMapping;
import org.flowable.engine.migration.ProcessInstanceMigrationBuilder;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/**
 * Actual BPMN execution on the shared Spring-managed Flowable engine.
 * Native tasks are durable wait states. All external IO is outside the engine transaction.
 * Product work is opt-in and bound to the exact admitted provider configuration.
 */
@Service
@ConditionalOnProperty(name="sdd.bpmn.runtime.enabled",havingValue="true")
public class BpmnProcessRuntime {
    public record Publication(UUID id,UUID draftId,int draftVersion,String sourceSha256,String definitionId,
                              String compiledSha256,String profile,String author,String createdAt,List<SourceMember> sourceMembers){}
    public record SourceMember(UUID draftId,int version,String sha256,String key){}
    public record Instance(UUID id,UUID publicationId,String engineId,String storyId,String creator,String state,String updatedAt,String storyTitle){
        public Instance(UUID id,UUID publicationId,String engineId,String storyId,String creator,String state,String updatedAt){
            this(id,publicationId,engineId,storyId,creator,state,updatedAt,null);
        }
    }
    public record Work(String taskId,String activityId,String operation,String kind,String assignee,String state,
                       Map<String,Object> inputs,String inputSha256,Map<String,Object> result,String actor,int attempts,String failureCode){
        public Work(String taskId,String activityId,String operation,String kind,String assignee,String state,
                    Map<String,Object> inputs,String inputSha256,Map<String,Object> result,String actor){
            this(taskId,activityId,operation,kind,assignee,state,inputs,inputSha256,result,actor,0,null);
        }
    }
    public record Migration(UUID id,UUID sourcePublicationId,UUID targetPublicationId,String oldTaskId,String newTaskId,
                            String legacyReviewTaskId,String validationTaskId,String artifactSha256,String actor,String reason,String createdAt){}
    public record MigrationPreview(UUID sourcePublicationId,UUID targetPublicationId,String oldActivityId,String targetActivityId,
                                   String oldTaskId,String reviewTaskId,String validationTaskId,String artifactSha256,String kaneoTaskId,
                                   int completedCount,String nextRole,String initiator,String token){}
    public record Detail(Instance instance,Publication publication,List<Work> work,boolean automaticDispatch,List<BpmnArtifactJournal.View> artifacts,BpmnRuntimeRoute.View route,List<Migration> migrations,ProjectRegistry.Receipt project,Map<String,BpmnAgentRetry.View> agentStatus,RunPassport.View passport,Map<String,List<BpmnArtifactVerifier.Evidence>> validationRetries,int practiceVersion,int latestPracticeVersion,Map<String,RecoveryPolicy.View> recovery,Set<String> technicalRepairs){}
    private record MigrationCheck(Instance row,Bound source,Bound target,BpmnMigrationCheckpoint.Proof proof,Node destination,
                                  List<Work> history,MigrationPreview preview){}

    public record Consultation(UUID id,String role,String question,String state,String answer,String artifactSha256,Map<String,Object> evidence,String createdAt){}
    private record ConsultationCall(BpmnProductService.Context context,Consultation existing,List<Map<String,Object>> conversation){}
    private record Bound(Publication publication,Map<String,Node> nodes){}
    private record Claim(BpmnProductService.Context context,UUID token,int attempt,String operation,boolean productMode){}
    record Ready(UUID run,String task,String inputHash,String repository,String board,String lane){}
    // One claim per run, Git repository, Kaneo project and serial backend per local polling cycle.
    static List<Ready> independent(List<Ready> queue){
        var batch=new ArrayList<Ready>();
        for(var item:queue){
            if(item.repository()==null||item.board()==null){
                if(batch.isEmpty())batch.add(item);
                break;
            }
            if(batch.stream().noneMatch(r->r.run().equals(item.run())||r.repository().equalsIgnoreCase(item.repository())
                    ||r.board().equals(item.board())||r.lane().equals(item.lane())))batch.add(item);
            if(batch.size()==3)break;
        }
        return batch;
    }
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final ProcessDraftStore drafts;
    private final RepositoryService repository;
    private final RuntimeService runtime;
    private final TaskService tasks;
    private final KaneoStoryProvider kaneo;
    private final BpmnProductService product;
    private final ProjectRegistry projects;
    private final RunMemoryStore memory;
    @org.springframework.beans.factory.annotation.Value("${sdd.bpmn.product.source-commit:unknown}")
    private String platformCommit;
    private final BpmnArtifactJournal artifactJournal;
    private final ProcessMigrationService migrations;
    private final TemplateCatalog templates;
    private static final String PUB="id,draft_id,draft_version,source_sha256,definition_id,compiled_sha256,profile,author,created_at,source_members::text AS members_text";
    private static final String RUN="""
        id,publication_id,engine_id,story_id,creator,state,updated_at,
        (SELECT left(split_part(w.result_data->>'story',chr(10),1),300)
           FROM orchestration.bpmn_work_order w
          WHERE w.scope=bpmn_instance.scope AND w.team_id=bpmn_instance.team_id
            AND w.instance_id=bpmn_instance.id AND w.operation='kaneo.story.read' AND w.state='COMPLETE'
          ORDER BY w.completion_no LIMIT 1) AS story_title
        """;
    private static final String WORK="task_id,activity_id,operation,executor_kind,assignee,state,input_data::text,input_sha256,result_data::text,actor,attempt_count,failure_code";
    public BpmnProcessRuntime(JdbcTemplate jdbc,PlatformTransactionManager manager,ObjectMapper mapper,ProcessDraftStore drafts,
                              RepositoryService repository,RuntimeService runtime,TaskService tasks,KaneoStoryProvider kaneo,ObjectProvider<BpmnProductService> products,
                              ProcessEngine engine,TemplateCatalog templates){
        this.jdbc=jdbc;this.mapper=mapper;this.drafts=drafts;this.repository=repository;this.runtime=runtime;this.tasks=tasks;this.kaneo=kaneo;
        this.product=products.getIfAvailable();this.migrations=engine.getProcessMigrationService();this.templates=templates;
        projects=new ProjectRegistry(jdbc,mapper,product);
        memory=new RunMemoryStore(jdbc,mapper);
        this.artifactJournal=new BpmnArtifactJournal(jdbc,mapper);
        tx=new TransactionTemplate(manager);tx.setTimeout(30);
        Boolean safe=jdbc.queryForObject("SELECT NOT (rolsuper OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class);
        Integer count=jdbc.queryForObject("""
            SELECT count(*)::int FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname='orchestration' AND c.relname IN ('bpmn_publication','bpmn_instance','bpmn_work_order','bpmn_artifact_revision','bpmn_artifact_event','bpmn_instance_migration','bpmn_consultation','bpmn_project_revision','bpmn_project_snapshot','bpmn_run_memory','bpmn_model_usage','bpmn_context_policy','bpmn_validation_retry','bpmn_team_practice','bpmn_practice_binding')
            AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner<>(SELECT oid FROM pg_roles WHERE rolname=current_user)
            """,Integer.class);
        if(!Boolean.TRUE.equals(safe)||!Integer.valueOf(15).equals(count))throw new IllegalStateException("Restricted BPMN runtime schema required");
        Integer queueColumns=jdbc.queryForObject("SELECT count(*)::int FROM information_schema.columns WHERE table_schema='orchestration' AND table_name='bpmn_work_order' AND column_name IN ('attempt_count','next_attempt_at','claim_token','lease_until','failure_code','completion_no','assembly','assembly_body','parked_assembly','recovery_checkpoint','attempt_log')",Integer.class);
        if(!Integer.valueOf(11).equals(queueColumns))throw new IllegalStateException("BPMN durable dispatch migration required");
    }
    private <T> T scoped(Access.Identity actor,String team,Supplier<T> operation){
        return tx.execute(status->{
            jdbc.queryForObject("SELECT set_config('sdd.scope',?,true)",String.class,actor.scope());
            jdbc.queryForObject("SELECT set_config('sdd.team',?,true)",String.class,team);
            return operation.get();
        });
    }
    private void lockTeam(Access.Identity actor,String team){
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,actor.scope()+"|bpmn|"+team);
    }
    private static ApiError missing(){return new ApiError(HttpStatus.NOT_FOUND,"bpmn-runtime-not-found");}
    private static ApiError conflict(){return new ApiError(HttpStatus.CONFLICT,"bpmn-runtime-conflict");}
    private String encode(Object value){
        try{return mapper.writeValueAsString(value);}catch(Exception ex){throw new IllegalStateException("BPMN serialization");}
    }
    private Map<String,Object> decode(String value){
        if(value==null)return Map.of();
        try{return mapper.readValue(value,new TypeReference<Map<String,Object>>(){});}catch(Exception ex){throw new IllegalStateException("BPMN result storage");}
    }
    private Map<String,Node> contract(String value){
        try{return mapper.readValue(value,new TypeReference<Map<String,Node>>(){});}catch(Exception ex){throw new IllegalStateException("BPMN contract storage");}
    }
    private List<SourceMember> members(String raw){
        try{return mapper.readValue(raw,new TypeReference<List<SourceMember>>(){});}catch(Exception invalid){throw new IllegalStateException("Invalid package membership");}
    }
    private Publication pub(java.sql.ResultSet rs)throws java.sql.SQLException{
        return new Publication(rs.getObject("id",UUID.class),rs.getObject("draft_id",UUID.class),rs.getInt("draft_version"),
            rs.getString("source_sha256"),rs.getString("definition_id"),rs.getString("compiled_sha256"),rs.getString("profile"),
            rs.getString("author"),rs.getTimestamp("created_at").toInstant().toString(),members(rs.getString("members_text")));
    }
    private Instance inst(java.sql.ResultSet rs)throws java.sql.SQLException{
        return new Instance(rs.getObject("id",UUID.class),rs.getObject("publication_id",UUID.class),rs.getString("engine_id"),
            rs.getString("story_id"),rs.getString("creator"),rs.getString("state"),rs.getTimestamp("updated_at").toInstant().toString(),rs.getString("story_title"));
    }
    private Work work(java.sql.ResultSet rs,RevisionObjects refs,Map<String,String> cache)throws java.sql.SQLException{
        return new Work(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),
            refs.expand(decode(rs.getString(7)),cache),rs.getString(8),refs.expand(decode(rs.getString(9)),cache),rs.getString(10),rs.getInt(11),rs.getString(12));
    }
    private Bound bound(String scope,String team,UUID id){
        var rows=jdbc.query("SELECT "+PUB+",contract::text AS contract_text FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? AND id=?",
            (rs,i)->new Bound(pub(rs),contract(rs.getString("contract_text"))),scope,team,id);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    private Instance instance(String scope,String team,UUID id){
        var rows=jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND id=?",
            (rs,i)->inst(rs),scope,team,id);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    private Work work(String scope,String team,UUID id,String taskId){
        var rows=jdbc.query("SELECT "+WORK+" FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?",
            (rs,i)->work(rs,new RevisionObjects(jdbc,mapper,scope,team,id),new HashMap<>()),scope,team,id,taskId);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    private boolean productTeam(Access.Identity actor,String team){
        return product!=null&&product.scope().equals(actor.scope())&&product.team().equals(team);
    }
    private Map<String,String> productAssignments(Access.Identity actor,String team){
        return productTeam(actor,team)?product.assignments():Map.of();
    }
    private boolean productProfile(Access.Identity actor,String team,Publication pub){
        if(RuntimeAdmission.PROFILE.equals(pub.profile()))return false;
        if(!productTeam(actor,team))throw conflict();
        if(!product.matches(team,pub.profile()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-publication-profile-mismatch");
        return true;
    }
    private BpmnPackageAdmission.Candidate candidate(Access.Identity actor,String team,UUID draftId){
        return BpmnPackageAdmission.prepare(draftId,drafts.packageSnapshot(actor,team,draftId),productAssignments(actor,team));
    }
    public BpmnPackageAdmission.Check check(Access.Identity actor,String team,UUID draftId){
        return candidate(actor,team,draftId).check();
    }
    public List<ProcessDraftStore.Draft> sources(Access.Identity actor,String team,UUID publicationId){
        actor.require("read");
        return scoped(actor,team,()->drafts.published(actor,team,bound(actor.scope(),team,publicationId).publication()));
    }
    public ProcessDraftStore.Draft fork(Access.Identity actor,String team,UUID publicationId,UUID requestId){
        actor.require("process:edit");
        return scoped(actor,team,()->drafts.fork(actor,team,bound(actor.scope(),team,publicationId).publication(),requestId));
    }
    public List<Publication> publications(Access.Identity actor,String team){
        return scoped(actor,team,()->jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? ORDER BY created_at DESC LIMIT 200",(rs,i)->pub(rs),actor.scope(),team));
    }
    public Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> expectedVersions){
        return publish(actor,team,draftId,expected,id,expectedVersions,null);
    }
    private Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> expectedVersions,Publication migrationSource){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var prior=jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? AND id=?",
                (rs,i)->pub(rs),actor.scope(),team,id);
            if(!prior.isEmpty()){
                var row=prior.getFirst();
                if(!row.draftId().equals(draftId)||row.draftVersion()!=expected)throw conflict();
                Map<UUID,Integer> actual=new HashMap<>();row.sourceMembers().forEach(m->actual.put(m.draftId(),m.version()));
                if(!actual.equals(expectedVersions))throw conflict();return row;
            }
            var draft=drafts.get(actor,team,draftId);
            if(draft.version()!=expected||!Workflow.hash(draft.xml()).equals(draft.sha256()))throw conflict();
            var candidate=candidate(actor,team,draftId);
            if(!candidate.check().versions().equals(expectedVersions))throw conflict();
            if(!candidate.check().ready()||candidate.expanded()==null)throw new ApiError(HttpStatus.CONFLICT,"bpmn-admission-blocked");
            String key="sddq_"+id.toString().replace("-","");
            boolean productMode=!RuntimeAdmission.check(candidate.expanded().xml()).ready();
            if(productMode&&!productTeam(actor,team))throw conflict();
            var compiled=productMode
                ?new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(candidate.expanded().xml(),key,product.assignments())
                :new DraftProcessCompiler(RuntimeAdmission.definitions()).compileQueued(candidate.expanded().xml(),key,Map.of("analyst","analyst-reviewer"));
            String profile=productMode?product.profile():RuntimeAdmission.PROFILE;
            if(migrationSource!=null){
                // Keep the admitted execution profile of a live instance, including compatible historical pins.
                if(!productMode||!productProfile(actor,team,migrationSource))throw conflict();
                profile=migrationSource.profile();
            }
            List<SourceMember> members=candidate.expanded().sources().stream().map(s->new SourceMember(s.id(),s.version(),s.sha256(),s.key())).toList();
            var deployment=repository.createDeployment().name(key).addString(key+".bpmn20.xml",compiled.xml()).deploy();
            var definition=repository.createProcessDefinitionQuery().deploymentId(deployment.getId()).singleResult();
            if(definition==null||!key.equals(definition.getKey()))throw new IllegalStateException("BPMN definition binding");
            jdbc.update("""
                INSERT INTO orchestration.bpmn_publication(scope,team_id,id,draft_id,draft_version,source_sha256,definition_id,compiled_sha256,contract,profile,author,source_members,node_origins)
                VALUES (?,?,?,?,?,?,?,?,CAST(? AS jsonb),?,?,CAST(? AS jsonb),CAST(? AS jsonb))
                """,actor.scope(),team,id,draftId,expected,draft.sha256(),definition.getId(),Workflow.hash(compiled.xml()),encode(compiled.nodes()),profile,actor.id(),encode(members),encode(candidate.expanded().origins()));
            return bound(actor.scope(),team,id).publication();
        });
    }
    public List<Instance> instances(Access.Identity actor,String team){
        return scoped(actor,team,()->jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? ORDER BY updated_at DESC LIMIT 200",(rs,i)->inst(rs),actor.scope(),team));
    }
    String revision(Access.Identity actor,String team,UUID id,UUID revision,String sha){
        return scoped(actor,team,()->{
            instance(actor.scope(),team,id);
            try{
                return new RevisionObjects(jdbc,mapper,actor.scope(),team,id).resolve(RevisionObjects.pin(revision,sha),new HashMap<>());
            }catch(org.springframework.dao.EmptyResultDataAccessException missing){throw missing();}
        });
    }
    public Detail detail(Access.Identity actor,String team,UUID id){
        return scoped(actor,team,()->detailIn(actor,team,id));
    }
    private Detail detailIn(Access.Identity actor,String team,UUID id){
        var row=instance(actor.scope(),team,id);
        var b=bound(actor.scope(),team,row.publicationId());var publication=b.publication();
        var items=history(actor,team,id);
        var statuses=new LinkedHashMap<String,BpmnAgentRetry.View>();
        for(var w:items)if("AGENT".equals(w.kind())){
            var node=b.nodes().get(w.activityId());
            statuses.put(w.taskId(),BpmnAgentRetry.view(w,BpmnAgentRetry.Policy.read(node==null?Map.of():node.settings())));
        }
        jdbc.query("""
            SELECT task_id,(assembly->>'filled')::int,(assembly->>'total')::int,(assembly->>'pages')::int,(assembly->>'savedChars')::int,parked_assembly IS NOT NULL
            FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=?
            AND state NOT IN ('COMPLETE','CANCELLED') AND (assembly IS NOT NULL OR parked_assembly IS NOT NULL)
            """,rs->{
                String task=rs.getString(1);
                var v=statuses.get(task);
                if(v!=null)statuses.put(task,new BpmnAgentRetry.View(v.status(),v.maxAttempts(),v.canRetry(),rs.getInt(2),rs.getInt(3),v.canRebuild(),rs.getInt(4),rs.getInt(5),rs.getBoolean(6)));
            },actor.scope(),team,id);
        var project=projects.receipt(actor.scope(),team,id);
        var passport=productTeam(actor,team)&&!RuntimeAdmission.PROFILE.equals(publication.profile())
            ?RunPassport.view(platformCommit,row,items,product.matches(team,publication.profile())&&
                (project==null||product.matches(team,project.snapshot().profile())),
                b.nodes().values().stream().anyMatch(n->"collective.review".equals(n.operationKey())),
                memory.read(actor.scope(),team,id),product.contracts(project==null?projects.defaults(null):project.snapshot().settings()),
                memory.usage(actor.scope(),team,id)):null;
        var recovery=new HashMap<String,RecoveryPolicy.View>();
        var indexed=new HashMap<String,Work>();
        for(var item:items)indexed.put(item.taskId(),item);
        jdbc.query("""
            SELECT task_id,recovery_checkpoint IS NOT NULL,lease_until
            FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND state IN ('CLAIMED','UNKNOWN')
            """,rs->{
                String task=rs.getString(1);
                var item=indexed.get(task);
                if(item!=null)recovery.put(task,RecoveryPolicy.view(item,rs.getBoolean(2),
                    rs.getTimestamp(3)==null?"":rs.getTimestamp(3).toInstant().toString()));
            },actor.scope(),team,id);
        Set<String> repairs=new HashSet<>();
        if(passport!=null&&product.matches(team,publication.profile())&&product.automaticDispatch())
            for(Work w:items)if("PENDING".equals(w.state())&&"human.review".equals(w.operation())&&
                actor.id().equals(w.assignee())&&repairPlan(b,w,items)!=null)repairs.add(w.taskId());
        return new Detail(row,publication,items,product!=null&&product.matches(team,publication.profile())&&product.automaticDispatch(),
            artifactJournal.views(actor.scope(),team,id),BpmnRuntimeRoute.read(repository.getBpmnModel(publication.definitionId()),b.nodes()).withTargets(items,b.nodes()),migrationHistory(actor,team,id),project,Map.copyOf(statuses),passport,passport==null?Map.of():memory.checks(actor.scope(),team,id),
            passport==null?0:practice(actor,team).pinned(id),passport==null?0:practice(actor,team).latest(),Map.copyOf(recovery),Set.copyOf(repairs));
    }
    /** Only the existing pin may be read. Never resolve a new package or accept an arbitrary context UUID. */
    public List<RunPassport.Knowledge> knowledge(Access.Identity actor,String team,UUID id){
        var run=detail(actor,team,id);
        if(run.passport()==null||run.passport().contextId()==null)throw missing();
        return product.knowledge(run.passport().contextId(),run.instance().storyId());
    }
    public Map<String,String> publishDocument(Access.Identity actor,String team,UUID id,UUID revision){
        actor.require("process:edit");
        var run=detail(actor,team,id);
        if(run.passport()==null||!product.matches(team,run.publication().profile())||
            !Set.of("ACTIVE","ENDED").contains(run.instance().state()))throw conflict();
        var view=run.artifacts().stream().filter(a->a.revision().id().equals(revision)&&"PUBLISHED".equals(a.status()))
            .findFirst().orElseThrow(BpmnProcessRuntime::conflict);
        return execution(actor,team,id).publishCompleted(id,run.work(),view.revision());
    }
    // Called under the same team lock and transaction as memory.enable. No claim, retry or publication.
    static void switchDraft(JdbcTemplate db,String scope,String team,UUID run,String task,boolean toObjects){
        int changed=db.update("""
            UPDATE orchestration.bpmn_work_order
            SET parked_assembly=coalesce(assembly_body,assembly::text), assembly=parked_assembly::jsonb
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND executor_kind='AGENT'
              AND state IN ('UNKNOWN','PENDING') AND claim_token IS NULL AND lease_until IS NULL
              AND recovery_checkpoint IS NULL AND (assembly IS NOT NULL OR parked_assembly IS NOT NULL)
              AND (assembly IS NULL OR coalesce(assembly->>'protocol','parts-1')=?)
              AND (parked_assembly IS NULL OR coalesce(parked_assembly::jsonb->>'protocol','parts-1')=?)
            """,scope,team,run,task,toObjects?"parts-1":"objects-1",toObjects?"objects-1":"parts-1");
        if(changed!=1)throw new ApiError(HttpStatus.CONFLICT,"bpmn-assembly-active");
    }
    public Detail enableMemory(Access.Identity actor,String team,UUID id,String checkpoint,Map<String,String> requested,String switchTask){
        actor.require("process:edit");
        var policy=RunPassport.validate(requested);
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var current=detailIn(actor,team,id);
            var view=current.passport();
            if(view==null)throw conflict();
            if(view.activation()!=null&&checkpoint.equals(view.activation().checkpoint())&&policy.equals(view.activation().policy()))
                return current;
            var pending=current.work().stream().filter(w->!Set.of("COMPLETE","CANCELLED").contains(w.state())).toList();
            if(!Set.of("READY","ENABLED").contains(view.availability())||!checkpoint.equals(view.checkpoint())||
                pending.isEmpty()||pending.stream().anyMatch(w->!RunPassport.configurable(w)))
                throw new ApiError(HttpStatus.CONFLICT,"bpmn-memory-checkpoint-changed");
            configurationIdle(actor,team,id,pending);
            boolean toObjects="OBJECT".equals(policy.get("strategy"));
            boolean change=toObjects!="OBJECT".equals(view.policy().get("strategy"));
            var drafts=pending.stream().filter(w->{
                var a=current.agentStatus().get(w.taskId());
                return a!=null&&(a.total()>0||a.parked());
            }).toList();
            if(change&&!drafts.isEmpty()){
                if(pending.size()!=1||!drafts.getFirst().taskId().equals(switchTask))
                    throw new ApiError(HttpStatus.CONFLICT,"bpmn-assembly-active");
                switchDraft(jdbc,actor.scope(),team,id,switchTask,toObjects);
            }else if(switchTask!=null)throw conflict();
            for(var w:pending)if(RunPassport.paused(w)){
                String stage=bound(actor.scope(),team,current.publication().id()).nodes().get(w.activityId()).settings().get("artifactType");
                try{RunPassport.checkBudget(SharedStoryContext.Policy.read(policy),Objects.toString(stage,""),view.usage());}
                catch(RunPassport.BudgetPause ex){throw ApiError.invalid(ex.code);}
                jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET next_attempt_at=now(),failure_code=NULL,updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING' AND failure_code=?
                    """,actor.scope(),team,id,w.taskId(),w.failureCode());
            }
            if(policy.containsKey("mcpReads"))new ObjectLedger(jdbc,mapper,actor.scope(),team,id).backfill();
            memory.enable(actor.scope(),team,id,current.publication().id(),actor.id(),view,policy);
            return detailIn(actor,team,id);
        });
    }
    /** Diagnostic only. Do not write a workflow verdict, advance Flowable or mint an approval. */
    public Detail retryValidation(Access.Identity actor,String team,UUID id,String task,String hash,String previous){
        var x=scoped(actor,team,()->{
            lockTeam(actor,team);
            var row=instance(actor.scope(),team,id);
            var binding=bound(actor.scope(),team,row.publicationId());
            var w=work(actor.scope(),team,id,task);
            var node=binding.nodes().get(w.activityId());
            if(!productProfile(actor,team,binding.publication())||node==null||!"human.review".equals(w.operation())||
               !"PENDING".equals(w.state())||!hash.equals(w.inputSha256()))throw conflict();
            if(actor.id().equals(w.assignee()))actor.require("approve:"+node.role());else actor.require("process:edit");
            activeTask(row,w,binding);noClaim(actor,team,id);
            return context(actor,team,row,binding,w);
        });
        var retries=scoped(actor,team,()->memory.checks(actor.scope(),team,id).getOrDefault(task,List.of()));
        if(retries.size()>=3)throw conflict();
        var report=execution(actor,team,id).retryValidation(x,previous,retries);
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var row=instance(actor.scope(),team,id);
            var w=work(actor.scope(),team,id,task);
            if(!"PENDING".equals(w.state())||!hash.equals(w.inputSha256())||!x.node().equals(bound(actor.scope(),team,row.publicationId()).nodes().get(w.activityId())))throw conflict();
            activeTask(row,w,bound(actor.scope(),team,row.publicationId()));
            memory.checked(actor.scope(),team,id,task,hash,retries.size()+1,actor.id(),report);
            return detailIn(actor,team,id);
        });
    }
    private List<Work> history(Access.Identity actor,String team,UUID id){
        var refs=new RevisionObjects(jdbc,mapper,actor.scope(),team,id);
        var cache=new HashMap<String,String>();
        return jdbc.query("SELECT "+WORK+" FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? ORDER BY CASE WHEN state='COMPLETE' THEN 0 ELSE 1 END,completion_no NULLS FIRST,updated_at,task_id",
            (rs,i)->work(rs,refs,cache),actor.scope(),team,id);
    }
    private TeamPractice practice(Access.Identity actor,String team){
        return new TeamPractice(jdbc,mapper,actor.scope(),team);
    }
    Map<String,Object> practiceView(Access.Identity actor,String team,int version){
        actor.require("roles:read");
        if(!productTeam(actor,team))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-team-forbidden");
        return scoped(actor,team,()->{
            var store=practice(actor,team);
            int latest=store.latest();
            return Map.of("revision",store.get(version<0?latest:version),"latest",latest,"skills",PracticeCatalog.SKILLS);
        });
    }
    TeamPractice.Revision savePractice(Access.Identity actor,String team,int expected,com.fasterxml.jackson.databind.JsonNode body){
        requireProjects(actor,team);actor.require("roles:read");actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            return practice(actor,team).save(expected,actor.id(),body);
        });
    }
    Detail updatePractice(Access.Identity actor,String team,UUID id,int previous,int version,String checkpoint){
        requireProjects(actor,team);actor.require("roles:read");actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var current=detailIn(actor,team,id);
            var view=current.passport();
            var pending=current.work().stream().filter(w->!Set.of("COMPLETE","CANCELLED").contains(w.state())).toList();
            if(view==null||!Set.of("READY","ENABLED").contains(view.availability())||!checkpoint.equals(view.checkpoint())||
                current.practiceVersion()!=previous||version!=current.latestPracticeVersion()||version<=previous||
                pending.isEmpty()||pending.stream().anyMatch(w->!RunPassport.configurable(w)))throw conflict();
            configurationIdle(actor,team,id,pending);
            if(current.agentStatus().values().stream().anyMatch(a->a.total()>0||a.parked()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-assembly-active");
            practice(actor,team).bind(id,version,actor.id());
            return detailIn(actor,team,id);
        });
    }
    private void requireProjects(Access.Identity actor,String team){
        actor.require("projects:manage");
        if(!productTeam(actor,team))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-team-forbidden");
    }
    Map<String,Object> integration(Access.Identity actor,String team,String kind,UUID project,int version,UUID run,
                                   String credential,String expected){
        requireProjects(actor,team);
        if("postgres".equals(kind)){
            String server=scoped(actor,team,()->jdbc.queryForObject("SELECT current_setting('server_version')",String.class));
            return Map.of("ok",true,"version",server,"checkedAt",java.time.Instant.now().toString());
        }
        // Never hold a connection during remote checks. Targets are selected only from server-owned settings.
        var target=scoped(actor,team,()->{
            if(run!=null){
                var row=instance(actor.scope(),team,run);
                if(!productProfile(actor,team,bound(actor.scope(),team,row.publicationId()).publication()))throw conflict();
                var receipt=projects.receipt(actor.scope(),team,run);
                if(receipt!=null){
                    if(!product.matches(team,receipt.snapshot().profile()))throw conflict();
                    return product.integrationSettings(kind,receipt.snapshot());
                }
            }
            return project==null?projects.defaults(null):projects.current(project,version).settings();
        });
        return product.integrations().check(kind,target,credential,expected);
    }
    Map<String,Object> catalog(Access.Identity actor,String team){
        requireProjects(actor,team);
        return scoped(actor,team,()->Map.of("defaults",projects.newDefaults(null),"skills",PracticeCatalog.SKILLS,"profile",product.profile(),
            "projects",projects.list(null),"maxOutputTokens",product.maxTokens()));
    }
    List<ProjectRegistry.Revision> revisions(Access.Identity actor,String team,UUID id){
        requireProjects(actor,team);
        return scoped(actor,team,()->projects.list(id));
    }
    ProjectRegistry.Revision saveProject(Access.Identity actor,String team,UUID id,int version,UUID publication,
                                         com.fasterxml.jackson.databind.JsonNode body){
        requireProjects(actor,team);
        var pub=scoped(actor,team,()->bound(actor.scope(),team,publication).publication());
        if(!productProfile(actor,team,pub))throw conflict();
        var prepared=projects.prepare(team,publication,body);
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            return projects.save(id,version,actor.id(),prepared);
        });
    }
    static void appendEffects(JdbcTemplate jdbc,Access.Identity actor,String team,UUID id,String task,UUID claim,String entry){
        if(jdbc.update("""
            UPDATE orchestration.bpmn_work_order SET
              result_data=coalesce(result_data,'{}'::jsonb) || jsonb_build_object('_sdd',
                coalesce(result_data->'_sdd','{}'::jsonb) || jsonb_build_object('effects',
                coalesce(result_data#>'{_sdd,effects}','[]'::jsonb) || CAST(? AS jsonb))),
              lease_until=now()+interval '30 minutes'
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
            AND claim_token=? AND lease_until>now()
            """,entry,actor.scope(),team,id,task,claim)!=1)throw conflict();
    }
    private BpmnProductService execution(Access.Identity actor,String team,UUID id){
        return execution(actor,team,id,null,null);
    }
    private BpmnProductService execution(Access.Identity actor,String team,UUID id,String task,UUID claim){
        var receipt=scoped(actor,team,()->projects.receipt(actor.scope(),team,id));
        if(receipt!=null&&!product.matches(team,receipt.snapshot().profile()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-project-profile-mismatch");
        var activation=scoped(actor,team,()->memory.read(actor.scope(),team,id));
        var settings=receipt==null?projects.defaults(null):product.runSettings(receipt.snapshot());
        var guidance=scoped(actor,team,()->{
            var store=practice(actor,team);
            return store.get(store.pinned(id));
        });
        return product.forRun(settings,activation,new RunPassport.Account(){
            public List<ObjectLedger.Entry> objects(SharedStoryContext context,com.fasterxml.jackson.databind.JsonNode data){
                return scoped(actor,team,()->new ObjectLedger(jdbc,mapper,actor.scope(),team,id).snapshot(context,data));
            }
            public ProjectRegistry.Settings module(UUID project,int version){
                return scoped(actor,team,()->projects.list(project).stream().filter(r->r.version()==version)
                    .findFirst().orElseThrow(()->ApiError.invalid("bpmn-module-project")).settings());
            }
            public TeamPractice.Revision practice(){return guidance;}
            public EffectJournal effects(){
                if(claim==null)return EffectJournal.NONE;
                return new EffectJournal(){
                    public List<Event> events(){
                        return scoped(actor,team,()->mapper.convertValue(EffectJournal.rows(work(actor.scope(),team,id,task).result()),
                            new com.fasterxml.jackson.core.type.TypeReference<List<Event>>(){}));
                    }
                    public void append(UUID operation,String phase,String reference){
                        scoped(actor,team,()->{
                            String entry=encode(List.of(EffectJournal.event(operation,phase,reference,actor.id())));
                            appendEffects(jdbc,actor,team,id,task,claim,entry);
                            return null;
                        });
                    }
                };
            }
            public DocumentAssembly.Store assembly(){
                if(claim==null)return null;
                return new DocumentAssembly.Store(){
                    public void issue(String path,String type,int length){
                        effects().append(BpmnProductRuntimeSupport.operationId(id,task),"ASSEMBLY",
                            path+" · "+type+" · размер "+length);
                    }
                    public String load(){
                        return scoped(actor,team,()->jdbc.queryForObject("""
                            SELECT coalesce(assembly_body,assembly::text) FROM orchestration.bpmn_work_order
                            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                            AND claim_token=? AND lease_until>now()
                            """,String.class,actor.scope(),team,id,task,claim));
                    }
                    public void save(String value){
                        scoped(actor,team,()->{
                            if(jdbc.update("""
                                UPDATE orchestration.bpmn_work_order SET assembly=CAST(? AS jsonb),lease_until=now()+interval '30 minutes'
                                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                                AND claim_token=? AND lease_until>now()
                                """,value,actor.scope(),team,id,task,claim)!=1)throw conflict();
                            return null;
                        });
                    }
                };
            }
            public List<RunPassport.Usage> totals(){
                return scoped(actor,team,()->memory.usage(actor.scope(),team,id));
            }
            public void dispatch(UUID dispatch,String role,String stage,String op,String strategy,int bytes){
                String epoch=activation==null?"initial":activation.createdAt()+"|"+activation.checkpoint();
                scoped(actor,team,()->{memory.dispatch(actor.scope(),team,id,task,dispatch,role,stage,op,epoch,strategy,bytes);return null;});
            }
            public void accept(RunPassport.Meter usage){
                scoped(actor,team,()->{memory.record(actor.scope(),team,id,usage);return null;});
            }
        });
    }
    public Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId){
        return start(actor,team,publicationId,id,storyId,null,0);
    }
    Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId,UUID projectId,int version){
        actor.require("process:edit");
        // Verify current team/project membership BEFORE any engine or database write.
        var selected=scoped(actor,team,()->bound(actor.scope(),team,publicationId).publication());
        boolean productMode=productProfile(actor,team,selected);
        if(projectId!=null){
            requireProjects(actor,team);
            if(!productMode)throw conflict();
        }
        var revision=projectId!=null?scoped(actor,team,()->projects.current(projectId,version)):
            productMode?new ProjectRegistry.Revision(null,0,actor.id(),"",projects.newDefaults(publicationId)):null;
        if(productMode&&!publicationId.equals(revision.settings().publicationId()))throw conflict();
        var source=kaneo.read(team,storyId);
        if(productMode&&!source.projectId().equals(revision.settings().kaneo().projectId()))
            throw ApiError.invalid("bpmn-kaneo-task-outside-project");
        Map<String,Object> initial=productMode?product.forProject(revision.settings()).startVariables(team,storyId):Map.of(DraftProcessCompiler.variable("storyId"),storyId);
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var prior=jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND id=?",(rs,i)->inst(rs),actor.scope(),team,id);
            if(!prior.isEmpty()){
                var row=prior.getFirst();
                if(!row.publicationId().equals(publicationId)||!row.storyId().equals(storyId))throw conflict();
                var existing=projects.receipt(actor.scope(),team,id);
                if(existing==null?projectId!=null:!Objects.equals(existing.snapshot().projectId(),projectId)||existing.snapshot().version()!=version)throw conflict();
                return detailIn(actor,team,id);
            }
            if(projectId!=null)projects.current(projectId,version);
            var publication=bound(actor.scope(),team,publicationId);
            if(productProfile(actor,team,publication.publication())!=productMode)throw conflict();
            Integer active=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND story_id=? AND state='ACTIVE'",Integer.class,actor.scope(),team,storyId);
            if(active==null||active>0)throw conflict();
            Integer unresolved=jdbc.queryForObject("""
                SELECT count(*)::int FROM orchestration.bpmn_instance i JOIN orchestration.bpmn_work_order w ON w.scope=i.scope AND w.team_id=i.team_id AND w.instance_id=i.id
                WHERE i.scope=? AND i.team_id=? AND i.story_id=? AND w.state IN ('CLAIMED','UNKNOWN')
                """,Integer.class,actor.scope(),team,storyId);
            if(unresolved==null||unresolved>0)throw conflict();
            var started=runtime.startProcessInstanceById(publication.publication().definitionId(),id.toString(),
                initial);
            jdbc.update("INSERT INTO orchestration.bpmn_instance(scope,team_id,id,publication_id,engine_id,story_id,creator,state) VALUES(?,?,?,?,?,?,?,'ACTIVE')",
                actor.scope(),team,id,publicationId,started.getId(),storyId,actor.id());
            if(productMode){
                projects.capture(id,revision,selected,platformCommit);
                var store=practice(actor,team);
                store.bind(id,store.latest(),actor.id());
            }
            synchronize(actor,team,instance(actor.scope(),team,id),publication);
            return detailIn(actor,team,id);
        });
    }
    /** Called only after an engine transition inside the same transaction. No network activity. */
    private void synchronize(Access.Identity actor,String team,Instance row,Bound bound){
        var live=runtime.createProcessInstanceQuery().processInstanceId(row.engineId()).singleResult();
        var current=tasks.createTaskQuery().processInstanceId(row.engineId()).list();
        if(live==null){
            jdbc.update("UPDATE orchestration.bpmn_work_order SET state='CANCELLED',updated_at=now() WHERE scope=? AND team_id=? AND instance_id=? AND state='PENDING'",actor.scope(),team,row.id());
            jdbc.update("UPDATE orchestration.bpmn_instance SET state='ENDED',updated_at=now() WHERE scope=? AND team_id=? AND id=? AND state='ACTIVE'",
                actor.scope(),team,row.id());return;
        }
        if(!bound.publication().definitionId().equals(live.getProcessDefinitionId())||current.isEmpty()||current.size()>100)
            throw new IllegalStateException("Unexpected BPMN wait state");
        for(Task task:current){
            Node node=bound.nodes().get(task.getTaskDefinitionKey());
            if(node==null)throw new IllegalStateException("Missing pinned work contract");
            if(node.kind()!=Kind.HUMAN&&!RuntimeAdmission.WORKER.equals(task.getAssignee()))throw new IllegalStateException("Unexpected technical assignment");
            if(node.kind()==Kind.HUMAN){
                String expected=productProfile(actor,team,bound.publication())?product.assignments().get(node.role()):"analyst-reviewer";
                if(!Objects.equals(expected,task.getAssignee()))throw new IllegalStateException("Unexpected human assignment");
            }
            Map<String,Object> inputs=new TreeMap<>();
            node.inputs().forEach((port,variable)->{
                Object value=tasks.getVariable(task.getId(),variable);
                if(!(value instanceof String||value instanceof Boolean||value instanceof Integer||value instanceof Long))
                    throw new IllegalStateException("Required input not produced");
                inputs.put(port,value);
            });
            String raw=encode(inputs);
            if(Input.utf8Bytes(raw)>240000)throw new IllegalStateException("Work input too large");
            jdbc.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256)
                VALUES(?,?,?,?,?,?,?,?,'PENDING',CAST(? AS jsonb),?) ON CONFLICT DO NOTHING
                """,actor.scope(),team,row.id(),task.getId(),node.activityId(),node.operationKey(),node.kind().name(),task.getAssignee(),raw,Workflow.hash(raw));
        }
    }
    private Task activeTask(Instance row,Work work,Bound bound){
        if(!"ACTIVE".equals(row.state()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-run-not-active");
        var task=tasks.createTaskQuery().taskId(work.taskId()).processInstanceId(row.engineId()).singleResult();
        if(task==null||!work.activityId().equals(task.getTaskDefinitionKey())||!work.assignee().equals(task.getAssignee())
                ||!bound.publication().definitionId().equals(task.getProcessDefinitionId()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-engine-task-mismatch");
        return task;
    }
    private void finish(Access.Identity actor,String team,Instance row,Bound bound,Work work,Map<String,Object> output,Map<String,Object> evidence,String requiredState){
        activeTask(row,work,bound);
        if(protectedDecision(row.id(),work)){
            if(!evidence.containsKey("ciAttestation") &&
                !Set.of("REWORK","REJECT").contains(Objects.toString(output.get("decision"),"")))
                throw ApiError.invalid("handoff-required");
            if(work.result().containsKey("handoff")){
                evidence=new LinkedHashMap<>(evidence);
                evidence.put("handoff",work.result().get("handoff"));
            }
        }
        Node node=bound.nodes().get(work.activityId());
        if(node==null||!node.outputs().keySet().equals(output.keySet()))throw ApiError.invalid("bpmn-output-contract");
        Map<String,Object> recordedEvidence=EffectJournal.preserve(work.result(),BpmnAgentRetry.preserve(work.result(),evidence));
        Long sequence=jdbc.queryForObject("SELECT coalesce(max(completion_no),0)+1 FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=?",
            Long.class,actor.scope(),team,row.id());
        if(sequence==null)throw conflict();
        var stored=new LinkedHashMap<>(output);
        if(productProfile(actor,team,bound.publication())&&evidence.containsKey("artifactType")){
            artifactJournal.append(actor.scope(),team,row.id(),work,actor.id(),sequence,output,recordedEvidence);
            for(String port:List.of("artifact","artifactRevision","resultRef")){
                if(!(output.get(port) instanceof String text)||!text.startsWith("{"))continue;
                String sha=Workflow.hash(text);
                var ids=jdbc.queryForList("""
                    SELECT id FROM orchestration.bpmn_artifact_revision
                    WHERE scope=? AND team_id=? AND instance_id=? AND sha256=? ORDER BY revision_no DESC LIMIT 1
                    """,UUID.class,actor.scope(),team,row.id(),sha);
                if(!ids.isEmpty())stored.put(port,RevisionObjects.pin(ids.getFirst(),sha));
            }
        }
        Map<String,Object> vars=new HashMap<>();
        node.outputs().forEach((port,variable)->{
            Object value=output.get(port);
            if(!(value instanceof String s)||s.length()>(Set.of("artifact","artifactRevision","resultRef","taskIds").contains(port)?BpmnProductRuntimeSupport.ARTIFACT_LIMIT:24000))throw ApiError.invalid("bpmn-output-contract");
            vars.put(variable,"taskIds".equals(port)&&s.length()>24000&&"kaneo.task.createMany".equals(work.operation())
                ?RevisionObjects.cards(work.taskId(),s):stored.get(port));
        });
        String raw=encode(recordedEvidence.isEmpty()?stored:BpmnProductRuntimeSupport.storedResult(stored,recordedEvidence));
        int changed=jdbc.update("""
            UPDATE orchestration.bpmn_work_order SET state='COMPLETE',assembly=NULL,result_data=CAST(? AS jsonb),actor=?,updated_at=clock_timestamp(),claim_token=NULL,lease_until=NULL,failure_code=NULL,completion_no=?
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state=?
            """,raw,actor.id(),sequence,actor.scope(),team,row.id(),work.taskId(),requiredState);
        if(changed!=1)throw conflict();
        tasks.complete(work.taskId(),vars);
        synchronize(actor,team,row,bound);
        if("artifact.validate".equals(work.operation())&&"FAIL".equals(output.get("verdict"))&&
            RuntimeAdmission.WORKER.equals(actor.id())&&product!=null&&product.automaticDispatch()){
            var all=history(actor,team,row.id());
            for(var wait:all)if("PENDING".equals(wait.state())&&"human.review".equals(wait.operation())&&
                work.inputs().get("artifact").equals(wait.inputs().get("artifact"))){
                var plan=repairPlan(bound,wait,all);
                if(plan!=null)startRepair(actor,team,row,bound,wait,plan);
                break;
            }
        }
        jdbc.update("UPDATE orchestration.bpmn_instance SET updated_at=now() WHERE scope=? AND team_id=? AND id=?",actor.scope(),team,row.id());
    }
    static Node repairNode(Map<String,Node> nodes,Node review){
        if(review==null||!"human.review".equals(review.operationKey()))return null;
        String type=review.settings().get("artifactType");
        String material=review.inputs().get("artifact");
        var matches=nodes.values().stream().filter(n->n.kind()==Kind.AGENT&&"agent.rework".equals(n.operationKey())
            &&n.role().equals(review.role())&&type!=null&&type.equals(n.settings().get("artifactType"))
            &&material!=null&&material.equals(n.inputs().get("previousRevision"))&&material.equals(n.outputs().get("artifact"))
            &&n.inputs().get("feedback")!=null&&n.inputs().get("feedback").equals(review.outputs().get("feedback"))).toList();
        return matches.size()==1?matches.getFirst():null;
    }
    private TechnicalRepair.Plan repairPlan(Bound bound,Work w,List<Work> items){
        var target=repairNode(bound.nodes(),bound.nodes().get(w.activityId()));
        if(target==null||items.stream().anyMatch(x->!x.taskId().equals(w.taskId())&&Set.of("PENDING","CLAIMED","UNKNOWN").contains(x.state())))return null;
        return product.technicalPlan(items,target.settings().get("artifactType"),(String)w.inputs().get("artifact"));
    }
    // Cancel only an unapproved FAIL wait. No synthesized user decision or external card write.
    static void redirectRepair(RuntimeService runtime,Task wait,Node target,String feedback){
        runtime.createChangeActivityStateBuilder().processInstanceId(wait.getProcessInstanceId())
            .moveExecutionToActivityId(wait.getExecutionId(),target.activityId())
            .processVariable(target.inputs().get("feedback"),feedback).changeState();
    }
    private void startRepair(Access.Identity actor,String team,Instance row,Bound bound,Work w,TechnicalRepair.Plan plan){
        var target=repairNode(bound.nodes(),bound.nodes().get(w.activityId()));
        var task=activeTask(row,w,bound);
        String raw=(String)w.inputs().get("artifact");
        if(target==null||!raw.equals(new RevisionObjects(jdbc,mapper,actor.scope(),team,row.id()).resolve((String)tasks.getVariable(task.getId(),target.inputs().get("previousRevision")),new HashMap<>())))throw conflict();
        var model=repository.getBpmnModel(bound.publication().definitionId());
        var element=model.getMainProcess().getFlowElement(target.activityId());
        if(!(element instanceof org.flowable.bpmn.model.FlowNode action)||action.getOutgoingFlows().size()!=1)throw conflict();
        Node check=bound.nodes().get(action.getOutgoingFlows().getFirst().getTargetRef());
        if(check==null||!"artifact.validate".equals(check.operationKey())||
           !target.settings().get("artifactType").equals(check.settings().get("artifactType"))||
           !target.outputs().get("artifact").equals(check.inputs().get("artifact")))throw conflict();
        String audit=encode(Map.of("technicalRepair",plan.hash(),"rules",plan.edits().stream().map(TechnicalRepair.Edit::rule).distinct().toList()));
        if(jdbc.update("""
            UPDATE orchestration.bpmn_work_order SET state='CANCELLED',actor=?,updated_at=now(),result_data=CAST(? AS jsonb)
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING' AND input_sha256=?
            """,actor.id(),audit,actor.scope(),team,row.id(),w.taskId(),w.inputSha256())!=1)throw conflict();
        redirectRepair(runtime,task,target,plan.feedback(mapper,raw,target.role()));
        synchronize(actor,team,row,bound);
    }
    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String artifact){
        return human(actor,team,id,taskId,expectedHash,artifact,"","");
    }
    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String artifact,String decision,String feedback){
        return human(actor,team,id,taskId,expectedHash,artifact,decision,feedback,null);
    }

    @org.springframework.beans.factory.annotation.Value("${sdd.handoff.public-key:}")
    private String handoffKey = "";

    @org.springframework.beans.factory.annotation.Value("${sdd.handoff.required-runs:}")
    private String requiredRuns = "";

    private boolean protectedDecision(UUID run, Work work) {
        return Set.of("human.review","human.decide").contains(work.operation())
            && (work.result().containsKey("handoff") || Arrays.stream(requiredRuns.split(","))
                .map(String::trim).anyMatch(value -> value.equals("*") || run.toString().equalsIgnoreCase(value)));
    }

    /** Use the existing pending work row and team lock. A retry returns the same ticket. */
    public Detail takeOver(Access.Identity actor, String team, UUID id, String task, String input) {
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var row=instance(actor.scope(),team,id);
            var binding=bound(actor.scope(),team,row.publicationId());
            var item=work(actor.scope(),team,id,task);
            checkHumanWork(item,actor.id(),input);
            activeTask(row,item,binding);
            noClaim(actor,team,id);
            if(handoffKey.isBlank())throw ApiError.invalid("handoff-key-missing");
            if(!productProfile(actor,team,binding.publication())
                || !Set.of("human.review","human.decide").contains(item.operation())
                || !(item.inputs().get("artifact") instanceof String))throw conflict();
            var node=binding.nodes().get(item.activityId());
            actor.require("approve:"+node.role());
            if(!item.result().containsKey("handoff")){
                String stage=node.settings().getOrDefault("artifactType","");
                String challenge=HandoffProof.challenge(actor.scope(),team,id,task,input,stage,
                    actor.id(),UUID.randomUUID().toString());
                var ticket=Map.of("challenge",challenge,"stage",stage,"actor",actor.id(),
                    "openedAt",java.time.Instant.now().toString());
                int updated=jdbc.update("""
                    UPDATE orchestration.bpmn_work_order
                       SET result_data=coalesce(result_data,'{}'::jsonb) || CAST(? AS jsonb),
                           updated_at=clock_timestamp()
                     WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?
                       AND state='PENDING' AND input_sha256=?
                    """,encode(Map.of("handoff",ticket)),actor.scope(),team,id,task,input);
                if(updated!=1)throw conflict();
            }
            return detailIn(actor,team,id);
        });
    }

    public record SignedReturn(String base,String head,long issued,String signature) {}

    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,
                        String artifact,String decision,String feedback,SignedReturn proof){
        Input.rejectKeyMaterial(artifact);Input.rejectKeyMaterial(feedback);
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var bound=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
            checkHumanWork(w, actor.id(), expectedHash);
            if(proof!=null){
                if(!"APPROVE".equals(decision)||artifact.isBlank()
                    || !(w.result().get("handoff") instanceof Map<?,?> ticket)
                    || !actor.id().equals(ticket.get("actor"))
                    || !HandoffProof.verify(handoffKey,String.valueOf(ticket.get("challenge")),
                        proof.base(),proof.head(),artifact,proof.issued(),proof.signature(),
                        java.time.Instant.now().getEpochSecond()))throw ApiError.invalid("handoff-invalid-proof");
            }else if(protectedDecision(id,w) && !"REJECT".equals(decision) && !"REWORK".equals(decision)){
                throw ApiError.invalid("handoff-required");
            }else if(protectedDecision(id,w) && !artifact.isBlank() && !artifact.equals(w.inputs().get("artifact"))){
                throw ApiError.invalid("handoff-required");
            }
            if(productProfile(actor,team,bound.publication())){
                noClaim(actor,team,id);
                if("REPAIR".equals(decision)){
                    if(!artifact.isEmpty()||!feedback.isEmpty()||!product.automaticDispatch()||!"human.review".equals(w.operation()))throw conflict();
                    actor.require("approve:"+bound.nodes().get(w.activityId()).role());
                    var plan=repairPlan(bound,w,history(actor,team,id));
                    if(plan==null)throw conflict();
                    startRepair(actor,team,row,bound,w,plan);
                    return detailIn(actor,team,id);
                }
                if("human.decide".equals(w.operation())&&!artifact.isBlank()&&!artifact.equals(w.inputs().get("artifact"))&&
                    !BpmnHumanEdit.supported(bound.nodes().get(w.activityId()),bound.nodes().values()))
                    throw ApiError.invalid("bpmn-human-edit-route-not-supported");
                var ctx=context(actor,team,row,bound,w);
                var targets=feedback.startsWith(StageHandoff.PREFIX)
                    ?BpmnRuntimeRoute.read(repository.getBpmnModel(bound.publication().definitionId()),bound.nodes())
                        .withTargets(ctx.history(),bound.nodes()).handoffTargets().getOrDefault(ctx.node().settings().getOrDefault("artifactType",""),Map.of())
                    :Map.<String,String>of();
                var result=execution(actor,team,id).human(ctx,actor,artifact,decision,feedback,targets);
                var evidence=new LinkedHashMap<String,Object>(result.evidence());
                if(proof!=null)evidence.put("ciAttestation",Map.of("proof",proof,
                    "artifactSha256",HandoffProof.digest(artifact),"keySha256",HandoffProof.digest(handoffKey)));
                finish(actor,team,row,bound,w,result.outputs(),evidence,"PENDING");
            }else{
                actor.require("approve:analyst");
                if(!"human.work".equals(w.operation())||artifact.isBlank()||!decision.isEmpty()||!feedback.isEmpty())throw conflict();
                finish(actor,team,row,bound,w,Map.of("artifact",artifact),Map.of(),"PENDING");
            }
            return detailIn(actor,team,id);
        });
    }
    static void checkHumanWork(Work w,String actor,String expectedHash){
        if(!"HUMAN".equals(w.kind())||!actor.equals(w.assignee()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-task-assignee");
        if(!"PENDING".equals(w.state()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-task-not-pending");
        if(!w.inputSha256().equals(expectedHash))throw new ApiError(HttpStatus.CONFLICT,"bpmn-task-input-changed");
    }
    private void configurationIdle(Access.Identity actor,String team,UUID id,List<Work> pending){
        // UNKNOWN is only editable for a known, completed local rejection. Uncertain writes remain fenced.
        if(pending.stream().noneMatch(RunPassport::rejected)){noClaim(actor,team,id);return;}
        if(pending.size()!=1||!Integer.valueOf(1).equals(jdbc.queryForObject("""
            SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=?
            AND task_id=? AND state='UNKNOWN' AND claim_token IS NULL AND lease_until IS NULL
            """,Integer.class,actor.scope(),team,id,pending.getFirst().taskId())))throw conflict();
        noConsultation(actor,team,id);
    }
    private void noClaim(Access.Identity actor,String team,UUID id){
        Integer count=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND state IN ('CLAIMED','UNKNOWN')",Integer.class,actor.scope(),team,id);
        if(count==null||count>0)throw new ApiError(HttpStatus.CONFLICT,"bpmn-unresolved-work");
        noConsultation(actor,team,id);
    }
    private void noConsultation(Access.Identity actor,String team,UUID id){
        Integer consultations=jdbc.queryForObject("""
            SELECT count(*)::int FROM orchestration.bpmn_consultation
            WHERE scope=? AND team_id=? AND instance_id=? AND state='CLAIMED' AND created_at>=now()-interval '5 minutes'
            """,Integer.class,actor.scope(),team,id);
        if(consultations==null||consultations>0)throw new ApiError(HttpStatus.CONFLICT,"consultation-busy");
    }
    private BpmnProductService.Context context(Access.Identity actor,String team,Instance row,Bound bound,Work w){
        Node node=bound.nodes().get(w.activityId());if(node==null)throw conflict();
        String legacy=migrationHistory(actor,team,row.id()).stream().filter(m->m.targetPublicationId().equals(row.publicationId()))
            .map(Migration::legacyReviewTaskId).findFirst().orElse("");
        return new BpmnProductService.Context(row.id(),BpmnProductRuntimeSupport.operationId(row.id(),w.taskId()),team,row.storyId(),row.creator(),node,w.inputs(),history(actor,team,row.id()),legacy);
    }
    /** Operator dispatch is retained for diagnostics and explicitly manual product profiles. */
    public Detail dispatch(Access.Identity actor,String team,UUID id,String taskId,String expectedHash){
        actor.require("process:edit");
        return dispatchInternal(actor,team,id,taskId,expectedHash,false);
    }
    private Detail dispatchInternal(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean automatic){
        var claim=scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var bound=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
            boolean productMode=productProfile(actor,team,bound.publication());
            if(automatic&&(!productMode||!product.automaticDispatch())||!automatic&&productMode&&product.automaticDispatch())throw conflict();
            if(!Set.of("SERVICE","AGENT").contains(w.kind())||!RuntimeAdmission.WORKER.equals(w.assignee())
                    ||(!productMode&&!"kaneo.story.read".equals(w.operation()))
                    ||!"PENDING".equals(w.state())||!w.inputSha256().equals(expectedHash))throw conflict();
            if(productMode)noClaim(actor,team,id);
            activeTask(row,w,bound);
            UUID token=UUID.randomUUID();
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='CLAIMED',actor=?,updated_at=now(),
                claim_token=?,lease_until=now()+interval '30 minutes',attempt_count=attempt_count+1,failure_code=NULL
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING' AND next_attempt_at<=now()
                """,actor.id(),token,actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();
            return new Claim(context(actor,team,row,bound,w),token,w.attempts()+1,w.operation(),productMode);
        });
        try{
            var input=claim.context();
            var result=claim.productMode()?execution(actor,team,id,taskId,claim.token()).dispatch(input):new BpmnProductService.Result(kaneo.execute(team,input.story(),input.input()),Map.of(),false);
            if(RecoveryPolicy.of(claim.operation())==RecoveryPolicy.GENERATE&&!result.waiting())
                saveAnswer(actor,team,id,taskId,claim,expectedHash,result);
            return scoped(actor,team,()->{
                lockTeam(actor,team);var row=instance(actor.scope(),team,id);var bound=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
                if(!ownsClaim(actor,team,id,taskId,claim.token())||!w.inputSha256().equals(expectedHash))throw conflict();
                if(result.waiting()){
                    if(!"git.pr.await".equals(w.operation())||!result.outputs().isEmpty())throw conflict();
                    int changed=jdbc.update("""
                        UPDATE orchestration.bpmn_work_order SET state='PENDING',result_data=CAST(? AS jsonb),
                        updated_at=now(),claim_token=NULL,lease_until=NULL,attempt_count=0,next_attempt_at=now()+interval '15 seconds'
                        WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=?
                        """,encode(BpmnProductRuntimeSupport.storedResult(Map.of(),result.evidence())),actor.scope(),team,id,taskId,claim.token());
                    if(changed!=1)throw conflict();
                }else finish(actor,team,row,bound,w,result.outputs(),result.evidence(),"CLAIMED");
                return detailIn(actor,team,id);
            });
        }catch(RunPassport.BudgetPause pause){
            return scoped(actor,team,()->{
                lockTeam(actor,team);
                int changed=jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET state='PENDING',updated_at=now(),claim_token=NULL,lease_until=NULL,
                    attempt_count=attempt_count-1,failure_code=?,next_attempt_at='infinity'
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=?
                    """,pause.code,actor.scope(),team,id,taskId,claim.token());
                if(changed!=1)throw conflict();
                return detailIn(actor,team,id);
            });
        }catch(RuntimeException failure){
            // Only completed local rejections or explicitly read-only operations may be replayed.
            boolean retry;
            String code,audit;
            if(failure instanceof ModelResponseProcessor.Rejected rejected){
                var current=claim.context().history().stream().filter(w->taskId.equals(w.taskId())).findFirst().orElseThrow();
                retry=BpmnAgentRetry.correct(current,BpmnAgentRetry.Policy.read(claim.context().node().settings()),rejected);
                code=BpmnDispatchPolicy.failureCode(rejected.error);
                audit=encode(BpmnAgentRetry.rejection(current.result(),claim.attempt(),code,expectedHash,rejected.diagnostic,retry));
            }else{
                retry=BpmnDispatchPolicy.readOnly(claim.operation())&&BpmnDispatchPolicy.retry(claim.operation(),claim.attempt(),failure);
                code=validationFailure(claim,failure);
                audit=null;
            }
            scoped(actor,team,()->{
                lockTeam(actor,team);
                jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET state=?,updated_at=now(),claim_token=NULL,lease_until=NULL,
                    assembly=CASE WHEN ? AND COALESCE(assembly->>'protocol','')<>'objects-1' THEN NULL ELSE assembly END,failure_code=?,result_data=COALESCE(CAST(? AS jsonb),result_data),next_attempt_at=now()+make_interval(secs=>?)
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=?
                    """,retry?"PENDING":"UNKNOWN",failure instanceof ModelResponseProcessor.Rejected,code,audit,BpmnDispatchPolicy.delaySeconds(claim.attempt()),
                    actor.scope(),team,id,taskId,claim.token());return null;
            });
            throw ApiError.unavailable(retry?"bpmn-retry-scheduled":"bpmn-operation-unknown");
        }
    }
    private String validationFailure(Claim claim,RuntimeException failure){
        if(failure instanceof org.springframework.dao.DataAccessException||failure instanceof org.springframework.transaction.TransactionException)
            return "artifact.validate".equals(claim.operation())?"bpmn-validation-storage":"bpmn-operation-storage";
        return BpmnDispatchPolicy.failureCode(failure);
    }
    private boolean ownsClaim(Access.Identity actor,String team,UUID id,String task,UUID token){
        Integer count=jdbc.queryForObject("""
            SELECT count(*)::int FROM orchestration.bpmn_work_order
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=? AND lease_until>now()
            """,Integer.class,actor.scope(),team,id,task,token);
        return Integer.valueOf(1).equals(count);
    }
    /** Internal worker entry, never exposed as a caller-selectable HTTP identity. */
    void dispatchTick(){
        if(product==null)return;
        var actor=new Access.Identity(RuntimeAdmission.WORKER,product.scope(),Set.of());
        String team=product.team();
        scoped(actor,team,()->{
            lockTeam(actor,team);
            // Old claims without a lease are unknown; only leased read-only operations can be retried.
            jdbc.update("""
                UPDATE orchestration.bpmn_work_order w SET state=CASE WHEN w.lease_until IS NOT NULL
                  AND w.operation IN ('kaneo.story.read','git.pr.await') AND w.attempt_count<? THEN 'PENDING' ELSE 'UNKNOWN' END,
                  failure_code='bpmn-claim-expired',claim_token=NULL,lease_until=NULL,next_attempt_at=now(),updated_at=now()
                FROM orchestration.bpmn_instance i,orchestration.bpmn_publication p
                WHERE w.scope=? AND w.team_id=? AND w.state='CLAIMED' AND (w.lease_until IS NULL OR w.lease_until<=now())
                  AND i.scope=w.scope AND i.team_id=w.team_id AND i.id=w.instance_id AND i.state='ACTIVE'
                  AND p.scope=i.scope AND p.team_id=i.team_id AND p.id=i.publication_id AND p.profile=ANY(string_to_array(?,','))
                """,BpmnDispatchPolicy.MAX_ATTEMPTS,actor.scope(),team,product.dispatchProfiles());return null;
        });
        if(!product.automaticDispatch())return;
        var ready=scoped(actor,team,()->jdbc.query("""
            SELECT w.instance_id,w.task_id,w.input_sha256,
                   s.document::jsonb#>>'{settings,github,repository}',s.document::jsonb#>>'{settings,kaneo,projectId}',
                   CASE WHEN w.executor_kind='AGENT' THEN 'model'
                        WHEN w.operation IN ('artifact.validate','sandbox.test') THEN 'sandbox' ELSE 'service' END
            FROM orchestration.bpmn_work_order w
            LEFT JOIN orchestration.bpmn_project_snapshot s ON (s.scope,s.team_id,s.instance_id)=(w.scope,w.team_id,w.instance_id)
            JOIN orchestration.bpmn_instance i ON i.scope=w.scope AND i.team_id=w.team_id AND i.id=w.instance_id
            JOIN orchestration.bpmn_publication p ON p.scope=i.scope AND p.team_id=i.team_id AND p.id=i.publication_id
            WHERE w.scope=? AND w.team_id=? AND i.state='ACTIVE' AND p.profile=ANY(string_to_array(?,','))
              AND w.state='PENDING' AND w.executor_kind IN ('SERVICE','AGENT') AND w.next_attempt_at<=now()
              AND NOT EXISTS (SELECT 1 FROM orchestration.bpmn_work_order b WHERE b.scope=w.scope AND b.team_id=w.team_id
                AND b.instance_id=w.instance_id AND b.state IN ('CLAIMED','UNKNOWN'))
            ORDER BY w.next_attempt_at,w.created_at,w.task_id LIMIT 64
            """,(rs,n)->new Ready(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6)),actor.scope(),team,product.dispatchProfiles()));
        var batch=independent(ready);
        if(batch.isEmpty())return;
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(batch.size())){
            var futures=batch.stream().map(r->java.util.concurrent.CompletableFuture.runAsync(()->{
                try{dispatchInternal(actor,team,r.run(),r.task(),r.inputHash(),true);}
                catch(ApiError expected){/* dispatchInternal persisted the failure. */}
            },pool)).toList();
            java.util.concurrent.CompletableFuture.allOf(futures.toArray(java.util.concurrent.CompletableFuture[]::new)).join();
        }
    }
    enum Repair { READ, VALIDATE, CARDS, RESTORE, RESUME, TEST }

    List<Map<String,Object>> attempts(Access.Identity actor,String team,UUID id,String task,int offset){
        actor.require("process:edit");
        if(offset<0)throw conflict();
        return scoped(actor,team,()->jdbc.query("""
            SELECT event::text FROM orchestration.bpmn_work_order w,
              LATERAL jsonb_array_elements(w.attempt_log) WITH ORDINALITY AS e(event,n)
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?
            ORDER BY n LIMIT 51 OFFSET ?
            """,(rs,n)->decode(rs.getString(1)),actor.scope(),team,id,task,offset));
    }
    private String checkpoint(Access.Identity actor,String team,UUID id,String task){
        return jdbc.queryForObject("""
            SELECT recovery_checkpoint::text FROM orchestration.bpmn_work_order
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?
            """,String.class,actor.scope(),team,id,task);
    }
    private void saveAnswer(Access.Identity actor,String team,UUID id,String task,Claim claim,String hash,BpmnProductService.Result result){
        String body=encode(result);
        var envelope=encode(Map.of("operation",claim.context().operation().toString(),"input",hash,
            "payload",body,"sha256",Workflow.hash(body)));
        scoped(actor,team,()->{
            if(jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET recovery_checkpoint=CAST(? AS jsonb)
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND input_sha256=? AND state='CLAIMED'
                AND claim_token=? AND lease_until>now() AND recovery_checkpoint IS NULL
                """,envelope,actor.scope(),team,id,task,hash,claim.token())!=1)throw conflict();
            return null;
        });
    }
    private BpmnProductService.Result restoreAnswer(Access.Identity actor,String team,UUID id,String task,Claim claim,String hash){
        var saved=decode(scoped(actor,team,()->checkpoint(actor,team,id,task)));
        if(!hash.equals(saved.get("input"))||!claim.context().operation().toString().equals(saved.get("operation"))
            ||!(saved.get("payload") instanceof String payload)||!Workflow.hash(payload).equals(saved.get("sha256")))throw conflict();
        return mapper.convertValue(decode(payload),BpmnProductService.Result.class);
    }
    public Detail reconcile(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean publishDocument){
        return recoverService(actor,team,id,taskId,expectedHash,publishDocument,Repair.READ,-1);
    }
    Detail recoverService(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean publishDocument,Repair mode,int expectedAttempt){
        actor.require("process:edit");
        var claim=scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
            if(!productProfile(actor,team,b.publication())||!"UNKNOWN".equals(w.state())||!w.inputSha256().equals(expectedHash)||"HUMAN".equals(w.kind()))throw conflict();
            boolean saved=checkpoint(actor,team,id,taskId)!=null;
            if(!RecoveryPolicy.view(w,saved,"").actions().contains(mode))throw conflict();
            if(mode!=Repair.READ){
                if(w.attempts()!=expectedAttempt)throw conflict();
                noConsultation(actor,team,id);
                if(!Integer.valueOf(0).equals(jdbc.queryForObject("""
                    SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=?
                    AND task_id<>? AND state IN ('CLAIMED','UNKNOWN')
                    """,Integer.class,actor.scope(),team,id,taskId)))throw conflict();
            }
            if(mode==Repair.READ&&Set.of("kaneo.task.publish","kaneo.task.completePr").contains(w.operation())!=publishDocument)
                throw ApiError.invalid("bpmn-document-confirm");
            activeTask(row,w,b);
            UUID token=UUID.randomUUID();
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='CLAIMED',actor=?,updated_at=now(),claim_token=?,
                  lease_until=now()+interval '30 minutes',attempt_count=attempt_count+1
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='UNKNOWN'
                """,actor.id(),token,actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();
            var ctx=context(actor,team,row,b,w);
            if(Set.of("artifact.validate","kaneo.task.create","kaneo.task.createMany").contains(w.operation())){
                var old=EffectJournal.event(ctx.operation(),"BEFORE_"+mode,Objects.toString(w.failureCode(),"unknown"),actor.id());
                appendEffects(jdbc,actor,team,id,taskId,token,encode(List.of(old)));
            }
            return new Claim(ctx,token,w.attempts()+1,w.operation(),true);
        });
        try{
            var service=execution(actor,team,id,taskId,claim.token());
            var result=switch(mode){
                case READ -> service.reconcile(claim.context());
                case VALIDATE -> service.revalidate(claim.context());
                case CARDS -> service.resumeCards(claim.context());
                case RESTORE -> restoreAnswer(actor,team,id,taskId,claim,expectedHash);
                case RESUME,TEST -> service.resume(claim.context());
            };
            return scoped(actor,team,()->{
                lockTeam(actor,team);var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
                if(!ownsClaim(actor,team,id,taskId,claim.token())||!expectedHash.equals(w.inputSha256()))throw conflict();
                if(result.waiting()){
                    if(!"git.pr.await".equals(w.operation()))throw conflict();
                    jdbc.update("""
                        UPDATE orchestration.bpmn_work_order SET state='PENDING',claim_token=NULL,lease_until=NULL,
                        attempt_count=0,failure_code=NULL,updated_at=now(),next_attempt_at=now()+interval '15 seconds'
                        WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND claim_token=?
                        """,actor.scope(),team,id,taskId,claim.token());
                    return detailIn(actor,team,id);
                }
                finish(actor,team,row,b,w,result.outputs(),result.evidence(),"CLAIMED");return detailIn(actor,team,id);
            });
        }catch(RuntimeException failure){
            scoped(actor,team,()->{lockTeam(actor,team);jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='UNKNOWN',claim_token=NULL,lease_until=NULL,updated_at=now(),failure_code=?
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=?
                """,validationFailure(claim,failure),actor.scope(),team,id,taskId,claim.token());return null;});
            throw ApiError.unavailable("bpmn-reconciliation-unconfirmed");
        }
    }
    /** Explicit retry of text inference only. Existing Kaneo/GitHub work is never replayed. */
    public Detail retryAgent(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String reason){
        return retryAgent(actor,team,id,taskId,expectedHash,reason,false);
    }
    Detail retryAgent(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String reason,boolean rebuild){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
            if(checkpoint(actor,team,id,taskId)!=null)throw conflict();
            var policy=BpmnAgentRetry.Policy.read(b.nodes().get(w.activityId()).settings());
            if(!productProfile(actor,team,b.publication())||!product.automaticDispatch()||!expectedHash.equals(w.inputSha256())||
                !(rebuild?BpmnAgentRetry.canRebuild(w,policy):BpmnAgentRetry.allowed(w,policy)))throw conflict();
            activeTask(row,w,b);
            Integer others=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND task_id<>? AND state IN ('CLAIMED','UNKNOWN')",Integer.class,actor.scope(),team,id,taskId);
            if(!Integer.valueOf(0).equals(others))throw conflict();
            String audit=encode(rebuild?BpmnAgentRetry.rebuild(w,policy,actor.id()):BpmnAgentRetry.record(w,actor.id(),reason,policy));
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='PENDING',actor=?,updated_at=now(),
                    result_data=CAST(? AS jsonb),next_attempt_at=now(),failure_code=NULL
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='UNKNOWN' AND claim_token IS NULL
                """,actor.id(),audit,actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();return detailIn(actor,team,id);
        });
    }
    /** Expired claims are fenced; no external write is reissued by this endpoint. */
    public Detail recover(Access.Identity actor,String team,UUID id,String taskId){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());
            var w=work(actor.scope(),team,id,taskId);activeTask(row,w,b);
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='UNKNOWN',actor=?,updated_at=now(),
                  claim_token=NULL,lease_until=NULL,failure_code='bpmn-claim-expired'
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                  AND (lease_until<=now() OR (lease_until IS NULL AND updated_at<now()-interval '30 minutes'))
                """,actor.id(),actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();return detailIn(actor,team,id);
        });
    }
    private List<Consultation> consultationRows(Access.Identity actor,String team,UUID run,String task,String hash){
        return jdbc.query("""
            SELECT id,role,question,state,answer,artifact_sha256,evidence::text,created_at
            FROM orchestration.bpmn_consultation
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND actor=? AND input_sha256=?
            ORDER BY created_at,id
            """,(rs,n)->new Consultation(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),
            rs.getString(5),rs.getString(6),decode(rs.getString(7)),rs.getTimestamp(8).toInstant().toString()),
            actor.scope(),team,run,task,actor.id(),hash);
    }
    private BpmnProductService.Context consultationContext(Access.Identity actor,String team,UUID id,String task,String hash){
        var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,task);
        Node n=b.nodes().get(w.activityId());
        if(!productProfile(actor,team,b.publication())||n==null||n.kind()!=Kind.HUMAN||!Set.of("human.review","human.decide").contains(n.operationKey())||
            (BpmnCollectiveReview.policyOf(n).isBlank()?
                !b.nodes().values().stream().anyMatch(x->"agent.review".equals(x.operationKey()))||!"requirements".equals(n.settings().get("artifactType"))||!Set.of("analyst","architect","qa").contains(n.role()):
                !BpmnProductOperations.artifactType(n.settings().get("artifactType")))||
            !actor.id().equals(w.assignee())||!actor.id().equals(product.assignments().get(n.role()))||
            !"PENDING".equals(w.state())||!w.inputSha256().equals(hash))throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        actor.require("approve:"+n.role());activeTask(row,w,b);
        return context(actor,team,row,b,w);
    }
    public List<Consultation> consultations(Access.Identity actor,String team,UUID id,String task,String hash){
        return scoped(actor,team,()->{
            consultationContext(actor,team,id,task,hash);
            return consultationRows(actor,team,id,task,hash);
        });
    }
    /** Persist the claim before model invocation. No DB lock is held during the model request.
     * Consultation never writes BPMN variables, decisions, or engineering artifacts. */
    public Consultation consult(Access.Identity actor,String team,UUID id,String task,String hash,UUID requestId,String question){
        return consult(actor,team,id,task,hash,requestId,question,"",false);
    }
    public Consultation consult(Access.Identity actor,String team,UUID id,String task,String hash,UUID requestId,String question,String targetRole,boolean teamDiscussion){
        if(question==null||question.isBlank()||question.length()>6000)throw ApiError.invalid("bpmn-consultation-question");
        Input.rejectKeyMaterial(question);
        var call=scoped(actor,team,()->{
            lockTeam(actor,team);
            var ctx=consultationContext(actor,team,id,task,hash);
            String recipient=BpmnTeamDiscussion.recipient(ctx.node(),targetRole,teamDiscussion);
            var rows=consultationRows(actor,team,id,task,hash);
            var existing=rows.stream().filter(r->r.id().equals(requestId)).findFirst();
            if(existing.isPresent()){
                if(!existing.get().question().equals(question)||!existing.get().role().equals(recipient))throw conflict();
                return new ConsultationCall(ctx,existing.get(),List.of());
            }
            jdbc.update("""
                UPDATE orchestration.bpmn_consultation SET state='UNKNOWN',updated_at=now(),
                    evidence=jsonb_build_object('failureCode','consultation-claim-expired')
                WHERE scope=? AND team_id=? AND instance_id=? AND state='CLAIMED' AND created_at<now()-interval '5 minutes'
                """,actor.scope(),team,id);
            noClaim(actor,team,id);
            if(rows.size()>=12)throw ApiError.invalid("consultation-history-limit");
            int inserted=jdbc.update("""
                INSERT INTO orchestration.bpmn_consultation(scope,team_id,instance_id,task_id,id,actor,role,input_sha256,artifact_sha256,question,state)
                VALUES(?,?,?,?,?,?,?,?,?,?,'CLAIMED') ON CONFLICT DO NOTHING
                """,actor.scope(),team,id,task,requestId,actor.id(),recipient,hash,Workflow.hash((String)ctx.input().get("artifact")),question);
            if(inserted!=1)throw conflict();
            var messages=BpmnTeamDiscussion.context(rows,question,recipient,teamDiscussion,BpmnTeamDiscussion.roles(ctx.node()));
            return new ConsultationCall(ctx,null,messages);
        });
        if(call.existing()!=null)return call.existing();
        try{
            String recipient=BpmnTeamDiscussion.recipient(call.context().node(),targetRole,teamDiscussion);
            var answer=execution(actor,team,id).consult(call.context(),actor,question,call.conversation(),recipient,teamDiscussion);
            Map<String,Object> meta=Map.of("modelRevision",answer.modelRevision(),"modelSha256",answer.modelSha256(),
                "roleSha256",answer.roleSha256(),"contextId",answer.contextId().toString(),"responseSha256",answer.sha256(),"inference",answer.inference(),
                "mode",teamDiscussion?"TEAM_DISCUSSION":"CONSULTATION","inputConsultationIds",call.conversation().stream().map(r->r.get("id")).filter(Objects::nonNull).toList());
            return scoped(actor,team,()->{
                lockTeam(actor,team);
                int changed=jdbc.update("""
                    UPDATE orchestration.bpmn_consultation SET state='COMPLETE',answer=?,evidence=CAST(? AS jsonb),updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND id=? AND actor=? AND state='CLAIMED'
                    """,answer.content(),encode(meta),actor.scope(),team,id,task,requestId,actor.id());
                if(changed!=1)throw conflict();
                return consultationRows(actor,team,id,task,hash).stream().filter(r->r.id().equals(requestId)).findFirst().orElseThrow(BpmnProcessRuntime::missing);
            });
        }catch(RuntimeException failure){
            String code=BpmnDispatchPolicy.failureCode(failure);
            return scoped(actor,team,()->{
                lockTeam(actor,team);
                jdbc.update("""
                    UPDATE orchestration.bpmn_consultation SET state='UNKNOWN',evidence=CAST(? AS jsonb),updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND id=? AND actor=? AND state='CLAIMED'
                    """,encode(Map.of("failureCode",code)),actor.scope(),team,id,task,requestId,actor.id());
                return consultationRows(actor,team,id,task,hash).stream().filter(r->r.id().equals(requestId)).findFirst().orElseThrow(BpmnProcessRuntime::missing);
            });
        }
    }
    /** Convert the owner's actual synthesis into a real rework decision, with immutable provenance.
     * No model call or external write is performed in this transaction. Flowable schedules the existing rework route. */
    public Detail applyDiscussion(Access.Identity actor,String team,UUID id,String task,String hash,UUID ownerAnswer){
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var ctx=consultationContext(actor,team,id,task,hash);
            noClaim(actor,team,id);
            String material=(String)ctx.input().get("artifact");
            var round=BpmnTeamDiscussion.completedRound(consultationRows(actor,team,id,task,hash),
                BpmnTeamDiscussion.roles(ctx.node()),ownerAnswer,Workflow.hash(material));
            var synthesis=round.getLast();
            String feedback="Учти итог реального командного обсуждения по текущей редакции. Вопрос: "+synthesis.question()+
                "\nСинтез ответственного "+synthesis.role()+":\n"+synthesis.answer()+
                "\nНе меняй защищённый человеческий текст и не принимай неподтверждённые решения за человека.";
            if(feedback.length()>24000)throw ApiError.invalid("bpmn-discussion-feedback-limit");
            Input.rejectKeyMaterial(feedback);
            var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,task);
            var result=execution(actor,team,id).human(ctx,actor,"","REWORK",feedback);
            var meta=new LinkedHashMap<>(result.evidence());
            meta.put("discussionTurnIds",round.stream().map(r->r.id().toString()).toList());
            meta.put("discussionAnswerSha256",Workflow.hash(synthesis.answer()));
            meta.put("discussionArtifactSha256",Workflow.hash(material));
            finish(actor,team,row,b,w,result.outputs(),meta,"PENDING");
            return detailIn(actor,team,id);
        });
    }
    private List<Migration> migrationHistory(Access.Identity actor,String team,UUID id){
        return jdbc.query("""
            SELECT id,source_publication_id,target_publication_id,old_task_id,new_task_id,legacy_review_task_id,
              validation_task_id,artifact_sha256,actor,reason,created_at
            FROM orchestration.bpmn_instance_migration WHERE scope=? AND team_id=? AND instance_id=? ORDER BY created_at
            """,(rs,n)->new Migration(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getString(10),
                rs.getTimestamp(11).toInstant().toString()),actor.scope(),team,id);
    }
    private Map<String,String> exactV2Members(){
        var pack=templates.packageFor("SDD_Pilot_Overview");
        if(pack.size()!=18||pack.stream().anyMatch(t->t.revision()!=2))
            throw BpmnMigrationCheckpoint.blocked("library-not-v2");
        Map<String,String> members=new TreeMap<>();
        for(var t:pack)members.put(t.id(),Workflow.hash(templates.xml(t.id())));
        return Collections.unmodifiableMap(members);
    }
    private int migrationVersion(Bound source){
        if(source.nodes().values().stream().anyMatch(n->"stage.register".equals(n.operationKey())))throw BpmnMigrationCheckpoint.blocked("already-v5");
        if(source.nodes().values().stream().anyMatch(n->"collective.review".equals(n.operationKey())))return 5;
        if(source.nodes().values().stream().anyMatch(n->"agent.review".equals(n.operationKey())))return 4;
        return source.nodes().values().stream().anyMatch(n->"approval.plan".equals(n.operationKey()))?3:2;
    }
    private String migrationRoot(int version){
        return switch(version){case 2->"SDD_Pilot_Overview";case 3->"SDD_Pilot_Team_Overview";case 4->"SDD_Pilot_Collective_Overview";case 5->"SDD_Pilot_Decisions_Overview";default->throw BpmnMigrationCheckpoint.blocked("target-version");};
    }
    private Map<String,String> migrationMembers(int version){
        if(version==2)return exactV2Members();if(version==3)return exactV3Members();
        var pack=templates.packageFor(migrationRoot(version));
        if(pack.size()!=18||pack.stream().anyMatch(t->t.revision()!=version))throw BpmnMigrationCheckpoint.blocked("library-not-v"+version);
        Map<String,String> members=new TreeMap<>();
        for(var t:pack)members.put(t.id(),Workflow.hash(templates.xml(t.id())));
        return Collections.unmodifiableMap(members);
    }
    private Map<String,String> exactV3Members(){
        var pack=templates.packageFor("SDD_Pilot_Team_Overview");
        if(pack.size()!=18)throw BpmnMigrationCheckpoint.blocked("library-not-v3");
        Map<String,String> members=new TreeMap<>();
        for(var t:pack)members.put(t.id(),Workflow.hash(templates.xml(t.id())));
        return Collections.unmodifiableMap(members);
    }
    private Map<String,String> memberHashes(Publication publication){
        Map<String,String> out=new TreeMap<>();
        for(var member:publication.sourceMembers())if(out.putIfAbsent(member.key(),member.sha256())!=null)
            throw BpmnMigrationCheckpoint.blocked("package-members");
        if(!publication.sourceMembers().stream().anyMatch(m->m.draftId().equals(publication.draftId())&&Set.of("SDD_Pilot_Overview","SDD_Pilot_Team_Overview","SDD_Pilot_Collective_Overview","SDD_Pilot_Decisions_Overview").contains(m.key())))
            throw BpmnMigrationCheckpoint.blocked("package-root");
        return out;
    }
    private void verifyDeployed(Publication pub){
        try(var in=repository.getProcessModel(pub.definitionId())){
            if(in==null)throw BpmnMigrationCheckpoint.blocked("definition-missing");
            byte[] raw=in.readNBytes(2_000_001);
            if(raw.length>2_000_000||!Workflow.hash(new String(raw,java.nio.charset.StandardCharsets.UTF_8)).equals(pub.compiledSha256()))
                throw BpmnMigrationCheckpoint.blocked("definition-hash");
        }catch(java.io.IOException ex){throw BpmnMigrationCheckpoint.blocked("definition-read");}
    }
    private BpmnMigrationCheckpoint.Proof sourceProof(Access.Identity actor,String team,Instance row,Bound source,List<Work> history){
        noClaim(actor,team,row.id());
        int version=migrationVersion(source);boolean upgrade=version>2;
        var migrations=migrationHistory(actor,team,row.id());
        if(!"ACTIVE".equals(row.state())||!productProfile(actor,team,source.publication())||
            migrations.size()>version-2)throw BpmnMigrationCheckpoint.blocked("source-not-admitted");
        if(upgrade){
            if(!memberHashes(source.publication()).equals(migrationMembers(version-1)))throw BpmnMigrationCheckpoint.blocked("source-not-exact");
        }else if(!memberHashes(source.publication()).keySet().equals(exactV2Members().keySet())||
            source.nodes().values().stream().anyMatch(n->"approval.plan".equals(n.operationKey())))
            throw BpmnMigrationCheckpoint.blocked("source-not-v1");
        verifyDeployed(source.publication());
        var live=runtime.createProcessInstanceQuery().processInstanceId(row.engineId()).singleResult();
        var current=tasks.createTaskQuery().processInstanceId(row.engineId()).list();
        if(live==null||!source.publication().definitionId().equals(live.getProcessDefinitionId())||
            !row.id().toString().equals(live.getBusinessKey())||current.size()!=1)
            throw BpmnMigrationCheckpoint.blocked("engine-state");
        var proof=version==5?BpmnTeamMigration.decisionWait(mapper,source.nodes(),history,runtime.getVariables(row.engineId()),product.assignments()):upgrade?BpmnTeamMigration.check(mapper,source.nodes(),history,runtime.getVariables(row.engineId()),product.assignments(),
            migrations.isEmpty()?"":migrations.getFirst().legacyReviewTaskId()):
            BpmnMigrationCheckpoint.check(mapper,source.nodes(),history,runtime.getVariables(row.engineId()),product.assignments().get("analyst"));
        activeTask(row,proof.pending(),source);
        Node pendingNode=source.nodes().get(proof.pending().activityId());
        if(!Objects.equals(product.assignments().get(pendingNode.role()),proof.pending().assignee()))
            throw BpmnMigrationCheckpoint.blocked("engine-binding");
        if(!current.getFirst().getId().equals(proof.pending().taskId())||
            !row.storyId().equals(proof.variables().get(DraftProcessCompiler.variable("storyId")))||
            !team.equals(proof.variables().get(DraftProcessCompiler.variable("team"))))
            throw BpmnMigrationCheckpoint.blocked("engine-binding");
        return proof;
    }
    private String migrationAssignee(MigrationCheck check){
        return check.destination().kind()==Kind.HUMAN?check.proof().pending().assignee():RuntimeAdmission.WORKER;
    }
    private ProcessInstanceMigrationBuilder migrationBuilder(MigrationCheck check){
        return migrations.createProcessInstanceMigrationBuilder().migrateToProcessDefinition(check.target().publication().definitionId())
            .addActivityMigrationMapping(ActivityMigrationMapping.createMappingFor(check.proof().pending().activityId(),check.destination().activityId())
                .withNewAssignee(migrationAssignee(check)));
    }
    private MigrationCheck migrationCheck(Access.Identity actor,String team,UUID id,UUID targetId){
        var row=instance(actor.scope(),team,id);
        var source=bound(actor.scope(),team,row.publicationId());var target=bound(actor.scope(),team,targetId);
        var history=history(actor,team,id);
        var proof=sourceProof(actor,team,row,source,history);
        int version=migrationVersion(source);boolean upgrade=version>2;
        if(source.publication().id().equals(targetId)||!productProfile(actor,team,target.publication())||
            !source.publication().profile().equals(target.publication().profile())||
            !memberHashes(target.publication()).equals(migrationMembers(version)))
            throw BpmnMigrationCheckpoint.blocked("target-not-exact-v2");
        verifyDeployed(target.publication());
        Node destination=version==5?BpmnTeamMigration.decisionTarget(source.nodes(),target.nodes(),proof):version==4?BpmnTeamMigration.collectiveTarget(source.nodes(),target.nodes(),proof):upgrade?BpmnTeamMigration.target(source.nodes(),target.nodes(),proof):BpmnMigrationCheckpoint.target(source.nodes(),target.nodes(),history,proof);
        var evidence=new BpmnProductEvidence(mapper);
        String material=(String)proof.pending().inputs().get("artifact");
        BpmnReviewPlan.Plan plan=null;
        if(!upgrade){
            plan=new BpmnReviewPlan(mapper,evidence).plan(history,"requirements",material,
                BpmnReviewPlan.scopes(destination.settings().get("roleScopes"),"requirements"),proof.review().taskId());
            if(Set.of("ANALYST","COMPLETE").contains(plan.nextRole())||plan.roles().stream().noneMatch(r->"analyst".equals(r.role())&&
                "APPROVED".equals(r.state())&&history.stream().anyMatch(w->w.taskId().equals(r.sourceTaskId())&&
                    ("human.review".equals(w.operation())||"human.decide".equals(w.operation())))))
                throw BpmnMigrationCheckpoint.blocked("legacy-review-not-reusable");
        }
        int completed=(int)history.stream().filter(w->"COMPLETE".equals(w.state())).count();
        String token=Workflow.hash(encode(List.of(row.id(),row.engineId(),source.publication().id(),source.publication().compiledSha256(),
            targetId,target.publication().compiledSha256(),destination.activityId(),proof.variables(),history,upgrade?"TEAM_REVIEW_V"+version:plan)));
        var preview=new MigrationPreview(source.publication().id(),targetId,proof.pending().activityId(),destination.activityId(),
            proof.pending().taskId(),proof.review().taskId(),proof.validation().taskId(),proof.artifactSha256(),proof.kaneoTaskId(),
            completed,version==5?destination.role().toUpperCase(Locale.ROOT):upgrade?"AGENT_"+destination.role().toUpperCase(Locale.ROOT):plan.nextRole(),upgrade?"":plan.initiator(),token);
        var check=new MigrationCheck(row,source,target,proof,destination,history,preview);
        if(!migrationBuilder(check).validateMigration(row.engineId()).isMigrationValid())
            throw BpmnMigrationCheckpoint.blocked("flowable-validation");
        return check;
    }
    /** Explicitly prepare a separate exact library publication. Does not advance or mutate the active instance. */
    public MigrationPreview prepareMigration(Access.Identity actor,String team,UUID id){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var row=instance(actor.scope(),team,id);var source=bound(actor.scope(),team,row.publicationId());
            sourceProof(actor,team,row,source,history(actor,team,id));
            int version=migrationVersion(source);
            Map<String,String> expected=migrationMembers(version);
            String libraryHash=Workflow.hash(encode(expected));
            UUID target=UUID.nameUUIDFromBytes((row.publicationId()+"|migration-v"+version+"|"+libraryHash).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var existing=jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? AND id=?",
                (rs,n)->pub(rs),actor.scope(),team,target);
            if(existing.isEmpty()){
                UUID group=UUID.nameUUIDFromBytes((target+"|draft").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var draft=drafts.clonePackage(actor,team,group,migrationRoot(version),version);
                var snapshot=drafts.packageSnapshot(actor,team,group);
                Map<String,String> hashes=new TreeMap<>();
                Map<UUID,Integer> versions=new LinkedHashMap<>();
                for(var d:snapshot){
                    if(d.templateId()==null||hashes.putIfAbsent(d.templateId(),d.sha256())!=null)
                        throw BpmnMigrationCheckpoint.blocked("draft-not-exact-v2");
                    versions.put(d.id(),d.version());
                }
                if(!hashes.equals(expected))throw BpmnMigrationCheckpoint.blocked("draft-not-exact-v2");
                publish(actor,team,group,draft.version(),target,versions,version==5?source.publication():null);
            }
            return migrationCheck(actor,team,id,target).preview();
        });
    }
    /** Migrate the native Flowable instance and the application binding atomically. No external provider is invoked. */
    public Detail migrate(Access.Identity actor,String team,UUID id,UUID targetId,String previewToken,String reason){
        actor.require("process:edit");
        if(reason==null||reason.isBlank()||reason.length()>1000)throw ApiError.invalid("bpmn-migration-reason");
        Input.rejectKeyMaterial(reason);
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var existing=migrationHistory(actor,team,id).stream().filter(m->m.targetPublicationId().equals(targetId)).toList();
            if(!existing.isEmpty()){
                // A lost HTTP acknowledgement can be read back; never replay a migration.
                var old=existing.getFirst();
                if(!old.targetPublicationId().equals(targetId)||!instance(actor.scope(),team,id).publicationId().equals(targetId))
                    throw BpmnMigrationCheckpoint.blocked("already-migrated");
                String recorded=jdbc.queryForObject("SELECT preview->>'token' FROM orchestration.bpmn_instance_migration WHERE scope=? AND team_id=? AND instance_id=? AND target_publication_id=?",
                    String.class,actor.scope(),team,id,targetId);
                if(!previewToken.equals(recorded)||!old.actor().equals(actor.id()))throw BpmnMigrationCheckpoint.blocked("preview-changed");
                return detailIn(actor,team,id);
            }
            var check=migrationCheck(actor,team,id,targetId);
            if(!previewToken.equals(check.preview().token()))throw BpmnMigrationCheckpoint.blocked("preview-changed");
            var row=check.row();var old=check.proof().pending();
            var beforeArtifacts=artifactJournal.views(actor.scope(),team,id);
            migrationBuilder(check).migrate(row.engineId());
            var live=runtime.createProcessInstanceQuery().processInstanceId(row.engineId()).singleResult();
            var current=tasks.createTaskQuery().processInstanceId(row.engineId()).list();
            if(live==null||!check.target().publication().definitionId().equals(live.getProcessDefinitionId())||
                !row.id().toString().equals(live.getBusinessKey())||current.size()!=1)
                throw BpmnMigrationCheckpoint.blocked("engine-readback");
            var next=current.getFirst();
            if(!check.destination().activityId().equals(next.getTaskDefinitionKey())||
                !migrationAssignee(check).equals(next.getAssignee())||
                !check.target().publication().definitionId().equals(next.getProcessDefinitionId()))
                throw BpmnMigrationCheckpoint.blocked("target-wait-readback");
            for(var entry:check.proof().variables().entrySet())if(!Objects.equals(entry.getValue(),runtime.getVariable(row.engineId(),entry.getKey())))
                throw BpmnMigrationCheckpoint.blocked("variable-readback");
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_instance SET publication_id=?,updated_at=now()
                WHERE scope=? AND team_id=? AND id=? AND publication_id=? AND state='ACTIVE'
                """,targetId,actor.scope(),team,id,row.publicationId());
            if(changed!=1)throw conflict();
            jdbc.update("""
                INSERT INTO orchestration.bpmn_instance_migration(scope,team_id,instance_id,id,source_publication_id,target_publication_id,
                    old_task_id,new_task_id,legacy_review_task_id,validation_task_id,artifact_sha256,old_work,preview,actor,reason)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),?,?)
                """,actor.scope(),team,id,UUID.randomUUID(),row.publicationId(),targetId,old.taskId(),next.getId(),
                check.proof().review().taskId(),check.proof().validation().taskId(),check.proof().artifactSha256(),encode(old),
                encode(check.preview()),actor.id(),reason);
            if(old.taskId().equals(next.getId())){
                // The native engine may retain the same user-task identity on a direct one-to-one mapping.
                // Its original untouched pending representation is preserved in the migration journal above.
                changed=jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET activity_id=?,operation=?,executor_kind=?,assignee=?,updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING' AND attempt_count=0 AND input_sha256=?
                    """,check.destination().activityId(),check.destination().operationKey(),check.destination().kind().name(),
                    migrationAssignee(check),actor.scope(),team,id,old.taskId(),old.inputSha256());
            }else{
                changed=jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET state='CANCELLED',actor=?,updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING' AND attempt_count=0 AND input_sha256=?
                    """,actor.id(),actor.scope(),team,id,old.taskId(),old.inputSha256());
            }
            if(changed!=1)throw conflict();
            var migrated=instance(actor.scope(),team,id);
            synchronize(actor,team,migrated,check.target());
            var newWork=work(actor.scope(),team,id,next.getId());
            if(!"PENDING".equals(newWork.state())||!check.destination().activityId().equals(newWork.activityId())||
                !check.destination().operationKey().equals(newWork.operation())||!migrationAssignee(check).equals(newWork.assignee())||!old.inputs().equals(newWork.inputs())||
                !old.inputSha256().equals(newWork.inputSha256()))
                throw BpmnMigrationCheckpoint.blocked("work-readback");
            if(!check.history().stream().filter(w->"COMPLETE".equals(w.state())).toList().equals(history(actor,team,id).stream().filter(w->"COMPLETE".equals(w.state())).toList())||
                !beforeArtifacts.equals(artifactJournal.views(actor.scope(),team,id)))
                throw BpmnMigrationCheckpoint.blocked("history-readback");
            return detailIn(actor,team,id);
        });
    }
    public Detail cancel(Access.Identity actor,String team,UUID id){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);
            if(!"ACTIVE".equals(row.state()))throw conflict();
            Integer claimed=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND state IN ('CLAIMED','UNKNOWN')",Integer.class,actor.scope(),team,id);
            if(claimed==null||claimed>0)throw conflict();
            runtime.deleteProcessInstance(row.engineId(),"SDD explicit cancellation");
            jdbc.update("UPDATE orchestration.bpmn_work_order SET state='CANCELLED',actor=?,updated_at=now() WHERE scope=? AND team_id=? AND instance_id=? AND state='PENDING'",actor.id(),actor.scope(),team,id);
            jdbc.update("UPDATE orchestration.bpmn_instance SET state='CANCELLED',updated_at=now() WHERE scope=? AND team_id=? AND id=?",actor.scope(),team,id);
            return detailIn(actor,team,id);
        });
    }
}
