package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Supplier;
import org.flowable.engine.RepositoryService;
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
    public record Instance(UUID id,UUID publicationId,String engineId,String storyId,String creator,String state,String updatedAt){}
    public record Work(String taskId,String activityId,String operation,String kind,String assignee,String state,
                       Map<String,Object> inputs,String inputSha256,Map<String,Object> result,String actor){}
    public record Detail(Instance instance,Publication publication,List<Work> work){}
    private record Bound(Publication publication,Map<String,Node> nodes){}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final ProcessDraftStore drafts;
    private final RepositoryService repository;
    private final RuntimeService runtime;
    private final TaskService tasks;
    private final KaneoStoryProvider kaneo;
    private final BpmnProductService product;
    private static final String PUB="id,draft_id,draft_version,source_sha256,definition_id,compiled_sha256,profile,author,created_at,source_members::text AS members_text";
    private static final String RUN="id,publication_id,engine_id,story_id,creator,state,updated_at";
    private static final String WORK="task_id,activity_id,operation,executor_kind,assignee,state,input_data::text,input_sha256,result_data::text,actor";
    public BpmnProcessRuntime(JdbcTemplate jdbc,PlatformTransactionManager manager,ObjectMapper mapper,ProcessDraftStore drafts,
                              RepositoryService repository,RuntimeService runtime,TaskService tasks,KaneoStoryProvider kaneo,ObjectProvider<BpmnProductService> products){
        this.jdbc=jdbc;this.mapper=mapper;this.drafts=drafts;this.repository=repository;this.runtime=runtime;this.tasks=tasks;this.kaneo=kaneo;
        this.product=products.getIfAvailable();
        tx=new TransactionTemplate(manager);tx.setTimeout(30);
        Boolean safe=jdbc.queryForObject("SELECT NOT (rolsuper OR rolbypassrls) FROM pg_roles WHERE rolname=current_user",Boolean.class);
        Integer count=jdbc.queryForObject("""
            SELECT count(*)::int FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname='orchestration' AND c.relname IN ('bpmn_publication','bpmn_instance','bpmn_work_order')
            AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner<>(SELECT oid FROM pg_roles WHERE rolname=current_user)
            """,Integer.class);
        if(!Boolean.TRUE.equals(safe)||!Integer.valueOf(3).equals(count))throw new IllegalStateException("Restricted BPMN runtime schema required");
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
            rs.getString("story_id"),rs.getString("creator"),rs.getString("state"),rs.getTimestamp("updated_at").toInstant().toString());
    }
    private Work work(java.sql.ResultSet rs)throws java.sql.SQLException{
        return new Work(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),
            decode(rs.getString(7)),rs.getString(8),decode(rs.getString(9)),rs.getString(10));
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
            (rs,i)->work(rs),scope,team,id,taskId);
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
        if(!productTeam(actor,team)||!product.matches(team,pub.profile()))throw conflict();
        return true;
    }
    private BpmnPackageAdmission.Candidate candidate(Access.Identity actor,String team,UUID draftId){
        return BpmnPackageAdmission.prepare(draftId,drafts.packageSnapshot(actor,team,draftId),productAssignments(actor,team));
    }
    public BpmnPackageAdmission.Check check(Access.Identity actor,String team,UUID draftId){
        return candidate(actor,team,draftId).check();
    }
    public List<Publication> publications(Access.Identity actor,String team){
        return scoped(actor,team,()->jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? ORDER BY created_at DESC LIMIT 200",(rs,i)->pub(rs),actor.scope(),team));
    }
    public Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> expectedVersions){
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
    public Detail detail(Access.Identity actor,String team,UUID id){
        return scoped(actor,team,()->detailIn(actor,team,id));
    }
    private Detail detailIn(Access.Identity actor,String team,UUID id){
        var row=instance(actor.scope(),team,id);
        var publication=bound(actor.scope(),team,row.publicationId()).publication();
        var orders=jdbc.query("SELECT "+WORK+" FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? ORDER BY updated_at,task_id",
            (rs,i)->work(rs),actor.scope(),team,id);
        return new Detail(row,publication,orders);
    }
    public Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId){
        actor.require("process:edit");
        // Verify current team/project membership BEFORE any engine or database write.
        var selected=scoped(actor,team,()->bound(actor.scope(),team,publicationId).publication());
        boolean productMode=productProfile(actor,team,selected);
        kaneo.read(team,storyId);
        Map<String,Object> initial=productMode?product.startVariables(team,storyId):Map.of(DraftProcessCompiler.variable("storyId"),storyId);
        return scoped(actor,team,()->{
            lockTeam(actor,team);
            var prior=jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND id=?",(rs,i)->inst(rs),actor.scope(),team,id);
            if(!prior.isEmpty()){
                var row=prior.getFirst();
                if(!row.publicationId().equals(publicationId)||!row.storyId().equals(storyId))throw conflict();
                return detailIn(actor,team,id);
            }
            var publication=bound(actor.scope(),team,publicationId);
            if(productProfile(actor,team,publication.publication())!=productMode)throw conflict();
            Integer active=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND story_id=? AND state='ACTIVE'",Integer.class,actor.scope(),team,storyId);
            if(active==null||active>0)throw conflict();
            var started=runtime.startProcessInstanceById(publication.publication().definitionId(),id.toString(),
                initial);
            jdbc.update("INSERT INTO orchestration.bpmn_instance(scope,team_id,id,publication_id,engine_id,story_id,creator,state) VALUES(?,?,?,?,?,?,?,'ACTIVE')",
                actor.scope(),team,id,publicationId,started.getId(),storyId,actor.id());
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
            if(Input.utf8Bytes(raw)>120000)throw new IllegalStateException("Work input too large");
            jdbc.update("""
                INSERT INTO orchestration.bpmn_work_order(scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256)
                VALUES(?,?,?,?,?,?,?,?,'PENDING',CAST(? AS jsonb),?) ON CONFLICT DO NOTHING
                """,actor.scope(),team,row.id(),task.getId(),node.activityId(),node.operationKey(),node.kind().name(),task.getAssignee(),raw,Workflow.hash(raw));
        }
    }
    private Task activeTask(Instance row,Work work,Bound bound){
        if(!"ACTIVE".equals(row.state()))throw conflict();
        var task=tasks.createTaskQuery().taskId(work.taskId()).processInstanceId(row.engineId()).singleResult();
        if(task==null||!work.activityId().equals(task.getTaskDefinitionKey())||!work.assignee().equals(task.getAssignee())
                ||!bound.publication().definitionId().equals(task.getProcessDefinitionId()))throw conflict();
        return task;
    }
    private void finish(Access.Identity actor,String team,Instance row,Bound bound,Work work,Map<String,Object> output,Map<String,Object> evidence,String requiredState){
        activeTask(row,work,bound);
        Node node=bound.nodes().get(work.activityId());
        if(node==null||!node.outputs().keySet().equals(output.keySet()))throw ApiError.invalid("bpmn-output-contract");
        Map<String,Object> vars=new HashMap<>();
        node.outputs().forEach((port,variable)->{
            Object value=output.get(port);
            if(!(value instanceof String s)||s.length()>24000)throw ApiError.invalid("bpmn-output-contract");
            vars.put(variable,value);
        });
        String raw=encode(evidence.isEmpty()?output:BpmnProductRuntimeSupport.storedResult(output,evidence));
        int changed=jdbc.update("""
            UPDATE orchestration.bpmn_work_order SET state='COMPLETE',result_data=CAST(? AS jsonb),actor=?,updated_at=now()
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state=?
            """,raw,actor.id(),actor.scope(),team,row.id(),work.taskId(),requiredState);
        if(changed!=1)throw conflict();
        tasks.complete(work.taskId(),vars);
        synchronize(actor,team,row,bound);
        jdbc.update("UPDATE orchestration.bpmn_instance SET updated_at=now() WHERE scope=? AND team_id=? AND id=?",actor.scope(),team,row.id());
    }
    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String artifact){
        return human(actor,team,id,taskId,expectedHash,artifact,"","");
    }
    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String artifact,String decision,String feedback){
        Input.rejectKeyMaterial(artifact);Input.rejectKeyMaterial(feedback);
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var bound=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
            if(!"HUMAN".equals(w.kind())||!actor.id().equals(w.assignee())
                    ||!"PENDING".equals(w.state())||!w.inputSha256().equals(expectedHash))throw conflict();
            if(productProfile(actor,team,bound.publication())){
                noClaim(actor,team,id);
                var result=product.human(context(actor,team,row,bound,w),actor,artifact,decision,feedback);
                finish(actor,team,row,bound,w,result.outputs(),result.evidence(),"PENDING");
            }else{
                actor.require("approve:analyst");
                if(!"human.work".equals(w.operation())||artifact.isBlank()||!decision.isEmpty()||!feedback.isEmpty())throw conflict();
                finish(actor,team,row,bound,w,Map.of("artifact",artifact),Map.of(),"PENDING");
            }
            return detailIn(actor,team,id);
        });
    }
    private void noClaim(Access.Identity actor,String team,UUID id){
        Integer count=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND state='CLAIMED'",Integer.class,actor.scope(),team,id);
        if(count==null||count>0)throw conflict();
    }
    private BpmnProductService.Context context(Access.Identity actor,String team,Instance row,Bound bound,Work w){
        Node node=bound.nodes().get(w.activityId());if(node==null)throw conflict();
        return new BpmnProductService.Context(row.id(),BpmnProductRuntimeSupport.operationId(row.id(),w.taskId()),team,row.storyId(),row.creator(),node,w.inputs(),detailIn(actor,team,row.id()).work());
    }
    /** Explicit single operation dispatch. Persist CLAIMED before IO; never auto-retry an unknown outcome. */
    public Detail dispatch(Access.Identity actor,String team,UUID id,String taskId,String expectedHash){
        actor.require("process:edit");
        var claim=scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var bound=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
            boolean productMode=productProfile(actor,team,bound.publication());
            if(!Set.of("SERVICE","AGENT").contains(w.kind())||!RuntimeAdmission.WORKER.equals(w.assignee())
                    ||(!productMode&&!"kaneo.story.read".equals(w.operation()))
                    ||!"PENDING".equals(w.state())||!w.inputSha256().equals(expectedHash))throw conflict();
            if(productMode)noClaim(actor,team,id);
            activeTask(row,w,bound);
            int changed=jdbc.update("UPDATE orchestration.bpmn_work_order SET state='CLAIMED',actor=?,updated_at=now() WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING'",
                actor.id(),actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();
            return context(actor,team,row,bound,w);
        });
        try{
            var selected=scoped(actor,team,()->bound(actor.scope(),team,instance(actor.scope(),team,id).publicationId()).publication());
            boolean productMode=productProfile(actor,team,selected);
            var result=productMode?product.dispatch(claim):new BpmnProductService.Result(kaneo.execute(team,claim.story(),claim.input()),Map.of(),false);
            return scoped(actor,team,()->{
                lockTeam(actor,team);var row=instance(actor.scope(),team,id);var bound=bound(actor.scope(),team,row.publicationId());var w=work(actor.scope(),team,id,taskId);
                if(!"CLAIMED".equals(w.state())||!w.inputSha256().equals(expectedHash))throw conflict();
                if(result.waiting()){
                    // Only a read-only PR poll can return WAITING; no external write may be replayed.
                    if(!"git.pr.await".equals(w.operation())||!result.outputs().isEmpty())throw conflict();
                    int changed=jdbc.update("UPDATE orchestration.bpmn_work_order SET state='PENDING',result_data=CAST(? AS jsonb),updated_at=now() WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'",
                        encode(BpmnProductRuntimeSupport.storedResult(Map.of(),result.evidence())),actor.scope(),team,id,taskId);
                    if(changed!=1)throw conflict();
                }else finish(actor,team,row,bound,w,result.outputs(),result.evidence(),"CLAIMED");
                return detailIn(actor,team,id);
            });
        }catch(RuntimeException failure){
            // A lost response is not a success. No retry, even after restart.
            scoped(actor,team,()->{lockTeam(actor,team);jdbc.update("UPDATE orchestration.bpmn_work_order SET state='UNKNOWN',updated_at=now() WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'",
                actor.scope(),team,id,taskId);return null;});
            throw ApiError.unavailable("bpmn-operation-unknown");
        }
    }
    /** Read-only operation recovery: a stale claim is UNKNOWN, never auto-replayed or completed. */
    public Detail recover(Access.Identity actor,String team,UUID id,String taskId){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);var b=bound(actor.scope(),team,row.publicationId());
            var w=work(actor.scope(),team,id,taskId);activeTask(row,w,b);
            if(!"kaneo.story.read".equals(w.operation()))throw conflict();
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='UNKNOWN',actor=?,updated_at=now()
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                AND updated_at<now()-interval '2 minutes'
                """,actor.id(),actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();return detailIn(actor,team,id);
        });
    }
    public Detail cancel(Access.Identity actor,String team,UUID id){
        actor.require("process:edit");
        return scoped(actor,team,()->{
            lockTeam(actor,team);var row=instance(actor.scope(),team,id);
            if(!"ACTIVE".equals(row.state()))throw conflict();
            Integer claimed=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND state='CLAIMED'",Integer.class,actor.scope(),team,id);
            if(claimed==null||claimed>0)throw conflict();
            runtime.deleteProcessInstance(row.engineId(),"SDD explicit cancellation");
            jdbc.update("UPDATE orchestration.bpmn_work_order SET state='CANCELLED',actor=?,updated_at=now() WHERE scope=? AND team_id=? AND instance_id=? AND state IN ('PENDING','UNKNOWN')",actor.id(),actor.scope(),team,id);
            jdbc.update("UPDATE orchestration.bpmn_instance SET state='CANCELLED',updated_at=now() WHERE scope=? AND team_id=? AND id=?",actor.scope(),team,id);
            return detailIn(actor,team,id);
        });
    }
}
