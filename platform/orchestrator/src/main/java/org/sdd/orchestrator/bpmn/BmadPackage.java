package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.sdd.common.ApiError;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

/** Only the server's v7 package and four curated method bindings can be compiled.
 * Imported Markdown is never executable. A draft still needs normal publication admission. */
final class BmadPackage {
    static final String ROOT="SDD_Pilot_Focused_Overview", REV="466d3822ba28eeff215d08a52500b2aa4df06cf3";
    static final String LABEL="SDLC v7 · BMAD 466d382";
    private static final String S="urn:sdd:bpmn:authoring:1";
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Map<String,String> OWNERS=Map.of("SLICE","lead","CONTEXT","architect","BUILD","developer","TRIAGE","developer");
    static boolean allowed(String stage,String role,String method){
        return method!=null&&role!=null&&role.equals(OWNERS.get(method))&&stage.equals(EngineeringDecisions.METHODS.get(method));
    }
    static Map<String,String> generate(Map<String,String> templates){
        if(!templates.containsKey(ROOT))throw ApiError.invalid("bpmn-method-package");
        var output=new LinkedHashMap<String,String>();
        var seen=new HashSet<String>();
        try{
            var factory=DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var writers=TransformerFactory.newInstance();
            writers.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            writers.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");writers.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET,"");
            for(var entry:templates.entrySet()){
                String xml=AuthoringXml.check(entry.getValue());
                var doc=factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
                var nodes=doc.getElementsByTagNameNS(DraftProcessCompiler.BPMN,"serviceTask");
                boolean changed=false;
                for(int i=0;i<nodes.getLength();i++){
                    var n=(Element)nodes.item(i);
                    if(!"agent.execute".equals(n.getAttributeNS(S,"operationKey")))continue;
                    var settings=(ObjectNode)JSON.readTree(n.getAttributeNS(S,"settings"));
                    String stage=settings.path("artifactType").asText(),method=EngineeringDecisions.METHODS.entrySet().stream().filter(e->stage.equals(e.getValue())).map(Map.Entry::getKey).findFirst().orElse(null);
                    if(method==null)continue;
                    if(!allowed(stage,n.getAttributeNS(S,"roleKey"),method)||!seen.add(method)||settings.has("bmadMethod"))
                        throw new IllegalArgumentException();
                    n.setAttributeNS(S,"sdd:settings",settings.put("bmadMethod",method).toString());
                    n.setAttribute("name","BMAD · "+n.getAttribute("name"));
                    changed=true;
                }
                if(entry.getKey().equals(ROOT)){
                    ((Element)doc.getElementsByTagNameNS(DraftProcessCompiler.BPMN,"process").item(0)).setAttribute("name",LABEL);
                    changed=true;
                }
                if(changed){
                    var out=new StringWriter();
                    writers.newTransformer().transform(new DOMSource(doc),new StreamResult(out));
                    xml=AuthoringXml.check(out.toString());
                }
                output.put(entry.getKey(),xml);
            }
            if(!seen.equals(OWNERS.keySet()))throw new IllegalArgumentException(seen.toString());
            return Map.copyOf(output);
        }catch(Exception invalid){throw ApiError.invalid("bpmn-method-package");}
    }
}
