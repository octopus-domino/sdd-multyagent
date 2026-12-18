package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.engine.RuntimeService;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.RUN;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;

/** Start and cancel a pinned process. Read external story data before acquiring the team lock. */
record RunLifecycle(RunStore runStore, RunTransitions transitions, JdbcTemplate jdbc, RuntimeService runtime,
                    ProjectRegistry projects, BpmnProductService product, KaneoStoryProvider kaneo,
                    String platformCommit, boolean independentApprovalKeys,
                    java.util.function.BiConsumer<Access.Identity,String> requireProjects) {
    public Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId){
        return start(actor,team,publicationId,id,storyId,null,0);
    }
    Detail start(Access.Identity actor,String team,UUID publicationId,UUID id,String storyId,UUID projectId,int version){
        actor.require("process:edit");
        // Verify current team/project membership BEFORE any engine or database write.
        var binding=runStore.scoped(actor,team,()->runStore.bound(actor.scope(),team,publicationId));
        if(!independentApprovalKeys&&binding.nodes().values().stream().anyMatch(RunHumanActions::external))
            throw ApiError.invalid("external-keys-required");
        var selected=binding.publication();
        boolean productMode=transitions.productProfile(actor,team,selected);
        if(projectId!=null){
            requireProjects.accept(actor,team);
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
                return transitions.detailIn(actor,team,id);
            }
            if(projectId!=null)projects.current(projectId,version);
            var publication=runStore.bound(actor.scope(),team,publicationId);
            if(transitions.productProfile(actor,team,publication.publication())!=productMode)throw conflict();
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
                int versionForRun=store.latest();
                var settings=revision.settings().effective();
                store.get(versionForRun).document().verifyProfiles(settings,settings.memory());
                store.bind(id,versionForRun,actor.id());
            }
            transitions.synchronize(actor,team,runStore.instance(actor.scope(),team,id),publication);
            return transitions.detailIn(actor,team,id);
        });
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
            return transitions.detailIn(actor,team,id);
        });
    }
}
