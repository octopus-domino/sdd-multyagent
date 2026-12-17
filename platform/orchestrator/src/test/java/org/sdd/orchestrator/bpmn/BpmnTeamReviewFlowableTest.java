package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.migration.ActivityMigrationMapping;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the actual expanded v2/v3 packages in native Flowable; provider outputs are fixtures. */
class BpmnTeamReviewFlowableTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final String material="{\"schemaVersion\":\"1.0\",\"stepId\":\"requirements\",\"title\":\"Calculator\",\"summary\":\"Scope\",\"nodes\":[{\"id\":\"REQ_SUM\",\"kind\":\"REQUIREMENT\",\"title\":\"Sum\",\"statement\":\"Add numbers\",\"links\":[]},{\"id\":\"AC_SUM\",\"kind\":\"CRITERION\",\"title\":\"Example\",\"statement\":\"2+3=5\",\"links\":[\"REQ_SUM\"]}],\"files\":{},\"apiChange\":\"NONE\"}";
    private final Map<String,String> humans=Map.ofEntries(Map.entry("analyst","analyst-reviewer"),Map.entry("architect","architect-reviewer"),
        Map.entry("product","product-reviewer"),Map.entry("lead","lead-reviewer"),Map.entry("developer","developer-reviewer"),Map.entry("peer","peer-reviewer"),
        Map.entry("qa","qa-reviewer"),Map.entry("sdet","sdet-reviewer"),Map.entry("devops","devops-reviewer"),
        Map.entry("operations","operations-reviewer"),Map.entry("security","security-reviewer"));
    private DraftProcessCompiler.Compiled compile(String root,String key)throws Exception{
        var catalog=new TemplateCatalog(mapper);
        var members=catalog.packageFor(root);
        assertEquals(18,members.size());
        var sources=members.stream().map(t->new BpmnPackageCompiler.Source(UUID.randomUUID(),t.id(),t.revision(),Workflow.hash(catalog.xml(t.id())),catalog.xml(t.id()))).toList();
        var expanded=new BpmnPackageCompiler().expand(sources.getFirst(),sources);
        String xml=expanded.xml();
        if("StorySettings".equals(key)) {
            xml=xml.replaceFirst("(sdd:operationKey=\"knowledge.pin\"[^>]*sdd:settings=\")\\{\\}", "$1{&quot;contextMode&quot;:&quot;COMPACT&quot;}");
        }
        var admission=BpmnProductRuntimeSupport.check(xml,humans);
        assertTrue(admission.ready(),()->admission.issues().toString());
        return new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(xml,key,humans);
    }
    @Test void focusedPackageHasOneIndependentReviewPerStage()throws Exception{
        var process=compile("SDD_Pilot_Focused_Overview","Focused");
        var reviews=process.nodes().values().stream().filter(n->"collective.review".equals(n.operationKey())).toList();
        assertEquals(16,reviews.size());
        for(String type:BpmnProductOperations.artifactTypes()){
            var reviewer=reviews.stream().filter(n->type.equals(n.settings().get("artifactType"))).findFirst().orElseThrow();
            var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(reviewer));
            assertEquals(1,policy.rounds());
            assertEquals(List.of(reviewer.role()),policy.reviewers());
            if(type.equals("code"))assertEquals("lead",reviewer.role());
        }
    }
    @Test void finalDecisionPackagePreservesAllExistingTaskContracts()throws Exception{
        var old=compile("SDD_Pilot_Collective_Overview","OldDecision");
        var next=compile("SDD_Pilot_Decisions_Overview","NewDecision");
        old.nodes().forEach((id,node)->assertEquals(node,next.nodes().get(id),id));
        for(String op:List.of("stage.register","stage.receive"))assertEquals(16,next.nodes().values().stream().filter(n->op.equals(n.operationKey())).count());
    }
    @Test void graphTemplateOnlyChangesPinSettings()throws Exception{
        var old=compile("SDD_Pilot_Decisions_Overview","Baseline");
        var graph=compile("SDD_Pilot_Context_Overview","Graph");
        assertEquals(old.nodes().keySet(),graph.nodes().keySet());
        graph.nodes().forEach((id,node)->{
            if("knowledge.pin".equals(node.operationKey()))assertEquals("GRAPH",node.settings().get("strategy"));
            else assertEquals(old.nodes().get(id),node,id);
        });
    }
    @Test void finalEdgeCannotBeRewiredToReview(){
        assertDoesNotThrow(()->{
            var catalog=new TemplateCatalog(mapper);
            var sources=catalog.packageFor("SDD_Pilot_Decisions_Overview").stream().map(t->new BpmnPackageCompiler.Source(
                UUID.randomUUID(),t.id(),t.revision(),Workflow.hash(catalog.xml(t.id())),catalog.xml(t.id()))).toList();
            String xml=new BpmnPackageCompiler().expand(sources.getFirst(),sources).xml();
            String broken=xml.replace("&quot;FINAL&quot;","&quot;REVIEW&quot;");
            assertNotEquals(xml,broken);
            assertFalse(BpmnProductRuntimeSupport.check(broken,humans).ready());
        });
    }
    @Test void sharedSettingsSurvivePackageCompilationForAllSixteenCycles()throws Exception{
        var process=compile("SDD_Pilot_Collective_Overview","StorySettings");
        var nodes=process.nodes().values();
        assertEquals("COMPACT",nodes.stream().filter(n->n.operationKey().equals("knowledge.pin")).findFirst().orElseThrow().settings().get("contextMode"));
        assertEquals(BpmnProductOperations.artifactTypes(),nodes.stream().filter(n->n.operationKey().equals("collective.integrate"))
            .map(n->n.settings().get("artifactType")).collect(java.util.stream.Collectors.toSet()));
    }
    @Test void v3HasRealAgentRolesAndNativeBoundedReviewRoute()throws Exception{
        var v3=compile("SDD_Pilot_Team_Overview","TeamReview");
        var cfg=new StandaloneInMemProcessEngineConfiguration();
        cfg.setJdbcUrl("jdbc:h2:mem:team-review-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        cfg.setDatabaseSchemaUpdate("true");cfg.setAsyncExecutorActivate(false);
        var engine=cfg.buildProcessEngine();
        try{
            var dep=engine.getRepositoryService().createDeployment().addString("v3.bpmn20.xml",v3.xml()).deploy();
            var def=engine.getRepositoryService().createProcessDefinitionQuery().deploymentId(dep.getId()).singleResult();
            var rt=engine.getRuntimeService();var tasks=engine.getTaskService();
            Map<String,Object> initial=new HashMap<>();
            for(String input:BpmnProductRuntimeSupport.START_INPUTS)initial.put(DraftProcessCompiler.variable(input),input);
            var run=rt.startProcessInstanceById(def.getId(),UUID.randomUUID().toString(),initial);
            List<String> trace=new ArrayList<>();int integrations=0;
            for(int i=0;i<60;i++){
                var task=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
                assertNotNull(task);
                Node node=v3.nodes().get(task.getTaskDefinitionKey());assertNotNull(node);
                trace.add(node.operationKey()+":"+node.role());
                if(node.kind()==Kind.HUMAN){
                    assertEquals("analyst",node.role());
                    break;
                }
                Map<String,Object> values=new HashMap<>();
                for(var entry:node.outputs().entrySet())values.put(entry.getValue(),entry.getKey());
                switch(node.operationKey()){
                    case "agent.execute"->values.put(node.outputs().get("artifact"),material);
                    case "artifact.validate"->values.put(node.outputs().get("verdict"),"PASS");
                    case "agent.review"->assertEquals(RuntimeAdmission.WORKER,task.getAssignee());
                    case "review.plan"->values.put(node.outputs().get("reviewAction"),integrations==0?"INTEGRATE":"HUMAN");
                    case "agent.integrate"->{integrations++;values.put(node.outputs().get("artifact"),material);}
                    case "approval.plan"->values.put(node.outputs().get("nextRole"),"ANALYST");
                    default->{}
                }
                tasks.complete(task.getId(),values);
            }
            assertEquals(1,integrations);
            assertEquals(2,trace.stream().filter(s->s.equals("agent.review:architect")).count());
            assertEquals(2,trace.stream().filter(s->s.equals("agent.review:qa")).count());
            assertEquals("human.review:analyst",trace.getLast());
            int a=trace.indexOf("agent.review:architect"),q=trace.indexOf("agent.review:qa"),integrate=trace.indexOf("agent.integrate:analyst");
            assertTrue(a>=0&&q>a&&integrate>q);
        }finally{engine.close();}
    }
    @Test void nativeV2HumanWaitMigratesToArchitectAgentWithoutReplayingIntake()throws Exception{
        migrate(false);
    }
    @Test void nativeV3WaitMigratesToCollectiveV4()throws Exception{migrate(true);}
    private void migrate(boolean v4)throws Exception{
        var v2=compile(v4?"SDD_Pilot_Team_Overview":"SDD_Pilot_Overview","TeamOld");var v3=compile(v4?"SDD_Pilot_Collective_Overview":"SDD_Pilot_Team_Overview","TeamNew");
        var cfg=new StandaloneInMemProcessEngineConfiguration();
        cfg.setJdbcUrl("jdbc:h2:mem:team-migration-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        cfg.setDatabaseSchemaUpdate("true");cfg.setAsyncExecutorActivate(false);
        var engine=cfg.buildProcessEngine();
        try{
            var repo=engine.getRepositoryService();var rt=engine.getRuntimeService();var tasks=engine.getTaskService();
            var dep2=repo.createDeployment().addString("v2.bpmn20.xml",v2.xml()).deploy();
            var dep3=repo.createDeployment().addString("v3.bpmn20.xml",v3.xml()).deploy();
            var def2=repo.createProcessDefinitionQuery().deploymentId(dep2.getId()).singleResult();
            var def3=repo.createProcessDefinitionQuery().deploymentId(dep3.getId()).singleResult();
            Map<String,Object> initial=new HashMap<>();
            for(String input:BpmnProductRuntimeSupport.START_INPUTS)initial.put(DraftProcessCompiler.variable(input),input);
            var run=rt.startProcessInstanceById(def2.getId(),"same-business",initial);
            List<Work> history=new ArrayList<>();
            for(int i=0;i<40;i++){
                var task=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();assertNotNull(task);
                Node node=v2.nodes().get(task.getTaskDefinitionKey());assertNotNull(node);
                Map<String,Object> inputs=new TreeMap<>();
                node.inputs().forEach((port,variable)->inputs.put(port,tasks.getVariable(task.getId(),variable)));
                String inputHash=Workflow.hash(mapper.writeValueAsString(inputs));
                if(node.kind()==Kind.HUMAN){
                    assertEquals("human.review",node.operationKey());
                    history.add(new Work(task.getId(),node.activityId(),node.operationKey(),"HUMAN",task.getAssignee(),"PENDING",inputs,inputHash,Map.of(),null));
                    break;
                }
                Map<String,Object> outputs=new LinkedHashMap<>();
                node.outputs().forEach((port,variable)->outputs.put(port,port));
                var metadata=new HashMap<String,Object>();
                if("requirements".equals(node.settings().get("artifactType"))){
                    metadata.put("artifactType","requirements");metadata.put("artifactSha256",Workflow.hash(material));
                    metadata.put("role",node.role());metadata.put("dependencies",Map.of());
                }
                switch(node.operationKey()){
                    case "agent.execute"->outputs.put("artifact",material);
                    case "kaneo.task.create"->outputs.put("taskId","same-kaneo-task");
                    case "artifact.validate"->{
                        outputs.put("verdict","PASS");outputs.put("receipt","same-receipt");
                        metadata.put("receipt",Map.of("status","PASS","artifactSha256",Workflow.hash(material),"receiptId","same-receipt"));
                    }
                    case "approval.plan"->outputs.put("nextRole","ANALYST");
                    case "review.plan"->outputs.put("reviewAction","HUMAN");
                    default->{}
                }
                history.add(new Work(task.getId(),node.activityId(),node.operationKey(),node.kind().name(),task.getAssignee(),"COMPLETE",
                    inputs,inputHash,BpmnProductRuntimeSupport.storedResult(outputs,metadata),task.getAssignee()));
                Map<String,Object> vars=new HashMap<>();
                node.outputs().forEach((port,variable)->vars.put(variable,outputs.get(port)));tasks.complete(task.getId(),vars);
            }
            Map<String,Object> live=rt.getVariables(run.getId());
            var proof=BpmnTeamMigration.check(mapper,v2.nodes(),history,live,humans,"");
            assertEquals("same-kaneo-task",proof.kaneoTaskId());assertEquals(Workflow.hash(material),proof.artifactSha256());
            var target=v4?BpmnTeamMigration.collectiveTarget(v2.nodes(),v3.nodes(),proof):BpmnTeamMigration.target(v2.nodes(),v3.nodes(),proof);
            assertEquals(v4?"collective.review":"agent.review",target.operationKey());assertEquals("architect",target.role());
            var changed=new HashMap<>(live);changed.put(target.inputs().get("artifact"),material+" ");
            assertThrows(ApiError.class,()->BpmnTeamMigration.check(mapper,v2.nodes(),history,changed,humans,""));
            var builder=engine.getProcessMigrationService().createProcessInstanceMigrationBuilder().migrateToProcessDefinition(def3.getId())
                .addActivityMigrationMapping(ActivityMigrationMapping.createMappingFor(proof.pending().activityId(),target.activityId()).withNewAssignee(RuntimeAdmission.WORKER));
            assertTrue(builder.validateMigration(run.getId()).isMigrationValid());builder.migrate(run.getId());
            var active=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
            assertEquals(target.activityId(),active.getTaskDefinitionKey());assertEquals(RuntimeAdmission.WORKER,active.getAssignee());
            assertEquals(material,tasks.getVariable(active.getId(),target.inputs().get("artifact")));
            for(var entry:live.entrySet())assertEquals(entry.getValue(),rt.getVariable(run.getId(),entry.getKey()));
        }finally{engine.close();}
    }
    @Test void technicalFailureUsesExistingOwnerAndRevalidatesWithoutHumanDecision()throws Exception{
        var v=compile("SDD_Pilot_Context_Overview","RepairFlow");
        var owners=v.nodes().values().stream().filter(n->"human.review".equals(n.operationKey())).toList();
        assertEquals(16,owners.stream().map(n->n.settings().get("artifactType")).distinct().count());
        for(var owner:owners)assertNotNull(BpmnProcessRuntime.repairNode(v.nodes(),owner),owner.activityId());
        var cfg=new StandaloneInMemProcessEngineConfiguration();
        cfg.setJdbcUrl("jdbc:h2:mem:repair-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        cfg.setDatabaseSchemaUpdate("true");cfg.setAsyncExecutorActivate(false);
        var engine=cfg.buildProcessEngine();
        try{
            var dep=engine.getRepositoryService().createDeployment().addString("repair.bpmn20.xml",v.xml()).deploy();
            var def=engine.getRepositoryService().createProcessDefinitionQuery().deploymentId(dep.getId()).singleResult();
            var rt=engine.getRuntimeService();var tasks=engine.getTaskService();
            Map<String,Object> initial=new HashMap<>();
            for(String input:BpmnProductRuntimeSupport.START_INPUTS)initial.put(DraftProcessCompiler.variable(input),input);
            var run=rt.startProcessInstanceById(def.getId(),UUID.randomUUID().toString(),initial);
            for(int i=0;i<30;i++){
                var task=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
                var node=v.nodes().get(task.getTaskDefinitionKey());
                if("human.review".equals(node.operationKey())){
                    var target=BpmnProcessRuntime.repairNode(v.nodes(),node);
                    BpmnProcessRuntime.redirectRepair(rt,task,target,"bound-feedback");
                    var repair=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
                    assertEquals(target.activityId(),repair.getTaskDefinitionKey());
                    assertEquals(material,tasks.getVariable(repair.getId(),target.inputs().get("previousRevision")));
                    assertEquals("bound-feedback",tasks.getVariable(repair.getId(),target.inputs().get("feedback")));
                    tasks.complete(repair.getId(),Map.of(target.outputs().get("artifact"),"fixed",target.outputs().get("outcome"),"COMPLETED"));
                    var retry=tasks.createTaskQuery().processInstanceId(run.getId()).singleResult();
                    var check=v.nodes().get(retry.getTaskDefinitionKey());
                    assertEquals("artifact.validate",check.operationKey());
                    assertEquals("fixed",tasks.getVariable(retry.getId(),check.inputs().get("artifact")));
                    return;
                }
                Map<String,Object> vars=new HashMap<>();node.outputs().forEach((port,key)->vars.put(key,port));
                if("agent.execute".equals(node.operationKey()))vars.put(node.outputs().get("artifact"),material);
                if("artifact.validate".equals(node.operationKey()))vars.put(node.outputs().get("verdict"),"FAIL");
                tasks.complete(task.getId(),vars);
            }
            fail("Missing owner wait");
        }finally{engine.close();}
    }
}
