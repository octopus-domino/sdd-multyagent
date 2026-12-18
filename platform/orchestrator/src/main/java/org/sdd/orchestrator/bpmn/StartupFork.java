package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** Only applied to a newly generated server package. Existing XML and live tokens remain pinned. */
final class StartupFork {
    private final Document doc;
    private final Element process,plane;
    private final Map<String,Element> ids=new HashMap<>();
    private StartupFork(Document doc){
        this.doc=doc;
        var all=doc.getElementsByTagName("*");
        for(int i=0;i<all.getLength();i++){
            var e=(Element)all.item(i);
            if(e.hasAttribute("id")&&ids.put(e.getAttribute("id"),e)!=null)throw new IllegalArgumentException();
        }
        process=ids.get(BmadPackage.ROOT);
        plane=(Element)ids.get("di_read").getParentNode();
    }
    private Element child(Element parent,String name,String id){
        var e=doc.createElementNS(doc.getDocumentElement().lookupNamespaceURI(name.split(":")[0]),name);
        if(id!=null){
            if(ids.putIfAbsent(id,e)!=null)throw new IllegalArgumentException();
            e.setAttribute("id",id);
        }
        parent.appendChild(e);
        return e;
    }
    private void bounds(Element shape,int x,int y,int width,int height){
        var box=child(shape,"dc:Bounds",null);
        box.setAttribute("x",""+x);box.setAttribute("y",""+y);
        box.setAttribute("width",""+width);box.setAttribute("height",""+height);
    }
    private void gate(String id,int center){
        child(process,"bpmn:parallelGateway",id);
        var shape=child(plane,"bpmndi:BPMNShape","di_"+id);
        shape.setAttribute("bpmnElement",id);
        bounds(shape,center-25,243,50,50);
    }
    private void flow(String id,String source,String target,int... points){
        var edge=child(process,"bpmn:sequenceFlow",id);
        edge.setAttribute("sourceRef",source);edge.setAttribute("targetRef",target);
        var line=child(plane,"bpmndi:BPMNEdge","di_"+id);
        line.setAttribute("bpmnElement",id);
        for(int i=0;i<points.length;i+=2){
            var p=child(line,"di:waypoint",null);
            p.setAttribute("x",""+points[i]);p.setAttribute("y",""+points[i+1]);
        }
    }
    static void apply(Document doc){
        var f=new StartupFork(doc);
        for(String chain:List.of("f1 start read","f2 read pin","f3 pin requirements")){
            var parts=chain.split(" ");
            var edge=f.ids.get(parts[0]);
            if(!parts[1].equals(edge.getAttribute("sourceRef"))||!parts[2].equals(edge.getAttribute("targetRef")))
                throw new IllegalArgumentException("Unexpected startup topology");
            f.process.removeChild(edge);f.plane.removeChild(f.ids.get("di_"+parts[0]));
        }
        f.gate("parallelInputs",225);
        f.gate("inputsReady",600);
        for(String id:List.of("read","pin")){
            var shape=f.ids.get("di_"+id);
            shape.setTextContent("");
            f.bounds(shape,335,id.equals("read")?126:322,154,88);
        }
        f.flow("startInputs","start","parallelInputs",155,268,200,268);
        f.flow("fetchStory","parallelInputs","read",225,243,225,170,335,170);
        f.flow("fetchKnowledge","parallelInputs","pin",225,293,225,366,335,366);
        f.flow("storyLoaded","read","inputsReady",489,170,600,170,600,243);
        f.flow("knowledgeLoaded","pin","inputsReady",489,366,600,366,600,293);
        f.flow("beginAnalysis","inputsReady","requirements",625,268,675,268);
    }
}
