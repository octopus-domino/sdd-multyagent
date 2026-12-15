package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.sdd.orchestrator.bpmn.RunStore.conflict;

/** Re-route a failed review to one compatible producer and require a subsequent validation. */
record RunRepairs(RunStore runStore, RunTransitions transitions, JdbcTemplate jdbc, ObjectMapper mapper,
                  RuntimeService runtime, TaskService tasks, RepositoryService repository, BpmnProductService product) {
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
    TechnicalRepair.Plan repairPlan(Bound bound,Work w,List<Work> items){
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
    void startRepair(Access.Identity actor,String team,Instance row,Bound bound,Work w,TechnicalRepair.Plan plan){
        var target=repairNode(bound.nodes(),bound.nodes().get(w.activityId()));
        var task=transitions.activeTask(row,w,bound);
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
        transitions.synchronize(actor,team,row,bound);
    }
}
