package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.task.api.Task;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;

/** Explicit authority for engine transitions. Implemented solely by the transactional facade. */
interface RunTransitions {
    boolean productProfile(Access.Identity actor,String team,Publication pub);
    Task activeTask(Instance row,Work work,Bound bound);
    Detail detailIn(Access.Identity actor,String team,UUID id);
    Publication publish(Access.Identity actor,String team,UUID draftId,int expected,UUID id,Map<UUID,Integer> versions,Publication source);
    void synchronize(Access.Identity actor,String team,Instance row,Bound bound);
    BpmnProductService.Context context(Access.Identity actor,String team,Instance row,Bound bound,Work w);
    void finish(Access.Identity actor,String team,Instance row,Bound bound,Work work,Map<String,Object> output,Map<String,Object> evidence,String state);
}
