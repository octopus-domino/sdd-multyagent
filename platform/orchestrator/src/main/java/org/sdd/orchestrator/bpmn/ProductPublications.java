package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Publish accepted stage documents and reconcile tracker updates. */
record ProductPublications(BpmnProductEvidence evidence, ProductAssignments assignments, ProductDelivery delivery,
                           KaneoTaskExecutor tracker) {
    Map<String,String> publishCompleted(UUID id,List<Work> history,BpmnArtifactJournal.Revision revision){
        var accepted=evidence.accepted(history).get(revision.type());
        if(accepted==null||!accepted.sourceTaskId().equals(revision.sourceTaskId())||
            !accepted.sha256().equals(revision.sha256()))throw blocked();
        evidence.requireAccepted(history,revision.type(),accepted.content());
        return delivery.stage(id,history,revision.type(),accepted.content());
    }
    Result runKaneoTaskPublish(Context x, boolean reconcile){
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");evidence.requireAccepted(history,type,material);
        if("code".equals(type))throw blocked(); // PR is the only closure of implementation.
        var stage=assignments.assignment(x,value(in,"taskId"),type);
        String revision=tracker.updateStage(x.run(),x.operation(),stage,material,Workflow.hash(material),false,reconcile);
        // Reconciliation first confirms Kaneo, then checks the immutable Git paths before writing.
        var receipt=new LinkedHashMap<String,Object>(artifactMeta(type,material,""));
        receipt.put("kaneoTaskIds",stage.cards());
        receipt.put("stageOnly",stage.cards().isEmpty());
        receipt.put("gitDocument",delivery.stage(x.run(),history,type,material));
        return result(Map.of("taskRevision",revision,"resultRef",material),receipt);
    }

    Result runKaneoTaskRework(Context x, boolean reconcile){
        var in=x.input();
        String revision=value(in,"revision");
        if(!revision.matches("[a-f0-9]{40}|[a-f0-9]{64}"))revision=Workflow.hash(revision);
        var stage=assignments.assignment(x,value(in,"taskId"),"");
        return result(Map.of("taskRevision",tracker.updateStage(x.run(),x.operation(),stage,value(in,"feedback"),revision,true,reconcile)),
            Map.of("kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
    }
}
