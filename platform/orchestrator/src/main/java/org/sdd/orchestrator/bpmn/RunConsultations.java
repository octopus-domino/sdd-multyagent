package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;

/** Bind consultations to their actor and immutable task inputs before applying feedback. */
record RunConsultations(RunStore runStore, RunTransitions transitions, RunExecutionFactory executions,
                        BpmnProductService product, JdbcTemplate jdbc) {
    private record ConsultationCall(BpmnProductService.Context context,Consultation existing,List<Map<String,Object>> conversation){}
    private BpmnProductService.Context consultationContext(Access.Identity actor,String team,UUID id,String task,String hash){
        var row=runStore.instance(actor.scope(),team,id);var b=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,task);
        Node n=b.nodes().get(w.activityId());
        if(!transitions.productProfile(actor,team,b.publication())||n==null||n.kind()!=Kind.HUMAN||!Set.of("human.review","human.decide").contains(n.operationKey())||
            (BpmnCollectiveReview.policyOf(n).isBlank()?
                !b.nodes().values().stream().anyMatch(x->"agent.review".equals(x.operationKey()))||!"requirements".equals(n.settings().get("artifactType"))||!Set.of("analyst","architect","qa").contains(n.role()):
                !BpmnProductOperations.artifactType(n.settings().get("artifactType")))||
            !actor.id().equals(w.assignee())||!actor.id().equals(product.assignments().get(n.role()))||
            !"PENDING".equals(w.state())||!w.inputSha256().equals(hash))throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        actor.require("approve:"+n.role());transitions.activeTask(row,w,b);
        return transitions.context(actor,team,row,b,w);
    }
    public List<Consultation> consultations(Access.Identity actor,String team,UUID id,String task,String hash){
        return runStore.scoped(actor,team,()->{
            consultationContext(actor,team,id,task,hash);
            return runStore.consultationRows(actor,team,id,task,hash);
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
        var call=runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var ctx=consultationContext(actor,team,id,task,hash);
            String recipient=BpmnTeamDiscussion.recipient(ctx.node(),targetRole,teamDiscussion);
            var rows=runStore.consultationRows(actor,team,id,task,hash);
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
            runStore.noClaim(actor,team,id);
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
            var answer=executions.execution(actor,team,id,null,null).consult(call.context(),actor,question,call.conversation(),recipient,teamDiscussion);
            Map<String,Object> meta=Map.of("modelRevision",answer.modelRevision(),"modelSha256",answer.modelSha256(),
                "roleSha256",answer.roleSha256(),"contextId",answer.contextId().toString(),"responseSha256",answer.sha256(),"inference",answer.inference(),
                "mode",teamDiscussion?"TEAM_DISCUSSION":"CONSULTATION","inputConsultationIds",call.conversation().stream().map(r->r.get("id")).filter(Objects::nonNull).toList());
            return runStore.scoped(actor,team,()->{
                runStore.lockTeam(actor,team);
                int changed=jdbc.update("""
                    UPDATE orchestration.bpmn_consultation SET state='COMPLETE',answer=?,evidence=CAST(? AS jsonb),updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND id=? AND actor=? AND state='CLAIMED'
                    """,answer.content(),runStore.encode(meta),actor.scope(),team,id,task,requestId,actor.id());
                if(changed!=1)throw conflict();
                return runStore.consultationRows(actor,team,id,task,hash).stream().filter(r->r.id().equals(requestId)).findFirst().orElseThrow(RunStore::missing);
            });
        }catch(RuntimeException failure){
            String code=BpmnDispatchPolicy.failureCode(failure);
            return runStore.scoped(actor,team,()->{
                runStore.lockTeam(actor,team);
                jdbc.update("""
                    UPDATE orchestration.bpmn_consultation SET state='UNKNOWN',evidence=CAST(? AS jsonb),updated_at=now()
                    WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND id=? AND actor=? AND state='CLAIMED'
                    """,runStore.encode(Map.of("failureCode",code)),actor.scope(),team,id,task,requestId,actor.id());
                return runStore.consultationRows(actor,team,id,task,hash).stream().filter(r->r.id().equals(requestId)).findFirst().orElseThrow(RunStore::missing);
            });
        }
    }
    /** Convert the owner's actual synthesis into a real rework decision, with immutable provenance.
     * No model call or external write is performed in this transaction. Flowable schedules the existing rework route. */
    public Detail applyDiscussion(Access.Identity actor,String team,UUID id,String task,String hash,UUID ownerAnswer){
        return runStore.scoped(actor,team,()->{
            runStore.lockTeam(actor,team);
            var ctx=consultationContext(actor,team,id,task,hash);
            runStore.noClaim(actor,team,id);
            String material=(String)ctx.input().get("artifact");
            var round=BpmnTeamDiscussion.completedRound(runStore.consultationRows(actor,team,id,task,hash),
                BpmnTeamDiscussion.roles(ctx.node()),ownerAnswer,Workflow.hash(material));
            var synthesis=round.getLast();
            String feedback="Учти итог реального командного обсуждения по текущей редакции. Вопрос: "+synthesis.question()+
                "\nСинтез ответственного "+synthesis.role()+":\n"+synthesis.answer()+
                "\nНе меняй защищённый человеческий текст и не принимай неподтверждённые решения за человека.";
            if(feedback.length()>24000)throw ApiError.invalid("bpmn-discussion-feedback-limit");
            Input.rejectKeyMaterial(feedback);
            var row=runStore.instance(actor.scope(),team,id);var b=runStore.bound(actor.scope(),team,row.publicationId());var w=runStore.work(actor.scope(),team,id,task);
            var result=executions.execution(actor,team,id,null,null).human(ctx,actor,"","REWORK",feedback);
            var meta=new LinkedHashMap<>(result.evidence());
            meta.put("discussionTurnIds",round.stream().map(r->r.id().toString()).toList());
            meta.put("discussionAnswerSha256",Workflow.hash(synthesis.answer()));
            meta.put("discussionArtifactSha256",Workflow.hash(material));
            transitions.finish(actor,team,row,b,w,result.outputs(),meta,"PENDING");
            return transitions.detailIn(actor,team,id);
        });
    }

    @Override public String toString(){return "RunConsultations";}
}
