package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;
import static org.sdd.orchestrator.bpmn.DiagramSync.JSON;

class DiagramSyncTest {
    private final UUID project=UUID.randomUUID();
    private final ProductGraph graph=new ProductGraph();
    private ProductGraphStore.Frame snapshot(){
        return new ProductGraphStore.Frame("head",4,List.of(),graph.nodes.values(),graph.stale,List.of(),project);
    }
    private ObjectNode request(String mode,String xml){
        return JSON.createObjectNode().put("diagramId","test").put("project",project.toString()).put("head","head")
            .put("mode",mode).put("title","Пример").put("direction","PUSH").put("xml",xml);
    }
    private void approve(DiagramSync.Preview result){
        var patch=JSON.createObjectNode().put("ref","diagram/test");
        patch.putArray("paths");
        patch.set("notes",result.notes());
        ProductModel.validate(graph,patch);
    }
    private static String page(String content){
        return "<mxGraphModel><root><mxCell id='0'/><mxCell id='1' parent='0'/>"+content+"</root></mxGraphModel>";
    }
    private static final String C4="<mxCell id='a' parent='1' vertex='1' value='Calc&#10;[Component]&#10;API · Math&#10;Server'><mxGeometry x='17'/></mxCell>";
    @Test void componentRoundTripKeepsLayoutAndRemovesOnlyManagedLinks(){
        var req=request("C4",page(C4+C4.replace("'a'","'b'").replace("Calc","Web")+
            "<mxCell id='link' parent='1' edge='1' source='a' target='b' value='uses'/>"));
        var first=DiagramSync.preview(snapshot(),req.put("share",true));
        assertTrue(graph.nodes.isEmpty());
        assertEquals(2,first.notes().size());
        approve(first);
        var unchanged=DiagramSync.preview(snapshot(),req.put("xml",first.xml().replace("x=\"17\"","x=\"31\"")));
        assertTrue(unchanged.notes().isEmpty());
        var changed=DiagramSync.preview(snapshot(),req.put("xml",unchanged.xml().replace("Math","Algebra")
            .replaceAll("<mxCell [^>]*edge=\"1\"[^>]*/>","")).put("share",false));
        assertEquals(2,changed.notes().size());
        for(var note:changed.notes()){
            assertTrue(note.path("links").isEmpty());
            assertTrue(note.path("share").asBoolean());
            assertTrue(note.has("expected"));
        }
        approve(changed);
        var latest=DiagramSync.preview(snapshot(),req.put("direction","PULL").put("xml",unchanged.xml()));
        assertTrue(latest.xml().contains("Algebra"));
        assertTrue(latest.xml().contains("x=\"31\""));
        assertFalse(latest.xml().contains("edge=\"1\""));
        assertTrue(DiagramSync.preview(snapshot(),req.put("xml",latest.xml()).put("direction","PUSH")).notes().isEmpty());
    }
    @Test void erChangesFieldWithoutDeletingHiddenObjects(){
        String table="<mxCell id='table' vertex='1' value='Account' style='swimlane'/>";
        String row="<mxCell id='col' vertex='1' parent='table' value='PK id : integer'/>";
        var req=request("ER",page(table+row+row.replace("'col'","'b'").replace("PK id","amount")));
        var first=DiagramSync.preview(snapshot(),req);
        approve(first);
        var edit=DiagramSync.preview(snapshot(),req.put("xml",first.xml().replace("amount : integer","amount : number ∗")));
        assertEquals(1,edit.notes().size());
        approve(edit);
        var latest=DiagramSync.preview(snapshot(),req.put("direction","PULL").put("xml",first.xml()));
        assertTrue(latest.xml().contains("amount : number"));
        assertEquals(2,graph.nodes.size());
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),req.put("direction","PUSH").put("xml",first.xml().replace("amount : integer","PK amount : integer"))));
    }
    private static final String BPMN="""
        <definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'
            xmlns:d='http://www.omg.org/spec/BPMN/20100524/DI' xmlns:dc='http://www.omg.org/spec/DD/20100524/DC'>
         <process id='P' isExecutable='false'>
          <startEvent id='start'/><task id='T' name='Запрос'/><sequenceFlow id='F' sourceRef='start' targetRef='T'/>
         </process>
         <d:BPMNDiagram id='D'><d:BPMNPlane id='plane' bpmnElement='P'>
          <d:BPMNShape id='s' bpmnElement='start'><dc:Bounds x='20' y='60' width='38' height='38'/></d:BPMNShape>
          <d:BPMNShape id='t' bpmnElement='T'><dc:Bounds x='240' y='60' width='120' height='90'/></d:BPMNShape>
          <d:BPMNEdge id='e' bpmnElement='F'/>
         </d:BPMNPlane></d:BPMNDiagram>
        </definitions>
        """;
    @Test void businessProcessRoundTripWithNewNodeAndFlow()throws Exception{
        var req=request("BPMN",BPMN);
        var first=DiagramSync.preview(snapshot(),req);
        var note=(ObjectNode)first.notes().get(0);
        assertEquals("PROCESS",note.path("kind").asText());
        var graphBody=(ObjectNode)JSON.readTree(note.path("body").asText());
        assertFalse(graphBody.toString().contains("Bounds"));
        ((ObjectNode)graphBody.at("/nodes/1")).put("name","Расчёт");
        graphBody.withArray("nodes").addObject().put("id","end").put("type","endEvent").put("name","Итог");
        graphBody.withArray("flows").addObject().put("id","result").put("source","T").put("target","end").put("name","Готово");
        note.put("body",graphBody.toString());
        approve(first);
        var pull=DiagramSync.preview(snapshot(),req.put("direction","PULL"));
        assertTrue(pull.xml().contains("Расчёт"));
        assertTrue(pull.xml().contains("x=\"240\""));
        assertTrue(pull.xml().contains("waypoint"));
        assertTrue(DiagramSync.preview(snapshot(),req.put("direction","PUSH").put("xml",pull.xml())).notes().isEmpty());
        assertThrows(ApiError.class,()->ProductModel.normalize("PROCESS",graphBody.toString().replace("\"target\":\"end\"","\"target\":\"absent\"")));
    }
    @Test void onlySharedGraphDataReachesEverySdlcStage(){
        var req=request("BPMN",BPMN).put("share",true);
        approve(DiagramSync.preview(snapshot(),req));
        var shared=ProductGraphStore.shared(graph);
        assertEquals(1,shared.size());
        assertFalse(shared.getFirst().body().contains("BPMNPlane"));
        for(var stage:BpmnProductOperations.artifactTypes())
            assertEquals(shared,ModelContext.select(shared,JSON.createObjectNode(),stage),stage);
    }
    @Test void rejectsCrossProjectStaleExecutableAndUnknownBindings(){
        var req=request("C4",page(C4));
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),req.put("project","other")));
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),request("C4",page(C4)).put("head","old")));
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),request("C4",page(C4.replace("vertex=","sddKey='note:missing' vertex=")))));
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),request("BPMN",BPMN.replace("false","true"))));
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),request("ER","<!DOCTYPE mxfile><mxfile/>")));
        graph.stale.put("note:test",Set.of("dependency"));
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),request("C4",page(C4))));
        assertTrue(graph.nodes.isEmpty());
    }
    @Test void approvedArtifactBecomesLinkedOverlayOnlyOnSemanticChange(){
        var facts=JSON.createObjectNode().put("system","API").put("responsibility","Math").put("boundary","Server");
        var original=new ProductGraph.Node("accepted","A","Calc","ARCH_MODEL","CALC8/architecture-model",
            JSON.createObjectNode().put("statement",ModelFacts.render("ARCH_MODEL",facts)).toString(),List.of(),"",false,"sha",3);
        graph.nodes.put(original.key(),original);
        var xml=page(C4.replace("vertex=","sddKey='accepted' vertex="));
        assertTrue(DiagramSync.preview(snapshot(),request("C4",xml)).notes().isEmpty());
        var edit=DiagramSync.preview(snapshot(),request("C4",xml.replace("Math","New")));
        assertEquals("accepted",edit.notes().at("/0/links/0/target").asText());
        approve(edit);
        assertSame(original,graph.nodes.get("accepted"));
    }

    @Test void refreshLegacyDiagramDoesNotRevertChangedModelOrDropHiddenDependencies(){
        var req=request("C4",page(C4));
        var first=DiagramSync.preview(snapshot(),req);
        var original=first.notes().get(0);
        first.notes().addObject().put("id","req").put("title","ТЗ").put("body","Accepted")
            .put("share",false).putArray("links");
        ((ObjectNode)original).withArray("links").addObject().put("type","depends").put("target","note:req");
        approve(first);
        String key=first.keys().iterator().next();
        var legacy=page("<object id='a' sddKey='"+key+"' label='Calc&#10;[Component]&#10;API · Math'>"+
            "<mxCell vertex='1' parent='1'><mxGeometry x='42'/></mxCell></object>");
        var next=DiagramSync.preview(snapshot(),req.put("xml",legacy.replace("Math","Algebra")));
        assertEquals("note:req",next.notes().at("/0/links/0/target").asText());
        approve(next);
        graph.stale.put("note:test",Set.of("dependency"));
        req.put("xml",legacy);
        assertThrows(ApiError.class,()->DiagramSync.preview(snapshot(),req));
        var pulled=DiagramSync.preview(snapshot(),req.put("direction","PULL"));
        assertTrue(pulled.xml().contains("Algebra"));
        assertTrue(pulled.xml().contains("x=\"42\""));
        assertTrue(pulled.notes().isEmpty());
        req.put("xml",pulled.xml()).put("direction","PUSH").put("refreshed",true);
        assertTrue(DiagramSync.preview(snapshot(),req).notes().isEmpty());
        assertTrue(graph.stale.containsKey("note:test"));
        var changed=DiagramSync.preview(snapshot(),req.put("xml",pulled.xml().replace("Algebra","Arithmetic")));
        assertEquals("note:req",changed.notes().at("/0/links/0/target").asText());
        assertThrows(ApiError.class,()->approve(next));
    }
}
