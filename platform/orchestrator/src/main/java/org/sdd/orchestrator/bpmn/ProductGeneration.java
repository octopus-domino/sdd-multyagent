package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Apply a verified human edit or produce a candidate from pinned facts and feedback. */
record ProductGeneration(Config config, ObjectMapper mapper, BpmnProductEvidence evidence, ProductHistory records,
                         ProductAssignments assignments, BpmnAgentExecutor agents, Map<String,ModelPin> modelPins,
                         RunPassport.Activation activation) {
    TechnicalRepair.Plan technicalPlan(List<Work> history,String type,String raw){
        try{
            int current=evidence.currentIndex(history,type,raw);
            Work source=history.get(current);
            if(!Set.of("agent.execute","agent.rework","collective.integrate","agent.integrate").contains(source.operation())
                ||evidence.meta(source).path("humanEditApplied").asBoolean())return null;
            // Do not reopen an existing human decision, or repeat a repair in this stage.
            for(var item:history)if("agent.rework".equals(item.operation())&&"COMPLETE".equals(item.state())&&
                type.equals(evidence.type(item))&&evidence.meta(item).has("technicalRepair"))return null;
            for(int i=history.size()-1;i>current;i--){
                Work w=history.get(i);
                if(!"COMPLETE".equals(w.state()))continue;
                if(!"artifact.validate".equals(w.operation())||!"FAIL".equals(w.result().get("verdict"))||
                   !raw.equals(w.inputs().get("artifact"))||!type.equals(evidence.type(w)))return null;
                var meta=evidence.meta(w);
                var deps=evidence.dependencies(history,type);
                if(!mapper.valueToTree(evidence.hashes(deps)).equals(meta.path("dependencies"))||
                   !evidence.revisions(deps).equals(evidence.revisions(evidence.dependencies(history.subList(0,i),type))))return null;
                return TechnicalRepair.plan(mapper,raw,meta.path("receipt"),deps.size(),records().locks(history,type));
            }
        }catch(RuntimeException unsupported){return null;}
        return null;
    }
    Result runAgentExecute(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var key=x.node().operationKey();
        var in=x.input();
        var history=x.history();
        assignments.verifyAssignment(x,value(in,"task"),n.role(),type);
        if("agent.rework".equals(key)&&BpmnHumanEdit.reference(mapper,value(in,"feedback"))){
            // The authored BPMN already routes REWORK -> Kaneo -> rework -> validate.
            // This admitted provider mode applies a real human proposal, not a model result.
            var applied=BpmnHumanEdit.resolve(mapper,evidence,history,type,value(in,"previousRevision"),
                value(in,"feedback"),config.humans(),records().locks(history,type));
            var proposal=applied.proposal();
            Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,proposal.artifact(),proposal.role()));
            m.put("humanEditApplied",true);m.put("humanEditAuthor",proposal.actor());m.put("humanEditSourceTaskId",applied.sourceTaskId());
            m.put("humanEditBaseSha256",proposal.baseSha256());m.put("changedTargets",proposal.changedTargets());
            m.put("executionMode","EXACT_HUMAN_EDIT_NO_MODEL");
            m.put("engineering",Engineering.audit(mapper,proposal.artifact(),records().dependencyContent(history,type),x.run()));
            return result(Map.of("artifact",proposal.artifact(),"outcome","COMPLETED"),m);
        }
        UUID ctx=UUID.fromString(value(in,"context"));
        ModelPin pin=modelPins.get(n.role());if(pin==null)throw blocked();
        String originalStory=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.story.read".equals(w.operation()))
            .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        var facts=new LinkedHashMap<>(records().factualEvidence(history,type));
        if("agent.rework".equals(key)){
            String before=value(in,"previousRevision"),feedback=value(in,"feedback");
            var scope=BpmnReviewFeedback.read(mapper,feedback,before);
            if(TechnicalRepair.ACTOR.equals(scope.actor())){
                var plan=technicalPlan(history,type,before);
                if(plan==null||!feedback.equals(plan.feedback(mapper,before,n.role())))throw blocked();
                if(plan.local()){
                    var content=plan.apply(mapper,before,"{\"fixes\":[null]}",scope,records().locks(history,type),type);
                    var m=new LinkedHashMap<String,Object>(artifactMeta(type,content,n.role()));
                    m.put("technicalRepair",Map.of("source",plan.hash(),"rules",List.of("UI-SUITE")));
                    m.put("executionMode","UI_SUITE_NORMALIZE_NO_MODEL");
                    m.put("changedTargets",List.of(BrowserSuite.TARGET));
                    m.put("engineering",Engineering.audit(mapper,content,records().dependencyContent(history,type),x.run()));
                    return result(Map.of("artifact",content,"outcome","COMPLETED"),m);
                }
                facts.put("technicalRepair",plan);
            }
            var answers=HumanDecisionLedger.messages(history,type,feedback);
            if(!answers.isEmpty())facts.put("previousHumanAnswers",answers);
            // A human return creates a new producer. Bind the prior review to the actual return input.
            for(int i=history.size()-1;i>=0;i--){
                Work prior=history.get(i);
                if(!"COMPLETE".equals(prior.state())||!type.equals(evidence.type(prior)))continue;
                if("artifact.validate".equals(prior.operation()))break;
                if(!"collective.plan".equals(prior.operation()))continue;
                if("HUMAN".equals(prior.result().get("reviewAction"))&&value(in,"previousRevision").equals(prior.inputs().get("artifact"))){
                    var plan=evidence.meta(prior);
                    if(plan.path("issues").isArray()){
                        var all=new LinkedHashMap<DecisionConsolidation.Source,BpmnCollectiveReview.Issue>();
                        for(String keyName:List.of("issues","decisions"))for(var item:plan.path(keyName)){
                            var issue=mapper.convertValue(item,BpmnCollectiveReview.Issue.class);
                            all.putIfAbsent(DecisionConsolidation.source(issue),issue);
                        }
                        facts.put("_reviewItems",List.copyOf(all.values()));
                    }
                    if(plan.path("decisions").isArray()&&plan.path("issues").isArray()){
                        var packet=DecisionConsolidation.prepare(
                            List.of(mapper.convertValue(plan.path("decisions"),BpmnCollectiveReview.Issue[].class)),
                            List.of(mapper.convertValue(plan.path("issues"),BpmnCollectiveReview.Issue[].class)));
                        facts.put("remainingTeamIssues",IncrementalReview.forAuthor(packet.technical()));
                        facts.put("decisionContext",packet.questions());
                    }else facts.put("remainingTeamIssues",plan.path("issues"));
                }
                break;
            }
        }
        var dependencies=records().dependencyContent(history,type);
        var candidate=agents.execute(n,x.story(),config.service(),ctx,in,dependencies,records().locks(history,type),pin.revision(),pin.sha256(),BpmnProductService.withCorrection(x,facts),originalStory,null,SharedStoryContext.snapshot(mapper,evidence,history,ctx,type,activation));
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,candidate.content(),n.role()));m.put("modelProfile",candidate.inference().getOrDefault("selectedProfile",pin.profile()));m.put("modelRevision",candidate.modelRevision());m.put("modelSha256",candidate.modelSha256());m.put("roleSha256",candidate.roleSha256());m.put("contextId",ctx.toString());m.put("inference",candidate.inference());
        if(facts.get("technicalRepair") instanceof TechnicalRepair.Plan repair)
            m.put("technicalRepair",Map.of("source",repair.hash(),"rules",repair.edits().stream().map(TechnicalRepair.Edit::rule).distinct().toList()));
        m.put("engineering",Engineering.audit(mapper,candidate.content(),dependencies,x.run()));
        return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),m);
    }
}
