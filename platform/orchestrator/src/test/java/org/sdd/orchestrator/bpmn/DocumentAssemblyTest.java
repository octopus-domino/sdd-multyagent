package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.junit.jupiter.api.Test;

class DocumentAssemblyTest {
    private final ObjectMapper json=new ObjectMapper();
    private static class Store implements DocumentAssembly.Store{
        String raw,problem;
        public void issue(String path,String type,int length){problem=path+" "+type+" "+length;}
        public String load(){return raw;}
        public void save(String s){raw=s;}
    }
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    private ObjectNode request(){
        var body=json.createObjectNode();
        var rows=body.putArray("messages");
        rows.addObject().put("role","system").put("content","root");
        rows.addObject().put("role","user").put("content","{}");
        return body;
    }
    private ObjectNode skeleton(String type,int count){
        var doc=json.createObjectNode().put("stepId",type).put("schemaVersion","1.0").put("summary","summary");
        doc.putObject("files");
        var nodes=doc.putArray("nodes");
        for(int i=0;i<count;i++){
            var row=nodes.addObject().put("id","OBJ_"+i).put("kind","TASK").put("title","Title");
            row.putArray("links").add("REQ_A");
            row.putObject("statement").put("$part","Describe "+i);
        }
        return doc;
    }
    private ObjectNode source(){
        var data=json.createObjectNode();
        data.putObject("sharedStory").put("decision","pinned");
        var nodes=data.putArray("acceptedDependencies").addObject().putArray("nodes");
        for(String id:List.of("REQ_A","REQ_B","AC_A")){
            var row=nodes.addObject().put("id",id).put("kind",id.startsWith("AC")?"CRITERION":"REQUIREMENT").put("statement",id);
            var links=row.putArray("links");
            if(id.startsWith("AC"))links.add("REQ_A");
        }
        return data;
    }
    private DocumentAssembly.Reply reply(String content){return new DocumentAssembly.Reply(content,"revision","a".repeat(64));}
    private DocumentAssembly.Result run(DocumentAssembly engine,String type,String key){
        return engine.run(request(),source(),key,type,false,BpmnArtifactProtection.Locks.empty(),"role","agent.execute",new HashMap<>());
    }
    @Test void apiPagesRememberTargetsOutsideTheTailAndIgnoreUnfinishedStrings(){
        String start="""
            {"openapi":"3.0.3","paths":{"/sample":[{"$ref":"#/components/schemas/Result"},
            {"$ref":"#/components/schemas/Error"},{"$ref":"#/components/schemas/Error"}]},
            "components":{"schemas":{"Result":{"description":"
            """.stripTrailing()+"x".repeat(2200);
        var packet=json.createObjectNode();
        DocumentAssembly.apiIndex(json,start,packet);
        check(packet.path("pendingRefs").equals(json.createArrayNode().add("#/components/schemas/Error")));
        check(packet.path("declaredComponents").equals(json.createArrayNode().add("#/components/schemas/Result")));
        DocumentAssembly.apiIndex(json,start+"\"},\"Error\":{},\"Next\":{\"$ref\":\"#/components/schemas/Unfin",packet);
        check(packet.path("pendingRefs").isEmpty());
        check(packet.path("declaredComponents").size()==3);
    }
    @Test void exhaustedApiRetryPagesExistingFileAndResumesWithoutRepeatingStructure(){
        var store=new Store();
        var draft=skeleton("api",1).put("apiChange","NEW");
        var first=new DocumentAssembly(json,store,(body,op)->{
            if(op.equals("agent.execute"))return reply(draft.toString());
            if(body.at("/messages/1/content").asText().contains("targets"))return reply("{\"OBJ_0\":\"REST interface\"}");
            throw ApiError.unavailable("codex-answer-too-long");
        });
        try{run(first,"api","binding");throw new AssertionError();}
        catch(ApiError ex){check(ex.code().equals("codex-answer-too-long"));}
        String file="{\"openapi\":\"3.0.3\",\"description\":\""+"x".repeat(18000)+"\"}";
        int[] calls={0};
        DocumentAssembly.Inference pages=(body,op)->{
            check(op.equals("artifact.part"));
            var input=BpmnReviewFeedback.parse(json,body.at("/messages/1/content").asText());
            int page=++calls[0];
            check(input.path("page").asInt()==page&&input.path("filePath").asText().equals("openapi.json"));
            String system=body.at("/messages/0/content").asText();
            check(system.contains("$chunk")&&!system.contains("Верни только самостоятельный"));
            check(!input.has("responseShape")&&body.path("max_tokens").asInt()==3072);
            int start=(page-1)*4000,end=Math.min(file.length(),start+4000);
            if(page>1)check(input.path("savedTail").asText().equals(file.substring(start-1200,start)));
            return reply(json.createObjectNode().put("$chunk",file.substring(start,end)).put("page",page)
                .put("last",end==file.length()).toString());
        };
        var result=run(new DocumentAssembly(json,store,pages,8,true),"api","binding");
        check(calls[0]==5&&result.resumed()==1&&result.parts()==2);
        check(file.equals(BpmnReviewFeedback.parse(json,result.content()).at("/files/openapi.json").asText()));
    }
    @Test void apiResumesRawFileAfterInterruptedCall(){
        var store=new Store();
        var draft=skeleton("api",1).put("apiChange","NEW");
        ((ObjectNode)draft.at("/nodes/0")).put("statement","REST interface");
        int[] calls={0};
        var engine=new DocumentAssembly(json,store,(request,operation)->{
            if(calls[0]++==0)return reply(draft.toString());
            check(operation.equals("artifact.part"));
            check(request.at("/messages/0/content").asText().contains("OpenAPI 3.0.3"));
            if(calls[0]==2)throw ApiError.unavailable("codex-answer-too-long");
            return reply("{ \"openapi\": \"3.0.3\", \"example\": 1.2300, \"note\": \"a  b\" }");
        });
        try{run(engine,"api","binding");throw new AssertionError();}
        catch(ApiError ex){check(ex.code().equals("codex-answer-too-long"));}
        check(store.raw!=null);
        var result=run(engine,"api","binding");
        var raw=BpmnReviewFeedback.parse(json,result.content()).at("/files/openapi.json").asText();
        check(calls[0]==3&&raw.contains("1.2300")&&raw.contains("a  b"));
    }
    @Test void calc6ResumesOnlyApiFileAndAdmits12459Characters(){
        var store=new Store();
        var draft=skeleton("api",1).put("apiChange","NEW");
        int[] calls={0};
        String template=json.createObjectNode().put("openapi","3.0.3").put("description","").toString();
        String file=template.substring(0,template.length()-2)+"x".repeat(12459-template.length())+template.substring(template.length()-2);
        var engine=new DocumentAssembly(json,store,(body,op)->{
            return switch(++calls[0]){
                case 1->reply(draft.toString());
                case 2->reply(json.createObjectNode().put("OBJ_0","interface").toString());
                case 3->throw ApiError.invalid("bpmn-assembly-part-length");
                default->reply(file);
            };
        });
        try{run(engine,"api","binding");throw new AssertionError();}
        catch(ApiError ex){check(ex.code().equals("bpmn-assembly-part-length"));}
        var resumed=run(engine,"api","binding");
        check(calls[0]==4&&resumed.resumed()==1&&resumed.parts()==2&&file.length()==12459);
        check(file.equals(BpmnReviewFeedback.parse(json,resumed.content()).at("/files/openapi.json").asText()));
    }
    @Test void filePagesSurviveRestartAndRejectWrongPage(){
        var store=new Store();
        var draft=skeleton("code",0);
        draft.withObject("/files").putObject("src/Main.java").put("$part",true);
        var engine=new DocumentAssembly(json,store,(body,op)->reply(op.equals("agent.execute")?draft.toString():
            json.createObjectNode().put("$chunk","a".repeat(9000)).put("page",1).put("last",false).toString()));
        try{run(engine,"code","k");throw new AssertionError();}
        catch(ApiError ex){check(ex.code().equals("bpmn-assembly-part-keys"));}
        var resumed=run(new DocumentAssembly(json,store,(body,op)->{
            var input=BpmnReviewFeedback.parse(json,body.at("/messages/1/content").asText());
            check(input.path("page").asInt()==2&&input.path("savedTail").asText().length()==1200);
            return reply(json.createObjectNode().put("$chunk","b".repeat(8000)).put("page",2).put("last",true).toString());
        }),"code","k");
        check(BpmnReviewFeedback.parse(json,resumed.content()).path("files").path("src/Main.java").asText()
            .equals("a".repeat(9000)+"b".repeat(8000)));
    }
    @Test void configurableGroupingIsIndependentOfStatementSize(){
        var config=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","batchNodes","2"));
        var engine=new DocumentAssembly(json,new Store(),(body,op)->{
            if(op.equals("agent.execute"))return reply(skeleton("requirements",5).toString());
            var targets=BpmnReviewFeedback.parse(json,body.at("/messages/1/content").asText()).path("targets");
            check(targets.size()<=2);
            var result=json.createObjectNode();
            targets.fieldNames().forEachRemaining(k->result.put(k,"x".repeat(2200)));
            return reply(result.toString());
        },config.batchNodes());
        var result=run(engine,"requirements","batch");
        check(result.calls()==3&&result.parts()==5);
    }
    @Test void allStagesResumeAtMissingBatch(){
        check(BpmnProductOperations.artifactTypes().size()==16);
        for(String type:BpmnProductOperations.artifactTypes()){
            var store=new Store();
            int[] calls={0};
            var engine=new DocumentAssembly(json,store,(body,op)->{
                calls[0]++;
                if(calls[0]==1)return reply(skeleton(type,18).toString());
                check("artifact.part".equals(op));
                var packet=BpmnReviewFeedback.parse(json,body.at("/messages/1/content").asText());
                check(packet.at("/sharedStory/decision").asText().equals("pinned"));
                check(packet.at("/sources/REQ_A").isObject()&&packet.at("/sources/AC_A").isObject());
                check(!packet.at("/sources/REQ_B").isObject());
                if(calls[0]==3)throw new RunPassport.BudgetPause("stage-token-limit");
                if(calls[0]==4)check(packet.path("targets").has("OBJ_8")&&!packet.path("targets").has("OBJ_0"));
                var out=json.createObjectNode();
                packet.path("targets").fieldNames().forEachRemaining(id->out.put(id,"я".repeat(1400)));
                return reply(out.toString());
            });
            try{run(engine,type,"key");throw new AssertionError();}catch(RunPassport.BudgetPause expected){}
            var done=run(engine,type,"key");
            check(done.resumed()==8&&done.parts()==18&&done.calls()==3&&calls[0]==5);
            check(done.content().length()>24000&&!done.content().contains("$part"));
            ModelResponseProcessor.artifact(json,done.content(),type,BpmnArtifactProtection.Locks.empty());
        }
    }
    @Test void badSlotsAndInputChangesPreserveBoundDraft(){
        var store=new Store();
        var engine=new DocumentAssembly(json,store,(body,op)->reply(op.equals("agent.execute")?
            skeleton("code",1).toString():"{\"OTHER\":\"wrong\"}"));
        try{run(engine,"code","old");throw new AssertionError();}catch(ApiError rejected){check("bpmn-assembly-part-keys".equals(rejected.code()));}
        check(store.raw!=null);
        var single=new DocumentAssembly(json,store,(body,op)->{
            check("agent.execute".equals(op));return reply(skeleton("code",0).toString());
        });
        String prior=store.raw;
        try{run(single,"code","new");throw new AssertionError();}
        catch(ApiError rejected){check("bpmn-assembly-active".equals(rejected.code()));}
        check(prior.equals(store.raw));
    }
    @Test void filesAreAtomicAndPatchKeepsBindings(){
        var doc=skeleton("code",0);
        doc.remove(List.of("stepId","schemaVersion"));
        doc.putObject("fields");
        doc.withObject("/files").putObject("src/Main.java").put("$part","Java");
        var engine=new DocumentAssembly(json,new Store(),(body,op)->reply(op.equals("agent.rework")?
            doc.toString():"{\"FILE:src/Main.java\":\"class Main {}\"}"));
        var result=engine.run(request(),source(),"key","code",true,BpmnArtifactProtection.Locks.empty(),"dev","agent.rework",new HashMap<>());
        check(BpmnReviewFeedback.parse(json,result.content()).path("files").path("src/Main.java").asText().equals("class Main {}"));
        var before=skeleton("code",1);
        ((ObjectNode)before.at("/nodes/0")).put("file","src/Main.java");
        before.withObject("/files").put("src/Main.java","old");
        var after=before.deepCopy();
        after.withObject("/files").put("src/Main.java","new");
        check(IncrementalReview.delta(before,after).equals(List.of("FILE:src/Main.java")));
        after.put("summary","global");
        check(IncrementalReview.delta(before,after).equals(List.of("DOCUMENT")));
    }
    @Test void graphScopesOnlyExplicitAssignments(){
        var data=source().put("artifactType","code");
        var tasks=data.withArray("acceptedDependencies").addObject().putArray("nodes");
        for(String stage:List.of("code","deployment")){
            var task=tasks.addObject().put("id","TASK_"+stage.toUpperCase(Locale.ROOT)).put("kind","TASK").put("artifactType",stage).put("statement","x".repeat(1000));
            task.putArray("links").add("REQ_A");
        }
        var original=data.deepCopy();
        check(new TeamObjectMemory(data).projectTasks(data)==1);
        check(tasks.get(0).has("statement")&&!tasks.get(1).has("statement"));
        var request=json.createObjectNode();request.putArray("contextRequest").add("TASK_DEPLOYMENT");
        check(ContextManager.expand(data,original,request).path("TASK_DEPLOYMENT").has("statement"));
        original.withArray("acceptedDependencies").add(original.at("/acceptedDependencies/0").deepCopy());
        check(new TeamObjectMemory(original).projectTasks(original)==0);
    }
    @Test void fieldEditsKeepLinksAndRespectLocks(){
        for(String type:BpmnProductOperations.artifactTypes()){
            var base=skeleton(type,2);
            for(var node:base.path("nodes"))((ObjectNode)node).put("statement","old");
            var previous=base.toString();
            var scope=BpmnReviewFeedback.read(json,"Update",previous);
            String delta="{\"fields\":{},\"files\":{},\"nodes\":[{\"id\":\"OBJ_0\",\"set\":{\"statement\":\"new\"}}]}";
            var edited=ModelResponseProcessor.patch(json,delta,previous,scope,BpmnArtifactProtection.Locks.empty(),type,null);
            check(edited.patch().changedTargets().equals(List.of("OBJ_0")));
            var after=BpmnReviewFeedback.parse(json,edited.patch().content());
            check(after.at("/nodes/0/links").equals(base.at("/nodes/0/links")));
            check(after.at("/nodes/1").equals(base.at("/nodes/1")));
            var locked=new BpmnArtifactProtection.Locks(Map.of(),Map.of("OBJ_0",base.at("/nodes/0")));
            try{ModelResponseProcessor.patch(json,delta,previous,scope,locked,type,null);throw new AssertionError();}
            catch(ModelResponseProcessor.Rejected failure){check(failure.error.code().equals("bpmn-agent-protected-human-content"));}
        }
    }
    @Test void completedDraftSurvivesFailureBeforeFinish(){
        var store=new Store();
        var engine=new DocumentAssembly(json,store,(body,op)->{
            if(op.equals("agent.execute"))return reply(skeleton("implementation-plan",14).toString());
            var keys=BpmnReviewFeedback.parse(json,body.at("/messages/1/content").asText()).path("targets");
            var out=json.createObjectNode();
            keys.fieldNames().forEachRemaining(id->out.putObject(id).put("statement","готово"));
            return reply(json.createObjectNode().set("parts",out).toString());
        });
        var first=run(engine,"implementation-plan","same");
        var resume=new DocumentAssembly(json,store,(a,b)->{throw new AssertionError("unnecessary inference");});
        var result=run(resume,"implementation-plan","same");
        check(result.resumed()==14&&first.content().equals(result.content()));
    }
    @Test void assemblyOmitsOnlyFilesWithKnownUnrelatedOwners(){
        var data=source();
        var dep=(ObjectNode)data.at("/acceptedDependencies/0");
        ((ObjectNode)dep.at("/nodes/1")).put("file","other");
        dep.putObject("files").put("other","x".repeat(12000)).put("global","unknown");
        var packet=new TeamObjectMemory(data).slice(data,skeleton("code",1),Set.of("OBJ_0"));
        check(!packet.at("/documents/0/files").has("other"));
        check(packet.at("/documents/0/files/global").asText().equals("unknown"));
    }
    @Test void invalidSlotReportsOnlyPathTypeAndSize(){
        var store=new Store();
        var doc=skeleton("code",1);
        ((ObjectNode)doc.at("/nodes/0/statement")).put("$part","x".repeat(1501));
        var engine=new DocumentAssembly(json,store,(body,op)->reply(doc.toString()));
        try{run(engine,"code","same");throw new AssertionError();}
        catch(ApiError expected){check("nodes[0].statement.$part STRING 1501".equals(store.problem));}
    }
    @Test void extraAndDuplicateValuesDoNotAdvanceCheckpoint(){
        for(String bad:List.of("{\"OBJ_0\":\"yes\",\"OTHER\":\"wrong\"}","{\"OBJ_0\":\"one\",\"OBJ_0\":\"two\"}","{\"OBJ_0\":{\"statement\":\"X\",\"extra\":true}}")){
            var store=new Store();
            var engine=new DocumentAssembly(json,store,(body,op)->reply(op.equals("agent.execute")?skeleton("code",1).toString():bad));
            try{run(engine,"code","same");throw new AssertionError();}catch(ApiError expected){
                check(expected.code().startsWith("bpmn-assembly-part-"));
                check(BpmnReviewFeedback.parse(json,store.raw).path("filled").asInt()==0);
            }
        }
    }
    @Test void graphRemovesExactDuplicateInputBeforeProjection(){
        var data=source().put("artifactType","code");
        var plan=data.withArray("acceptedDependencies").addObject().put("stepId","implementation-plan");
        var tasks=plan.putArray("nodes");
        for(String stage:List.of("code","deployment")){
            var task=tasks.addObject().put("id","TASK_"+stage.toUpperCase(Locale.ROOT)).put("kind","TASK")
                .put("artifactType",stage).put("statement",stage.repeat(130));
            task.putArray("links").add("REQ_A");
        }
        data.putObject("workOrder").put("inputs",plan.toString());
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","GRAPH"));
        var ctx=new SharedStoryContext(policy,"v1",Map.of("stage","code"));
        var body=request();
        ((ObjectNode)body.at("/messages/1")).put("content",data.toString());
        ContextManager.prepare(ctx,body,data,"developer",false);
        check(!data.at("/workOrder").has("inputs"));
        check(data.at("/workOrder/inputsFromDependency").asText().equals("implementation-plan"));
        check(!body.toString().contains("deployment".repeat(130)));
        check(body.toString().contains("code".repeat(130)));
    }

    @Test void missingValueResumesOnlyOutstandingIdsAndKeepsLongLegacyHints(){
        var store=new Store();
        var doc=skeleton("implementation-plan",8);
        ((ObjectNode)doc.at("/nodes/0/statement")).put("$part","я".repeat(301));
        ((ObjectNode)doc.at("/nodes/1/statement")).put("$part",true);
        var engine=new DocumentAssembly(json,store,(request,op)->{
            if("agent.execute".equals(op))return reply(doc.toString());
            var targets=BpmnReviewFeedback.parse(json,request.at("/messages/1/content").asText()).path("targets");
            if(targets.size()==1){
                check(targets.has("OBJ_7"));
                throw new RunPassport.BudgetPause("stage-token-limit");
            }
            check(targets.size()==8&&targets.path("OBJ_0").asText().length()==301);
            var out=json.createObjectNode();
            for(int i=0;i<7;i++)out.put("OBJ_"+i,"ready "+i);
            return reply(out.toString());
        });
        try{run(engine,"implementation-plan","same");throw new AssertionError();}
        catch(RunPassport.BudgetPause expected){check(BpmnReviewFeedback.parse(json,store.raw).path("filled").asInt()==7);}
        var resume=new DocumentAssembly(json,store,(request,op)->{
            check("artifact.part".equals(op));
            var targets=BpmnReviewFeedback.parse(json,request.at("/messages/1/content").asText()).path("targets");
            check(targets.size()==1&&targets.has("OBJ_7"));
            return reply(json.createObjectNode().put("OBJ_7","ready 7").toString());
        });
        var result=run(resume,"implementation-plan","same");
        check(result.resumed()==7&&result.parts()==8);
        for(int i=0;i<8;i++)check(BpmnReviewFeedback.parse(json,result.content()).at("/nodes/"+i+"/statement").asText().equals("ready "+i));
    }
}
