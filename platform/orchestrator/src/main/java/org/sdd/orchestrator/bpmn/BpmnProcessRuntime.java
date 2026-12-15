package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessMigrationService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.PUB;
import static org.sdd.orchestrator.bpmn.RunStore.RUN;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;
import static org.sdd.orchestrator.bpmn.RunStore.missing;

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

    public record Consultation(UUID id,String role,String question,String state,String answer,String artifactSha256,Map<String,Object> evidence,String createdAt){}
    record Bound(Publication publication,Map<String,Node> nodes){}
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
    private final RunStore runStore;
    private final RunExecutionFactory executions;
    private final MigrationProvenance provenance;
    public BpmnProcessRuntime(JdbcTemplate jdbc,PlatformTransactionManager manager,ObjectMapper mapper,ProcessDraftStore drafts,
                              RepositoryService repository,RuntimeService runtime,TaskService tasks,KaneoStoryProvider kaneo,ObjectProvider<BpmnProductService> products,
                              ProcessEngine engine,TemplateCatalog templates){
        this.jdbc=jdbc;this.mapper=mapper;this.drafts=drafts;this.repository=repository;this.runtime=runtime;this.tasks=tasks;this.kaneo=kaneo;
        this.product=products.getIfAvailable();this.migrations=engine.getProcessMigrationService();this.provenance=new MigrationProvenance(templates,repository);
        projects=new ProjectRegistry(jdbc,mapper,product);
        memory=new RunMemoryStore(jdbc,mapper);
        this.artifactJournal=new BpmnArtifactJournal(jdbc,mapper);
        tx=new TransactionTemplate(manager);tx.setTimeout(30);
        runStore=new RunStore(jdbc,mapper,tx);
        executions=new RunExecutionFactory(runStore,jdbc,mapper,projects,memory,product);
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
        return runStore.scoped(actor,team,()->drafts.published(actor,team,runStore.bound(actor.scope(),team,publicationId).publication()));
    }
    public ProcessDraftStore.Draft fork(Access.Identity actor,String team,UUID publicationId,UUID requestId){
        actor.require("process:edit");
        return runStore.scoped(actor,team,()->drafts.fork(actor,team,runStore.bound(actor.scope(),team,publicationId).publication(),requestId));
    }
    public List<Publication> publications(Access.Identity actor,String team){
        return runStore.scoped(actor,team,()->jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? ORDER BY created_at DESC LIMIT 200",(rs,i)->runStore.pub(rs),actor.scope(),team));
    }
    public Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> expectedVersions){
        return publish(actor,team,draftId,expected,id,expectedVersions,null);
    }
    private Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> expectedVersions,Publication migrationSource){
        actor.require("process:edit");
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var prior=jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? AND id=?",
                (rs,i)->runStore.pub(rs),actor.scope(),team,id);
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
                """,actor.scope(),team,id,draftId,expected,draft.sha256(),definition.getId(),Workflow.hash(compiled.xml()),runStore.encode(compiled.nodes()),profile,actor.id(),runStore.encode(members),runStore.encode(candidate.expanded().origins()));
            return runStore.bound(actor.scope(),team,id).publication();
        });
    }
    public List<Instance> instances(Access.Identity actor,String team){
        return runStore.scoped(actor,team,()->jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? ORDER BY updated_at DESC LIMIT 200",(rs,i)->runStore.inst(rs),actor.scope(),team));
    }
    String revision(Access.Identity actor,String team,UUID id,UUID revision,String sha){
        return runStore.scoped(actor,team,()->{
            runStore.instance(actor.scope(),team,id);
            try{
                return new RevisionObjects(jdbc,mapper,actor.scope(),team,id).resolve(RevisionObjects.pin(revision,sha),new HashMap<>());
            }catch(org.springframework.dao.EmptyResultDataAccessException missing){throw missing();}
        });
    }
    public Detail detail(Access.Identity actor,String team,UUID id){
        return runStore.scoped(actor,team,()->detailIn(actor,team,id));
    }
    private Detail detailIn(Access.Identity actor,String team,UUID id){
        var row=runStore.instance(actor.scope(),team,id);
        var b=runStore.bound(actor.scope(),team,row.publicationId());var publication=b.publication();
        var items=runStore.history(actor,team,id);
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
            artifactJournal.views(actor.scope(),team,id),BpmnRuntimeRoute.read(repository.getBpmnModel(publication.definitionId()),b.nodes()).withTargets(items,b.nodes()),runStore.migrationHistory(actor,team,id),project,Map.copyOf(statuses),passport,passport==null?Map.of():memory.checks(actor.scope(),team,id),
            passport==null?0:runStore.practice(actor,team).pinned(id),passport==null?0:runStore.practice(actor,team).latest(),Map.copyOf(recovery),Set.copyOf(repairs));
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
            .findFirst().orElseThrow(RunStore::conflict);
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
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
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
                String stage=runStore.bound(actor.scope(),team,current.publication().id()).nodes().get(w.activityId()).settings().get("artifactType");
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
        var x=runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var row=runStore.instance(actor.scope(),team,id);
            var binding=runStore.bound(actor.scope(),team,row.publicationId());
            var w=runStore.work(actor.scope(),team,id,task);
            var node=binding.nodes().get(w.activityId());
            if(!productProfile(actor,team,binding.publication())||node==null||!"human.review".equals(w.operation())||
               !"PENDING".equals(w.state())||!hash.equals(w.inputSha256()))throw conflict();
            if(actor.id().equals(w.assignee()))actor.require("approve:"+node.role());else actor.require("process:edit");
            activeTask(row,w,binding);runStore.noClaim(actor,team,id);
            return context(actor,team,row,binding,w);
        });
        var retries=runStore.scoped(actor,team,()->memory.checks(actor.scope(),team,id).getOrDefault(task,List.of()));
        if(retries.size()>=3)throw conflict();
        var report=execution(actor,team,id).retryValidation(x,previous,retries);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var row=runStore.instance(actor.scope(),team,id);
            var w=runStore.work(actor.scope(),team,id,task);
            if(!"PENDING".equals(w.state())||!hash.equals(w.inputSha256())||!x.node().equals(runStore.bound(actor.scope(),team,row.publicationId()).nodes().get(w.activityId())))throw conflict();
            activeTask(row,w,runStore.bound(actor.scope(),team,row.publicationId()));
            memory.checked(actor.scope(),team,id,task,hash,retries.size()+1,actor.id(),report);
            return detailIn(actor,team,id);
        });
    }
    Map<String,Object> practiceView(Access.Identity actor,String team,int version){
        actor.require("roles:read");
        if(!productTeam(actor,team))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-team-forbidden");
        return runStore.scoped(actor,team,()->{
            var store=runStore.practice(actor,team);
            int latest=store.latest();
            return Map.of("revision",store.get(version<0?latest:version),"latest",latest,"skills",PracticeCatalog.SKILLS);
        });
    }
    TeamPractice.Revision savePractice(Access.Identity actor,String team,int expected,com.fasterxml.jackson.databind.JsonNode body){
        requireProjects(actor,team);actor.require("roles:read");actor.require("process:edit");
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            return runStore.practice(actor,team).save(expected,actor.id(),body);
        });
    }
    Detail updatePractice(Access.Identity actor,String team,UUID id,int previous,int version,String checkpoint){
        requireProjects(actor,team);actor.require("roles:read");actor.require("process:edit");
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var current=detailIn(actor,team,id);
            var view=current.passport();
            var pending=current.work().stream().filter(w->!Set.of("COMPLETE","CANCELLED").contains(w.state())).toList();
            if(view==null||!Set.of("READY","ENABLED").contains(view.availability())||!checkpoint.equals(view.checkpoint())||
                current.practiceVersion()!=previous||version!=current.latestPracticeVersion()||version<=previous||
                pending.isEmpty()||pending.stream().anyMatch(w->!RunPassport.configurable(w)))throw conflict();
            configurationIdle(actor,team,id,pending);
            if(current.agentStatus().values().stream().anyMatch(a->a.total()>0||a.parked()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-assembly-active");
            runStore.practice(actor,team).bind(id,version,actor.id());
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
            String server=runStore.scoped(actor,team,()->jdbc.queryForObject("SELECT current_setting('server_version')",String.class));
            return Map.of("ok",true,"version",server,"checkedAt",java.time.Instant.now().toString());
        }
        // Never hold a connection during remote checks. Targets are selected only from server-owned settings.
        var target=runStore.scoped(actor,team,()->{
            if(run!=null){
                var row=runStore.instance(actor.scope(),team,run);
                if(!productProfile(actor,team,runStore.bound(actor.scope(),team,row.publicationId()).publication()))throw conflict();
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
        return runStore.scoped(actor,team,()->Map.of("defaults",projects.newDefaults(null),"skills",PracticeCatalog.SKILLS,"profile",product.profile(),
            "projects",projects.list(null),"maxOutputTokens",product.maxTokens()));
    }
    List<ProjectRegistry.Revision> revisions(Access.Identity actor,String team,UUID id){
        requireProjects(actor,team);
        return runStore.scoped(actor,team,()->projects.list(id));
    }
    ProjectRegistry.Revision saveProject(Access.Identity actor,String team,UUID id,int version,UUID publication,
                                         com.fasterxml.jackson.databind.JsonNode body){
        requireProjects(actor,team);
        var pub=runStore.scoped(actor,team,()->runStore.bound(actor.scope(),team,publication).publication());
        if(!productProfile(actor,team,pub))throw conflict();
        var prepared=projects.prepare(team,publication,body);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            return projects.save(id,version,actor.id(),prepared);
        });
    }
    static void appendEffects(JdbcTemplate jdbc,Access.Identity actor,String team,UUID id,String task,UUID claim,String entry){
        RunExecutionFactory.appendEffects(jdbc,actor,team,id,task,claim,entry);
    }
    private BpmnProductService execution(Access.Identity actor,String team,UUID id,String task,UUID claim){
        return executions.execution(actor,team,id,task,claim);
    }
    private BpmnProductService execution(Access.Identity actor,String team,UUID id){
        return execution(actor,team,id,null,null);
    }
    public Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId){
        return start(actor,team,publicationId,id,storyId,null,0);
    }
    Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId,UUID projectId,int version){
        actor.require("process:edit");
        // Verify current team/project membership BEFORE any engine or database write.
        var selected=runStore.scoped(actor,team,()->runStore.bound(actor.scope(),team,publicationId).publication());
        boolean productMode=productProfile(actor,team,selected);
        if(projectId!=null){
            requireProjects(actor,team);
            if(!productMode)throw conflict();
        }
        var revision=projectId!=null?runStore.scoped(actor,team,()->projects.current(projectId,version)):
            productMode?new ProjectRegistry.Revision(null,0,actor.id(),"",projects.newDefaults(publicationId)):null;
        if(productMode&&!publicationId.equals(revision.settings().publicationId()))throw conflict();
        var source=kaneo.read(team,storyId);
        if(productMode&&!source.projectId().equals(revision.settings().kaneo().projectId()))
            throw ApiError.invalid("bpmn-kaneo-task-outside-project");
        Map<String,Object> initial=productMode?product.forProject(revision.settings()).startVariables(team,storyId):Map.of(DraftProcessCompiler.variable("storyId"),storyId);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var prior=jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND id=?",(rs,i)->runStore.inst(rs),actor.scope(),team,id);
            if(!prior.isEmpty()){
                var row=prior.getFirst();
                if(!row.publicationId().equals(publicationId)||!row.storyId().equals(storyId))throw conflict();
                var existing=projects.receipt(actor.scope(),team,id);
                if(existing==null?projectId!=null:!Objects.equals(existing.snapshot().projectId(),projectId)||existing.snapshot().version()!=version)throw conflict();
                return detailIn(actor,team,id);
            }
            if(projectId!=null)projects.current(projectId,version);
            var publication=runStore.bound(actor.scope(),team,publicationId);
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
                var store=runStore.practice(actor,team);
                store.bind(id,store.latest(),actor.id());
            }
            synchronize(actor,team,runStore.instance(actor.scope(),team,id),publication);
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
            String raw=runStore.encode(inputs);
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
        String raw=runStore.encode(recordedEvidence.isEmpty()?stored:BpmnProductRuntimeSupport.storedResult(stored,recordedEvidence));
        int changed=jdbc.update("""
            UPDATE orchestration.bpmn_work_order SET state='COMPLETE',assembly=NULL,result_data=CAST(? AS jsonb),actor=?,updated_at=clock_timestamp(),claim_token=NULL,lease_until=NULL,failure_code=NULL,completion_no=?
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state=?
            """,raw,actor.id(),sequence,actor.scope(),team,row.id(),work.taskId(),requiredState);
        if(changed!=1)throw conflict();
        tasks.complete(work.taskId(),vars);
        synchronize(actor,team,row,bound);
        if("artifact.validate".equals(work.operation())&&"FAIL".equals(output.get("verdict"))&&
            RuntimeAdmission.WORKER.equals(actor.id())&&product!=null&&product.automaticDispatch()){
            var all=runStore.history(actor,team,row.id());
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
        String audit=runStore.encode(Map.of("technicalRepair",plan.hash(),"rules",plan.edits().stream().map(TechnicalRepair.Edit::rule).distinct().toList()));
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
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var row=runStore.instance(actor.scope(),team,id);
            var binding=runStore.bound(actor.scope(),team,row.publicationId());
            var item=runStore.work(actor.scope(),team,id,task);
            checkHumanWork(item,actor.id(),input);
            activeTask(row,item,binding);
            runStore.noClaim(actor,team,id);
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
                    """,runStore.encode(Map.of("handoff",ticket)),actor.scope(),team,id,task,input);
                if(updated!=1)throw conflict();
            }
            return detailIn(actor,team,id);
        });
    }

    public record SignedReturn(String base,String head,long issued,String signature) {}

    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,
                        String artifact,String decision,String feedback,SignedReturn proof){
        Input.rejectKeyMaterial(artifact);Input.rejectKeyMaterial(feedback);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var bound=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,taskId);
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
                runStore.noClaim(actor,team,id);
                if("REPAIR".equals(decision)){
                    if(!artifact.isEmpty()||!feedback.isEmpty()||!product.automaticDispatch()||!"human.review".equals(w.operation()))throw conflict();
                    actor.require("approve:"+bound.nodes().get(w.activityId()).role());
                    var plan=repairPlan(bound,w,runStore.history(actor,team,id));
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
        if(pending.stream().noneMatch(RunPassport::rejected)){runStore.noClaim(actor,team,id);return;}
        if(pending.size()!=1||!Integer.valueOf(1).equals(jdbc.queryForObject("""
            SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=?
            AND task_id=? AND state='UNKNOWN' AND claim_token IS NULL AND lease_until IS NULL
            """,Integer.class,actor.scope(),team,id,pending.getFirst().taskId())))throw conflict();
        runStore.noConsultation(actor,team,id);
    }
    private BpmnProductService.Context context(Access.Identity actor,String team,Instance row,Bound bound,Work w){
        Node node=bound.nodes().get(w.activityId());if(node==null)throw conflict();
        String legacy=runStore.migrationHistory(actor,team,row.id()).stream().filter(m->m.targetPublicationId().equals(row.publicationId()))
            .map(Migration::legacyReviewTaskId).findFirst().orElse("");
        return new BpmnProductService.Context(row.id(),BpmnProductRuntimeSupport.operationId(row.id(),w.taskId()),team,row.storyId(),row.creator(),node,w.inputs(),runStore.history(actor,team,row.id()),legacy);
    }
    private RunDispatch dispatcher(){
        return new RunDispatch(runStore,transitions,executions,product,kaneo,jdbc,mapper);
    }
    public Detail dispatch(Access.Identity actor,String team,UUID id,String taskId,String expectedHash){
        return dispatcher().dispatch(actor,team,id,taskId,expectedHash);
    }
    void dispatchTick(){
        dispatcher().dispatchTick();
    }
    enum Repair { READ, VALIDATE, CARDS, RESTORE, RESUME, TEST }
    List<Map<String,Object>> attempts(Access.Identity actor,String team,UUID id,String task,int offset){
        return dispatcher().attempts(actor,team,id,task,offset);
    }
    public Detail reconcile(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean publishDocument){
        return dispatcher().reconcile(actor,team,id,taskId,expectedHash,publishDocument);
    }
    Detail recoverService(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean publishDocument,Repair mode,int expectedAttempt){
        return dispatcher().recoverService(actor,team,id,taskId,expectedHash,publishDocument,mode,expectedAttempt);
    }
    public Detail retryAgent(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String reason){
        return dispatcher().retryAgent(actor,team,id,taskId,expectedHash,reason);
    }
    Detail retryAgent(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String reason,boolean rebuild){
        return dispatcher().retryAgent(actor,team,id,taskId,expectedHash,reason,rebuild);
    }
    public Detail recover(Access.Identity actor,String team,UUID id,String taskId){
        return dispatcher().recover(actor,team,id,taskId);
    }
    private final RunTransitions transitions = new RunTransitions(){
        @Override public boolean productProfile(Access.Identity actor,String team,Publication pub){
            return BpmnProcessRuntime.this.productProfile(actor,team,pub);
        }
        @Override public Task activeTask(Instance row,Work work,Bound bound){
            return BpmnProcessRuntime.this.activeTask(row,work,bound);
        }
        @Override public Detail detailIn(Access.Identity actor,String team,UUID id){
            return BpmnProcessRuntime.this.detailIn(actor,team,id);
        }
        @Override public Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> versions,Publication source){
            return BpmnProcessRuntime.this.publish(actor,team,draftId,expected,id,versions,source);
        }
        @Override public void synchronize(Access.Identity actor,String team,Instance row,Bound bound){
            BpmnProcessRuntime.this.synchronize(actor,team,row,bound);
        }
        @Override public BpmnProductService.Context context(Access.Identity actor,String team,Instance row,Bound bound,Work w){
            return BpmnProcessRuntime.this.context(actor,team,row,bound,w);
        }
        @Override public void finish(Access.Identity actor,String team,Instance row,Bound bound,Work work,Map<String,Object> output,Map<String,Object> evidence,String state){
            BpmnProcessRuntime.this.finish(actor,team,row,bound,work,output,evidence,state);
        }
    };

    private RunConsultations discussions(){
        return new RunConsultations(runStore,transitions,executions,product,jdbc);
    }

    private RunMigrations migrationService(){
        return new RunMigrations(runStore,transitions,provenance,migrations,drafts,artifactJournal,
            product,runtime,tasks,jdbc,mapper);
    }
    public List<Consultation> consultations(Access.Identity actor,String team,UUID id,String task,String hash){
        return discussions().consultations(actor,team,id,task,hash);
    }
    public Consultation consult(Access.Identity actor,String team,UUID id,String task,String hash,UUID requestId,String question){
        return discussions().consult(actor,team,id,task,hash,requestId,question);
    }
    public Consultation consult(Access.Identity actor,String team,UUID id,String task,String hash,UUID requestId,String question,String targetRole,boolean teamDiscussion){
        return discussions().consult(actor,team,id,task,hash,requestId,question,targetRole,teamDiscussion);
    }
    public Detail applyDiscussion(Access.Identity actor,String team,UUID id,String task,String hash,UUID ownerAnswer){
        return discussions().applyDiscussion(actor,team,id,task,hash,ownerAnswer);
    }
    public MigrationPreview prepareMigration(Access.Identity actor,String team,UUID id){
        return migrationService().prepareMigration(actor,team,id);
    }
    public Detail migrate(Access.Identity actor,String team,UUID id,UUID targetId,String previewToken,String reason){
        return migrationService().migrate(actor,team,id,targetId,previewToken,reason);
    }
    public Detail cancel(Access.Identity actor,String team,UUID id){
        actor.require("process:edit");
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);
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
