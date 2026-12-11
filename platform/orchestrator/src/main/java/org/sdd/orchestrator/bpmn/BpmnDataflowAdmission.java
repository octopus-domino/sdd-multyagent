package org.sdd.orchestrator.bpmn;

import java.io.StringReader;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;

/** Definite assignment on all reachable paths of the admitted sequential/exclusive BPMN subset. */
public final class BpmnDataflowAdmission {
    private static final String B=DraftProcessCompiler.BPMN;
    private BpmnDataflowAdmission(){}
    public record Problem(String activity,String message){}
    public static List<Problem> check(DraftProcessCompiler.Compiled compiled,Set<String> initial){
        try{
            var factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var document=factory.newDocumentBuilder().parse(new InputSource(new StringReader(compiled.xml())));
            var process=(Element)document.getElementsByTagNameNS(B,"process").item(0);
            Map<String,Element> activities=new LinkedHashMap<>();
            Map<String,List<String>> incoming=new HashMap<>();
            List<Element> flows=new ArrayList<>();
            String start=null;
            for(var item=process.getFirstChild();item!=null;item=item.getNextSibling())if(item instanceof Element e){
                String type=e.getLocalName(),id=e.getAttribute("id");
                if("sequenceFlow".equals(type)){flows.add(e);incoming.computeIfAbsent(e.getAttribute("targetRef"),k->new ArrayList<>()).add(e.getAttribute("sourceRef"));}
                else{
                    activities.put(id,e);
                    if("startEvent".equals(type))start=id;
                    if("parallelGateway".equals(type))return List.of(new Problem(id,"Parallel split/join is not admitted until token and data-race analysis is implemented"));
                }
            }
            if(start==null)return List.of(new Problem("","Missing start event"));
            Set<String> universe=new HashSet<>(initial);compiled.nodes().values().forEach(n->universe.addAll(n.outputs().values()));
            Map<String,Set<String>> in=new HashMap<>(),out=new HashMap<>();
            for(String id:activities.keySet()){in.put(id,new HashSet<>(universe));out.put(id,new HashSet<>(universe));}
            in.put(start,new HashSet<>(initial));out.put(start,new HashSet<>(initial));
            boolean changed;
            // Greatest fixed point for definite assignment; intersection at every exclusive merge.
            do{
                changed=false;
                for(String id:activities.keySet()){
                    Set<String> before=new HashSet<>(universe);
                    if(id.equals(start))before=new HashSet<>(initial);
                    else{
                        List<String> predecessors=incoming.getOrDefault(id,List.of());
                        if(predecessors.isEmpty())return List.of(new Problem(id,"Missing predecessor"));
                        for(String predecessor:predecessors)before.retainAll(out.get(predecessor));
                    }
                    Set<String> after=new HashSet<>(before);
                    Node work=compiled.nodes().get(id);if(work!=null)after.addAll(work.outputs().values());
                    changed|=!before.equals(in.put(id,before));changed|=!after.equals(out.put(id,after));
                }
            }while(changed);
            List<Problem> problems=new ArrayList<>();
            for(Node node:compiled.nodes().values()){
                for(var entry:node.inputs().entrySet())if(!in.get(node.activityId()).contains(entry.getValue()))
                    problems.add(new Problem(node.activityId(),"Input "+entry.getKey()+" is not produced on every incoming path"));
            }
            for(Element flow:flows){
                var conditions=flow.getElementsByTagNameNS(B,"conditionExpression");
                if(conditions.getLength()==0)continue;
                String expression=conditions.item(0).getTextContent();
                var match=java.util.regex.Pattern.compile("^\\$\\{(sddv_[a-f0-9]+) (?:==|!=) '[A-Z][A-Z0-9_]{0,39}'\\}$").matcher(expression);
                if(!match.matches()||!out.get(flow.getAttribute("sourceRef")).contains(match.group(1)))
                    problems.add(new Problem(flow.getAttribute("id"),"Gateway condition reads a value not produced on every incoming path"));
            }
            return List.copyOf(problems);
        }catch(Exception invalid){return List.of(new Problem("","Invalid executable dataflow"));}
    }
}
