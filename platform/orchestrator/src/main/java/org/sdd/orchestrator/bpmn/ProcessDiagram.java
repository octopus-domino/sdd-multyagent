package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;
import org.w3c.dom.Element;
import static org.sdd.orchestrator.bpmn.DiagramSync.*;

/** Non-executable business graph. DI, annotations and vendor data never enter agent context. */
final class ProcessDiagram {
    private static final String NS="http://www.omg.org/spec/BPMN/20100524/MODEL";
    private static final String DI="http://www.omg.org/spec/BPMN/20100524/DI";
    private static final String DC="http://www.omg.org/spec/DD/20100524/DC";
    private static final String WAY="http://www.omg.org/spec/DD/20100524/DI";
    private static final Set<String> TYPES=Set.of("startEvent","endEvent","task","userTask","manualTask",
        "serviceTask","businessRuleTask","sendTask","receiveTask","exclusiveGateway","inclusiveGateway",
        "parallelGateway","intermediateCatchEvent","intermediateThrowEvent","eventBasedGateway","callActivity");
    private final Element process,plane;
    private final Map<String,Element> elements=new LinkedHashMap<>(),visuals=new LinkedHashMap<>();
    ProcessDiagram(Element root){
        var ps=root.getElementsByTagNameNS(NS,"process");
        var planes=root.getElementsByTagNameNS(DI,"BPMNPlane");
        check(ps.getLength()==1&&planes.getLength()==1&&root.getElementsByTagNameNS(NS,"collaboration").getLength()==0,"scope");
        process=(Element)ps.item(0);
        plane=(Element)planes.item(0);
        check(!process.getAttribute("id").isBlank()&&process.getAttribute("id").equals(plane.getAttribute("bpmnElement")),"scope");
        for(var e:children(process)){
            if(!NS.equals(e.getNamespaceURI()))continue;
            String type=e.getLocalName();
            if(Set.of("documentation","extensionElements","textAnnotation","association","group","laneSet").contains(type))continue;
            check(TYPES.contains(type)||type.equals("sequenceFlow"),"scope");
            check(elements.put(e.getAttribute("id"),e)==null,"duplicate");
        }
        for(var el:children(plane))if(el.hasAttribute("bpmnElement"))
            check(visuals.put(el.getAttribute("bpmnElement"),el)==null,"duplicate");
    }
    static JsonNode validate(JsonNode spec){
        check(spec.isObject()&&spec.size()==2&&spec.path("nodes").isArray()&&spec.path("flows").isArray()
            &&!spec.path("nodes").isEmpty()&&spec.path("nodes").size()+spec.path("flows").size()<=500,"process");
        var ids=new HashSet<String>();
        var nodes=new HashMap<String,String>();
        for(String group:List.of("nodes","flows"))for(var row:spec.path(group)){
            String id=row.path("id").asText();
            check(row.isObject()&&row.path("id").isTextual()&&id.matches("[\\p{L}_][\\p{L}0-9._-]{0,149}")&&ids.add(id)
                &&row.path("name").isTextual()&&row.path("name").asText().length()<=480
                &&row.path("name").asText().chars().noneMatch(i->Character.isISOControl(i)&&i!='\n'&&i!='\t'),"process");
            if(group.equals("nodes")){
                String type=row.path("type").asText();
                check(row.size()==3&&TYPES.contains(type),"process");
                nodes.put(id,type);
            }else{
                var a=nodes.get(row.path("source").asText());
                var b=nodes.get(row.path("target").asText());
                check(row.size()==4&&a!=null&&b!=null&&!a.equals("endEvent")&&!b.equals("startEvent"),"flow");
            }
        }
        return spec;
    }
    JsonNode read(){
        var graph=JSON.createObjectNode();
        var nodes=graph.putArray("nodes");
        var flows=graph.putArray("flows");
        elements.forEach((id,el)->{
            boolean flow=el.getLocalName().equals("sequenceFlow");
            var row=(flow?flows:nodes).addObject().put("id",id).put("name",el.getAttribute("name"));
            if(flow)row.put("source",el.getAttribute("sourceRef")).put("target",el.getAttribute("targetRef"));
            else row.put("type",el.getLocalName());
        });
        return validate(graph);
    }
    private static Element add(Element parent,String ns,String tag){
        var el=parent.getOwnerDocument().createElementNS(ns,tag);
        parent.appendChild(el);
        return el;
    }
    private static void remove(Element el){
        if(el!=null)el.getParentNode().removeChild(el);
    }
    private static boolean ref(Element e){
        return NS.equals(e.getNamespaceURI())&&Set.of("incoming","outgoing").contains(e.getLocalName());
    }
    private void waypoint(Element edge,String id){
        var shape=visuals.get(id);
        check(shape!=null,"layout");
        var bounds=(Element)shape.getElementsByTagNameNS(DC,"Bounds").item(0);
        check(bounds!=null,"layout");
        var point=add(edge,WAY,"di:waypoint");
        for(String axis:List.of("x","y")){
            try{
                double v=Double.parseDouble(bounds.getAttribute(axis))+
                    Double.parseDouble(bounds.getAttribute(axis.equals("x")?"width":"height"))/2;
                check(Double.isFinite(v),"layout");
                point.setAttribute(axis,Double.toString(v));
            }catch(NumberFormatException ex){check(false,"layout");}
        }
    }
    void apply(JsonNode spec){
        validate(spec);
        var desired=new LinkedHashMap<String,JsonNode>();
        for(String group:List.of("nodes","flows"))for(var row:spec.path(group))desired.put(row.path("id").asText(),row);
        var all=process.getOwnerDocument().getElementsByTagName("*");
        var reserved=new HashSet<String>();
        for(int i=0;i<all.getLength();i++){
            var el=(Element)all.item(i);
            if(el.hasAttribute("id"))check(reserved.add(el.getAttribute("id")),"duplicate");
        }
        for(var entry:elements.entrySet()){
            String id=entry.getKey();
            var el=entry.getValue();
            if(!desired.containsKey(id)){
                // Do not strand lane membership, annotations, default flows or extension references.
                for(int i=0;i<all.getLength();i++){
                    var e=(Element)all.item(i);
                    if(e==el||e==visuals.get(id)||ref(e)||"sequenceFlow".equals(e.getLocalName()))continue;
                    check(!e.getTextContent().strip().equals(id),"scope");
                    var attrs=e.getAttributes();
                    for(int j=0;j<attrs.getLength();j++)check(!attrs.item(j).getNodeValue().equals(id),"scope");
                }
                remove(el);remove(visuals.get(id));
            }else children(el).stream().filter(ProcessDiagram::ref).forEach(ProcessDiagram::remove);
        }
        int position=0;
        for(var entry:desired.entrySet()){
            String id=entry.getKey();
            var row=entry.getValue();
            String type=row.path("type").asText("sequenceFlow");
            boolean flow=type.equals("sequenceFlow");
            var el=elements.get(id);
            if(el==null){
                check(reserved.add(id)&&!desired.containsKey(id+"_di")&&reserved.add(id+"_di"),"duplicate");
                el=add(process,NS,"bpmn:"+type);
                el.setAttribute("id",id);
                elements.put(id,el);
                var shape=add(plane,DI,flow?"bpmndi:BPMNEdge":"bpmndi:BPMNShape");
                shape.setAttribute("id",id+"_di");shape.setAttribute("bpmnElement",id);
                visuals.put(id,shape);
                if(!flow){
                    var bounds=add(shape,DC,"dc:Bounds");
                    bounds.setAttribute("x",String.valueOf(80+position%5*175));
                    bounds.setAttribute("y",String.valueOf(80+position/5*140));
                    boolean small=type.endsWith("Event")||type.endsWith("Gateway");
                    bounds.setAttribute("width",small?"48":"110");bounds.setAttribute("height",small?"48":"80");
                }
            }else if(!type.equals(el.getLocalName())){
                check(!flow&&!"sequenceFlow".equals(el.getLocalName())&&children(el).isEmpty(),"scope");
                el=(Element)el.getOwnerDocument().renameNode(el,NS,"bpmn:"+type);
                elements.put(id,el);
            }
            el.setAttribute("name",row.path("name").asText());
            if(!flow){position++;continue;}
            String a=row.path("source").asText(),b=row.path("target").asText();
            if(!a.equals(el.getAttribute("sourceRef"))||!b.equals(el.getAttribute("targetRef"))){
                el.setAttribute("sourceRef",a);el.setAttribute("targetRef",b);
                var edge=visuals.get(id);
                check(edge!=null,"layout");
                children(edge).stream().filter(c->"waypoint".equals(c.getLocalName())).forEach(ProcessDiagram::remove);
                waypoint(edge,a);waypoint(edge,b);
            }
            add(elements.get(a),NS,"bpmn:outgoing").setTextContent(id);
            add(elements.get(b),NS,"bpmn:incoming").setTextContent(id);
        }
    }
}
