package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.flowable.engine.ProcessMigrationService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.migration.ActivityMigrationMapping;
import org.flowable.engine.migration.ProcessInstanceMigrationBuilder;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.PUB;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;

/** Prepare, verify and migrate an existing instance with journal and history readback. */
record RunMigrations(RunStore runStore, RunTransitions transitions, MigrationProvenance provenance,
                     ProcessMigrationService migrations, ProcessDraftStore drafts, BpmnArtifactJournal artifactJournal,
                     BpmnProductService product, RuntimeService runtime, TaskService tasks,
                     JdbcTemplate jdbc, ObjectMapper mapper) {
    private record MigrationCheck(Instance row,Bound source,Bound target,BpmnMigrationCheckpoint.Proof proof,Node destination,
                                  List<Work> history,MigrationPreview preview){}
    private BpmnMigrationCheckpoint.Proof sourceProof(Access.Identity actor,String team,Instance row,Bound source,List<Work> history){
        runStore.noClaim(actor,team,row.id());
        if(source.nodes().values().stream().anyMatch(RunHumanActions::external) ||
            history.stream().anyMatch(w->"PENDING".equals(w.state())&&w.result().containsKey("handoff")))
            throw BpmnMigrationCheckpoint.blocked("protected-review");
        int version=provenance.migrationVersion(source);boolean upgrade=version>2;
        var migrations=runStore.migrationHistory(actor,team,row.id());
        if(!"ACTIVE".equals(row.state())||!transitions.productProfile(actor,team,source.publication())||
            migrations.size()>version-2)throw BpmnMigrationCheckpoint.blocked("source-not-admitted");
        if(upgrade){
            if(!provenance.memberHashes(source.publication()).equals(provenance.migrationMembers(version-1)))throw BpmnMigrationCheckpoint.blocked("source-not-exact");
        }else if(!provenance.memberHashes(source.publication()).keySet().equals(provenance.exactV2Members().keySet())||
            source.nodes().values().stream().anyMatch(n->"approval.plan".equals(n.operationKey())))
            throw BpmnMigrationCheckpoint.blocked("source-not-v1");
        provenance.verifyDeployed(source.publication());
        var live=runtime.createProcessInstanceQuery().processInstanceId(row.engineId()).singleResult();
        var current=tasks.createTaskQuery().processInstanceId(row.engineId()).list();
        if(live==null||!source.publication().definitionId().equals(live.getProcessDefinitionId())||
            !row.id().toString().equals(live.getBusinessKey())||current.size()!=1)
            throw BpmnMigrationCheckpoint.blocked("engine-state");
        var proof=version==5?BpmnTeamMigration.decisionWait(mapper,source.nodes(),history,runtime.getVariables(row.engineId()),product.assignments()):upgrade?BpmnTeamMigration.check(mapper,source.nodes(),history,runtime.getVariables(row.engineId()),product.assignments(),
            migrations.isEmpty()?"":migrations.getFirst().legacyReviewTaskId()):
            BpmnMigrationCheckpoint.check(mapper,source.nodes(),history,runtime.getVariables(row.engineId()),product.assignments().get("analyst"));
        transitions.activeTask(row,proof.pending(),source);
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
        var row=runStore.instance(actor.scope(),team,id);
        var source=runStore.bound(actor.scope(),team,row.publicationId());var target=runStore.bound(actor.scope(),team,targetId);
        var history=runStore.history(actor,team,id);
        var proof=sourceProof(actor,team,row,source,history);
        int version=provenance.migrationVersion(source);boolean upgrade=version>2;
        if(source.publication().id().equals(targetId)||!transitions.productProfile(actor,team,target.publication())||
            !source.publication().profile().equals(target.publication().profile())||
            !provenance.memberHashes(target.publication()).equals(provenance.migrationMembers(version)))
            throw BpmnMigrationCheckpoint.blocked("target-not-exact-v2");
        provenance.verifyDeployed(target.publication());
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
        String token=Workflow.hash(runStore.encode(List.of(row.id(),row.engineId(),source.publication().id(),source.publication().compiledSha256(),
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
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var row=runStore.instance(actor.scope(),team,id);var source=runStore.bound(actor.scope(),team,row.publicationId());
            sourceProof(actor,team,row,source,runStore.history(actor,team,id));
            int version=provenance.migrationVersion(source);
            Map<String,String> expected=provenance.migrationMembers(version);
            String libraryHash=Workflow.hash(runStore.encode(expected));
            UUID target=UUID.nameUUIDFromBytes((row.publicationId()+"|migration-v"+version+"|"+libraryHash).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var existing=jdbc.query("SELECT "+PUB+" FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? AND id=?",
                (rs,n)->runStore.pub(rs),actor.scope(),team,target);
            if(existing.isEmpty()){
                UUID group=UUID.nameUUIDFromBytes((target+"|draft").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var draft=drafts.clonePackage(actor,team,group,provenance.migrationRoot(version),version);
                var snapshot=drafts.packageSnapshot(actor,team,group);
                Map<String,String> hashes=new TreeMap<>();
                Map<UUID,Integer> versions=new LinkedHashMap<>();
                for(var d:snapshot){
                    if(d.templateId()==null||hashes.putIfAbsent(d.templateId(),d.sha256())!=null)
                        throw BpmnMigrationCheckpoint.blocked("draft-not-exact-v2");
                    versions.put(d.id(),d.version());
                }
                if(!hashes.equals(expected))throw BpmnMigrationCheckpoint.blocked("draft-not-exact-v2");
                transitions.publish(actor,team,group,draft.version(),target,versions,version==5?source.publication():null);
            }
            return migrationCheck(actor,team,id,target).preview();
        });
    }
    /** Migrate the native Flowable instance and the application binding atomically. No external provider is invoked. */
    public Detail migrate(Access.Identity actor,String team,UUID id,UUID targetId,String previewToken,String reason){
        actor.require("process:edit");
        if(reason==null||reason.isBlank()||reason.length()>1000)throw ApiError.invalid("bpmn-migration-reason");
        Input.rejectKeyMaterial(reason);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var existing=runStore.migrationHistory(actor,team,id).stream().filter(m->m.targetPublicationId().equals(targetId)).toList();
            if(!existing.isEmpty()){
                // A lost HTTP acknowledgement can be read back; never replay a migration.
                var old=existing.getFirst();
                if(!old.targetPublicationId().equals(targetId)||!runStore.instance(actor.scope(),team,id).publicationId().equals(targetId))
                    throw BpmnMigrationCheckpoint.blocked("already-migrated");
                String recorded=jdbc.queryForObject("SELECT preview->>'token' FROM orchestration.bpmn_instance_migration WHERE scope=? AND team_id=? AND instance_id=? AND target_publication_id=?",
                    String.class,actor.scope(),team,id,targetId);
                if(!previewToken.equals(recorded)||!old.actor().equals(actor.id()))throw BpmnMigrationCheckpoint.blocked("preview-changed");
                return transitions.detailIn(actor,team,id);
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
                check.proof().review().taskId(),check.proof().validation().taskId(),check.proof().artifactSha256(),runStore.encode(old),
                runStore.encode(check.preview()),actor.id(),reason);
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
            var migrated=runStore.instance(actor.scope(),team,id);
            transitions.synchronize(actor,team,migrated,check.target());
            var newWork=runStore.work(actor.scope(),team,id,next.getId());
            if(!"PENDING".equals(newWork.state())||!check.destination().activityId().equals(newWork.activityId())||
                !check.destination().operationKey().equals(newWork.operation())||!migrationAssignee(check).equals(newWork.assignee())||!old.inputs().equals(newWork.inputs())||
                !old.inputSha256().equals(newWork.inputSha256()))
                throw BpmnMigrationCheckpoint.blocked("work-readback");
            if(!check.history().stream().filter(w->"COMPLETE".equals(w.state())).toList().equals(runStore.history(actor,team,id).stream().filter(w->"COMPLETE".equals(w.state())).toList())||
                !beforeArtifacts.equals(artifactJournal.views(actor.scope(),team,id)))
                throw BpmnMigrationCheckpoint.blocked("history-readback");
            return transitions.detailIn(actor,team,id);
        });
    }

    @Override public String toString(){return "RunMigrations";}
}
