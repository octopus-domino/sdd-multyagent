package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;

/** Owns claim acquisition, leases, dispatch, stored answers and recovery after unknown outcomes. */
record RunDispatch(RunStore runStore, RunTransitions transitions, RunExecutionFactory executions,
                   BpmnProductService product, KaneoStoryProvider kaneo, JdbcTemplate jdbc, ObjectMapper mapper) {
    private record Claim(BpmnProductService.Context context,UUID token,int attempt,String operation,boolean productMode){}
    /** Operator dispatch is retained for diagnostics and explicitly manual product profiles. */
    public Detail dispatch(Access.Identity actor,String team,UUID id,String taskId,String expectedHash){
        actor.require("process:edit");
        return dispatchInternal(actor,team,id,taskId,expectedHash,false);
    }
    private Detail dispatchInternal(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean automatic){
        var ready=new Ready(id,taskId,expectedHash,null,null,"manual");
        var claim=reserve(actor,team,List.of(ready),automatic).getFirst();
        return executeClaim(actor,team,id,taskId,expectedHash,claim);
    }

    // One transaction takes all leases or none. Capture history only after all branch claims have been fenced.
    private List<Claim> reserve(Access.Identity actor,String team,List<Ready> batch,boolean automatic){
        UUID id=batch.getFirst().run();
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var row=runStore.instance(actor.scope(),team,id);
            var bound=runStore.bound(actor.scope(),team,row.publicationId());
            boolean productMode=transitions.productProfile(actor,team,bound.publication());
            if(automatic&&(!productMode||!product.automaticDispatch())||!automatic&&productMode&&product.automaticDispatch())throw conflict();
            if(productMode)runStore.noClaim(actor,team,id);
            var work=new ArrayList<Work>();
            for(var ready:batch){
                if(!id.equals(ready.run()))throw conflict();
                var w=runStore.work(actor.scope(),team,id,ready.task());
                if(!Set.of("SERVICE","AGENT").contains(w.kind())||!RuntimeAdmission.WORKER.equals(w.assignee())
                    ||(!productMode&&!"kaneo.story.read".equals(w.operation()))
                    ||!"PENDING".equals(w.state())||!w.inputSha256().equals(ready.inputHash()))throw conflict();
                transitions.activeTask(row,w,bound);
                work.add(w);
            }
            if(work.size()>1&&(!automatic||!ParallelWork.independent(work.stream().map(w->bound.nodes().get(w.activityId())).toList())))
                return List.<Claim>of();
            var tokens=new ArrayList<UUID>();
            for(int i=0;i<work.size();i++){
                var w=work.get(i);
                tokens.add(UUID.randomUUID());
                int changed=jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET state='CLAIMED',actor=?,updated_at=now(),
                    claim_token=?,lease_until=now()+interval '30 minutes',attempt_count=attempt_count+1,failure_code=NULL
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='PENDING' AND next_attempt_at<=now()
                    """,actor.id(),tokens.get(i),actor.scope(),team,id,w.taskId());
                if(changed!=1)throw conflict();
            }
            var claims=new ArrayList<Claim>();
            for(int i=0;i<work.size();i++){
                var w=work.get(i);
                claims.add(new Claim(transitions.context(actor,team,row,bound,w),
                    tokens.get(i),w.attempts()+1,w.operation(),productMode));
            }
            return List.copyOf(claims);
        });
    }
    private Detail executeClaim(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,Claim claim){
        try{
            var input=claim.context();
            var result=claim.productMode()?executions.execution(actor,team,id,taskId,claim.token()).dispatch(input):new BpmnProductService.Result(kaneo.execute(team,input.story(),input.input()),Map.of(),false);
            if(RecoveryPolicy.of(claim.operation())==RecoveryPolicy.GENERATE&&!result.waiting())
                saveAnswer(actor,team,id,taskId,claim,expectedHash,result);
            return runStore.scoped(actor,team,()->{
                runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var bound=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,taskId);
                if(!ownsClaim(actor,team,id,taskId,claim.token())||!w.inputSha256().equals(expectedHash))throw conflict();
                if(result.waiting()){
                    if(!"git.pr.await".equals(w.operation())||!result.outputs().isEmpty())throw conflict();
                    int changed=jdbc.update("""
                        UPDATE orchestration.bpmn_work_order SET state='PENDING',result_data=CAST(? AS jsonb),
                        updated_at=now(),claim_token=NULL,lease_until=NULL,attempt_count=0,next_attempt_at=now()+interval '15 seconds'
                        WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=?
                        """,runStore.encode(BpmnProductRuntimeSupport.storedResult(Map.of(),result.evidence())),actor.scope(),team,id,taskId,claim.token());
                    if(changed!=1)throw conflict();
                }else transitions.finish(actor,team,row,bound,w,result.outputs(),result.evidence(),"CLAIMED");
                return transitions.detailIn(actor,team,id);
            });
        }catch(RunPassport.BudgetPause pause){
            return runStore.scoped(actor,team,()->{
                runStore.lockTeam(actor,team);
                int changed=jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET state='PENDING',updated_at=now(),claim_token=NULL,lease_until=NULL,
                    attempt_count=attempt_count-1,failure_code=?,next_attempt_at='infinity'
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED' AND claim_token=?
                    """,pause.code,actor.scope(),team,id,taskId,claim.token());
                if(changed!=1)throw conflict();
                return transitions.detailIn(actor,team,id);
            });
        }catch(RuntimeException failure){
            // Only completed local rejections or explicitly read-only operations may be replayed.
            boolean retry;
            String code,audit;
            if(failure instanceof ModelResponseProcessor.Rejected rejected){
                var current=claim.context().history().stream().filter(w->taskId.equals(w.taskId())).findFirst().orElseThrow();
                boolean correctable=BpmnAgentRetry.correct(current,BpmnAgentRetry.Policy.read(claim.context().node().settings()),rejected);
                String probeFailure="";
                if(correctable){
                    try{executions.preflight(actor,team,id);}
                    catch(RuntimeException offline){probeFailure=BpmnDispatchPolicy.failureCode(offline);}
                }
                retry=correctable&&probeFailure.isEmpty();
                var diagnostic=new LinkedHashMap<>(rejected.diagnostic);
                if(!probeFailure.isEmpty())diagnostic.put("preflight",probeFailure);
                code=BpmnDispatchPolicy.failureCode(rejected.error);
                audit=runStore.encode(BpmnAgentRetry.rejection(current.result(),claim.attempt(),code,expectedHash,diagnostic,retry));
            }else{
                code=validationFailure(claim,failure);
                var current=claim.context().history().stream().filter(w->taskId.equals(w.taskId())).findFirst().orElse(null);
                boolean network=claim.productMode()&&current!=null&&BpmnAgentRetry.retryNetwork(current,code);
                retry=network||BpmnDispatchPolicy.readOnly(claim.operation())&&BpmnDispatchPolicy.retry(claim.operation(),claim.attempt(),failure);
                audit=network?runStore.encode(BpmnAgentRetry.rejection(current.result(),claim.attempt(),code,expectedHash,Map.of(),true)):null;
            }
            runStore.scoped(actor,team,()->{
                runStore.lockTeam(actor,team);
                if(retry&&BpmnAgentRetry.confirmedNetwork(code)&&
                    (!ownsClaim(actor,team,id,taskId,claim.token())||runStore.checkpoint(actor,team,id,taskId)!=null))
                    throw conflict();
                jdbc.update("""
                    UPDATE orchestration.bpmn_work_order SET state=?,updated_at=now(),claim_token=NULL,lease_until=NULL,
                    assembly=CASE WHEN ? AND COALESCE(assembly->>'protocol','parts-1')='parts-1'
                        AND (assembly->>'filled')::int=(assembly->>'total')::int
                        AND assembly->>'pages' IS NULL THEN NULL ELSE assembly END,failure_code=?,result_data=COALESCE(CAST(? AS jsonb),result_data),next_attempt_at=now()+make_interval(secs=>?)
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
        runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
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
        var ready=runStore.scoped(actor,team,()->jdbc.query("""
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
        if(ready.size()>1){
            var peers=ready.stream().filter(r->r.run().equals(ready.getFirst().run())).toList();
            if(peers.size()>1&&peers.size()<=ParallelWork.WIDTH){
                var claims=reserve(actor,team,peers,true);
                if(!claims.isEmpty()){
                    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(peers.size())){
                        var tasks=new ArrayList<java.util.concurrent.CompletableFuture<Void>>();
                        for(int i=0;i<peers.size();i++){
                            var r=peers.get(i);
                            var claim=claims.get(i);
                            tasks.add(java.util.concurrent.CompletableFuture.runAsync(()->{
                                try{executeClaim(actor,team,r.run(),r.task(),r.inputHash(),claim);}
                                catch(ApiError persisted){/* Each branch has its own outcome and recovery. */}
                            },pool));
                        }
                        java.util.concurrent.CompletableFuture.allOf(tasks.toArray(java.util.concurrent.CompletableFuture[]::new)).join();
                    }
                    return;
                }
            }
        }
        var batch=BpmnProcessRuntime.independent(ready);
        if(batch.isEmpty())return;
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(batch.size())){
            var futures=batch.stream().map(r->java.util.concurrent.CompletableFuture.runAsync(()->{
                try{dispatchInternal(actor,team,r.run(),r.task(),r.inputHash(),true);}
                catch(ApiError expected){/* dispatchInternal persisted the failure. */}
            },pool)).toList();
            java.util.concurrent.CompletableFuture.allOf(futures.toArray(java.util.concurrent.CompletableFuture[]::new)).join();
        }
    }

    List<Map<String,Object>> attempts(Access.Identity actor,String team,UUID id,String task,int offset){
        actor.require("process:edit");
        if(offset<0)throw conflict();
        return runStore.scoped(actor,team,()->jdbc.query("""
            SELECT event::text FROM orchestration.bpmn_work_order w,
              LATERAL jsonb_array_elements(w.attempt_log) WITH ORDINALITY AS e(event,n)
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?
            ORDER BY n LIMIT 51 OFFSET ?
            """,(rs,n)->runStore.decode(rs.getString(1)),actor.scope(),team,id,task,offset));
    }
    private void saveAnswer(Access.Identity actor,String team,UUID id,String task,Claim claim,String hash,BpmnProductService.Result result){
        String body=runStore.encode(result);
        var envelope=runStore.encode(Map.of("operation",claim.context().operation().toString(),"input",hash,
            "payload",body,"sha256",Workflow.hash(body)));
        runStore.scoped(actor,team,()->{
            if(jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET recovery_checkpoint=CAST(? AS jsonb)
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND input_sha256=? AND state='CLAIMED'
                AND claim_token=? AND lease_until>now() AND recovery_checkpoint IS NULL
                """,envelope,actor.scope(),team,id,task,hash,claim.token())!=1)throw conflict();
            return null;
        });
    }
    private BpmnProductService.Result restoreAnswer(Access.Identity actor,String team,UUID id,String task,Claim claim,String hash){
        var saved=runStore.decode(runStore.scoped(actor,team,()->runStore.checkpoint(actor,team,id,task)));
        if(!hash.equals(saved.get("input"))||!claim.context().operation().toString().equals(saved.get("operation"))
            ||!(saved.get("payload") instanceof String payload)||!Workflow.hash(payload).equals(saved.get("sha256")))throw conflict();
        return mapper.convertValue(runStore.decode(payload),BpmnProductService.Result.class);
    }
    public Detail reconcile(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean publishDocument){
        return recoverService(actor,team,id,taskId,expectedHash,publishDocument,Repair.READ,-1);
    }
    Detail recoverService(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,boolean publishDocument,Repair mode,int expectedAttempt){
        actor.require("process:edit");
        var claim=runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var b=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,taskId);
            if(!transitions.productProfile(actor,team,b.publication())||!"UNKNOWN".equals(w.state())||!w.inputSha256().equals(expectedHash)||"HUMAN".equals(w.kind()))throw conflict();
            boolean saved=runStore.checkpoint(actor,team,id,taskId)!=null;
            if(!RecoveryPolicy.view(w,saved,"").actions().contains(mode))throw conflict();
            if(mode!=Repair.READ){
                if(w.attempts()!=expectedAttempt)throw conflict();
                runStore.noConsultation(actor,team,id);
                if(!Integer.valueOf(0).equals(jdbc.queryForObject("""
                    SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=?
                    AND task_id<>? AND state IN ('CLAIMED','UNKNOWN')
                    """,Integer.class,actor.scope(),team,id,taskId)))throw conflict();
            }
            if(mode==Repair.READ&&Set.of("kaneo.task.publish","kaneo.task.completePr").contains(w.operation())!=publishDocument)
                throw ApiError.invalid("bpmn-document-confirm");
            transitions.activeTask(row,w,b);
            UUID token=UUID.randomUUID();
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='CLAIMED',actor=?,updated_at=now(),claim_token=?,
                  lease_until=now()+interval '30 minutes',attempt_count=attempt_count+1
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='UNKNOWN'
                """,actor.id(),token,actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();
            var ctx=transitions.context(actor,team,row,b,w);
            if(Set.of("artifact.validate","kaneo.task.create","kaneo.task.createMany").contains(w.operation())){
                var old=EffectJournal.event(ctx.operation(),"BEFORE_"+mode,Objects.toString(w.failureCode(),"unknown"),actor.id());
                RunExecutionFactory.appendEffects(jdbc,actor,team,id,taskId,token,runStore.encode(List.of(old)));
            }
            return new Claim(ctx,token,w.attempts()+1,w.operation(),true);
        });
        try{
            var service=executions.execution(actor,team,id,taskId,claim.token());
            var result=switch(mode){
                case READ -> service.reconcile(claim.context());
                case VALIDATE -> service.revalidate(claim.context());
                case CARDS -> service.resumeCards(claim.context());
                case RESTORE -> restoreAnswer(actor,team,id,taskId,claim,expectedHash);
                case RESUME,TEST -> service.resume(claim.context());
            };
            return runStore.scoped(actor,team,()->{
                runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var b=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,taskId);
                if(!ownsClaim(actor,team,id,taskId,claim.token())||!expectedHash.equals(w.inputSha256()))throw conflict();
                if(result.waiting()){
                    if(!"git.pr.await".equals(w.operation()))throw conflict();
                    jdbc.update("""
                        UPDATE orchestration.bpmn_work_order SET state='PENDING',claim_token=NULL,lease_until=NULL,
                        attempt_count=0,failure_code=NULL,updated_at=now(),next_attempt_at=now()+interval '15 seconds'
                        WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND claim_token=?
                        """,actor.scope(),team,id,taskId,claim.token());
                    return transitions.detailIn(actor,team,id);
                }
                transitions.finish(actor,team,row,b,w,result.outputs(),result.evidence(),"CLAIMED");return transitions.detailIn(actor,team,id);
            });
        }catch(RuntimeException failure){
            runStore.scoped(actor,team,()->{runStore.lockTeam(actor,team);jdbc.update("""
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
        return retryAgent(actor,team,id,taskId,expectedHash,reason,rebuild,null);
    }
    Detail retryAgent(Access.Identity actor,String team,UUID id,String taskId,String expectedHash,String reason,boolean rebuild,Integer restoreAttempt){
        actor.require("process:edit");
        Work observed=runStore.scoped(actor,team,()->{
            var work=runStore.work(actor.scope(),team,id,taskId);
            if(restoreAttempt!=null&&(restoreAttempt!=work.attempts()||!BpmnAgentRetry.canRestore(work)))throw conflict();
            if(!"AGENT".equals(work.kind())||!"UNKNOWN".equals(work.state())||!expectedHash.equals(work.inputSha256())
                ||runStore.checkpoint(actor,team,id,taskId)!=null)throw conflict();
            return work;
        });
        executions.preflight(actor,team,id);
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var b=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,taskId);
            if(restoreAttempt!=null)runStore.noConsultation(actor,team,id);
            if(w.attempts()!=observed.attempts()||!Objects.equals(w.failureCode(),observed.failureCode()))throw conflict();
            if(runStore.checkpoint(actor,team,id,taskId)!=null)throw conflict();
            var policy=BpmnAgentRetry.Policy.read(b.nodes().get(w.activityId()).settings());
            if(!transitions.productProfile(actor,team,b.publication())||!product.automaticDispatch()||!expectedHash.equals(w.inputSha256())||
                !(restoreAttempt!=null?BpmnAgentRetry.canRestore(w):rebuild?BpmnAgentRetry.canRebuild(w,policy):BpmnAgentRetry.allowed(w,policy)))throw conflict();
            transitions.activeTask(row,w,b);
            Integer others=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND task_id<>? AND state IN ('CLAIMED','UNKNOWN')",Integer.class,actor.scope(),team,id,taskId);
            if(!Integer.valueOf(0).equals(others))throw conflict();
            String audit=runStore.encode(restoreAttempt!=null?BpmnAgentRetry.restore(w,policy,actor.id(),restoreAttempt):rebuild?BpmnAgentRetry.rebuild(w,policy,actor.id()):BpmnAgentRetry.record(w,actor.id(),reason,policy));
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='PENDING',actor=?,updated_at=now(),
                    result_data=CAST(? AS jsonb),next_attempt_at=now(),failure_code=NULL
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='UNKNOWN' AND claim_token IS NULL
                """,actor.id(),audit,actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();return transitions.detailIn(actor,team,id);
        });
    }
    /** Expired claims are fenced; no external write is reissued by this endpoint. */
    public Detail recover(Access.Identity actor,String team,UUID id,String taskId){
        actor.require("process:edit");
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);var row=runStore.instance(actor.scope(),team,id);var b=runStore.bound(actor.scope(),team,row.publicationId());
            var w=runStore.work(actor.scope(),team,id,taskId);transitions.activeTask(row,w,b);
            int changed=jdbc.update("""
                UPDATE orchestration.bpmn_work_order SET state='UNKNOWN',actor=?,updated_at=now(),
                  claim_token=NULL,lease_until=NULL,failure_code='bpmn-claim-expired'
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                  AND (lease_until<=now() OR (lease_until IS NULL AND updated_at<now()-interval '30 minutes'))
                """,actor.id(),actor.scope(),team,id,taskId);
            if(changed!=1)throw conflict();return transitions.detailIn(actor,team,id);
        });
    }
}
