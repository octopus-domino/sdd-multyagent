package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import static org.junit.jupiter.api.Assertions.*;

class RunPassportTest {
    private final ObjectMapper json=new ObjectMapper();
    private final UUID context=UUID.randomUUID();
    private final Instance run=new Instance(UUID.randomUUID(),UUID.randomUUID(),"engine","CALC","creator","ACTIVE","now");
    private final Work pin=new Work("pin","pin","knowledge.pin","SERVICE","worker","COMPLETE",Map.of(),"hash",
        Map.of("contextPackage",context.toString(),"_sdd",Map.of("contextId",context.toString())),"worker");
    private final Work draft=new Work("draft","author","agent.execute","AGENT","worker","COMPLETE",Map.of(),"sha",
        Map.of("artifact","original","_sdd",Map.of("artifactType","requirements")),"worker");
    private final Work pending=new Work("review","review","human.review","HUMAN","analyst","PENDING",Map.of("artifact","original"),"input",Map.of(),"");
    private final List<Work> work=List.of(pin,draft,pending);
    private RunPassport.View view(List<Work> rows,RunPassport.Activation a){
        return RunPassport.view("rev",run,rows,true,true,a,Map.of(),List.of());
    }
    @Test void existingLaunchCanOptInWithoutChangingItsPinHistoryOrTask()throws Exception{
        var original=json.writeValueAsString(work);
        var evidence=new BpmnProductEvidence(json);
        assertNull(SharedStoryContext.snapshot(json,evidence,work,context,"requirements"));
        var before=view(work,null);
        assertEquals("READY",before.availability());
        var activation=new RunPassport.Activation(context,RunPassport.validate(Map.of("contextMode","COMPACT","fullStages","api")),
            "operator","now",before.checkpoint());
        var restored=json.readValue(json.writeValueAsString(activation),RunPassport.Activation.class);
        var snapshot=SharedStoryContext.snapshot(json,evidence,work,context,"requirements",restored);
        assertEquals("draft",snapshot.board().get("currentProducer"));
        assertEquals("COMPACT",snapshot.policy().mode());
        assertEquals("ENABLED",view(work,restored).availability());
        assertEquals(original,json.writeValueAsString(work));
        // Policy changes invalidate concurrent settings forms without changing work.
        assertNotEquals(before.checkpoint(),view(work,restored).checkpoint());
        assertEquals(view(work,activation).checkpoint(),view(work,restored).checkpoint());
        assertEquals("NO_PIN",view(List.of(pending),null).availability());
        assertEquals("BUSY",view(List.of(pin,draft),null).availability());
        assertNotEquals(before.checkpoint(),view(List.of(pin,pending),null).checkpoint());
        var alien=new RunPassport.Activation(UUID.randomUUID(),activation.policy(),"admin","now","hash");
        assertNull(SharedStoryContext.snapshot(json,evidence,work,context,"requirements",alien));
        assertThrows(ApiError.class,()->RunPassport.validate(Map.of("contextMode","LEGACY")));
        assertThrows(ApiError.class,()->RunPassport.validate(Map.of("contextMode","FULL","runId","another")));
    }
    @Test void rolesSkillsAndBusinessScopeAreIndependent()throws Exception{
        var p=PracticeCatalog.calculator();
        assertEquals(9,p.roles().size());
        assertEquals(8,p.contracts().size());
        var types=new HashSet<String>();
        p.contracts().keySet().forEach(key->p.roles().get(key).outputs().forEach(type->{
            assertTrue(types.add(type));
            assertEquals(type,p.select(key,type,"produce").getFirst());
            assertTrue(p.select(key,type,"review").containsAll(List.of("review","boundaries")));
            assertFalse(p.roles().get(key).mission().contains("CALC"));
        }));
        assertEquals(BpmnProductOperations.artifactTypes(),types);
        assertThrows(ApiError.class,()->p.select("qa","code","produce"));
        assertThrows(ApiError.class,()->PracticeCatalog.bind("test","test",List.of("code")));
        var orders=PracticeCatalog.bind("Заказы","Java",List.of());
        assertEquals(p.contracts(),orders.contracts());
        assertEquals(List.of("requirements","integration"),orders.select("analyst","requirements","integration"));
        assertEquals(orders,json.readValue(json.writeValueAsString(orders),PracticeCatalog.Project.class));
    }
    @Test void targetedPracticeIsFrozenAndScoped()throws Exception{
        var base=PracticeCatalog.calculator();
        assertTrue(base.instructions(base.select("developer","code","produce")).contains("фокус"));
        assertEquals(List.of("review","boundaries"),base.select("architect","requirements","review"));
        assertTrue(base.select("qa","requirements","review").contains("accessibility"));
        var check=json.readTree("""
            [{"role":"qa","stage":"requirements","instruction":"Только для проекта"}]
            """);
        var p=PracticeCatalog.extend(base,check);
        var ids=p.select("qa","requirements","review");
        assertTrue(ids.contains("project-qa-requirements"));
        assertFalse(p.instructions(ids).contains("Только для проекта"));
        assertFalse(p.select("qa","test-plan","produce").contains("project-qa-requirements"));
        assertFalse(p.select("analyst","requirements","produce").contains("project-qa-requirements"));
        assertThrows(ApiError.class,()->PracticeCatalog.extend(p,check));
        assertEquals(p,json.readValue(json.writeValueAsString(p),PracticeCatalog.Project.class));
        var data=json.readTree("""
            {"acceptedDependencies":[{"nodes":[{"id":"REQ_UI"}]}]}
            """);
        assertTrue(PracticeCatalog.uiContext("implementation-plan",false,data).contains("фронтенд"));
        assertEquals("",PracticeCatalog.uiContext("requirements",false,json.createObjectNode()));
        assertEquals("",PracticeCatalog.uiContext("deployment",true,data));
    }
    @Test void countersAndKnowledgeNeverExposeDocumentBodies(){
        var body=json.createObjectNode().put("id",UUID.randomUUID().toString());
        var usage=body.putObject("usage").put("input_tokens",100).put("output_tokens",20).put("cached_input_tokens",70);
        var meter=RunPassport.Meter.read(body,"qa","code","review");
        assertEquals(70L,meter.cached());assertEquals(100L,meter.input());
        usage.remove("output_tokens");
        assertNull(RunPassport.Meter.read(body,"qa","code","review").input());
        var items=json.createArrayNode();
        items.addObject().put("documentId","guide").put("revision","1").put("content","private text");
        assertFalse(RunPassport.documents(items).toString().contains("private text"));
    }

    @Test void migrateExistingObjectRunWithoutRewritingHistoryOrReusingOpinion()throws Exception{
        var original=json.writeValueAsString(work);
        var evidence=new BpmnProductEvidence(json);
        var config=new HashMap<>(Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","8"));
        RunPassport.Activation previous=null;
        SharedStoryContext old=null;
        for(String pin:List.of("","2:"+"a".repeat(64),"3:"+"b".repeat(64),"")){
            if(pin.isEmpty())config.remove("modelPin");else config.put("modelPin",pin);
            var view=view(work,previous);
            var next=new RunPassport.Activation(context,RunPassport.validate(config),"operator","now",view.checkpoint());
            var snap=SharedStoryContext.snapshot(json,evidence,work,context,"requirements",next);
            if(old!=null)assertNotEquals(old.opinionKey(json),snap.opinionKey(json));
            assertEquals(pin,snap.board().getOrDefault("modelPin",""));
            assertEquals(original,json.writeValueAsString(work));
            assertNotEquals(view.checkpoint(),view(work,next).checkpoint());
            previous=next;old=snap;
        }
    }

    @Test void pausedTaskMatchesAllDispatchesWithoutChangingTheCheckpoint(){
        var task=new Work("auto","tests","agent.execute","AGENT","worker","PENDING",Map.of(),"hash",Map.of(),"",0,"operation-token-limit");
        var paused=view(List.of(pin,draft,task),null);
        assertEquals(Map.of("auto",org.sdd.orchestrator.Workflow.hash(run.id()+"|auto")),paused.pausedTaskKeys());
        assertTrue(view(work,null).pausedTaskKeys().isEmpty());
        assertEquals(paused.checkpoint(),view(List.of(pin,draft,task),null).checkpoint());
    }
}
