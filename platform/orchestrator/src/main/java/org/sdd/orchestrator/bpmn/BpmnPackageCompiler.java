package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.sdd.orchestrator.Workflow;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Expand a pinned package into a single executable-model candidate.
 * No latest-definition lookup. Each call invocation receives its own variable namespace.
 * Only explicitly mapped child inputs and outputs cross the call boundary.
 */
public final class BpmnPackageCompiler {
    private static final String B=DraftProcessCompiler.BPMN,S=DraftProcessCompiler.SDD;
    private static final Set<String> STRUCTURAL=Set.of("documentation","laneSet","dataObject","dataObjectReference","association");
    private static final Set<String> TYPES=Set.of("startEvent","endEvent","userTask","serviceTask","exclusiveGateway","parallelGateway","sequenceFlow","callActivity");
    public record Source(UUID id,String key,int version,String sha256,String xml){}
    public record Origin(UUID draftId,int version,String activityId){}
    public record Expanded(String xml,Map<String,Origin> origins,List<Source> sources){}
    private final ObjectMapper mapper=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private final Map<String,Source> byKey=new LinkedHashMap<>();
    private final Map<String,Origin> origins=new LinkedHashMap<>();
    private final Set<String> used=new LinkedHashSet<>();
    private Document out;private Element process;private int invocation;
    private record Part(String start,String success){}
    public Expanded expand(Source root,List<Source> sources){
        if(sources.isEmpty()||sources.size()>40)throw new IllegalArgumentException("package size");
        try{
            byKey.clear();origins.clear();used.clear();invocation=0;
            for(Source s:sources){
                require(s.version()>=0&&Workflow.hash(s.xml()).equals(s.sha256()),"source hash");
                require(s.key()!=null&&byKey.putIfAbsent(s.key(),s)==null,"duplicate source key");
            }
            require(Objects.equals(byKey.get(root.key()),root),"root source");
            out=builder().newDocument();
            Element defs=out.createElementNS(B,"bpmn:definitions");out.appendChild(defs);
            defs.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,"xmlns:bpmn",B);
            defs.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,"xmlns:sdd",S);
            defs.setAttribute("targetNamespace","urn:sdd:bpmn:package");
            process=element("process");process.setAttribute("id","Package");process.setAttribute("isExecutable","false");defs.appendChild(process);
            expandPart(root,Map.of(),new LinkedHashSet<>(),true);
            require(used.size()==sources.size(),"unreferenced package member");
            require(process.getChildNodes().getLength()<=1600,"expanded package limit");
            var tf=TransformerFactory.newInstance();tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET,"");
            StringWriter writer=new StringWriter();tf.newTransformer().transform(new DOMSource(out),new StreamResult(writer));
            return new Expanded(writer.toString(),Map.copyOf(origins),List.copyOf(sources));
        }catch(IllegalArgumentException ex){throw ex;}catch(Exception invalid){throw new IllegalArgumentException("package rejected",invalid);}
    }
    private static DocumentBuilder builder()throws Exception{
        var f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);f.setXIncludeAware(false);f.setExpandEntityReferences(false);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var p=f.newDocumentBuilder();p.setErrorHandler(new DefaultHandler());return p;
    }
    private Element element(String type){return out.createElementNS(B,"bpmn:"+type);}
    private static List<Element> children(Element parent){
        List<Element> rows=new ArrayList<>();for(var n=parent.getFirstChild();n!=null;n=n.getNextSibling())if(n instanceof Element e)rows.add(e);return rows;
    }
    private static void require(boolean valid,String message){if(!valid)throw new IllegalArgumentException(message);}
    private static String key(Element e){return DraftProcessCompiler.identifier(e.getAttribute("id"));}
    private String variable(String local,String prefix,Map<String,String> aliases){
        DraftProcessCompiler.variable(local);
        String result=aliases.getOrDefault(local,prefix+local);
        DraftProcessCompiler.variable(result);return result;
    }
    private Map<String,String> mappings(String raw,String valueKey)throws Exception{
        if(raw.isBlank())return Map.of();JsonNode arr=mapper.readTree(raw);
        require(arr!=null&&arr.isArray()&&arr.size()<=32,"invalid call mapping");
        Map<String,String> result=new LinkedHashMap<>();
        for(JsonNode row:arr){
            require(row.isObject()&&row.size()==2&&row.path("port").isTextual()&&row.path(valueKey).isTextual(),"invalid call mapping");
            String port=row.path("port").asText(),value=row.path(valueKey).asText();
            DraftProcessCompiler.variable(port);DraftProcessCompiler.variable(value);
            require(result.putIfAbsent(port,value)==null,"duplicate call port");
        }return result;
    }
    private void rewriteMappings(Element from,Element to,String attr,String valueKey,String prefix,Map<String,String> aliases)throws Exception{
        String raw=from.getAttributeNS(S,attr);
        if(raw.isBlank())return;
        var rows=mapper.createArrayNode();
        for(var e:mappings(raw,valueKey).entrySet())rows.addObject().put("port",e.getKey()).put(valueKey,variable(e.getValue(),prefix,aliases));
        to.setAttributeNS(S,"sdd:"+attr,rows.toString());
    }
    private Part expandPart(Source source,Map<String,String> aliases,Set<String> active,boolean root)throws Exception{
        require(active.size()<12&&active.add(source.key()),"recursive package call");
        used.add(source.key());String prefix=root?"":"p"+(++invocation)+"_";
        Document parsed=builder().parse(new InputSource(new StringReader(AuthoringXml.check(source.xml()))));
        List<Element> proc=children(parsed.getDocumentElement()).stream().filter(e->B.equals(e.getNamespaceURI())&&"process".equals(e.getLocalName())).toList();
        require(proc.size()==1,"single process per package member");
        var direct=children(proc.getFirst());Map<String,Element> nodes=new LinkedHashMap<>();List<Element> edges=new ArrayList<>();
        for(Element e:direct){
            require(B.equals(e.getNamespaceURI()),"unsupported extension");
            if(STRUCTURAL.contains(e.getLocalName()))continue;
            require(TYPES.contains(e.getLocalName()),"unsupported package element");
            if("sequenceFlow".equals(e.getLocalName()))edges.add(e);
            else require(nodes.putIfAbsent(key(e),e)==null,"duplicate node");
        }
        Set<String> ids=new HashSet<>(nodes.keySet());
        for(Element e:edges)require(ids.add(key(e))&&nodes.containsKey(e.getAttribute("sourceRef"))&&nodes.containsKey(e.getAttribute("targetRef")),"invalid edge");
        List<Element> starts=nodes.values().stream().filter(e->"startEvent".equals(e.getLocalName())).toList();
        require(starts.size()==1,"single start");
        List<Element> ends=nodes.values().stream().filter(e->"endEvent".equals(e.getLocalName())).toList();
        require(!ends.isEmpty(),"missing end");
        List<Element> successful=ends.stream().filter(e->"SUCCESS".equals(e.getAttributeNS(S,"endOutcome"))||root&&ends.size()==1&&e.getAttributeNS(S,"endOutcome").isBlank()).toList();
        require(successful.size()==1,"one explicit successful end");
        for(Element end:ends)require(successful.contains(end)||"STOPPED".equals(end.getAttributeNS(S,"endOutcome")),"explicit unsuccessful end");
        Map<String,Part> calls=new HashMap<>();
        // Child interface validation: local inputs not produced inside must be declared; outputs must actually be produced.
        Set<String> reads=new HashSet<>(),writes=new HashSet<>();
        for(Element e:nodes.values()){
            String type=e.getLocalName();
            if(type.equals("userTask")||type.equals("serviceTask")){
                reads.addAll(mappings(e.getAttributeNS(S,"inputMappings"),"source").values());
                writes.addAll(mappings(e.getAttributeNS(S,"outputMappings"),"target").values());
                if(!root)require(e.hasAttributeNS(S,"outputMappings"),"explicit output mappings in child");
            }else if(type.equals("callActivity")){
                reads.addAll(mappings(e.getAttributeNS(S,"callInputs"),"source").values());
                writes.addAll(mappings(e.getAttributeNS(S,"callOutputs"),"target").values());
            }
        }
        if(!root){
            Set<String> external=new HashSet<>(reads);external.removeAll(writes);
            require(aliases.keySet().containsAll(external),"unbound child input");
            require(aliases.keySet().stream().allMatch(k->reads.contains(k)||writes.contains(k)),"unknown child port");
        }
        for(Element e:nodes.values()){
            String id=key(e),type=e.getLocalName();
            if("callActivity".equals(type)){
                for(int i=0;i<e.getAttributes().getLength();i++){
                    var a=e.getAttributes().item(i);String ns=a.getNamespaceURI(),name=a.getLocalName()==null?a.getNodeName():a.getLocalName();
                    require(XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(ns)||ns==null&&Set.of("id","name","calledElement").contains(name)
                        ||S.equals(ns)&&Set.of("callInputs","callOutputs").contains(name),"unsupported call attribute");
                }
                for(Element n:children(e))require(B.equals(n.getNamespaceURI())&&Set.of("documentation","incoming","outgoing").contains(n.getLocalName()),"unsupported call child");
                long in=edges.stream().filter(x->id.equals(x.getAttribute("targetRef"))).count();
                long outCount=edges.stream().filter(x->id.equals(x.getAttribute("sourceRef"))).count();
                require(in==1&&outCount==1,"call requires one incoming and one outgoing flow");
                Source child=byKey.get(e.getAttribute("calledElement"));require(child!=null,"missing pinned child");
                Map<String,String> input=mappings(e.getAttributeNS(S,"callInputs"),"source"),output=mappings(e.getAttributeNS(S,"callOutputs"),"target");
                require(Collections.disjoint(input.keySet(),output.keySet()),"overlapping child ports");
                Map<String,String> bound=new LinkedHashMap<>();
                input.forEach((k,v)->bound.put(k,variable(v,prefix,aliases)));
                output.forEach((k,v)->bound.put(k,variable(v,prefix,aliases)));
                require(new HashSet<>(bound.values()).size()==bound.size(),"aliased child ports");
                Part part=expandPart(child,bound,new LinkedHashSet<>(active),false);calls.put(id,part);
                continue;
            }
            boolean success=successful.contains(e);
            boolean bridge=!root&&(type.equals("startEvent")||type.equals("endEvent")&&success);
            Element copy=bridge?element("exclusiveGateway"):(Element)out.importNode(e,true);
            // Old BPMN incoming/outgoing refs belong to source diagrams, not the compiled package.
            for(Element n:children(copy))if(B.equals(n.getNamespaceURI())&&Set.of("incoming","outgoing").contains(n.getLocalName()))copy.removeChild(n);
            copy.setAttribute("id",prefix+id);
            if(bridge)copy.setAttribute("name",e.getAttribute("name"));
            if(!bridge&&type.equals("endEvent"))copy.setAttributeNS(S,"sdd:endOutcome",success?"SUCCESS":"STOPPED");
            if(!bridge&&copy.hasAttribute("default"))copy.setAttribute("default",prefix+copy.getAttribute("default"));
            if(type.equals("userTask")||type.equals("serviceTask")){
                rewriteMappings(e,copy,"inputMappings","source",prefix,aliases);
                rewriteMappings(e,copy,"outputMappings","target",prefix,aliases);
                origins.put(prefix+id,new Origin(source.id(),source.version(),id));
            }
            process.appendChild(copy);
        }
        for(Element edge:edges){
            String a=edge.getAttribute("sourceRef"),b=edge.getAttribute("targetRef");
            Element copy=(Element)out.importNode(edge,true);
            copy.setAttribute("id",prefix+key(edge));
            copy.setAttribute("sourceRef",calls.containsKey(a)?calls.get(a).success():prefix+a);
            copy.setAttribute("targetRef",calls.containsKey(b)?calls.get(b).start():prefix+b);
            if(edge.hasAttributeNS(S,"condition")){
                var condition=mapper.readTree(edge.getAttributeNS(S,"condition"));
                require(condition instanceof com.fasterxml.jackson.databind.node.ObjectNode&&condition.size()==3&&condition.path("field").isTextual(),"condition");
                ((com.fasterxml.jackson.databind.node.ObjectNode)condition).put("field",variable(condition.path("field").asText(),prefix,aliases));
                copy.setAttributeNS(S,"sdd:condition",condition.toString());
            }
            process.appendChild(copy);
        }
        if(!root){
            String start=prefix+key(starts.getFirst());
            var gateway=find(start);
            var first=edges.stream().filter(e->key(starts.getFirst()).equals(e.getAttribute("sourceRef"))).toList();
            require(first.size()==1,"child start flow");
            gateway.setAttribute("default",prefix+key(first.getFirst()));
            // Success end is an exclusive merge. Its sole outgoing flow belongs to the caller.
            // That default is set by the parent when reconnecting its call outgoing edge.
        }
        for(Element edge:edges){
            String a=edge.getAttribute("sourceRef");
            if(calls.containsKey(a))find(calls.get(a).success()).setAttribute("default",prefix+key(edge));
        }
        return new Part(prefix+key(starts.getFirst()),prefix+key(successful.getFirst()));
    }
    private Element find(String id){
        for(Element e:children(process))if(id.equals(e.getAttribute("id")))return e;
        throw new IllegalArgumentException("missing expanded node");
    }
}
