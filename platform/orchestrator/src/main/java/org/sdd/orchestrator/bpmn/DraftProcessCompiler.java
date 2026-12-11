package org.sdd.orchestrator.bpmn;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParser;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;

/**
 * Limited executable-profile compiler for isolated proof of concept.
 * No production deployment endpoint. Supports one process, flat control flow,
 * typed conditions and exact registered operations. Never accepts arbitrary expressions.
 */
public final class DraftProcessCompiler {
    public static final String BPMN="http://www.omg.org/spec/BPMN/20100524/MODEL";
    public static final String SDD="urn:sdd:bpmn:authoring:1";
    public static final String FLOWABLE="http://flowable.org/bpmn";
    private static final Set<String> NODES=Set.of("startEvent","endEvent","userTask","serviceTask",
        "exclusiveGateway","parallelGateway","sequenceFlow");
    private static final Set<String> STRUCTURAL=Set.of("documentation","incoming","outgoing","laneSet","lane","flowNodeRef",
        "dataObject","dataObjectReference","association");
    private static final Set<String> ROLES=Set.of("product","analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security");
    public record Compiled(String xml,Map<String,Node> nodes) {
        public Compiled {nodes=Map.copyOf(nodes);}
    }
    private final Map<String,Definition> catalog;
    private final ObjectMapper mapper=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    public DraftProcessCompiler(Collection<Definition> definitions) {
        Map<String,Definition> entries=new HashMap<>();
        for(Definition d:definitions)
            if(entries.putIfAbsent(d.key(),d)!=null)throw new IllegalArgumentException("duplicate operation");
        catalog=Map.copyOf(entries);
    }
    public Compiled compile(String xml,String processKey,Map<String,String> assignments) {
        return compile(xml,processKey,assignments,false,false);
    }
    /** Native persistent wait states instead of a synchronous network delegate. */
    public Compiled compileQueued(String xml,String processKey,Map<String,String> assignments) {
        return compile(xml,processKey,assignments,true,false);
    }
    public Compiled compileProduct(String xml,String processKey,Map<String,String> assignments){
        return compile(xml,processKey,assignments,true,true);
    }
    private Compiled compile(String xml,String processKey,Map<String,String> assignments,boolean queued,boolean product) {
        if(xml==null||xml.length()>(queued?1500000:240000)||!processKey.matches("[A-Za-z][A-Za-z0-9_]{0,80}"))
            throw new IllegalArgumentException("invalid model size or key");
        try {
            var factory=DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var parser=factory.newDocumentBuilder();parser.setErrorHandler(new DefaultHandler());
            var source=parser.parse(new InputSource(new StringReader(xml)));
            Element defs=source.getDocumentElement();
            require(BPMN.equals(defs.getNamespaceURI())&&"definitions".equals(defs.getLocalName()),"definitions");
            List<Element> processes=children(defs).stream().filter(e->BPMN.equals(e.getNamespaceURI())&&"process".equals(e.getLocalName())).toList();
            require(processes.size()==1,"one process");
            // Generate a NEW XML document; never deploy arbitrary author attributes or extensions.
            Document out=parser.newDocument();
            Element target=out.createElementNS(BPMN,"bpmn:definitions");out.appendChild(target);
            target.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,"xmlns:bpmn",BPMN);
            target.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,"xmlns:flowable",FLOWABLE);
            target.setAttribute("targetNamespace","urn:sdd:bpmn:isolated");
            Element process=out.createElementNS(BPMN,"bpmn:process");target.appendChild(process);
            process.setAttribute("id",processKey);process.setAttribute("isExecutable","true");
            Map<String,Element> activities=new LinkedHashMap<>();
            Map<String,Node> bindings=new LinkedHashMap<>();
            List<Element> flows=new ArrayList<>();
            for(Element in:children(processes.getFirst())) {
                require(BPMN.equals(in.getNamespaceURI()),"unsupported extension");
                String type=in.getLocalName();
                if(STRUCTURAL.contains(type))continue;
                require(NODES.contains(type),"unsupported node: "+type);
                String id=identifier(in.getAttribute("id"));
                require(!activities.containsKey(id),"duplicate id");
                Element e=out.createElementNS(BPMN,"bpmn:"+(queued&&"serviceTask".equals(type)?"userTask":type));process.appendChild(e);
                e.setAttribute("id",id);if(in.hasAttribute("name"))e.setAttribute("name",in.getAttribute("name"));
                activities.put(id,e);
                // No nested expressions, event definitions, listeners, multi-instance or scripts in this slice.
                for(Element child:children(in))require(BPMN.equals(child.getNamespaceURI())&&
                    Set.of("documentation","incoming","outgoing").contains(child.getLocalName()),"unsupported nested element");
                for(int i=0;i<in.getAttributes().getLength();i++){
                    org.w3c.dom.Node attr=in.getAttributes().item(i);String ns=attr.getNamespaceURI();
                    if(XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(ns))continue;
                    require((ns==null&&Set.of("id","name","sourceRef","targetRef","default").contains(attr.getLocalName()==null?attr.getNodeName():attr.getLocalName()))
                        ||(SDD.equals(ns)&&Set.of("executorKind","roleKey","operationKey","operationRevision","instruction","inputMappings","outputName","outputMappings","connectionRef","settings","taskBinding","condition","endOutcome").contains(attr.getLocalName())),
                        "unsupported attribute");
                }
                if("sequenceFlow".equals(type)) {flows.add(in);continue;}
                if("endEvent".equals(type)&&"STOPPED".equals(in.getAttributeNS(SDD,"endOutcome"))){
                    require(queued,"stop outcome requires queued profile");
                    e.appendChild(out.createElementNS(BPMN,"bpmn:terminateEventDefinition"));
                }
                if("exclusiveGateway".equals(type)&&in.hasAttribute("default"))e.setAttribute("default",identifier(in.getAttribute("default")));
                if("userTask".equals(type)||"serviceTask".equals(type)){
                    Kind kind=Kind.valueOf(in.getAttributeNS(SDD,"executorKind"));
                    require(("userTask".equals(type))==(kind==Kind.HUMAN),"executor mismatch");
                    String role=in.getAttributeNS(SDD,"roleKey"),key=in.getAttributeNS(SDD,"operationKey");
                    Definition d=catalog.get(key);require(d!=null&&d.kinds().contains(kind),"operation not admitted");
                    int rev=Integer.parseInt(in.getAttributeNS(SDD,"operationRevision"));require(rev==d.revision(),"operation revision");
                    Map<String,String> inputs=mapping(in.getAttributeNS(SDD,"inputMappings"),"source");
                    String rawOutputs=in.getAttributeNS(SDD,"outputMappings");
                    Map<String,String> outputs;
                    if(rawOutputs.isEmpty()){
                        outputs=new LinkedHashMap<>();
                        for(String port:d.outputs())outputs.put(port,variable(id+"."+port));
                    }else outputs=mapping(rawOutputs,"target");
                    // Prototype supports no connection-specific parameters or real external effects.
                    require(in.getAttributeNS(SDD,"connectionRef").isBlank(),"connection not admitted");
                    String settings=in.getAttributeNS(SDD,"settings");
                    Map<String,String> parameters=new LinkedHashMap<>();
                    if(!settings.isBlank()){
                        JsonNode rawSettings=mapper.readTree(settings);
                        require(rawSettings.isObject()&&rawSettings.size()<=16,"provider settings");
                        rawSettings.fields().forEachRemaining(entry->{require(entry.getValue().isTextual()&&entry.getValue().asText().length()<=300,"provider parameter");parameters.put(entry.getKey(),entry.getValue().asText());});
                    }
                    require(product||parameters.isEmpty(),"provider settings not admitted");
                    require(inputs.keySet().equals(d.inputs())&&outputs.keySet().equals(d.outputs()),"port contract");
                    require(kind==Kind.SERVICE||ROLES.contains(role),"role");
                    if(kind==Kind.HUMAN){
                        String actor=assignments.get(role);
                        require(actor!=null&&actor.matches("[A-Za-z0-9_-]{1,80}"),"assignment");
                        e.setAttributeNS(FLOWABLE,"flowable:assignee",actor);
                    }else if(queued)e.setAttributeNS(FLOWABLE,"flowable:assignee","sdd-bpmn-worker");
                    else e.setAttributeNS(FLOWABLE,"flowable:delegateExpression","${sddOperation}");
                    String binding=in.getAttributeNS(SDD,"taskBinding");
                    Node node=new Node(id,kind,role,key,rev,inputs,outputs,in.getAttributeNS(SDD,"instruction"),parameters,binding.isBlank()?"EXISTING":binding);
                    if(product)BpmnProductOperations.validateSettings(node);
                    bindings.put(id,node);
                }
            }
            Set<String> nodeIds=new HashSet<>(activities.keySet());for(Element in:flows)nodeIds.remove(in.getAttribute("id"));
            require(nodeIds.size()<=(queued?600:100)&&flows.size()<=(queued?1000:240),"too many nodes");
            Map<String,List<String>> edges=new HashMap<>();
            Map<String,Integer> incoming=new HashMap<>();
            for(Element in:flows){
                String id=in.getAttribute("id"),a=identifier(in.getAttribute("sourceRef")),b=identifier(in.getAttribute("targetRef"));
                require(nodeIds.contains(a)&&nodeIds.contains(b),"invalid edge");
                Element e=activities.get(id);e.setAttribute("sourceRef",a);e.setAttribute("targetRef",b);
                edges.computeIfAbsent(a,x->new ArrayList<>()).add(b);incoming.merge(b,1,Integer::sum);
                String rawCondition=in.getAttributeNS(SDD,"condition");
                if(!rawCondition.isEmpty()){
                    JsonNode conditionData=mapper.readTree(rawCondition);
                    require(conditionData.isObject()&&conditionData.size()==3&&conditionData.path("field").isTextual()
                        &&conditionData.path("operator").isTextual()&&conditionData.path("value").isTextual(),"condition contract");
                    String field=variable(conditionData.path("field").asText()),value=conditionData.path("value").asText();
                    String operator=conditionData.path("operator").asText();
                    require(Set.of("eq","neq").contains(operator),"unsupported condition operator");
                    require("exclusiveGateway".equals(activities.get(a).getLocalName()),"condition source");
                    require(value.matches("[A-Z][A-Z0-9_]{0,39}"),"condition value");
                    Element condition=out.createElementNS(BPMN,"bpmn:conditionExpression");
                    condition.setTextContent("${"+field+("eq".equals(operator)?" == ":" != ")+"'"+value+"'}");e.appendChild(condition);
                }else if("exclusiveGateway".equals(activities.get(a).getLocalName())){
                    // The single unconditional path is the explicit default.
                    require(id.equals(activities.get(a).getAttribute("default")),"gateway default required");
                }
            }
            List<String> starts=nodeIds.stream().filter(id->"startEvent".equals(activities.get(id).getLocalName())).toList();
            require(starts.size()==1&&nodeIds.stream().anyMatch(id->"endEvent".equals(activities.get(id).getLocalName())),"start/end");
            Set<String> reached=new HashSet<>();ArrayDeque<String> queue=new ArrayDeque<>(starts);
            while(!queue.isEmpty()){String n=queue.remove();if(reached.add(n))queue.addAll(edges.getOrDefault(n,List.of()));}
            require(reached.equals(nodeIds),"unreachable node");
            for(String id:nodeIds){
                String type=activities.get(id).getLocalName();int n=incoming.getOrDefault(id,0),m=edges.getOrDefault(id,List.of()).size();
                require("startEvent".equals(type)?n==0&&m==1:"endEvent".equals(type)?n>0&&m==0:n>0&&m>0,"disconnected node");
                if(queued&&("userTask".equals(type)||"serviceTask".equals(type)))require(m==1,"use explicit gateway after a task");
            }
            if(queued){
                // No gateway-only loop may run forever inside one engine transaction.
                Set<String> automatic=new HashSet<>(nodeIds);automatic.removeAll(bindings.keySet());
                for(String id:automatic)checkAcyclic(id,automatic,edges,new HashSet<>(),new HashSet<>());
            }
            var tf=TransformerFactory.newInstance();tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET,"");
            StringWriter writer=new StringWriter();tf.newTransformer().transform(new DOMSource(out),new StreamResult(writer));
            return new Compiled(writer.toString(),bindings);
        }catch(IllegalArgumentException ex){throw ex;}
        catch(Exception ex){throw new IllegalArgumentException("model rejected",ex);}
    }
    private static void checkAcyclic(String id,Set<String> automatic,Map<String,List<String>> edges,Set<String> active,Set<String> done){
        if(!automatic.contains(id)||done.contains(id))return;
        require(active.add(id),"loop without wait state");
        for(String target:edges.getOrDefault(id,List.of()))checkAcyclic(target,automatic,edges,active,done);
        active.remove(id);done.add(id);
    }
    static String identifier(String value){require(value.matches("[A-Za-z][A-Za-z0-9_]{0,100}"),"identifier");return value;}
    /** Stable injective encoding of source/target paths as safe Flowable variable identifiers. */
    public static String variable(String path) {
        require(path!=null&&path.matches("[A-Za-z][A-Za-z0-9_]{0,80}(\\.[A-Za-z][A-Za-z0-9_]{0,80})?"),"variable path");
        return "sddv_"+HexFormat.of().formatHex(path.getBytes(StandardCharsets.UTF_8));
    }
    private Map<String,String> mapping(String value,String field) throws java.io.IOException {
        Map<String,String> map=new LinkedHashMap<>();
        if(value.isEmpty())return map;
        JsonNode rows=mapper.readTree(value);
        require(rows!=null&&rows.isArray()&&rows.size()<=32,"mapping");
        for(JsonNode row:rows){
            require(row.isObject()&&row.size()==2&&row.path("port").isTextual()&&row.path(field).isTextual(),"mapping entry");
            require(map.putIfAbsent(identifier(row.path("port").asText()),variable(row.path(field).asText()))==null,"duplicate port");
        }
        if("target".equals(field))require(new HashSet<>(map.values()).size()==map.size(),"output conflict");
        return map;
    }
    private static List<Element> children(Element e){
        List<Element> result=new ArrayList<>();for(var n=e.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element el)result.add(el);return result;
    }
    private static void require(boolean value,String reason){if(!value)throw new IllegalArgumentException(reason);}
}
