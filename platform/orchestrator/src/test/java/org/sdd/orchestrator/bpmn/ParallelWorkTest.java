package org.sdd.orchestrator.bpmn;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

class ParallelWorkTest {
    private Node service(String id,String op,String stage,String input,String output){
        return new Node(id,Kind.SERVICE,"",op,1,Map.of("source",input),Map.of("target",output),"",Map.of("artifactType",stage),"EXISTING");
    }
    private List<BpmnDataflowAdmission.Problem> check(String split,String join,String edges,Node left,Node right){
        var xml=new StringBuilder("<definitions xmlns=\""+DraftProcessCompiler.BPMN+"\"><process>");
        xml.append("<startEvent id='start'/><"+split+" id='split'/><userTask id='a'/><userTask id='b'/>");
        xml.append("<"+join+" id='join'/><userTask id='consume'/><endEvent id='end'/>");
        for(String pair:edges.split(" ")){
            String[] ids=pair.split("-");
            xml.append("<sequenceFlow sourceRef='"+ids[0]+"' targetRef='"+ids[1]+"'/>");
        }
        xml.append("</process></definitions>");
        var consumer=new Node("consume",Kind.SERVICE,"","product.ready",1,Map.of("one","x","two","y"),Map.of());
        return BpmnDataflowAdmission.check(new DraftProcessCompiler.Compiled(xml.toString(),
            Map.of("a",left,"b",right,"consume",consumer)),Set.of("input"));
    }
    private final String parallel="parallelGateway",exclusive="exclusiveGateway";
    private final String path="start-split split-a split-b a-join b-join join-consume consume-end";
    private final Node a=service("a","kaneo.story.read","","input","x"),b=service("b","knowledge.pin","","input","y");
    @Test void allBranchesArriveAndExclusiveGatewaysStillIntersect(){
        assertTrue(check(parallel,parallel,path,a,b).isEmpty());
        assertEquals(2,check(exclusive,exclusive,path,a,b).size());
        for(var bad:List.of(path+" split-a",path+" a-consume",path+" start-join",path.replace("b-join","b-end"),path+" join-b"))
            assertFalse(check(parallel,parallel,bad,a,b).isEmpty(),bad);
        assertFalse(check(exclusive,parallel,path,a,b).isEmpty());
        assertFalse(check(parallel,exclusive,path,a,b).isEmpty());
    }
    @Test void independentValidationAcrossAllStages(){
        for(String stage:BpmnProductOperations.artifactTypes()){
            var first=service("a","artifact.validate",stage,"input","x");
            var second=service("b","artifact.validate",stage.equals("api")?"code":"api","input","y");
            assertTrue(check(parallel,parallel,path,first,second).isEmpty());
            assertFalse(ParallelWork.independent(List.of(first,service("b","stage.receive",stage,"input","y"))));
        }
    }
    @Test void rejectRacesAndHiddenWrites(){
        for(var other:List.of(service("b","knowledge.pin","","x","y"),service("b","knowledge.pin","","input","x"),
            service("b","git.commit","","input","y"),service("b","kaneo.task.create","","input","y"),
            service("b","agent.execute","","input","y"),service("b","kaneo.story.read","","input","y")))
            assertFalse(check(parallel,parallel,path,a,other).isEmpty());
    }

    @Test void newBmadPackageCanPublishWithBothInputs()throws Exception{
        var catalog=new TemplateCatalog(new com.fasterxml.jackson.databind.ObjectMapper());
        var group=catalog.packageFor(BmadPackage.ROOT);
        var raw=new LinkedHashMap<String,String>();
        for(var item:group)raw.put(item.id(),catalog.xml(item.id()));
        var xml=BmadPackage.generate(raw);
        assertTrue(xml.get(BmadPackage.ROOT).contains("parallelGateway"));
        assertFalse(raw.get(BmadPackage.ROOT).contains("parallelGateway"));
        var sources=group.stream().map(t->new BpmnPackageCompiler.Source(UUID.randomUUID(),t.id(),t.revision(),
            org.sdd.orchestrator.Workflow.hash(xml.get(t.id())),xml.get(t.id()))).toList();
        var expanded=new BpmnPackageCompiler().expand(sources.getFirst(),sources);
        var humans=new HashMap<String,String>();
        for(String role:List.of("analyst","architect","product","lead","developer","peer","qa","sdet","devops","operations","security"))
            humans.put(role,role+"-reviewer");
        var result=BpmnProductRuntimeSupport.check(expanded.xml(),humans);
        assertTrue(result.ready(),result.toString());
    }
}
