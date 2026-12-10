package org.sdd.orchestrator;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real Flowable end-to-end routing with isolated synthetic providers; never contacts live systems. */
class BpmnConveyorTest {
    private static Set<String> ports(String value){return value.isEmpty()?Set.of():Set.of(value.split(","));}
    private static Definition op(String key,Kind kind,String input,String output){return new Definition(key,1,Set.of(kind),ports(input),ports(output));}
    private static final List<Definition> CATALOG=List.of(
        op("kaneo.story.read",Kind.SERVICE,"storyId","story,revision"),
        op("kaneo.task.create",Kind.SERVICE,"story,title","taskId"),
        new Definition("agent.execute",1,Set.of(Kind.AGENT,Kind.HUMAN),ports("task,context,inputs"),ports("artifact,outcome")),
        op("agent.rework",Kind.AGENT,"task,previousRevision,feedback,context","artifact,outcome"),
        op("human.review",Kind.HUMAN,"artifact","artifact,decision,feedback"),
        op("human.decide",Kind.HUMAN,"artifact","decision,feedback"),
        op("artifact.validate",Kind.SERVICE,"artifact","receipt,verdict"),
        op("kaneo.task.publish",Kind.SERVICE,"taskId,artifact","taskRevision,resultRef"),
        op("kaneo.task.createMany",Kind.SERVICE,"story,decomposition","taskIds"),
        op("git.checkout",Kind.SERVICE,"task,baseSha","repoRef,branch,headSha"),
        op("git.commit",Kind.SERVICE,"changes,branch,baseSha","headSha"),
        op("git.pr.upsert",Kind.SERVICE,"taskId,branch,headSha","prRef,headSha"),
        op("git.pr.await",Kind.SERVICE,"prRef,headSha","decision,feedback"),
        op("kaneo.task.rework",Kind.SERVICE,"taskId,feedback,revision","taskRevision"),
        op("build.run",Kind.SERVICE,"headSha","buildRef,report,verdict"),
        op("scan.run",Kind.SERVICE,"headSha","scanRef,report,verdict"));
    private static final Map<String,String> ASSIGNMENTS=Map.of("analyst","analyst-human","architect","architect-human",
        "qa","qa-human","lead","lead-human","peer","peer-human","operations","operations-human","developer","developer-human");
    private static String fixture() throws Exception {
        try(var in=BpmnConveyorTest.class.getResourceAsStream("/bpmn/conveyor.bpmn")){
            assertNotNull(in);return new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
    private static String v(String key){return DraftProcessCompiler.variable(key);}
    private static Map<String,Object> vars(Map<String,Object> source){
        Map<String,Object> values=new HashMap<>();source.forEach((key,value)->values.put(v(key),value));return values;
    }
    private static final class FakeProviders implements Provider {
        final List<String> operations=new ArrayList<>();
        final Set<String> agentRoles=new LinkedHashSet<>();
        final Map<String,String> tasks=new LinkedHashMap<>();
        final Map<String,String> results=new LinkedHashMap<>();
        final List<String> builds=new ArrayList<>(),scans=new ArrayList<>();
        int commits,prs,reviewEvents;String prId="fixture-pr-1";
        boolean reworkedHuman,returnedDev;
        @Override public Result execute(Request request) {
            var n=request.node();var in=request.inputs();operations.add(n.operationKey());
            Map<String,Object> out=switch(n.operationKey()){
                case "kaneo.story.read"->Map.of("story","calculator story","revision","story-v1");
                case "kaneo.task.create"->{
                    String title=(String)in.get("title");
                    String id=title.equals("requirements")?"req-task":"plan-task";
                    if(id.equals("plan-task"))assertTrue(results.getOrDefault("req-task","").contains("HUMAN_RULE"),"approved requirements must precede decomposition");
                    assertNull(tasks.putIfAbsent(id,title),"duplicate task");
                    yield Map.of("taskId",id);
                }
                case "agent.execute"->{
                    agentRoles.add(n.role());assertNotNull(tasks.get(in.get("task")),"agent task must exist");
                    String value=switch(n.role()){
                        case "analyst"->"draft requirements";
                        case "lead"->"decompose "+in.get("inputs");
                        case "developer"->"code "+in.get("inputs");
                        case "devops"->"release package "+in.get("inputs");
                        case "architect","qa","sdet","operations"->n.role()+" result "+in.get("inputs");
                        default->throw new AssertionError("unexpected fixture role");
                    };
                    yield Map.of("artifact",value,"outcome","COMPLETED");
                }
                case "agent.rework"->{
                    assertTrue(((String)in.get("previousRevision")).contains("HUMAN_RULE"));
                    assertEquals("clarify",in.get("feedback"));reworkedHuman=true;
                    yield Map.of("artifact",in.get("previousRevision")+"; clarified","outcome","COMPLETED");
                }
                case "artifact.validate"->{assertTrue(((String)in.get("artifact")).contains("HUMAN_RULE"));
                    yield Map.of("receipt","synthetic-receipt","verdict","PASS");}
                case "kaneo.task.publish"->{
                    String id=(String)in.get("taskId"),artifact=(String)in.get("artifact");
                    assertNotNull(tasks.get(id));results.put(id,artifact);
                    yield Map.of("taskRevision","rev-"+id,"resultRef",artifact);
                }
                case "kaneo.task.createMany"->{
                    assertTrue(((String)in.get("decomposition")).contains("HUMAN_RULE"));
                    for(String role:List.of("architect","developer","qa","sdet","devops","operations")){
                        assertNull(tasks.putIfAbsent(role+"-task",role));
                    }
                    yield Map.of("taskIds","developer-task");
                }
                case "git.checkout"->Map.of("repoRef","fixture-repo","branch","fixture-branch","headSha","base");
                case "git.commit"->Map.of("headSha","commit-"+(++commits));
                case "git.pr.upsert"->{assertEquals("developer-task",in.get("taskId"));prs++;
                    yield Map.of("prRef",prId,"headSha",in.get("headSha"));}
                case "build.run"->{String sha=(String)in.get("headSha");builds.add(sha);
                    yield Map.of("buildRef","build-"+sha,"report","fixture-tests-"+sha,"verdict","PASS");}
                case "scan.run"->{String sha=(String)in.get("headSha");scans.add(sha);
                    yield Map.of("scanRef","scan-"+sha,"report","fixture-scan-"+sha,"verdict","PASS");}
                case "git.pr.await"->{
                    assertEquals(prId,in.get("prRef"));assertTrue(builds.contains(in.get("headSha")));assertTrue(scans.contains(in.get("headSha")));
                    reviewEvents++;
                    yield Map.of("decision",reviewEvents==1?"REWORK":"APPROVE","feedback",reviewEvents==1?"fix rounding":"accepted");
                }
                case "kaneo.task.rework"->{assertEquals("developer-task",in.get("taskId"));assertEquals("fix rounding",in.get("feedback"));
                    assertEquals("commit-1",in.get("revision"));returnedDev=true;yield Map.of("taskRevision","fix rounding");}
                default->throw new AssertionError("unknown fixture operation "+n.operationKey());
            };
            return new Result(out);
        }
    }
    private static ProcessEngine engine(DraftProcessCompiler.Compiled compiled,FakeProviders providers){
        var config=new StandaloneInMemProcessEngineConfiguration();
        config.setJdbcUrl("jdbc:h2:mem:conveyor-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        config.setDatabaseSchemaUpdate("true");config.setAsyncExecutorActivate(false);
        config.setBeans(Map.of("sddOperation",new BpmnOperationDelegate(compiled.nodes(),providers)));
        return config.buildProcessEngine();
    }
    private static String deploy(ProcessEngine engine,DraftProcessCompiler.Compiled compiled,String key){
        var deployment=engine.getRepositoryService().createDeployment().addString(key+".bpmn20.xml",compiled.xml()).deploy();
        return engine.getRepositoryService().createProcessDefinitionQuery().deploymentId(deployment.getId()).singleResult().getId();
    }
    private static Map<String,Object> startVars(){return vars(Map.ofEntries(
        Map.entry("storyId","story-1"),Map.entry("reqTitle","requirements"),Map.entry("planTitle","decomposition"),
        Map.entry("context","fixture knowledge"),Map.entry("baseSha","base"),Map.entry("workInput","initial"),
        Map.entry("releaseTask","devops-task"),Map.entry("architectTask","architect-task"),Map.entry("qaTask","qa-task"),
        Map.entry("sdetTask","sdet-task"),Map.entry("operationsTask","operations-task")));}
    private static Task task(ProcessEngine engine,String pid,String key){
        Task t=engine.getTaskService().createTaskQuery().processInstanceId(pid).taskDefinitionKey(key).singleResult();assertNotNull(t,key);return t;
    }
    private static void complete(ProcessEngine engine,String pid,String key,String actor,Map<String,Object> output){
        Task t=task(engine,pid,key);assertEquals(actor,t.getAssignee());
        engine.getTaskService().complete(t.getId(),vars(output));
    }
    private static Object get(ProcessEngine engine,String pid,String key){return engine.getRuntimeService().getVariable(pid,v(key));}
    @Test void completeConveyorWithHumanEditAndRejectedPr() throws Exception {
        var compiled=new DraftProcessCompiler(CATALOG).compile(fixture(),"Conveyor",ASSIGNMENTS);
        var providers=new FakeProviders();var engine=engine(compiled,providers);
        try{
            String definition=deploy(engine,compiled,"Conveyor");
            String pid=engine.getRuntimeService().startProcessInstanceById(definition,startVars()).getId();
            assertEquals(1,engine.getTaskService().createTaskQuery().processInstanceId(pid).count());
            assertEquals(Set.of("req-task"),providers.tasks.keySet());
            complete(engine,pid,"review_req","analyst-human",Map.of("reviewedReq","HUMAN_RULE decimal rounding","reviewDecision","REWORK","reviewFeedback","clarify"));
            assertTrue(providers.reworkedHuman);assertTrue(get(engine,pid,"reqDraft").toString().contains("HUMAN_RULE"));
            complete(engine,pid,"review_req","analyst-human",Map.of("reviewedReq",get(engine,pid,"reqDraft"),"reviewDecision","APPROVE","reviewFeedback","reviewed"));
            assertEquals(2,engine.getTaskService().createTaskQuery().processInstanceId(pid).count());
            complete(engine,pid,"arch_agree","architect-human",Map.of("archDecision","APPROVE","archFeedback","ok"));
            assertNull(engine.getTaskService().createTaskQuery().processInstanceId(pid).taskDefinitionKey("owner_req").singleResult());
            complete(engine,pid,"qa_agree","qa-human",Map.of("qaDecision","APPROVE","qaFeedback","ok"));
            complete(engine,pid,"owner_req","analyst-human",Map.of("ownerDecision","APPROVE","ownerFeedback","ok"));
            assertTrue(providers.results.containsKey("req-task"));assertTrue(providers.tasks.containsKey("plan-task"));
            complete(engine,pid,"review_plan","lead-human",Map.of("acceptedPlan",get(engine,pid,"planDraft"),"planDecision","APPROVE","planFeedback","ok"));
            assertTrue(providers.tasks.containsKey("developer-task"));assertEquals(0,providers.prs);
            complete(engine,pid,"design_gate_review","architect-human",Map.of("designDecision","APPROVE","designFeedback","ok"));
            assertEquals(1,providers.prs);
            complete(engine,pid,"pr_review","peer-human",Map.of("prHumanDecision","REWORK","prHumanFeedback","fix rounding"));
            assertTrue(providers.returnedDev);assertEquals(2,providers.prs);assertFalse(providers.results.containsKey("developer-task"));
            assertEquals(List.of("commit-1","commit-2"),providers.builds);assertEquals(providers.builds,providers.scans);
            complete(engine,pid,"pr_review","peer-human",Map.of("prHumanDecision","APPROVE","prHumanFeedback","ok"));
            assertEquals(providers.prId,providers.results.get("developer-task"));
            complete(engine,pid,"release_review","operations-human",Map.of("releasePackage",get(engine,pid,"releaseDraft"),"releaseDecision","APPROVE","releaseFeedback","ok"));
            assertNull(engine.getRuntimeService().createProcessInstanceQuery().processInstanceId(pid).singleResult());
            assertNotNull(providers.results.get("devops-task"));
            assertEquals(2,providers.reviewEvents);assertEquals(8,providers.tasks.size());
            assertEquals(Set.of("analyst","architect","lead","developer","qa","sdet","devops","operations"),providers.agentRoles);
            System.out.println("PASS: real Flowable conveyor, synthetic providers: edit/rework, parallel approvals, decomposition, rejected PR, rework, acceptance, release preparation.");
        }finally{engine.close();}
    }
    @Test void differentBpmnCanReplaceAgentWithHumanWithoutChangingDelegate() throws Exception {
        String source=fixture();
        String changed=source.replace("<bpmn:serviceTask id=\"draft_req\"","<bpmn:userTask id=\"draft_req\"")
            .replaceFirst("sdd:executorKind=\"AGENT\"","sdd:executorKind=\"HUMAN\"");
        var compiler=new DraftProcessCompiler(CATALOG);
        var original=compiler.compile(source,"TeamA",ASSIGNMENTS);
        var manual=compiler.compile(changed,"TeamB",ASSIGNMENTS);
        var nodes=new HashMap<>(original.nodes()); // Separate engine here: isolate definitions and provider maps.
        assertEquals(Kind.AGENT,nodes.get("draft_req").kind());
        assertEquals(Kind.HUMAN,manual.nodes().get("draft_req").kind());
        var providers=new FakeProviders();var engine=engine(manual,providers);
        try{
            String definition=deploy(engine,manual,"TeamB");
            String pid=engine.getRuntimeService().startProcessInstanceById(definition,startVars()).getId();
            task(engine,pid,"draft_req");
            assertFalse(providers.operations.contains("agent.execute"));
            complete(engine,pid,"draft_req","analyst-human",Map.of("reqDraft","human-authored requirements","agentOutcome","COMPLETED"));
            task(engine,pid,"review_req");
            assertFalse(providers.operations.contains("agent.execute"));
        }finally{engine.close();}
    }
    @Test void maliciousAndUnregisteredOperationsAreRejected() throws Exception {
        var compiler=new DraftProcessCompiler(CATALOG);String source=fixture();
        assertThrows(IllegalArgumentException.class,()->compiler.compile(source.replace("kaneo.story.read","unknown.operation"),"Reject",ASSIGNMENTS));
        assertThrows(IllegalArgumentException.class,()->compiler.compile(source.replace("id=\"read_story\"","id=\"read_story\" flowable:class=\"evil\" xmlns:flowable=\"http://flowable.org/bpmn\""),"Reject",ASSIGNMENTS));
        assertThrows(IllegalArgumentException.class,()->compiler.compile("<!DOCTYPE x [<!ENTITY x SYSTEM 'file:///secret'>]><x/>","Reject",ASSIGNMENTS));
        assertThrows(IllegalArgumentException.class,()->compiler.compile(source,"Reject",Map.of()));
    }
}
