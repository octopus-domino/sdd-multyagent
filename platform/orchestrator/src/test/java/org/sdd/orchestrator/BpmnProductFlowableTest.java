package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import static org.junit.jupiter.api.Assertions.*;

/** Executes the actual authored/expanded graph. Provider results are fixtures, not integration evidence. */
class BpmnProductFlowableTest {
    private static DraftProcessCompiler.Compiled compile(String root)throws Exception{
        var catalog=new TemplateCatalog(new ObjectMapper());
        var sources=catalog.packageFor(root).stream().map(t->new BpmnPackageCompiler.Source(
            UUID.randomUUID(),t.id(),t.revision(),Workflow.hash(catalog.xml(t.id())),catalog.xml(t.id()))).toList();
        var expanded=new BpmnPackageCompiler().expand(sources.getFirst(),sources);
        var assignments=new HashMap<String,String>();
        for(String role:List.of("product","analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security"))assignments.put(role,role+"-reviewer");
        var admitted=BpmnProductRuntimeSupport.check(expanded.xml(),assignments);
        assertTrue(admitted.ready(),()->admitted.issues().toString());
        return new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(expanded.xml(),"ActualCalculatorGraph",assignments);
    }
    private record Trace(List<String> operations,List<String> detail,int commits,int prReviews,Set<String> reworkedTasks,boolean ready){}
    private Trace walk(boolean reject,boolean rework)throws Exception{return walk(reject,rework,false);}
    private Trace walk(boolean reject,boolean rework,boolean architectRework)throws Exception{
        return walk(reject,rework,architectRework,false);
    }
    private Trace walk(boolean reject,boolean rework,boolean architectRework,boolean collective)throws Exception{
        return walk(reject,rework,architectRework,collective,false,false);
    }
    private Trace walk(boolean reject,boolean rework,boolean architectRework,boolean collective,boolean v5,boolean migrate)throws Exception{
        return walk(reject,rework,architectRework,collective,v5,migrate,false);
    }
    private Trace walk(boolean reject,boolean rework,boolean architectRework,boolean collective,boolean v5,boolean migrate,boolean graph)throws Exception{
        var compiled=compile(graph?"SDD_Pilot_Context_Overview":v5?"SDD_Pilot_Decisions_Overview":collective?"SDD_Pilot_Collective_Overview":"SDD_Pilot_Overview");
        var cfg=new StandaloneInMemProcessEngineConfiguration();
        cfg.setJdbcUrl("jdbc:h2:mem:product-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        cfg.setDatabaseSchemaUpdate("true");cfg.setAsyncExecutorActivate(false);
        var engine=cfg.buildProcessEngine();
        try{
            var deployment=engine.getRepositoryService().createDeployment().addString("product.bpmn20.xml",compiled.xml()).deploy();
            var def=engine.getRepositoryService().createProcessDefinitionQuery().deploymentId(deployment.getId()).singleResult();
            var route=BpmnRuntimeRoute.read(engine.getRepositoryService().getBpmnModel(def.getId()),compiled.nodes());
            assertEquals(compiled.nodes().size(),route.steps().stream().filter(s->!s.operation().isBlank()).count());
            assertTrue(route.steps().stream().anyMatch(s->"agent.execute".equals(s.operation())&&"analyst".equals(s.role())&&"requirements".equals(s.artifactType())));
            assertTrue(route.edges().stream().anyMatch(e->"Согласовано".equals(e.condition())));
            Map<String,Object> initial=new HashMap<>();
            for(String input:BpmnProductRuntimeSupport.START_INPUTS)initial.put(DraftProcessCompiler.variable(input),input);
            var pi=engine.getRuntimeService().startProcessInstanceById(def.getId(),initial);
            List<String> operations=new ArrayList<>(),detail=new ArrayList<>();Set<String> reworkedTasks=new HashSet<>();
            int commits=0,prReviews=0;boolean returnedRequirements=false,returnedArchitect=false,ready=false;
            Map<String,Set<String>> fixtureApprovals=new HashMap<>();
            Map<String,String> fixtureInitiator=new HashMap<>();
            Set<String> integrated=new HashSet<>();
            for(int step=0;step<1000;step++){
                if(engine.getRuntimeService().createProcessInstanceQuery().processInstanceId(pi.getId()).singleResult()==null)
                    return new Trace(List.copyOf(operations),List.copyOf(detail),commits,prReviews,Set.copyOf(reworkedTasks),ready);
                var waiting=engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).singleResult();
                if(migrate&&waiting!=null&&"human.review".equals(compiled.nodes().get(waiting.getTaskDefinitionKey()).operationKey())&&
                    "implementation-plan".equals(compiled.nodes().get(waiting.getTaskDefinitionKey()).settings().get("artifactType"))){
                    var next=compile("SDD_Pilot_Decisions_Overview");
                    var deployment5=engine.getRepositoryService().createDeployment().addString("decisions.bpmn20.xml",next.xml()).deploy();
                    var def5=engine.getRepositoryService().createProcessDefinitionQuery().deploymentId(deployment5.getId()).singleResult();
                    var rt=engine.getRuntimeService();
                    var variables=rt.getVariables(pi.getId());
                    var activity=waiting.getTaskDefinitionKey();
                    var builder=engine.getProcessMigrationService().createProcessInstanceMigrationBuilder().migrateToProcessDefinition(def5.getId())
                        .addActivityMigrationMapping(org.flowable.engine.migration.ActivityMigrationMapping.createMappingFor(activity,activity).withNewAssignee(waiting.getAssignee()));
                    assertTrue(builder.validateMigration(pi.getId()).isMigrationValid());
                    builder.migrate(pi.getId());
                    var migrated=engine.getTaskService().createTaskQuery().processInstanceId(pi.getId()).singleResult();
                    assertEquals(activity,migrated.getTaskDefinitionKey());
                    assertEquals("lead-reviewer",migrated.getAssignee());
                    assertEquals(def5.getId(),migrated.getProcessDefinitionId());
                    variables.forEach((k,v)->assertEquals(v,rt.getVariable(pi.getId(),k)));
                    compiled=next;waiting=migrated;migrate=false;
                }
                var task=waiting;
                assertNotNull(task,"No work order at step "+step);
                Node node=compiled.nodes().get(task.getTaskDefinitionKey());assertNotNull(node);
                assertEquals(node.kind()==Kind.HUMAN?node.role()+"-reviewer":RuntimeAdmission.WORKER,task.getAssignee());
                Map<String,Object> in=new HashMap<>();
                node.inputs().forEach((port,variable)->{
                    Object value=engine.getTaskService().getVariable(task.getId(),variable);
                    assertNotNull(value,()->node.activityId()+" missing "+port);in.put(port,value);
                });
                String key=node.operationKey(),type=node.settings().getOrDefault("artifactType","");
                operations.add(key+":"+type);detail.add(key+":"+type+":"+node.role());
                if(Set.of("agent.execute","agent.rework").contains(key)){fixtureApprovals.remove(type);integrated.remove(type);}
                if("collective.integrate".equals(key)){integrated.add(type);fixtureApprovals.remove(type);}
                Map<String,Object> output=new HashMap<>();
                for(var entry:node.outputs().entrySet())output.put(entry.getValue(),entry.getKey()+"-"+type);
                if("stage.register".equals(key))output.put(node.outputs().get("route"),fixtureApprovals.containsKey(type)?"FINAL":"REVIEW");
                if("collective.plan".equals(key))output.put(node.outputs().get("reviewAction"),integrated.contains(type)?"HUMAN":"INTEGRATE");
                if("collective.integrate".equals(key))output.put(node.outputs().get("artifact"),in.get("artifact"));
                if("approval.plan".equals(key)){
                    var scopes=BpmnReviewPlan.scopes(node.settings().get("roleScopes"),type);
                    var approved=fixtureApprovals.getOrDefault(type,Set.of());
                    String initiator=fixtureInitiator.getOrDefault(type,"");
                    String next=scopes.containsKey(initiator)&&!approved.contains(initiator)?initiator:
                        scopes.keySet().stream().filter(r->!approved.contains(r)).findFirst().orElse("COMPLETE");
                    output.put(node.outputs().get("nextRole"),next.toUpperCase(Locale.ROOT));
                }
                if("human.review".equals(key)||"human.decide".equals(key)){
                    String decision="APPROVE";
                    if("human.review".equals(key)&&"requirements".equals(type)&&!returnedRequirements){
                        if(reject)decision="REJECT";
                        else if(rework)decision="REWORK";
                        returnedRequirements=true;
                    }
                    if(architectRework&&!returnedArchitect&&"human.decide".equals(key)&&"requirements".equals(type)&&"architect".equals(node.role())){
                        assertTrue(BpmnHumanEdit.supported(node,compiled.nodes().values()));
                        decision="REWORK";returnedArchitect=true;
                    }
                    if("APPROVE".equals(decision))fixtureApprovals.computeIfAbsent(type,k->new HashSet<>()).add(node.role());
                    if("REWORK".equals(decision))fixtureInitiator.put(type,node.role());
                    output.put(node.outputs().get("decision"),decision);
                    output.put(node.outputs().get("feedback"),"fixture feedback");
                    if(node.outputs().containsKey("artifact"))output.put(node.outputs().get("artifact"),in.get("artifact"));
                }
                if("artifact.validate".equals(key)||"sandbox.test".equals(key))output.put(node.outputs().get("verdict"),"PASS");
                if("artifact.accept".equals(key))output.put(node.outputs().get("artifactRevision"),in.get("artifact"));
                if("git.commit".equals(key)){commits++;output.put(node.outputs().get("headSha"),"commit-"+commits);}
                if("git.pr.upsert".equals(key)){output.put(node.outputs().get("headSha"),in.get("headSha"));output.put(node.outputs().get("prRef"),"same-pr");}
                if("git.pr.await".equals(key)){prReviews++;output.put(node.outputs().get("decision"),rework&&prReviews==1?"REWORK":"APPROVE");output.put(node.outputs().get("feedback"),"fixture PR feedback");}
                if("kaneo.task.rework".equals(key))reworkedTasks.add((String)in.get("taskId"));
                if("product.ready".equals(key)){output.put(node.outputs().get("verdict"),"READY");ready=true;}
                engine.getTaskService().complete(task.getId(),output);
            }
            fail("Product graph failed to terminate within bounded fixture steps");return null;
        }finally{engine.close();}
    }
    @Test void fullSuccessAndSameTaskRework(){
        assertDoesNotThrow(()->{
            var trace=walk(false,true);
            assertTrue(trace.ready());assertEquals(2,trace.commits());assertEquals(2,trace.prReviews());
            assertTrue(trace.reworkedTasks().contains("taskId-requirements"));
            assertTrue(trace.reworkedTasks().contains("taskId-code"));
            assertTrue(trace.operations().contains("agent.rework:code"));
            assertTrue(trace.operations().contains("kaneo.task.completePr:"));
        });
    }
    @Test void architectReturnReusesTaskAndRevalidatesBeforeReturningToArchitect()throws Exception{
        var trace=walk(false,false,true);
        int start=trace.detail().indexOf("human.decide:requirements:architect");
        assertTrue(start>=0);
        int rework=trace.detail().subList(start+1,trace.detail().size()).indexOf("agent.rework:requirements:analyst")+start+1;
        assertTrue(rework>start);
        assertEquals("artifact.validate:requirements:",trace.detail().get(rework+1));
        assertEquals("approval.plan:requirements:",trace.detail().get(rework+2));
        assertEquals("human.decide:requirements:architect",trace.detail().get(rework+3));
        assertTrue(trace.reworkedTasks().contains("taskId-requirements"));
        assertTrue(trace.ready());
    }
    @Test void graphProfileAcceptsAllSixteenStagesWithoutReviewAfterFinalDecision()throws Exception{
        var trace=walk(false,false,false,true,true,false,true);
        assertTrue(trace.ready());
        for(String type:BpmnProductOperations.artifactTypes()){
            var ops=trace.operations();
            int owner=ops.indexOf("human.review:"+type),end=ops.indexOf("artifact.accept:"+type);
            assertTrue(owner>=0&&end>owner,type);
            assertTrue(ops.subList(owner+1,end).stream().noneMatch(s->s.startsWith("collective.")||s.startsWith("human.review:")),type);
        }
    }
    @Test void finalOwnerDecisionSkipsAgentsAcrossAllStagesAndAfterNativeMigration()throws Exception{
        for(boolean migrate:List.of(false,true)){
            var trace=walk(false,false,false,true,!migrate,migrate);
            assertTrue(trace.ready());
            var ops=trace.operations();
            assertEquals(migrate?14:16,ops.stream().filter(s->s.startsWith("stage.receive:")).count());
            for(String type:BpmnProductOperations.artifactTypes()){
                if(migrate&&type.equals("requirements"))continue;
                int owner=ops.indexOf("human.review:"+type),end=ops.indexOf("artifact.accept:"+type);
                assertTrue(owner>=0&&end>owner,type);
                assertEquals(List.of("artifact.validate:"+type,"stage.register:"+type,"approval.plan:"+type),ops.subList(owner+1,owner+4));
                assertTrue(ops.subList(owner+1,end).stream().noneMatch(s->s.startsWith("collective.")||s.startsWith("human.review:")),type);
            }
        }
    }
    @Test void allSixteenCollectiveStagesReachReadinessAndUseCheckedDeveloperPr()throws Exception{
        var trace=walk(false,false,false,true);
        assertTrue(trace.ready());
        for(String type:BpmnProductOperations.artifactTypes()){
            assertEquals(1,trace.operations().stream().filter(op->op.equals("collective.integrate:"+type)).count(),type);
            assertTrue(trace.operations().contains("collective.review:"+type),type);
            int integrate=trace.operations().indexOf("collective.integrate:"+type);
            int validate=trace.operations().subList(integrate+1,trace.operations().size()).indexOf("artifact.validate:"+type);
            assertEquals(0,validate,type);
        }
        assertTrue(trace.detail().contains("collective.integrate:test-plan:qa"));
        assertTrue(trace.detail().contains("collective.integrate:code:developer"));
        assertTrue(trace.operations().indexOf("git.commit:")<trace.operations().indexOf("sandbox.test:"));
        assertTrue(trace.operations().indexOf("sandbox.test:")<trace.operations().indexOf("git.pr.upsert:"));
    }
    @Test void rejectedRequirementsTerminateWithoutReadiness()throws Exception{
        var trace=walk(true,false);
        assertFalse(trace.ready());assertEquals(0,trace.commits());
        assertFalse(trace.operations().contains("kaneo.task.createMany:"));
    }
}
