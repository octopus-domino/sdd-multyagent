package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductService.*;
import org.sdd.orchestrator.bpmn.BpmnProductService.Result;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Publish checked Git revisions and require fresh build evidence for pull requests. */
record ProductDelivery(Config config, ObjectMapper mapper, BpmnProductEvidence evidence,
                       ProductHistory records, ProductAssignments assignments,
                       BpmnGitHubExecutor git, BpmnSandboxExecutor sandbox, KaneoTaskExecutor tracker,
                       EffectJournal effects, RunPassport.Activation activation, Map<String,String> projectMemory,
                       java.util.function.Function<BuildModules.Module,BuildModules.Unit> loadModule) {
    private String resource(){
        return (activation==null?projectMemory:activation.policy()).getOrDefault("sandboxResource","standard");
    }
    private Map<String,String> openSpec(Context x){
        var accepted=evidence.accepted(x.history());
        for(String type:BpmnOpenSpec.DESIGN){
            var value=accepted.get(type);if(value==null)throw blocked();
            evidence.requireAccepted(x.history(),type,value.content());
        }
        return new BpmnOpenSpec(mapper,config.service()).render(x.run(),x.story(),accepted);
    }
    private Map<String,String> requireOpenSpec(Context x,String commit){
        var files=openSpec(x);
        git.verifyOpenSpec(commit,files);return files;
    }
    Map<String,String> stage(UUID id,List<Work> history,String type,String material){
        var completed=new TreeMap<String,String>();
        var acceptedByType=evidence.accepted(history);
        for(var w:history){
            if(!"COMPLETE".equals(w.state()))continue;
            if("kaneo.task.publish".equals(w.operation())||"kaneo.task.completePr".equals(w.operation())){
                var prior=evidence.meta(w);
                String key=prior.path("artifactType").asText();
                var accepted=acceptedByType.get(key);
                if(accepted!=null&&accepted.sha256().equals(prior.path("artifactSha256").asText()))completed.put(key,accepted.content());
            }
        }
        completed.put(type,material);
        var doc=StageDocument.create(mapper,id,config.service(),type,completed);
        return git.publishDocument(id,doc);
    }
    Result runGitCheckout(Context x, boolean reconcile){
        var in=x.input();
        var history=x.history();
        var accepted=evidence.accepted(history);
        for(String required:Set.of("requirements","implementation-plan","architecture","architecture-model","api","test-plan","contract-tests")){
            var artifact=accepted.get(required);if(artifact==null)throw blocked();
            evidence.requireAccepted(history,required,artifact.content());
        }
        var specs=openSpec(x);
        var validation=BpmnOpenSpecCli.admitted().validate(x.run(),specs);
        var checkout=git.prepareOpenSpec(x.run(),x.operation(),value(in,"baseSha"),specs,reconcile);
        Map<String,String> digests=new TreeMap<>();specs.forEach((path,content)->digests.put(path,Workflow.hash(content)));
        return result(Map.of("repoRef",checkout.repository(),"branch",checkout.branch(),"headSha",checkout.headSha()),
            Map.of("openSpecChange",BpmnOpenSpec.changeId(x.run()),"openSpecFiles",digests,"openSpecCommit",checkout.headSha(),
            "openSpecValidation",validation,"openSpecPath","https://github.com/"+checkout.repository()+"/tree/"+checkout.headSha()+"/"+BpmnOpenSpec.root(x.run())));
    }

    Result runGitCommit(Context x, boolean reconcile, boolean resume){
        var in=x.input();
        var history=x.history();
        String changes=value(in,"changes"),tests=value(in,"tests");
        evidence.requireAccepted(history,"code",changes);evidence.requireAccepted(history,"automated-tests",tests);
        var specs=requireOpenSpec(x,value(in,"baseSha"));
        String sha=(reconcile||resume&&!git.atBase(x.run(),value(in,"branch"),value(in,"baseSha")))?git.reconcileCommit(x.run(),x.operation(),value(in,"branch"),value(in,"baseSha"),changes,tests):git.commit(x.run(),x.operation(),value(in,"branch"),value(in,"baseSha"),changes,tests);
        git.verifyOpenSpec(sha,specs);
        return result(Map.of("headSha",sha),Map.of("codeSha256",Workflow.hash(changes),"testsSha256",Workflow.hash(tests),"openSpecChange",BpmnOpenSpec.changeId(x.run())));
    }

    Result runGitPrUpsert(Context x, boolean reconcile){
        var n=x.node();
        var in=x.input();
        var history=x.history();
        String prTask=assignments.assignment(x,value(in,"taskId"),"code").prReference(x.story());
        if("REQUIRED".equals(n.settings().get("checkedCommit"))){
            String sha=value(in,"headSha");
            Work commit=records().verifiedCommit(history,sha);
            Work tested=history.stream().filter(w->"COMPLETE".equals(w.state())&&"sandbox.test".equals(w.operation())&&
                sha.equals(evidence.meta(w).path("commitSha").asText())).reduce((a,b)->b).orElseThrow(ProductData::blocked);
            var receipt=evidence.meta(tested).path("receipt");
            if(!"PASS".equals(tested.result().get("verdict"))||!"PASS".equals(receipt.path("status").asText())||
                !sha.equals(receipt.path("commitSha").asText())||!x.run().toString().equals(receipt.path("runId").asText())||
                !Objects.equals(tested.result().get("receipt"),receipt.path("receiptId").asText()))throw blocked();
            var pr=git.upsertChecked(x.run(),prTask,value(in,"branch"),sha,
                evidence.meta(commit).path("codeSha256").asText(),evidence.meta(commit).path("testsSha256").asText(),receipt.path("receiptId").asText(),reconcile);
            return result(Map.of("prRef",Integer.toString(pr.number()),"headSha",pr.headSha()),
                Map.of("url",pr.url(),"headSha",pr.headSha(),"verifiedReceipt",receipt.path("receiptId").asText(),"ownerRole","developer"));
        }
        var pr=reconcile?git.reconcilePull(x.run(),prTask,value(in,"branch"),value(in,"headSha")):git.upsert(x.run(),prTask,value(in,"branch"),value(in,"headSha"));
        return result(Map.of("prRef",Integer.toString(pr.number()),"headSha",pr.headSha()),Map.of("url",pr.url(),"headSha",pr.headSha()));
    }

    Result runSandboxTest(Context x, boolean reconcile, boolean resume){
        var n=x.node();
        var in=x.input();
        var history=x.history();
        String sha=value(in,"artifact");
        if("REQUIRED".equals(n.settings().get("commitFirst")))records().verifiedCommit(history,sha);
        else if(history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"git.pr.upsert".equals(w.operation())&&sha.equals(w.result().get("headSha"))))throw blocked();
        String snapshot=Workflow.hash(x.run()+"|"+sha);
        requireOpenSpec(x,sha);
        var exactFiles=git.readFiles(sha);
        var modules=BuildModules.parse((activation==null?projectMemory:activation.policy()).get("buildModules"));
        var proofs=BuildModules.run(modules,new BuildModules.Unit(sha,exactFiles),
            config.sandboxImageId()+"|"+config.admissionPolicySha256()+"|"+resource(),loadModule,(module,unit,digest)->{
                UUID root=BpmnProductRuntimeSupport.operationId(x.run(),"module|"+digest);
                String prior=effects.last(root,"MODULE_ID");
                UUID moduleKey=prior.isEmpty()?root:UUID.fromString(prior);
                if(resume)moduleKey=sandbox.next(root,moduleKey,x.run(),digest);
                if(!reconcile)effects.append(root,"MODULE_ID",moduleKey.toString());
                BpmnSandboxExecutor.Evidence proof;
                try{proof=sandbox.reconcile(moduleKey,x.run(),digest,unit.commit(),unit.files());}
                catch(ApiError missing){
                    if(reconcile||!"tool-http-404".equals(missing.code()))throw missing;
                    proof=sandbox.execute(moduleKey,x.run(),digest,unit.commit(),unit.files(),false,resource());
                }
                return new BuildModules.Proof(module.name(),digest,proof.receiptId(),proof.status());
            });
        if(!proofs.isEmpty()&&!"PASS".equals(proofs.getLast().status()))
            return result(Map.of("receipt",proofs.getLast().receiptId(),"verdict","FAIL"),
                Map.of("commitSha",sha,"modules",proofs,"failedModule",proofs.getLast().name()));
        String latest=effects.last(x.operation(),"SANDBOX_ID");
        UUID sandboxKey=latest.isEmpty()?x.operation():UUID.fromString(latest);
        if(resume)sandboxKey=sandbox.next(x.operation(),sandboxKey,x.run(),snapshot);
        if(!reconcile)effects.append(x.operation(),"SANDBOX_ID",sandboxKey.toString());
        var checked=reconcile?sandbox.reconcile(sandboxKey,x.run(),snapshot,sha,exactFiles)
            :sandbox.execute(sandboxKey,x.run(),snapshot,sha,exactFiles,false,resource());
        effects.append(sandboxKey,"VERIFIED",checked.status());
        var resultMeta=new LinkedHashMap<String,Object>();
        resultMeta.put("commitSha",sha);resultMeta.put("receipt",checked.summary());
        if(!proofs.isEmpty())resultMeta.put("modules",proofs);
        if(exactFiles.containsKey(BpmnGitHubExecutor.UI_TEST)){
            resultMeta.put("browserSuite",BpmnGitHubExecutor.UI_TEST);
            if("PASS".equals(checked.status())){
                resultMeta.put("verifiedWidths",List.of(360,1280));
                resultMeta.put("verifiedCases",records().json(exactFiles.get(BpmnGitHubExecutor.UI_TEST)).path("cases").findValuesAsText("id"));
            }
        }
        var accepted=evidence.accepted(history);
        var code=accepted.get("code");
        var tests=accepted.get("automated-tests");
        var plan=accepted.get("test-plan");
        var commit=history.stream().filter(w->"git.commit".equals(w.operation())&&"COMPLETE".equals(w.state())).reduce((a,b)->b);
        if(code!=null&&tests!=null&&plan!=null&&commit.isPresent()&&sha.equals(commit.get().result().get("headSha"))&&
            code.sha256().equals(evidence.meta(commit.get()).path("codeSha256").asText())&&
            tests.sha256().equals(evidence.meta(commit.get()).path("testsSha256").asText())&&
            plan.equals(evidence.accepted(history.subList(0,history.indexOf(commit.get()))).get("test-plan"))){
            var browser=mapper.valueToTree(resultMeta).path("verifiedCases");
            var ids=new TreeSet<String>();
            browser.forEach(id->ids.add(id.asText()));
            resultMeta.put("codeSha256",evidence.meta(commit.get()).path("codeSha256").asText());
            resultMeta.put("testsSha256",tests.sha256());
            resultMeta.put("planSha256",plan.sha256());
            resultMeta.put("methodCount",checked.testMethods().size());
            resultMeta.put("nonPassingMethods",checked.testMethods().values().stream().filter(v->!"PASS".equals(v)).count());
            resultMeta.put("caseExecution",TestEvidence.match(records().json(tests.content()),exactFiles,checked.testMethods(),ids));
        }
        return result(Map.of("receipt",checked.receiptId(),"verdict",checked.status()),resultMeta);
    }

    Result runGitPrAwait(Context x){
        var in=x.input();
        var history=x.history();
        String pr=value(in,"prRef"),sha=value(in,"headSha");
        var reviewed=git.review(x.run(),Integer.parseInt(pr),sha);
        if("WAITING".equals(reviewed.decision()))return new Result(Map.of(),Map.of("waiting",reviewed.feedback()),true);
        if("APPROVE".equals(reviewed.decision())&&history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"sandbox.test".equals(w.operation())&&sha.equals(evidence.meta(w).path("commitSha").asText())&&"PASS".equals(w.result().get("verdict"))))throw blocked();
        return result(Map.of("decision",reviewed.decision(),"feedback",reviewed.feedback()),Map.of("commitSha",sha,"acceptanceMode",config.github().acceptance().name()));
    }

    Result runKaneoTaskCompletePr(Context x, boolean reconcile){
        var in=x.input();
        var history=x.history();
        String pr=value(in,"prRef"),sha=value(in,"headSha");evidence.prAccepted(history,pr,sha);
        var latest=git.review(x.run(),Integer.parseInt(pr),sha);if(!"APPROVE".equals(latest.decision()))throw blocked();
        var stage=assignments.assignment(x,value(in,"taskId"),"code");
        String accepted="PR "+pr+" · "+sha+" · "+config.github().acceptance().name();
        String rev=tracker.updateStage(x.run(),x.operation(),stage,accepted,Workflow.hash(accepted),false,reconcile);
        var code=evidence.accepted(history).get("code");if(code==null)throw blocked();
        return result(Map.of("taskRevision",rev,"resultRef",accepted),Map.of("commitSha",sha,"artifactType","code","artifactSha256",code.sha256(),
            "kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty(),"gitDocument",stage(x.run(),history,"code",code.content())));
    }

    Result runProductReady(Context x){
        var history=x.history();
        evidence.completeProduct(history);
        return result(Map.of("package","Подтверждённые артефакты и PR проекта "+config.service(),"verdict","READY"),Map.of("scope","RELEASE_PREPARATION_ONLY","acceptanceMode",config.github().acceptance().name()));
    }

    @Override public String toString(){return "ProductDelivery";}
}
