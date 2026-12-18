package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import static org.sdd.orchestrator.bpmn.BpmnProductService.withCorrection;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Review cycles, stage handoffs and consolidation. No repository write capability. */
record ProductCollaboration(Config config, ObjectMapper mapper, BpmnProductEvidence evidence,
                            ProductHistory records, ProductAssignments assignments,
                            BpmnAgentExecutor agents, Map<String,ModelPin> modelPins,
                            RunPassport.Activation activation, KaneoTaskExecutor tracker) {
    Result runCollectiveReview(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var key=x.node().operationKey();
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");evidence.validation(history,type,material);
        var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(n));
        var reviews=BpmnCollectiveReview.currentReviews(mapper,evidence,history,type,material,policy);
        if(reviews.size()>=policy.reviewers().size()||!n.role().equals(policy.reviewers().get(reviews.size())))throw blocked();
        Work producer=history.get(evidence.currentIndex(history,type,material));
        boolean focused=policy.reviewers().size()==1&&policy.rounds()==1&&agents.focused();
        var materialDoc=records().json(material);
        Object previous=producer.inputs().get("collective.integrate".equals(producer.operation())?"artifact":"previousRevision");
        var baseline=previous instanceof String prior&&!prior.isBlank()?records().json(prior):mapper.createObjectNode();
        var input=mapper.createObjectNode();
        input.set("artifact",materialDoc);
        var actualFacts=records().factualEvidence(history,type);
        input.set("executionEvidence",mapper.valueToTree(actualFacts));
        if(!agents.practice().document().decisions().isEmpty())input.set("acceptedDependencies",mapper.valueToTree(records().dependencyContent(history,type).stream().map(records()::json).toList()));
        var risk=DeliveryPlan.build(type,input,"VERIFY",agents.practice().version()).risk();
        var decision=EngineeringDecisions.decide(agents.practice(),new EngineeringDecisions.Facts(type,risk,
            EngineeringDecisions.change(materialDoc,baseline),"REVIEW"));
        String proposed=focused?FocusedPolicy.select(mapper,type,n.role(),material,producer):n.role();
        boolean delegated=focused&&EngineeringDecisions.allowed(type,decision.rule().review())&&
            !"collective.integrate".equals(producer.operation())&&proposed.equals(n.role())&&
            !policy.owner().equals(decision.rule().review())&&!StageHandoff.approved(producer);
        final String reviewer=delegated?decision.rule().review():proposed;
        if(policy.owner().equals(reviewer)||!BpmnCollectiveReview.AGENTS.contains(reviewer))throw blocked();
        var ctx=records().collectiveContext(history,type,material);
        var shared=SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),type,activation);
        var routed=agents.practice().document().model(decision.facts(),modelPins,shared!=null&&shared.policy().mcpReads()>0);
        var pin=routed==null?modelPins.get(reviewer):routed;
        if(pin==null)throw blocked();
        Map<String,Object> meta=records().collectiveMeta(type,material,reviewer,policy,history);
        if(!reviewer.equals(n.role()))meta.put("riskSlot",n.role());
        meta.put("decision",decision);
        if(delegated)meta.put("decisionReviewer",reviewer);
        String gate="";
        if(!"BASE".equals(decision.rule().check())){
            var deps=input.path("acceptedDependencies");
            var observation=DecisionChecks.review(x.run(),decision,materialDoc,baseline,deps,meta);
            meta.put("control",observation);
            if(decision.rule().check().endsWith("_GATE")&&!StageHandoff.approved(producer))
                gate=DecisionChecks.blocker(mapper,observation,material,type,reviewer);
        }
        if(baseline.has("nodes")){
            var affected=DecisionChecks.impact(baseline,materialDoc,input.path("acceptedDependencies"));
            meta.put("affectedCount",affected.size());
            meta.put("affectedObjects",affected.stream().limit(32).toList());
        }
        if(focused&&FocusedPolicy.REPORTS.contains(type)){
            String checked=FocusedPolicy.report(mapper,type,reviewer,material,actualFacts,x.run());
            if(gate.isEmpty()&&!"EXPERT".equals(decision.rule().review())&&decision.instruction().isEmpty()&&!decision.fresh()){
            BpmnCollectiveReview.parse(mapper,checked,material,type,reviewer);
            meta.put("opinionSha256",Workflow.hash(checked));
            meta.put("reviewRoute","RULES");
            meta.put("reviewReason","REPORT_EVIDENCE");
            meta.put("verification","LINKS_AND_SANDBOX_COMMIT");
            meta.put("modelCalled",false);
            return result(Map.of("opinion",checked),meta);
            }
        }
        if(!gate.isEmpty()){
            meta.put("opinionSha256",Workflow.hash(gate));
            meta.put("reviewRoute","RULES");
            meta.put("reviewReason","REQUIRED_CHECK");
            meta.put("modelCalled",false);
            return result(Map.of("opinion",gate),meta);
        }
        String factsHash=Workflow.hash(records().encode(new TreeMap<>(actualFacts)));
        meta.put("collectiveFactsSha256",factsHash);
        var reviewMessages=new ArrayList<>(records().collectiveMessages(history,type,material,reviews));
        if(shared!=null&&shared.policy().targeted()&&Set.of("GRAPH","OBJECT").contains(shared.policy().strategy())&&
            Set.of("collective.integrate","agent.rework").contains(producer.operation())){
            Object base=producer.inputs().get("collective.integrate".equals(producer.operation())?"artifact":"previousRevision");
            var delta=base instanceof String raw?IncrementalReview.delta(records().json(raw),records().json(material)):List.of("DOCUMENT");
            if(focused&&delta.contains("DOCUMENT")&&base instanceof String raw)
                delta=IncrementalReview.linkedDelta(records().json(raw),records().json(material));
            if(!delta.isEmpty()){
                meta.put("objectDelta",delta);
                reviewMessages.add(Map.of("kind","REVIEW_DELTA","changedTargets",delta));
            }
        }
        var assignment=CollaborationEngine.assign(mapper,shared,reviewer,reviewMessages);
        var messages=assignment.messages();
        if(shared!=null){
            meta.put("storyContextRevision",shared.revision());
            if(shared.product().available())meta.put("productSnapshot",shared.product().digest());
            meta.put("opinionContextKey",shared.opinionKey(mapper));
        }
        JsonNode conversation=mapper.valueToTree(messages);
        // Exclude only the new receipt ID of a peer opinion. Keep the entire signed text,
        // all human decisions and integration hashes in the reuse key.
        if(shared!=null&&"COMPACT".equals(shared.policy().mode()))
            for(var row:conversation)if("CURRENT_PEER_OPINION".equals(row.path("kind").asText()))
                ((com.fasterxml.jackson.databind.node.ObjectNode)row).remove("taskId");
        String conversationHash=Workflow.hash(conversation.toString());
        meta.put("conversationSha256",conversationHash);
        // An unchanged signed revision remains bound to its original review set in every memory mode.
        String approvedSource=IncrementalReview.approvedSource(evidence,history,producer,reviews,material);
        if(approvedSource.isEmpty()&&StageHandoff.approved(producer)&&
            (!StageHandoff.entries(evidence.meta(producer)).isEmpty()||history.stream().anyMatch(w->
                "collective.plan".equals(w.operation())&&"COMPLETE".equals(w.state())&&type.equals(evidence.type(w))&&material.equals(w.inputs().get("artifact")))))
            throw ApiError.invalid("bpmn-approved-review-mismatch");
        boolean incremental=shared!=null&&"COMPACT".equals(shared.policy().mode())&&shared.policy().targeted()
            &&shared.policy().verify()&&assignment.checks().isEmpty()&&"collective.integrate".equals(producer.operation())
            &&("implementation-plan".equals(type)||Set.of("GRAPH","OBJECT").contains(shared.policy().strategy()));
        boolean partial=shared!=null&&"OBJECT".equals(shared.policy().strategy())&&shared.policy().targeted()
            &&shared.policy().verify()&&shared.policy().reuse()&&Set.of("collective.integrate","agent.rework").contains(producer.operation());
        var reviewFacts=new LinkedHashMap<String,Object>(actualFacts);
        var method=evidence.meta(producer).at("/inference/methodResult");
        if(method.path("artifactSha256").asText().equals(Workflow.hash(material))&&
            !method.path("next").asText().equals("REVIEW")){
            // Keep the full diagnostics in the receipt. Forward only unresolved checks.
            var gaps=mapper.createArrayNode();
            for(var step:method.path("steps"))if(step.path("missing").asInt()>0)gaps.add(step);
            if(!gaps.isEmpty()&&gaps.toString().length()<=2048)reviewFacts.put("methodObservations",gaps);
        }
        if(!decision.instruction().isEmpty()){
            reviewFacts.put("requiredReviewFocus",decision.instruction());
            reviewFacts.put("structuralObservations",meta.get("control"));
        }
        boolean enabled=decision.instruction().isEmpty()&&!decision.fresh()&&!"EXPERT".equals(decision.rule().review())&&(shared==null||shared.policy().reuse());
        String layout=IncrementalReview.layoutKey(material);
        String reason=enabled?"FIRST":"DISABLED";
        // Both paths require identical dependencies, policy and pinned role/model/context.
        // A new producer still gets a distinct completed review receipt, without claiming a fresh model invocation.
        for(int i=history.size()-1;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!"collective.review".equals(w.operation())||!type.equals(evidence.type(w)))continue;
            if(!enabled&&approvedSource.isEmpty())break;
            var m=evidence.meta(w);
            if(!reviewer.equals(m.path("role").asText()))continue;
            if(approvedSource.isEmpty()&&decision.enabled()&&
               (!decision.rule().id().equals(m.at("/decision/rule/id").asText())||
                !decision.digest().equals(m.at("/decision/digest").asText())))continue;
            boolean same=material.equals(w.inputs().get("artifact"));
            boolean formatOnly=!same&&shared!=null&&assignment.checks().isEmpty()&&w.inputs().get("artifact") instanceof String prior
                &&(layout.equals(IncrementalReview.layoutKey(prior))||focused&&CheckedRevision.equivalent(prior,material));
            // Report the closest eligible predecessor, even if older candidates also fail.
            boolean nearest="FIRST".equals(reason);
            if(!approvedSource.isEmpty()&&!approvedSource.equals(w.taskId()))continue;
            String mismatch=null;
            if(!same&&!incremental&&!formatOnly&&!partial)mismatch="SCOPE";
            else if(!policy.canonical().equals(m.path("collectivePolicy").asText()))mismatch="POLICY";
            else if(!mapper.valueToTree(meta.get("dependencyHashes")).equals(m.path("dependencyHashes"))||
                !mapper.valueToTree(meta.get("dependencyRevisions")).equals(m.path("dependencyRevisions")))mismatch="DEPENDENCIES";
            else if((same||formatOnly)&&!w.taskId().equals(approvedSource)&&!conversationHash.equals(m.path("conversationSha256").asText()))mismatch="DISCUSSION";
            else if(!factsHash.equals(m.path("collectiveFactsSha256").asText()))mismatch="EVIDENCE";
            else if(routed!=null&&!pin.profile().equals(m.path("modelProfile").asText())||!pin.revision().equals(m.path("modelRevision").asText())||!pin.sha256().equals(m.path("modelSha256").asText()))mismatch="MODEL";
            else if(!agents.roleHash(reviewer).equals(m.path("roleSha256").asText()))mismatch="ROLE";
            else if(!ctx.contextId().toString().equals(m.path("contextId").asText()))mismatch="KNOWLEDGE";
            else if(approvedSource.isEmpty()&&shared!=null&&!shared.product().digest().equals(m.path("productSnapshot").asText()))mismatch="MEMORY";
            else if(approvedSource.isEmpty()&&shared!=null&&!meta.get("opinionContextKey").equals(m.path("opinionContextKey").asText(m.path("storyContextRevision").asText())))mismatch="MEMORY";
            if(mismatch!=null){
                if(nearest)reason=mismatch;
                continue;
            }
            if(nearest)reason=formatOnly?"FINDINGS":List.of("DOCUMENT").equals(meta.get("objectDelta"))?"GLOBAL":"NO_INDEPENDENT";
            if(!same){
                if(focused&&partial&&!assignment.checks().isEmpty()&&"collective.integrate".equals(producer.operation())
                    &&producer.inputs().get("artifact") instanceof String base&&base.equals(w.inputs().get("artifact"))
                    &&CheckedRevision.proven(mapper,evidence.meta(producer),m,w.taskId(),reviewer,type,
                        value(w.result(),"opinion"),base,material,assignment.checks())){
                    var receipt=new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,Workflow.hash(material),reviewer,
                        "Проверено автоматически. Исправлены только пробелы в указанных заголовках.",List.of());
                    com.fasterxml.jackson.databind.node.ObjectNode answer=mapper.valueToTree(receipt);
                    var rows=answer.putArray("checks");
                    for(var issue:assignment.checks())rows.addObject().put("id",issue.id()).put("status","VERIFIED")
                        .put("reason","Заголовок совпал с предложением. Остальные поля проверены.");
                    var verified=CollaborationEngine.verify(mapper,answer.toString(),assignment.checks());
                    String carried=verified.opinion();
                    BpmnCollectiveReview.parse(mapper,carried,material,type,reviewer);
                    for(String field:List.of("modelProfile","modelRevision","modelSha256","roleSha256","contextId"))
                        meta.put(field,m.path(field).asText());
                    meta.put("inference",Map.of("checks",verified.checks()));
                    meta.put("modelCalled",false);
                    meta.put("opinionSha256",Workflow.hash(carried));
                    meta.put("reusedOpinionTaskId",w.taskId());
                    meta.put("reviewRoute","EXACT");
                    ObjectReviewLedger.attach(mapper,meta,carried,material,type,reviewer);
                    return result(Map.of("opinion",carried),meta);
                }
                Set<String> changes;
                if(formatOnly){
                    String raw=value(w.result(),"opinion");
                    if(!Workflow.hash(raw).equals(m.path("opinionSha256").asText())||!m.path("inference").path("checks").isEmpty()||
                        !BpmnCollectiveReview.parse(mapper,raw,(String)w.inputs().get("artifact"),type,reviewer).findings().isEmpty())continue;
                    changes=Set.of("JSON_LAYOUT");
                }else changes=incremental?IncrementalReview.carry(mapper,evidence,producer,w,reviews,material,reviewer):Set.of();
                if(changes.isEmpty()){
                    if(partial){
                        var kept=IncrementalReview.partial(mapper,evidence,history,producer,w,material,reviewer,assignment.checks());
                        if(!kept.isEmpty()){
                            meta.put("retainedOpinionTaskId",w.taskId());
                            meta.put("retainedObjects",kept);
                            reviewFacts.put("retainedObjects",kept);
                            reason="OBJECT_DELTA";
                            break;
                        }
                    }
                    continue;
                }
                var receipt=new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,Workflow.hash(material),reviewer,
                    formatOnly?"Содержание не изменилось. Сохранено заключение без замечаний.":"Без нового вызова модели. Ранее замечаний не было. Локальная правка независимого пункта проверяется автором замечания.",List.of());
                String carried=mapper.valueToTree(receipt).toString();
                BpmnCollectiveReview.parse(mapper,carried,material,type,reviewer);
                for(String field:List.of("modelProfile","modelRevision","modelSha256","roleSha256","contextId"))
                    meta.put(field,m.path(field).asText());
                meta.put("opinionSha256",Workflow.hash(carried));
                meta.put("reusedOpinionTaskId",w.taskId());
                meta.put("unaffectedChanges",changes);
                meta.put("reviewRoute",formatOnly?"LAYOUT":"INDEPENDENT");
                meta.put("priorArtifactSha256",m.path("artifactSha256").asText());
                ObjectReviewLedger.attach(mapper,meta,carried,material,type,reviewer);
                return result(Map.of("opinion",carried),meta);
            }
            String raw=value(w.result(),"opinion");BpmnCollectiveReview.parse(mapper,raw,material,type,reviewer);
            if(!Workflow.hash(raw).equals(m.path("opinionSha256").asText()))throw blocked();
            var old=records().decodeOpinionMeta(w);old.remove("agentRetryHistory");old.putAll(meta);
            old.put("reusedOpinionTaskId",w.taskId());
            old.put("reviewRoute","REPLAY");
            ObjectReviewLedger.attach(mapper,old,raw,material,type,reviewer);
            return result(Map.of("opinion",raw),old);
        }
        if(!approvedSource.isEmpty())throw ApiError.invalid("bpmn-approved-review-mismatch");
        if(focused&&Set.of("agent.rework","collective.integrate").contains(producer.operation())&&
            producer.inputs().get("agent.rework".equals(producer.operation())?"previousRevision":"artifact") instanceof String parent){
            var retained=meta.get("retainedObjects") instanceof Map<?,?> m?
                m.keySet().stream().map(String::valueOf).collect(java.util.stream.Collectors.toSet()):Set.<String>of();
            var impact=ReviewScope.changes(mapper,records().json(parent),records().json(material),retained);
            impact.put("reason",reason);
            reviewFacts.put("impact",impact);
            meta.put("impact",impact);
        }
        meta.put("reviewReason",reason);
        if(focused)meta.put("assignedReviewer",reviewer);
        meta.put("reviewRoute",!assignment.checks().isEmpty()?"AUTHOR":meta.containsKey("retainedObjects")?"DELTA":"FULL");
        if(focused&&!assignment.checks().isEmpty()&&"collective.integrate".equals(producer.operation())
            &&producer.inputs().get("artifact") instanceof String prior){
            var fields=CheckedRevision.fields(records().json(prior),records().json(material),assignment.checks());
            reviewFacts.put("changedFieldsByIssue",fields);
            meta.put("changedFieldsByIssue",fields);
        }
        if(routed!=null)reviewFacts.put("_selectedModel",routed);
        var candidate=agents.collectiveOpinion(reviewer,type,x.story(),config.service(),ctx.contextId(),material,ctx.story(),
            pin.revision(),pin.sha256(),records().dependencyContent(history,type),withCorrection(x,reviewFacts),messages,"",shared,assignment.checks());
        meta.putAll(inferenceMeta(candidate,reviewer));meta.put("modelProfile",pin.profile());meta.put("opinionSha256",candidate.sha256());
        meta.put("receivedOpinionTaskIds",messages.stream().map(m->m.get("taskId")).toList());
        ObjectReviewLedger.attach(mapper,meta,candidate.content(),material,type,reviewer);
        return result(Map.of("opinion",candidate.content()),meta);
    }

    Result runStageReceive(Context x){
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String task=value(in,"task");
        if(history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&type.equals(evidence.type(w))&&
            Set.of("kaneo.task.pick","kaneo.task.create").contains(w.operation())&&task.equals(w.result().get("taskId"))))throw blocked();
        var entries=StageHandoff.accepted(evidence,history,type);
        return result(Map.of("count",Integer.toString(entries.size())),Map.of("artifactType",type,"incoming",entries));
    }

    Result runStageRegister(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact"),policy=BpmnCollectiveReview.policyOf(n);
        var validation=evidence.validation(history,type,material);
        int index=evidence.currentIndex(history,type,material);
        var owner=history.get(index);
        var m=new LinkedHashMap<>(artifactMeta(type,material,""));
        m.put("producerTaskId",owner.taskId());
        m.put("validationTaskId",validation.taskId());
        m.put("collectivePolicy",policy);
        if(!StageHandoff.approved(owner))return result(Map.of("route","REVIEW"),m);
        var prior=history.subList(0,index);
        // A failed validation can bring an unreviewed document to a human editor.
        if(prior.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"collective.plan".equals(w.operation())&&
            type.equals(evidence.type(w))&&material.equals(w.inputs().get("artifact"))))
            return result(Map.of("route","REVIEW"),m);
        m.put("planTaskId",evidence.signedPlan(history,type,material,policy).taskId());
        m.put("stageHandoffs",StageHandoff.entries(evidence.meta(owner)));
        return result(Map.of("route","FINAL"),m);
    }

    Result runCollectivePlan(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");
        var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(n));
        var round=BpmnCollectiveReview.round(mapper,evidence,history,type,material,policy);
        var meta=records().collectiveMeta(type,material,policy.owner(),policy,history);
        meta.put("reviewTaskIds",round.reviews().stream().map(Work::taskId).toList());
        meta.put("issues",round.issues());meta.put("rootCauses",DeliveryPlan.groups(round.issues()));meta.put("integrationRounds",round.integrations());meta.put("maxRounds",policy.rounds());
        meta.put("adaptiveDepth",round.limit());meta.put("decisionReturn",round.decisionReturn());
        meta.put("routingReason",BpmnCollectiveReview.reason(round));
        meta.put("progressChecked",true);meta.put("actionRepeatChecked",true);
        if(!round.canIntegrate()){
            var pending=BpmnCollectiveReview.decisions(mapper,evidence,history,round);
            var remaining=pending.stream().filter(issue->!StageHandoff.covered(evidence,round,issue)).toList();
            if(remaining.size()<pending.size()){
                meta.put("stageHandoffs",StageHandoff.entries(evidence.meta(round.producer())));
                meta.put("routingReason","Итоговые решения владельца учтены. Переданные замечания получат исполнители выбранных этапов.");
            }
            meta.put("decisions",remaining);
        }
        meta.put("actionable",round.issues().stream().filter(f->!"QUESTION".equals(f.severity())).count());
        meta.put("openIssues",round.issues().size());meta.put("blockingIssues",round.issues().stream().filter(f->"BLOCKER".equals(f.severity())).count());
        return result(Map.of("reviewAction",round.canIntegrate()?"INTEGRATE":"HUMAN"),meta);
    }

    Result runCollectiveIntegrate(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");
        var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(n));
        var round=BpmnCollectiveReview.round(mapper,evidence,history,type,material,policy);
        if(!round.canIntegrate()||!policy.owner().equals(n.role()))throw blocked();
        var ctx=records().collectiveContext(history,type,material);assignments.verifyAssignment(x,ctx.taskId(),policy.owner(),type);
        var pin=modelPins.get(policy.owner());if(pin==null)throw blocked();
        String feedback=BpmnCollectiveReview.feedback(mapper,material,round.issues());
        // The ordinary PATCH transport and all existing protection/size checks remain authoritative.
        Map<String,String> settings=new LinkedHashMap<>();settings.put("artifactType",type);
        if(n.settings().containsKey("maxOutputTokens"))settings.put("maxOutputTokens",n.settings().get("maxOutputTokens"));
        if(n.settings().containsKey("developerTests"))settings.put("developerTests",n.settings().get("developerTests"));
        var adapter=new Node(n.activityId(),Kind.AGENT,policy.owner(),"agent.rework",1,Map.of(),Map.of(),n.instruction(),settings,"EXISTING");
        var ownerFacts=new LinkedHashMap<>(records().factualEvidence(history,type));
        ownerFacts.put("priorOwnerContext",records().collectiveMessages(history,type,material,List.of()));
        var candidate=agents.execute(adapter,x.story(),config.service(),ctx.contextId(),Map.of("task",ctx.taskId(),"previousRevision",material,
            "feedback",feedback,"context",ctx.contextId().toString()),records().dependencyContent(history,type),records().locks(history,type),
            pin.revision(),pin.sha256(),withCorrection(x,ownerFacts),ctx.story(),round.issues(),SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),type,activation));
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,candidate.content(),policy.owner()));
        meta.putAll(inferenceMeta(candidate,policy.owner()));meta.put("collectivePolicy",policy.canonical());
        meta.put("collectiveBaseSha256",Workflow.hash(material));meta.put("producerTaskId",round.producer().taskId());
        meta.put("peerReviewTaskIds",round.reviews().stream().map(Work::taskId).toList());meta.put("issues",round.issues());meta.put("rootCauses",DeliveryPlan.groups(round.issues()));
        meta.put("integrationRound",round.integrations()+1);
        meta.put("engineering",Engineering.audit(mapper,candidate.content(),records().dependencyContent(history,type),x.run()));
        return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),meta);
    }

    Result runAgentReview(Context x){
        var n=x.node();
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");evidence.validation(history,"requirements",material);
        var ctx=records().reviewContext(history);var pin=modelPins.get(n.role());if(pin==null)throw blocked();
        // Reuse only an exact opinion, under the same role, pinned model and pinned knowledge context.
        var prior=BpmnPeerReview.latest(mapper,evidence,history,material).get(n.role());
        if(prior!=null){
            var m=evidence.meta(prior);
            if(pin.revision().equals(m.path("modelRevision").asText())&&pin.sha256().equals(m.path("modelSha256").asText())&&
                ctx.contextId().toString().equals(m.path("contextId").asText())&&agents.roleHash(n.role()).equals(m.path("roleSha256").asText())){
                Map<String,Object> meta=new LinkedHashMap<>(records().decodeOpinionMeta(prior));
                meta.remove("agentRetryHistory");
                meta.put("reusedOpinionTaskId",prior.taskId());
                return result(Map.of("opinion",prior.result().get("opinion")),meta);
            }
        }
        var exchange=BpmnPeerReview.exchange(mapper,evidence,history,material,n.role());
        var answer=agents.advise(n.role(),x.story(),config.service(),ctx.contextId(),material,ctx.story(),pin.revision(),pin.sha256(),"",exchange,SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),"requirements",activation));
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta("requirements",material,n.role()));
        meta.putAll(inferenceMeta(answer,n.role()));meta.put("opinionSha256",answer.sha256());
        meta.put("receivedOpinionTaskIds",exchange.stream().map(row->row.get("taskId")).filter(Objects::nonNull).distinct().toList());
        return result(Map.of("opinion",answer.content()),meta);
    }

    Result runReviewPlan(Context x){
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");evidence.validation(history,type,material);
        var reviews=BpmnPeerReview.requireBoth(mapper,evidence,history,material);
        var producer=history.get(evidence.currentIndex(history,type,material));
        var findings=BpmnPeerReview.actionable(mapper,evidence,reviews,material,records().locks(history,type));
        boolean integrate=BpmnPeerReview.mayIntegrate(producer,evidence)&&!findings.isEmpty();
        return result(Map.of("reviewAction",integrate?"INTEGRATE":"HUMAN"),Map.of("artifactType",type,"artifactSha256",Workflow.hash(material),
            "reviewTaskIds",reviews.values().stream().map(Work::taskId).toList(),"actionable",findings.size(),"boundedIntegration",true));
    }

    Result runAgentIntegrate(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");evidence.validation(history,type,material);
        var producer=history.get(evidence.currentIndex(history,type,material));
        if(!BpmnPeerReview.mayIntegrate(producer,evidence))throw blocked();
        var reviews=BpmnPeerReview.requireBoth(mapper,evidence,history,material);
        var locks=records().locks(history,type);
        var findings=BpmnPeerReview.actionable(mapper,evidence,reviews,material,locks);
        if(findings.isEmpty())throw blocked();
        var ctx=records().reviewContext(history);tracker.verifyTask(x.run(),ctx.taskId(),"analyst",type);
        var pin=modelPins.get("analyst");if(pin==null)throw blocked();
        String raw=mapper.createObjectNode().put("schemaVersion","sdd-review-1").set("remarks",mapper.valueToTree(findings)).toString();
        String feedback=BpmnReviewFeedback.bind(mapper,raw,material,"team-review","team-review");
        var adapter=new Node(n.activityId(),Kind.AGENT,"analyst","agent.rework",1,Map.of(),Map.of(),
            "Устрани только обоснованные замечания цифровых архитектора и QA. Не меняй бизнес-смысл без основания. Если замечание спорное, оставь документ без этой правки; человек увидит заключение. Не меняй защищённый человеческий текст.",
            Map.of("artifactType","requirements"),"EXISTING");
        var candidate=agents.execute(adapter,x.story(),config.service(),ctx.contextId(),Map.of("task",ctx.taskId(),"previousRevision",material,
            "feedback",feedback,"context",ctx.contextId().toString()),records().dependencyContent(history,type),locks,pin.revision(),pin.sha256(),withCorrection(x,Map.of("_reviewItems",BpmnPeerReview.reviewItems(mapper,reviews,material,locks))),ctx.story(),null,SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),type,activation));
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,candidate.content(),"analyst"));
        meta.putAll(inferenceMeta(candidate,"analyst"));meta.put("peerReviewTaskIds",reviews.values().stream().map(Work::taskId).toList());
        meta.put("peerReviewBaseSha256",Workflow.hash(material));meta.put("actionable",findings.size());
        meta.put("engineering",Engineering.audit(mapper,candidate.content(),records().dependencyContent(history,"requirements"),x.run()));
        return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),meta);
    }


    private Map<String,Object> inferenceMeta(BpmnAgentExecutor.Candidate candidate,String role){
        return Map.of("modelProfile",candidate.inference().getOrDefault("selectedProfile",modelPins.get(role).profile()),"modelRevision",candidate.modelRevision(),"modelSha256",candidate.modelSha256(),
            "roleSha256",candidate.roleSha256(),"contextId",candidate.contextId().toString(),"inference",candidate.inference());
    }

    @Override public String toString(){return "ProductCollaboration";}
}
