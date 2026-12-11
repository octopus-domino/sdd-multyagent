package org.sdd.orchestrator.bpmn;

import java.io.StringReader;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.sdd.common.ApiError;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/** Read-only projection of authoring XML; it never creates a second approval policy. */
public final class BpmnApprovalProjection {
    private BpmnApprovalProjection(){}
    public record Transition(String label,String targetId,String targetName){}
    public record Step(String activityId,String name,String role,String operation,String artifact,String approvalScope,List<Transition> next){}
    public static List<Step> extract(String xml){
        try{
            var f=DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);f.setXIncludeAware(false);f.setExpandEntityReferences(false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var parser=f.newDocumentBuilder();parser.setErrorHandler(new DefaultHandler());
            var doc=parser.parse(new InputSource(new StringReader(AuthoringXml.check(xml))));
            String ns=DraftProcessCompiler.BPMN,sdd=DraftProcessCompiler.SDD;
            var elements=doc.getElementsByTagNameNS(ns,"*");
            Map<String,Element> ids=new LinkedHashMap<>();
            Map<String,List<Element>> out=new LinkedHashMap<>();
            for(int i=0;i<elements.getLength();i++){
                Element e=(Element)elements.item(i);
                String id=e.getAttribute("id");
                if(!id.isBlank()&&ids.putIfAbsent(id,e)!=null)throw ApiError.invalid("bpmn-duplicate-id");
                if("sequenceFlow".equals(e.getLocalName()))out.computeIfAbsent(e.getAttribute("sourceRef"),k->new ArrayList<>()).add(e);
            }
            List<Step> rows=new ArrayList<>();
            for(Element e:ids.values()){
                String op=e.getAttributeNS(sdd,"operationKey");
                if(!"userTask".equals(e.getLocalName())||!Set.of("human.review","human.decide").contains(op)
                        ||!"HUMAN".equals(e.getAttributeNS(sdd,"executorKind")))continue;
                String artifact="";
                try{
                    var map=new com.fasterxml.jackson.databind.ObjectMapper().readTree(e.getAttributeNS(sdd,"inputMappings"));
                    if(map!=null&&map.isArray())for(var port:map)if("artifact".equals(port.path("port").asText()))artifact=port.path("source").asText();
                }catch(Exception invalid){/* A draft may have incomplete settings. Do not invent an input. */}
                String scope="";
                try{
                    var settings=new com.fasterxml.jackson.databind.ObjectMapper().readTree(e.getAttributeNS(sdd,"settings"));
                    if(settings!=null)scope=settings.path("approvalScope").asText("");
                }catch(Exception invalid){/* A draft may have incomplete settings. */}
                List<Transition> next=new ArrayList<>();
                for(Element flow:out.getOrDefault(e.getAttribute("id"),List.of()))
                    follow(flow,"",ids,out,new HashSet<>(),next);
                rows.add(new Step(e.getAttribute("id"),e.getAttribute("name"),e.getAttributeNS(sdd,"roleKey"),op,artifact,scope,List.copyOf(next)));
            }
            return List.copyOf(rows);
        }catch(ApiError e){throw e;}catch(Exception invalid){throw ApiError.invalid("bpmn-draft-invalid");}
    }
    private static String conditionLabel(Element edge,Map<String,Element> ids){
        String raw=edge.getAttributeNS(DraftProcessCompiler.SDD,"condition");
        if(!raw.isBlank())try{
            var condition=new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
            String value=condition.path("value").asText(),operator=condition.path("operator").asText();
            if("eq".equals(operator))return switch(value){
                case "APPROVE"->"Согласовано";case "REWORK"->"На доработку";case "REJECT"->"Отклонено";
                case "PASS"->"Проверка пройдена";case "FAIL"->"Проверка не пройдена";
                default->condition.path("field").asText()+" = "+value;
            };
            if("neq".equals(operator))return condition.path("field").asText()+" ≠ "+value;
            return "Неизвестное условие";
        }catch(Exception invalid){return "Некорректное условие";}
        Element source=ids.get(edge.getAttribute("sourceRef"));
        if(source!=null&&edge.getAttribute("id").equals(source.getAttribute("default")))return "По умолчанию";
        return "";
    }
    private static void follow(Element edge,String prefix,Map<String,Element> ids,Map<String,List<Element>> out,Set<String> seen,List<Transition> rows){
        String id=edge.getAttribute("id"),target=edge.getAttribute("targetRef"),label=edge.getAttribute("name");
        if(label.isBlank())label=conditionLabel(edge,ids);
        if(!seen.add(id)||rows.size()>=40)return;
        String path=prefix.isBlank()?label:label.isBlank()?prefix:prefix+" → "+label;
        Element node=ids.get(target);
        if(node==null){rows.add(new Transition(path,target,"Связь не найдена"));return;}
        if(node.getLocalName().endsWith("Gateway")){
            var edges=out.getOrDefault(target,List.of());
            if(!edges.isEmpty()){for(Element next:edges)follow(next,path,ids,out,new HashSet<>(seen),rows);return;}
        }
        rows.add(new Transition(path.isBlank()?"Далее":path,target,node.getAttribute("name")));
    }
}
