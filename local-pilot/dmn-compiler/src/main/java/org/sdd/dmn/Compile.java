package org.sdd.dmn;

import java.io.*;
import java.util.*;
import java.security.MessageDigest;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.kie.api.KieServices;
import org.kie.api.io.ResourceType;
import org.kie.api.runtime.KieRuntimeFactory;
import org.kie.dmn.api.core.DMNRuntime;
import org.kie.internal.utils.KieHelper;
import com.fasterxml.jackson.databind.ObjectMapper;

/** This CLI runs in a disposable, unprivileged offline container. Never load a model in the orchestrator. */
public final class Compile {
    static final List<String> STAGES=List.of("requirements","implementation-plan","architecture","architecture-model",
        "api","test-plan","contract-tests","code","automated-tests","quality-review","developer-review",
        "architecture-review","pr-review","deployment","runbook","release-review");
    static final Set<String> OUTPUTS=Set.of("generation","review","reuse","check","method");
    static void require(boolean valid,String message){
        if(!valid)throw new IllegalArgumentException(message);
    }
    static void inspect(byte[] xml)throws Exception{
        require(xml.length>0&&xml.length<=1500000,"DMN length");
        var factory=DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var doc=factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        require("definitions".equals(doc.getDocumentElement().getLocalName()),"DMN definitions");
        var elements=doc.getElementsByTagName("*");
        require(elements.getLength()<=16000,"DMN size");
        for(int i=0;i<elements.getLength();i++){
            var e=(Element)elements.item(i);
            require(!Set.of("import","importedValues","extensionElements","script","external").contains(e.getLocalName()),"External DMN feature");
            require(!e.hasAttribute("href")||e.getAttribute("href").startsWith("#"),"External link");
            require(!e.hasAttribute("kind")||!Set.of("Java","PMML","JavaScript").contains(e.getAttribute("kind")),"External function");
        }
    }
    public static void main(String[] args)throws Exception{
        var output=System.out;
        System.setOut(System.err);
        byte[] xml=System.in.readNBytes(1500001);
        inspect(xml);
        var source=KieServices.Factory.get().getResources().newByteArrayResource(xml).setSourcePath("policy.dmn");
        var base=new KieHelper().addResource(source,ResourceType.DMN).build();
        var engine=KieRuntimeFactory.of(base).get(DMNRuntime.class);
        require(engine.getModels().size()==1,"Expected a single DRD");
        var model=engine.getModels().getFirst();
        require(!model.hasErrors(),"Invalid DMN");
        var json=new ObjectMapper();
        var packet=json.createObjectNode().put("schema","SDD-DMN/1")
            .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(xml)));
        var cases=packet.putArray("cases");
        for(String stage:STAGES)for(String risk:List.of("STANDARD","MEDIUM","HIGH"))
            for(String change:List.of("DOCUMENT","API","JAVA","UI","TEST","OPS","MIXED"))
                for(String phase:List.of("CREATE","REWORK","REVIEW")){
                    var facts=Map.of("stage",stage,"risk",risk,"change",change,"phase",phase);
                    var ctx=engine.newContext();
                    facts.forEach(ctx::set);
                    var result=engine.evaluateByName(model,ctx,"engineering");
                    Object decision=result.getContext().get("engineering");
                    require(!result.hasErrors()&&decision instanceof Map<?,?>,"Decision error at "+facts);
                    var values=(Map<?,?>)decision;
                    require(values.keySet().equals(OUTPUTS),"Output shape at "+facts);
                    var row=cases.addObject();
                    facts.forEach(row::put);
                    for(String key:OUTPUTS){
                        var value=values.get(key);
                        require(value instanceof String s&&s.matches("[a-zA-Z][a-zA-Z0-9_-]{0,47}"),"Invalid output "+key+" at "+facts);
                        row.put(key,(String)value);
                    }
                }
        json.writeValue(output,packet);
    }
}
