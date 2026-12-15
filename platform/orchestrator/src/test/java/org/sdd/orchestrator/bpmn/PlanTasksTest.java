package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlanTasksTest {
    private final ObjectMapper json=new ObjectMapper();
    private final UUID run=UUID.randomUUID();
    private final UUID batch=UUID.randomUUID();
    private ObjectNode plan(int size){
        var doc=json.createObjectNode().put("schemaVersion","1.0").put("stepId","implementation-plan")
            .put("title","План").put("summary","Результат").put("apiChange","NONE");
        doc.putObject("files");var nodes=doc.putArray("nodes");
        for(int i=1;i<=size;i++)nodes.addObject().put("kind","TASK").put("id","WORK_"+i)
            .put("role","developer").put("artifactType","code").put("title","Работа "+i)
            .put("statement","Проверить "+i).putArray("links").add("REQ_SUM");
        return doc;
    }

    @Test void granularityIsNotTheNumberOfGates(){
        for(int n:List.of(1,2,7,15,30,31,128,129,1000))assertEquals(n,PlanTasks.read(plan(n)).size());
        for(int n:List.of(0))assertThrows(ApiError.class,()->PlanTasks.read(plan(n)));
        for(var change:Map.of("role","qa","artifactType","requirements","id","WORK_1","kind","ADR").entrySet()){
            var doc=plan(2);
            ((ObjectNode)doc.at("/nodes/1")).put(change.getKey(),change.getValue());
            assertThrows(ApiError.class,()->PlanTasks.read(doc));
        }
        assertFalse(PracticeCatalog.calculator().instructions(List.of("implementation-plan")).contains("14 TASK"));
        assertTrue(BpmnAgentOutputBudget.planContract().contains("несколько раз"));
    }

    @Test void projectionKeepsEveryWorkIdAndRejectsDuplicateIds()throws Exception{
        var exporter=new BpmnOpenSpec(json);
        var req=json.createObjectNode().put("schemaVersion","1.0").put("stepId","requirements").put("title","ТЗ").put("summary","Итог");
        req.putObject("files");var nodes=req.putArray("nodes");
        nodes.addObject().put("kind","REQUIREMENT").put("id","REQ_SUM").put("title","Сумма").put("statement","Сложение").putArray("links");
        nodes.addObject().put("kind","CRITERION").put("id","AC_SUM").put("title","Сумма").put("statement","2 + 3 = 5").putArray("links").add("REQ_SUM");
        var doc=plan(2);
        var docs=new TreeMap<>(Map.of("requirements",req.toString(),"implementation-plan",doc.toString()));
        String path=BpmnOpenSpec.root(run)+"tasks.md";
        String tasks=exporter.stages(run,docs).get(path);
        assertTrue(tasks.contains("[ ] 1.1 WORK_1")&&tasks.contains("[ ] 1.2 WORK_2"));
        assertFalse(tasks.contains("1.3 "));
        docs.put("code",doc.deepCopy().put("stepId","code").toString());
        var done=exporter.stages(run,docs).get(path);
        assertTrue(done.contains("[x] 1.1 WORK_1")&&done.contains("[x] 1.2 WORK_2"));
        ((ObjectNode)doc.at("/nodes/1")).put("id","WORK_1");
        docs.put("implementation-plan",doc.toString());
        assertThrows(ApiError.class,()->exporter.stages(run,docs));
    }

    @Test void legacyTaskKeysAndEmptyStagesRemainDistinct(){
        var old=json.valueToTree(Map.of("code",new KaneoTaskExecutor.TaskRef("existing","developer","code","hash")));
        var direct=PlanTasks.select(run,"code",old);
        assertEquals("existing",direct.handle());
        assertEquals("existing",direct.prReference("story"));
        assertEquals(batch,direct.effect(batch,"existing"));
        var only=PlanTasks.select(run,"api",old);
        assertTrue(only.cards().isEmpty());
        assertNotEquals(only.handle(),PlanTasks.select(run,"architecture",old).handle());
        assertNotEquals(only.handle(),PlanTasks.select(UUID.randomUUID(),"api",old).handle());
        var client=mock(LocalJsonClient.class);
        var tracker=tracker(client);
        assertTrue(tracker.updateStage(run,batch,only,"artifact","sha",false,false).matches("[a-f0-9]{64}"));
        assertEquals(tracker.assignStage(run,batch,only,"architect",false),tracker.assignStage(run,batch,only,"architect",true));
        verifyNoInteractions(client);
    }

    private KaneoTaskExecutor tracker(LocalJsonClient client){
        return new KaneoTaskExecutor(client,json,new KaneoTaskExecutor.Config("team","project","todo","progress","done",
            Map.of("developer","dev")),"t".repeat(32));
    }
    @Test void twoItemsOneGateWithReadbackAndIndependentIdentities()throws Exception{batchScenario("");}
    @Test void resumeAfterCreationBeforeLinkAndAfterFirstLink()throws Exception{
        batchScenario("CREATED");
        batchScenario("LINKED");
        batchScenario("LOST_CREATE");
        batchScenario("LOST_LINK");
        batchScenario("CREATE_SENT");
        batchScenario("LINK_SENT");
    }
    private void batchScenario(String stop)throws Exception{
        var client=mock(LocalJsonClient.class);
        var tracker=tracker(client);
        var project=json.createObjectNode().put("id","project").put("workspaceId","team").putNull("archivedAt");
        var columns=project.putArray("columns");
        for(String slug:List.of("todo","progress","done"))columns.addObject().put("slug",slug).put("isFinal","done".equals(slug));
        when(client.kaneoRead(eq("project"),eq("project"),anyString())).thenReturn(project);
        var board=json.createObjectNode();
        board.set("data",project);
        board.putObject("pagination").put("page",1).put("totalPages",1);
        for(var column:columns)((ObjectNode)column).putArray("tasks");
        var planned=project.putArray("plannedTasks");
        when(client.kaneoBoard(eq("project"),eq(1),anyString())).thenReturn(board);
        var tasks=new LinkedHashMap<String,ObjectNode>();
        tasks.put("story",json.createObjectNode().put("id","story").put("projectId","project").put("workspaceId","team"));
        when(client.kaneoRead(eq("task"),anyString(),anyString())).thenAnswer(call->tasks.get((String)call.getArgument(1)));
        var links=json.createArrayNode();var comments=json.createArrayNode();
        when(client.kaneoRelated(eq("task-relation"),anyString(),anyString())).thenReturn(links);
        when(client.kaneoRelated(eq("comment"),anyString(),anyString())).thenReturn(comments);
        when(client.kaneoWrite(anyString(),anyString(),any(),anyString())).thenAnswer(call->{
            String op=call.getArgument(0),id=call.getArgument(1);ObjectNode body=call.getArgument(2);
            assertNotEquals("story",op.equals("status")||op.equals("comment")?id:"");
            switch(op){
                case "create" -> {
                    String key="card-"+tasks.size();
                    tasks.put(key,body.put("id",key).put("projectId","project").put("workspaceId","team"));
                    planned.add(body);
                    if(stop.equals("LOST_CREATE")&&planned.size()==1)throw new IllegalStateException("lost create response");
                }
                case "relation" -> {
                    links.add(body);
                    if(stop.equals("LOST_LINK")&&links.size()==1)throw new IllegalStateException("lost link response");
                }
                case "comment" -> comments.add(body.put("taskId",id).put("id","c"+comments.size()));
                case "assignee" -> tasks.get(id).set("userId",body.path("userId"));
                case "status" -> tasks.get(id).set("status",body.path("status"));
                default -> throw new AssertionError(op);
            }
            return body;
        });
        var bad=plan(2);((ObjectNode)bad.at("/nodes/1")).put("role","qa");
        assertThrows(ApiError.class,()->tracker.createMany(run,batch,"team","story",bad));
        assertEquals(1,tasks.size());
        var doc=plan(2);
        var journal=new EffectJournal(){
            final List<Event> rows=new ArrayList<>();
            boolean crashed;
            public List<Event> events(){return rows;}
            public void append(UUID id,String phase,String reference){
                rows.add(EffectJournal.event(id,phase,reference,"worker"));
                if(stop.equals(phase)&&!crashed){crashed=true;throw new IllegalStateException("lost worker");}
            }
        };
        if(!stop.isEmpty())assertThrows(IllegalStateException.class,()->
            tracker.createMany(run,batch,"team","story",doc,false,journal,false));
        if(stop.endsWith("_SENT")){
            assertThrows(ApiError.class,()->tracker.createMany(run,batch,"team","story",doc,false,journal,true));
            assertEquals(stop.equals("LINK_SENT")?2:1,tasks.size());
            assertEquals(0,links.size());
            return;
        }
        var refs=tracker.createMany(run,batch,"team","story",doc,false,journal,!stop.isEmpty());
        assertEquals(Set.of("WORK_1","WORK_2"),refs.keySet());
        assertEquals(2,links.size());
        assertEquals(refs,tracker.reconcileMany(run,batch,"team","story",doc));
        var stage=PlanTasks.select(run,"code",json.valueToTree(refs));
        assertEquals(List.of("card-1","card-2"),stage.cards());
        assertEquals("story",stage.prReference("story"));
        assertNotEquals(stage.effect(batch,"card-1"),stage.effect(batch,"card-2"));
        assertThrows(ApiError.class,()->tracker.assignStage(run,batch,stage,"qa",false));
        var assignment=tracker.assignStage(run,batch,stage,"developer",false);
        assertEquals(assignment,tracker.assignStage(run,batch,stage,"developer",true));
        UUID rework=UUID.randomUUID();
        var rev=tracker.updateStage(run,rework,stage,"Исправить","sha",true,false);
        assertEquals(rev,tracker.updateStage(run,rework,stage,"Исправить","sha",true,true));
        for(String card:stage.cards())assertEquals("progress",tasks.get(card).path("status").asText());
        UUID done=UUID.randomUUID();
        var result=tracker.updateStage(run,done,stage,"PR accepted",Workflow.hash("PR accepted"),false,false);
        assertEquals(result,tracker.updateStage(run,done,stage,"PR accepted",Workflow.hash("PR accepted"),false,true));
        assertEquals(result,tracker.updateStage(run,done,stage,"PR accepted",Workflow.hash("PR accepted"),false,false));
        for(String card:stage.cards())assertEquals("done",tasks.get(card).path("status").asText());
        assertEquals(4,comments.size());
        assertEquals(3,tasks.size());
        assertFalse(tasks.get("story").has("status"));
    }

    @Test void stageWithoutCardsCanReceiveAndReturnWorkButNotAnUnboundHandle()throws Exception{
        var product=new ProjectRegistryTest().product();
        var refs=json.writeValueAsString(Map.of("WORK_1",new KaneoTaskExecutor.TaskRef("card","developer","code","rev")));
        var history=new ArrayList<Work>();
        history.add(new Work("create","create","kaneo.task.createMany","SERVICE","worker","COMPLETE",Map.of(),"hash",Map.of("taskIds",refs),"actor"));
        var pick=new BpmnOperationContract.Node("pick",BpmnOperationContract.Kind.SERVICE,"","kaneo.task.pick",1,
            Map.of(),Map.of(),"",Map.of("artifactType","api"),"EXISTING");
        var input=Map.<String,Object>of("taskIds",refs);
        var issued=product.dispatch(new BpmnProductService.Context(run,batch,"team","story","actor",pick,input,history));
        var stored=BpmnProductRuntimeSupport.storedResult(issued.outputs(),issued.evidence());
        history.add(new Work("pick","pick","kaneo.task.pick","SERVICE","worker","COMPLETE",input,"hash",stored,"actor"));
        String handle=stored.get("taskId").toString();
        var receive=new BpmnOperationContract.Node("receive",BpmnOperationContract.Kind.SERVICE,"","stage.receive",1,
            Map.of(),Map.of(),"",Map.of("artifactType","api"),"EXISTING");
        var result=product.dispatch(new BpmnProductService.Context(run,batch,"team","story","actor",receive,Map.of("task",handle),history));
        assertEquals("0",result.outputs().get("count"));
        var back=new BpmnOperationContract.Node("back",BpmnOperationContract.Kind.SERVICE,"","kaneo.task.rework",1,
            Map.of(),Map.of(),"",Map.of(),"EXISTING");
        var data=new HashMap<String,Object>(Map.of("taskId",handle,"feedback","Исправить","revision","1"));
        var rework=new BpmnProductService.Context(run,batch,"team","story","actor",back,data,history);
        var receipt=product.dispatch(rework);
        assertEquals(true,receipt.evidence().get("stageOnly"));
        assertEquals(List.of(),receipt.evidence().get("kaneoTaskIds"));
        assertEquals(receipt.outputs(),product.dispatch(rework).outputs());
        for(String invalid:List.of("story","card",handle+"-other")){
            data.put("taskId",invalid);
            assertThrows(ApiError.class,()->product.dispatch(rework));
        }
    }

    @Test void onlyExactCompletedCreationCanIssueAStageHandle()throws Exception{
        var product=new ProjectRegistryTest().product();
        var refs=json.writeValueAsString(Map.of("WORK_1",new KaneoTaskExecutor.TaskRef("card","developer","code","rev")));
        var node=new BpmnOperationContract.Node("pick",BpmnOperationContract.Kind.SERVICE,"","kaneo.task.pick",1,
            Map.of(),Map.of(),"",Map.of("artifactType","api"),"EXISTING");
        var history=new ArrayList<Work>();
        var context=new BpmnProductService.Context(run,batch,"team","story","actor",node,Map.of("taskIds",refs),history);
        assertThrows(ApiError.class,()->product.dispatch(context));
        history.add(new Work("create","create","kaneo.task.createMany","SERVICE","worker","COMPLETE",Map.of(),"hash",Map.of("taskIds",refs),"actor"));
        var issued=product.dispatch(context);
        assertEquals(true,issued.evidence().get("stageOnly"));
        assertEquals(PlanTasks.select(run,"api",json.readTree(refs)).handle(),issued.outputs().get("taskId"));
        var forged=new BpmnProductService.Context(run,batch,"team","story","actor",node,Map.of("taskIds",refs.replace("card","other")),history);
        assertThrows(ApiError.class,()->product.dispatch(forged));
    }
}
