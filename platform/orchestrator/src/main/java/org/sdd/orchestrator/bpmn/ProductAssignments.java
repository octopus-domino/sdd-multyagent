package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Resolves the latest valid task binding before checking its assignee. */
record ProductAssignments(BpmnProductEvidence evidence, ProductHistory records, KaneoTaskExecutor tracker) {
    PlanTasks.Stage assignment(Context x,String handle,String expectedType){
        var history=x.history();
        for(int i=history.size()-1;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!handle.equals(w.result().get("taskId")))continue;
            String type=evidence.type(w);
            if(!expectedType.isEmpty()&&!expectedType.equals(type))continue;
            if("kaneo.task.pick".equals(w.operation())){
                var stage=PlanTasks.select(x.run(),type,records().json(value(w.inputs(),"taskIds")));
                if(!stage.handle().equals(handle))throw blocked();
                return stage;
            }
            if("kaneo.task.create".equals(w.operation())){
                String role=evidence.meta(w).path("task").path("role").asText();
                if(role.isBlank())throw blocked();
                return new PlanTasks.Stage(type,role,handle,List.of(handle));
            }
        }
        throw blocked();
    }

    void verifyAssignment(Context x,String task,String role,String type){
        var stage=assignment(x,task,type);
        if(!role.equals(stage.role()))throw blocked();
        tracker.verifyStage(x.run(),stage);
    }

    @Override public String toString(){return "ProductAssignments";}
}
