package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.zip.GZIPInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

/** Versioned, non-executable review attachments. Validate only on new proposals, not replay. */
final class DiagramDocument {
    private DiagramDocument(){}
    private static final String PREFIX="SDD-DIAGRAM/1 ";
    static void validate(JsonNode note){
        String body=note.path("body").asText();
        if(!body.startsWith(PREFIX))return;
        if(note.has("kind")||note.path("share").asBoolean()||body.length()>32000)throw ProductGraph.invalid();
        try{
            int pos=body.indexOf('\n');
            String mode=body.substring(PREFIX.length(),pos);
            byte[] binary=Base64.getDecoder().decode(body.substring(pos+1));
            byte[] xml;
            try(var in=new GZIPInputStream(new ByteArrayInputStream(binary))){xml=in.readNBytes(240001);}
            parse(xml,mode);
        }catch(Exception ex){throw ProductGraph.invalid();}
    }
    static org.w3c.dom.Element parse(byte[] xml,String mode){
        try{
            if(xml.length>240000)throw ProductGraph.invalid();
            var factory=DocumentBuilderFactory.newNSInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var builder=factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
            var root=builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
            if(mode.equals("BPMN")){
                String ns="http://www.omg.org/spec/BPMN/20100524/MODEL";
                if(!ns.equals(root.getNamespaceURI())||!"definitions".equals(root.getLocalName()))throw ProductGraph.invalid();
                var processes=root.getElementsByTagNameNS(ns,"process");
                for(int i=0;i<processes.getLength();i++)
                    if(!"false".equals(((org.w3c.dom.Element)processes.item(i)).getAttribute("isExecutable")))throw ProductGraph.invalid();
            }else if(!(mode.equals("C4")||mode.equals("ER"))||
                    !("mxfile".equals(root.getNodeName())||"mxGraphModel".equals(root.getNodeName())))throw ProductGraph.invalid();
            return root;
        }catch(Exception ex){throw ProductGraph.invalid();}
    }
}
