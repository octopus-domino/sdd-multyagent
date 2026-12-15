package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.engine.RepositoryService;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;
import static org.sdd.orchestrator.bpmn.RunStore.missing;

/** Authorize pending decisions and bind a signed handoff to the exact task and revision. */
record RunHumanActions(RunStore runStore, RunTransitions transitions, RunExecutionFactory executions,
                       RunRepairs repairs, BpmnProductService product, RepositoryService repository,
                       JdbcTemplate jdbc, String handoffKey, String requiredRuns, String externalKey) {
    static boolean external(Node node){
        return node!=null && "REQUIRED".equals(node.settings().get("externalApproval"));
    }
    boolean protectedDecision(UUID run, Work work, Bound bound) {
        return Set.of("human.review","human.decide").contains(work.operation())
            && (external(bound.nodes().get(work.activityId())) || work.result().containsKey("handoff") || Arrays.stream(requiredRuns.split(","))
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
            transitions.activeTask(row,item,binding);
            runStore.noClaim(actor,team,id);
            if(handoffKey.isBlank())throw ApiError.invalid("handoff-key-missing");
            if(!transitions.productProfile(actor,team,binding.publication())
                || !Set.of("human.review","human.decide").contains(item.operation())
                || !(item.inputs().get("artifact") instanceof String))throw conflict();
            var node=binding.nodes().get(item.activityId());
            actor.require("approve:"+node.role());
            if(external(node)&&!HandoffProof.independent(handoffKey,externalKey))
                throw ApiError.invalid("external-keys-required");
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
            return transitions.detailIn(actor,team,id);
        });
    }

    public Detail human(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,
                        String artifact,String decision,String feedback,SignedReturn proof){
        Input.rejectKeyMaterial(artifact);Input.rejectKeyMaterial(feedback);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var bound=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,taskId);
            checkHumanWork(w, actor.id(), expectedHash);
            boolean external=external(bound.nodes().get(w.activityId()));
            if(proof!=null){
                if(!"APPROVE".equals(decision)||artifact.isBlank()
                    || !(w.result().get("handoff") instanceof Map<?,?> ticket)
                    || !actor.id().equals(ticket.get("actor"))
                    || !HandoffProof.verify(handoffKey,String.valueOf(ticket.get("challenge")),
                        proof.base(),proof.head(),artifact,proof.issued(),proof.signature(),
                        java.time.Instant.now().getEpochSecond()))throw ApiError.invalid("handoff-invalid-proof");
                if(external&&!HandoffProof.verifyExternal(handoffKey,externalKey,String.valueOf(ticket.get("challenge")),
                    proof.base(),proof.head(),artifact,proof.externalRef(),proof.externalIssued(),
                    proof.externalSignature(),java.time.Instant.now().getEpochSecond()))
                    throw ApiError.invalid("external-approval-required");
                if(!external&&(!proof.externalRef().isEmpty()||!proof.externalSignature().isEmpty()||proof.externalIssued()!=0))
                    throw ApiError.invalid("external-unexpected");
            }else if(protectedDecision(id,w,bound) && !"REJECT".equals(decision) && !"REWORK".equals(decision)){
                throw ApiError.invalid("handoff-required");
            }else if(protectedDecision(id,w,bound) && !artifact.isBlank() && !artifact.equals(w.inputs().get("artifact"))){
                throw ApiError.invalid("handoff-required");
            }
            if(transitions.productProfile(actor,team,bound.publication())){
                runStore.noClaim(actor,team,id);
                if("REPAIR".equals(decision)){
                    if(!artifact.isEmpty()||!feedback.isEmpty()||!product.automaticDispatch()||!"human.review".equals(w.operation()))throw conflict();
                    actor.require("approve:"+bound.nodes().get(w.activityId()).role());
                    var plan=repairs.repairPlan(bound,w,runStore.history(actor,team,id));
                    if(plan==null)throw conflict();
                    repairs.startRepair(actor,team,row,bound,w,plan);
                    return transitions.detailIn(actor,team,id);
                }
                if("human.decide".equals(w.operation())&&!artifact.isBlank()&&!artifact.equals(w.inputs().get("artifact"))&&
                    !BpmnHumanEdit.supported(bound.nodes().get(w.activityId()),bound.nodes().values()))
                    throw ApiError.invalid("bpmn-human-edit-route-not-supported");
                var ctx=transitions.context(actor,team,row,bound,w);
                var targets=feedback.startsWith(StageHandoff.PREFIX)
                    ?BpmnRuntimeRoute.read(repository.getBpmnModel(bound.publication().definitionId()),bound.nodes())
                        .withTargets(ctx.history(),bound.nodes()).handoffTargets().getOrDefault(ctx.node().settings().getOrDefault("artifactType",""),Map.of())
                    :Map.<String,String>of();
                var result=executions.execution(actor,team,id,null,null).human(ctx,actor,artifact,decision,feedback,targets);
                var evidence=new LinkedHashMap<String,Object>(result.evidence());
                if(proof!=null&&external)evidence.put("externalApproval",Map.of(
                    "reference",proof.externalRef(),"issued",proof.externalIssued(),"keySha256",HandoffProof.digest(externalKey)));
                if(proof!=null)evidence.put("ciAttestation",Map.of("proof",proof,
                    "artifactSha256",HandoffProof.digest(artifact),"keySha256",HandoffProof.digest(handoffKey)));
                transitions.finish(actor,team,row,bound,w,result.outputs(),evidence,"PENDING");
            }else{
                actor.require("approve:analyst");
                if(!"human.work".equals(w.operation())||artifact.isBlank()||!decision.isEmpty()||!feedback.isEmpty())throw conflict();
                transitions.finish(actor,team,row,bound,w,Map.of("artifact",artifact),Map.of(),"PENDING");
            }
            return transitions.detailIn(actor,team,id);
        });
    }
    static void checkHumanWork(Work w,String actor,String expectedHash){
        if(!"HUMAN".equals(w.kind())||!actor.equals(w.assignee()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-task-assignee");
        if(!"PENDING".equals(w.state()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-task-not-pending");
        if(!w.inputSha256().equals(expectedHash))throw new ApiError(HttpStatus.CONFLICT,"bpmn-task-input-changed");
    }
}
